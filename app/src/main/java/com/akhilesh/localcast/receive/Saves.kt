package com.akhilesh.localcast.receive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import com.akhilesh.localcast.core.Incoming
import com.akhilesh.localcast.core.Transfer
import com.akhilesh.localcast.core.TransferState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SaveItem(
    val source: Incoming,
    val state: TransferState = TransferState.WAITING,
    val done: Long = 0,
    /** Why it failed. */
    val note: String = "",
    /** Where it is, once saved. */
    val uri: Uri? = null,
) {
    val folder = when (source.mime.substringBefore('/')) {
        "video" -> "Movies"
        "image" -> "Pictures"
        "audio" -> "Music"
        else -> "Download"
    } + "/LocalCast"
    val percent: Int get() = if (source.size > 0) (done * 100 / source.size).toInt().coerceIn(0, 100) else 0
    val active: Boolean get() = state == TransferState.WAITING || state == TransferState.SAVING
}

/** Everything this device was asked to keep, oldest first. [SaveService] works through it one by one. */
object Saves {
    private const val KEEP = 200
    private val _items = MutableStateFlow<List<SaveItem>>(emptyList())
    val items = _items.asStateFlow()

    fun find(url: String?) = _items.value.find { it.source.url == url }

    fun add(context: Context, source: Incoming) {
        val old = find(source.url)
        if (old != null && old.state != TransferState.FAILED) return
        _items.update { list -> (list.filter { it.source.url != source.url } + SaveItem(source)).let { trim(it) } }
        try {
            ContextCompat.startForegroundService(context, Intent(context, SaveService::class.java))
        } catch (e: IllegalStateException) {
            change(source.url) { it.copy(state = TransferState.FAILED, note = "Open LocalCast on the receiving device first.") }
        }
    }

    /** Hands out the next waiting item, marked as being saved. */
    @Synchronized
    fun takeNext(): SaveItem? {
        val next = _items.value.firstOrNull { it.state == TransferState.WAITING } ?: return null
        change(next.source.url) { it.copy(state = TransferState.SAVING) }
        return next
    }

    /** Only touches items that are still active, so a cancelled one stays cancelled. */
    fun change(url: String, block: (SaveItem) -> SaveItem) = _items.update { list ->
        list.map { if (it.source.url == url && it.active) block(it) else it }
    }

    fun cancel(urlPrefix: String = "") = _items.update { list ->
        list.map {
            if (it.active && it.source.url.startsWith(urlPrefix)) it.copy(state = TransferState.FAILED, note = "Cancelled") else it
        }
    }

    fun clearFinished() = _items.update { list -> list.filter { it.active } }

    fun transfers(): Map<String, Transfer> =
        _items.value.associate { it.source.url to Transfer(it.state, it.percent, it.note) }

    private fun trim(list: List<SaveItem>): List<SaveItem> {
        var extra = list.size - KEEP
        return if (extra <= 0) list else list.filter { it.active || extra-- <= 0 }
    }
}
