package com.pcremote.client.ui.windows

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.AppIcon
import com.pcremote.client.ui.theme.*

/** The Windows page of Controls: which window is in front, and where it should be. */
@Composable
internal fun WindowsPanel(
    desk: DeskUiState, displays: DisplayUiState, hapticsEnabled: Boolean, onKey: (KeyMessage) -> Boolean,
    onMove: (to: DisplayInfo, from: DisplayInfo?) -> Unit, onOpenDisplays: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    fun felt() {
        if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    // One screen has nowhere to move a window to. An older PC lists none: then it may have two.
    val canMove = !(displays.hasList && displays.displays.size < 2)
    val here = displays.displays.find { it.id == desk.window?.displayId }

    if (desk.offered) {
        CategoryLabel("Foreground window")
        OutlineCard(Modifier.testTag("windows_front").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                if (desk.window != null) AppIcon(desk.window.iconKey, running = true)
                Column(Modifier.weight(1f)) {
                    Text(desk.window?.name ?: if (desk.loaded) "Desktop" else "Asking the PC…", style = Body)
                    if (here != null) Text(here.label, color = TextSecondary, style = Detail)
                }
            }
        }
        if (desk.problem != null) Hint(desk.problem, "windows_problem", WarningColor)
    }
    val key: (KeyboardShortcut, ImageVector, Boolean) -> @Composable (Modifier) -> Unit = { shortcut, icon, enabled ->
        { place ->
            TileButton(shortcut.label, icon, place.testTag("controls_${shortcut.name.lowercase()}"), enabled) {
                if (onKey(shortcut.message)) felt()
            }
        }
    }
    Grid(2, listOf(
        key(KeyboardShortcut.PREVIOUS_APP, Glyphs.Stack, true),
        key(KeyboardShortcut.SHOW_DESKTOP, Glyphs.Displays, true),
        key(KeyboardShortcut.MOVE_WINDOW_LEFT, Glyphs.ArrowLeft, canMove),
        key(KeyboardShortcut.MOVE_WINDOW_RIGHT, Glyphs.ArrowRight, canMove),
    ))
    if (desk.offered && displays.hasList) {
        val all = displays.displays
        CategoryLabel("Move active window to")
        Grid(all.size.coerceIn(1, 3), all.map { display ->
            { place ->
                OutlineButton(display.label, place.testTag("windows_to_${display.id}"), name = "Move the window to ${display.label}",
                    enabled = desk.window != null && !desk.moving && display.id != desk.window.displayId) { felt(); onMove(display, null) }
            }
        })
        val tv = all.find { it.isTv }
        val home = all.filter { it != tv }.let { rest -> rest.find { it.primary } ?: rest.firstOrNull() }
        if (tv != null && home != null) ActionTile("Recover window from TV", Modifier.fillMaxWidth().testTag("windows_recover"),
            enabled = !desk.moving, fill = Selected, ink = OnSelectedBlue) { felt(); onMove(home, tv) }
    }
    Hint("Moves affect the foreground window. Check its position on the PC.", "windows_hint")
    if (displays.hasList) OnThisPhone {
        LinkButton("Manage displays", Modifier.fillMaxWidth().testTag("windows_displays"), click = onOpenDisplays)
    }
}

private val TV_WORD = Regex("""\btv\b""", RegexOption.IGNORE_CASE)

/** Windows doesn't say what kind of screen it is, so its name or nickname has to. */
internal val DisplayInfo.isTv: Boolean get() = TV_WORD.containsMatchIn(name) || nickname?.let(TV_WORD::containsMatchIn) == true
