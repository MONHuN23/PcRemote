package com.pcremote.client.ui.touchpad

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.controls.QuickControlsDock
import com.pcremote.client.ui.theme.AccentBlue
import com.pcremote.client.ui.theme.StatusConnectedColor
import com.pcremote.client.ui.theme.StatusConnectingColor
import com.pcremote.client.ui.theme.StatusDisconnectedColor
import com.pcremote.client.ui.theme.StatusErrorColor
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TouchpadScreen(
    uiState: UiState,
    onOpenConnectionSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onSendMessage: (ClientMessage) -> Boolean,
    modifier: Modifier = Modifier,
    onToggleMedia: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val displayMetrics = context.resources.displayMetrics
    val gestureProcessor = remember(displayMetrics.xdpi, displayMetrics.ydpi) {
        GestureProcessor(xdpi = displayMetrics.xdpi, ydpi = displayMetrics.ydpi)
    }

    val currentScrollSpeed by rememberUpdatedState(uiState.scrollSpeed)
    val currentNaturalScroll by rememberUpdatedState(uiState.naturalScroll)
    val currentHapticsEnabled by rememberUpdatedState(uiState.hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    val activePointers = remember { mutableStateMapOf<Long, Offset>() }
    var isDraggingVisual by remember { mutableStateOf(false) }

    fun dispatchEvents(events: List<GestureEvent>) {
        for (event in events) {
            when (event) {
                is GestureEvent.Message -> currentOnSendMessage(event.message)
                is GestureEvent.Haptic -> {
                    if (currentHapticsEnabled) {
                        val type = when (event.cue) {
                            HapticCue.TAP_LIGHT -> HapticFeedbackType.TextHandleMove
                            HapticCue.TAP_MEDIUM -> HapticFeedbackType.LongPress
                            HapticCue.DRAG_ENGAGE -> HapticFeedbackType.LongPress
                        }
                        haptic.performHapticFeedback(type)
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("touchpad_screen"),
    ) {
        TopStatusBar(
            connectionState = uiState.connectionState,
            currentHost = uiState.currentHost,
            onOpenConnectionSheet = onOpenConnectionSheet,
            onOpenSettingsSheet = onOpenSettingsSheet,
            isMediaOpen = uiState.isMediaSheetOpen,
            onToggleMedia = onToggleMedia,
        )

        // Touchpad surface (~80-85% of available height above QuickControlsDock)
        val borderColor = if (isDraggingVisual) {
            AccentBlue.copy(alpha = 0.7f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .systemGestureExclusion()
                .testTag("touchpad_surface"),
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF0D111A),
            border = BorderStroke(1.dp, borderColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(uiState.scrollSpeed, uiState.naturalScroll) {
                        coroutineScope {
                            var longPressJob: Job? = null
                            try {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val changes = event.changes
                                        if (changes.isEmpty()) continue

                                        activePointers.clear()
                                        for (change in changes) {
                                            if (change.pressed) {
                                                activePointers[change.id.value] = change.position
                                            }
                                        }

                                        val samples = buildChronologicalTouchSamples(changes)
                                        changes.forEach { it.consume() }

                                        val events = gestureProcessor.processFrame(
                                            samples = samples,
                                            scrollSpeed = currentScrollSpeed,
                                            naturalScroll = currentNaturalScroll,
                                        )
                                        dispatchEvents(events)
                                        isDraggingVisual = gestureProcessor.isDraggingActive

                                        val pressedChanges = changes.filter { it.pressed }
                                        if (pressedChanges.size == 1 && !gestureProcessor.isDraggingActive) {
                                            val downTime = samples.lastOrNull()?.uptimeMs
                                                ?: pressedChanges.first().uptimeMillis
                                            if (longPressJob == null || !longPressJob!!.isActive) {
                                                longPressJob = launch {
                                                    delay(GestureProcessor.LONG_PRESS_DRAG_MS)
                                                    val tickEvents = gestureProcessor.onLongPressTick(
                                                        downTime + GestureProcessor.LONG_PRESS_DRAG_MS,
                                                    )
                                                    dispatchEvents(tickEvents)
                                                    isDraggingVisual = gestureProcessor.isDraggingActive
                                                }
                                            }
                                        } else {
                                            longPressJob?.cancel()
                                            longPressJob = null
                                        }
                                    }
                                }
                            } finally {
                                longPressJob?.cancel()
                                activePointers.clear()
                                isDraggingVisual = false
                                dispatchEvents(gestureProcessor.onCancel())
                            }
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    for (pos in activePointers.values) {
                        val radius = 54.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    AccentBlue.copy(alpha = 0.24f),
                                    AccentBlue.copy(alpha = 0.08f),
                                    Color.Transparent,
                                ),
                                center = pos,
                                radius = radius,
                            ),
                            radius = radius,
                            center = pos,
                        )
                        drawCircle(
                            color = AccentBlue.copy(alpha = 0.45f),
                            radius = 6.dp.toPx(),
                            center = pos,
                        )
                    }
                }

                Text(
                    text = if (isDraggingVisual) "Dragging" else "Touchpad",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = if (isDraggingVisual) 0.7f else 0.25f,
                    ),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("touchpad_hint"),
                )
            }
        }

        QuickControlsDock(
            hapticsEnabled = uiState.hapticsEnabled,
            isKeyboardOpen = uiState.isKeyboardSheetOpen,
            keyboardHint = uiState.showKeyboardHint,
            onSendMessage = onSendMessage,
            onToggleKeyboard = onToggleKeyboard,
        )
    }
}

