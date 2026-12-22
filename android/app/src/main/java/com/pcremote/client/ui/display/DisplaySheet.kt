package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlin.math.max
import kotlin.math.roundToInt

/** "3840 × 2160 · 60 Hz · 200%" (refresh and scale left out when unknown / 100 %). */
fun displayDetails(d: DisplayInfo): String {
    val parts = mutableListOf("${d.width} × ${d.height}")
    d.refreshHz?.let { parts += "${it.roundToInt()} Hz" }
    if (d.scale > 0 && (d.scale * 100).roundToInt() != 100) {
        parts += "${(d.scale * 100).roundToInt()}%"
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
    onJump: (String) -> Boolean,
    onLock: (String, Boolean) -> Boolean,
    onRename: (String, String?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    connected: Boolean = true,
    onBrightness: (String, Int) -> Unit = { _, _ -> },
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val openingCursor = remember(state.displays.isEmpty()) {
        state.displays.firstOrNull { it.cursor }?.id ?: state.displays.firstOrNull()?.id
    }
    val selected = (selection ?: openingCursor)?.takeIf { id -> state.displays.any { it.id == id } }
        ?: state.displays.firstOrNull { it.cursor }?.id ?: state.displays.firstOrNull()?.id
    var editingDisplayId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingDisplay = state.displays.firstOrNull { it.id == editingDisplayId && it.canRename }
        ?.takeIf { connected && state.supported && state.available && !LocalBlocked.current }
    LaunchedEffect(editingDisplay?.id) {
        if (editingDisplay == null) editingDisplayId = null
    }

    fun tick() {
        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val result = displayResultHint(state.lastResult)
    var error by remember(result) { mutableStateOf(result) }
    val timeout = androidx.compose.ui.platform.LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L
    LaunchedEffect(result) {
        kotlinx.coroutines.delay(timeout)
        error = null
    }
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        val short = maxHeight < 480.dp
        val measure = widths(Compact)
        val width = minOf(560.dp, maxWidth) - if (maxWidth < 360.dp) 24.dp else 32.dp
        val rects = layoutRects(state.displays, width.value, 80f)
        val numbered = state.displays.size > 2 || state.displays.map { it.label }.distinct().size < state.displays.size ||
            state.displays.withIndex().any { (i, d) -> d.label.length > 12 || measure(d.label).value + 8 > rects[i].width }
        WorkPanel(Modifier.testTag("display_sheet"), notice = LocalNotice.current ?: error,
            noticeTag = "display_result", header = {
                Column(Modifier.weight(1f)) {
                    Text("Displays", style = Title)
                    if (connected) state.lockedDisplay?.let {
                        Text("Cursor locked to ${it.label}", Modifier.testTag("display_status"), AccentBlue,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = Detail)
                    }
                }
                Close("display_close", onClose)
            }) {
            val message = when {
                !connected -> "Connect to a PC"
                !state.supported -> "Update PcRemote on the PC to list displays"
                state.loading && state.displays.isEmpty() -> "Asking the PC…"
                !state.available -> "This PC can’t list its displays"
                state.displays.isEmpty() -> "No displays found."
                else -> null
            }
            if (message != null) {
                if (connected && state.loading && state.supported) CircularProgressIndicator(Modifier.size(16.dp))
                Text(message, Modifier.testTag("display_message"))
            } else {
                var expanded by rememberSaveable(short) { mutableStateOf(!short) }
                if (short && state.displays.size > 1) {
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide layout" else "Show layout") }
                }
                if (expanded && state.displays.size > 1) {
                    DisplayMap(
                        displays = state.displays,
                        numbered = numbered,
                        locked = state.locked,
                        onTap = { id ->
                            selection = id
                            if (onJump(id)) tick()
                        },
                        onRename = { id ->
                            editingDisplayId = id
                        },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    state.displays.forEachIndexed { index, display ->
                        DisplayRow(
                            selected = selected == display.id,
                            onSelect = { selection = display.id },
                            onBrightness = { onBrightness(display.id, it) },
                            numbered = numbered,
                            index = index,
                            display = display,
                            locked = state.locked == display.id,
                            onJump = {
                                selection = display.id
                                if (onJump(display.id)) tick()
                            },
                            onLock = { lock ->
                                if (onLock(display.id, lock)) tick()
                            },
                            onRename = {
                                editingDisplayId = display.id
                            },
                        )
                    }
                }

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

/** Tiny map of the desktop layout; the cursor's display is filled, the locked one outlined. */
@Composable
private fun DisplayMap(
    numbered: Boolean,
    displays: List<DisplayInfo>,
    locked: String?,
    onTap: (String) -> Unit,
    onRename: (String) -> Unit,
) {
    val outline = MaterialTheme.colorScheme.outline
    val cursorFill = Selected
    val idleFill = MaterialTheme.colorScheme.surfaceVariant
    val lockColor = MaterialTheme.colorScheme.primary
    val currentDisplays by rememberUpdatedState(displays)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnRename by rememberUpdatedState(onRename)
    val canRename = displays.any { it.canRename }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .height(80.dp)
            .testTag("display_map")
            .semantics { contentDescription = "Display layout: tap a screen to move the cursor there" }
            .pointerInput(canRename) {
                fun displayAt(pos: Offset): DisplayInfo? {
                    val rects = layoutRects(currentDisplays, size.width.toFloat(), size.height.toFloat(), 4.dp.toPx())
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
                        .border(if (isLocked) 3.dp else 1.dp, if (isLocked || display.cursor) lockColor else outline, shape)
                        .testTag("display_map_$index")
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${index + 1} · ${display.label}"
                            role = Role.Button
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
                        text = if (numbered) (index + 1).toString() else display.label,
                        style = Body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val rects = layoutRects(displays, width.toFloat(), height.toFloat(), 4.dp.toPx())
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
    selected: Boolean,
    onSelect: () -> Unit,
    onBrightness: (Int) -> Unit,
    numbered: Boolean,
    index: Int,
    display: DisplayInfo,
    locked: Boolean,
    onJump: () -> Unit,
    onLock: (Boolean) -> Unit,
    onRename: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag("display_row_$index")
        .background(if (selected) Selected else SlateSurfaceVariant, RoundedCornerShape(12.dp))
        .semantics { this.selected = selected }
        .clickable(role = Role.Button, onClick = onSelect)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (numbered) "${index + 1} · ${display.label}" else display.label,
                modifier = Modifier.weight(1f),
                style = Section,
            )
            if (display.canRename) ActionTile("Rename ${display.label}", Modifier.testTag("display_rename_$index"),
                Icons.Default.Edit, flat = true, ink = TextSecondary, click = onRename)
            ActionTile("Jump to ${display.label}", Modifier.testTag("display_jump_$index"),
                label = "Jump", padding = 8.dp, click = onJump)
            IconToggleButton(locked, onLock, Modifier.testTag("display_lock_$index")) {
                Icon(if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
                    if (locked) "Unlock cursor from ${display.label}" else "Lock cursor to ${display.label}",
                    Modifier.size(20.dp), tint = if (locked) AccentBlue else TextSecondary)
            }
        }
        Text(listOfNotNull(display.name.takeIf { display.nickname != null }, displayDetails(display)).joinToString(" · "),
            style = Detail, color = TextSecondary)
        val status = listOfNotNull(
            "Cursor here".takeIf { display.cursor },
            "Locked".takeIf { locked },
            "Main display".takeIf { display.primary },
        )
        if (status.isNotEmpty()) Text(status.joinToString(" · "), style = Detail, color = AccentBlue)
        display.brightness?.takeIf { it in 0..100 }?.let {
            HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 4.dp), color = SlateBorder)
            PercentSlider(display.id, "Brightness", it, "slider_brightness_$index", inlineValue = true,
                send = onBrightness)
        }
    }
}
