package com.akhilesh.localcast.core

enum class TransferState { WAITING, SAVING, SAVED, FAILED }

/** How far the receiver is with saving one file. */
data class Transfer(val state: TransferState, val percent: Int = 0, val note: String = "") {
    val active: Boolean get() = state == TransferState.WAITING || state == TransferState.SAVING

    fun encode() = "${state.name}|$percent|$note"

    companion object {
        fun decode(text: String): Transfer? {
            val parts = text.split('|', limit = 3)
            val state = TransferState.entries.find { it.name == parts[0] } ?: return null
            return Transfer(state, parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2).orEmpty())
        }
    }
}

enum class PlayState { IDLE, LOADING, PLAYING, PAUSED, ENDED, ERROR }

data class PlaybackStatus(
    val state: PlayState = PlayState.IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val error: String = "",
    /** What the receiver is saving, by the path it was offered at. */
    val transfers: Map<String, Transfer> = emptyMap(),
) {
    fun toForm() = mapOf(
        "state" to state.name, "position" to "$positionMs", "duration" to "$durationMs",
        "error" to error,
    ) + transfers.map { (path, transfer) -> TRANSFER + path to transfer.encode() }

    companion object {
        private const val TRANSFER = "file:"

        fun fromForm(f: Map<String, String>) = PlaybackStatus(
            PlayState.entries.find { it.name == f["state"] } ?: PlayState.IDLE,
            f["position"]?.toLongOrNull() ?: 0,
            f["duration"]?.toLongOrNull() ?: 0,
            f["error"].orEmpty(),
            f.filterKeys { it.startsWith(TRANSFER) }.mapNotNull { (key, value) ->
                Transfer.decode(value)?.let { key.removePrefix(TRANSFER) to it }
            }.toMap(),
        )
    }
}

sealed interface Command {
    data object Play : Command
    data object Pause : Command
    data object Stop : Command
    data class Seek(val positionMs: Long) : Command

    fun toForm(): Map<String, String> = when (this) {
        Play -> mapOf("action" to "play")
        Pause -> mapOf("action" to "pause")
        Stop -> mapOf("action" to "stop")
        is Seek -> mapOf("action" to "seek", "position" to "$positionMs")
    }

    companion object {
        fun fromForm(f: Map<String, String>): Command? = when (f["action"]) {
            "play" -> Play
            "pause" -> Pause
            "stop" -> Stop
            "seek" -> f["position"]?.toLongOrNull()?.takeIf { it >= 0 }?.let(::Seek)
            else -> null
        }
    }
}

/** A video the receiver was asked to play, or a file it was asked to keep. */
data class Incoming(
    val url: String,
    val title: String,
    val mime: String,
    val size: Long,
    val from: String,
)
