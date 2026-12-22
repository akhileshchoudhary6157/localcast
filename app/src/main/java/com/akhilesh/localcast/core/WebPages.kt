package com.akhilesh.localcast.core

import java.io.ByteArrayInputStream
import java.io.InputStream

/** The web pages for phones and computers without the app, packed inside it. */
object WebPages {
    private class Page(override val mime: String, private val bytes: ByteArray) : MediaFile {
        override val title = ""
        override val size = bytes.size.toLong()
        override fun open(offset: Long): InputStream = ByteArrayInputStream(bytes).apply { skip(offset) }
    }

    private val loaded = HashMap<String, MediaFile>()

    /** [home] is the page shown at "/". */
    fun find(path: String, home: String): MediaFile? = when (path) {
        "/" -> load(home, "text/html;charset=utf-8")
        "/style.css" -> load("style.css", "text/css;charset=utf-8")
        "/common.js" -> load("common.js", "text/javascript;charset=utf-8")
        "/awake.mp4" -> load("awake.mp4", "video/mp4")
        else -> null
    }

    @Synchronized
    private fun load(name: String, mime: String): MediaFile = loaded.getOrPut(name) {
        val stream = checkNotNull(WebPages::class.java.getResourceAsStream("/web/$name")) { "Missing $name" }
        Page(mime, stream.use { it.readBytes() })
    }
}
