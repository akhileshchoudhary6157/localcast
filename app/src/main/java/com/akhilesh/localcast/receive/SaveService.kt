package com.akhilesh.localcast.receive

import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.akhilesh.localcast.Notifications
import com.akhilesh.localcast.R
import com.akhilesh.localcast.core.RefusedException
import com.akhilesh.localcast.core.Resumable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread

sealed interface SaveState {
    val url: String

    data class Saving(override val url: String, val title: String, val done: Long, val total: Long) : SaveState {
        val percent: Int? get() = if (total > 0) (done * 100 / total).toInt() else null
    }
    data class Saved(override val url: String, val title: String) : SaveState
    data class Failed(override val url: String, val title: String, val reason: String) : SaveState
}

/** Saves the video being cast into Movies/LocalCast, and carries on if the player is closed. */
class SaveService : Service() {
    @Volatile
    private var cancelled = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL)
        val title = intent?.getStringExtra(EXTRA_TITLE)
        val mime = intent?.getStringExtra(EXTRA_MIME)
        ServiceCompat.startForeground(
            this, Notifications.SAVING_ID, progress(title.orEmpty(), null),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (url == null || title == null || mime == null) {
            if (_state.value !is SaveState.Saving) stopSelf()
            return START_NOT_STICKY
        }
        thread(name = "save") {
            val result = save(url, title, mime)
            _state.value = result
            val text = when (result) {
                is SaveState.Failed -> result.reason
                else -> "In your gallery, under Movies/LocalCast"
            }
            val heading = if (result is SaveState.Failed) "Couldn't save $title" else "Saved $title"
            notify(Notifications.SAVED_ID, Notifications.builder(this, R.drawable.ic_screen, heading, text).setAutoCancel(true).build())
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    override fun onDestroy() {
        cancelled = true
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun save(url: String, title: String, mime: String): SaveState {
        val cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localcast:save")
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "localcast:save")
        var target: Target? = null
        return try {
            cpu.acquire(6 * 60 * 60 * 1000L)
            wifi?.acquire()
            target = createTarget(safeName(title), mime)
            var lastUpdate = 0L
            target.stream.buffered(256 * 1024).use { out ->
                Resumable.download(url, out, isCancelled = { cancelled }) { done, total ->
                    val now = System.nanoTime()
                    if (now - lastUpdate > 500_000_000) {
                        lastUpdate = now
                        val saving = SaveState.Saving(url, title, done, total)
                        _state.value = saving
                        notify(Notifications.SAVING_ID, progress(title, saving.percent))
                    }
                }
            }
            target.finish()
            SaveState.Saved(url, title)
        } catch (e: Exception) {
            runCatching { target?.discard?.invoke() }
            val reason = when (e) {
                is RefusedException -> e.message ?: "The sender refused."
                is IOException -> "The connection to the sender was lost, or storage is full."
                else -> "This device didn't allow saving the file."
            }
            SaveState.Failed(url, title, reason)
        } finally {
            if (cpu.isHeld) cpu.release()
            if (wifi?.isHeld == true) wifi.release()
        }
    }

    private class Target(val stream: OutputStream, val finish: () -> Unit, val discard: () -> Unit)

    private fun createTarget(name: String, mime: String): Target {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LocalCast")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values) ?: throw IOException("No place to save")
            val stream = contentResolver.openOutputStream(uri) ?: throw IOException("No place to save")
            return Target(
                stream,
                finish = {
                    val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, done, null, null)
                },
                discard = { contentResolver.delete(uri, null, null) },
            )
        }
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "LocalCast")
        folder.mkdirs()
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val file = generateSequence(0) { it + 1 }
            .map { File(folder, if (it == 0) name else "${name.take(dot)} ($it)${name.drop(dot)}") }
            .first { !it.exists() }
        return Target(
            file.outputStream(),
            finish = { MediaScannerConnection.scanFile(this, arrayOf(file.path), arrayOf(mime), null) },
            discard = { file.delete() },
        )
    }

    private fun safeName(title: String) =
        title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.').take(120).ifEmpty { "Video" }

    private fun progress(title: String, percent: Int?) =
        Notifications.builder(this, R.drawable.ic_screen, "Saving $title", percent?.let { "$it%" }.orEmpty())
            .setOngoing(true).setProgress(100, percent ?: 0, percent == null).build()

    private fun notify(id: Int, notification: android.app.Notification) =
        getSystemService(NotificationManager::class.java).notify(id, notification)

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_MIME = "mime"

        private val _state = MutableStateFlow<SaveState?>(null)
        val state = _state.asStateFlow()

        /** One at a time. Does nothing while a save is running. */
        fun save(context: Context, url: String, title: String, mime: String) {
            if (_state.value is SaveState.Saving) return
            _state.value = SaveState.Saving(url, title, 0, -1)
            val intent = Intent(context, SaveService::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MIME, mime.ifEmpty { "video/mp4" })
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