@Composable
private fun TopStatusBar(
    connectionState: ConnectionState,
    currentHost: String?,
    onOpenConnectionSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
    isMediaOpen: Boolean,
    onToggleMedia: () -> Unit,
) {
    val (dotColor, statusLabel, hostLabel) = when (connectionState) {
        is ConnectionState.Connected -> Triple(
            StatusConnectedColor,
            "Connected",
            connectionState.hostname ?: currentHost,
        )
        is ConnectionState.Connecting -> Triple(
            StatusConnectingColor,
            "Connecting...",
            currentHost,
        )
        is ConnectionState.Authenticating -> Triple(
            StatusConnectingColor,
            "Authenticating...",
            connectionState.hostname ?: currentHost,
        )
        is ConnectionState.Reconnecting -> Triple(
            StatusConnectingColor,
            "Reconnecting...",
            currentHost,
        )
        is ConnectionState.PinRequired -> Triple(
            StatusConnectingColor,
            "PIN Required",
            connectionState.hostname ?: currentHost,
        )
        is ConnectionState.ReplacedElsewhere -> Triple(
            StatusErrorColor,
            "Replaced Elsewhere",
            currentHost,
        )
        is ConnectionState.Disconnected -> Triple(
            StatusDisconnectedColor,
            "Disconnected",
            currentHost,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Button, onClick = onOpenConnectionSheet)
                .testTag("connection_status_badge"),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!hostLabel.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "• $hostLabel",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Media: play/pause and +/-15 s for the video playing on the PC (no fullscreen needed).
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Button, onClick = onToggleMedia)
                .testTag("btn_media"),
            shape = RoundedCornerShape(50),
            color = if (isMediaOpen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                if (isMediaOpen) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.PlayCircle,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (isMediaOpen) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Media",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isMediaOpen) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }

        IconButton(
            onClick = onOpenSettingsSheet,
            modifier = Modifier.testTag("btn_settings"),
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = "Settings",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun buildChronologicalTouchSamples(
    changes: List<PointerInputChange>,
): List<TouchSample> {
    if (changes.isEmpty()) return emptyList()

    val currentUptimeMs = changes.maxOf { it.uptimeMillis }
    val historicalTimestamps = sortedSetOf<Long>()
    for (change in changes) {
        for (hist in change.historical) {
            if (hist.uptimeMillis < currentUptimeMs) {
                historicalTimestamps.add(hist.uptimeMillis)
            }
        }
    }

    if (historicalTimestamps.isEmpty()) {
        return listOf(
            TouchSample(
                uptimeMs = currentUptimeMs,
                pointers = changes.map { change ->
                    TouchPointer(
                        id = change.id.value,
                        xPx = change.position.x,
                        yPx = change.position.y,
                        pressed = change.pressed,
                    )
                },
            ),
        )
    }

    val samples = ArrayList<TouchSample>(historicalTimestamps.size + 1)
    for (ts in historicalTimestamps) {
        val pointersAtTs = changes.map { change ->
            val histAtOrBefore = change.historical.lastOrNull { it.uptimeMillis <= ts }
            val wasPressedAtTs = histAtOrBefore != null || change.previousPressed
            val pos = histAtOrBefore?.position ?: change.previousPosition
            TouchPointer(
                id = change.id.value,
                xPx = pos.x,
                yPx = pos.y,
                pressed = wasPressedAtTs,
            )
        }
        samples.add(TouchSample(uptimeMs = ts, pointers = pointersAtTs))
    }

    samples.add(
        TouchSample(
            uptimeMs = currentUptimeMs,
            pointers = changes.map { change ->
                TouchPointer(
                    id = change.id.value,
                    xPx = change.position.x,
                    yPx = change.position.y,
                    pressed = change.pressed,
                )
            },
        ),
    )

    return samples
}
