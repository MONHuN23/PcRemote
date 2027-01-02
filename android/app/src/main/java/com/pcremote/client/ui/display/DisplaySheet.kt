package com.pcremote.client.ui.display

import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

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
 * The PC's displays, left to right: jumps the cursor to one, or locks it there so touchpad flicks
 * can't push it onto another screen (the PC's own mouse is never locked). Further down the Windows
 * display setup, where every change asks for confirmation and the PC undoes it after 15 s.
 */
@Composable
internal fun DisplaySheet(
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
    onWindows: () -> Unit = {},
    /** Set when the panel was opened from Controls. */
    onBack: (() -> Unit)? = null,
    setup: DisplaySetupState = DisplaySetupState(),
    onProfiles: () -> Unit = {},
    /** The PC's cursor right now, where the PC tells. */
    cursor: () -> CursorMessage? = { null },
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    val displays by rememberUpdatedState(state.displays)
    val currentCursor by rememberUpdatedState(cursor)
    // The live position knows more than the last list. Only a move to another display counts here.
    val cursorId by remember {
        derivedStateOf {
            pointerPlace(currentCursor(), displays)?.let { displays[it.index].id } ?: displays.firstOrNull { it.cursor }?.id
        }
    }
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    var lastCursorId by rememberSaveable { mutableStateOf(cursorId) }
    // Follow the cursor to another display, but keep what was tapped across unrelated refreshes.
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
        val several = state.displays.size > 1
        WorkPanel(Modifier.testTag("display_sheet"), notice = LocalNotice.current ?: error,
            noticeTag = "display_result", onClose = onClose, header = {
                if (onBack != null) ActionTile("Back", Modifier.testTag("display_back"), Glyphs.ArrowLeft, flat = true, click = onBack)
                Text("Displays", Modifier.weight(1f).semantics { heading() }, style = Title)
                Close("display_close", onClose)
            }) {
            val message = when {
                !connected -> "Connect to a PC to list displays."
                !state.supported -> "Update PcRemote on the PC to list displays."
                state.loading && state.displays.isEmpty() -> "Asking the PC…"
                !state.available -> "This PC can’t list its displays."
                state.displays.isEmpty() -> "No displays found."
                else -> null
            }
            val note = displayNote(state.note).takeIf { connected && state.supported }
            if (note != null) {
                Caution(note, Modifier.testTag("display_note"))
                if (state.note != DisplayChangeDetail.TEMPORARY) {
                    ActionTile("Refresh display list", Modifier.fillMaxWidth().testTag("display_refresh"),
                        enabled = !state.loading && !LocalBlocked.current, primary = true, click = onRefresh)
                }
            }
            // Nobody knows what is on: no list to pick from until the PC can tell.
            if (note != null && state.note == DisplayChangeDetail.UNVERIFIED) return@WorkPanel
            if (message != null) {
                if (connected && state.loading && state.supported) {
                    LoadingHint(message, "display_message")
                } else {
                    Hint(message, "display_message")
                }
                return@WorkPanel
            }

            var expanded by rememberSaveable(short) { mutableStateOf(!short) }
            val map = expanded && state.displays.isNotEmpty()
            if (setup.offered) OnThisPhone { ProfilesEntry(setup, onProfiles) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Hint(
                    if (map) "Tap a row to select. Tap the map to move the cursor."
                    else "Tap a row to select. Jump moves the cursor.",
                    "display_helper_text",
                    modifier = Modifier.weight(1f),
                )
                if (state.displays.isNotEmpty()) OnThisPhone {
                    LinkButton(if (expanded) "Hide map" else "Show map", Modifier.testTag("display_layout_toggle")) {
                        expanded = !expanded
                    }
                }
            }
            if (map) DisplayMap(
                displays = state.displays,
                selectedId = selectedId,
                locked = state.locked,
                cursor = cursor,
                onTap = { id ->
                    selection = id
                    if (onJump(id)) tick()
                },
                onRename = { id -> editingDisplayId = id },
            )
            state.displays.forEachIndexed { index, display ->
                DisplayRow(
                    selected = selectedId == display.id,
                    onSelect = { selection = display.id },
                    onBrightness = { onBrightness(display.id, it) },
                    numbered = several,
                    index = index,
                    display = display,
                    cursorHere = cursorId == display.id,
                    locked = state.locked == display.id,
                    onJump = {
                        selection = display.id
                        if (onJump(display.id)) tick()
                    },
                    onLock = { lock -> if (onLock(display.id, lock)) tick() },
                    onRename = { editingDisplayId = display.id },
                )
            }
            if (setup.off.isNotEmpty()) {
                CategoryLabel("Connected · outside desktop", Modifier.testTag("display_off"))
                for (target in setup.off) {
                    OffDisplay(target, state.switching == null && setup.ready && !LocalBlocked.current) {
                        if (onSwitch("enable", target.id)) tick()
                    }
                }
            }
            SetupActions(state, setup, state.displays.firstOrNull { it.id == selectedId }) { action, id ->
                if (onSwitch(action, id)) tick()
            }
            OnThisPhone {
                LinkButton("Window controls", Modifier.fillMaxWidth().testTag("display_windows"), click = onWindows)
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

/** What Windows shows on. [picked] is the selected display. */
@Composable
private fun SetupActions(state: DisplayUiState, setup: DisplaySetupState, picked: DisplayInfo?, change: (String, String?) -> Unit) {
    val several = state.displays.size > 1
    val idle = state.switching == null
    CategoryLabel(listOfNotNull("Display setup", picked?.label).joinToString(" · "), Modifier.testTag("display_setup"))
    if (!idle) Hint("Changing the displays…", "display_changing", StatusNoteBlue)
    if (!state.canSwitch) {
        Hint("Changing the display setup only works on the home network, where someone can fix the picture on the PC.",
            "display_setup_home_only", WarningColor)
        return
    }
    if (picked != null && !picked.primary) ActionTile("Make primary", Modifier.fillMaxWidth().testTag("display_set_primary"),
        enabled = idle, fill = Selected, ink = OnSelectedBlue) { change("set_primary", picked.id) }
    // Nothing to extend to when all are on. A mirrored one counts as on, but isn't in the list.
    val targets = setup.setup?.takeIf { it.available }?.targets
    val more = targets == null || targets.any { it.state != "active" } || targets.size != state.displays.size
    Grid(2, buildList {
        add { OutlineButton("Extend", it.testTag("display_extend_all"), idle && more) { change("extend_all", null) } }
        if (picked != null) add {
            OutlineButton("Only ${picked.label}", it.testTag("display_only"), idle && several) { change("only", picked.id) }
        }
    })
    if (picked != null) OutlineButton("Disconnect from desktop", Modifier.fillMaxWidth().testTag("display_disable"), idle && several) {
        change("disable", picked.id)
    }
    Hint("Windows layout only. Panel power is unchanged. Extend may recall just the last layout. Press Win+P on the PC or use " +
        "Windows display settings there if a screen is missing.", "display_setup_hint")
}
