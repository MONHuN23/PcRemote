package com.pcremote.client.ui.display

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.ProtocolConstants.MAX_DISPLAY_NICKNAME_LENGTH
import com.pcremote.client.ui.DisplayUiState
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** "3840×2160 · 60 Hz · 200 %" (refresh and scale left out when unknown / 100 %). */
fun displayDetails(d: DisplayInfo): String {
    val parts = mutableListOf("${d.width}×${d.height}")
    d.refreshHz?.let { parts += "${it.roundToInt()} Hz" }
    if (d.scale > 0 && (d.scale * 100).roundToInt() != 100) {
        parts += String.format(Locale.ROOT, "%d %%", (d.scale * 100).roundToInt())
    }
    return parts.joinToString(" · ")
}

/** One line under the list explaining why nothing happened (null = nothing to say). */
fun displayResultHint(result: String?): String? = when (result) {
    "not_found" -> "That display is gone (switched off?). The list is up to date now."
    "failed" -> "The PC couldn't complete the display action. Try again."
    "unsupported" -> "The PC can't rename this display."
    "unavailable" -> "This PC can't list its displays."
    else -> null
}

/** Display rectangles scaled into a [width] x [height] box, keeping the desktop's shape. */
fun layoutRects(displays: List<DisplayInfo>, width: Float, height: Float, gap: Float = 4f): List<Rect> {
    if (displays.isEmpty() || width <= 0f || height <= 0f) return emptyList()
    val left = displays.minOf { it.x }
    val top = displays.minOf { it.y }
    val right = displays.maxOf { it.x + it.width }
    val bottom = displays.maxOf { it.y + it.height }
    val scale = minOf(width / max(1, right - left), height / max(1, bottom - top))
    val offsetX = (width - (right - left) * scale) / 2f
    val offsetY = (height - (bottom - top) * scale) / 2f
    return displays.map { d ->
        val l = offsetX + (d.x - left) * scale
        val t = offsetY + (d.y - top) * scale
        Rect(l + gap / 2, t + gap / 2, l + d.width * scale - gap / 2, t + d.height * scale - gap / 2)
    }
}

/**
 * Displays card: lists the PC's monitors / TV left to right (with a small map of how Windows
 * arranges them), jumps the cursor to one, or locks it there so touchpad flicks can't push it
 * onto another screen. The PC's own mouse is never locked.
 */
@Composable
fun DisplaySheet(
    state: DisplayUiState,
    hapticsEnabled: Boolean,
    onJump: (String) -> Unit,
    onLock: (String, Boolean) -> Unit,
    onRename: (String, String?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    var editingDisplayId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingDisplay = state.displays.firstOrNull { it.id == editingDisplayId && it.canRename }
        ?.takeIf { state.supported && state.available }
    LaunchedEffect(editingDisplay?.id) {
        if (editingDisplay == null) editingDisplayId = null
    }

    fun tick() {
        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("display_sheet"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Displays",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = state.lockedDisplay?.let { "Cursor locked to ${it.label}" }
                            ?: "Jump: cursor to the middle of a screen · Lock: keep it there",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.locked != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("display_status"),
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.testTag("display_close")) {
                    Icon(Icons.Default.Close, contentDescription = "Close displays")
                }
            }

            val message = when {
                !state.supported -> "Update PcRemote on the PC to pick a display from the phone."
                state.loading && state.displays.isEmpty() -> "Asking the PC…"
                !state.available -> "This PC can't list its displays."
                state.displays.isEmpty() -> "No displays found."
                else -> null
            }
            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("display_message"),
                )
                return@Column
            }

            if (state.displays.size > 1) {
                DisplayMap(
                    displays = state.displays,
                    locked = state.locked,
                    onTap = { id ->
                        tick()
                        onJump(id)
                    },
                    onRename = { id ->
                        tick()
                        editingDisplayId = id
                    },
                )
            }

            state.displays.forEachIndexed { index, display ->
                DisplayRow(
                    index = index,
                    display = display,
                    locked = state.locked == display.id,
                    onJump = {
                        tick()
                        onJump(display.id)
                    },
                    onLock = { lock ->
                        tick()
                        onLock(display.id, lock)
                    },
                    onRename = {
                        tick()
                        editingDisplayId = display.id
                    },
                )
            }

            displayResultHint(state.lastResult)?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("display_result"),
                )
            }
        }
    }

    if (editingDisplay != null) {
        RenameDisplayDialog(
            display = editingDisplay,
            onDismiss = { editingDisplayId = null },
            onSave = { nickname ->
                editingDisplayId = null
                onRename(editingDisplay.id, nickname)
            },
        )
    }
}

