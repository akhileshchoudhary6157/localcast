package com.akhilesh.localcast.send

import android.content.Context
import android.net.Uri
import androidx.mediarouter.media.MediaRouter
import com.akhilesh.localcast.LocalNetwork
import com.akhilesh.localcast.core.BrowserShare
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.MediaServer
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.ReceiverClient
import com.akhilesh.localcast.core.RefusedException
import com.akhilesh.localcast.core.Transfer
import com.akhilesh.localcast.core.TransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

data class SentFile(
    val id: Long,
    val file: PhoneFile,
    /** Where the receiver fetches it. Null until offered. */
    val path: String? = null,
    /** Null until offered. */
    val transfer: Transfer? = null,
)

data class SendState(
    val receiver: Target? = null,
    val video: PhoneFile? = null,
    /** True from the moment the receiver takes a video until it is finished with it. */
    val casting: Boolean = false,
    val videoPath: String? = null,
    val status: PlaybackStatus = PlaybackStatus(),
    val files: List<SentFile> = emptyList(),
    /** Set while a code for a web browser is on screen. */
    val browserCode: PairInfo? = null,
    val busy: String? = null,
    val message: String? = null,
) {
    /** The receiver is keeping a copy of the video being cast. */
    val savingVideo: Boolean get() = status.transfers[videoPath]?.active == true
    val sendingFiles: Boolean get() = files.any { it.transfer == null || it.transfer.active }
}

/** The sending half of the app. Lives as long as the app does, so leaving the screen doesn't stop anything. */
object Sender {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val media = MediaServer()
    private val _state = MutableStateFlow(SendState())
    val state = _state.asStateFlow()
    private var watcher: Job? = null
    private val offering = Mutex()
    private val nextId = AtomicLong()
    private var waitingShare: BrowserShare? = null
    private var addressUpdates: Job? = null

    fun pair(context: Context, info: PairInfo) {
        val app = context.applicationContext
        connect(app, "Couldn't reach that device. Check that both devices are on the same Wi-Fi, and that it isn't a guest network.") {
            AppTarget(withContext(Dispatchers.IO) { ReceiverClient.pair(info, LocalNetwork.deviceName(app)) })
        }
    }

    /** Shows a code that an iPhone or computer opens as a web page. */
    fun waitForBrowser(context: Context) {
        stopWaitingForBrowser()
        val app = context.applicationContext
        val name = LocalNetwork.deviceName(app)
        lateinit var share: BrowserShare
        share = BrowserShare(name) { browser -> scope.launch { browserJoined(app, share, browser) } }
        waitingShare = share
        _state.update { it.copy(message = null) }
        addressUpdates = scope.launch {
            val port = try {
                withContext(Dispatchers.IO) { share.start() }
            } catch (e: IOException) {
                fail("Couldn't show a code. Close LocalCast and open it again.")
                return@launch
            }
            while (isActive) {
                val hosts = withContext(Dispatchers.IO) { LocalNetwork.addresses() }
                _state.update {
                    if (hosts.isEmpty()) it.copy(browserCode = null, message = "Connect this phone to Wi-Fi, or turn on its hotspot.")
                    else it.copy(browserCode = PairInfo(hosts, port, share.code, name), message = null)
                }
                delay(2_000)
            }
        }
    }

    fun stopWaitingForBrowser() {
        addressUpdates?.cancel()
        waitingShare?.stop()
        waitingShare = null
        _state.update { it.copy(browserCode = null) }
    }

    private fun browserJoined(app: Context, share: BrowserShare, browser: String) {
        if (waitingShare !== share) return
        waitingShare = null
        addressUpdates?.cancel()
        _state.update { it.copy(browserCode = null) }
        connect(app, "Couldn't connect. Show a new code and try again.") { BrowserTarget(share, browser, media::saved) }
    }

    fun connectChromecast(context: Context, route: MediaRouter.RouteInfo) {
        val app = context.applicationContext
        connect(app, "Couldn't connect to ${route.name}. Check that it's on and on the same Wi-Fi.") { Chromecast.connect(app, route) }
    }

