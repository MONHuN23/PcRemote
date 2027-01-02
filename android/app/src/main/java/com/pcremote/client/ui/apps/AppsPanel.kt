package com.pcremote.client.ui.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import com.pcremote.client.ui.windows.WindowListUiState
import com.pcremote.client.ui.windows.numbered

/** On the first page of Controls: one tap opens the app or brings it forward. */
@Composable
internal fun FavoriteTiles(state: AppsUiState, onOpen: (AppInfo) -> Unit) = Grid(MAX_FAVORITES, state.favorites.map { app ->
    { place ->
        val opening = state.opening == app.id
        TileButton(if (opening) "Opening…" else app.name, place.testTag("favorite_${app.id}"), state.canOpen || opening,
            name = app.name, icon = { AppIcon(app) }) { if (state.canOpen) onOpen(app) }
    }
}, gap = 6.dp)

/** What came of the last tap. */
@Composable
internal fun AppOutcome(state: AppsUiState) {
    if (state.done != null) Hint(state.done, "app_done", StatusNoteBlue)
    if (state.problem != null) Hint(state.problem, "app_problem", WarningColor)
}

/** Everything that this PC lets this phone open on this route. */
@Composable
internal fun AppsPanel(
    state: AppsUiState, displays: DisplayUiState, onOpen: (app: AppInfo, display: String?, start: Boolean) -> Unit,
    onFavorites: () -> Unit, onRefresh: () -> Unit, windows: WindowListUiState = WindowListUiState(), onWindows: (AppInfo) -> Unit = {},
    /** The destination display, which outlives a look at the windows. */
    chosen: String? = null, onChosen: (String?) -> Unit = {},
) {
    var askedFor by rememberSaveable { mutableStateOf<String?>(null) }
    AppOutcome(state)
    if (state.allowed != true) {
        Hint("The PC doesn’t allow opening apps yet. In the PcRemote window on the PC, turn on Require PIN, then open Approved apps.",
            "apps_off")
        OutlineButton("Check again", Modifier.fillMaxWidth().testTag("apps_refresh"), click = onRefresh)
        return
    }
    if (!state.loaded && state.apps.isEmpty()) {
        LoadingHint("Asking the PC…", "apps_loading")
        return
    }
    // Only the PC knows for certain which window belongs to the app, so only it can place one.
    val places = displays.displays.takeIf { windows.canAct == true && it.size > 1 }.orEmpty()
    val target = places.find { it.id == chosen }
    OnThisPhone {
        Entry("Favorites", "${state.pinned} of $MAX_FAVORITES pinned", Glyphs.Star, "apps_favorites", click = onFavorites)
    }
    CategoryLabel("Approved apps")
    if (places.isNotEmpty()) SelectField("Destination display", target, listOf(null) + places,
        { displays.numbered(it?.id) ?: "Default position" }, "apps_display", none = "Default position") { onChosen(it?.id) }
    if (state.apps.isEmpty()) Hint(if (state.remote) "No apps are approved for Tailscale." else "No approved apps.", "apps_empty")
    for (app in state.apps) {
        val opening = state.opening == app.id
        val running = app.running == true
        val listed = app.canSwitch && windows.allowed == true && windows.canAct != null
        val unsure = listed && app.running == null
        val count = windows.counts[app.id]?.takeIf { running }
        val detail = when {
            opening -> "Opening…"
            unsure -> "Window match uncertain"
            count != null && count > 1 -> "$count windows · Choose one"
            running -> listOfNotNull("Running", displays.displays.find { it.id == app.displayId }?.label).joinToString(" · ")
            else -> "Launch"
        }
        // F-13*: Local network launches on 1 tap (matching Favorites); Tailscale preserves confirmation.
        val open = {
            if (!state.canOpen) Unit
            else if (listed && count != null && count > 1) onWindows(app)
            else if (app.canSwitch && (running || unsure)) onOpen(app, target?.id, false)
            else if (running) onOpen(app, null, true)
            else if (state.remote) askedFor = app.id
            else onOpen(app, target?.id, true)
        }
        if (listed && (running || unsure)) Paired(
            { place -> Entry(app.name, detail, "app_${app.id}", place, flat = true, enabled = state.canOpen || opening, icon = { AppIcon(app) }, click = open) },
            { place ->
                OnThisPhone { // looking takes no turn
                    ActionTile(when {
                        unsure -> "Refresh ${app.name} windows"
                        count == null -> "${app.name}, manage windows"
                        else -> "${app.name}, manage $count window${if (count == 1) "" else "s"}"
                    }, place.testTag("app_windows_${app.id}"), if (unsure) Glyphs.Restart else Glyphs.Windows, count?.toString(), flat = true,
                        ink = OnSelectedBlue, iconSize = 21.dp) { if (unsure) onRefresh() else onWindows(app) }
                }
            },
        ) else Entry(app.name, detail, "app_${app.id}", enabled = state.canOpen || opening, icon = { AppIcon(app) },
            end = { Icon(if (running) Glyphs.Windows else Glyphs.Launch, null, Modifier.size(19.dp), TextSecondary) }, click = open)
    }
    Hint("Manage approved apps on the PC. Some apps choose their own display.", "apps_hint")

    // The question ends with the app it is about.
    state.apps.find { it.id == askedFor }?.let { app ->
        ConfirmDialog("Launch ${app.name}?",
            if (target == null || !app.canSwitch) "It opens on the PC where it usually does."
            else "Its window goes to ${target.label} where Windows allows it.",
            "Launch", "app_launch", danger = false, onCancel = { askedFor = null }) {
            askedFor = null
            onOpen(app, target?.id, true)
        }
    }
}

