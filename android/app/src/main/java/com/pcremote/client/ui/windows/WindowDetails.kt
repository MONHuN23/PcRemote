package com.pcremote.client.ui.windows

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** Both the Apps picker and By display use the PC's current offer for this ref. */
@Composable
internal fun WindowDetails(
    picked: PickedWindow, canAct: Boolean, displays: DisplayUiState, hapticsEnabled: Boolean, onFront: () -> Unit,
    onMove: (DisplayInfo) -> Unit, onManage: (String, String) -> Unit,
    onExitFullscreen: (() -> Unit)? = null,
) {
    val window = picked.window
    val haptic = LocalHapticFeedback.current
    fun felt() {
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val place = displays.numbered(window.displayId)
    OutlineCard(Modifier.testTag("window_details").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (narrowScreen) 9.dp else 13.dp), Alignment.CenterVertically) {
            WindowIdentity(window, place ?: UNKNOWN_DISPLAY)
        }
    }
    if (picked.note != null) Hint(picked.note, "window_note", WarningColor)
    val barrier = when {
        !canAct -> "View only · Enable window actions in PC permissions."
        // An answer that is still on its way may know more than the list did.
        picked.checking && "focus" !in window.actions -> null
        place == null || window.displayId == null -> "Display unknown. Refresh the list before managing this window."
        "focus" !in window.actions -> "Windows does not allow changes to this window."
        else -> null
    }
    if (barrier != null) {
        Caution(barrier, Modifier.testTag("window_barrier"))
        return
    }
    val ready = !picked.checking && !picked.acting
    ActionTile("Bring to front", Modifier.fillMaxWidth().testTag("window_focus"), Glyphs.Launch, "Bring to front",
        enabled = ready && !window.front && "focus" in window.actions, fill = Selected, ink = OnSelectedBlue) { felt(); onFront() }
    val others = displays.displays.filter { it.id != window.displayId }
    val full = window.state == "fullscreen"
    val minimized = window.state == "minimized"
    val move = if (minimized) "restore_move" else "move"
    if (full) {
        Hint("Exit fullscreen first to move or resize this window.", "window_full", WarningColor)
        if (onExitFullscreen != null) {
            OutlineButton(
                label = "Exit fullscreen",
                modifier = Modifier.fillMaxWidth().testTag("window_exit_fullscreen"),
                enabled = ready,
                icon = Glyphs.FullscreenExit,
            ) { felt(); onExitFullscreen() }
        }
    }
    else if (others.isNotEmpty() && move in window.actions) {
        CategoryLabel(if (minimized) "Restore and move to" else "Move window to")
        Grid(others.size.coerceAtMost(3), others.map { display ->
            { spot ->
                val verb = if (minimized) "Restore and move" else "Move"
                OutlineButton(displays.numbered(display.id)!!, spot.testTag("window_to_${display.id}"), ready,
                    if (display.isTv) Glyphs.Tv else Glyphs.Displays, name = "$verb this window to ${display.label}") { felt(); onMove(display) }
            }
        })
    } else if (minimized && others.isNotEmpty() && "restore" !in window.actions) {
        Hint("Bring it to front to move it.", "window_minimized") // M9.2
    }
    val sizes = sizeActions(window)
    if (sizes.isNotEmpty()) {
        CategoryLabel("Window size")
        Grid(sizes.size, sizes.map { action ->
            { spot ->
                val icon = when (action) {
                    "minimize" -> Glyphs.Minimize
                    "maximize" -> Glyphs.Windows
                    else -> Glyphs.Restore
                }
                val label = action.replaceFirstChar { it.uppercaseChar() }
                ActionTile(label, spot.testTag("window_$action"), icon, label, enabled = ready,
                    iconSize = 22.dp, padding = 6.dp) { felt(); onManage(window.ref, action) }
            }
        })
        if (sizes.any { it != "minimize" }) {
            Hint("Restoring or maximizing may bring this window forward.", "window_activation")
        }
    }
    if (full || "close" !in window.actions) {
        if (full || sizes.isNotEmpty()) {
            Rule()
            Hint("Close unavailable · Check this window on the PC.", "window_no_close")
        }
        return
    }
    Rule()
    // Keep a question only while the same offer and turn are still on screen.
    val turns = LocalTurns.current
    var asking by remember(window, place, ready, turns.lost) { mutableStateOf(false) }
    ActionTile("Close window", Modifier.fillMaxWidth().testTag("window_close"), enabled = ready,
        flat = true, outlined = true, ink = StatusErrorColor) { felt(); asking = true }
    if (asking && ready && !turns.busy) {
        val location = listOfNotNull("Last display".takeIf { minimized }, place, stateName(window.state)).joinToString(" · ")
        ConfirmDialog(
            question = "Close ${windowName(window.name, window.number)}?",
            text = "$location\n\nThe app may ask you to save changes on the PC.",
            yes = "Request close", tag = "window_close",
            onCancel = { asking = false },
            onConfirm = { asking = false; felt(); onManage(window.ref, "close") },
        )
    }
}
