package com.akhilesh.localcast.core

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import kotlin.random.Random

class CoreTest {
    private val bytes = Random(1).nextBytes(3_000_000)

    private inner class FakeFile(var failOnceAt: Int = -1, sizeKnown: Boolean = true) : MediaFile {
        override val title = "Trip & fun = यात्रा.mp4"
        override val mime = "video/mp4"
        override val size = if (sizeKnown) bytes.size.toLong() else -1
        override fun open(offset: Long): InputStream {
            val inner = ByteArrayInputStream(bytes).apply { skip(offset) }
            val limit = failOnceAt.also { failOnceAt = -1 }
            if (limit < 0) return inner
            return object : InputStream() {
                var n = 0
                override fun read() = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (n >= limit) throw IOException("Wi-Fi dropped")
                    return inner.read(b, off, len).also { n += it }
                }
            }
        }
    }

    private val casts = mutableListOf<Incoming>()
    private val commands = mutableListOf<Command>()
    private var ready = true
    private val files = mutableListOf<Incoming>()
    private val cancelled = mutableListOf<String>()
    private var refusal: String? = null
    private var transfers = emptyMap<String, Transfer>()
    private var current = PlaybackStatus()
    private val receiver = ReceiverServer("Living room TV", object : ReceiverServer.Listener {
        override fun onPaired(senderName: String, newCode: String) = Unit
        override fun onCast(cast: Incoming) = ready.also { if (it) casts += cast }
        override fun onCommand(command: Command) { commands += command }
        override fun onFile(file: Incoming) = refusal.also { if (it == null) files += file }
        override fun onCancelFiles(urlPrefix: String) { cancelled += urlPrefix }
        override fun status() = current
        override fun transfers() = transfers
    })
    private val media = MediaServer()

    @After fun tearDown() { receiver.stop(); media.stop() }

    private fun pairInfo() = PairInfo(listOf("127.0.0.1"), receiver.start(), receiver.code)

    private fun get(url: String, range: String? = null, method: String = "GET") =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            range?.let { setRequestProperty("Range", it) }
        }

    @Test fun rangeHeader() {
        fun part(a: Long, b: Long) = ByteRange.Part(ByteRange(a, b))
        assertEquals(ByteRange.Whole, ByteRange.parse(null, 100))
        assertEquals(part(0, 99), ByteRange.parse("bytes=0-", 100))
        assertEquals(part(10, 19), ByteRange.parse("bytes=10-19", 100))
        assertEquals(part(90, 99), ByteRange.parse("bytes=90-500", 100))
        assertEquals(part(95, 99), ByteRange.parse("bytes=-5", 100))
        assertEquals(ByteRange.Unsatisfiable, ByteRange.parse("bytes=100-", 100))
        assertEquals(ByteRange.Whole, ByteRange.parse("bytes=0-1,5-6", 100))
        assertEquals(ByteRange.Whole, ByteRange.parse("junk", 100))
    }

    @Test fun qrRoundTrip() {
        val info = PairInfo(listOf("192.168.1.5", "10.0.0.2"), 8765, "ABCD2345", "Akhil's TV & more")
        assertEquals(info, PairInfo.fromQrText(info.toQrText()))
        assertNull(PairInfo.fromQrText("https://example.com"))
        assertNull(PairInfo.fromQrText("localcast://pair?h=evil.com&p=80&c=x"))
        assertNull(PairInfo.fromQrText("localcast://pair?%zz"))
        assertEquals(PairInfo(listOf("192.168.1.5"), 8765, "ABCD2345"), PairInfo.fromTyped(" 192.168.1.5 ", "abcd-2345"))
        assertEquals(9000, PairInfo.fromTyped("192.168.1.5:9000", "ABCD2345")!!.port)
        assertNull(PairInfo.fromTyped("tv", "ABCD2345"))
    }

    @Test fun pairCastControl() {
        val info = pairInfo()
        val client = ReceiverClient.pair(info, "My phone")
        assertEquals("Living room TV", client.name)

        val file = FakeFile()
        client.cast(media.start(), media.add(file), file)
        val cast = casts.single()
        assertEquals(file.title, cast.title)
        assertEquals("My phone", cast.from)
        assertArrayEquals(bytes, URL(cast.url).readBytes())

        client.send(Command.Pause)
        client.send(Command.Seek(4200))
        assertEquals(listOf(Command.Pause, Command.Seek(4200)), commands)

        current = PlaybackStatus(PlayState.PLAYING, 1500, 60_000, error = "a=b&c")
        assertEquals(current, client.status())

        ready = false
        try { client.cast(1, "/v/A", file); fail() } catch (e: RefusedException) {
            assertTrue(e.message!!.contains("Living room TV"))
        }
    }

    @Test fun codeWorksOnceAndWrongCodeIsRefused() {
        val info = pairInfo()
        try { ReceiverClient.pair(info.copy(code = "WRONG"), "x"); fail() } catch (_: RefusedException) {}
        ReceiverClient.pair(info, "x")
        try { ReceiverClient.pair(info, "y"); fail() } catch (_: RefusedException) {}
        assertEquals(403, get("http://127.0.0.1:${info.port}/status").responseCode)
    }

    @Test fun pairSkipsDeadAddress() {
        val info = pairInfo()
        assertEquals("Living room TV", ReceiverClient.pair(info.copy(hosts = listOf("127.0.0.9", "127.0.0.1")), "x").name)
    }

    @Test fun seekingAndHead() {
        val url = "http://127.0.0.1:${media.start()}${media.add(FakeFile())}"
        val part = get(url, "bytes=1000000-1000999")
        assertEquals(206, part.responseCode)
        assertEquals("bytes 1000000-1000999/3000000", part.getHeaderField("Content-Range"))
        assertArrayEquals(bytes.copyOfRange(1_000_000, 1_001_000), part.inputStream.readBytes())
        assertEquals(416, get(url, "bytes=3000000-").responseCode)
        assertEquals("3000000", get(url, method = "HEAD").getHeaderField("Content-Length"))
        assertEquals(404, get(url + "X").responseCode)
    }

    @Test fun downloadResumesAfterDrop() {
        val url = "http://127.0.0.1:${media.start()}${media.add(FakeFile(failOnceAt = 1_200_000))}"
        val out = ByteArrayOutputStream()
        assertEquals(bytes.size.toLong(), Resumable.download(url, out, retryDelayMs = 1))
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test fun badRequestsDoNotBreakTheServer() {
        val info = pairInfo()
        for (text in listOf("nonsense\r\n\r\n", "POST /pair HTTP/1.1\r\nContent-Length: 999999\r\n\r\n", "")) {
            Socket("127.0.0.1", info.port).use { it.getOutputStream().write(text.toByteArray()) }
        }
        ReceiverClient.pair(info, "still works")
    }

    @Test fun sendFiles() {
        val client = ReceiverClient.pair(pairInfo(), "My phone")
        val file = FakeFile()
        val port = media.start()
        val path = media.add(file)
        client.sendFile(port, path, file)
        val got = files.single()
        assertEquals(file.title, got.title)
        assertTrue(casts.isEmpty())

        val half = Transfer(TransferState.SAVING, 50, "a|b&c=d")
        transfers = mapOf(got.url to half, "http://10.9.9.9:80/v/OTHER" to half)
        assertEquals("only this sender's own files", mapOf(path to half), client.status().transfers)

        client.cancelFiles()
        assertTrue(got.url.startsWith(cancelled.single()))

        refusal = "No space"
        try { client.sendFile(port, path, file); fail() } catch (e: RefusedException) { assertEquals("No space", e.message) }
    }

    @Test fun unknownSizeIsCompleteOrFails() {
        val port = media.start()
        val out = ByteArrayOutputStream()
        Resumable.download("http://127.0.0.1:$port${media.add(FakeFile(sizeKnown = false))}", out, retryDelayMs = 1)
        assertArrayEquals(bytes, out.toByteArray())
        val broken = "http://127.0.0.1:$port${media.add(FakeFile(failOnceAt = 1_200_000, sizeKnown = false))}"
        try { Resumable.download(broken, ByteArrayOutputStream(), retryDelayMs = 1); fail() } catch (_: IOException) {}
    }
}
