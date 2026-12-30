package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.KeyMessage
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

/** One line about what the last command came to (null = nothing to say). */
fun displayResultHint(result: String?, detail: String? = null, action: String? = null): String? = when (result) {
    "confirmed" -> if (detail == DisplayChangeDetail.TEMPORARY) "Windows could not save. Temporary layout only."
        else "Display setup kept."
    "reverted", "no_change" -> when {
        detail == DisplayChangeDetail.EXPIRED -> "Keep came too late. The PC went back to the previous display setup."
        detail == DisplayChangeDetail.SCREENS_CHANGED ->
            "The screens changed in the meantime. The PC went back to the previous display setup."
        result == "reverted" -> "Back to the previous display setup."
        action == "extend_all" -> "Windows changed nothing. A connected screen can still be off."
        action == "profile" -> "This layout is already on."
        else -> "Nothing to change."
    }
    "failed" -> when (detail) {
        DisplayChangeDetail.NOT_RESTORED -> "Going back did not work. Check the picture on the PC."
        DisplayChangeDetail.UNVERIFIED -> "Display setup unverified. Check the picture on the PC."
        else -> "The PC couldn't complete the display action. Try again."
    }
    "ok" -> if (detail == DEFAULT_SAVED) "Default primary display saved." else null
    "stale" -> "The displays changed in the meantime. Look at the list, then try again."
    "not_found" -> if (action == "profile") "That profile can’t be used any more. The list is up to date now."
        else "That display is gone (switched off?). The list is up to date now."
    "unsupported" -> "The PC can't rename this display."
    "unavailable" -> "This PC can't list its displays."
    "last_display" -> "At least one display has to stay on."
    "rejected" -> "Windows doesn't allow that display setup."
    "not_allowed" -> "The PC doesn't allow that over Tailscale."
    "busy" -> "The last display change isn't finished yet."
    else -> null
}

/** [displayResultHint], for as long as it takes to read it. */
@Composable
internal fun displayNotice(state: DisplayUiState): String? {
    val result = displayResultHint(state.lastResult, state.lastDetail, state.lastAction)
    var shown by remember(result, state.resultCount) { mutableStateOf(result) }
    val timeout = androidx.compose.ui.platform.LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L
    LaunchedEffect(result, state.resultCount) {
        kotlinx.coroutines.delay(timeout)
        shown = null
    }
    return shown
}

/** What is wrong with the PC's displays now, and the way out on the PC itself. */
fun displayNote(note: String?): String? = when (note) {
    DisplayChangeDetail.TEMPORARY -> "Temporary layout. Windows could not save the change, so it may be gone " +
        "after a restart or when a screen is unplugged."
    DisplayChangeDetail.NOT_RESTORED -> "The previous display setup did not come back. This list shows what is on " +
        "now. $RESCUE"
    DisplayChangeDetail.UNVERIFIED -> "Layout unverified. Check the picture on the PC. $RESCUE"
    else -> null
}

private const val RESCUE = "If a screen is missing, press Win+P on the PC or use Windows display settings."

/** Display rectangles scaled into a [width] x [height] box, keeping the desktop's shape. */
fun layoutRects(displays: List<DisplayInfo>, width: Float, height: Float, gap: Float = 4f): List<Rect> {
    if (displays.isEmpty() || width <= 0f || height <= 0f) return emptyList()
    val left = displays.minOf { it.x.toLong() }
    val top = displays.minOf { it.y.toLong() }
    val right = displays.maxOf { it.x.toLong() + it.width }
    val bottom = displays.maxOf { it.y.toLong() + it.height }
    val scale = minOf(width / max(1L, right - left), height / max(1L, bottom - top))
    val offsetX = (width - (right - left) * scale) / 2f
    val offsetY = (height - (bottom - top) * scale) / 2f
    return displays.map { d ->
        val l = offsetX + (d.x - left) * scale
        val t = offsetY + (d.y - top) * scale
        Rect(l + gap / 2, t + gap / 2, l + d.width * scale - gap / 2, t + d.height * scale - gap / 2)
    }
}

