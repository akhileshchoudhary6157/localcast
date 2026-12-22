package com.akhilesh.localcast.core

import java.net.URLDecoder
import java.net.URLEncoder

/** Tiny key=value&key=value encoding used for every message between the two devices. */
object Form {
    fun encode(values: Map<String, String>): String =
        values.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    fun decode(text: String): Map<String, String> =
        text.split('&').filter { it.isNotEmpty() }.associate { part ->
            val i = part.indexOf('=')
            if (i < 0) dec(part) to "" else dec(part.substring(0, i)) to dec(part.substring(i + 1))
        }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}
