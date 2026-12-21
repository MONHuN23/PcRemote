package com.pcremote.client.ui.touchpad

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MouseAction
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.DesktopWindows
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
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.controls.QuickControlsDock
import com.pcremote.client.ui.media.QuickPlaybackControls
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
    onMediaCommand: (MediaSessionAction, Float) -> Boolean = { _, _ -> false },
    onVideoKey: (KeyMessage) -> Boolean = { onSendMessage(it) },
    onToggleMedia: () -> Unit = {},
    onToggleDisplays: () -> Unit = {},
    registerReset: (((Boolean) -> Unit)?) -> Unit = {},
    onDragLockChange: (Boolean) -> Unit = {},
    onReleaseFailure: () -> Unit = {},
    uptimeMs: () -> Long = SystemClock::uptimeMillis,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val displayMetrics = context.resources.displayMetrics
    val session = (uiState.connectionState as? ConnectionState.Connected)?.sessionId
    val overlays = listOf(
        uiState.isKeyboardSheetOpen, uiState.isSettingsSheetOpen, uiState.isConnectionSheetOpen,
        uiState.isMediaSheetOpen, uiState.isDisplaySheetOpen,
    )
    val gestureProcessor = remember(
        displayMetrics.xdpi, displayMetrics.ydpi, uiState.dragLockEnabled, uiState.gestures, session, overlays,
    ) {
        GestureProcessor(displayMetrics.xdpi, displayMetrics.ydpi, uiState.dragLockEnabled, uiState.gestures)
    }

    val currentHapticsEnabled by rememberUpdatedState(uiState.hapticsEnabled)
    val keyboard by rememberUpdatedState(onToggleKeyboard)
    val mediaCommand by rememberUpdatedState(onMediaCommand)
    var seekPending by remember(session, overlays) { mutableStateOf(false) }
    fun unavailable() {
        android.widget.Toast.makeText(context, "Seek unavailable for this player", android.widget.Toast.LENGTH_SHORT).show()
    }
    fun sendSeek(seconds: Float): Boolean {
        val sent = mediaCommand(MediaSessionAction.SEEK, seconds)
        seekPending = sent
        if (!sent) unavailable()
        return sent
    }
    androidx.compose.runtime.LaunchedEffect(uiState.media.lastResultAtMs, uiState.media.supported) {
        if (seekPending && (!uiState.media.supported || uiState.media.lastResult != null)) {
            if (!uiState.media.supported || uiState.media.lastResult != "ok") unavailable()
            seekPending = false
        }
    }
    val send by rememberUpdatedState(onSendMessage)
    val lockChanged by rememberUpdatedState(onDragLockChange)
    val releaseFailed by rememberUpdatedState(onReleaseFailure)
    val activePointers = remember(gestureProcessor) { mutableStateMapOf<Long, Offset>() }
    var isDraggingVisual by remember(gestureProcessor) { mutableStateOf(false) }
    var locked by remember(gestureProcessor) { mutableStateOf(false) }
    var deadlineJob by remember(gestureProcessor) { mutableStateOf<Job?>(null) }

    fun dispatchEvents(events: List<GestureEvent>): Boolean {
        var success = true
        for (event in events) {
            when (event) {
                GestureEvent.Keyboard -> if (session != null) keyboard()
                is GestureEvent.Seek -> sendSeek(event.seconds)
                is GestureEvent.Message -> {
                    val message = event.message
                    if (!send(message)) {
                        success = false
                        deadlineJob?.cancel()
                        gestureProcessor.onCancel()
                        activePointers.clear()
                        // The wire may already hold a down, even when a later
                        // move failed in the same coalesced batch.
                        if (isDraggingVisual || (message as? MouseButtonMessage)?.action == MouseAction.UP) {
                            releaseFailed()
                        }
                        isDraggingVisual = false
                        break
                    }
                    if (message is MouseButtonMessage) isDraggingVisual = message.action == MouseAction.DOWN
                }
                is GestureEvent.Haptic -> if (currentHapticsEnabled) {
                    val type = when (event.cue) {
                        HapticCue.TAP_LIGHT, HapticCue.DRAG_DROP -> HapticFeedbackType.TextHandleMove
                        HapticCue.TAP_MEDIUM -> HapticFeedbackType.LongPress
                        HapticCue.DRAG_ENGAGE -> HapticFeedbackType.GestureThresholdActivate
                    }
                    haptic.performHapticFeedback(type)
                }
            }
        }
        if (locked != gestureProcessor.isLocked) {
            locked = gestureProcessor.isLocked
            lockChanged(locked)
        }
        return success
    }

    fun reset(flushPending: Boolean = false): Boolean {
        deadlineJob?.cancel()
        activePointers.clear()
        return dispatchEvents(gestureProcessor.onCancel(flushPending))
    }

    DisposableEffect(gestureProcessor) {
        registerReset { flush -> reset(flush) }
        onDispose {
            registerReset(null)
            reset()
        }
    }
    BackHandler(enabled = isDraggingVisual) { reset() }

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
            displays = uiState.displays,
            isDisplaysOpen = uiState.isDisplaySheetOpen,
            onToggleDisplays = onToggleDisplays,
        )

        // Touchpad surface (~80-85% of available height above QuickControlsDock)
        val borderColor = if (isDraggingVisual) {
            AccentBlue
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
            border = BorderStroke(if (locked) 3.dp else 1.dp, borderColor),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize()
                        .semantics { if (locked) stateDescription = "Dragging · tap to drop" }
                        .pointerInput(gestureProcessor, uiState.scrollSpeed, uiState.naturalScroll) {
                            coroutineScope {
                                var scheduled: Long? = null
                                try {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val changes = awaitPointerEvent(PointerEventPass.Main).changes
                                            if (changes.isEmpty()) continue
                                            if (changes.any { it.isConsumed } ||
                                                (activePointers.isEmpty() && changes.any { it.previousPressed })
                                            ) {
                                                changes.forEach { it.consume() }
                                                reset()
                                                continue
                                            }
                                            activePointers.clear()
                                            for (change in changes) {
                                                if (change.pressed) activePointers[change.id.value] = change.position
                                            }
                                            val samples = buildChronologicalTouchSamples(changes)
                                            changes.forEach { it.consume() }
                                            dispatchEvents(
                                                gestureProcessor.processFrame(
                                                    samples, uiState.scrollSpeed, uiState.naturalScroll,
                                                ),
                                            )
                                            val deadline = gestureProcessor.nextDeadlineMs
                                            if (scheduled == deadline && deadlineJob?.isActive == true) continue
                                            deadlineJob?.cancel()
                                            scheduled = deadline
                                            if (deadline != null) {
                                                deadlineJob = launch {
                                                    delay((deadline - uptimeMs()).coerceAtLeast(0))
                                                    if (gestureProcessor.nextDeadlineMs == deadline) {
                                                        dispatchEvents(gestureProcessor.onLongPressTick(deadline))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } finally {
                                    reset()
                                }
                            }
                        },
                )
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

                val failure = uiState.errorMessage?.takeIf { it.startsWith("Disconnected") }
                Text(
                    text = when {
                        locked -> "Dragging · tap to drop"
                        isDraggingVisual -> "Dragging"
                        else -> failure ?: "Touchpad"
                    },
                    style = if (locked) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = if (isDraggingVisual || failure != null) 1f else 0.25f,
                    ),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("touchpad_hint"),
                )
                if (!isDraggingVisual) {
                    val playback = uiState.media.targetSession?.takeIf {
                        session != null && overlays.none { open -> open } &&
                            uiState.media.supported && uiState.media.available &&
                            (it.isPlaying || it.status == "paused") && (it.canPlayPause || it.canSeek)
                    }
                    if (playback != null) {
                        Box(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                            key(playback.id) {
                                QuickPlaybackControls(
                                    target = playback,
                                    fullscreen = uiState.media.videoFullscreen,
                                    onCommand = { action, offset ->
                                        if (reset(true)) {
                                            val sent = if (action == MediaSessionAction.SEEK) sendSeek(offset)
                                            else mediaCommand(action, offset)
                                            if (sent) dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                        }
                                    },
                                    onVideoKey = { message ->
                                        if (reset(true) && onVideoKey(message)) {
                                            dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (uiState.dragLockEnabled) {
                        val stack = playback != null && (maxWidth < 332.dp || LocalDensity.current.fontScale > 1.2f)
                        FilledTonalButton(
                            onClick = {
                                if (reset()) dispatchEvents(
                                    listOf(
                                        GestureEvent.Message(ClickMessage(MouseButton.LEFT, 2)),
                                        GestureEvent.Haptic(HapticCue.TAP_LIGHT),
                                    ),
                                )
                            },
                            modifier = Modifier.align(Alignment.BottomEnd)
                                .padding(end = 8.dp, bottom = if (stack) 60.dp else 8.dp)
                                .testTag("double_click"),
                        ) { Text("Double click") }
                    }
                }
            }
        }

        key(gestureProcessor) {
            QuickControlsDock(
                hapticsEnabled = uiState.hapticsEnabled,
                isKeyboardOpen = uiState.isKeyboardSheetOpen,
                keyboardHint = uiState.showKeyboardHint,
                onSendMessage = { message -> reset(true) && send(message) },
                onToggleKeyboard = { if (reset()) onToggleKeyboard() },
            )
        }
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
    displays: DisplayUiState = DisplayUiState(),
    isDisplaysOpen: Boolean = false,
    onToggleDisplays: () -> Unit = {},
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

    BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding()) {
        val compact = maxWidth < 390.dp || LocalDensity.current.fontScale > 1.2f
        val showHost = !compact && (!displays.hasChoice || maxWidth >= 480.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
                    if (showHost && !hostLabel.isNullOrBlank()) {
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

            // Displays: only when the PC has 2+ screens (desk monitors + TV). Shows the lock.
            if (connectionState is ConnectionState.Connected && (displays.hasChoice || displays.locked != null)) {
                DisplaysChip(displays = displays, isOpen = isDisplaysOpen, onClick = onToggleDisplays)
                Spacer(modifier = Modifier.width(6.dp))
            }

            // Media: play/pause and +/-15 s for the video playing on the PC (no fullscreen needed).
            Surface(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
                        contentDescription = if (compact) "Media" else null,
                        modifier = Modifier.size(18.dp),
                        tint = if (isMediaOpen) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    if (!compact) Spacer(modifier = Modifier.width(6.dp))
                    if (!compact) Text(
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
}

@Composable
private fun DisplaysChip(displays: DisplayUiState, isOpen: Boolean, onClick: () -> Unit) {
    val locked = displays.lockedDisplay
    val content = if (isOpen) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else if (locked != null) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("btn_displays"),
        shape = RoundedCornerShape(50),
        color = if (isOpen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (isOpen || locked != null) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (locked != null) Icons.Default.Lock else Icons.Default.DesktopWindows,
                contentDescription = if (locked != null) "Cursor locked to ${locked.label}" else "Displays",
                modifier = Modifier.size(18.dp),
                tint = content,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = locked?.label ?: displays.displays.size.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = 72.dp)
                    .testTag("displays_chip_label"),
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
