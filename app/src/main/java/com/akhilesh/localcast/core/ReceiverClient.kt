package com.akhilesh.localcast.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The receiver answered, but said no. The message is meant for the person. */
class RefusedException(message: String) : IOException(message)

/** Runs on the sender. All calls block, so use them off the main thread. */
class ReceiverClient private constructor(private val base: String, private val session: String, val name: String) {

    fun cast(port: Int, path: String, file: MediaFile) {
        call("$base/cast", session, describe(port, path, file))
    }

    fun sendFile(port: Int, path: String, file: MediaFile) {
        call("$base/file", session, describe(port, path, file))
    }

    fun cancelFiles() {
        call("$base/cancel", session, emptyMap())
    }

    private fun describe(port: Int, path: String, file: MediaFile) = mapOf(
        "port" to "$port", "path" to path, "title" to file.title,
        "mime" to file.mime, "size" to "${file.size}",
    )

    fun send(command: Command) {
        call("$base/control", session, command.toForm())
    }

    fun status() = PlaybackStatus.fromForm(call("$base/status", session, null))

    companion object {
        /** Tries each address of the receiver until one answers. */
        fun pair(info: PairInfo, senderName: String): ReceiverClient {
            var failure: IOException? = null
            for (host in info.hosts) {
                val base = "http://$host:${info.port}"
                try {
                    val reply = call("$base/pair", "", mapOf("code" to info.code, "name" to senderName))
                    val session = reply["session"] ?: throw IOException("Unexpected answer")
                    return ReceiverClient(base, session, reply["name"].orEmpty().ifEmpty { host })
                } catch (e: RefusedException) {
                    throw e
                } catch (e: IOException) {
                    failure = e
                }
            }
            throw failure ?: IOException("No address")
        }

        private fun call(url: String, session: String, form: Map<String, String>?): Map<String, String> {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 4_000
                connection.readTimeout = 6_000
                connection.setRequestProperty("X-Session", session)
                if (form != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    connection.outputStream.use { it.write(Form.encode(form).toByteArray()) }
                }
                val status = connection.responseCode
                val stream = if (status < 400) connection.inputStream else connection.errorStream
                val reply = Form.decode(stream?.use { String(it.readBytes()) }.orEmpty())
                if (status >= 400) throw RefusedException(reply["error"] ?: "The receiver answered with error $status")
                return reply
            } catch (e: IllegalArgumentException) {
                throw IOException("Unexpected answer", e)
            } finally {
                connection.disconnect()
            }
        }
    }
}
