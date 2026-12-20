package com.pcremote.client.ui.controls

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.ScrollMessage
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
    keyboardHint: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    fun triggerMessage(message: ClientMessage) {
        currentOnSendMessage(message)
        if (currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("quick_controls_dock"),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Utility row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DockTapButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    testTag = "btn_back",
                    onClick = { triggerMessage(KeyMessage(key = "browser_back")) },
                )
                DockTapButton(
                    label = "Forward",
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    testTag = "btn_forward",
                    onClick = { triggerMessage(KeyMessage(key = "browser_forward")) },
                )
                DockRepeatableButton(
                    label = "Scroll Up",
                    icon = Icons.Default.KeyboardArrowUp,
                    testTag = "btn_scroll_up",
                    onTrigger = { triggerMessage(ScrollMessage(dx = 0f, dy = 1.0f)) },
                )
                DockRepeatableButton(
                    label = "Scroll Down",
                    icon = Icons.Default.KeyboardArrowDown,
                    testTag = "btn_scroll_down",
                    onTrigger = { triggerMessage(ScrollMessage(dx = 0f, dy = -1.0f)) },
                )
            }

            // Primary row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DockRepeatableButton(
                    label = "Vol -",
                    icon = Icons.AutoMirrored.Filled.VolumeDown,
                    testTag = "btn_vol_down",
                    onTrigger = { triggerMessage(MediaMessage(MediaAction.VOLUME_DOWN)) },
                )
                DockTapButton(
                    label = "Mute",
                    icon = Icons.AutoMirrored.Filled.VolumeOff,
                    testTag = "btn_mute",
                    onClick = { triggerMessage(MediaMessage(MediaAction.VOLUME_MUTE)) },
                )
                DockRepeatableButton(
                    label = "Vol +",
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    testTag = "btn_vol_up",
                    onTrigger = { triggerMessage(MediaMessage(MediaAction.VOLUME_UP)) },
                )
                DockTapButton(
                    label = "Keyboard",
                    icon = Icons.Default.Keyboard,
                    testTag = "btn_keyboard",
                    highlighted = isKeyboardOpen,
                    badge = keyboardHint && !isKeyboardOpen,
                    badgeTestTag = "keyboard_hint_badge",
                    onClick = {
                        if (currentHapticsEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onToggleKeyboard()
                    },
                )
            }
        }
    }
}

@Composable
private fun RowScope.DockTapButton(
    label: String,
    icon: ImageVector,
    testTag: String,
    highlighted: Boolean = false,
    badge: Boolean = false,
    badgeTestTag: String = "${testTag}_badge",
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val containerColor = if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier
            .weight(1f)
            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, if (badge) MaterialTheme.colorScheme.tertiary else borderColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            DockButtonContent(
                label = label,
                icon = icon,
                contentColor = contentColor,
            )
            if (badge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                        .testTag(badgeTestTag),
                )
            }
        }
    }
}

@Composable
private fun RowScope.DockRepeatableButton(
    label: String,
    icon: ImageVector,
    testTag: String,
    onTrigger: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    var isPressed by remember { mutableStateOf(false) }

    val containerColor = if (isPressed) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (isPressed) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (isPressed) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier
            .weight(1f)
            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
            .clip(shape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isPressed = true
                        val repeatJob = launch {
                            currentOnTrigger()
                            delay(REPEAT_INITIAL_DELAY_MS)
                            while (isActive) {
                                currentOnTrigger()
                                delay(REPEAT_INTERVAL_MS)
                            }
                        }
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            repeatJob.cancel()
                            isPressed = false
                        }
                    }
                }
            }
            .testTag(testTag),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        DockButtonContent(
            label = label,
            icon = icon,
            contentColor = contentColor,
        )
    }
}

@Composable
private fun DockButtonContent(
    label: String,
    icon: ImageVector,
    contentColor: Color,
) {
    Row(
        modifier = Modifier
            .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(18.dp),
            tint = contentColor,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
