package com.pcremote.client.ui.controls

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.*
import com.pcremote.client.ui.power.PowerRows
import com.pcremote.client.ui.theme.*
import com.pcremote.client.ui.timer.*

/** Where the Controls panel is. Displays and Settings are panels of their own. */
enum class ControlsPage(val title: String) {
    HOME("Controls"), POWER("Power"), WINDOWS("Windows"), TIMER("Sleep timer"), APPS("Apps"),
    FAVORITES("Favorites")
}

/**
 * One place for what isn't a touchpad or keyboard action. A section is shown only when this PC
 * can do it, and nothing here acts on the first tap that changes the screens or turns the PC off.
 */
@Composable
internal fun ControlsSheet(
    page: ControlsPage,
    /** A PC that can be controlled now: connected, not locked and not going off. */
    connected: Boolean,
    /** Why it can't, such as "Disconnected". */
    status: String,
    displays: DisplayUiState,
    power: List<PowerAction>,
    hapticsEnabled: Boolean,
    onPage: (ControlsPage) -> Unit,
    onBack: () -> Unit,
    onOpenDisplays: () -> Unit,
    onOpenSettings: () -> Unit,
    onConnect: () -> Unit,
    onPower: (PowerAction) -> Unit,
    onKey: (KeyMessage) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    timer: TimerUiState = TimerUiState(),
    /** The timer can be managed: like [connected], but a locked PC is fine. */
    timerReachable: Boolean = false,
    timerClock: () -> Long = { 0L },
    onSetTimer: (TimerAction, Int, PcTimer?) -> Unit = { _, _, _ -> },
    onCancelTimer: (PcTimer) -> Unit = {},
    onRefreshTimer: () -> Unit = {},
    apps: AppsUiState = AppsUiState(),
    onOpenApp: (AppInfo) -> Unit = {},
    /** The visible favorites in their new order. */
    onFavorites: (List<String>) -> Unit = {},
    onRefreshApps: () -> Unit = {},
    /** Opens the preview of the PC's Desktop profile; null: this PC has no profiles for us. */
    onDesktop: (() -> Unit)? = null,
) {
    // A page that the PC no longer offers falls back to the list.
    val shown = when (page) {
        ControlsPage.POWER -> page.takeIf { connected && power.isNotEmpty() }
        ControlsPage.WINDOWS -> page.takeIf { connected }
        ControlsPage.TIMER -> page.takeIf { timerReachable && timer.actions != null }
        ControlsPage.APPS -> page.takeIf { connected && apps.allowed != null }
        ControlsPage.FAVORITES -> page.takeIf { connected && apps.allowed == true }
        ControlsPage.HOME -> page
    } ?: ControlsPage.HOME

    // Ends with the timer it belongs to: a new revision shows the new countdown.
    var editTimer by rememberSaveable(timer.running?.id, timer.running?.revision) { mutableStateOf(false) }
    fun openTimer(edit: Boolean) {
        editTimer = edit
        onPage(ControlsPage.TIMER)
    }

    // Keyed, so that a new page starts at its top and not where the last one was scrolled to.
    key(shown) { WorkPanel(modifier.testTag("controls_sheet"), header = {
        if (shown != ControlsPage.HOME) {
            ActionTile("Back", Modifier.testTag("controls_back"), Icons.AutoMirrored.Filled.ArrowBack, flat = true,
                click = onBack)
        }
        Text(if (shown == ControlsPage.POWER && timer.actions != null) "Power & timer" else shown.title,
            Modifier.weight(1f).semantics { heading() }, style = Title)
        Close("controls_close", onClose)
    }) {
        when (shown) {
            ControlsPage.HOME -> {
                // Offline it is what was known last. While the PC is being asked, nothing.
                if (timer.running != null && timer.stale != timerReachable) {
                    TimerCard(timer, timerClock, onEdit = { openTimer(true) }, onCancelTimer)
                }
                Home(connected, status, displays, power, timer, apps, onOpenApp, onPage, onOpenDisplays, onDesktop, onOpenSettings, onConnect)
            }
            ControlsPage.APPS -> AppsPanel(apps, onOpenApp, { onPage(ControlsPage.FAVORITES) }, onRefreshApps)
            ControlsPage.FAVORITES -> FavoritesPanel(apps, onFavorites)
            ControlsPage.POWER -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PowerRows(power, onPower)
                if (timer.actions != null) {
                    Entry("Sleep timer", timerDetail(timer, timerClock), Glyphs.Timer, "controls_timer") { openTimer(false) }
                }
            }
            ControlsPage.TIMER -> TimerPanel(timer, timerClock, editTimer, { editTimer = it }, onSetTimer, onCancelTimer, onRefreshTimer)
            ControlsPage.WINDOWS -> WindowActions(displays, hapticsEnabled, onKey)
        }
    } }
}

