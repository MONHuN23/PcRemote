package com.pcremote.client.ui.keyboard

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
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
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

// Hold-to-repeat keys (Backspace, arrows): one press at once, then after a short
// delay a fast auto-repeat until the finger is lifted.
private const val KEY_REPEAT_INITIAL_DELAY_MS = 350L
private const val KEY_REPEAT_INTERVAL_MS = 50L

// The repeat only stops when the finger lifts, or drifts this many touch slops away
// from where it came down (a swipe to scroll the key strip). Merely leaving the
// pill's bounds -- e.g. because the layout moved while the phone keyboard opened --
// must not stop it.
private const val KEY_REPEAT_MAX_DRIFT_SLOPS = 3f

fun diffLiveInput(previous: String, next: String): List<ClientMessage> {
    if (next == LIVE_SENTINEL) return emptyList()
    if (next.isEmpty()) return listOf(KeyMessage(key = "backspace"))

    if (next.startsWith(LIVE_SENTINEL) && next.length > 1) {
        val delta = next.removePrefix(LIVE_SENTINEL).replace(LIVE_SENTINEL, "")
        return if (delta.isEmpty()) emptyList() else textToClientMessages(delta)
    }

    val cleaned = next.replace(LIVE_SENTINEL, "")
    return if (cleaned.isNotEmpty()) {
        textToClientMessages(cleaned)
    } else {
        listOf(KeyMessage(key = "backspace"))
    }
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

private fun textToClientMessages(raw: String): List<ClientMessage> {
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

private data class ShortcutKeySpec(
    val label: String,
    val testTag: String,
    val message: KeyMessage,
    val holdRepeat: Boolean = false,
)

private val SHORTCUT_KEYS = listOf(
    ShortcutKeySpec("Esc", "key_escape", KeyMessage("escape")),
    ShortcutKeySpec("Tab", "key_tab", KeyMessage("tab")),
    ShortcutKeySpec("Backspace", "key_backspace", KeyMessage("backspace"), holdRepeat = true),
    ShortcutKeySpec("Enter", "key_enter", KeyMessage("enter")),
    ShortcutKeySpec("←", "key_left", KeyMessage("left"), holdRepeat = true),
    ShortcutKeySpec("↑", "key_up", KeyMessage("up"), holdRepeat = true),
    ShortcutKeySpec("↓", "key_down", KeyMessage("down"), holdRepeat = true),
    ShortcutKeySpec("→", "key_right", KeyMessage("right"), holdRepeat = true),
    ShortcutKeySpec("Space", "key_space", KeyMessage("space")),
    ShortcutKeySpec("F", "key_f", KeyMessage("f")),
    ShortcutKeySpec("Ctrl+L", "key_ctrl_l", KeyMessage("l", listOf(KeyModifier.CTRL))),
    ShortcutKeySpec("Ctrl+T", "key_ctrl_t", KeyMessage("t", listOf(KeyModifier.CTRL))),
    ShortcutKeySpec("Ctrl+W", "key_ctrl_w", KeyMessage("w", listOf(KeyModifier.CTRL))),
)

@Composable
fun KeyboardSheet(
    hapticsEnabled: Boolean,
    onSendMessage: (ClientMessage) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequest: Int = 0,
) {
    val haptic = LocalHapticFeedback.current
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)

    var isLiveMode by remember { mutableStateOf(false) }
    var sendWithEnter by remember { mutableStateOf(true) }
    var smartText by remember { mutableStateOf("") }
    var liveValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = LIVE_SENTINEL,
                selection = TextRange(LIVE_SENTINEL.length),
            ),
        )
    }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // focusRequest changes when the PC focuses a text field again: bring the soft
    // keyboard back even if the user had swiped it away while the sheet stayed open.
    LaunchedEffect(isLiveMode, focusRequest) {
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    fun emitWithHaptic(message: ClientMessage, withHaptic: Boolean = true) {
        currentOnSendMessage(message)
        if (withHaptic && currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun submitSmartText() {
        val text = smartText
        if (text.isEmpty()) {
            if (sendWithEnter) {
                emitWithHaptic(KeyMessage(key = "enter"))
            }
            return
        }
        chunkTextForWire(text).forEach { chunk ->
            currentOnSendMessage(TextMessage(text = chunk))
        }
        if (sendWithEnter) {
            currentOnSendMessage(KeyMessage(key = "enter"))
        }
        if (currentHapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        smartText = ""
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Top bar: Mode toggle + Send+Enter chip + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Off (default) = compose a message, then Send. On = every key goes
                    // to the PC instantly.
                    FilterChip(
                        selected = isLiveMode,
                        onClick = { isLiveMode = !isLiveMode },
                        label = { Text("Live typing") },
                        leadingIcon = if (isLiveMode) CheckIcon else null,
                        modifier = Modifier.testTag("keyboard_mode_toggle"),
                    )

                    if (!isLiveMode) {
                        // On-off switch (not an action): when on, Send also presses Enter.
                        FilterChip(
                            selected = sendWithEnter,
                            onClick = { sendWithEnter = !sendWithEnter },
                            label = { Text("Enter after send") },
                            leadingIcon = if (sendWithEnter) CheckIcon else null,
                            modifier = Modifier.testTag("keyboard_send_enter_toggle"),
                        )
                    }
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("btn_close_keyboard"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close keyboard",
                    )
                }
            }

            // Horizontal shortcut & special keys pill strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("keyboard_shortcut_strip"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (spec in SHORTCUT_KEYS) {
                    if (spec.holdRepeat) {
                        RepeatableKeyPill(
                            label = spec.label,
                            testTag = spec.testTag,
                            onTrigger = { isRepeat -> emitWithHaptic(spec.message, withHaptic = !isRepeat) },
                        )
                    } else {
                        KeyPill(
                            label = spec.label,
                            testTag = spec.testTag,
                            onClick = { emitWithHaptic(spec.message) },
                        )
                    }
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
                        onValueChange = { smartText = it },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .testTag("keyboard_smart_input"),
                        placeholder = { Text("Type or dictate text for PC...") },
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
                        "Type or dictate, then tap Send: the text is typed on the PC, then Enter is pressed."
                    } else {
                        "Type or dictate, then tap Send: the text is typed on the PC (no Enter)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("keyboard_mode_hint"),
                )
            } else {
                OutlinedTextField(
                    value = liveValue,
                    onValueChange = { updated ->
                        val messages = diffLiveInput(liveValue.text, updated.text)
                        if (messages.isNotEmpty()) {
                            messages.forEach { currentOnSendMessage(it) }
                            if (currentHapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                        liveValue = TextFieldValue(
                            text = LIVE_SENTINEL,
                            selection = TextRange(LIVE_SENTINEL.length),
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("keyboard_live_input"),
                    placeholder = { Text("Live keystrokes active...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { emitWithHaptic(KeyMessage(key = "enter")) },
                    ),
                )
                Text(
                    text = "Live typing: every key you press goes to the PC instantly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("keyboard_mode_hint"),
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
private fun KeyPill(
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 38.dp)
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
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun RepeatableKeyPill(
    label: String,
    testTag: String,
    onTrigger: (isRepeat: Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    var isPressed by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 38.dp)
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
                            currentOnTrigger(false)
                            delay(KEY_REPEAT_INITIAL_DELAY_MS)
                            while (isActive) {
                                currentOnTrigger(true)
                                delay(KEY_REPEAT_INTERVAL_MS)
                            }
                        }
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
                                if (change == null || !change.pressed) break
                                drift += change.positionChangeIgnoreConsumed()
                                if (drift.getDistance() > maxDrift) break
                            }
                        } finally {
                            repeatJob.cancel()
                            isPressed = false
                        }
                    }
                }
            }
            .testTag(testTag),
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
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}
