package com.akhilesh.localcast

import android.content.ContentValues
import android.content.Intent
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
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.receive.Receiver
import com.akhilesh.localcast.receive.SaveService
import com.akhilesh.localcast.receive.SaveState
import com.akhilesh.localcast.send.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** One device plays both parts: it casts a video to itself over the real servers and player. */
@RunWith(AndroidJUnit4::class)
class CastTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = instrumentation.uiAutomation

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
        fail("Timed out waiting for: $what. Sender=${Sender.state.value} Receiver=${Receiver.playback} Save=${SaveService.state.value}")
    }

    private fun tap(text: String) {
        waitFor("button '$text'") {
            var target = nodes().firstOrNull { label(it) == text }
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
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

    @Test
    fun castControlAndSave() {
        val (video, size) = addTestVideo()
        val launch = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        waitFor("home") { nodes().any { label(it) == "Receive" } }
        screenshot("1_home")
        tap("Send")
        screenshot("2_send")
        shell("input keyevent KEYCODE_BACK")
        tap("Receive")
        waitFor("QR code") { Receiver.state.value.pairing != null }
        screenshot("3_receive")

        val info = PairInfo.fromQrText(Receiver.state.value.pairing!!.toQrText())!!
        onMain { Sender.pair(context, info) }
        waitFor("pairing") { Sender.state.value.receiver != null }
        screenshot("4_paired")
        onMain { Sender.pick(context, video) }
        waitFor("playback", 60) { Sender.state.value.status.let { it.state == PlayState.PLAYING && it.positionMs > 1500 } }
        assertEquals(40_000.0, Sender.state.value.status.durationMs.toDouble(), 500.0)
        assertTrue("sharing notification", shell("dumpsys activity services com.akhilesh.localcast").contains("CastService"))
        screenshot("5_player")

        onMain { Sender.send(context, Command.Seek(25_000)) }
        waitFor("seek") { Receiver.playback.let { it.state == PlayState.PLAYING && it.positionMs in 25_000..32_000 } }
        onMain { Sender.send(context, Command.Pause) }
        waitFor("pause") { Receiver.playback.state == PlayState.PAUSED }

        tap("Save to this device")
        waitFor("save") { SaveService.state.value is SaveState.Saved || SaveService.state.value is SaveState.Failed }
        assertTrue("${SaveService.state.value}", SaveService.state.value is SaveState.Saved)
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media.SIZE),
            "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 0",
            arrayOf("Movies/LocalCast/"), null,
        )!!.use {
            assertTrue("saved file is in the gallery", it.moveToFirst())
            assertEquals(size, it.getLong(0))
        }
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
}