/** Resolves the single authoritative selected display ID for both [DisplayMap] and [DisplayRow]. */
internal fun resolveSelectedDisplayId(
    displays: List<DisplayInfo>,
    selection: String?,
    locked: String?,
): String? =
    selection?.takeIf { id -> displays.any { it.id == id } }
        ?: displays.firstOrNull { it.cursor }?.id
        ?: locked?.takeIf { id -> displays.any { it.id == id } }
        ?: displays.firstOrNull { it.primary }?.id
        ?: displays.firstOrNull()?.id

/**
 * Displays card: lists the PC's monitors / TV left to right (with a small map of how Windows
 * arranges them), jumps the cursor to one, or locks it there so touchpad flicks can't push it
 * onto another screen. The PC's own mouse is never locked.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    onSwitch: (String, String?) -> Boolean = { _, _ -> false },
    onRefresh: () -> Unit = {},
    onKey: (KeyMessage) -> Boolean = { false },
    /** Set when the panel was opened from Controls. */
    onBack: (() -> Unit)? = null,
    setup: DisplaySetupState = DisplaySetupState(),
    onProfiles: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    val cursorId = state.displays.firstOrNull { it.cursor }?.id
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    var lastCursorId by rememberSaveable { mutableStateOf(cursorId) }
    // Reconcile selection when the server reports that the cursor moved to a different monitor,
    // while keeping manual card taps intact across unrelated refreshes.
    LaunchedEffect(cursorId) {
        if (cursorId != lastCursorId) {
            lastCursorId = cursorId
            if (cursorId != null) selection = cursorId
        }
    }
    val selectedId = resolveSelectedDisplayId(state.displays, selection, state.locked)
    // Clear stale IDs when a previously selected display disappears so it cannot resurrect later.
    LaunchedEffect(state.displays, selection, selectedId) {
        if (state.displays.isNotEmpty() && selection != null && state.displays.none { it.id == selection }) {
            selection = selectedId
        }
    }
    var editingDisplayId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingDisplay = state.displays.firstOrNull { it.id == editingDisplayId && it.canRename }
        ?.takeIf { connected && state.supported && state.available && !LocalBlocked.current }
    LaunchedEffect(editingDisplay?.id) {
        if (editingDisplay == null) editingDisplayId = null
    }

    fun tick() {
        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val error = displayNotice(state)
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        val short = maxHeight < 480.dp
        val numbered = state.displays.size > 1
        WorkPanel(Modifier.testTag("display_sheet"), notice = LocalNotice.current ?: error,
            noticeTag = "display_result", header = {
                Column(Modifier.weight(1f)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = if (short) 4.dp else 8.dp, bottom = if (short) 0.dp else 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(width = 32.dp, height = 4.dp)
                                .background(GrabHandle, RoundedCornerShape(9.dp))
                                .testTag("display_grab_handle"),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onBack != null) {
                            ActionTile("Back", Modifier.testTag("display_back"), Icons.AutoMirrored.Filled.ArrowBack,
                                flat = true, click = onBack)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Displays",
                                style = Title.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                                color = TextPrimary,
                            )
                            if (connected) state.lockedDisplay?.let {
                                Text("Cursor locked to ${it.label}", Modifier.testTag("display_status"), AccentBlue,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = Detail)
                            }
                        }
                        Close("display_close", onClose)
                    }
                }
            }) {
            val message = when {
                !connected -> "Connect to a PC"
                !state.supported -> "Update PcRemote on the PC to list displays"
                state.loading && state.displays.isEmpty() -> "Asking the PC…"
                !state.available -> "This PC can’t list its displays"
                state.displays.isEmpty() -> "No displays found."
                else -> null
            }
            val note = displayNote(state.note).takeIf { connected && state.supported }
            if (note != null) {
                Text(note, Modifier.fillMaxWidth().testTag("display_note").background(NoteSurface, RoundedCornerShape(12.dp))
                    .padding(12.dp), WarningColor, style = Detail)
                if (state.note != DisplayChangeDetail.TEMPORARY) {
                    ActionTile("Refresh display list", Modifier.fillMaxWidth().testTag("display_refresh"),
                        enabled = !state.loading && !LocalBlocked.current, primary = true,
                        shape = RoundedCornerShape(14.dp), click = onRefresh)
                }
            }
            if (note != null && state.note == DisplayChangeDetail.UNVERIFIED) {
                // Nobody knows what is on: no list to pick from until the PC can tell.
            } else if (message != null) {
                if (connected && state.loading && state.supported) CircularProgressIndicator(Modifier.size(16.dp))
                Text(message, Modifier.testTag("display_message"))
            } else {
                if (setup.offered) ProfilesEntry(setup, onProfiles)
                Text(
                    "Tap a display to select it. Jump moves the cursor; Lock limits pointer movement.",
                    Modifier.testTag("display_helper_text"),
                    color = TextSecondary,
                    style = Detail.copy(fontSize = 12.sp, lineHeight = 17.sp),
                )
                var expanded by rememberSaveable(short) { mutableStateOf(!short) }
                if (short && state.displays.size > 1) {
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide layout" else "Show layout") }
                }
                if (expanded && state.displays.size > 1) {
                    DisplayMap(
                        displays = state.displays,
                        selectedId = selectedId,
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

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.displays.forEachIndexed { index, display ->
                        DisplayRow(
                            selected = selectedId == display.id,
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

                if (setup.off.isNotEmpty()) {
                    Text("Connected · outside desktop", Modifier.testTag("display_off").semantics { heading() },
                        style = Detail.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                    for (target in setup.off) {
                        OffDisplay(target, state.switching == null && setup.ready && !LocalBlocked.current) {
                            if (onSwitch("enable", target.id)) tick()
                        }
                    }
                }

                if (state.displays.size > 1) WindowMoves { if (onKey(it)) tick() }

                // Windows display setup (changes ask for confirmation; the PC undoes them after 15 s).
                val picked = state.displays.firstOrNull { it.id == selectedId }
                val idle = state.switching == null
                Text(if (idle) "Display setup" else "Display setup · changing…", Modifier.testTag("display_setup"),
                    style = Detail.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                if (!state.canSwitch) {
                    Text("Changing the display setup only works on the home network, where someone can fix the " +
                        "picture on the PC.", Modifier.testTag("display_setup_home_only"), TextSecondary, style = Detail)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { if (onSwitch("extend_all", null)) tick() }, Modifier.testTag("display_extend_all"), idle) {
                            Text("Extend all")
                        }
                        if (picked != null && state.displays.size > 1) {
                            OutlinedButton(onClick = { if (onSwitch("only", picked.id)) tick() }, Modifier.testTag("display_only"), idle) {
                                Text("Only ${picked.label}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (!picked.primary) {
                                OutlinedButton(onClick = { if (onSwitch("set_primary", picked.id)) tick() }, Modifier.testTag("display_set_primary"), idle) {
                                    Text("Make primary")
                                }
                            }
                            OutlinedButton(onClick = { if (onSwitch("disable", picked.id)) tick() }, Modifier.testTag("display_disable"), idle) {
                                Text("Disconnect from desktop")
                            }
                        }
                    }
                    Text(
                        "These change the Windows layout only, not a screen's power. Extend all may bring back just " +
                            "the last extended layout. If a screen is missing, or PcRemote stops before it could go " +
                            "back, press Win+P on the PC or use Windows display settings.",
                        Modifier.testTag("display_setup_hint"),
                        color = TextSecondary,
                        style = Detail.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    )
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

/** Proportional map of the desktop layout; the selected display is filled and highlighted, the locked one has a thick border. */
@Composable
private fun DisplayMap(
    displays: List<DisplayInfo>,
    selectedId: String?,
    locked: String?,
    onTap: (String) -> Unit,
    onRename: (String) -> Unit,
) {
    val currentDisplays by rememberUpdatedState(displays)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnRename by rememberUpdatedState(onRename)
    val canRename = displays.any { it.canRename }
    val selectedIndex = displays.indexOfFirst { it.id == selectedId }
    val mapDescription = if (selectedIndex >= 0) {
        "Display arrangement: ${displays.size} displays, display ${selectedIndex + 1} selected. Tap a screen to select and move the cursor there."
    } else {
        "Display arrangement: ${displays.size} displays. Tap a screen to select and move the cursor there."
    }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .height(80.dp)
            .testTag("display_map")
            .semantics { contentDescription = mapDescription }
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
                val isSelected = display.id == selectedId
                val isLocked = display.id == locked
                val borderWidth = when {
                    isLocked -> 3.dp
                    isSelected -> 2.dp
                    else -> 1.dp
                }
                Box(
                    modifier = Modifier
                        .background(if (isSelected) Selected else SlateSurfaceVariant, shape)
                        .border(borderWidth, if (isSelected || isLocked) AccentBlue else FieldEdge, shape)
                        .testTag("display_map_$index")
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${index + 1} · ${display.label}"
                            selected = isSelected
                            role = Role.Button
                            if (isLocked) stateDescription = "Locked"
                            onClick(label = "Select and jump to ${display.label}") {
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
                        text = (index + 1).toString(),
                        color = TextPrimary,
                        style = Compact,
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

/** The same two moves as the keyboard shortcuts. The PC never says where the window went. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WindowMoves(send: (KeyMessage) -> Unit) {
    Text("Front window", style = Detail.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (move in listOf(KeyboardShortcut.MOVE_WINDOW_LEFT, KeyboardShortcut.MOVE_WINDOW_RIGHT)) {
            OutlinedButton(
                onClick = { send(move.message) },
                modifier = Modifier.testTag("display_${move.name.lowercase()}"),
                enabled = !LocalBlocked.current,
            ) { Text(move.label) }
        }
    }
    Text(
        "Moves the window that is in front on the PC. Check where it landed.",
        color = TextSecondary,
        style = Detail.copy(fontSize = 12.sp, lineHeight = 17.sp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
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
    val cardShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("display_row_$index")
            .background(if (selected) Selected else SlateSurfaceVariant, cardShape)
            .border(1.dp, if (selected) SelectedBorder else Color.Transparent, cardShape)
            .clip(cardShape)
            .semantics { this.selected = selected }
            .clickable(role = Role.Button, onClick = onSelect)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (numbered) "${index + 1} · ${display.label}" else display.label,
                modifier = Modifier.padding(end = 8.dp),
                style = Section.copy(fontSize = 14.sp, lineHeight = 20.sp),
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (display.canRename) {
                    ActionTile(
                        name = "Rename ${display.label}",
                        modifier = Modifier.testTag("display_rename_$index"),
                        icon = Icons.Default.Edit,
                        flat = true,
                        ink = TextSecondary,
                        click = onRename,
                    )
                }
                ActionTile(
                    name = "Jump to ${display.label}",
                    modifier = Modifier.testTag("display_jump_$index"),
                    label = "Jump",
                    padding = 10.dp,
                    style = Compact.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    fill = ControlSurface,
                    shape = RoundedCornerShape(12.dp),
                    click = onJump,
                )
                IconToggleButton(
                    checked = locked,
                    onCheckedChange = onLock,
                    modifier = Modifier.testTag("display_lock_$index"),
                ) {
                    Icon(
                        imageVector = if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
                        contentDescription = if (locked) "Unlock cursor from ${display.label}" else "Lock cursor to ${display.label}",
                        modifier = Modifier.size(20.dp),
                        tint = if (locked) AccentBlue else TextSecondary,
                    )
                }
            }
        }
        Text(
            text = listOfNotNull(
                display.name.takeIf { display.nickname != null },
                displayDetails(display),
            ).joinToString(" · "),
            style = Detail.copy(fontSize = 11.sp, lineHeight = 16.sp),
            color = DisplayDetailText,
        )
        val status = listOfNotNull(
            "Main display".takeIf { display.primary },
            "Cursor here".takeIf { display.cursor },
            "Locked".takeIf { locked },
            "Selected".takeIf { selected },
        )
        if (status.isNotEmpty()) {
            Text(
                text = status.joinToString(" · "),
                modifier = Modifier.testTag("display_row_status_$index"),
                style = Compact.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = if (selected) StatusNoteBlue else TextSecondary,
            )
        }
        if (selected) {
            display.brightness?.takeIf { it in 0..100 }?.let { level ->
                HorizontalDivider(
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    color = BrightnessDivider,
                )
                PercentSlider(
                    id = display.id,
                    label = "Brightness",
                    percent = level,
                    tag = "slider_brightness_$index",
                    inlineValue = true,
                    send = onBrightness,
                )
            }
        }
    }
}