    private fun connect(app: Context, unreachable: String, open: suspend () -> Target) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = "Connecting…", message = null) }
        scope.launch {
            try {
                val target = open()
                _state.update { it.copy(receiver = target, busy = null) }
                if (_state.value.video != null) cast(app)
                if (_state.value.files.any { it.transfer == null }) offerFiles(app)
            } catch (e: RefusedException) {
                fail(e.message)
            } catch (e: IOException) {
                fail(unreachable)
            }
        }
    }

    fun pickVideo(context: Context, uri: Uri) {
        val app = context.applicationContext
        _state.update { it.copy(message = null) }
        scope.launch {
            val video = read(app, listOf(uri)).firstOrNull() ?: return@launch
            _state.update { it.copy(video = video) }
            if (_state.value.receiver != null) cast(app)
        }
    }

    fun pickFiles(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = context.applicationContext
        _state.update { it.copy(message = null) }
        scope.launch {
            addFiles(app, read(app, uris))
        }
    }

    /** Sends the chosen video as a file to keep, instead of playing it. */
    fun sendVideoAsFile(context: Context) {
        val video = _state.value.video ?: return
        if (!_state.value.casting) _state.update { it.copy(video = null) }
        addFiles(context.applicationContext, listOf(video))
    }

    fun sendAgain(context: Context, id: Long) {
        _state.update { s ->
            s.copy(files = s.files.map { if (it.id == id) it.copy(path = null, transfer = null) else it }, message = null)
        }
        if (_state.value.receiver != null) offerFiles(context.applicationContext)
    }

    /** Takes finished and not yet sent files off the list. */
    fun clearFiles() = _state.update { s -> s.copy(files = s.files.filter { it.transfer?.active == true }) }

    private suspend fun read(app: Context, uris: List<Uri>): List<PhoneFile> {
        val files = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { PhoneFile.from(app, it) }.getOrNull() } }
        val missing = uris.size - files.size
        if (missing > 0) {
            val what = if (missing == 1) "One file" else "$missing files"
            fail("$what can't be opened. If it's stored online, download it to this phone first.")
        }
        return files
    }

    private fun addFiles(app: Context, files: List<PhoneFile>) {
        if (files.isEmpty()) return
        _state.update { s -> s.copy(files = s.files + files.map { SentFile(nextId.incrementAndGet(), it) }) }
        if (_state.value.receiver != null) offerFiles(app)
    }

    private fun offerFiles(app: Context) {
        val target = _state.value.receiver ?: return
        if (!target.takesFiles) {
            _state.update { it.copy(message = "To send files, install LocalCast on ${target.name} and connect to it there.") }
            return
        }
        scope.launch {
            offering.withLock {
                while (_state.value.receiver === target) {
                    val next = _state.value.files.firstOrNull { it.transfer == null } ?: break
                    try {
                        val port = withContext(Dispatchers.IO) { media.start() }
                        val path = media.add(next.file)
                        target.sendFile(port, path, next.file)
                        change(next.id) { it.copy(path = path, transfer = Transfer(TransferState.WAITING)) }
                    } catch (e: RefusedException) {
                        val reason = if (e.message == "Not found") "Update LocalCast on ${target.name} to version 2." else e.message
                        _state.update { s ->
                            s.copy(
                                message = reason,
                                files = s.files.map { if (it.transfer == null) it.copy(transfer = Transfer(TransferState.FAILED, note = "Not sent")) else it },
                            )
                        }
                    } catch (e: IOException) {
                        lost(app, target)
                        return@launch
                    }
                }
            }
            if (_state.value.receiver === target && _state.value.sendingFiles) {
                CastService.start(app, "Sending files", target.name)
                watch(app, target)
            }
        }
    }

    private fun change(id: Long, block: (SentFile) -> SentFile) =
        _state.update { s -> s.copy(files = s.files.map { if (it.id == id) block(it) else it }) }

    fun cast(context: Context) {
        val app = context.applicationContext
        val target = _state.value.receiver ?: return
        val video = _state.value.video ?: return
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = "Starting on ${target.name}…", message = null) }
        scope.launch {
            val path: String
            try {
                val port = withContext(Dispatchers.IO) { media.start() }
                path = media.add(video)
                target.cast(port, path, video)
            } catch (e: RefusedException) {
                fail(e.message)
                return@launch
            } catch (e: IOException) {
                lost(app, target)
                return@launch
            }
            _state.update {
                it.copy(casting = true, videoPath = path, busy = null, status = it.status.copy(state = PlayState.LOADING, positionMs = 0, durationMs = 0, error = ""))
            }
            CastService.start(app, video.title, target.name)
            watch(app, target)
        }
    }

    fun send(context: Context, command: Command) {
        val target = _state.value.receiver ?: return
        // Show the change at once; the next status from the receiver confirms or corrects it.
        _state.update {
            it.copy(
                status = when (command) {
                    Command.Play -> it.status.copy(state = PlayState.PLAYING)
                    Command.Pause -> it.status.copy(state = PlayState.PAUSED)
                    is Command.Seek -> it.status.copy(positionMs = command.positionMs)
                    Command.Stop -> it.status
                },
            )
        }
        scope.launch {
            try {
                target.send(command)
            } catch (e: IOException) {
                if (command == Command.Stop) lost(context.applicationContext, target)
                else _state.update { it.copy(message = "${target.name} isn't answering.") }
            }
        }
    }

    fun cancelFiles() {
        val target = _state.value.receiver
        failUnfinished("Cancelled")
        if (target != null) scope.launch { runCatching { target.cancelFiles() } }
    }

    /** From the notification: ends the video and any files still on their way. */
    fun stopAll(context: Context) {
        if (_state.value.sendingFiles || _state.value.savingVideo) cancelFiles()
        if (_state.value.casting) send(context, Command.Stop)
    }

    fun disconnect(context: Context) {
        val before = _state.value
        val target = before.receiver
        if (target != null) {
            scope.launch {
                if (before.casting) runCatching { target.send(Command.Stop) }
                if (before.sendingFiles || before.savingVideo) runCatching { target.cancelFiles() }
                target.close()
            }
        }
        rest(context.applicationContext)
        _state.update { it.copy(receiver = null, files = emptyList(), message = null) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun fail(message: String?) =
        _state.update { it.copy(busy = null, message = message ?: "Something went wrong.") }

    private fun failUnfinished(reason: String) = _state.update { s ->
        s.copy(files = s.files.map {
            if (it.transfer == null || it.transfer.active) it.copy(transfer = Transfer(TransferState.FAILED, note = reason)) else it
        })
    }

    private fun lost(app: Context, target: Target) {
        if (_state.value.receiver !== target) return
        failUnfinished("Connection lost")
        rest(app)
        target.close()
        _state.update { it.copy(receiver = null) }
        fail("Lost the connection to ${target.name}. ${target.reconnectHint}")
    }

    /** Nothing left to share, so let the phone rest. The connection stays. */
    private fun rest(app: Context) {
        watcher?.cancel()
        watcher = null
        // Its address is about to stop working, so take a finished video off the page.
        (_state.value.receiver as? BrowserTarget)?.let { page -> scope.launch { runCatching { page.send(Command.Stop) } } }
        media.stop()
        CastService.stop(app)
        _state.update { it.copy(casting = false, video = null, videoPath = null, status = PlaybackStatus()) }
    }

    private fun watch(app: Context, target: Target) {
        watcher?.cancel()
        watcher = scope.launch {
            var misses = 0
            var idle = 0
            var ended = 0
            while (isActive) {
                delay(1_000)
                try {
                    val status = target.status()
                    misses = 0
                    _state.update { s ->
                        s.copy(
                            status = status,
                            files = s.files.map { f ->
                                // A file cancelled here stays cancelled, whatever the receiver last knew.
                                val news = status.transfers[f.path]
                                if (news != null && f.transfer?.active == true) f.copy(transfer = news) else f
                            },
                        )
                    }
                    val now = _state.value
                    idle = if (status.state == PlayState.IDLE && !now.savingVideo) idle + 1 else 0
                    ended = if (status.state == PlayState.ENDED && !now.savingVideo) ended + 1 else 0
                    val videoDone = !now.casting || idle >= 2 || ended > 300
                    if (videoDone && now.busy == null) {
                        if (!now.sendingFiles) {
                            rest(app)
                            return@launch
                        }
                        if (now.casting) _state.update { it.copy(casting = false, video = null, videoPath = null) }
                    }
                } catch (e: IOException) {
                    misses++
                    val quietFor = (System.nanoTime() - media.lastServedNanos) / 1_000_000_000
                    if (misses >= 5 && quietFor > target.patienceSeconds) {
                        lost(app, target)
                        return@launch
                    }
                }
            }
        }
    }
}
