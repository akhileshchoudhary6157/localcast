package com.akhilesh.localcast.core

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Copies a video from the sender, carrying on from where it stopped if the Wi-Fi drops. */
object Resumable {
    fun download(
        url: String,
        out: OutputStream,
        retryDelayMs: Long = 2_000,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): Long {
        var done = 0L
        var total = -1L
        var failures = 0
        while (true) {
            val before = done
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (done > 0) connection.setRequestProperty("Range", "bytes=$done-")
                val status = connection.responseCode
                if (status == 404) throw RefusedException("The sender stopped sharing this video.")
                if (status != (if (done > 0) 206 else 200)) throw RefusedException("The sender can't resume this video.")
                if (done == 0L) total = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                val buffer = ByteArray(64 * 1024)
                connection.inputStream.use { input ->
                    while (true) {
                        if (isCancelled()) throw RefusedException("Cancelled")
                        val n = input.read(buffer)
                        if (n < 0) break
                        try {
                            out.write(buffer, 0, n)
                        } catch (e: IOException) {
                            throw RefusedException("Couldn't save. The storage may be full.")
                        }
                        done += n
                        onProgress(done, total)
                    }
                }
                if (total < 0 || done == total) return done
                throw IOException("Connection closed early")
            } catch (e: RefusedException) {
                throw e
            } catch (e: IOException) {
                failures = if (done > before) 1 else failures + 1
                if (failures >= 5) throw e
                Thread.sleep(retryDelayMs)
            } finally {
                connection.disconnect()
            }
        }
    }
}