/** Two buttons that look like one row: the app itself, and its windows. */
@Composable
private fun Paired(main: @Composable (Modifier) -> Unit, windows: @Composable (Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(ControlSurface, buttonShape), verticalAlignment = Alignment.CenterVertically) {
        main(Modifier.weight(1f))
        Box(Modifier.size(1.dp, 26.dp).background(PairDivider))
        windows(Modifier.widthIn(min = 60.dp).fillMaxHeight())
    }
}

/** The favorites of this phone for this PC. [save] gets the visible ones in their new order. */
@Composable
internal fun FavoritesPanel(state: AppsUiState, save: (List<String>) -> Unit) {
    if (!state.loaded) {
        LoadingHint("Asking the PC…", "favorites_loading")
        return
    }
    val pinned = state.favorites.map { it.id }
    CategoryLabel("Pinned · ${state.pinned}/$MAX_FAVORITES")
    if (state.pinned == 0) Hint("Pinned apps appear at the top of Controls.", "favorites_none")
    state.favorites.forEachIndexed { index, app ->
        OrderRow(app.name, app.id, index, pinned.lastIndex, icon = { AppIcon(app) },
            move = { to -> save(pinned.toMutableList().apply { add(to, removeAt(index)) }) }) { save(pinned - app.id) }
    }
    if (state.hidden.isNotEmpty()) {
        Hint(if (state.hidden.size == 1) "One favorite is hidden over Tailscale." else
            "${state.hidden.size} favorites are hidden over Tailscale.", "favorites_hidden")
    }
    val available = state.apps.filter { it.pin && it.id !in pinned }
    if (available.isEmpty()) return
    val full = state.pinned >= MAX_FAVORITES
    CategoryLabel("Available")
    for (app in available) {
        Entry(app.name, "", "pin_add_${app.id}", enabled = !full, clickLabel = "Pin", icon = { AppIcon(app) },
            end = { Icon(Glyphs.Plus, null, Modifier.size(19.dp), TextSecondary) }) { save(pinned + app.id) }
    }
    if (full) Hint("Remove a favorite to add another.", "favorites_full")
}

/** Something pinned, with buttons to move it and to take it out. */
@Composable
internal fun OrderRow(name: String, tag: String, index: Int, last: Int, icon: (@Composable () -> Unit)? = null, spoken: String = name, move: (Int) -> Unit, remove: () -> Unit) {
    val buttons: @Composable () -> Unit = {
        ActionTile("Move $spoken up", Modifier.testTag("pin_up_$tag"), Glyphs.ArrowUp, enabled = index > 0, flat = true) { move(index - 1) }
        ActionTile("Move $spoken down", Modifier.testTag("pin_down_$tag"), Glyphs.ArrowDown, enabled = index < last, flat = true) { move(index + 1) }
        ActionTile("Remove $spoken", Modifier.testTag("pin_remove_$tag"), Glyphs.Close, flat = true, click = remove)
    }
    Column(Modifier.testTag("pin_$tag")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            icon?.invoke()
            Text(name, Modifier.weight(1f).padding(start = if (icon != null) 8.dp else 0.dp)
                .then(if (spoken != name) Modifier.semantics { contentDescription = spoken } else Modifier), style = Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!largeText) buttons()
        }
        if (largeText) Row(Modifier.fillMaxWidth(), Arrangement.End) { buttons() }
    }
}
