package com.akhilesh.localcast.core

import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Runs on the sender. Shows a web page to a phone or computer without the app, which then plays
 * and downloads what it is told to. The page asks for news about once a second.
 */
class BrowserShare(private val name: String, private val onJoined: (browser: String) -> Unit) {
    private class Item(val port: Int, val path: String, val title: String, val size: Long)

    private val server = HttpServer(handler = ::handle)
    private var session: String? = null
    val code = PairInfo.randomCode()

    private var video: Item? = null
    private val files = LinkedHashMap<String, Item>()
    private val commands = ConcurrentLinkedQueue<Command>()
    private var reported = PlaybackStatus()
    private var lastSeen = 0L

    fun start() = server.start(PairInfo.DEFAULT_PORT + 1)
    fun stop() = server.stop()

    @Synchronized
    fun play(port: Int, path: String, file: MediaFile) {
        requireOpen()
        commands.clear()
        video = Item(port, path, file.title, file.size)
        reported = PlaybackStatus(PlayState.LOADING)
    }

    @Synchronized
    fun offer(port: Int, path: String, file: MediaFile) {
        requireOpen()
        files[path] = Item(port, path, file.title, file.size)
    }

    @Synchronized
    fun withdrawFiles() = files.clear()

    @Synchronized
    fun send(command: Command) {
        requireOpen()
        if (command == Command.Stop) {
            video = null
            reported = PlaybackStatus()
        } else {
            commands += command
        }
    }

    /** [progress] tells how far each address has been downloaded. */
    @Synchronized
    fun status(progress: (path: String) -> Transfer?): PlaybackStatus {
        requireOpen()
        val transfers = files.keys.associateWith { progress(it) ?: Transfer(TransferState.WAITING) }.toMutableMap()
        video?.let { v -> progress(v.path)?.let { transfers[v.path] = it } }
        done = transfers.filterValues { it.state == TransferState.SAVED }.keys
        return reported.copy(transfers = transfers)
    }

    private var done: Set<String> = emptySet()

    val isOpen: Boolean
        @Synchronized get() = session != null && System.nanoTime() - lastSeen < 10_000_000_000

    private fun requireOpen() {
        if (!isOpen) throw IOException("The page isn't open")
    }

    private fun handle(request: HttpRequest): HttpResponse {
        if (request.method == "GET") {
            val page = WebPages.find(request.path, "receive.html") ?: return HttpResponse.error(404, "Not found")
            return MediaServer.respond(request, page)
        }
        return when ("${request.method} ${request.path}") {
            "POST /pair" -> pair(request)
            "POST /state" -> state(request)
            else -> HttpResponse.error(404, "Not found")
        }
    }

    private fun pair(request: HttpRequest): HttpResponse {
        val browser = request.form["name"].orEmpty().take(60).ifEmpty { "Browser" }
        val id = PairInfo.randomCode(26)
        synchronized(this) {
            if (session != null || request.form["code"] != code) {
                return HttpResponse.error(403, "That code has been used or is wrong. Show a new one in LocalCast and scan it.")
            }
            session = id
            lastSeen = System.nanoTime()
        }
        onJoined(browser)
        return HttpResponse.form(mapOf("session" to id, "name" to name))
    }

    @Synchronized
    private fun state(request: HttpRequest): HttpResponse {
        if (session == null || request.headers["x-session"] != session) {
            return HttpResponse.error(403, "Not connected. Scan the code again.")
        }
        lastSeen = System.nanoTime()
        // Ignore news about a video that has since been replaced.
        val now = video
        if (now != null && request.form["showing"] == now.path) {
            reported = PlaybackStatus.fromForm(request.form).copy(transfers = emptyMap())
            if (reported.state == PlayState.IDLE) video = null
        }
        val answer = linkedMapOf("name" to name)
        video?.let {
            answer["video"] = "${it.port}${it.path}"
            answer["title"] = it.title
        }
        files.values.forEach {
            answer["file:${it.port}${it.path}"] = "${if (it.path in done) 1 else 0}|${it.size}|${it.title}"
        }
        generateSequence { commands.poll() }.toList().takeIf { it.isNotEmpty() }?.let { list ->
            answer["commands"] = list.joinToString(",") {
                when (it) {
                    Command.Play -> "play"
                    Command.Pause -> "pause"
                    is Command.Seek -> "seek:${it.positionMs}"
                    Command.Stop -> "stop"
                }
            }
        }
        return HttpResponse.form(answer)
    }
}
