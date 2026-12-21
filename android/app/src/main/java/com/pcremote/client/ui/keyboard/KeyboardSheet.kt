package com.pcremote.client.ui.keyboard

import com.pcremote.client.data.KeyboardShortcut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.TextMessage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

const val LIVE_SENTINEL: String = "\u200B"

// Release triggers a tap unless a hold already started.
private const val KEY_REPEAT_INITIAL_DELAY_MS = 350L
private const val KEY_REPEAT_INTERVAL_MS = 50L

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
) {
    val haptic = LocalHapticFeedback.current
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    var isLiveMode by remember { mutableStateOf(false) }
    var sendWithEnter by remember { mutableStateOf(true) }
    var smartText by remember { mutableStateOf("") }
    var live by remember(sessionId, focusRequest, isLiveMode, previewEpoch) { mutableStateOf(LiveInput()) }
    var preview by remember(sessionId, focusRequest, isLiveMode, previewEpoch) { mutableStateOf("") }
    var hidden by remember { mutableStateOf(false) }
    var notice by remember(sessionId) { mutableStateOf<String?>(null) }
    var lifecycleEpoch by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        preview = ""
        live = LiveInput()
        lifecycleEpoch++
    }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // focusRequest changes when the PC focuses a text field again: bring the soft
    // keyboard back even if the user had swiped it away while the sheet stayed open.
    LaunchedEffect(isLiveMode, focusRequest) {
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    fun emitWithHaptic(message: ClientMessage, withHaptic: Boolean = true): Boolean {
        if (!currentOnSendMessage(message)) {
            notice = "Disconnected · reconnect to send"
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
                notice = if (sent == 0) "Disconnected · draft kept"
                    else "Part queued · unsent text kept"
                return
            }
            sent += chunk.length
        }
        smartText = ""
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

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("keyboard_sheet"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Top bar: Mode toggle + Send+Enter chip + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Off (default) = compose a message, then Send. On = every key goes
                    // to the PC instantly.
                    FilterChip(
                        selected = isLiveMode,
                        onClick = {
                            isLiveMode = !isLiveMode
                            notice = null
                        },
                        label = { Text("Live") },
                        leadingIcon = if (isLiveMode) CheckIcon else null,
                        modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp).testTag("keyboard_mode_toggle"),
                    )

                    if (isLiveMode) {
                        KeyPill(if (hidden) "Show" else "Hide", "hide_preview") {
                            preview = ""
                            hidden = !hidden
                        }
                    } else if (!isLiveMode) {
                        // On-off switch (not an action): when on, Send also presses Enter.
                        FilterChip(
                            selected = sendWithEnter,
                            onClick = { sendWithEnter = !sendWithEnter },
                            label = { Text("+ Enter") },
                            leadingIcon = if (sendWithEnter) CheckIcon else null,
                            modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp).testTag("keyboard_send_enter_toggle"),
                        )
                    }
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp).testTag("btn_close_keyboard"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close keyboard",
                    )
                }
            }

            key(sessionId, lifecycleEpoch, isLiveMode) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EditMenu(
                        clipboardAvailable, transferBusy,
                        restoreFocus = {
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        },
                        send = { emitWithHaptic(it) },
                        transfer = {
                            notice = null
                            onTransfer(it)
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    BoxWithConstraints(Modifier.weight(1f).testTag("keyboard_shortcut_strip")) {
                        val measurer = rememberTextMeasurer()
                        val style = MaterialTheme.typography.labelMedium
                        val density = LocalDensity.current
                        var remaining = maxWidth
                        val visible = shortcuts.takeWhile { shortcut ->
                            val textWidth = with(density) { measurer.measure(shortcut.label, style).size.width.toDp() }
                            val width = maxOf(48.dp, textWidth + 24.dp)
                            val fits = width <= remaining
                            remaining -= width + 4.dp
                            fits
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (spec in visible) {
                                key(spec) {
                                    ShortcutPill(spec) { isRepeat ->
                                        emitWithHaptic(spec.message, withHaptic = !isRepeat)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val feedback = notice ?: transferFeedback
            if (feedback != null || transferBusy) {
                Text(feedback ?: "Transferring…", style = MaterialTheme.typography.bodySmall)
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
                        onValueChange = {
                            smartText = it
                            notice = null
                            onDraftChange(it.isNotEmpty())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .testTag("keyboard_smart_input"),
                        placeholder = { Text("Type or dictate") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            autoCorrectEnabled = true,
                            imeAction = ImeAction.Send,
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = { submitSmartText() },
                        ),
                    )
                    Surface(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button, onClick = { submitSmartText() })
                            .testTag("keyboard_send_button"),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send text",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Text(
                    text = if (sendWithEnter) {
                        "Send text + Enter"
                    } else {
                        "Send text only"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("keyboard_mode_hint"),
                )
            } else {
                val tail = previewTail(preview + live.provisional)
                val label = if (hidden) "Live typing · preview hidden" else "Typed here"
                BasicTextField(
                        value = live.field,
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
                            keyboardType = KeyboardType.Text,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { emitWithHaptic(KeyMessage(key = "enter")) },
                        ),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(10.dp)) {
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

private val CheckIcon: @Composable () -> Unit = {
    Icon(
        imageVector = Icons.Default.Done,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
internal fun KeyPill(
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = label,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun ShortcutPill(
    shortcut: KeyboardShortcut,
    onTrigger: (isRepeat: Boolean) -> Boolean,
) {
    val shape = RoundedCornerShape(10.dp)
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    var isPressed by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .testTag("key_${shortcut.name.lowercase()}")
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = shortcut.spokenLabel
                onClick { currentOnTrigger(false) }
            }
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isPressed = true
                        var held = false
                        val repeatJob = if (shortcut.repeatable) launch {
                            delay(KEY_REPEAT_INITIAL_DELAY_MS)
                            held = true
                            if (!currentOnTrigger(false)) return@launch
                            while (isActive) {
                                delay(KEY_REPEAT_INTERVAL_MS)
                                if (!currentOnTrigger(true)) break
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
                                    if (!held) currentOnTrigger(false)
                                    break
                                }
                            }
                        } finally {
                            repeatJob?.cancel()
                            isPressed = false
                        }
                    }
                }
            },
        shape = shape,
        color = if (isPressed) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (isPressed) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = BorderStroke(
            1.dp,
            if (isPressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Text(
            text = shortcut.label,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}
