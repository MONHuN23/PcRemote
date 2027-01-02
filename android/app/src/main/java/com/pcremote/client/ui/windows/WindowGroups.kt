package com.pcremote.client.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.AppInfo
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

/** The open windows under the display they are on. */
@Composable
internal fun WindowGroups(list: WindowListUiState, displays: DisplayUiState, onWindow: (ListedWindow) -> Unit) = OnThisPhone {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) { Groups(list, displays, onWindow.takeIf { list.canAct != null }) }
}

@Composable
private fun Groups(list: WindowListUiState, displays: DisplayUiState, open: ((ListedWindow) -> Unit)?) {
    if (list.problem != null) Hint(list.problem, "windows_list_problem", WarningColor)
    if (!list.loaded) {
        if (list.problem == null) LoadingHint("Asking the PC…", "windows_list_loading")
        return
    }
    if (list.partial) PartialList()
    val active = if (displays.hasList) displays.displays else emptyList()
    for (display in active) {
        Group(displays.numbered(display.id)!!, display, list.windows.filter { it.displayId == display.id }, list.partial, open)
    }
    // Never guessed: such a window isn't shown as one of the main display.
    val elsewhere = list.windows.filter { window -> active.none { it.id == window.displayId } }
    if (elsewhere.isNotEmpty() || active.isEmpty()) Group(UNKNOWN_DISPLAY, null, elsewhere, list.partial, open)
}

@Composable
private fun Group(name: String, display: DisplayInfo?, windows: List<ListedWindow>, partial: Boolean, open: ((ListedWindow) -> Unit)?) {
    val unread = partial && windows.isEmpty()
    val tag = "windows_group_${display?.id ?: "unknown"}"
    Row(Modifier.fillMaxWidth().padding(start = 3.dp, end = 3.dp, top = 9.dp, bottom = 1.dp).semantics(mergeDescendants = true) { heading() }.testTag(tag),
        Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
        Icon(if (display?.isTv == true) Glyphs.Tv else Glyphs.Displays, null, Modifier.size(19.dp, 20.dp), GroupInk)
        Text(name, Modifier.weight(1f), GroupInk, style = CardTitle)
        Text(if (unread) "Incomplete" else "${windows.size}", color = TextSecondary, style = Detail)
    }
    for (window in windows) WindowRow(window, null, open)
    if (windows.isEmpty()) Hint(if (unread) "Could not read this display." else "No open windows.", "${tag}_empty")
}

@Composable
internal fun RefreshWindows(click: () -> Unit) =
    ActionTile("Refresh windows", Modifier.testTag("windows_refresh"), Glyphs.Restart, flat = true, click = click)

/** The windows of one app, to choose from. */
@Composable
internal fun AppWindows(list: WindowListUiState, app: AppInfo?, displays: DisplayUiState, onRefresh: () -> Unit, onWindow: (ListedWindow) -> Unit) = OnThisPhone {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(app?.name.orEmpty(), Modifier.semantics { heading() }, style = CardTitle.copy(fontSize = 17.sp, lineHeight = 22.sp))
                Text("Choose a window", Modifier.padding(top = 2.dp), TextSecondary, style = Detail)
            }
            RefreshWindows(onRefresh)
        }
        if (list.problem != null) Hint(list.problem, "windows_list_problem", WarningColor)
        else if (!list.loaded) LoadingHint("Asking the PC…", "windows_list_loading")
        if (list.partial) PartialList()
        for (window in list.windows) WindowRow(window, displays.numbered(window.displayId) ?: UNKNOWN_DISPLAY, onWindow.takeIf { list.canAct != null })
        if (list.loaded && list.windows.isEmpty()) Hint("No windows found. Go back to Apps to launch.", "windows_none")
    }
}

@Composable
private fun PartialList() =
    Hint("Partial list · Some windows could not be checked. Refresh to try again.", "windows_partial", WarningColor)

/** [place]: named where the page doesn't say it. Without [open] it is only to look at. */
@Composable
private fun WindowRow(window: ListedWindow, place: String?, open: ((ListedWindow) -> Unit)?) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val narrow = narrowScreen
    Row(
        Modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (pressed) Selected else ControlSurface, buttonShape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, buttonShape) else if (window.front) Modifier.border(1.dp, FrontEdge, buttonShape) else Modifier)
            .then(if (open == null) Modifier.semantics(mergeDescendants = true) {}
                else Modifier.clickable(source, null, role = Role.Button) { open(window) })
            .testTag("window_${window.ref}").padding(horizontal = 12.dp, vertical = 10.dp),
        Arrangement.spacedBy(if (narrow) 9.dp else 13.dp), Alignment.CenterVertically,
    ) {
        WindowIdentity(window, place)
        if (open != null && !(narrow && window.front && !largeText)) Icon(Glyphs.ChevronRight, null, Modifier.size(19.dp), TextSecondary)
    }
}

/** Icon, name, title, place and state, and whether it is in front. */
@Composable
internal fun RowScope.WindowIdentity(window: ListedWindow, place: String?) {
    AppIcon(window.iconKey, running = true)
    Column(Modifier.weight(1f)) {
        Text(windowName(window.name, window.number), style = Body.copy(lineHeight = 19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (window.title != null) Text(window.title, Modifier.padding(top = 6.dp), TextSecondary, style = Detail, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull("Last display".takeIf { window.state == "minimized" }, place, stateName(window.state)).joinToString(" · "),
            Modifier.padding(top = 5.dp), TextSecondary, style = Detail)
        if (window.front && largeText) InFront(Modifier.padding(top = 5.dp))
    }
    if (window.front && !largeText) InFront()
}

internal val narrowScreen: Boolean
    @Composable get() = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < 370.dp

internal const val UNKNOWN_DISPLAY = "Unknown display"

@Composable
private fun InFront(modifier: Modifier = Modifier) = Text("In front",
    modifier.background(Selected, RoundedCornerShape(14.dp)).padding(horizontal = 9.dp, vertical = 5.dp), OnSelectedBlue,
    style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp), maxLines = 1)
