package com.akhilesh.localcast.core

enum class PlayState { IDLE, LOADING, PLAYING, PAUSED, ENDED, ERROR }

data class PlaybackStatus(
    val state: PlayState = PlayState.IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val saving: Boolean = false,
    val error: String = "",
) {
    fun toForm() = mapOf(
        "state" to state.name, "position" to "$positionMs", "duration" to "$durationMs",
        "saving" to "$saving", "error" to error,
    )

    companion object {
        fun fromForm(f: Map<String, String>) = PlaybackStatus(
            PlayState.entries.find { it.name == f["state"] } ?: PlayState.IDLE,
            f["position"]?.toLongOrNull() ?: 0,
            f["duration"]?.toLongOrNull() ?: 0,
            f["saving"] == "true",
            f["error"].orEmpty(),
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

/** A video the receiver was asked to play. */
data class IncomingCast(
    val url: String,
    val title: String,
    val mime: String,
    val size: Long,
    val from: String,
)
