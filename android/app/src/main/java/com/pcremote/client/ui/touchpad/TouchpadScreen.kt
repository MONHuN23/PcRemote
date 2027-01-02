package com.pcremote.client.ui.touchpad

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.BrowserPlacement
import com.pcremote.client.ui.controls.BrowserButtons
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.controls.QuickControlsDock
import com.pcremote.client.ui.display.pcPointer
import com.pcremote.client.ui.display.pointerPlace
import com.pcremote.client.ui.display.rememberPointer
import com.pcremote.client.ui.media.*
import com.pcremote.client.ui.connection.AttemptCard
import com.pcremote.client.ui.connection.BusyNotice
import com.pcremote.client.ui.connection.ConnectionNotice
import com.pcremote.client.ui.connection.hasNotice
import com.pcremote.client.ui.power.*
import com.pcremote.client.ui.theme.*
import com.pcremote.client.ui.timer.timerDetail
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TouchpadScreen(
    uiState: UiState,
    onOpenConnectionSheet: () -> Unit,
    onToggleControls: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onSendMessage: (ClientMessage) -> Boolean,
    modifier: Modifier = Modifier,
    onMediaCommand: (MediaSessionAction, Float) -> Boolean = { _, _ -> false },
    onVideoKey: (KeyMessage) -> Boolean = { onSendMessage(it) },
    onChooseMedia: (String, Boolean) -> Boolean = { _, _ -> false },
    onAutoMedia: () -> Unit = {},
    onAutoJumpMedia: () -> Boolean = { false },
    onOpenMediaTabs: () -> Unit = {},
    onJumpTab: (String, Boolean) -> Boolean = { _, _ -> false },
    onToggleMedia: () -> Unit = {},
    onToggleDisplays: () -> Unit = {},
    onTogglePower: () -> Unit = {},
    onPower: (PowerAction) -> Unit = {},
    onConfirmPower: (Boolean) -> Unit = {},
    onOpenTimer: () -> Unit = {},
    timerClock: () -> Long = { 0L },
    /** The PC's cursor right now, where the PC tells. Read only while drawing. */
    cursor: () -> CursorMessage? = { null },
    /** A finger has come down on the pad, or the last one has left it. */
    onTouching: (Boolean) -> Unit = {},
    onReconnect: () -> Unit = {},
    /** Also Cancel while the phone tries to connect. */
    onDisconnect: () -> Unit = {},
    onConnectToHost: (String, Int) -> Unit = { _, _ -> },
    /** How many pixels of the pad an open panel covers from below. */
    covered: () -> Int = { 0 },
    registerReset: (((Boolean) -> Unit)?) -> Unit = {},
    onDragLockChange: (Boolean) -> Unit = {},
    onReleaseFailure: () -> Unit = {},
    onBrowser: () -> Unit = {},
    feedback: (String) -> Unit = {},
    uptimeMs: () -> Long = SystemClock::uptimeMillis,
    /** Takes the place of the buttons under the pad while the Media panel is open. */
    mediaPanel: @Composable (PadCards, Modifier) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val displayMetrics = context.resources.displayMetrics
    val stage = uiState.power.stage
    // A PC that is locked or going off counts as gone, even if the connection still lives.
    val session = (uiState.connectionState as? ConnectionState.Connected)?.sessionId.takeIf { stage == null }
    val browser = uiState.browser.takeIf {
        session != null && !uiState.onRemote && it.enabled &&
            (uiState.browserRef.isNotEmpty() || (!it.automatic && it.placement != BrowserPlacement.PANEL))
    }
    val overlay = browser?.placement == BrowserPlacement.OVERLAY
    val turns = LocalTurns.current
    val overlays = listOf(
        uiState.isKeyboardSheetOpen, uiState.isSettingsSheetOpen, uiState.isConnectionSheetOpen,
        uiState.isMediaSheetOpen, uiState.isDisplaySheetOpen, uiState.isControlsSheetOpen,
    )
    val gestureProcessor = remember(
        displayMetrics.xdpi, displayMetrics.ydpi, uiState.dragLockEnabled, uiState.gestures, session, overlays, turns.lost,
    ) {
        GestureProcessor(displayMetrics.xdpi, displayMetrics.ydpi, uiState.dragLockEnabled, uiState.gestures)
    }

    val currentHapticsEnabled by rememberUpdatedState(uiState.hapticsEnabled)
    val keyboard by rememberUpdatedState(onToggleKeyboard)
    val mediaCommand by rememberUpdatedState(onMediaCommand)
    var seekPending by remember(session, overlays, turns.lost) { mutableStateOf(false) }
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

    // Positions invalidate the Canvas. Only first contact and final lift affect the screen.
    val hasFingers by remember(gestureProcessor) { derivedStateOf { activePointers.isNotEmpty() } }
    val touching = session != null && hasFingers
    val currentTouching by rememberUpdatedState(onTouching)
    LaunchedEffect(touching) { currentTouching(touching) }

    DisposableEffect(gestureProcessor) {
        registerReset { flush -> reset(flush) }
        onDispose {
            registerReset(null)
            reset()
        }
    }
    BackHandler(enabled = isDraggingVisual) { reset() }

    val media = uiState.media
    val playback = media.targetSession?.takeIf { session != null && media.supported && media.available && it.isEligibleForJump }
    val cards = remember(session, overlays) { PadCards() }
    val panelOpen = uiState.isKeyboardSheetOpen || uiState.isMediaSheetOpen || uiState.isDisplaySheetOpen ||
        uiState.isControlsSheetOpen
    fun tap(sent: Boolean) {
        if (sent) dispatchEvents(listOf(GestureEvent.Haptic(HapticCue.TAP_LIGHT)))
    }
    val lastButton: @Composable (Modifier) -> Unit = { place ->
        val double = uiState.lastButton == LastButton.DOUBLE_CLICK
        LastButtonTile(uiState.lastButton, uiState.zoomed, place) {
            // A tap that still waits for a second one would make this a triple click.
            val ready = reset(flushPending = !double)
            when (uiState.lastButton) {
                // Only opens the panel: nothing there acts on the PC by itself.
                LastButton.CONTROLS -> if (ready) onToggleControls()
                LastButton.DOUBLE_CLICK -> tap(ready && send(ClickMessage(MouseButton.LEFT, 2)))
                LastButton.ZOOM -> tap(ready && send(if (uiState.zoomed) ZOOM_OFF else ZOOM_IN))
            }
        }
    }
    val quickRow: @Composable (Modifier) -> Unit = { place ->
        if (playback != null) key(playback.id) {
            QuickRow(
                media, playback, cards.open == PadCardKind.JUMP,
                onCommand = { action, offset ->
                    if (reset(true)) tap(if (action == MediaSessionAction.SEEK) sendSeek(offset) else mediaCommand(action, offset))
                },
                onFullscreen = { full -> tap(reset(true) && onVideoKey(KeyMessage(if (full) "escape" else "f"))) },
                onJump = { cards.close(); tap(reset(true) && onAutoJumpMedia()) },
                onToggleList = { if (reset(true)) cards.toggle(PadCardKind.JUMP) },
                modifier = place,
            ) { lastButton(Modifier) }
        }
    }
    LaunchedEffect(cards.open) { if (cards.open == PadCardKind.JUMP) onOpenMediaTabs() }
    LaunchedEffect(playback == null) { if (playback == null) cards.close() }

    BoxWithConstraints(modifier.fillMaxSize()) {
        // Low and wide, such as a phone on its side: one row of buttons, and panels beside the pad.
        val single = dockHeight(maxWidth, maxHeight) == 56.dp
        val barHeight = topBarHeight(maxHeight)
        val room = maxHeight - barHeight
        val panelMax = room - minOf(132.dp, room * .4f)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .testTag("touchpad_screen"),
        ) {
            TopStatusBar(
                height = barHeight,
                connectionState = uiState.connectionState,
                currentHost = uiState.hostname,
                onOpenConnectionSheet = onOpenConnectionSheet,
                isControlsOpen = uiState.isControlsSheetOpen,
                onToggleControls = onToggleControls,
                isMediaOpen = uiState.isMediaSheetOpen,
                onToggleMedia = onToggleMedia,
                displays = uiState.displays,
                isDisplaysOpen = uiState.isDisplaySheetOpen,
                onToggleDisplays = onToggleDisplays,
                status = uiState.status,
                powerStage = stage,
                isPowerOpen = uiState.power.menuOpen,
                onTogglePower = onTogglePower,
                hasUpdate = uiState.update.hasUnseenUpdate,
            )
            // The pad ends above an open panel, but always keeps a strip to touch. On its side the panel leaves room beside it.
            val under = with(LocalDensity.current) { covered().toDp() }
            val lift = if (under > 0.dp && !single) (under + 8.dp).coerceAtMost((room - 72.dp).coerceAtLeast(0.dp)) else 0.dp
            Row(Modifier.weight(1f).fillMaxWidth()) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 12.dp).padding(top = 4.dp, bottom = lift)
                    .semantics { contentDescription = "Touchpad" }
                    .systemGestureExclusion()
                    .testTag("touchpad_surface"),
                shape = RoundedCornerShape(24.dp),
                color = Pad,
                border = if (isDraggingVisual) BorderStroke(if (locked) 3.dp else 2.dp, AccentBlue) else BorderStroke(1.dp, PadEdge),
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

                    // Only looks: the whole pad stands for the display that the cursor is on.
                    val arrow = rememberPointer()
                    val currentCursor by rememberUpdatedState(cursor)
                    val shown by androidx.compose.animation.core.animateFloatAsState(if (touching) 1f else 0f,
                        androidx.compose.animation.core.tween(if (touching) 80 else 400, if (touching) 0 else 900))
                    if (session != null) Canvas(Modifier.fillMaxSize().testTag("touchpad_pointer")) {
                        val place = pointerPlace(currentCursor(), uiState.displays.displays)
                        if (place != null && shown > 0f) pcPointer(arrow, Offset(
                            size.width * place.x, size.height * place.y), 25.dp, alpha = shown)
                    }

                    // An open panel leaves the pad too little room.
                    val noticed = session == null && stage == null && !panelOpen && uiState.connectionState.hasNotice
                    val busy = turns.busy && session != null
                    val hint = when {
                        busy -> null
                        locked -> "Dragging · tap to drop"
                        isDraggingVisual -> "Dragging"
                        stage != null -> null
                        uiState.isSettingsSheetOpen || uiState.isConnectionSheetOpen -> null
                        session != null -> null
                        noticed -> null
                        else -> uiState.connectionState.status
                    }
                    if (hint != null) Text(hint, Modifier.align(Alignment.Center).testTag("touchpad_hint")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (isDraggingVisual) TextPrimary else TextSecondary, style = Section)
                    else if (panelOpen && cards.open == null && stage == null && !busy) Text("Touchpad", Modifier.align(Alignment.Center)
                        .clearAndSetSemantics {}, color = PadLabel, style = Body)

                    if (stage != null) PowerNotice(
                        stage = stage,
                        attempts = if (!uiState.connectionState.isTrying) null else ({
                            AttemptCard(uiState.connectionState, uiState.onRemote, onDisconnect)
                        }),
                        onReconnect = onReconnect,
                        connected = uiState.connectionState is ConnectionState.Connected,
                        onSwitchPc = onOpenConnectionSheet,
                    )
                    else if (noticed) ConnectionNotice(uiState, onReconnect, onDisconnect, onOpenConnectionSheet, onConnectToHost)
                    else if (busy) BusyNotice(brief = panelOpen, atTop = single && !uiState.isMediaSheetOpen) // the others lie over the pad there

                    val inPad = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                    if (session != null && !panelOpen) {
                        if (single && playback != null) quickRow(inPad.widthIn(max = 560.dp))
                        else if (playback == null && !isDraggingVisual) lastButton(Modifier.align(Alignment.BottomEnd).padding(8.dp))
                    }
                    val overlayShown = overlay && !panelOpen && !isDraggingVisual && !busy && cards.open == null
                    if (overlayShown) {
                        ButtonGroup(Modifier.align(Alignment.TopCenter).padding(8.dp).width(208.dp), 48.dp) {
                            BrowserButtons(
                                settings = browser,
                                ref = uiState.browserRef,
                                more = { if (reset(true)) onBrowser() },
                                fallbackGlobal = !browser.automatic,
                                sendKey = { (reset(true) && send(it)).also { sent -> tap(sent) } },
                            ) {
                                (reset(true) && send(it)).also { sent -> tap(sent) }
                            }
                        }
                    }
                    PadNotes(media.jumpedTo.takeIf { cards.open == null },
                        zoomed = uiState.zoomed && uiState.lastButton == LastButton.ZOOM && !panelOpen,
                        bottom = if (single && playback != null && !panelOpen) 80.dp else 16.dp,
                        browserOverlay = overlayShown)
                    if (cards.open != null && !LocalBlocked.current) {
                        // Anywhere else on the pad closes the card, and doesn't reach the PC.
                        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { cards.close() } }
                            .semantics { contentDescription = "Close"; onClick { cards.close(); true } }
                            .testTag("pad_card_scrim"))
                        val above = if (single && !panelOpen) 72.dp else 8.dp
                        val place = Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp)
                            .padding(top = 8.dp, bottom = above).widthIn(max = 560.dp)
                        if (cards.open == PadCardKind.JUMP) JumpList(media, modifier = place,
                            onAuto = { onAutoMedia() },
                            onPick = { row, fullscreen ->
                                cards.close()
                                tap(reset(true) && if (row.isTab) onJumpTab(row.id, fullscreen) else onChooseMedia(row.id, fullscreen))
                            })
                        else VideoCard(
                            targeted = uiState.focusVideoForFullscreen || (media.multipleSources && media.canTargetFullscreen),
                            enabled = session != null, onClose = cards::close, modifier = place,
                            fullscreen = media.videoFullscreen,
                        ) { tap(reset(true) && onVideoKey(it)) }
                    }
                }
            }
            if (single && uiState.isMediaSheetOpen) mediaPanel(cards, Modifier.weight(1f).fillMaxHeight())
            }

            if (uiState.isMediaSheetOpen && !single) {
                mediaPanel(cards, Modifier.padding(top = 8.dp).heightIn(max = panelMax))
            }
            if (!panelOpen) {
                if (!single) quickRow(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp)
                    .padding(horizontal = 12.dp).padding(top = 8.dp))
                key(gestureProcessor) {
                    QuickControlsDock(
                        browser = browser,
                        browserRef = uiState.browserRef,
                        overlay = overlay,
                        onBrowser = { if (reset(true)) onBrowser() },
                        connected = session != null,
                        single = single,
                        hapticsEnabled = uiState.hapticsEnabled,
                        isKeyboardOpen = uiState.isKeyboardSheetOpen,
                        keyboardHint = uiState.showKeyboardHint,
                        muted = media.systemMuted == true,
                        keyboardEnabled = stage == null,
                        onSendMessage = { message -> reset(true) && send(message) },
                        onToggleKeyboard = { if (reset(true)) onToggleKeyboard() },
                    )
                }
            }
        }
        val power = (uiState.connectionState as? ConnectionState.Connected)?.power.orEmpty()
        if (uiState.power.menuOpen && power.isNotEmpty()) {
            val timer = uiState.timer
            PowerMenu(power, barHeight, onPower, onTogglePower, if (timer.actions.isNullOrEmpty()) null else ({
                OnThisPhone {
                    Entry("Sleep timer", if (timer.running == null || timer.stale) "" else timerDetail(timer, timerClock), Glyphs.Timer,
                        "power_timer", flat = true, click = onOpenTimer)
                }
            }))
        }
    }
    uiState.power.asking?.let { action ->
        PowerDialog(action, onCancel = { onConfirmPower(false) }, onConfirm = { onConfirmPower(true) })
    }
    // Composed last, so Back closes a card before the panel under it.
    BackHandler(enabled = cards.open != null) { cards.close() }
}

/** What just happened on the PC, and what it still shows: over the pad, and never in the way of a touch. */
@Composable
private fun BoxScope.PadNotes(jumpedTo: String?, zoomed: Boolean, bottom: Dp, browserOverlay: Boolean = false) {
    if (jumpedTo != null) PadNote("Cursor moved to $jumpedTo", Glyphs.Jump, 40.dp,
        Modifier.align(Alignment.BottomCenter).padding(bottom = bottom).testTag("jump_note"))
    if (zoomed) PadNote("Zoomed in 2×", Glyphs.Zoom, 32.dp,
        Modifier.align(Alignment.TopCenter).padding(top = if (browserOverlay) 64.dp else 16.dp).testTag("zoom_note"))
}

@Composable
private fun PadNote(text: String, icon: ImageVector, height: Dp, modifier: Modifier) {
    Row(
        modifier.padding(horizontal = 16.dp).heightIn(min = height)
            .background(Selected, RoundedCornerShape(20.dp)).padding(horizontal = 14.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), OnSelectedBlue)
        Text(text, color = OnSelectedBlue, style = CardTitle.copy(fontWeight = FontWeight.Medium), maxLines = 2)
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
