package com.akhilesh.localcast.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akhilesh.localcast.R

val Night = Color(0xFF12161C)
val Panel = Color(0xFF1C232C)
val Edge = Color(0xFF33404E)
val Lamp = Color(0xFFFFC24B)
val Ink = Color(0xFFEEF1F4)
val Muted = Color(0xFFA3AFBC)
val Alert = Color(0xFFFF9B85)

@Composable
fun LocalCastTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Lamp, onPrimary = Night, background = Night, onBackground = Ink,
            surface = Panel, onSurface = Ink, onSurfaceVariant = Muted, outline = Edge,
            surfaceVariant = Edge, error = Alert,
        ),
        content = content,
    )
}

/** Main action when [filled], otherwise a quieter one. Shows a clear ring when a TV remote is on it. */
@Composable
fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 52.dp),
        enabled = enabled,
        shape = shape,
        interactionSource = interactions,
        border = BorderStroke(if (focused) 3.dp else 1.dp, if (focused) Ink else if (filled) Lamp else Edge),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (filled) Lamp else Panel,
            contentColor = if (filled) Night else Ink,
        ),
    ) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun RoundButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    IconButton(
        onClick = onClick,
        interactionSource = interactions,
        modifier = modifier.size(48.dp)
            .border(2.dp, if (focused) Ink else Color.Transparent, RoundedCornerShape(24.dp)),
    ) { Icon(painterResource(icon), label, tint = Ink) }
}

@Composable
fun TopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RoundButton(R.drawable.ic_back, "Back", onBack)
        Text(
            title, Modifier.semantics { heading() },
            color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold,
        )
    }
}
