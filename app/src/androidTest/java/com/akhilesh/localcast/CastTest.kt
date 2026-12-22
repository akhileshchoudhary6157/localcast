package com.akhilesh.localcast

import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.Form
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.TransferState
import com.akhilesh.localcast.receive.Receiver
import com.akhilesh.localcast.receive.Saves
import com.akhilesh.localcast.send.Sender
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.random.Random

/** One device plays both parts: it casts a video and sends files to itself over the real servers and player. */
@RunWith(AndroidJUnit4::class)
class CastTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = instrumentation.uiAutomation
    private val isTv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(device.executeShellCommand(command)).use { String(it.readBytes()) }

    /** Compose screens don't answer Android's own search by text, so walk everything on screen. */
    private fun nodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            found += node
            for (i in 0 until node.childCount) visit(node.getChild(i))
        }
        if (Build.VERSION.SDK_INT >= 34) device.clearCache()
        visit(device.rootInActiveWindow)
        return found
    }

    private fun label(node: AccessibilityNodeInfo) = (node.text ?: node.contentDescription)?.toString()

    /** Also writes the layout to the log, so a build can be checked without opening the pictures. */
    private fun screenshot(name: String) {
        Thread.sleep(2000)
        Log.i("LCUI", "--- $name")
        for (node in nodes()) {
            val text = label(node) ?: continue
            val box = Rect().also(node::getBoundsInScreen)
            Log.i("LCUI", "${box.toShortString()} ${if (node.isClickable) "button " else ""}$text")
        }
        shell("screencap -p /sdcard/Download/lc_$name.png")
    }

    private fun waitFor(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(100)
        }
        screenshot("failed")
        fail("Timed out waiting for: $what. Sender=${Sender.state.value} Receiver=${Receiver.playback} Saves=${Saves.items.value}")
    }

    private fun tap(text: String) {
        waitFor("button '$text'") {
            var target = nodes().firstOrNull { label(it) == text }
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    /** Walks to a button with the remote's arrows and presses it, as someone on a sofa would. */
    private fun remoteTo(text: String, direction: String) {
        repeat(8) {
            val focused = nodes().firstOrNull { it.isFocused }
            Log.i("LCUI", "remote is on ${focused?.let(::label)}")
            if (focused != null && label(focused) == text) {
                shell("input keyevent KEYCODE_DPAD_CENTER")
                return
            }
            shell("input keyevent $direction")
            Thread.sleep(500)
        }
        screenshot("failed")
        fail("The remote can't reach '$text'")
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun addTestVideo(): Pair<Uri, Long> {
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "Beach trip ${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            },
        )!!
        val size = instrumentation.context.assets.open("test.mp4").use { input ->
            resolver.openOutputStream(uri)!!.use { input.copyTo(it) }
        }
        return uri to size
    }

    @Before
    fun startFresh() {
        Saves.clearFinished()
        onMain { Sender.disconnect(context) }
    }

    @Test
    fun castControlAndSave() {
        val (video, size) = addTestVideo()
        val launch = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(if (isTv) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(Intent(launch).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        if (!isTv) {
            waitFor("home") { nodes().any { label(it) == "Receive" } }
            screenshot("1_home")
            tap("Send")
            screenshot("2_send")
            tap("iPhone or computer")
            waitFor("browser code") { Sender.state.value.browserCode != null }
            screenshot("2b_browser_code")
            tap("Cancel")
            shell("input keyevent KEYCODE_BACK")
            tap("Receive")
        }
        // A TV opens on this screen by itself.
        waitFor("QR code") { Receiver.state.value.pairing != null }
        screenshot("3_receive")

        val info = PairInfo.fromQrText(Receiver.state.value.pairing!!.toQrText())!!
        onMain { Sender.pair(context, info) }
        waitFor("pairing") { Sender.state.value.receiver != null }
        screenshot("4_paired")

        // Several files at once, one of them with a name that needs cleaning up.
        val documents = listOf("Notes यात्रा.txt" to 2_000, "Big archive.zip" to 30_000_000, "Empty.dat" to 0).map { (name, length) ->
            File(context.cacheDir, name).apply { writeBytes(Random(length).nextBytes(length)) }
        }
        onMain { Sender.pickFiles(context, documents.map(Uri::fromFile) + video) }
        waitFor("files") { Sender.state.value.files.let { f -> f.size == 4 && f.none { it.transfer == null || it.transfer?.active == true } } }
        for (sent in Sender.state.value.files) assertEquals(sent.file.title, TransferState.SAVED, sent.transfer?.state)
        for ((index, item) in Saves.items.value.withIndex()) {
            assertEquals(if (index < 3) "Download/LocalCast" else "Movies/LocalCast", item.folder)
            val copy = context.contentResolver.openInputStream(item.uri!!)!!.use { it.readBytes() }
            if (index < 3) assertArrayEquals(documents[index].readBytes(), copy) else assertEquals(size, copy.size.toLong())
        }
        waitFor("sharing stopped") { !shell("dumpsys activity services com.akhilesh.localcast").contains("CastService") }
        screenshot("4b_received")

        onMain { Sender.pickVideo(context, video) }
        waitFor("playback", 60) { Sender.state.value.status.let { it.state == PlayState.PLAYING && it.positionMs > 1500 } }
        assertEquals(40_000.0, Sender.state.value.status.durationMs.toDouble(), 500.0)
        assertTrue("sharing notification", shell("dumpsys activity services com.akhilesh.localcast").contains("CastService"))
        screenshot("5_player")

        onMain { Sender.send(context, Command.Seek(25_000)) }
        waitFor("seek") { Receiver.playback.let { it.state == PlayState.PLAYING && it.positionMs in 25_000..32_000 } }
        onMain { Sender.send(context, Command.Pause) }
        waitFor("pause") { Receiver.playback.state == PlayState.PAUSED }

        if (isTv) remoteTo("Save to this device", "KEYCODE_DPAD_UP") else tap("Save to this device")
        val url = Receiver.cast.value!!.url
        waitFor("save") { Saves.find(url)?.active == false }
        assertEquals(TransferState.SAVED, Saves.find(url)!!.state)
        assertEquals(size, context.contentResolver.openInputStream(Saves.find(url)!!.uri!!)!!.use { it.readBytes().size.toLong() })
        screenshot("6_saved")

        // Leaving and coming back keeps the player.
        shell("input keyevent KEYCODE_HOME")
        waitFor("receiver hidden") { Receiver.visibleScreens.get() == 0 }
        context.startActivity(launch)
        waitFor("player is back") { Receiver.visibleScreens.get() == 1 }
        assertEquals(PlayState.PAUSED, Receiver.playback.state)
        screenshot("7_player_again")

        shell("input keyevent KEYCODE_HOME")
        waitFor("receiver hidden again") { Receiver.visibleScreens.get() == 0 }
        onMain { Sender.send(context, Command.Play) }
        Thread.sleep(2000)
        assertEquals("no sound from the background", PlayState.PAUSED, Receiver.playback.state)

        // A video shared from the gallery, while the receiver is not on screen, is turned down with a reason.
        context.startActivity(
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, video)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
        waitFor("refusal") { Sender.state.value.message?.startsWith("Open LocalCast on") == true }
        assertTrue(Sender.state.value.casting)
        screenshot("8_sender_controls")

        onMain { Sender.send(context, Command.Stop) }
        waitFor("everything stopped") { !Sender.state.value.casting && Receiver.cast.value == null }
        Thread.sleep(1500)
        assertTrue("service gone", !shell("dumpsys activity services com.akhilesh.localcast").contains("CastService"))
        screenshot("9_after_stop")
    }

    private fun page(url: String, session: String, body: ByteArray? = null): String =
        (URL(url).openConnection() as HttpURLConnection).run {
            setRequestProperty("X-Session", session)
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write(body) }
            }
            assertEquals(url, 200, responseCode)
            inputStream.use { String(it.readBytes()) }
        }

    private fun form(vararg values: Pair<String, String>) = Form.encode(mapOf(*values)).toByteArray()

    private fun join(info: PairInfo): String {
        assertTrue("the web page is in the app", page(info.webAddress + "/", "").contains("<title>LocalCast"))
        return Form.decode(page(info.webAddress + "/pair", "", form("code" to info.code, "name" to "iPhone")))["session"]!!
    }

    /** Does over HTTP exactly what the web page does on an iPhone. */
    @Test
    fun iPhoneBothWays() {
        val launch = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(launch)
        if (!isTv) tap("Receive")
        waitFor("QR code") { Receiver.state.value.pairing != null }
        val info = Receiver.state.value.pairing!!
        val session = join(info)
        val movie = instrumentation.context.assets.open("test.mp4").use { it.readBytes() }
        val browser = thread(isDaemon = true) {
            runCatching {
                while (true) {
                    for (line in page("${info.webAddress}/web/need", session).lines().filter { it.isNotEmpty() }) {
                        val (id, _, start, end) = line.split(',')
                        page("${info.webAddress}/web/chunk/$id", session, movie.copyOfRange(start.toInt(), end.toInt() + 1))
                    }
                }
            }
        }
        val offer = form("key" to "f1", "title" to "IMG_0042.MOV", "mime" to "video/quicktime", "size" to "${movie.size}")
        page("${info.webAddress}/web/play", session, offer)
        waitFor("iPhone video plays", 60) { Receiver.playback.let { it.state == PlayState.PLAYING && it.positionMs > 1500 } }
        page("${info.webAddress}/control", session, form("action" to "seek", "position" to "30000"))
        waitFor("iPhone seeks") { Receiver.playback.let { it.state == PlayState.PLAYING && it.positionMs > 30_000 } }
        screenshot("i1_playing_from_iphone")
        page("${info.webAddress}/web/file", session, offer)
        waitFor("iPhone file saved") { Saves.items.value.lastOrNull()?.let { it.source.from == "iPhone" && it.state == TransferState.SAVED } == true }
        assertArrayEquals(movie, context.contentResolver.openInputStream(Saves.items.value.last().uri!!)!!.use { it.readBytes() })
        page("${info.webAddress}/control", session, form("action" to "stop"))
        waitFor("player closed") { Receiver.cast.value == null }

        // The other way: this device sends, the iPhone plays and downloads.
        onMain { Sender.disconnect(context); Sender.waitForBrowser(context) }
        waitFor("browser code") { Sender.state.value.browserCode != null }
        val shown = Sender.state.value.browserCode!!
        val visitor = join(shown)
        waitFor("iPhone connected") { Sender.state.value.receiver?.name == "iPhone" }
        val (video, size) = addTestVideo()
        onMain { Sender.pickVideo(context, video) }
        var place = ""
        waitFor("video on the page") {
            place = Form.decode(page("${shown.webAddress}/state", visitor, form()))["video"].orEmpty()
            place.isNotEmpty()
        }
        val path = place.substring(place.indexOf('/'))
        waitFor("page status on the phone") {
            page("${shown.webAddress}/state", visitor, form("showing" to path, "state" to "PLAYING", "position" to "4000", "duration" to "40000"))
            Sender.state.value.status.positionMs == 4000L
        }
        assertEquals(size, URL("http://${shown.hosts.first()}:$place?save").openStream().use { it.readBytes().size.toLong() })
        page("${shown.webAddress}/state", visitor, form("showing" to path, "state" to "IDLE"))
        waitFor("sender rests") {
            page("${shown.webAddress}/state", visitor, form())
            !Sender.state.value.casting
        }
        onMain { Sender.disconnect(context) }
        browser.interrupt()
    }
}