@Composable
private fun RenameDisplayDialog(
    display: DisplayInfo,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
) {
    var nickname by rememberSaveable(display.id) { mutableStateOf(display.nickname.orEmpty()) }
    fun save() = onSave(nickname.trim().takeIf { it.isNotEmpty() })

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 400.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Rename display") },
        text = {
            Column {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { value ->
                        val count = minOf(value.codePointCount(0, value.length), MAX_DISPLAY_NICKNAME_LENGTH)
                        nickname = value.substring(0, value.offsetByCodePoints(0, count))
                    },
                    modifier = Modifier.fillMaxWidth().testTag("display_nickname"),
                    label = { Text("Nickname") },
                    placeholder = { Text(display.name) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
                TextButton(onClick = { onSave(null) }) { Text("Use monitor name") }
            }
        },
        confirmButton = { TextButton(onClick = { save() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Tiny map of the desktop layout; the cursor's display is filled, the locked one outlined. */
@Composable
private fun DisplayMap(
    displays: List<DisplayInfo>,
    locked: String?,
    onTap: (String) -> Unit,
    onRename: (String) -> Unit,
) {
    val outline = MaterialTheme.colorScheme.outline
    val cursorFill = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val idleFill = MaterialTheme.colorScheme.surfaceVariant
    val lockColor = MaterialTheme.colorScheme.primary
    val currentDisplays by rememberUpdatedState(displays)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnRename by rememberUpdatedState(onRename)
    val canRename = displays.any { it.canRename }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .testTag("display_map")
            .semantics { contentDescription = "Display layout: tap a screen to move the cursor there" }
            .pointerInput(canRename) {
                fun displayAt(pos: Offset): DisplayInfo? {
                    val rects = layoutRects(currentDisplays, size.width.toFloat(), size.height.toFloat())
                    return currentDisplays.getOrNull(rects.indexOfFirst { it.contains(pos) })
                }
                detectTapGestures(
                    onTap = { pos -> displayAt(pos)?.let { currentOnTap(it.id) } },
                    onLongPress = if (canRename) {
                        { pos -> displayAt(pos)?.takeIf { it.canRename }?.let { currentOnRename(it.id) } }
                    } else {
                        null
                    },
                )
            },
        content = {
            val shape = RoundedCornerShape(4.dp)
            displays.forEachIndexed { index, display ->
                val isLocked = display.id == locked
                Box(
                    modifier = Modifier
                        .background(if (display.cursor) cursorFill else idleFill, shape)
                        .border(if (isLocked) 3.dp else 1.dp, if (isLocked) lockColor else outline, shape)
                        .testTag("display_map_$index")
                        .semantics(mergeDescendants = true) {
                            onClick(label = "Jump to ${display.label}") {
                                onTap(display.id)
                                true
                            }
                            if (display.canRename) {
                                onLongClick(label = "Rename ${display.label}") {
                                    onRename(display.id)
                                    true
                                }
                            }
                        }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = display.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val rects = layoutRects(displays, width.toFloat(), height.toFloat())
        val tiles = rects.zip(measurables).map { (rect, tile) ->
            tile.measure(Constraints.fixed(max(0, rect.width.roundToInt()), max(0, rect.height.roundToInt())))
        }
        layout(width, height) {
            tiles.forEachIndexed { index, tile ->
                tile.place(rects[index].left.roundToInt(), rects[index].top.roundToInt())
            }
        }
    }
}

@Composable
private fun DisplayRow(
    index: Int,
    display: DisplayInfo,
    locked: Boolean,
    onJump: () -> Unit,
    onLock: (Boolean) -> Unit,
    onRename: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (display.cursor) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = if (locked) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("display_row_$index"),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = display.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = buildList {
                    if (display.nickname != null) add("(${display.name})")
                    add(displayDetails(display))
                    if (display.cursor) add("cursor here")
                    if (display.primary) add("main display")
                }
                Text(
                    text = details.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (display.nickname == null) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (display.canRename) {
                IconButton(onClick = onRename, modifier = Modifier.testTag("display_rename_$index")) {
                    Icon(Icons.Default.Edit, contentDescription = "Rename ${display.label}", modifier = Modifier.size(22.dp))
                }
            }
            FilledTonalButton(
                onClick = onJump,
                modifier = Modifier.testTag("display_jump_$index"),
            ) {
                Text("Jump")
            }
            IconToggleButton(
                checked = locked,
                onCheckedChange = onLock,
                modifier = Modifier.testTag("display_lock_$index"),
            ) {
                Icon(
                    imageVector = if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = if (locked) "Unlock cursor from ${display.label}" else "Lock cursor to ${display.label}",
                    tint = if (locked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
