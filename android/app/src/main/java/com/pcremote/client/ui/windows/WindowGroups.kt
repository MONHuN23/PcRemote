package com.pcremote.client.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.ListedWindow
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.AppIcon
import com.pcremote.client.ui.theme.*

/** "Brave · Window 2", or only the name where there is nothing to tell apart. */
internal fun windowName(name: String, number: Int?) = if (number == null) name else "$name · Window $number"

/** As in the Displays panel, so that both speak of the same screen. */
internal fun DisplayUiState.numbered(id: String?): String? =
    displays.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { "${it + 1} · ${displays[it].label}" }

/** The open windows under the display they are on. Only to look at: a row does nothing yet (M9.2). */
@Composable
internal fun WindowGroups(list: WindowListUiState, displays: DisplayUiState) {
    if (list.problem != null) Hint(list.problem, "windows_list_problem", WarningColor)
    if (!list.loaded) {
        if (list.problem == null) Hint("Asking the PC…", "windows_list_loading")
        return
    }
    if (list.partial) Hint("Partial list · Some windows could not be checked. Refresh to try again.", "windows_partial", WarningColor)
    val active = if (displays.hasList) displays.displays else emptyList()
    for (display in active) {
        Group(displays.numbered(display.id)!!, display, list.windows.filter { it.displayId == display.id }, list.partial)
    }
    // Never guessed: such a window isn't shown as one of the main display.
    val elsewhere = list.windows.filter { window -> active.none { it.id == window.displayId } }
    if (elsewhere.isNotEmpty() || active.isEmpty()) Group("Unknown display", null, elsewhere, list.partial)
}

@Composable
private fun Group(name: String, display: DisplayInfo?, windows: List<ListedWindow>, partial: Boolean) {
    val unread = partial && windows.isEmpty()
    val tag = "windows_group_${display?.id ?: "unknown"}"
    Row(Modifier.fillMaxWidth().padding(start = 3.dp, end = 3.dp, top = 9.dp, bottom = 1.dp).semantics(mergeDescendants = true) { heading() }.testTag(tag),
        Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
        Icon(if (display?.isTv == true) Glyphs.Tv else Glyphs.Displays, null, Modifier.size(19.dp, 20.dp), GroupInk)
        Text(name, Modifier.weight(1f), GroupInk, style = CardTitle)
        Text(if (unread) "Incomplete" else "${windows.size}", color = TextSecondary, style = Detail)
    }
    for (window in windows) WindowRow(window)
    if (windows.isEmpty()) Hint(if (unread) "Could not read this display." else "No open windows.", "${tag}_empty")
}

@Composable
private fun WindowRow(window: ListedWindow) {
    val narrow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < 370.dp
    Row(
        Modifier.fillMaxWidth().heightIn(min = 62.dp).background(ControlSurface, buttonShape)
            .then(if (window.front) Modifier.border(1.dp, FrontEdge, buttonShape) else Modifier)
            .semantics(mergeDescendants = true) {}.testTag("window_${window.ref}").padding(horizontal = 12.dp, vertical = 10.dp),
        Arrangement.spacedBy(if (narrow) 9.dp else 13.dp), Alignment.CenterVertically,
    ) {
        AppIcon(window.iconKey, running = true)
        Column(Modifier.weight(1f)) {
            Text(windowName(window.name, window.number), style = Body.copy(lineHeight = 19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (window.title != null) Text(window.title, Modifier.padding(top = 6.dp), TextSecondary, style = Detail, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(when (window.state) {
                "minimized" -> "Last display · Minimized"
                "maximized" -> "Maximized"
                "fullscreen" -> "Fullscreen"
                else -> "Normal"
            }, Modifier.padding(top = 5.dp), TextSecondary, style = Detail)
            if (window.front && largeText) InFront(Modifier.padding(top = 5.dp))
        }
        if (window.front && !largeText) InFront()
    }
}

@Composable
private fun InFront(modifier: Modifier = Modifier) = Text("In front",
    modifier.background(Selected, RoundedCornerShape(14.dp)).padding(horizontal = 9.dp, vertical = 5.dp), OnSelectedBlue,
    style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp), maxLines = 1)
