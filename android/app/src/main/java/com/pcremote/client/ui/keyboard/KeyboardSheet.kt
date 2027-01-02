package com.pcremote.client.ui.keyboard

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowRight
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.SpaceBar
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val LIVE_SENTINEL: String = "\u200B"

// Release triggers a tap unless a hold already started.
private const val KEY_REPEAT_INITIAL_DELAY_MS = 350L
private const val KEY_REPEAT_INTERVAL_MS = 50L

/** A turn lasts longer than this, so one that is lost sooner after Send was the other phone's already. */
private const val SEND_MAY_BE_LOST_MS = 1000L

// The repeat only stops when the finger lifts, or drifts this many touch slops away
// from where it came down (a swipe to scroll the key strip). Merely leaving the
// pill's bounds -- e.g. because the layout moved while the phone keyboard opened --
// must not stop it.
private const val KEY_REPEAT_MAX_DRIFT_SLOPS = 3f

fun diffLiveInput(previous: String, next: String): List<ClientMessage> {
    if (next.isEmpty()) return listOf(KeyMessage("backspace"))
    val prefix = previous.replace(LIVE_SENTINEL, "")
    val cleaned = next.replace(LIVE_SENTINEL, "")
    return if (cleaned.startsWith(prefix)) textToClientMessages(cleaned.drop(prefix.length)) else emptyList()
}

internal fun chunkTextForWire(
    text: String,
    maxLength: Int = ProtocolConstants.MAX_TEXT_LENGTH,
): List<String> {
    if (text.isEmpty()) return emptyList()
    if (text.length <= maxLength) return listOf(text)

    val chunks = mutableListOf<String>()
    var index = 0
    while (index < text.length) {
        var end = (index + maxLength).coerceAtMost(text.length)
        if (end < text.length && Character.isHighSurrogate(text[end - 1])) {
            end -= 1
        }
        if (end <= index) {
            end = (index + 1).coerceAtMost(text.length)
        }
        chunks.add(text.substring(index, end))
        index = end
    }
    return chunks
}

internal fun textToClientMessages(raw: String): List<ClientMessage> {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    val parts = normalized.split('\n')
    val result = mutableListOf<ClientMessage>()
    parts.forEachIndexed { index, part ->
        if (part.isNotEmpty()) {
            chunkTextForWire(part).forEach { chunk ->
                result.add(TextMessage(text = chunk))
            }
        }
        if (index < parts.lastIndex) {
            result.add(KeyMessage(key = "enter"))
        }
    }
    return result
}

