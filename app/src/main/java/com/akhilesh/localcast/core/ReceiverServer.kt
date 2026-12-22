package com.akhilesh.localcast.core

import java.util.concurrent.ConcurrentHashMap

/** Runs on the receiver. Accepts a sender that knows the code on screen, then takes its commands. */
class ReceiverServer(private val name: String, private val listener: Listener) {
    interface Listener {
        /** The code was used, so a new one must be shown. */
        fun onPaired(senderName: String, newCode: String)
        /** False when this device can't show a video right now. */
        fun onCast(cast: IncomingCast): Boolean
        fun onCommand(command: Command)
        fun status(): PlaybackStatus
    }

    private val server = HttpServer(::handle)
    private val sessions = ConcurrentHashMap<String, String>()

    @Volatile
    var code = PairInfo.randomCode()
        private set

    fun start() = server.start(PairInfo.DEFAULT_PORT)
    fun stop() = server.stop()

    private fun handle(request: HttpRequest): HttpResponse {
        if (request.path == "/pair" && request.method == "POST") return pair(request)
        val sender = sessions[request.headers["x-session"].orEmpty()]
            ?: return HttpResponse.error(403, "Not paired. Scan the QR code again.")
        return when ("${request.method} ${request.path}") {
            "GET /status" -> HttpResponse.form(listener.status().toForm())
            "POST /cast" -> cast(request, sender)
            "POST /control" -> {
                val command = Command.fromForm(request.form) ?: return HttpResponse.error(400, "Unknown command")
                listener.onCommand(command)
                HttpResponse.form()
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
        sessions[session] = sender
        code = PairInfo.randomCode()
        listener.onPaired(sender, code)
        return HttpResponse.form(mapOf("session" to session, "name" to name))
    }

    private fun cast(request: HttpRequest, sender: String): HttpResponse {
        val port = request.form["port"]?.toIntOrNull()
        val path = request.form["path"].orEmpty()
        if (port == null || port !in 1..65535 || !PATH.matches(path)) return HttpResponse.error(400, "Bad video address")
        // The host is always the device that asked, so a sender can't point us anywhere else.
        val host = request.remoteHost.let { if (':' in it) "[$it]" else it }
        val accepted = listener.onCast(
            IncomingCast(
                url = "http://$host:$port$path",
                title = request.form["title"].orEmpty().take(200).ifEmpty { "Video" },
                mime = request.form["mime"].orEmpty(),
                size = request.form["size"]?.toLongOrNull() ?: -1,
                from = sender,
            ),
        )
        return if (accepted) HttpResponse.form()
        else HttpResponse.error(409, "Open LocalCast on $name, then try again.")
    }

    private companion object {
        val PATH = Regex("${MediaServer.PATH_PREFIX}[A-Z0-9]+")
    }
}
