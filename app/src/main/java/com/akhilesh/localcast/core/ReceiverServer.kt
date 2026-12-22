package com.akhilesh.localcast.core

import java.util.concurrent.ConcurrentHashMap

/** Runs on the receiver. Accepts a sender that knows the code on screen, then takes its commands. */
class ReceiverServer(
    private val name: String,
    private val listener: Listener,
) {
    interface Listener {
        /** The code was used, so a new one must be shown. */
        fun onPaired(senderName: String, newCode: String)
        /** False when this device can't show a video right now. */
        fun onCast(cast: Incoming): Boolean
        /** Null when the file will be saved, otherwise why not, in words for the sender. */
        fun onFile(file: Incoming): String?
        /** The sender no longer shares anything at addresses starting with this. */
        fun onCancelFiles(urlPrefix: String)
        fun onCommand(command: Command)
        fun status(): PlaybackStatus
        /** Everything being saved, by full address. */
        fun transfers(): Map<String, Transfer>
    }

    private class Session(val sender: String) {
        /** Set once a web page with this session has offered something. */
        val browser = BrowserFiles()
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val server = HttpServer(
        maxBody = { path, headers ->
            val known = headers["x-session"]?.let(sessions::containsKey) == true
            if (known && path.startsWith(CHUNK)) BrowserFiles.CHUNK_SIZE else HttpServer.SMALL_BODY
        },
        handler = ::handle,
    )
    /** Hands files that live in a browser to our own player and saver, as if another phone had sent them. */
    private val browserMedia = MediaServer()

    @Volatile
    var code = PairInfo.randomCode()
        private set

    fun start() = server.start(PairInfo.DEFAULT_PORT)
    fun stop() {
        server.stop()
        browserMedia.stop()
        sessions.values.forEach { it.browser.reset() }
    }

    private fun handle(request: HttpRequest): HttpResponse {
        if (request.path == "/pair" && request.method == "POST") return pair(request)
        if (request.method == "GET") WebPages.find(request.path, "send.html")?.let { return MediaServer.respond(request, it) }
        val session = sessions[request.headers["x-session"].orEmpty()]
            ?: return HttpResponse.error(403, "Not paired. Scan the QR code again.")
        val sender = session.sender
        if (request.path.startsWith("/web/")) return browser(request, session)
        return when ("${request.method} ${request.path}") {
            "GET /status" -> {
                val prefix = origin(request)
                val mine = listener.transfers().filterKeys { it.startsWith(prefix) || it in session.browser.urls }.mapKeys { (url, _) ->
                    MediaServer.PATH_PREFIX + url.substringAfter(MediaServer.PATH_PREFIX)
                }
                HttpResponse.form(listener.status().copy(transfers = mine).toForm())
            }
            "POST /cast" -> {
                val cast = incoming(request, sender) ?: return HttpResponse.error(400, "Bad video address")
                if (listener.onCast(cast)) HttpResponse.form()
                else HttpResponse.error(409, "Open LocalCast on $name, then try again.")
            }
            "POST /file" -> {
                val file = incoming(request, sender) ?: return HttpResponse.error(400, "Bad file address")
                val problem = listener.onFile(file)
                if (problem == null) HttpResponse.form() else HttpResponse.error(409, problem)
            }
            "POST /cancel" -> {
                if (session.browser.urls.isEmpty()) listener.onCancelFiles(origin(request))
                else session.browser.urls.forEach(listener::onCancelFiles)
                HttpResponse.form()
            }
            "POST /control" -> {
                val command = Command.fromForm(request.form) ?: return HttpResponse.error(400, "Unknown command")
                listener.onCommand(command)
                HttpResponse.form()
            }
            else -> HttpResponse.error(404, "Not found")
        }
    }

    /** Requests only the web page makes. */
    private fun browser(request: HttpRequest, session: Session): HttpResponse {
        val files = session.browser
        if (request.method == "GET" && request.path == "/web/need") {
            return HttpResponse.text(files.awaitNeeds(20_000).joinToString("\n") { "${it.id},${it.key},${it.start},${it.end}" })
        }
        if (request.method != "POST") return HttpResponse.error(405, "Not allowed")
        if (request.path.startsWith(CHUNK)) {
            files.deliver(request.path.removePrefix(CHUNK), request.body)
            return HttpResponse.form()
        }
        val form = request.form
        return when (request.path) {
            "/web/play", "/web/file" -> {
                val size = form["size"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return HttpResponse.error(400, "Bad size")
                val key = form["key"]?.takeIf { KEY.matches(it) } ?: return HttpResponse.error(400, "Bad key")
                val title = form["title"].orEmpty().take(200).ifEmpty { "Untitled" }
                val mime = form["mime"].orEmpty().take(100)
                val path = browserMedia.add(files.file(key, title, mime, size))
                val item = Incoming("http://127.0.0.1:${browserMedia.start()}$path", title, mime, size, session.sender)
                val problem =
                    if (request.path == "/web/file") listener.onFile(item)
                    else if (listener.onCast(item)) null
                    else "Open LocalCast on $name, then try again."
                if (problem != null) return HttpResponse.error(409, problem)
                files.urls += item.url
                HttpResponse.form(mapOf("path" to path))
            }
            "/web/fail" -> {
                files.fail(form["id"].orEmpty())
                HttpResponse.form()
            }
            // The page was reloaded, so it no longer has the files it offered.
            "/web/reset" -> {
                files.urls.forEach(listener::onCancelFiles)
                files.reset()
                HttpResponse.form(mapOf("name" to name))
            }
            else -> HttpResponse.error(404, "Not found")
        }
    }

    @Synchronized
    private fun pair(request: HttpRequest): HttpResponse {
        if (request.form["code"] != code) {
            return HttpResponse.error(403, "That code has expired. Scan the QR code on the receiver again.")
        }
        val sender = request.form["name"].orEmpty().take(60).ifEmpty { "Phone" }
        val session = PairInfo.randomCode(26)
        sessions[session] = Session(sender)
        code = PairInfo.randomCode()
        listener.onPaired(sender, code)
        return HttpResponse.form(mapOf("session" to session, "name" to name))
    }

    /** The host is always the device that asked, so a sender can't point us anywhere else. */
    private fun origin(request: HttpRequest) =
        "http://" + request.remoteHost.let { if (':' in it) "[$it]" else it } + ":"

    private fun incoming(request: HttpRequest, sender: String): Incoming? {
        val port = request.form["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val path = request.form["path"].orEmpty()
        if (!PATH.matches(path)) return null
        return Incoming(
            url = "${origin(request)}$port$path",
            title = request.form["title"].orEmpty().take(200).ifEmpty { "Untitled" },
            mime = request.form["mime"].orEmpty(),
            size = request.form["size"]?.toLongOrNull() ?: -1,
            from = sender,
        )
    }

    private companion object {
        const val CHUNK = "/web/chunk/"
        val KEY = Regex("[a-zA-Z0-9]{1,20}")
        val PATH = Regex("${MediaServer.PATH_PREFIX}[A-Z0-9]+")
    }
}
