package com.pcremote.client.ui.touchpad

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.controls.QuickControlsDock
import com.pcremote.client.ui.media.QuickPlaybackControls
import com.pcremote.client.ui.theme.*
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
    onJumpMedia: (String) -> Boolean = { false },
    onAutoJumpMedia: (() -> Boolean)? = null,
    onOpenMediaTabs: () -> Unit = {},
    onJumpTab: (String, Boolean) -> Boolean = { _, _ -> false },
    onToggleMedia: () -> Unit = {},
    onToggleDisplays: () -> Unit = {},
    registerReset: (((Boolean) -> Unit)?) -> Unit = {},
    onDragLockChange: (Boolean) -> Unit = {},
    onReleaseFailure: () -> Unit = {},
    feedback: (String) -> Unit = {},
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
        feedback("Seek unavailable for this player")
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

    BoxWithConstraints(modifier.fillMaxSize()) {
        val single = dockHeight(maxWidth, maxHeight) == 56.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .testTag("touchpad_screen"),
        ) {
            TopStatusBar(
                connectionState = uiState.connectionState,
                currentHost = uiState.hostname,
                onOpenConnectionSheet = onOpenConnectionSheet,
                onOpenSettingsSheet = onOpenSettingsSheet,
                isMediaOpen = uiState.isMediaSheetOpen,
                onToggleMedia = onToggleMedia,
                displays = uiState.displays,
                isDisplaysOpen = uiState.isDisplaySheetOpen,
                onToggleDisplays = onToggleDisplays,
            )

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp).padding(top = 4.dp)
                    .semantics { contentDescription = "Touchpad" }
                    .systemGestureExclusion()
                    .testTag("touchpad_surface"),
                shape = RoundedCornerShape(12.dp),
                color = Pad,
                border = if (isDraggingVisual) BorderStroke(if (locked) 3.dp else 2.dp, AccentBlue) else null,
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
                            drawCircle(AccentBlue.copy(alpha = .16f), 24.dp.toPx(), pos)
                            drawCircle(
                                color = AccentBlue.copy(alpha = 0.45f),
                                radius = 6.dp.toPx(),
                                center = pos,
                            )
                        }
                    }

                    val hint = when {
                        locked -> "Dragging · tap to drop"
                        isDraggingVisual -> "Dragging"
                        uiState.isSettingsSheetOpen || uiState.isConnectionSheetOpen -> null
                        session != null -> null
                        uiState.connectionState == ConnectionState.Disconnected -> "Disconnected · tap connection status"
                        else -> uiState.connectionState.status
                    }
                    if (hint != null) Text(hint, Modifier.align(Alignment.Center).testTag("touchpad_hint")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (isDraggingVisual) TextPrimary else TextSecondary, style = Section)

                    if (!isDraggingVisual && session != null && overlays.none { it }) {
                        val playback = uiState.media.targetSession?.takeIf {
                            uiState.media.supported && uiState.media.available &&
                                (it.isPlaying || it.status == "paused")
                        }
                        val showDoubleClick = uiState.dragLockEnabled
                        if (playback != null || showDoubleClick) {
                            val measure = widths(Detail)
                            val jumpExtra = if (uiState.media.hasJumpChoice) 49.dp else 0.dp
                            val seekWidth = maxOf(48.dp, measure("−15s") + 4.dp, measure("+15s") + 4.dp)
                            val doubleWidth = maxOf(48.dp, measure("Double click") + 24.dp)
                            val doubleMin = if (showDoubleClick) maxOf(48.dp, measure("2×") + 8.dp) else 0.dp
                            val available = (maxWidth - 16.dp).coerceAtLeast(0.dp)
                            val gap = if (playback != null && showDoubleClick) 8.dp else 0.dp
                            val wrap = playback != null && (240.dp + jumpExtra + gap + doubleMin > available)
                            val glyph = if (wrap) {
                                48.dp + seekWidth * 2 + gap + doubleMin > available
                            } else {
                                144.dp + jumpExtra + seekWidth * 2 + gap + doubleMin > available
                            }
                            val clusterWidth = when {
                                playback == null -> 0.dp
                                wrap -> maxOf(if (glyph) 144.dp else 48.dp + seekWidth * 2, 96.dp + jumpExtra)
                                else -> if (glyph) 240.dp + jumpExtra else 144.dp + jumpExtra + seekWidth * 2
                            }
                            val doubleText = doubleWidth + gap + clusterWidth <= available
                            if (playback != null) key(playback.id) {
                                QuickPlaybackControls(
                                    target = playback, glyph = glyph, seekWidth = seekWidth, wrap = wrap,
                                    media = uiState.media,
                                    onOpenTabs = onOpenMediaTabs,
                                    onJumpTab = { id, fullscreen ->
                                        if (reset(true) && onJumpTab(id, fullscreen)) {
                                            dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                        }
                                    },
                                    onAutoJump = onAutoJumpMedia?.let { fn ->
                                        {
                                            if (reset(true) && fn()) {
                                                dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                            }
                                        }
                                    },
                                    onJump = { id ->
                                        if (reset(true) && onJumpMedia(id)) {
                                            dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                        }
                                    },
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
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 8.dp, bottom = 8.dp),
                                )
                            }
                            if (showDoubleClick) {
                                ActionTile(
                                    "Double click",
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = 8.dp, bottom = 8.dp)
                                        .testTag("double_click"),
                                    label = if (doubleText) "Double click" else "2×",
                                    style = Detail,
                                    ink = TextPrimary,
                                    fill = ControlSurface,
                                    outlined = true,
                                    padding = if (doubleText) 12.dp else 4.dp,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    if (reset()) dispatchEvents(listOf(
                                        GestureEvent.Message(ClickMessage(MouseButton.LEFT, 2)),
                                        GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
                                }
                            }
                        }
                    }
                }
            }

            if (!uiState.isKeyboardSheetOpen && !uiState.isMediaSheetOpen && !uiState.isDisplaySheetOpen) {
            key(gestureProcessor) {
                QuickControlsDock(
                    connected = session != null,
                    single = single,
                    hapticsEnabled = uiState.hapticsEnabled,
                    isKeyboardOpen = uiState.isKeyboardSheetOpen,
                    keyboardHint = uiState.showKeyboardHint,
                    onSendMessage = { message -> reset(true) && send(message) },
                    onToggleKeyboard = { if (reset(true)) onToggleKeyboard() },
                )
            }
        }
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
    val display = connectionState is ConnectionState.Connected && (displays.hasChoice || displays.locked != null)
    val measure = widths(Detail)
    val lock = displays.lockedDisplay
    Row(Modifier.height(48.dp).fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().testTag("connection_status_badge")
            .clickable(role = Role.Button, onClick = onOpenConnectionSheet)
            .semantics {
                contentDescription = listOfNotNull(connectionState.status, currentHost).joinToString(", ")
            }.padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
            val text = connectionState.status
            val showHost = currentHost != null && LocalDensity.current.fontScale <= 1.3f
            if (showHost || measure(text) + 12.dp <= maxWidth) {
                Column {
                    if (showHost) Text(currentHost.orEmpty(), style = Compact, color = TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ConnectionStatus(connectionState, singleLine = true)
                }
            } else Icon(when (connectionState) {
                is ConnectionState.Connected -> Icons.Default.CheckCircle
                is ConnectionState.PinRequired -> Icons.Default.Lock
                is ConnectionState.NoPinConfirmation -> Icons.Default.LockOpen
                ConnectionState.ReplacedElsewhere -> Icons.Default.DevicesOther
                ConnectionState.Disconnected -> Icons.Default.LinkOff
                else -> Icons.Default.Sync
            }, null, Modifier.size(20.dp), tint = TextPrimary)
        }
        if (display) {
            val lockedLabel = lock?.label?.takeIf { LocalDensity.current.fontScale <= 1.3f }
            if (lock == null) {
                val count = displays.displays.size
                val tint = if (isDisplaysOpen) OnSelectedBlue else TextPrimary
                Row(
                    Modifier.height(48.dp).widthIn(min = 48.dp).testTag("btn_displays")
                        .background(if (isDisplaysOpen) Selected else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onToggleDisplays)
                        .semantics {
                            contentDescription = if (count > 0) "$count displays" else "Displays"
                            selected = isDisplaysOpen
                        }.padding(horizontal = 8.dp),
                    Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.DesktopWindows, null, Modifier.size(20.dp), tint = tint)
                    if (count > 0) {
                        Text(
                            count.toString(),
                            Modifier.testTag("displays_count"),
                            color = tint,
                            style = Compact,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            } else if (lockedLabel == null) {
                ActionTile("Cursor locked to ${lock.label}",
                    Modifier.testTag("btn_displays"),
                    Icons.Default.Lock,
                    ink = AccentBlue,
                    chosen = isDisplaysOpen, flat = true, click = onToggleDisplays)
            } else Row(Modifier.height(48.dp).widthIn(min = 48.dp, max = 96.dp).testTag("btn_displays")
                .background(if (isDisplaysOpen) Selected else Color.Transparent, RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onToggleDisplays)
                .semantics { selected = isDisplaysOpen }.padding(horizontal = 4.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Icon(Icons.Default.Lock, "Cursor locked to $lockedLabel", Modifier.size(20.dp), tint = AccentBlue)
                Text(lockedLabel, Modifier.testTag("displays_chip_label"), color = AccentBlue,
                    style = Compact, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val mediaTint = if (isMediaOpen) OnSelectedBlue else TextPrimary
        Row(
            Modifier.height(48.dp).widthIn(min = 48.dp).testTag("btn_media")
                .background(if (isMediaOpen) Selected else Color.Transparent, RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onToggleMedia)
                .semantics { selected = isMediaOpen }
                .padding(horizontal = 8.dp),
            Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.PlayCircleOutline, null, Modifier.size(20.dp), tint = mediaTint)
            Text("Media", color = mediaTint, style = Compact, maxLines = 1, softWrap = false)
        }
        ActionTile("Settings", Modifier.testTag("btn_settings"), Icons.Outlined.Settings,
            flat = true, click = onOpenSettingsSheet)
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
