package com.akhilesh.localcast.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HttpRequest(
    val method: String,
    val path: String,
    /** Header names are lower case. */
    val headers: Map<String, String>,
    val body: ByteArray,
    val remoteHost: String,
    val query: String = "",
) {
    val form: Map<String, String> by lazy { Form.decode(String(body)) }
}

class HttpResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    /** -1 when unknown. */
    val length: Long = 0,
    val body: (OutputStream) -> Unit = {},
) {
    companion object {
        fun form(values: Map<String, String> = emptyMap(), status: Int = 200): HttpResponse {
            val bytes = Form.encode(values).toByteArray()
            return HttpResponse(
                status,
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                bytes.size.toLong(),
            ) { it.write(bytes) }
        }

        fun text(text: String): HttpResponse {
            val bytes = text.toByteArray()
            return HttpResponse(
                200, mapOf("Content-Type" to "text/plain; charset=utf-8", "Cache-Control" to "no-store"), bytes.size.toLong(),
            ) { it.write(bytes) }
        }

        fun error(status: Int, message: String) = form(mapOf("error" to message), status)
    }
}

/** Minimal HTTP/1.1 server for the local network. One request per connection. */
class HttpServer(
    /** How many bytes a request may carry, decided from its path and headers before any are read. */
    private val maxBody: (path: String, headers: Map<String, String>) -> Int = { _, _ -> SMALL_BODY },
    private val handler: (HttpRequest) -> HttpResponse,
) {
    private var serverSocket: ServerSocket? = null
    private var workers: ExecutorService? = null
    private val open = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    val port: Int get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun start(preferredPort: Int = 0): Int {
        serverSocket?.let { return it.localPort }
        val socket = try {
            bind(preferredPort)
        } catch (e: IOException) {
            bind(0)
        }
        val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue())
        serverSocket = socket
        workers = pool
        thread(name = "http-accept", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    if (socket.isClosed) break
                    Thread.sleep(50)
                    continue
                }
                open.add(client)
                try {
                    pool.execute { serve(client) }
                } catch (e: RuntimeException) {
                    close(client)
                }
            }
        }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        serverSocket?.close()
        serverSocket = null
        open.toList().forEach(::close)
        workers?.shutdownNow()
        workers = null
    }

    private fun bind(port: Int) = ServerSocket().apply {
        reuseAddress = true
        try {
            bind(InetSocketAddress(port))
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun close(socket: Socket) {
        open.remove(socket)
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
            val request = try {
                read(input, socket)
            } catch (e: IllegalArgumentException) {
                write(output, HttpResponse.error(400, "Bad request"), true)
                return
            } ?: return
            val response = try {
                handler(request)
            } catch (e: IllegalArgumentException) {
                HttpResponse.error(400, "Bad request")
            } catch (e: Exception) {
                HttpResponse.error(500, e.message ?: "Something went wrong")
            }
            write(output, response, request.method != "HEAD")
        } catch (_: IOException) {
            // The other side went away, which is normal when a player seeks or closes.
        } finally {
            close(socket)
        }
    }

    private fun read(input: InputStream, socket: Socket): HttpRequest? {
        val first = readLine(input) ?: return null
        val parts = first.split(' ')
        require(parts.size == 3)
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            require(headers.size < 64)
            val i = line.indexOf(':')
            require(i > 0)
            headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val length = headers["content-length"]?.let { requireNotNull(it.toIntOrNull()) } ?: 0
        val path = parts[1].substringBefore('?')
        require(length in 0..maxBody(path, headers))
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return null
            read += n
        }
        return HttpRequest(
            method = parts[0],
            path = path,
            headers = headers,
            body = body,
            query = parts[1].substringAfter('?', ""),
            remoteHost = socket.inetAddress.hostAddress.orEmpty().substringBefore('%'),
        )
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            require(sb.length < MAX_LINE)
            sb.append(c.toChar())
        }
    }

    private fun write(output: OutputStream, response: HttpResponse, withBody: Boolean) {
        val head = StringBuilder("HTTP/1.1 ${response.status} ${REASONS[response.status] ?: "Status"}\r\n")
        response.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        if (response.length >= 0) head.append("Content-Length: ${response.length}\r\n")
        else head.append("Transfer-Encoding: chunked\r\n")
        head.append("Connection: close\r\n\r\n")
        output.write(head.toString().toByteArray())
        if (withBody) {
            if (response.length >= 0) {
                response.body(output)
            } else {
                // Chunks have an explicit end, so a dropped connection can't pass for a finished file.
                response.body(Chunks(output))
                output.write("0\r\n\r\n".toByteArray())
            }
        }
        output.flush()
    }

    private class Chunks(private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            out.write("${len.toString(16)}\r\n".toByteArray())
            out.write(b, off, len)
            out.write("\r\n".toByteArray())
        }
    }

    companion object {
        const val SMALL_BODY = 16 * 1024
        private const val MAX_CONNECTIONS = 32
        private const val MAX_LINE = 8 * 1024
        private val REASONS = mapOf(
            200 to "OK", 206 to "Partial Content", 400 to "Bad Request", 403 to "Forbidden",
            404 to "Not Found", 405 to "Method Not Allowed", 409 to "Conflict",
            416 to "Range Not Satisfiable", 500 to "Internal Server Error",
        )
    }
}