@Composable
private fun Home(
    connected: Boolean,
    status: String,
    displays: DisplayUiState,
    power: List<PowerAction>,
    timer: TimerUiState,
    apps: AppsUiState,
    onOpenApp: (AppInfo) -> Unit,
    onPage: (ControlsPage) -> Unit,
    onOpenDisplays: () -> Unit,
    onDesktop: (() -> Unit)?,
    onOpenSettings: () -> Unit,
    onConnect: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (connected) {
            if (apps.allowed == true) {
                FavoriteTiles(apps, onOpenApp)
                AppOutcome(apps)
            }
            if (apps.allowed != null) {
                Entry("Apps", if (apps.allowed) "Approved apps and favorites" else "Off on the PC",
                    Icons.Default.Apps, "controls_apps") { onPage(ControlsPage.APPS) }
            }
            val tiles = buildList<@Composable (Modifier) -> Unit> {
                if (displays.hasList || displays.locked != null) add {
                    Tile("Displays", Glyphs.Displays, it.testTag("controls_displays"), click = onOpenDisplays)
                }
                add { Tile("Windows", Glyphs.Windows, it.testTag("controls_windows")) { onPage(ControlsPage.WINDOWS) } }
            }
            Pairs(tiles)
            if (onDesktop != null) {
                Entry("Desktop", "Back to the saved desk layout", Icons.Default.DesktopWindows, "controls_desktop", onDesktop)
            }
            if (power.isNotEmpty()) {
                Entry(if (timer.actions != null) "Power & timer" else "Power",
                    if (timer.actions != null) "Now or later" else "Lock, sleep, restart, shut down",
                    Glyphs.Power, "controls_power") {
                    onPage(ControlsPage.POWER)
                }
            }
        } else {
            Text("Controls for the PC return when you can control it again.",
                Modifier.testTag("controls_offline"), color = TextSecondary, style = Detail)
            Entry("Connect to PC", status, Icons.Default.Wifi, "controls_connect", onConnect)
        }
        Entry("Settings", "", Icons.Outlined.Settings, "controls_settings", onOpenSettings)
    }
}

@Composable
private fun WindowActions(displays: DisplayUiState, hapticsEnabled: Boolean, onKey: (KeyMessage) -> Boolean) {
    val haptic = LocalHapticFeedback.current
    // One screen has nowhere to move a window to. An older PC lists none: then it may have two.
    val canMove = !(displays.hasList && displays.displays.size < 2)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val tile: (KeyboardShortcut, ImageVector, Boolean) -> @Composable (Modifier) -> Unit = { move, icon, enabled ->
            { place ->
                Tile(move.label, icon, place.testTag("controls_${move.name.lowercase()}"), enabled) {
                    if (onKey(move.message) && hapticsEnabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            }
        }
        tile(KeyboardShortcut.PREVIOUS_APP, Icons.Default.Layers, true)(Modifier.fillMaxWidth())
        // The two moves side by side, as the directions they are.
        Pairs(listOf(
            tile(KeyboardShortcut.MOVE_WINDOW_LEFT, Icons.Default.KeyboardDoubleArrowLeft, canMove),
            tile(KeyboardShortcut.MOVE_WINDOW_RIGHT, Icons.Default.KeyboardDoubleArrowRight, canMove),
        ))
        Text("These act on the window that is in front on the PC. Check where it landed.",
            color = TextSecondary, style = Detail)
    }
}

/** Two to a row; one to a row where large text leaves no room. */
@Composable
private fun Pairs(tiles: List<@Composable (Modifier) -> Unit>) {
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    for (row in tiles.chunked(columns)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            for (tile in row) tile(Modifier.weight(1f).fillMaxHeight())
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Tile(label: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, click: () -> Unit) =
    ActionTile(label, modifier.heightIn(min = 56.dp), icon, label = label, enabled = enabled,
        fill = ControlSurface, shape = RoundedCornerShape(16.dp), padding = 8.dp, style = Action.copy(fontWeight = FontWeight.Medium),
        click = click)

@Composable
internal fun Entry(name: String, detail: String, icon: ImageVector, tag: String, click: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(CardSurface)
            .clickable(role = Role.Button, onClick = click).testTag(tag)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), TextPrimary)
        Column(Modifier.weight(1f)) {
            Text(name, style = Body)
            if (detail.isNotEmpty()) Text(detail, color = TextSecondary, style = Detail)
        }
        Icon(Icons.Default.ChevronRight, null, tint = TextSecondary)
    }
}