@Composable
fun KeyboardSheet(
    hapticsEnabled: Boolean,
    onSendMessage: (ClientMessage) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequest: Int = 0,
    clipboardAvailable: Boolean = false,
    transferBusy: Boolean = false,
    transferFeedback: String? = null,
    onTransfer: (Boolean) -> Unit = {},
    onDraftChange: (Boolean) -> Unit = {},
    sessionId: String? = null,
    previewEpoch: Int = 0,
    shortcuts: List<KeyboardShortcut> = KeyboardShortcut.defaults,
    /** The two switches of Settings > Keyboard, which are at hand here, too. */
    autoEnter: Boolean = true,
    onAutoEnterChange: (Boolean) -> Unit = {},
    livePreview: Boolean = true,
    onLivePreviewChange: (Boolean) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    var isLiveMode by rememberSaveable { mutableStateOf(false) }
    var sendWithEnter by rememberSaveable(autoEnter) { mutableStateOf(autoEnter) }
    var smartText by rememberSaveable { mutableStateOf("") }
    var live by remember(sessionId, focusRequest, isLiveMode) { mutableStateOf(LiveInput()) }
    var preview by remember(sessionId, focusRequest, isLiveMode, previewEpoch) { mutableStateOf("") }
    var hidden by rememberSaveable(livePreview) { mutableStateOf(!livePreview) }
    var showPcEdit by remember { mutableStateOf(false) }
    var pendingTransfer by remember { mutableStateOf<Boolean?>(null) }
    var notice by remember(sessionId) { mutableStateOf<String?>(null) }
    var lifecycleEpoch by remember { mutableStateOf(0) }
    val turns = LocalTurns.current
    /** Sent a moment ago. If the other phone was faster, the PC never typed it, and it comes back. */
    var justSent by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(justSent) {
        delay(SEND_MAY_BE_LOST_MS)
        justSent = null
    }
    LaunchedEffect(turns) {
        val lost = justSent
        justSent = null
        pendingTransfer = null
        preview = ""
        live = LiveInput()
        notice = null
        if (lost != null && smartText.isEmpty()) {
            smartText = lost
            notice = "$OTHER_PHONE · draft kept"
            onDraftChange(true)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        preview = ""
        live = LiveInput()
        lifecycleEpoch++
    }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    // focusRequest changes when the PC focuses a text field again: bring the soft
    // keyboard back even if the user had swiped it away while the sheet stayed open.
    val blocked = LocalBlocked.current
    LaunchedEffect(blocked) {
        if (blocked) showPcEdit = false
    }
    BackHandler(enabled = showPcEdit && !blocked) {
        showPcEdit = false
    }
    LaunchedEffect(isLiveMode, focusRequest, blocked) {
        if (blocked) {
            keyboardController?.hide()
            return@LaunchedEffect
        }
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }
    val currentBlocked by rememberUpdatedState(blocked)
    LaunchedEffect(pendingTransfer, blocked) {
        val toPc = pendingTransfer ?: return@LaunchedEffect
        if (blocked) {
            pendingTransfer = null
            return@LaunchedEffect
        }
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
        // Wait for window focus before reading/writing the Android clipboard.
        val focused = withTimeoutOrNull(2_000) { snapshotFlow { window.isWindowFocused }.first { it } } != null
        if (!focused) {
            notice = "Couldn’t reach the clipboard. Try again."
        } else if (!currentBlocked) {
            notice = null
            onTransfer(toPc)
        }
        pendingTransfer = null
    }

    fun emitWithHaptic(message: ClientMessage, withHaptic: Boolean = true): Boolean {
        if (blocked || !currentOnSendMessage(message)) {
            notice = if (turns.busy) "$OTHER_PHONE · not sent" else "Disconnected · reconnect to send"
            preview = ""
            live = LiveInput()
            return false
        }
        notice = null
        if (isLiveMode && !hidden) preview = foldPreview(preview, message)
        if (withHaptic && currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        return true
    }

    fun submitSmartText() {
        val text = smartText
        var sent = 0
        for (chunk in chunkTextForWire(text)) {
            if (!emitWithHaptic(TextMessage(chunk), false)) {
                smartText = text.drop(sent)
                notice = if (sent == 0) "${if (turns.busy) OTHER_PHONE else "Disconnected"} · draft kept"
                    else "Part queued · unsent text kept"
                return
            }
            sent += chunk.length
        }
        smartText = ""
        justSent = text.ifEmpty { null }
        if (sendWithEnter && !emitWithHaptic(KeyMessage("enter"), false)) {
            notice = "Enter failed · tap Send for Enter only"
            onDraftChange(true)
            return
        }
        onDraftChange(false)
        if ((sent > 0 || sendWithEnter) && currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomCenter) {
        val rootMaxWidth = maxWidth
        val rootMaxHeight = maxHeight
        val isShort = rootMaxHeight < 220.dp
        val width = minOf(rootMaxWidth, 560.dp) - 24.dp
        val segStyle = Compact.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        val segMeasure = widths(segStyle)
        val optMeasure = widths(Detail.copy(fontSize = 12.sp, lineHeight = 16.sp))
        val modes = maxOf(48.dp, segMeasure("Smart") + 20.dp) + maxOf(48.dp, segMeasure("Live") + 20.dp) + 9.dp
        val optionWidth = if (isLiveMode) maxOf(48.dp, optMeasure(if (hidden) "Show preview" else "Hide preview") + 16.dp)
            else maxOf(48.dp, optMeasure("Auto Enter") + 32.dp)
        val overflow = modes + optionWidth + 56.dp > width
        val keyboardCap = panelHeight(rootMaxHeight, keyboard = true)
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { fade.animateTo(1f, tween(140)) }
        val scroll = rememberScrollState()
        val panelNotice = LocalNotice.current
        val cover = LocalPanelCover.current
        DisposableEffect(cover) { onDispose { cover(0) } }
        val option: @Composable () -> Unit = {
            if (isLiveMode) OnThisPhone {
                ActionTile(
                    if (hidden) "Show preview" else "Hide preview",
                    Modifier.testTag("hide_preview"),
                    padding = 8.dp,
                    style = Compact.copy(fontSize = 12.sp, lineHeight = 16.sp),
                ) {
                    // Switching the keyboard type restarts it: send the unfinished word first.
                    for (message in textToClientMessages(live.provisional)) {
                        if (!emitWithHaptic(message, false)) break
                    }
                    live = LiveInput()
                    preview = ""
                    hidden = !hidden
                    onLivePreviewChange(!hidden)
                }
            } else {
                Row(
                    modifier = Modifier
                        .testTag("keyboard_send_enter_toggle")
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .semantics {
                            selected = sendWithEnter
                        }
                        .toggleable(
                            value = sendWithEnter,
                            role = Role.Checkbox,
                            onValueChange = { sendWithEnter = it; onAutoEnterChange(it) },
                        )
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (sendWithEnter) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (sendWithEnter) AccentBlue else TextSecondary,
                    )
                    Text(
                        text = "Auto Enter",
                        color = TextSecondary,
                        style = Detail.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        maxLines = 1,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
        ) {
            if (showPcEdit && !blocked) {
                Box(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    key(sessionId, lifecycleEpoch, blocked) {
                        PcEditPanel(
                            available = clipboardAvailable,
                            busy = transferBusy,
                            transferPending = pendingTransfer != null,
                            maxHeight = rootMaxHeight,
                            onClose = { showPcEdit = false },
                            onSendKey = { message, isRepeat ->
                                emitWithHaptic(message, withHaptic = !isRepeat)
                            },
                            onTransfer = { toPc ->
                                showPcEdit = false
                                pendingTransfer = toPc
                            },
                        )
                    }
                }
            }
            Column(
                modifier = Modifier
                    .testTag("keyboard_sheet")
                    .fillMaxWidth()
                    .heightIn(max = keyboardCap)
                    .onSizeChanged { cover(it.height) }
                    .graphicsLayer { this.alpha = fade.value }
                    .background(SlateSurface, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent()
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = if (isShort) 2.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (isShort) 0.dp else 8.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (modes > width) {
                            var open by remember { mutableStateOf(false) }
                            Box(Modifier.weight(1f)) {
                                OnThisPhone { ActionTile(if (isLiveMode) "Live" else "Smart") { open = true } }
                                ChoiceMenu(open, { open = false }) {
                                    ChoiceRow("Smart", !isLiveMode) { isLiveMode = false; notice = null; open = false }
                                    ChoiceRow("Live", isLiveMode) { isLiveMode = true; notice = null; open = false }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .background(OledBackground, RoundedCornerShape(10.dp))
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ModeSegment("Smart", !isLiveMode, Modifier.testTag("keyboard_smart")) {
                                    isLiveMode = false
                                    notice = null
                                }
                                ModeSegment("Live", isLiveMode, Modifier.testTag("keyboard_mode_toggle")) {
                                    isLiveMode = true
                                    notice = null
                                }
                            }
                            Spacer(Modifier.weight(1f))
                        }
                        if (!overflow) option()
                        OnThisPhone {
                            ActionTile(
                                name = "Close",
                                modifier = Modifier.testTag("btn_close_keyboard"),
                                icon = Glyphs.Close,
                                flat = true,
                                click = onClose,
                            )
                        }
                    }
                    if (overflow) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            option()
                        }
                    }
                }
                HorizontalDivider(color = SlateBorder)
                if (!isShort && panelNotice != null) Notice(panelNotice)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(if (isShort) 4.dp else 8.dp),
                ) {
                    if (isShort && panelNotice != null) {
                        LaunchedEffect(panelNotice) { scroll.scrollTo(0) }
                        Notice(panelNotice)
                    }
                    key(sessionId, lifecycleEpoch, isLiveMode, blocked) {
                        val maxSlots = ((width - 48.dp) / 48.dp).toInt().coerceIn(0, 5)
                        val visible = shortcuts.take(maxSlots)
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("keyboard_shortcut_strip"),
                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PcEditBarItem(
                                active = showPcEdit && !blocked,
                                compact = isShort,
                                modifier = Modifier.weight(1f),
                                onClick = { showPcEdit = !showPcEdit },
                            )
                            for (spec in visible) {
                                key(spec) {
                                    ShortcutPill(
                                        shortcut = spec,
                                        modifier = Modifier.weight(1f),
                                        compact = isShort,
                                    ) { isRepeat ->
                                        emitWithHaptic(spec.message, withHaptic = !isRepeat)
                                    }
                                }
                            }
                            repeat(maxSlots - visible.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    val feedback = notice ?: transferFeedback
                    if (feedback != null || transferBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (transferBusy) CircularProgressIndicator(Modifier.size(16.dp))
                            Text(feedback ?: "Transferring…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Detail)
                        }
                    }

                    // Text input row
                    if (!isLiveMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = smartText,
                                enabled = !blocked,
                                onValueChange = {
                                    smartText = it
                                    notice = null
                                    onDraftChange(it.isNotEmpty())
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .focusRequester(focusRequester)
                                    .testTag("keyboard_smart_input"),
                                placeholder = { Text("Type or dictate...", color = TextSecondary) },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = Pad,
                                    unfocusedContainerColor = Pad,
                                    disabledContainerColor = Pad,
                                    focusedBorderColor = AccentBlue,
                                    unfocusedBorderColor = FieldEdge,
                                    disabledBorderColor = SlateBorder,
                                    cursorColor = AccentBlue,
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary,
                                    disabledTextColor = DisabledInk,
                                    focusedPlaceholderColor = TextSecondary,
                                    unfocusedPlaceholderColor = TextSecondary,
                                ),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Text,
                                    autoCorrectEnabled = true,
                                    imeAction = ImeAction.Send,
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = { submitSmartText() },
                                ),
                            )
                            ActionTile(
                                "Send text",
                                Modifier.size(48.dp).testTag("keyboard_send_button"),
                                Icons.AutoMirrored.Filled.Send,
                                enabled = sendWithEnter || smartText.isNotEmpty(),
                                primary = true,
                                shape = RoundedCornerShape(12.dp),
                                click = ::submitSmartText,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = TextSecondary,
                            )
                            Text(
                                text = if (sendWithEnter) {
                                    "Send text and press Enter on PC"
                                } else {
                                    "Send text without Enter"
                                },
                                style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp),
                                color = TextSecondary,
                                modifier = Modifier.testTag("keyboard_mode_hint"),
                            )
                        }
                    } else {
                val tail = previewTail(preview + live.provisional)
                val label = if (hidden) "Live typing · preview hidden" else "Typed here"
                BasicTextField(
                        value = live.field,
                        enabled = !blocked,
                        cursorBrush = SolidColor(Color.Transparent),
                        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                        onValueChange = { updated ->
                            val edit = live.edit(updated)
                            live = edit.input
                            if (edit.rewrite) {
                                preview = ""
                                notice = "Keyboard revised text · use Smart mode"
                            } else {
                                for (message in edit.messages) {
                                    if (!emitWithHaptic(message)) break
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .semantics {
                                contentDescription = label
                                inputText = AnnotatedString("")
                                editableText = AnnotatedString(if (hidden) "" else tail)
                                if (hidden) password()
                            }
                            .focusRequester(focusRequester)
                            .testTag("keyboard_live_input"),

                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            // Hidden text is treated like a password: the keyboard must not learn it.
                            keyboardType = if (hidden) KeyboardType.Password else KeyboardType.Text,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { emitWithHaptic(KeyMessage(key = "enter")) },
                        ),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(12.dp)) {
                                // Keep the native editor attached for composing spans and deletion.
                                Box(Modifier.size(1.dp).alpha(0f)) { inner() }
                                Column(Modifier.clearAndSetSemantics {}) {
                                    Text(label, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (!hidden) {
                                        val scroll = rememberScrollState()
                                        LaunchedEffect(tail, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
                                        Text(tail, Modifier.horizontalScroll(scroll), maxLines = 1)
                                    }
                                }
                            }
                        },
                    )
                    }
                }
            }
        }
    }
}

@Composable
internal fun KeyPill(label: String, testTag: String, onClick: () -> Unit) =
    ActionTile(label, Modifier.testTag(testTag), style = Compact, click = onClick)

@Composable
private fun ModeSegment(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    val bg by animateColorAsState(
        when {
            active || pressed -> Selected
            else -> Color.Transparent
        },
        tween(100),
    )
    val fg = if (active || pressed) OnSelectedBlue else TextSecondary
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .semantics { selected = active }
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            style = Compact.copy(
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PcEditBarItem(
    active: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    val bg by animateColorAsState(if (pressed) Selected else Color.Transparent, tween(100))
    val iconColor = when {
        active -> AccentBlue
        pressed -> OnSelectedBlue
        else -> TextPrimary
    }
    val labelColor = when {
        active -> AccentBlue
        pressed -> OnSelectedBlue
        else -> TextSecondary
    }
    Column(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .testTag("pc_edit")
            .semantics { selected = active }
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = if (compact) 2.dp else 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = EditSquareIcon,
            contentDescription = null,
            modifier = Modifier.size(if (compact) 18.dp else 20.dp),
            tint = iconColor,
        )
        Text(
            text = "PC edit",
            color = labelColor,
            style = Detail.copy(fontSize = 10.sp, lineHeight = if (compact) 11.sp else 12.sp),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun Modifier.keyRepeatPointerInput(
    repeatable: Boolean,
    turns: Turns,
    onPressedChange: State<(Boolean) -> Unit>,
    onTrigger: State<(isRepeat: Boolean) -> Boolean>,
): Modifier = this.pointerInput(repeatable, turns) {
    if (!turns.busy) coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            onPressedChange.value(true)
            var held = false
            val repeatJob = if (repeatable) launch {
                delay(KEY_REPEAT_INITIAL_DELAY_MS)
                held = true
                if (!onTrigger.value(false)) return@launch
                while (isActive) {
                    delay(KEY_REPEAT_INTERVAL_MS)
                    if (!onTrigger.value(true)) break
                }
            } else null
            try {
                // Hold until the finger lifts (or the gesture is cancelled).
                // Deliberately not waitForUpOrCancellation(): that gives up as
                // soon as the finger is outside the pill or another handler
                // consumed the event, which stopped the repeat after one key.
                val maxDrift = viewConfiguration.touchSlop * KEY_REPEAT_MAX_DRIFT_SLOPS
                var drift = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || event.changes.size > 1) break
                    drift += change.positionChangeIgnoreConsumed()
                    if (kotlin.math.abs(drift.x) >= viewConfiguration.touchSlop ||
                        drift.getDistance() > maxDrift || change.isConsumed
                    ) break
                    if (!change.pressed) {
                        change.consume()
                        if (!held) onTrigger.value(false)
                        break
                    }
                }
            } finally {
                repeatJob?.cancel()
                onPressedChange.value(false)
            }
        }
    }
}

@Composable
private fun ShortcutPill(
    shortcut: KeyboardShortcut,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onTrigger: (isRepeat: Boolean) -> Boolean,
) {
    val shape = RoundedCornerShape(10.dp)
    val turns = LocalTurns.current
    val currentOnTrigger = rememberUpdatedState(onTrigger)
    var isPressed by remember { mutableStateOf(false) }
    val currentOnPressedChange = rememberUpdatedState<(Boolean) -> Unit> { isPressed = it }

    Column(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .alpha(if (turns.busy) DISABLED_ALPHA else 1f)
            .clip(shape)
            .background(if (isPressed) Selected else Color.Transparent, shape)
            .testTag("key_${shortcut.name.lowercase()}")
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = shortcut.spokenLabel
                if (turns.busy) disabled()
                onClick { currentOnTrigger.value(false) }
            }
            .keyRepeatPointerInput(
                repeatable = shortcut.repeatable,
                turns = turns,
                onPressedChange = currentOnPressedChange,
                onTrigger = currentOnTrigger,
            )
            .padding(horizontal = 2.dp, vertical = if (compact) 2.dp else 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = shortcutIcon(shortcut),
            contentDescription = null,
            modifier = Modifier.size(if (compact) 18.dp else 20.dp),
            tint = if (isPressed) OnSelectedBlue else TextPrimary,
        )
        Text(
            text = shortcut.displayLabel(),
            textAlign = TextAlign.Center,
            style = Detail.copy(fontSize = 10.sp, lineHeight = if (compact) 11.sp else 12.sp),
            color = if (isPressed) OnSelectedBlue else TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun strokeIcon(name: String, data: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(
            PathParser().parsePathString(data).toNodes(),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

// Dedicated Escape icon matching HTML paths.esc (broken circle + top-left outward arrow), distinct from Undo.
internal val EscapeIcon: ImageVector =
    strokeIcon("Escape", "M12 4 A8 8 0 1 1 4 12 M10 10 L4 4 M4 4 H8.5 M4 4 V8.5")

internal val EditSquareIcon: ImageVector =
    strokeIcon("EditSquare", "M12 5 H5 A2 2 0 0 0 3 7 V19 A2 2 0 0 0 5 21 H17 A2 2 0 0 0 19 19 V12 M10 14 L11.5 9.5 L18 3 L21 6 L14.5 12.5 Z")

internal val ScanIcon: ImageVector =
    strokeIcon("Scan", "M8 3 H3 V8 M16 3 H21 V8 M3 16 V21 H8 M21 16 V21 H16 M8 8 H16 V16 H8 Z")

internal val UndoKeyIcon: ImageVector =
    strokeIcon("UndoKey", "M9 14 L3 8 L9 2 M3 8 H14 A6 6 0 0 1 14 20 H12")

internal val EnterKeyIcon: ImageVector =
    strokeIcon("EnterKey", "M20 4 V13 A3 3 0 0 1 17 16 H4 M9 11 L4 16 L9 21")

internal val BackspaceKeyIcon: ImageVector =
    strokeIcon("BackspaceKey", "M3 12 L9 4 H20 A2 2 0 0 1 22 6 V18 A2 2 0 0 1 20 20 H9 Z M12 9 L18 15 M18 9 L12 15")

internal val TabKeyIcon: ImageVector =
    strokeIcon("TabKey", "M4 12 H17 M12 7 L17 12 L12 17 M20 6 V18")

internal val ArrowLeftKeyIcon: ImageVector =
    strokeIcon("ArrowLeftKey", "M12 19 L5 12 L12 5 M5 12 H19")

internal val ArrowRightKeyIcon: ImageVector =
    strokeIcon("ArrowRightKey", "M12 5 L19 12 L12 19 M5 12 H19")

internal val ArrowUpKeyIcon: ImageVector =
    strokeIcon("ArrowUpKey", "M5 12 L12 5 L19 12 M12 5 V19")

internal val ArrowDownKeyIcon: ImageVector =
    strokeIcon("ArrowDownKey", "M5 12 L12 19 L19 12 M12 19 V5")

internal fun shortcutIcon(shortcut: KeyboardShortcut): ImageVector = when (shortcut) {
    KeyboardShortcut.LEFT -> ArrowLeftKeyIcon
    KeyboardShortcut.RIGHT -> ArrowRightKeyIcon
    KeyboardShortcut.UP -> ArrowUpKeyIcon
    KeyboardShortcut.DOWN -> ArrowDownKeyIcon
    KeyboardShortcut.COPY -> Icons.Outlined.ContentCopy
    KeyboardShortcut.PASTE -> Icons.Outlined.ContentPaste
    KeyboardShortcut.CUT -> Icons.Outlined.ContentCut
    KeyboardShortcut.UNDO -> UndoKeyIcon
    KeyboardShortcut.SELECT_ALL -> ScanIcon
    KeyboardShortcut.ESCAPE -> EscapeIcon
    KeyboardShortcut.TAB -> TabKeyIcon
    KeyboardShortcut.BACKSPACE -> BackspaceKeyIcon
    KeyboardShortcut.ENTER -> EnterKeyIcon
    KeyboardShortcut.SPACE -> Icons.Outlined.SpaceBar
    KeyboardShortcut.F -> Icons.Outlined.Fullscreen
    KeyboardShortcut.CTRL_L -> Icons.Outlined.Link
    KeyboardShortcut.CTRL_T -> Icons.Outlined.Add
    KeyboardShortcut.CTRL_W -> Icons.Outlined.Close
    KeyboardShortcut.PREVIOUS_APP -> Icons.Outlined.Layers
    KeyboardShortcut.SHOW_DESKTOP -> Icons.Outlined.DesktopWindows
    KeyboardShortcut.MOVE_WINDOW_LEFT -> Icons.Outlined.KeyboardDoubleArrowLeft
    KeyboardShortcut.MOVE_WINDOW_RIGHT -> Icons.Outlined.KeyboardDoubleArrowRight
}

internal fun KeyboardShortcut.displayLabel(): String = when (this) {
    KeyboardShortcut.LEFT -> "Left"
    KeyboardShortcut.RIGHT -> "Right"
    KeyboardShortcut.UP -> "Up"
    KeyboardShortcut.DOWN -> "Down"
    KeyboardShortcut.MOVE_WINDOW_LEFT -> "Window left"
    KeyboardShortcut.MOVE_WINDOW_RIGHT -> "Window right"
    else -> label
}
