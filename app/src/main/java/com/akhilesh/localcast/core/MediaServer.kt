package com.akhilesh.localcast.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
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
    private val saves = ConcurrentHashMap<String, Transfer>()
    private val server = HttpServer(handler = ::handle)

    /** When bytes last went out, from System.nanoTime(). */
    @Volatile
    var lastServedNanos: Long = System.nanoTime()
        private set

    fun start() = server.start()

    fun stop() {
        server.stop()
        files.clear()
        saves.clear()
    }

    fun add(file: MediaFile): String {
        val path = PATH_PREFIX + PairInfo.randomCode(26)
        files[path] = file
        return path
    }

    /** Files fetched with "?save", for browsers that can't tell us themselves how far they are. */
    fun saved(path: String): Transfer? = saves[path]

    private fun handle(request: HttpRequest): HttpResponse {
        val file = files[request.path] ?: return HttpResponse.error(404, "File not found")
        val save = request.query == "save" && request.method == "GET"
        return respond(request, file, download = request.query == "save") { sent ->
            lastServedNanos = System.nanoTime()
            if (save) note(request.path, file.size, sent)
        }
    }

    private fun note(path: String, size: Long, sent: Long) {
        if (saves[path]?.state == TransferState.SAVED) return
        saves[path] = if (sent == DONE || sent == size) Transfer(TransferState.SAVED, 100)
        else Transfer(TransferState.SAVING, if (size > 0) (sent * 100 / size).toInt() else 0)
    }

    companion object {
        const val PATH_PREFIX = "/v/"
        /** Reported once a file of unknown size, or an empty one, has gone out whole. */
        private const val DONE = -1L

        /** Answers with all of [file] or the part asked for. [onSent] gets the position reached in the file. */
        fun respond(
            request: HttpRequest, file: MediaFile, download: Boolean = false, onSent: (Long) -> Unit = {},
        ): HttpResponse {
            if (request.method != "GET" && request.method != "HEAD") return HttpResponse.error(405, "Not allowed")
            val mime = file.mime.filter { it > ' ' && it < '\u007f' }.ifEmpty { "application/octet-stream" }
            val headers = mutableMapOf("Content-Type" to mime, "Cache-Control" to "no-store")
            if (download) {
                val name = URLEncoder.encode(file.title, "UTF-8").replace("+", "%20")
                headers["Content-Disposition"] = "attachment; filename*=UTF-8''$name"
            }
            if (file.size < 0) {
                return HttpResponse(200, headers, -1) { out ->
                    copy(file, 0, Long.MAX_VALUE, out, onSent)
                    onSent(DONE)
                }
            }
            headers["Accept-Ranges"] = "bytes"
            return when (val range = ByteRange.parse(request.headers["range"], file.size)) {
                ByteRange.Whole -> HttpResponse(200, headers, file.size) { out ->
                    copy(file, 0, file.size, out, onSent)
                    if (file.size == 0L) onSent(DONE)
                }
                ByteRange.Unsatisfiable ->
                    HttpResponse(416, headers + ("Content-Range" to "bytes */${file.size}"))
                is ByteRange.Part -> {
                    val r = range.range
                    headers["Content-Range"] = "bytes ${r.start}-${r.end}/${file.size}"
                    HttpResponse(206, headers, r.length) { out -> copy(file, r.start, r.length, out, onSent) }
                }
            }
        }

        private fun copy(file: MediaFile, offset: Long, length: Long, out: OutputStream, onSent: (Long) -> Unit) {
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
                    left -= n
                    onSent(offset + length - left)
                }
            }
        }
    }
}
