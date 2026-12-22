package com.akhilesh.localcast.send

import com.akhilesh.localcast.core.BrowserShare
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.ReceiverClient
import com.akhilesh.localcast.core.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A device that can play what we send. Every call throws IOException when it can't be reached. */
interface Target {
    val name: String
    val takesFiles: Boolean
    /** Files wait there until someone downloads them. */
    val needsTap: Boolean get() = false
    /** How long it may be silent before the connection counts as lost. */
    val patienceSeconds: Long get() = 20
    /** What to do after losing it. */
    val reconnectHint: String
    suspend fun cast(port: Int, path: String, file: PhoneFile)
    suspend fun sendFile(port: Int, path: String, file: PhoneFile)
    suspend fun cancelFiles()
    suspend fun send(command: Command)
    suspend fun status(): PlaybackStatus
    fun close()
}

/** Another device running this app. */
class AppTarget(private val client: ReceiverClient) : Target {
    override val name get() = client.name
    override val takesFiles get() = true
    override val reconnectHint get() = "Open Receive on it and scan the new code."
    override suspend fun cast(port: Int, path: String, file: PhoneFile) = io { client.cast(port, path, file) }
    override suspend fun sendFile(port: Int, path: String, file: PhoneFile) = io { client.sendFile(port, path, file) }
    override suspend fun cancelFiles() = io { client.cancelFiles() }
    override suspend fun send(command: Command) = io { client.send(command) }
    override suspend fun status() = io { client.status() }
    override fun close() = Unit

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}

/** A web page open on a phone or computer without the app. */
class BrowserTarget(
    private val share: BrowserShare,
    override val name: String,
    private val progress: (path: String) -> Transfer?,
) : Target {
    override val takesFiles get() = true
    override val needsTap get() = true
    // An iPhone pauses the page when its screen turns off, which doesn't mean it's gone.
    override val patienceSeconds get() = 600L
    override val reconnectHint get() = "Open the page there again with a new code."

    override suspend fun cast(port: Int, path: String, file: PhoneFile) {
        awaitPage()
        share.play(port, path, file)
    }

    override suspend fun sendFile(port: Int, path: String, file: PhoneFile) {
        awaitPage()
        share.offer(port, path, file)
    }

    override suspend fun cancelFiles() = share.withdrawFiles()
    override suspend fun send(command: Command) = share.send(command)
    override suspend fun status() = share.status(progress)
    override fun close() = share.stop()

    /** After a while in the background the page needs a moment to be heard again. */
    private suspend fun awaitPage() {
        repeat(20) {
            if (share.isOpen) return
            delay(300)
        }
    }
}
