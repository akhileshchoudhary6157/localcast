package com.akhilesh.localcast.receive

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import com.akhilesh.localcast.Notifications
import com.akhilesh.localcast.R
import com.akhilesh.localcast.core.RefusedException
import com.akhilesh.localcast.core.Resumable
import com.akhilesh.localcast.core.TransferState
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Saves what is in [Saves], and carries on if the app is closed. */
class SaveService : Service() {
    private val lock = Any()
    private var working = false
    private var lastStart = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, Notifications.SAVING_ID, progress("Saving", ""),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        synchronized(lock) {
            lastStart = startId
            if (!working) {
                working = true
                thread(name = "save") { work() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Saves.cancel()
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun work() {
        val cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localcast:save")
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "localcast:save")
        val saved = mutableListOf<SaveItem>()
        try {
            cpu.acquire(6 * 60 * 60 * 1000L)
            wifi?.acquire()
            while (true) {
                val item = Saves.takeNext()
                if (item != null) {
                    save(item)
                    Saves.find(item.source.url)?.takeIf { it.state == TransferState.SAVED }?.let(saved::add)
                    continue
                }
                synchronized(lock) {
                    // Something may have been added since; its start call then finds us still working.
                    if (Saves.items.value.none { it.state == TransferState.WAITING }) {
                        working = false
                        stopSelf(lastStart)
                        return
                    }
                }
            }
        } finally {
            if (cpu.isHeld) cpu.release()
            if (wifi?.isHeld == true) wifi.release()
            if (saved.isNotEmpty()) announce(saved)
        }
    }

    private fun announce(saved: List<SaveItem>) {
        val title = if (saved.size == 1) "Saved ${saved[0].source.title}" else "Saved ${saved.size} files"
        val places = saved.map { it.folder }.distinct().joinToString(", ")
        notify(Notifications.SAVED_ID, Notifications.builder(this, R.drawable.ic_file, title, "In $places").setAutoCancel(true).build())
    }

    private fun save(item: SaveItem) {
        val source = item.source
        var target: Destination? = null
        fun cancelled() = Saves.find(source.url)?.active != true
        try {
            target = destination(safeName(source.title), source.mime.ifEmpty { "application/octet-stream" }, item.folder)
            var lastUpdate = 0L
            target.stream.buffered(256 * 1024).use { out ->
                val length = Resumable.download(source.url, out, isCancelled = ::cancelled) { done, _ ->
                    val now = System.nanoTime()
                    if (now - lastUpdate > 500_000_000) {
                        lastUpdate = now
                        Saves.change(source.url) { it.copy(done = done) }
                        notify(Notifications.SAVING_ID, progress("Saving ${source.title}", "${Saves.find(source.url)?.percent ?: 0}%"))
                    }
                }
                Saves.change(source.url) { it.copy(done = length) }
            }
            if (cancelled()) throw RefusedException("Cancelled")
            val uri = target.finish()
            Saves.change(source.url) { it.copy(state = TransferState.SAVED, uri = uri) }
        } catch (e: Exception) {
            runCatching { target?.discard?.invoke() }
            val reason = when (e) {
                is RefusedException -> e.message ?: "The sender refused."
                is IOException -> "The connection was lost, or storage is full."
                else -> "This device didn't allow saving the file."
            }
            Saves.change(source.url) { it.copy(state = TransferState.FAILED, note = reason) }
        }
    }

    private class Destination(val stream: OutputStream, val finish: () -> Uri?, val discard: () -> Unit)

    private fun destination(name: String, mime: String, folder: String): Destination {
        if (Build.VERSION.SDK_INT < 29) return oldDestination(name, mime, folder)
        val collection = when (folder.substringBefore('/')) {
            "Movies" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            "Pictures" -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            "Music" -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        return newDestination(collection, name, mime, folder)
    }

    @RequiresApi(29)
    private fun newDestination(collection: Uri, name: String, mime: String, folder: String): Destination {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, values) ?: throw IOException("No place to save")
        val stream = contentResolver.openOutputStream(uri) ?: throw IOException("No place to save")
        return Destination(
            stream,
            finish = {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                contentResolver.update(uri, done, null, null)
                uri
            },
            discard = { contentResolver.delete(uri, null, null) },
        )
    }

    @Suppress("DEPRECATION")
    private fun oldDestination(name: String, mime: String, folder: String): Destination {
        val directory = File(Environment.getExternalStorageDirectory(), folder)
        directory.mkdirs()
        val (stem, extension) = split(name)
        val file = generateSequence(0) { it + 1 }
            .map { File(directory, if (it == 0) name else "$stem ($it)$extension") }
            .first { !it.exists() }
        return Destination(file.outputStream(), finish = { scan(file, mime) }, discard = { file.delete() })
    }

    /** Puts the file in the gallery and gets an address other apps may open. */
    private fun scan(file: File, mime: String): Uri? {
        val ready = CountDownLatch(1)
        var found: Uri? = null
        MediaScannerConnection.scanFile(this, arrayOf(file.path), arrayOf(mime)) { _, uri ->
            found = uri
            ready.countDown()
        }
        ready.await(5, TimeUnit.SECONDS)
        return found
    }

    private fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.').takeIf { it > 0 && name.length - it <= 12 } ?: name.length
        return name.take(dot) to name.drop(dot)
    }

    private fun safeName(title: String): String {
        val clean = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
        val (stem, extension) = split(clean)
        // Long names in some scripts take three bytes a letter, and the limit is 255 bytes.
        return stem.take(70).ifBlank { "File" } + extension
    }

    private fun progress(title: String, text: String): Notification {
        val now = Saves.items.value.firstOrNull { it.state == TransferState.SAVING }
        val known = now != null && now.source.size > 0
        return Notifications.builder(this, R.drawable.ic_file, title, text)
            .setOngoing(true).setProgress(100, now?.percent ?: 0, !known).build()
    }

    private fun notify(id: Int, notification: Notification) =
        getSystemService(NotificationManager::class.java).notify(id, notification)
}
