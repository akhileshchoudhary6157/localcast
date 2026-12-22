package com.akhilesh.localcast.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akhilesh.localcast.R
import com.akhilesh.localcast.core.Command
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.core.PlayState
import com.akhilesh.localcast.core.TransferState
import com.akhilesh.localcast.send.Chromecast
import com.akhilesh.localcast.send.ScanActivity
import com.akhilesh.localcast.send.SendState
import com.akhilesh.localcast.send.SentFile
import com.akhilesh.localcast.send.Sender
import com.akhilesh.localcast.send.Target
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun SendScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by Sender.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        TopBar("Send", onBack)
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                state.message?.let { Notice(it) }
                if (state.casting) NowCasting(state)
                ReceiverPanel(state)
                VideoPanel(state)
                FilesPanel(state)
                state.busy?.let {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
                        Text(it, color = Ink, fontSize = 16.sp)
                    }
                }
                if (state.receiver != null) {
                    ActionButton("Disconnect", { Sender.disconnect(context) }, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun PanelBox(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(22.dp)).padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
private fun Notice(text: String) = Text(
    text,
    Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(16.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
    color = Alert, fontSize = 16.sp, lineHeight = 22.sp,
)

@Composable
private fun PanelTitle(text: String) =
    Text(text, color = Ink, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)

@Composable
private fun PanelText(text: String) = Text(text, color = Muted, fontSize = 16.sp, lineHeight = 22.sp)

@Composable
private fun ReceiverPanel(state: SendState) {
    if (state.receiver != null) {
        if (!state.casting) PanelBox {
            PanelText("Connected to")
            PanelTitle(state.receiver.name)
        }
        return
    }
    val context = LocalContext.current
    if (state.browserCode != null) {
        BrowserCode(state.browserCode)
        return
    }
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var typing by rememberSaveable { mutableStateOf(!hasCamera) }
    var unreadable by remember { mutableStateOf<String?>(null) }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (text != null) {
            val info = PairInfo.fromQrText(text)
            unreadable = if (info == null) "That isn't a LocalCast code. Open LocalCast on the other device and tap Receive." else null
            if (info != null) Sender.pair(context, info)
        } else if (result.originalIntent?.hasExtra("MISSING_CAMERA_PERMISSION") == true) {
            unreadable = "Allow camera access to scan, or type the code instead."
        }
    }

    PanelBox {
        PanelTitle("Where should it play?")
        PanelText("Open LocalCast on the TV or other phone and tap Receive. A code will appear.")
        if (hasCamera) {
            ActionButton(
                "Scan code",
                {
                    Sender.clearMessage()
                    scan.launch(
                        ScanOptions().setCaptureActivity(ScanActivity::class.java)
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("Point at the code on the other screen")
                            .setBeepEnabled(false).setOrientationLocked(true),
                    )
                },
                Modifier.fillMaxWidth(), filled = true, enabled = state.busy == null,
            )
        }
        unreadable?.let { Text(it, color = Alert, fontSize = 16.sp, lineHeight = 22.sp) }
        if (typing) TypedCode(state.busy == null) { Sender.pair(context, it) }
        else ActionButton("Type the code instead", { typing = true }, Modifier.fillMaxWidth())
        ActionButton(
            "iPhone or computer", { Sender.waitForBrowser(context) },
            Modifier.fillMaxWidth(), enabled = state.busy == null,
        )
        ChromecastList(state.busy == null)
    }
}

@Composable
private fun BrowserCode(code: PairInfo) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    PanelBox {
        PanelTitle("Scan with the iPhone's camera")
        PanelText("Open the link that appears. The video or files will show up on that page. Both devices need the same Wi-Fi.")
        QrCode(code, Modifier.size(280.dp).align(Alignment.CenterHorizontally))
        PanelText("On a computer, type this into a web browser:")
        Text(code.webAddress, color = Ink, fontSize = 18.sp, fontFamily = FontFamily.Monospace)
        Text("Code ${code.code.chunked(4).joinToString("-")}", color = Ink, fontSize = 18.sp, fontFamily = FontFamily.Monospace)
        ActionButton("Cancel", { Sender.stopWaitingForBrowser() }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun ChromecastList(enabled: Boolean) {
    val context = LocalContext.current
    val devices by remember { Chromecast.devices(context.applicationContext) }.collectAsStateWithLifecycle(emptyList())
    if (devices.isEmpty()) return
    PanelTitle("Or use Chromecast")
    PanelText("These TVs can play videos without LocalCast. They can't receive files.")
    devices.forEach { route ->
        ActionButton(
            route.name, { Sender.connectChromecast(context, route) },
            Modifier.fillMaxWidth(), enabled = enabled, icon = R.drawable.ic_screen,
        )
    }
}

@Composable
private fun FilesPanel(state: SendState) {
    // Chromecast can only play videos.
    if (state.receiver?.takesFiles == false && state.files.isEmpty()) return
    val context = LocalContext.current
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        Sender.pickFiles(context, it)
    }
    PanelBox {
        PanelTitle("Send files")
        if (state.files.isEmpty()) PanelText("Photos, documents, music, anything. The other device keeps a copy.")
        else if (state.receiver == null && state.sendingFiles) PanelText("Ready. They will be sent as soon as you connect.")
        state.files.takeLast(30).forEach { FileRow(it, state.receiver) }
        if (state.files.size > 30) PanelText("and ${state.files.size - 30} more")
        ActionButton(
            if (state.files.isEmpty()) "Choose files" else "Choose more files", { choose.launch(arrayOf("*/*")) },
            Modifier.fillMaxWidth(), icon = R.drawable.ic_file, enabled = state.busy == null,
        )
        if (state.files.any { it.transfer?.active == true }) {
            ActionButton("Cancel sending", { Sender.cancelFiles() }, Modifier.fillMaxWidth())
        } else if (state.files.isNotEmpty()) {
            ActionButton("Clear list", { Sender.clearFiles() }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun FileRow(sent: SentFile, receiver: Target?) {
    val context = LocalContext.current
    val transfer = sent.transfer
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(sent.file.title, color = Ink, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (transfer?.state) {
                null -> Text(size(sent.file.size), color = Muted, fontSize = 15.sp)
                TransferState.WAITING -> Text(if (receiver?.needsTap == true) "Tap Download on the ${receiver.name}" else "Waiting", color = Muted, fontSize = 15.sp)
                TransferState.SAVING -> LinearProgressIndicator({ transfer.percent / 100f }, Modifier.fillMaxWidth())
                TransferState.SAVED -> Text("Sent", color = Lamp, fontSize = 15.sp)
                TransferState.FAILED -> Text(transfer.note, color = Alert, fontSize = 15.sp)
            }
        }
        if (transfer?.state == TransferState.FAILED && receiver != null) {
            ActionButton("Send again", { Sender.sendAgain(context, sent.id) })
        }
    }
}

private fun size(bytes: Long): String = when {
    bytes < 0 -> "Size unknown"
    bytes < 1_000_000 -> "${(bytes + 999) / 1000} KB"
    bytes < 1_000_000_000 -> "%.1f MB".format(bytes / 1e6)
    else -> "%.2f GB".format(bytes / 1e9)
}

@Composable
private fun TypedCode(enabled: Boolean, onDone: (PairInfo) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val connect = {
        val info = PairInfo.fromTyped(address, code)
        wrong = info == null
        if (info != null) onDone(info)
    }
    OutlinedTextField(
        address, { address = it; wrong = false }, Modifier.fillMaxWidth(),
        label = { Text("Address") }, placeholder = { Text("192.168.1.5") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
    )
    OutlinedTextField(
        code, { code = it; wrong = false }, Modifier.fillMaxWidth(),
        label = { Text("Code") }, placeholder = { Text("ABCD-2345") }, singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go,
        ),
        keyboardActions = KeyboardActions(onGo = { connect() }),
    )
    if (wrong) Text("Enter the address and code exactly as the other device shows them.", color = Alert, fontSize = 16.sp)
    ActionButton("Connect", connect, Modifier.fillMaxWidth(), enabled = enabled)
}

@Composable
private fun VideoPanel(state: SendState) {
    val context = LocalContext.current
    // The cast runs whatever the answer is; this only decides whether its notification shows.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val picked: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null) {
            Sender.pickVideo(context, uri)
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val gallery = rememberLauncherForActivityResult(PickVisualMedia(), picked)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), picked)

    PanelBox {
        val video = state.video
        PanelTitle(
            when {
                state.casting -> "Play something else"
                video != null -> video.title
                else -> "Play a video"
            },
        )
        if (video != null && !state.casting) {
            if (state.receiver == null) PanelText("Ready. It will start as soon as you connect.")
            else ActionButton("Play on ${state.receiver.name}", { Sender.cast(context) }, Modifier.fillMaxWidth(), filled = true, enabled = state.busy == null)
        }
        if (video != null && !state.casting && state.receiver?.takesFiles != false) {
            ActionButton("Send as a file instead", { Sender.sendVideoAsFile(context) }, Modifier.fillMaxWidth(), enabled = state.busy == null)
        }
        ActionButton(
            "Choose from gallery",
            { gallery.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) },
            Modifier.fillMaxWidth(), filled = state.receiver != null && video == null, enabled = state.busy == null,
        )
        ActionButton(
            "Browse files", { files.launch(arrayOf("video/*")) },
            Modifier.fillMaxWidth(), enabled = state.busy == null,
        )
    }
}

@Composable
private fun NowCasting(state: SendState) {
    val context = LocalContext.current
    val status = state.status
    val receiver = state.receiver?.name.orEmpty()
    var dragging by remember { mutableStateOf<Float?>(null) }

    PanelBox {
        Text(
            when (status.state) {
                PlayState.LOADING -> "Loading on $receiver…"
                PlayState.PLAYING -> "Playing on $receiver"
                PlayState.PAUSED -> "Paused on $receiver"
                PlayState.ENDED -> "Finished on $receiver"
                PlayState.IDLE -> if (state.savingVideo) "$receiver is still saving a copy" else "Closing…"
                PlayState.ERROR -> "Can't play on $receiver"
            },
            color = Lamp, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
        )
        Text(
            state.video?.title.orEmpty(), color = Ink, fontSize = 22.sp, lineHeight = 28.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (status.state == PlayState.IDLE) {
            if (state.savingVideo) PanelText("Keep this phone on the Wi-Fi until it's done.")
            return@PanelBox
        }
        if (status.error.isNotEmpty()) Text(status.error, color = Alert, fontSize = 16.sp, lineHeight = 22.sp)
        if (status.durationMs > 0) {
            val duration = status.durationMs.toFloat()
            val position = dragging ?: status.positionMs.toFloat().coerceIn(0f, duration)
            Slider(
                position, { dragging = it },
                Modifier.semantics { contentDescription = "Position in the video" },
                valueRange = 0f..duration,
                onValueChangeFinished = {
                    dragging?.let { Sender.send(context, Command.Seek(it.toLong())) }
                    dragging = null
                },
            )
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                PanelText(clock(position.toLong()))
                PanelText(clock(status.durationMs))
            }
        }
        val playing = status.state == PlayState.PLAYING || status.state == PlayState.LOADING
        val skip = { by: Long ->
            val end = if (status.durationMs > 0) status.durationMs else Long.MAX_VALUE
            Sender.send(context, Command.Seek((status.positionMs + by).coerceIn(0, end)))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            ActionButton("−10s", { skip(-10_000) }, Modifier.weight(1f))
            ActionButton(
                if (playing) "Pause" else "Play",
                { Sender.send(context, if (playing) Command.Pause else Command.Play) },
                Modifier.weight(1.5f), filled = true, icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play,
            )
            ActionButton("+10s", { skip(10_000) }, Modifier.weight(1f))
        }
        ActionButton("Stop", { Sender.send(context, Command.Stop) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_stop)
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
