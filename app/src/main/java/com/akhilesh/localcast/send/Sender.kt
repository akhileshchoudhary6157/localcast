package com.akhilesh.localcast.send

import android.content.Context
import android.net.Uri
import com.akhilesh.localcast.LocalNetwork
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.MediaServer
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.ReceiverClient
import com.akhilesh.localcast.core.RefusedException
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
import kotlinx.coroutines.withContext
import java.io.IOException

data class SendState(
    val receiver: ReceiverClient? = null,
    val video: PhoneVideo? = null,
    /** True from the moment the receiver takes a video until it is finished with it. */
    val casting: Boolean = false,
    val status: PlaybackStatus = PlaybackStatus(),
    val busy: String? = null,
    val message: String? = null,
)

/** The sending half of the app. Lives as long as the app does, so leaving the screen doesn't stop a cast. */
object Sender {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val media = MediaServer()
    private val _state = MutableStateFlow(SendState())
    val state = _state.asStateFlow()
    private var watcher: Job? = null

    fun pair(context: Context, info: PairInfo) {
        if (_state.value.busy != null) return
        val app = context.applicationContext
        _state.update { it.copy(busy = "Connecting…", message = null) }
        scope.launch {
            try {
                val client = withContext(Dispatchers.IO) { ReceiverClient.pair(info, LocalNetwork.deviceName(app)) }
                _state.update { it.copy(receiver = client, busy = null) }
                if (_state.value.video != null) cast(app)
            } catch (e: RefusedException) {
                fail(e.message)
            } catch (e: IOException) {
                fail("Couldn't reach that device. Check that both devices are on the same Wi-Fi, and that it isn't a guest network.")
            }
        }
    }

    fun pick(context: Context, uri: Uri) {
        val app = context.applicationContext
        _state.update { it.copy(message = null) }
        scope.launch {
            val video = try {
                withContext(Dispatchers.IO) { PhoneVideo.from(app, uri) }
            } catch (e: Exception) {
                fail("That video can't be opened. If it's stored online, download it to this phone first.")
                return@launch
            }
            _state.update { it.copy(video = video) }
            if (_state.value.receiver != null) cast(app)
        }
    }

    fun cast(context: Context) {
        val app = context.applicationContext
        val receiver = _state.value.receiver ?: return
        val video = _state.value.video ?: return
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = "Starting on ${receiver.name}…", message = null) }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { receiver.cast(media.start(), media.add(video), video) }
            } catch (e: RefusedException) {
                fail(e.message)
                return@launch
            } catch (e: IOException) {
                _state.update { it.copy(receiver = null) }
                fail("${receiver.name} isn't answering. Open Receive on it and scan the new code.")
                return@launch
            }
            _state.update {
                it.copy(casting = true, busy = null, status = PlaybackStatus(PlayState.LOADING))
            }
            CastService.start(app, video.title, receiver.name)
            watch(app, receiver)
        }
    }

    fun send(context: Context, command: Command) {
        val receiver = _state.value.receiver ?: return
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
                withContext(Dispatchers.IO) { receiver.send(command) }
            } catch (e: IOException) {
                if (command == Command.Stop) finish(context, null)
                else _state.update { it.copy(message = "${receiver.name} isn't answering.") }
            }
        }
    }

    /** Stops everything, even if the receiver is still saving the video. */
    fun disconnect(context: Context) {
        val receiver = _state.value.receiver
        if (_state.value.casting && receiver != null) {
            scope.launch(Dispatchers.IO) { runCatching { receiver.send(Command.Stop) } }
        }
        finish(context, null)
        _state.update { it.copy(receiver = null) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun fail(message: String?) =
        _state.update { it.copy(busy = null, message = message ?: "Something went wrong.") }

    private fun finish(context: Context, message: String?) {
        watcher?.cancel()
        watcher = null
        media.stop()
        CastService.stop(context.applicationContext)
        _state.update {
            it.copy(casting = false, video = null, status = PlaybackStatus(), message = message ?: it.message)
        }
    }

    private fun watch(app: Context, receiver: ReceiverClient) {
        watcher?.cancel()
        watcher = scope.launch {
            var misses = 0
            var idle = 0
            var ended = 0
            while (isActive) {
                delay(1_000)
                try {
                    val status = withContext(Dispatchers.IO) { receiver.status() }
                    misses = 0
                    idle = if (status.state == PlayState.IDLE && !status.saving) idle + 1 else 0
                    ended = if (status.state == PlayState.ENDED && !status.saving) ended + 1 else 0
                    _state.update { it.copy(status = status) }
                    // Nothing left to share, so let the phone rest.
                    if (idle >= 2 || ended > 300) {
                        finish(app, null)
                        return@launch
                    }
                } catch (e: IOException) {
                    misses++
                    val quietFor = (System.nanoTime() - media.lastServedNanos) / 1_000_000_000
                    if (misses >= 5 && quietFor > 20) {
                        finish(app, "Lost the connection to ${receiver.name}.")
                        _state.update { it.copy(receiver = null) }
                        return@launch
                    }
                }
            }
        }
    }
}
