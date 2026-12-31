package com.pcremote.client.ui.windows

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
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

/** One window and what can be done with it now. The rest of the actions is M9.3. */
@Composable
internal fun WindowDetails(
    picked: PickedWindow, canAct: Boolean, displays: DisplayUiState, hapticsEnabled: Boolean, onFront: () -> Unit,
    onMove: (DisplayInfo) -> Unit,
) {
    val window = picked.window
    val haptic = LocalHapticFeedback.current
    fun felt() {
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val place = displays.numbered(window.displayId)
    OutlineCard(Modifier.testTag("window_details").then(if (window.front) Modifier.border(1.dp, FrontEdge, cardShape) else Modifier)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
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
    if (window.state == "fullscreen") Hint("Exit fullscreen on the PC to move or resize this window.", "window_full", WarningColor)
    else if (others.isEmpty()) return
    else if (window.state == "minimized") Hint("Bring it to front to move it.", "window_minimized")
    else {
        CategoryLabel("Move window to")
        Grid(others.size.coerceAtMost(3), others.map { display ->
            { spot ->
                OutlineButton(displays.numbered(display.id)!!, spot.testTag("window_to_${display.id}"), ready && "move" in window.actions,
                    if (display.isTv) Glyphs.Tv else Glyphs.Displays, name = "Move this window to ${display.label}") { felt(); onMove(display) }
            }
        })
    }
}
