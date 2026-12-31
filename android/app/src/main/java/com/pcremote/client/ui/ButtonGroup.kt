package com.pcremote.client.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.ui.theme.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val REPEAT_INITIAL_DELAY_MS = 300L
private const val REPEAT_INTERVAL_MS = 80L

/** Buttons that belong together: one rounded shape with hairlines between them. */
@Composable
internal fun ButtonGroup(modifier: Modifier = Modifier, height: Dp = 52.dp, content: @Composable RowScope.() -> Unit) {
    Row(modifier.height(height).clip(RoundedCornerShape(18.dp)).background(ControlDivider),
        Arrangement.spacedBy(1.dp), content = content)
}

/** With [repeat], holding the button keeps sending until [press] fails, the finger lifts or the other phone takes over. */
@Composable
internal fun GroupButton(
    name: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    chosen: Boolean? = null,
    repeat: Boolean = false,
    press: () -> Boolean,
) {
    val usable = canAct(enabled)
    val lost = LocalTurns.current.lost
    val latest by rememberUpdatedState(press)
    val source = remember { MutableInteractionSource() }
    val tapped by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    var held by remember(usable, lost) { mutableStateOf(false) }
    val input = if (repeat) {
        Modifier.semantics(mergeDescendants = true) {
            role = Role.Button
            if (!usable) disabled()
            onClick { latest() }
        }.focusable(usable, source).pointerInput(usable, lost) {
            if (!usable) return@pointerInput
            coroutineScope {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    held = true
                    val job = launch {
                        if (!latest()) return@launch
                        delay(REPEAT_INITIAL_DELAY_MS)
                        while (isActive && latest()) delay(REPEAT_INTERVAL_MS)
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        job.cancel()
                        held = false
                    }
                }
            }
        }
    } else {
        Modifier.clickable(source, indication = null, enabled = usable, role = Role.Button) { latest() }
    }
    val lit = held || tapped || chosen == true
    Box(
        modifier.fillMaxHeight()
            .background(if (!usable) PanelSurface else if (lit) Selected else ControlSurface)
            .then(if (focused) Modifier.border(2.dp, AccentBlue) else Modifier)
            .semantics {
                contentDescription = name
                if (chosen != null) selected = chosen
            }
            .then(input),
        Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp), if (!usable) DisabledInk else if (lit) OnSelectedBlue else TextPrimary)
    }
}

/** The PC's own volume. The tags are [tag] with `_vol_down`, `_mute` and `_vol_up`. */
@Composable
internal fun VolumeButtons(
    tag: String,
    muted: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    send: (MediaAction) -> Boolean,
) {
    ButtonGroup(modifier, height) {
        GroupButton("Volume down", Glyphs.VolumeDown, Modifier.weight(1f).testTag("${tag}_vol_down"), enabled,
            repeat = true) { send(MediaAction.VOLUME_DOWN) }
        GroupButton(if (muted) "Unmute" else "Mute", Glyphs.VolumeMute, Modifier.weight(1f).testTag("${tag}_mute"), enabled,
            chosen = muted) { send(MediaAction.VOLUME_MUTE) }
        GroupButton("Volume up", Glyphs.VolumeUp, Modifier.weight(1f).testTag("${tag}_vol_up"), enabled,
            repeat = true) { send(MediaAction.VOLUME_UP) }
    }
}
