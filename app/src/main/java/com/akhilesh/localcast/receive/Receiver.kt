package com.akhilesh.localcast.receive

import android.content.Context
import com.akhilesh.localcast.LocalNetwork
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.IncomingCast
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.ReceiverServer
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

data class ReceiveState(
    /** Null while there is no local network. */
    val pairing: PairInfo? = null,
    val senderName: String? = null,
)

/** The receiving half of the app. */
object Receiver : ReceiverServer.Listener {
    private val _state = MutableStateFlow(ReceiveState())
    val state = _state.asStateFlow()

    private val _cast = MutableStateFlow<IncomingCast?>(null)
    val cast = _cast.asStateFlow()

    private val _commands =
        MutableSharedFlow<Command>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val commands = _commands.asSharedFlow()

    /** Kept up to date by the player. */
    @Volatile
    var playback = PlaybackStatus()

    /** How many of our receiving screens are visible. A video can only start while one is. */
    val visibleScreens = AtomicInteger()

    private var server: ReceiverServer? = null
    private var name = ""

    /** Starts listening if needed, and keeps the QR code right when the network changes. */
    @Synchronized
    fun listen(context: Context) {
        val running = server ?: run {
            name = LocalNetwork.deviceName(context)
            ReceiverServer(name, this).also { server = it }
        }
        val port = try {
            running.start()
        } catch (e: IOException) {
            return
        }
        val hosts = LocalNetwork.addresses()
        _state.update {
            it.copy(pairing = if (hosts.isEmpty()) null else PairInfo(hosts, port, running.code, name))
        }
    }

    @Synchronized
    fun stopListening() {
        server?.stop()
        server = null
        _state.value = ReceiveState()
        _cast.value = null
        playback = PlaybackStatus()
    }

    /** The player closed. Only clears [closed], in case another video has just arrived. */
    fun playerClosed(closed: IncomingCast?) {
        if (_cast.compareAndSet(closed, null)) playback = PlaybackStatus()
    }

    override fun onPaired(senderName: String, newCode: String) = _state.update {
        it.copy(pairing = it.pairing?.copy(code = newCode), senderName = senderName)
    }

    override fun onCast(cast: IncomingCast): Boolean {
        if (visibleScreens.get() == 0) return false
        playback = PlaybackStatus(PlayState.LOADING)
        _cast.value = cast
        return true
    }

    override fun onCommand(command: Command) {
        // Before the player is up there is nobody to hear a stop, so take the video back here.
        if (command == Command.Stop && _commands.subscriptionCount.value == 0) playerClosed(_cast.value)
        _commands.tryEmit(command)
    }

    override fun status() = playback.copy(saving = SaveService.state.value is SaveState.Saving)
}
