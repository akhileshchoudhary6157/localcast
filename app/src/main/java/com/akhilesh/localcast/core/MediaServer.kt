package com.akhilesh.localcast.core

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** A video or other file on the sender. */
interface MediaFile {
    val title: String
    val mime: String
    /** -1 when unknown. */
    val size: Long
    fun open(offset: Long): InputStream
}

/** Runs on the sender. Serves only what was cast or sent, each at an unguessable address. */
class MediaServer {
    private val files = ConcurrentHashMap<String, MediaFile>()
    private val server = HttpServer(::handle)

    /** When bytes last went out, from System.nanoTime(). */
    @Volatile
    var lastServedNanos: Long = System.nanoTime()
        private set

    fun start() = server.start()

    fun stop() {
        server.stop()
        files.clear()
    }

    fun add(file: MediaFile): String {
        val path = PATH_PREFIX + PairInfo.randomCode(26)
        files[path] = file
        return path
    }

    private fun handle(request: HttpRequest): HttpResponse {
        val file = files[request.path] ?: return HttpResponse.error(404, "File not found")
        if (request.method != "GET" && request.method != "HEAD") return HttpResponse.error(405, "Not allowed")
        val headers = mutableMapOf("Content-Type" to file.mime, "Cache-Control" to "no-store")
        if (file.size < 0) return HttpResponse(200, headers, -1) { out -> copy(file, 0, Long.MAX_VALUE, out) }

        headers["Accept-Ranges"] = "bytes"
        return when (val range = ByteRange.parse(request.headers["range"], file.size)) {
            ByteRange.Whole -> HttpResponse(200, headers, file.size) { out -> copy(file, 0, file.size, out) }
            ByteRange.Unsatisfiable ->
                HttpResponse(416, headers + ("Content-Range" to "bytes */${file.size}"))
            is ByteRange.Part -> {
                val r = range.range
                headers["Content-Range"] = "bytes ${r.start}-${r.end}/${file.size}"
                HttpResponse(206, headers, r.length) { out -> copy(file, r.start, r.length, out) }
            }
        }
    }

    private fun copy(file: MediaFile, offset: Long, length: Long, out: java.io.OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var left = length
        file.open(offset).use { input ->
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) {
                    if (length == Long.MAX_VALUE) return
                    throw IOException("File ended early")
                }
                out.write(buffer, 0, n)
                lastServedNanos = System.nanoTime()
                left -= n
            }
        }
    }

    companion object {
        const val PATH_PREFIX = "/v/"
    }
}
