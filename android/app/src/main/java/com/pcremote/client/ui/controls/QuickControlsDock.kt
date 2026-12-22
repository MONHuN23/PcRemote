package com.pcremote.client.ui.controls

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val REPEAT_INITIAL_DELAY_MS = 300L
private const val REPEAT_INTERVAL_MS = 80L

@Composable
fun QuickControlsDock(
    hapticsEnabled: Boolean,
    isKeyboardOpen: Boolean,
    onSendMessage: (ClientMessage) -> Boolean,
    onToggleKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
    /** A PC text field is focused but the keyboard didn't pop up (Manual / Smart mode): show a dot. */
    connected: Boolean = true,
    single: Boolean = false,
    keyboardHint: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    fun triggerMessage(message: ClientMessage): Boolean {
        if (!currentOnSendMessage(message)) return false
        if (currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        return true
    }

    val labels = listOf("Back", "Forward", "Scroll up", "Scroll down", "Vol −", "Vol +", "Mute", "Keyboard")
    val tags = listOf("back", "forward", "scroll_up", "scroll_down", "vol_down", "vol_up", "mute", "keyboard")
    val icons = listOf(Icons.Default.ChevronLeft, Icons.Default.ChevronRight,
        Icons.Default.KeyboardArrowUp, Icons.Default.KeyboardArrowDown, Icons.AutoMirrored.Filled.VolumeDown,
        Icons.AutoMirrored.Filled.VolumeUp, Icons.AutoMirrored.Filled.VolumeOff, Icons.Default.Keyboard)
    val commands = listOf(KeyMessage("browser_back"), KeyMessage("browser_forward"),
        ScrollMessage(0f, 1f), ScrollMessage(0f, -1f), MediaMessage(MediaAction.VOLUME_DOWN),
        MediaMessage(MediaAction.VOLUME_UP), MediaMessage(MediaAction.VOLUME_MUTE))
    var epoch by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { epoch++ }
    val measure = widths()
    Box(modifier.fillMaxWidth().background(OledBackground).testTag("quick_controls_dock"), Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = if (single) 720.dp else 560.dp).fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)) {
            val text = !single && LocalDensity.current.fontScale * 22 <= 44 &&
                labels.subList(4, 7).all { measure(it) + 8.dp <= (maxWidth - 12.dp) / 4 }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides
                androidx.compose.ui.unit.LayoutDirection.Ltr) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (group in labels.indices.chunked(if (single) 8 else 4)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (i in group) key(epoch, i) {
                                val enabled = (connected || i == 7) && !LocalBlocked.current
                                val badge = i == 7 && connected && keyboardHint && !isKeyboardOpen
                                val trigger = {
                                    if (!enabled) false else if (i == 7) {
                                        onToggleKeyboard()
                                        true
                                    } else triggerMessage(commands[i])
                                }
                                val latest by rememberUpdatedState(trigger)
                                var pressed by remember(enabled) { mutableStateOf(false) }
                                val input = if (i in 2..5) {
                                    Modifier.semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        if (!enabled) disabled()
                                        onClick { latest() }
                                    }.focusable(enabled).pointerInput(enabled) {
                                        if (!enabled) return@pointerInput
                                        coroutineScope {
                                            awaitEachGesture {
                                                awaitFirstDown().consume()
                                                pressed = true
                                                val job = launch {
                                                    if (!latest()) return@launch
                                                    delay(REPEAT_INITIAL_DELAY_MS)
                                                    while (isActive && latest()) delay(REPEAT_INTERVAL_MS)
                                                }
                                                try { waitForUpOrCancellation() } finally {
                                                    job.cancel()
                                                    pressed = false
                                                }
                                            }
                                        }
                                    }
                                } else Modifier.clickable(enabled, role = Role.Button) { latest() }
                                Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(8.dp))
                                    .background(when {
                                        !enabled -> SlateSurface
                                        pressed || (i == 7 && isKeyboardOpen) -> Selected
                                        else -> ButtonSurface
                                    }).testTag("btn_${tags[i]}").semantics {
                                        if (!text || i !in 4..6) contentDescription = labels[i]
                                        if (badge) stateDescription = "PC text field focused"
                                    }.then(input), Alignment.Center) {
                                    val ink = if (enabled) TextPrimary else DisabledInk
                                    if (text && i in 4..6) Text(labels[i], color = ink, style = Action)
                                    else Icon(icons[i], null, Modifier.size(20.dp), ink)
                                    if (badge) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(8.dp)
                                        .background(HintDot, androidx.compose.foundation.shape.CircleShape)
                                        .testTag("keyboard_hint_badge"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
