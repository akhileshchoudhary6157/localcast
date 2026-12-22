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
import kotlin.concurrent.thread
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
        assertNull(PairInfo.fromQrText("http://evil.com:80/#c=x"))
        assertEquals("codes from version 2", info, PairInfo.fromQrText("localcast://pair?h=192.168.1.5%2C10.0.0.2&p=8765&c=ABCD2345&n=Akhil%27s+TV+%26+more"))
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

    private fun page(url: String, session: String, body: ByteArray? = null) =
        (URL(url).openConnection() as HttpURLConnection).run {
            setRequestProperty("X-Session", session)
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write(body) }
            }
            responseCode to (if (responseCode < 400) inputStream else errorStream).use { String(it.readBytes()) }
        }

    private fun form(vararg values: Pair<String, String>) = Form.encode(mapOf(*values)).toByteArray()

    @Test fun browserSendsPiecesOnDemand() {
        val info = pairInfo()
        val base = "http://127.0.0.1:${info.port}"
        assertTrue(page("$base/", "").second.contains("/web/need"))
        assertEquals(403, page("$base/web/need", "nobody").first)
        val session = Form.decode(page("$base/pair", "", form("code" to info.code, "name" to "iPhone")).second)["session"]!!
        val browser = thread(isDaemon = true) {
            runCatching {
                while (true) {
                    for (line in page("$base/web/need", session).second.lines().filter { it.isNotEmpty() }) {
                        val (id, _, start, end) = line.split(',')
                        page("$base/web/chunk/$id", session, bytes.copyOfRange(start.toInt(), end.toInt() + 1))
                    }
                }
            }
        }
        val offer = form("key" to "f1", "title" to "IMG_1.MOV", "mime" to "video/quicktime", "size" to "${bytes.size}")
        assertEquals(200, page("$base/web/play", session, offer).first)
        val cast = casts.single()
        assertEquals("iPhone", cast.from)
        assertArrayEquals(bytes, URL(cast.url).readBytes())
        assertArrayEquals(bytes.copyOfRange(2_900_000, 3_000_000), get(cast.url, "bytes=2900000-").inputStream.readBytes())

        val path = Form.decode(page("$base/web/file", session, offer).second)["path"]!!
        transfers = mapOf(files.single().url to Transfer(TransferState.SAVING, 7), "http://10.9.9.9:80/v/OTHER" to Transfer(TransferState.SAVED))
        assertEquals(setOf(path), PlaybackStatus.fromForm(Form.decode(page("$base/status", session).second)).transfers.keys)
        page("$base/cancel", session, form())
        assertEquals(setOf(cast.url, files.single().url), cancelled.toSet())
        assertEquals("strangers can't send big bodies", 400, runCatching { page("$base/web/chunk/X", "nobody", ByteArray(20_000)).first }.getOrDefault(400))
        receiver.stop()
        browser.interrupt()
    }

    @Test fun browserReceives() {
        var joined = ""
        val share = BrowserShare("My phone") { joined = it }
        try {
            val base = "http://127.0.0.1:${share.start()}"
            val session = Form.decode(page("$base/pair", "", form("code" to share.code, "name" to "iPhone")).second)["session"]!!
            assertEquals("iPhone", joined)
            assertEquals(403, page("$base/pair", "", form("code" to share.code)).first)
            fun state(vararg v: Pair<String, String>) = Form.decode(page("$base/state", session, form(*v)).second)

            val port = media.start()
            val video = media.add(FakeFile())
            share.play(port, video, FakeFile())
            assertEquals(PlayState.LOADING, share.status(media::saved).state)
            assertEquals("$port$video", state()["video"])
            state("showing" to "/v/OLD", "state" to "ENDED")
            assertEquals(PlayState.LOADING, share.status(media::saved).state)
            share.send(Command.Seek(9000))
            assertEquals("seek:9000", state("showing" to video, "state" to "PLAYING", "position" to "1500")["commands"])
            assertEquals(1500, share.status(media::saved).positionMs)

            val file = media.add(FakeFile())
            share.offer(port, file, FakeFile())
            assertEquals(TransferState.WAITING, share.status(media::saved).transfers[file]!!.state)
            val download = get("http://127.0.0.1:$port$file?save")
            assertTrue(download.getHeaderField("Content-Disposition").startsWith("attachment; filename*=UTF-8''Trip%20%26%20fun"))
            assertArrayEquals(bytes, download.inputStream.readBytes())
            assertEquals(TransferState.SAVED, share.status(media::saved).transfers[file]!!.state)
            assertTrue(state()["file:$port$file"]!!.startsWith("1|3000000|Trip"))

            state("showing" to video, "state" to "IDLE")
            assertNull("closed on the page", state()["video"])
        } finally {
            share.stop()
        }
    }
}
