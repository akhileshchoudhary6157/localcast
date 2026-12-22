package com.akhilesh.localcast.send

import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.PlaybackStatus
import com.akhilesh.localcast.core.ReceiverClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A device that can play what we send. Every call throws IOException when it can't be reached. */
interface Target {
    val name: String
    val takesFiles: Boolean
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
    override suspend fun cast(port: Int, path: String, file: PhoneFile) = io { client.cast(port, path, file) }
    override suspend fun sendFile(port: Int, path: String, file: PhoneFile) = io { client.sendFile(port, path, file) }
    override suspend fun cancelFiles() = io { client.cancelFiles() }
    override suspend fun send(command: Command) = io { client.send(command) }
    override suspend fun status() = io { client.status() }
    override fun close() = Unit

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
