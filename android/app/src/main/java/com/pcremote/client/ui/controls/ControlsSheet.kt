package com.pcremote.client.ui.controls

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.ListedWindow
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.*
import com.pcremote.client.ui.connection.UpdateBadgeDot
import com.pcremote.client.ui.power.PowerRows
import com.pcremote.client.ui.theme.*
import com.pcremote.client.ui.timer.*
import com.pcremote.client.ui.windows.*

/** Where the Controls panel is. Displays and Settings are panels of their own. */
enum class ControlsPage(val title: String) {
    BROWSER("Browser shortcuts"), HOME("Controls"), POWER("Power"), WINDOWS("Windows"), TIMER("Sleep timer"), APPS("Apps"),
    FAVORITES("Favorites"),
    APP_WINDOWS("App windows"), WINDOW("Window details")
}

/** What Good Night starts the timer's form with. Nothing runs before it is confirmed. */
internal val GOOD_NIGHT = TimerAction.SLEEP to 30 * 60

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
    onOpenApp: (app: AppInfo, display: String?, start: Boolean) -> Unit = { _, _, _ -> },
    onFavorite: (AppInfo) -> Unit = { onOpenApp(it, null, true) },
    /** The visible favorites in their new order. */
    onFavorites: (List<String>) -> Unit = {},
    onRefreshApps: () -> Unit = {},
    /** Opens the preview of the PC's Desktop profile; null: this PC has no profiles for us. */
    onDesktop: (() -> Unit)? = null,
    /** The same for its Cinema profile. */
    onCinema: (() -> Unit)? = null,
    desk: DeskUiState = DeskUiState(),
    onMoveWindow: (to: DisplayInfo, from: DisplayInfo?) -> Unit = { _, _ -> },
    windows: WindowListUiState = WindowListUiState(),
    onWindowView: (byDisplay: Boolean) -> Unit = {},
    onRefreshWindows: () -> Unit = {},
    /** The pages behind the last two, see [ControlsPage.APP_WINDOWS]. */
    trail: List<ControlsPage> = emptyList(),
    onAppWindows: (AppInfo) -> Unit = {},
    onWindow: (ListedWindow) -> Unit = {},
    onFocusWindow: () -> Unit = {},
    onMoveListed: (DisplayInfo) -> Unit = {},
    onManageWindow: (String, String) -> Unit = { _, _ -> },
    browserRef: String? = null,
    onBrowser: (com.pcremote.client.protocol.BrowserActionMessage) -> Unit = {},
    hasUpdate: Boolean = false,
    updateVersion: String? = null,
    onOpenUpdates: () -> Unit = {},
) {
    // Keep the favorite in place while checking. A one-window answer skips the picker entirely.
    val checking = page == ControlsPage.APP_WINDOWS && trail.lastOrNull() == ControlsPage.HOME &&
        windows.app != null && !windows.loaded && windows.problem == null
    // A page that the PC no longer offers falls back to the list.
    val shown = when (page) {
        ControlsPage.POWER -> page.takeIf { connected && power.isNotEmpty() }
        ControlsPage.WINDOWS -> page.takeIf { connected }
        ControlsPage.TIMER -> page.takeIf { timerReachable && timer.actions != null }
        ControlsPage.APPS -> page.takeIf { connected && apps.allowed != null }
        ControlsPage.FAVORITES -> page.takeIf { connected && apps.allowed == true }
        ControlsPage.APP_WINDOWS -> page.takeIf { !checking && connected && windows.allowed == true && windows.app != null }
        ControlsPage.WINDOW -> page.takeIf { connected && windows.picked != null }
        ControlsPage.BROWSER -> page.takeIf { connected && browserRef != null }
        ControlsPage.HOME -> page
    } ?: ControlsPage.HOME

    // Ends with the timer it belongs to: a new revision shows the new countdown.
    var editTimer by rememberSaveable(timer.running?.id, timer.running?.revision) { mutableStateOf(false) }
    var goodNight by rememberSaveable { mutableStateOf(false) }
    var confirmGoodNight by rememberSaveable { mutableStateOf(false) }
    var destination by rememberSaveable { mutableStateOf<String?>(null) }
    fun openTimer(edit: Boolean, night: Boolean = false) {
        editTimer = edit
        goodNight = night
        onPage(ControlsPage.TIMER)
    }
    val night = ({ confirmGoodNight = true }).takeIf { TimerAction.SLEEP in timer.actions.orEmpty() }

    // A new page starts at its top, and Back finds the one before where it was scrolled to.
    val places = remember { HashMap<ControlsPage, ScrollState>() }
    places.keys.retainAll(trail.toSet() + shown)
    val scroll = places.getOrPut(shown) { ScrollState(0) }
    key(shown) { WorkPanel(modifier.testTag("controls_sheet"), scroll = scroll, onClose = onClose, header = {
        if (shown != ControlsPage.HOME || checking) {
            ActionTile("Back", Modifier.testTag("controls_back"), Glyphs.ArrowLeft, flat = true,
                click = onBack)
        }
        Text(if (shown == ControlsPage.POWER && timer.actions != null) "Power & timer" else shown.title,
            Modifier.weight(1f).semantics { heading() }, style = Title)
        Close("controls_close", onClose)
    }) {
        when (shown) {
            ControlsPage.BROWSER -> BrowserPanel(browserRef.orEmpty(), onBrowser)
            ControlsPage.HOME -> {
                // Offline it is what was known last. While the PC is being asked, nothing.
                if (timer.running != null && timer.stale != timerReachable) {
                    TimerCard(timer, timerClock, onEdit = { openTimer(true) }, onCancelTimer)
                }
                val visibleApps = if (checking) apps.copy(opening = windows.app, done = null, problem = null) else apps
                Home(connected, status, displays, power, timer, timerClock, visibleApps, onFavorite, onPage, onOpenDisplays, onDesktop, onCinema,
                    night, { openTimer(false) }, onOpenSettings, onConnect, hasUpdate, updateVersion, onOpenUpdates)
            }
            ControlsPage.APPS -> AppsPanel(apps, displays, onOpenApp, { onPage(ControlsPage.FAVORITES) }, onRefreshApps, windows, onAppWindows,
                destination) { destination = it }
            ControlsPage.FAVORITES -> OnThisPhone { FavoritesPanel(apps, onFavorites) }
            ControlsPage.POWER -> {
                if (timer.actions != null) CategoryLabel("Now")
                PowerRows(power, onPower, gap = 9.dp)
                if (timer.actions != null) {
                    Rule()
                    CategoryLabel("Later")
                    OnThisPhone { // opens the sleep timer form
                        Entry("Sleep timer", timerDetail(timer, timerClock), Glyphs.Timer, "controls_timer") { openTimer(false) }
                    }
                }
            }
            ControlsPage.TIMER -> TimerPanel(timer, timerClock, editTimer, { editTimer = it }, onSetTimer, onCancelTimer, onRefreshTimer,
                GOOD_NIGHT.takeIf { goodNight })
            ControlsPage.WINDOWS -> WindowsPanel(desk, displays, hapticsEnabled, onKey, onMoveWindow, onOpenDisplays,
                windows, onWindowView, onRefreshWindows, onWindow)
            ControlsPage.APP_WINDOWS -> AppWindows(windows, apps.apps.find { it.id == windows.app }, displays, onRefreshWindows, onWindow)
            ControlsPage.WINDOW -> windows.picked?.let {
                WindowDetails(
                    it, windows.canAct == true, displays, hapticsEnabled, onFocusWindow, onMoveListed, onManageWindow,
                    onExitFullscreen = { onKey(KeyMessage("escape")) },
                )
            }
        }
    } }
    if (confirmGoodNight && connected && TimerAction.SLEEP in timer.actions.orEmpty()) {
        val replacing = timer.running?.takeUnless { timer.stale }
        ConfirmDialog(
            question = if (replacing != null) "Replace active timer?" else "Start Good Night timer?",
            text = "${countdown(GOOD_NIGHT.second)} from confirmation · Ends around ${timeOfDayIn(GOOD_NIGHT.second)}",
            yes = if (replacing != null) "Replace" else "Start timer",
            tag = "good_night",
            danger = false,
            subject = "${GOOD_NIGHT.first.label} · ${countdown(GOOD_NIGHT.second)}",
            caution = "Save your work. Apps can block sleep. The PC timer continues if your phone disconnects.",
            extra = {
                LinkButton("Change duration or action", Modifier.fillMaxWidth().testTag("good_night_customize")) {
                    confirmGoodNight = false
                    openTimer(replacing != null, night = true)
                }
            },
            onCancel = { confirmGoodNight = false },
        ) {
            confirmGoodNight = false
            onSetTimer(GOOD_NIGHT.first, GOOD_NIGHT.second, replacing)
        }
    }
}

