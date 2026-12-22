package com.akhilesh.localcast.core

import java.io.IOException
import java.io.InputStream
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Reads files that are in someone's browser. A browser can't be connected to, so the page keeps asking
 * what is needed and posts those pieces. That way a long video starts at once, and seeking works.
 */
class BrowserFiles {
    /** One piece of a file. [end] is inclusive. */
    class Need(val id: String, val key: String, val start: Long, val end: Long) {
        val answer = CompletableFuture<ByteArray>()
    }

    /** Addresses of everything this browser offered. */
    val urls: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val queue = LinkedBlockingQueue<Need>()
    private val pending = ConcurrentHashMap<String, Need>()

    fun file(key: String, title: String, mime: String, size: Long): MediaFile = object : MediaFile {
        override val title = title
        override val mime = mime
        override val size = size
        override fun open(offset: Long): InputStream = Reader(key, offset, size)
    }

    /** Waits for something to be needed. Empty when nothing was, and the page should ask again. */
    fun awaitNeeds(timeoutMs: Long): List<Need> {
        val first = queue.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return emptyList()
        val needs = mutableListOf(first)
        queue.drainTo(needs, AHEAD)
        return needs.filter { pending.containsKey(it.id) }
    }

    fun deliver(id: String, bytes: ByteArray) {
        val need = pending.remove(id) ?: return
        if (bytes.size.toLong() == need.end - need.start + 1) need.answer.complete(bytes)
        else need.answer.completeExceptionally(IOException("Wrong amount of data"))
    }

    fun fail(id: String) {
        pending.remove(id)?.answer?.completeExceptionally(IOException("The browser can't read the file"))
    }

    fun reset() {
        queue.clear()
        urls.clear()
        pending.keys.toList().forEach(::fail)
    }

    private inner class Reader(private val key: String, private var next: Long, private val size: Long) : InputStream() {
        private val ahead = ArrayDeque<Need>()
        private var chunk = ByteArray(0)
        private var used = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (used == chunk.size) {
                while (ahead.size < AHEAD && next < size) ask()
                val need = ahead.poll() ?: return -1
                chunk = try {
                    need.answer.get(ANSWER_SECONDS, TimeUnit.SECONDS)
                } catch (e: ExecutionException) {
                    throw IOException(e.cause?.message)
                } catch (e: TimeoutException) {
                    throw IOException("The browser stopped answering")
                } finally {
                    pending.remove(need.id)
                }
                used = 0
            }
            val n = minOf(len, chunk.size - used)
            System.arraycopy(chunk, used, b, off, n)
            used += n
            return n
        }

        private fun ask() {
            val end = minOf(next + CHUNK_SIZE, size) - 1
            val need = Need(PairInfo.randomCode(12), key, next, end)
            pending[need.id] = need
            ahead += need
            queue += need
            next = end + 1
        }

        override fun close() {
            ahead.forEach {
                pending.remove(it.id)
                queue.remove(it)
            }
            ahead.clear()
        }
    }

    companion object {
        const val CHUNK_SIZE = 1024 * 1024
        /** Pieces asked for at once. Browsers open at most six connections, and other requests need some. */
        private const val AHEAD = 3
        private const val ANSWER_SECONDS = 25L
    }
}
