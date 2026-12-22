package com.akhilesh.localcast.core

import java.security.SecureRandom

/** What the receiver's QR code contains. */
data class PairInfo(val hosts: List<String>, val port: Int, val code: String, val name: String = "") {

    /**
     * A web address, so that a phone without the app (an iPhone, say) can open it with its own camera.
     * Everything after # stays on that phone and is never sent or logged.
     */
    fun toQrText() = "http://${hosts.first()}:$port/#" + Form.encode(
        mapOf("c" to code, "n" to name) + if (hosts.size > 1) mapOf("h" to hosts.joinToString(",")) else emptyMap(),
    )

    /** What someone types into a browser. */
    val webAddress: String get() = "http://${hosts.first()}:$port"

    companion object {
        const val DEFAULT_PORT = 8765
        /** Codes shown by versions 1 and 2. */
        private const val OLD_PREFIX = "localcast://pair?"
        private val WEB = Regex("""http://([0-9.]+):([0-9]+)/#(.*)""")

        /** No 0/O or 1/I, so the code is easy to read off a TV and type. */
        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private val random = SecureRandom()
        private val HOST = Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")

        fun randomCode(length: Int = 8) =
            String(CharArray(length) { ALPHABET[random.nextInt(ALPHABET.length)] })

        fun fromQrText(text: String): PairInfo? {
            val values = try {
                val web = WEB.matchEntire(text)
                if (web != null) {
                    val (host, port, rest) = web.destructured
                    mapOf("h" to host, "p" to port) + Form.decode(rest)
                } else if (text.startsWith(OLD_PREFIX)) {
                    Form.decode(text.removePrefix(OLD_PREFIX))
                } else {
                    return null
                }
            } catch (e: IllegalArgumentException) {
                return null
            }
            val hosts = values["h"].orEmpty().split(',').filter(HOST::matches)
            val port = values["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val code = values["c"]?.takeIf { it.isNotEmpty() } ?: return null
            return if (hosts.isEmpty()) null else PairInfo(hosts, port, code, values["n"].orEmpty())
        }

        /** Address and code typed by hand, for a sender without a camera. */
        fun fromTyped(address: String, code: String): PairInfo? {
            val host = address.trim().substringBefore(':')
            val port = if (':' in address) address.trim().substringAfter(':').toIntOrNull() else DEFAULT_PORT
            val clean = code.uppercase().filter { it.isLetterOrDigit() }
            if (!HOST.matches(host) || port == null || port !in 1..65535 || clean.isEmpty()) return null
            return PairInfo(listOf(host), port, clean)
        }
    }
}
