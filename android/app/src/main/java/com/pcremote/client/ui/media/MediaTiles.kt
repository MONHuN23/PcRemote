package com.pcremote.client.ui.media

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.canAct
import com.pcremote.client.ui.theme.*

/** The player a jump picks when the user pinned none: the PC follows the same order. */
internal fun autoJumpPreview(sources: List<MediaSessionInfo>): MediaSessionInfo? {
    val pool = sources.filter { it.canJump }.ifEmpty { sources }
    return pool.firstOrNull { it.underCursor && it.isPlaying }
        ?: pool.firstOrNull { it.underCursor }
        ?: pool.firstOrNull { it.isPlaying && it.current }
        ?: pool.firstOrNull { it.isPlaying }
        ?: pool.firstOrNull { it.current }
        ?: pool.firstOrNull()
}

/** An icon over a small caption. */
@Composable
internal fun CaptionTile(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    chosen: Boolean? = null,
    click: () -> Unit,
) {
    val usable = canAct(enabled)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val lit = pressed || chosen == true
    val fill by animateColorAsState(if (!usable) PanelSurface else if (lit) Selected else ControlSurface, tween(100))
    val ink = if (!usable) DisabledInk else if (lit) OnSelectedBlue else TextPrimary
    Column(
        modifier.heightIn(min = 56.dp).clip(controlShape).background(fill)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, controlShape) else Modifier)
            .semantics { if (chosen != null) selected = chosen }
            .clickable(source, indication = null, enabled = usable, role = Role.Button, onClick = click)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), ink)
        Text(label, color = ink, style = Compact.copy(fontSize = Category.fontSize, lineHeight = Category.lineHeight),
            textAlign = TextAlign.Center)
    }
}
