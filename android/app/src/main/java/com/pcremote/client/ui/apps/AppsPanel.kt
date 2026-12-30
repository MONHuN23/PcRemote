package com.pcremote.client.ui.apps

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.controls.Entry
import com.pcremote.client.ui.theme.*

private val AppInfo.glyph: ImageVector
    get() = when (icon) {
        "browser" -> Icons.Default.Public
        "player" -> Glyphs.Media
        "calculator" -> Icons.Default.Calculate
        "sound" -> Icons.AutoMirrored.Filled.VolumeUp
        "editor" -> Icons.Default.Code
        else -> Icons.Default.Widgets
    }

/** On the first page of Controls: one tap opens the app or brings it forward. */
@Composable
internal fun FavoriteTiles(state: AppsUiState, onOpen: (AppInfo) -> Unit) {
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    for (row in state.favorites.chunked(columns)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            for (app in row) FavoriteTile(app, state, Modifier.weight(1f).fillMaxHeight()) { onOpen(app) }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun FavoriteTile(app: AppInfo, state: AppsUiState, modifier: Modifier, click: () -> Unit) {
    val opening = state.opening == app.id
    val ink = if (state.canOpen || opening) TextPrimary else DisabledInk
    Row(
        modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(ControlSurface)
            .clickable(enabled = state.canOpen, role = Role.Button, onClick = click).testTag("favorite_${app.id}")
            .padding(horizontal = 14.dp, vertical = 8.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Icon(app.glyph, null, Modifier.size(22.dp), ink)
        Column(Modifier.weight(1f)) {
            Text(app.name, color = ink, style = Body.copy(fontWeight = FontWeight.Medium), maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (opening) Text("Opening…", color = TextSecondary, style = Detail)
        }
    }
}

/** What came of the last tap. */
@Composable
internal fun AppOutcome(state: AppsUiState) {
    if (state.done != null) Hint(state.done, StatusConnectedColor, "app_done")
    if (state.problem != null) Hint(state.problem, WarningColor, "app_problem")
}

/** Everything that this PC lets this phone open on this route. */
@Composable
internal fun AppsPanel(state: AppsUiState, onOpen: (AppInfo) -> Unit, onFavorites: () -> Unit, onRefresh: () -> Unit) {
    var askedFor by rememberSaveable { mutableStateOf<String?>(null) }
    AppOutcome(state)
    if (state.allowed != true) {
        Hint("The PC doesn’t allow opening apps yet. In the PcRemote window on the PC, turn on Require PIN, then open Approved apps.",
            TextSecondary, "apps_off")
        ActionTile("Check again", Modifier.fillMaxWidth().testTag("apps_refresh"), click = onRefresh)
        return
    }
    if (!state.loaded && state.apps.isEmpty()) {
        Hint("Asking the PC…", TextSecondary, "apps_loading")
        return
    }
    Entry("Favorites", "${state.pinned} of $MAX_FAVORITES pinned", Icons.Default.Star, "apps_favorites", onFavorites)
    Label("Approved apps")
    if (state.apps.isEmpty()) {
        Hint(if (state.remote) "No apps are approved for Tailscale." else "No approved apps.", TextSecondary, "apps_empty")
    }
    for (app in state.apps) {
        val opening = state.opening == app.id
        AppRow(app, when {
            opening -> "Opening…"
            app.running == true -> "Running"
            else -> "Launch"
        }, Modifier.clickable(enabled = state.canOpen, role = Role.Button) {
            // Bringing a window forward changes nothing on the PC; a start does.
            if (app.running == true) onOpen(app) else askedFor = app.id
        }.testTag("app_${app.id}"), dim = !state.canOpen && !opening)
    }
    Hint("Apps are approved on the PC. Some of them choose their own display.", TextSecondary, "apps_hint")

    // The question ends with the app it is about.
    state.apps.find { it.id == askedFor }?.let { app ->
        ConfirmDialog("Launch ${app.name}?", "It opens on the PC where it usually does.", "Launch", "app_launch",
            danger = false, onCancel = { askedFor = null }) {
            askedFor = null
            onOpen(app)
        }
    }
}

/** The favorites of this phone for this PC. [save] gets the visible ones in their new order. */
@Composable
internal fun FavoritesPanel(state: AppsUiState, save: (List<String>) -> Unit) {
    if (!state.loaded) {
        Hint("Asking the PC…", TextSecondary, "favorites_loading")
        return
    }
    val pinned = state.favorites.map { it.id }
    val narrow = LocalDensity.current.fontScale > 1.3f
    Label("Pinned · ${state.pinned}/$MAX_FAVORITES")
    if (state.pinned == 0) Hint("Pinned apps appear at the top of Controls.", TextSecondary, "favorites_none")
    state.favorites.forEachIndexed { index, app ->
        fun moved(to: Int) = save(pinned.toMutableList().apply { add(to, removeAt(index)) })
        val buttons: @Composable () -> Unit = {
            ActionTile("Move ${app.name} up", Modifier.testTag("pin_up_${app.id}"), Glyphs.ArrowUp,
                enabled = index > 0, flat = true) { moved(index - 1) }
            ActionTile("Move ${app.name} down", Modifier.testTag("pin_down_${app.id}"), Glyphs.ArrowDown,
                enabled = index < pinned.lastIndex, flat = true) { moved(index + 1) }
            ActionTile("Remove ${app.name}", Modifier.testTag("pin_remove_${app.id}"), Glyphs.Close, flat = true) {
                save(pinned - app.id)
            }
        }
        AppRow(app, null, Modifier.testTag("pin_${app.id}")) { if (!narrow) buttons() }
        if (narrow) Row(Modifier.fillMaxWidth(), Arrangement.End) { buttons() }
    }
    if (state.hidden.isNotEmpty()) {
        Hint(if (state.hidden.size == 1) "One favorite is hidden over Tailscale." else
            "${state.hidden.size} favorites are hidden over Tailscale.", TextSecondary, "favorites_hidden")
    }
    val available = state.apps.filter { it.pin && it.id !in pinned }
    if (available.isEmpty()) return
    val full = state.pinned >= MAX_FAVORITES
    Label("Available")
    if (full) Hint("Remove a favorite to add another.", TextSecondary, "favorites_full")
    for (app in available) {
        AppRow(app, null, Modifier.clickable(enabled = !full, onClickLabel = "Pin", role = Role.Button) {
            save(pinned + app.id)
        }.testTag("pin_add_${app.id}"), dim = full) {
            Icon(Icons.Default.Add, null, Modifier.padding(end = 12.dp).size(22.dp), if (full) DisabledInk else TextSecondary)
        }
    }
}

@Composable
private fun AppRow(
    app: AppInfo, detail: String?, modifier: Modifier, dim: Boolean = false, end: @Composable RowScope.() -> Unit = {},
) {
    val ink = if (dim) DisabledInk else TextPrimary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(CardSurface).then(modifier)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(app.glyph, null, Modifier.size(22.dp), ink)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(app.name, color = ink, style = Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = if (dim) DisabledInk else TextSecondary, style = Detail)
        }
        end()
    }
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 4.dp).semantics { heading() }, TextSecondary, style = Detail)

@Composable
private fun Hint(text: String, color: Color, tag: String) =
    Text(text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }, color, style = Detail)