@Composable
private fun Home(
    connected: Boolean,
    status: String,
    displays: DisplayUiState,
    power: List<PowerAction>,
    timer: TimerUiState,
    timerClock: () -> Long,
    apps: AppsUiState,
    onOpenApp: (AppInfo) -> Unit,
    onPage: (ControlsPage) -> Unit,
    onOpenDisplays: () -> Unit,
    onDesktop: (() -> Unit)?,
    onCinema: (() -> Unit)?,
    onGoodNight: (() -> Unit)?,
    onOpenTimer: () -> Unit,
    onOpenSettings: () -> Unit,
    onConnect: () -> Unit,
    hasUpdate: Boolean = false,
    updateVersion: String? = null,
    onOpenUpdates: () -> Unit = {},
) {
    if (connected && apps.allowed == true) {
        if (apps.favorites.isNotEmpty()) FavoriteTiles(apps, onOpenApp)
        AppOutcome(apps)
    }
    // The rest only opens other panels.
    OnThisPhone {
        if (connected) {
            if (apps.allowed != null) {
                Entry("Apps", if (apps.allowed) "Approved shortcuts & favorites" else "Off on the PC",
                    Glyphs.Apps, "controls_apps") { onPage(ControlsPage.APPS) }
            }
            Grid(2, buildList {
                if (displays.hasList || displays.locked != null) add {
                    TileButton("Displays", Glyphs.Displays, it.testTag("controls_displays"), click = onOpenDisplays)
                }
                add { TileButton("Windows", Glyphs.Windows, it.testTag("controls_windows")) { onPage(ControlsPage.WINDOWS) } }
            })
            if (timer.actions != null) {
                Entry("Sleep timer", timerDetail(timer, timerClock), Glyphs.Timer, "controls_timer", click = onOpenTimer)
            } else if (power.isNotEmpty()) {
                Entry("Power", "", Glyphs.Power, "controls_power") { onPage(ControlsPage.POWER) }
            }
            val presets = buildList<@Composable (Modifier) -> Unit> {
                if (onCinema != null) add {
                    TileButton("Cinema", Glyphs.Cinema, it.testTag("controls_cinema"), detail = "Preview layout", click = onCinema)
                }
                if (onDesktop != null) add {
                    TileButton("Desktop", Glyphs.Displays, it.testTag("controls_desktop"), detail = "Preview layout", click = onDesktop)
                }
                if (onGoodNight != null) add {
                    TileButton("Good Night", Glyphs.Sleep, it.testTag("controls_good_night"), detail = "Sleep · 30 min", click = onGoodNight)
                }
            }
            if (presets.isNotEmpty()) {
                CategoryLabel("Presets")
                Grid(presets.size, presets)
            }
        } else {
            Hint("Controls for the PC return when you can control it again.", "controls_offline")
            Entry("Connect to PC", status, Glyphs.Wifi, "controls_connect", click = onConnect)
        }
        if (hasUpdate) {
            Entry(
                name = "Update available",
                detail = updateVersion?.let { "v$it · View release notes" } ?: "View release notes",
                tag = "controls_update",
                icon = { Icon(Glyphs.Download, null, Modifier.size(24.dp), AccentBlue) },
                end = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        UpdateBadgeDot()
                        Icon(Glyphs.ChevronRight, null, Modifier.size(19.dp), TextSecondary)
                    }
                },
                click = onOpenUpdates,
            )
        }
        Entry("Settings", "", Glyphs.Settings, "controls_settings", flat = true, click = onOpenSettings)
    }
}
