package com.akhilesh.localcast.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.akhilesh.localcast.core.PairInfo
import com.akhilesh.localcast.receive.PlayerActivity
import com.akhilesh.localcast.receive.Receiver
import com.akhilesh.localcast.receive.SaveService
import com.akhilesh.localcast.receive.SaveState
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.delay

@Composable
fun ReceiveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by Receiver.state.collectAsStateWithLifecycle()
    val save by SaveService.state.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            // Turning the device or opening the player keeps this screen, so this really is leaving.
            Receiver.stopListening()
        }
    }
    LifecycleStartEffect(Unit) {
        Receiver.visibleScreens.incrementAndGet()
        onStopOrDispose { Receiver.visibleScreens.decrementAndGet() }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                Receiver.listen(context)
                delay(2_000)
            }
        }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            Receiver.cast.collect { if (it != null) context.startActivity(Intent(context, PlayerActivity::class.java)) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Receive", onBack)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth > maxHeight
            val qrSize = if (wide) min(maxHeight - 32.dp, 360.dp) else min(maxWidth - 80.dp, 320.dp)
            val pairing = state.pairing
            if (wide) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pairing != null) QrCode(pairing, Modifier.size(qrSize))
                    Column(
                        Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) { Details(pairing, state.senderName, save) }
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (pairing != null) QrCode(pairing, Modifier.size(qrSize))
                    Details(pairing, state.senderName, save)
                }
            }
        }
    }
}

@Composable
private fun Details(pairing: PairInfo?, sender: String?, save: SaveState?) {
    if (pairing == null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connect to Wi-Fi", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "Join the same Wi-Fi as the phone that will send the video, or turn on this device's hotspot and connect that phone to it.",
                color = Muted, fontSize = 17.sp, lineHeight = 24.sp,
            )
        }
        return
    }
    if (sender != null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$sender is connected", color = Lamp, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
            Text("Pick a video on that phone and it will play here.", color = Ink, fontSize = 17.sp, lineHeight = 24.sp)
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Scan to play here", color = Ink, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
            Text(
                "On the other phone, open LocalCast, tap Send, then Scan code. Both devices need the same Wi-Fi.",
                color = Muted, fontSize = 17.sp, lineHeight = 24.sp,
            )
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("No camera? Type this in instead", color = Muted, fontSize = 15.sp)
        val port = if (pairing.port == PairInfo.DEFAULT_PORT) "" else ":${pairing.port}"
        Text("Address  ${pairing.hosts.first()}$port", color = Ink, fontSize = 18.sp, fontFamily = FontFamily.Monospace)
        Text("Code     ${pairing.code.chunked(4).joinToString("-")}", color = Ink, fontSize = 18.sp, fontFamily = FontFamily.Monospace)
    }
    if (save != null) SaveCard(save)
}

@Composable
private fun SaveCard(save: SaveState) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (save) {
            is SaveState.Saving -> {
                Text("Saving ${save.title}", color = Ink, fontSize = 16.sp)
                val percent = save.percent
                if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            is SaveState.Saved -> Text("Saved ${save.title} in Movies/LocalCast", color = Ink, fontSize = 16.sp)
            is SaveState.Failed -> Text("Couldn't save ${save.title}. ${save.reason}", color = Alert, fontSize = 16.sp)
        }
    }
}

@Composable
private fun QrCode(pairing: PairInfo, modifier: Modifier) {
    val image = remember(pairing) {
        // One pixel per module, enlarged without smoothing, stays sharp at any size.
        val hints = mapOf(EncodeHintType.MARGIN to 0)
        val encoder = BarcodeEncoder()
        val bitmap: Bitmap = encoder.createBitmap(encoder.encode(pairing.toQrText(), BarcodeFormat.QR_CODE, 0, 0, hints))
        bitmap.asImageBitmap()
    }
    Box(modifier.background(Color.White, RoundedCornerShape(20.dp)).padding(24.dp), Alignment.Center) {
        Image(
            image, "QR code for connecting a phone", Modifier.fillMaxSize().aspectRatio(1f),
            filterQuality = FilterQuality.None,
        )
    }
}
