package com.akhilesh.localcast.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akhilesh.localcast.R

@Composable
fun HomeScreen(onSend: () -> Unit, onReceive: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(20.dp)) {
        val wide = maxWidth > maxHeight
        val send: @Composable (Modifier) -> Unit = {
            Choice(it, true, R.drawable.ic_send, "Send", "Play a video or send files to another device", onSend)
        }
        val receive: @Composable (Modifier) -> Unit = {
            Choice(it, false, R.drawable.ic_screen, "Receive", "Show a code here, then play or keep what another phone sends", onReceive)
        }
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                send(Modifier.weight(1f).fillMaxHeight())
                receive(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                send(Modifier.weight(1f).fillMaxWidth())
                receive(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Choice(
    modifier: Modifier, bright: Boolean, @DrawableRes icon: Int,
    title: String, detail: String, onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val ink = if (bright) Night else Ink
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = if (bright) Lamp else Panel,
        border = BorderStroke(if (focused) 4.dp else 1.dp, if (focused) Color.White else if (bright) Lamp else Edge),
        interactionSource = interactions,
    ) {
        Column(
            Modifier.fillMaxSize().padding(28.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(icon), null, Modifier.size(48.dp), tint = ink)
            Text(title, color = ink, fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold)
            Text(detail, color = if (bright) Night else Muted, fontSize = 17.sp, lineHeight = 24.sp)
        }
    }
}
