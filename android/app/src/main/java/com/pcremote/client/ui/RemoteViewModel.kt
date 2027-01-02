package com.pcremote.client.ui

import com.pcremote.client.BuildConfig
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.GesturePreferences
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.BrowserSettings
import com.pcremote.client.protocol.BrowserActionMessage
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.SavedPc
import com.pcremote.client.data.SettingsStore
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.data.savedPcs
import com.pcremote.client.data.without
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.PowerTransition
import com.pcremote.client.data.transport.RemoteTransport
import com.pcremote.client.data.transport.RemoteTarget
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.data.transport.isRemoteAddress
import com.pcremote.client.data.transport.remoteHostOrNull
import com.pcremote.client.data.transport.wsUrlOrNull
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.ConfigMessage
import com.pcremote.client.protocol.DisplayChangeDetail
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplayProfile
import com.pcremote.client.protocol.ConfirmDisplayChangeMessage
import com.pcremote.client.protocol.DisplayChangePendingMessage
import com.pcremote.client.protocol.DisplaySetupMessage
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.SetDisplayConfigMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusDisplayMessage
import com.pcremote.client.protocol.FocusIntent
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.GetDisplaysMessage
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MediaSessionMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.LockStateMessage
import com.pcremote.client.protocol.MediaTabsMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.PowerMessage
import com.pcremote.client.protocol.PowerResultMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.RenameDisplayMessage
import com.pcremote.client.protocol.SetAppVolumeMessage
import com.pcremote.client.protocol.SetBrightnessMessage
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.IconMessage
import com.pcremote.client.protocol.ListedWindow
import com.pcremote.client.protocol.WindowListMessage
import com.pcremote.client.protocol.WindowResultMessage
import com.pcremote.client.protocol.WindowsStateMessage
import com.pcremote.client.protocol.AppResultMessage
import com.pcremote.client.protocol.AppsStateMessage
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.TimerStateMessage
import com.pcremote.client.protocol.isAction
import com.pcremote.client.ui.connection.TAKEN_OVER
import com.pcremote.client.ui.connection.TWO_PHONES
import com.pcremote.client.ui.media.autoJumpPreview
import com.pcremote.client.ui.media.jumpRows
import com.pcremote.client.ui.controls.ControlsPage
import com.pcremote.client.ui.display.DEFAULT_SAVED
import com.pcremote.client.ui.display.DisplayPage
import com.pcremote.client.ui.display.DisplaySetupLink
import com.pcremote.client.ui.display.DisplaySetupState
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.apps.AppsLink
import com.pcremote.client.ui.apps.AppsUiState
import com.pcremote.client.ui.apps.PictureLink
import com.pcremote.client.data.update.UpdateUiState
import com.pcremote.client.ui.update.AppUpdater
import com.pcremote.client.ui.update.UpdateServices
import com.pcremote.client.ui.windows.DeskLink
import com.pcremote.client.ui.windows.DeskUiState
import com.pcremote.client.ui.windows.WindowListLink
import com.pcremote.client.ui.windows.WindowListUiState
import com.pcremote.client.ui.windows.WindowView
import com.pcremote.client.ui.timer.PcTimer
import com.pcremote.client.ui.timer.TimerLink
import com.pcremote.client.ui.timer.TimerUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The PC's media sessions for the touchpad controls and media sheet. */
data class MediaUiState(
    /** False once the PC answered that it doesn't know media control (older PcRemote). */
    val supported: Boolean = true,
    /** False when the PC can't offer it (not Windows, disabled, or nothing loaded yet). */
    val available: Boolean = false,
    val canTargetFullscreen: Boolean = false,
    val videoFullscreen: Boolean? = null,
    /** True until the first media reply arrives. */
    val loading: Boolean = true,
    val sessions: List<MediaSessionInfo> = emptyList(),
    val target: String? = null,
    /** Session the user picked by hand; null = let the PC pick the playing one. */
    val pinnedSession: String? = null,
    /** Result of the last command (ok | failed | no_session | unsupported | unavailable). */
    val lastResult: String? = null,
    val lastResultAtMs: Long = 0L,
    /** Monotonic time (ms) the sessions were received: positions advance from here. */
    val receivedAtMs: Long = 0L,
    /** The PC can list browser tabs with sound now. */
    val canListTabs: Boolean = false,
    /** The PC's last answer. Asked for when the players change and when the Jump list opens. */
    val tabs: List<BrowserTab> = emptyList(),
    val tabsLoading: Boolean = false,
    /** False when the PC couldn't check every tab, or didn't answer. */
    val tabsComplete: Boolean = true,
    /** The PC's main volume is muted; null = the PC doesn't say. */
    val systemMuted: Boolean? = null,
    /** Where a jump just went, such as "Brave, TV"; shown for a moment. */
    val jumpedTo: String? = null,
) {
    /** Sessions worth a jump; empty while the PC offers no media control. */
    val jumpSources: List<MediaSessionInfo> get() =
        if (supported && available) sessions.filter { it.isEligibleForJump } else emptyList()
    /** Jump opens a list: there is more than one place to go, or the PC couldn't check every tab. */
    val hasJumpChoice: Boolean get() = jumpSources.isNotEmpty() &&
        (jumpRows().size >= 2 || (canListTabs && !tabsComplete))
    val multipleSources: Boolean get() = sessions.count { it.isPlaying || it.status == "paused" } > 1
    val followCursor: Boolean get() = multipleSources && pinnedSession == null
    val targetSession: MediaSessionInfo? get() = sessions.firstOrNull { it.id == target }
}

/** The PC's displays (monitors, TV) for cursor jump, lock and rename. */
data class DisplayUiState(
    /** False once the PC answered that it doesn't know displays (older PcRemote). */
    val supported: Boolean = true,
    /** False when the PC can't list displays (not Windows, or the query failed). */
    val available: Boolean = false,
    val loading: Boolean = false,
    /** Left to right, as Windows arranges them. */
    val displays: List<DisplayInfo> = emptyList(),
    /** False when the PC refuses layout changes on this connection (over Tailscale). */
    val canSwitch: Boolean = true,
    /** Display the cursor is locked to (phone moves can't leave it); null = free. */
    val locked: String? = null,
    /** Result of the last display command. */
    val lastResult: String? = null,
    /** Explains [lastResult] of a display change, see [DisplayChangeDetail]. */
    val lastDetail: String? = null,
    /** The display change [lastResult] is about. */
    val lastAction: String? = null,
    /** The profile whose default primary display Keep changes, too. */
    val newDefaultFor: String? = null,
    /** A display change was sent and the PC hasn't answered yet: the action. */
    val switching: String? = null,
    /**
     * Seconds until the PC undoes a just-applied display change; null = nothing pending.
     * At 0 the time is up, and only the PC knows how it went.
     */
    val pendingRevertSeconds: Int? = null,
    /** What was tapped, Keep (true) or Revert, until the PC tells the outcome. */
    val pendingAnswer: Boolean? = null,
    /** [displays] is the new layout already, not the one before the change. */
    val pendingListed: Boolean = false,
    /** What is wrong with the PC's displays now (one of [DisplayChangeDetail.LASTING]). */
    val note: String? = null,
    /** Counts results, so the same error twice is shown twice. */
    val resultCount: Int = 0,
) {
    /** More than one display: worth a button in the top bar. */
    val hasList: Boolean get() = supported && available && displays.isNotEmpty()
    val hasChoice: Boolean get() = hasList && displays.size > 1
    val lockedDisplay: DisplayInfo? get() = displays.firstOrNull { it.id == locked }
}

/** The Power menu. What it offers comes with [ConnectionState.Connected]. */
data class PowerUiState(
    val menuOpen: Boolean = false,
    /** Restart or shut down, waiting for the user's yes. */
    val asking: PowerAction? = null,
    /** Set while the PC is locked, or going off or gone because of a power command. */
    val stage: PowerStage? = null,
    /** The PC's name, which the connection no longer knows once the PC is gone. */
    val hostname: String? = null,
) {
    fun closed(): PowerUiState = copy(menuOpen = false, asking = null)
}

/** Where Back from a top-level Controls sub-page returns (F-04). */
enum class ControlsReturnTarget { HOME, TOUCHPAD, DISPLAYS }

data class UiState(
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val currentHost: String? = null,
    val currentPort: Int = BuildConfig.DEFAULT_WS_PORT,
    /** [currentHost] is a Tailscale address, used through the VPN only. */
    val onRemote: Boolean = false,
    /** The address behind a remote [currentHost], once known. */
    val remoteIp: String? = null,
    /** The saved home network PC. */
    val localHost: String? = null,
    val localPort: Int = BuildConfig.DEFAULT_WS_PORT,
    /** The PC paired over Tailscale. */
    val remote: RemoteEndpoint? = null,
    /** Every address the phone has saved: each can be forgotten, also offline. */
    val saved: List<SavedPc> = emptyList(),
    /** Why the last Forget didn't work. */
    val forgetError: String? = null,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val isScanning: Boolean = false,
    val scanFailed: Boolean = false,
    /** The lost PC's name answered at another address: offered to the user, never used by itself. */
    val movedHost: DiscoveredHost? = null,
    val sensitivity: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    val naturalScroll: Boolean = true,
    val shortcuts: List<KeyboardShortcut> = KeyboardShortcut.defaults,
    val gestures: GesturePreferences = GesturePreferences(),
    val dragLockEnabled: Boolean = true,
    val clipboardAvailable: Boolean = false,
    val transferBusy: Boolean = false,
    val transferFeedback: String? = null,
    val hapticsEnabled: Boolean = true,
    val focusVideoForFullscreen: Boolean = false,
    val browser: BrowserSettings = BrowserSettings(),
    val browserRef: String = "",
    val lastButton: LastButton = LastButton.DOUBLE_CLICK,
    val autoEnter: Boolean = true,
    val livePreview: Boolean = true,
    /** This phone switched the Windows magnifier on. */
    val zoomed: Boolean = false,
    val isConnectionSheetOpen: Boolean = false,
    val isSettingsSheetOpen: Boolean = false,
    /** Open Settings directly on the App updates sub-page (e.g. from Controls update notice). */
    val settingsStartOnUpdates: Boolean = false,
    val update: UpdateUiState = UpdateUiState(),
    val isKeyboardSheetOpen: Boolean = false,
    val isMediaSheetOpen: Boolean = false,
    val media: MediaUiState = MediaUiState(),
    val mediaVolumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM,
    val isDisplaySheetOpen: Boolean = false,
    val isControlsSheetOpen: Boolean = false,
    val controlsPage: ControlsPage = ControlsPage.HOME,
    /** From where the pages with some of the PC's windows were opened: Back goes there, one by one. */
    val controlsTrail: List<ControlsPage> = emptyList(),
    /** Where Back from a direct-opened Controls sub-page returns (F-04). */
    val controlsReturnTo: ControlsReturnTarget = ControlsReturnTarget.HOME,
    /** Displays or Settings was opened from Controls: Back returns there. */
    val fromControls: Boolean = false,
    /** Which Controls page to restore when returning from Displays (HOME or WINDOWS). */
    val displaysReturnPage: ControlsPage = ControlsPage.HOME,
    /** True when Cinema/Desktop preset preview was opened from Controls (F-04). */
    val profilePreviewFromControls: Boolean = false,
    val displays: DisplayUiState = DisplayUiState(),
    val displaySetup: DisplaySetupState = DisplaySetupState(),
    val power: PowerUiState = PowerUiState(),
    val timer: TimerUiState = TimerUiState(),
    val apps: AppsUiState = AppsUiState(),
    val desk: DeskUiState = DeskUiState(),
    val windows: WindowListUiState = WindowListUiState(),
    /** The programs' own icons, by the key the PC gave them. */
    val pictures: Map<String, ImageBitmap> = emptyMap(),
    /** Bumped each time the PC reports a focused text field: re-shows the soft keyboard. */
    val previewEpoch: Int = 0,
    val keyboardFocusRequest: Int = 0,
    /** When the keyboard pops up by itself (Settings > Auto keyboard). */
    val keyboardPopupMode: KeyboardPopupMode = KeyboardPopupMode.SMART,
    /** The PC says a text field has keyboard focus right now. */
    val pcTextFieldFocused: Boolean = false,
    val errorMessage: String? = null,
) {
    /** Dot on the dock's Keyboard button: "you could type now" without popping the keyboard up. */
    val showKeyboardHint: Boolean
        get() = pcTextFieldFocused && !isKeyboardSheetOpen && keyboardPopupMode != KeyboardPopupMode.DISABLED
}

class RemoteViewModel(
    private val transport: RemoteTransport,
    private val settingsStore: SettingsStore,
    private val updateServices: UpdateServices?,
    private val discoverHostsFn: suspend () -> List<DiscoveredHost>,
) : ViewModel() {

    /** Monotonic clock for media positions (replaceable in tests). */
    internal var clockMs: () -> Long = ::monotonicMs

    constructor(
        transport: RemoteTransport,
        settingsStore: SettingsStore,
        discoverHostsFn: suspend () -> List<DiscoveredHost>,
    ) : this(
        transport = transport,
        settingsStore = settingsStore,
        updateServices = null,
        discoverHostsFn = discoverHostsFn,
    )

    constructor(
        transport: RemoteTransport,
        settingsStore: SettingsStore,
        discoveryClient: UdpDiscoveryClient,
        updateServices: UpdateServices? = null,
    ) : this(
        transport = transport,
        settingsStore = settingsStore,
        updateServices = updateServices,
        discoverHostsFn = { discoveryClient.discover() },
    )

    /** For the PC's timer: goes on while the phone sleeps, unlike [clockMs]. */
    internal var timerClockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()
    private val _videoFeedback = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val videoFeedback = _videoFeedback.asSharedFlow()

    private var latestSettings: AppSettings = AppSettings()
    /** The PIN for the current endpoint; never carried over to another one. */
    private var candidatePin: String? = null
    /** What the store holds; [latestSettings] is the same without the PCs in [forgotten]. */
    private var storedSettings: AppSettings = AppSettings()
    /** Addresses that must not come back from the store or from a login that is still being saved. */
    private val forgotten = mutableSetOf<Pair<String, Int>>()
    private var forgetJob: Job? = null
    /** Logins being saved, by address. */
    private val saves = mutableMapOf<Pair<String, Int>, Job>()
    /** Set while the current endpoint is a remote one: which PC has to answer there. */
    private var remoteTarget: RemoteTarget? = null
    var resetPad: ((Boolean) -> Unit)? = null
    var protectDraft = false
    private var locked = false
    private var droppedAt: Long? = null
    private val transfers = ClipboardTransfers(viewModelScope, transport) { busy, feedback ->
        _uiState.update { it.copy(transferBusy = busy, transferFeedback = feedback) }
    }

    private val timerLink = TimerLink(
        viewModelScope, { timerClockMs() }, { sendTransportMessage(it) }, { _uiState.value.timer },
        update = { timer -> _uiState.update { it.copy(timer = timer) } },
        notify = { _videoFeedback.tryEmit(it) }, begins = ::onTimerBegins, ended = ::onTimerEnded,
    )

    private val appsLink = AppsLink(
        viewModelScope, { sendTransportMessage(it) }, { _uiState.value.apps },
        update = { apps -> _uiState.update { it.copy(apps = apps) } },
        // The Controls panel shows it until the next try.
        failed = { if (!_uiState.value.isControlsSheetOpen) _videoFeedback.tryEmit(it) },
        several = { app ->
            val open = _uiState.value.isControlsSheetOpen && _uiState.value.windows.allowed == true
            if (open) openAppWindows(app)
            open
        },
        settled = { windowListLink.changed() },
    )

    private val pictureLink = PictureLink(
        { sendTransportMessage(it) }, { _uiState.value.pictures },
        update = { pictures -> _uiState.update { it.copy(pictures = pictures) } }, clock = { clockMs() },
    )

    private val deskLink = DeskLink(
        viewModelScope, { sendTransportMessage(it) }, { _uiState.value.desk },
        update = { desk -> _uiState.update { it.copy(desk = desk) } },
        notify = { _videoFeedback.tryEmit(it) }, pictures = { pictureLink.need(listOfNotNull(it)) },
    )

    private val windowListLink = WindowListLink(
        viewModelScope, { sendTransportMessage(it) }, { _uiState.value.windows },
        update = { windows -> _uiState.update { it.copy(windows = windows) } },
        pictures = pictureLink::need, listed = deskLink::refresh, notify = { _videoFeedback.tryEmit(it) },
        back = { if (_uiState.value.controlsPage == ControlsPage.WINDOW) controlsBack() },
        leave = ::leaveWindowPages, only = ::showWindow,
    )

    /** The PC's cursor while a finger is on the touchpad or the display map is open. */
    val cursor: StateFlow<CursorMessage?> get() = deskLink.cursor

    private val displaySetupLink = DisplaySetupLink(
        viewModelScope, { sendTransportMessage(it) }, { _uiState.value.displaySetup },
        update = { setup -> _uiState.update { it.copy(displaySetup = setup) } },
        notify = { _videoFeedback.tryEmit(it) },
    )

    private val appUpdater: AppUpdater? = updateServices?.let { services ->
        AppUpdater(
            scope = viewModelScope,
            services = services,
            isForeground = { foreground.value },
            currentState = { _uiState.value.update },
            updateState = { next -> _uiState.update { it.copy(update = next) } },
        )
    }

    fun dragLockChanged(active: Boolean) {
        if (locked && !active) droppedAt = clockMs()
        locked = active
    }

    fun setShortcuts(value: List<KeyboardShortcut>) {
        viewModelScope.launch { settingsStore.saveShortcuts(value) }
    }

    fun setGestures(value: GesturePreferences) {
        viewModelScope.launch { settingsStore.saveGestures(value) }
    }

    fun setDragLock(enabled: Boolean) {
        resetPad?.invoke(false)
        viewModelScope.launch { settingsStore.saveDragLock(enabled) }
    }

    fun transfer(toPc: Boolean, session: String?, clipboard: PhoneClipboard) {
        val state = _uiState.value
        if (!state.isKeyboardSheetOpen || !state.clipboardAvailable || session == null) return
        resetPad?.invoke(false)
        transfers.start(toPc, session, clipboard)
    }

    fun cancelTransfer(why: String? = null) = transfers.clear(why)

    private fun leaveContext() {
        resetPad?.invoke(false)
        cancelTransfer()
    }

    private var initialSettingsHandled = false
    private val foreground = MutableStateFlow(true)
    private var previousConnectionState: ConnectionState = ConnectionState.Disconnected
    private var discoverJob: Job? = null
    private var findMovedJob: Job? = null
    private var mediaPollJob: Job? = null
    private var tabsTimeout: Job? = null
    private var tabsRefresh: Job? = null
    private var tabsAskedAtMs: Long? = null

    /** The players the last list of tabs was asked for: another set means other tabs. */
    private var tabsAskedFor: Pair<Set<Pair<String, String>>, Boolean>? = null
    private var jumpNotice: Job? = null
    private var volumeCheck: Job? = null

    /** The app name of the jump that waits for the PC's answer. */
    private var jumpingTo: String? = null

    /** The last jump went to a browser tab: decides the wording when the PC says it failed. */
    private var tabJumpPending = false
    private var reportedDisplays: List<DisplayInfo> = emptyList()
    private var renameUnsupported = false

    /** True while the keyboard sheet is open only because the PC focused a text field. */
    private var keyboardAutoOpened = false

    /** When the user last closed the keyboard sheet (monotonic ms): no auto re-open right after. */
    private var keyboardClosedAtMs: Long? = null

    /** Media session ID to restore after Smart Keyboard auto-closed MediaSheet. */
    private var restoreMediaSessionId: String? = null

    private fun canRestoreMedia(state: UiState, sessionId: String?): Boolean {
        if (sessionId == null) return false
        if (state.connectionState !is ConnectionState.Connected) return false
        if (!state.media.supported || !state.media.available) return false
        if (state.isDisplaySheetOpen || state.isConnectionSheetOpen || state.isSettingsSheetOpen ||
            state.isControlsSheetOpen
        ) return false
        return state.media.sessions.any { it.id == sessionId && it.isEligibleForJump }
    }

    fun setBrowser(browser: BrowserSettings) {
        _uiState.update { it.copy(browser = browser, browserRef = if (browser.enabled) it.browserRef else "") }
        viewModelScope.launch { settingsStore.saveBrowser(browser) }
    }

    fun openBrowser() {
        if (_uiState.value.displays.pendingRevertSeconds != null) return
        closePanels()
        _uiState.update {
            it.copy(
                isControlsSheetOpen = true,
                controlsPage = ControlsPage.BROWSER,
                controlsTrail = emptyList(),
                controlsReturnTo = ControlsReturnTarget.TOUCHPAD,
            )
        }
    }

    fun setLastButton(button: LastButton) {
        _uiState.update { it.copy(lastButton = button) }
        viewModelScope.launch { settingsStore.saveLastButton(button) }
    }

    fun setAutoEnter(enabled: Boolean) {
        _uiState.update { it.copy(autoEnter = enabled) }
        viewModelScope.launch { settingsStore.saveAutoEnter(enabled) }
    }

    fun setLivePreview(enabled: Boolean) {
        _uiState.update { it.copy(livePreview = enabled) }
        viewModelScope.launch { settingsStore.saveLivePreview(enabled) }
    }

    fun setMediaVolumeTarget(target: MediaVolumeTarget) {
        _uiState.update { it.copy(mediaVolumeTarget = target) }
        viewModelScope.launch { settingsStore.saveMediaVolumeTarget(target) }
    }

    private var revertCountdown: Job? = null
    private var switchTimeout: Job? = null

    /** The PC went back before it saw our answer: its "nothing to confirm" is still to come. */
    private var lateAnswer = false

    /** Ends the wait for a PC that never locks, sleeps or turns off. */
    private var powerWait: Job? = null

    /** A power command that the PC hasn't answered yet. */
    private var powerAsked: PowerAction? = null

    /** True once the PC explicitly acknowledged a pending power or sleep-timer transition. */
    private var powerAcknowledged = false

    /** The PC's last word, kept while another power command is under way. */
    private var pcLocked = false

    init {
        observeSettings()
        observeConnectionState()
        observeIncomingMessages()
        viewModelScope.launch {
            _uiState.map { it.isControlsSheetOpen && it.controlsPage == ControlsPage.WINDOWS }.distinctUntilChanged()
                .collect(deskLink::shown)
        }
        viewModelScope.launch {
            // Behind the lock screen nobody looks at it: that ends the list, and unlocking asks for a new one.
            _uiState.map {
                when (it.controlsPage.takeIf { _ -> it.isControlsSheetOpen && it.power.stage == null }) {
                    ControlsPage.WINDOWS, ControlsPage.APPS -> WindowView.ALL
                    ControlsPage.APP_WINDOWS -> WindowView.APP
                    ControlsPage.WINDOW -> WindowView.ONE
                    else -> WindowView.NONE
                }
            }.distinctUntilChanged().collect(windowListLink::shown)
        }
        viewModelScope.launch {
            // Without the empty list that each session starts with: the first one asks for the windows anyway.
            _uiState.map { state -> state.displays.displays.map { it.id } }.filter { it.isNotEmpty() }.distinctUntilChanged().drop(1)
                .collect { windowListLink.displaysChanged() }
        }
        viewModelScope.launch {
            _uiState.map { it.isDisplaySheetOpen }.distinctUntilChanged().collect(deskLink::map)
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsStore.settings.collect { stored ->
                storedSettings = stored
                val settings = withoutForgotten()
                latestSettings = settings
                _uiState.update { state ->
                    state.copy(
                        sensitivity = settings.sensitivity,
                        scrollSpeed = settings.scrollSpeed,
                        naturalScroll = settings.naturalScroll,
                        hapticsEnabled = settings.hapticsEnabled,
                        keyboardPopupMode = settings.keyboardPopupMode,
                        pcTextFieldFocused = state.pcTextFieldFocused &&
                            settings.keyboardPopupMode != KeyboardPopupMode.DISABLED,
                        shortcuts = settings.shortcuts,
                        gestures = settings.gestures,
                        focusVideoForFullscreen = settings.focusVideoForFullscreen,
                        dragLockEnabled = settings.dragLockEnabled,
                        mediaVolumeTarget = settings.mediaVolumeTarget,
                        browser = settings.browser,
                        lastButton = settings.lastButton,
                        autoEnter = settings.autoEnter,
                        livePreview = settings.livePreview,
                        update = state.update.copy(autoCheckEnabled = settings.autoCheckUpdates),
                    ).withSaved(settings)
                }
                showPins()
                if (!initialSettingsHandled) {
                    // DataStore can finish its first read after onStop. Don't dial or scan off screen.
                    foreground.first { it }
                    initialSettingsHandled = true
                    appUpdater?.initialize(settings.autoCheckUpdates)
                    val remote = settings.remote
                    if (remote != null && (settings.useRemote || settings.lastHost.isNullOrBlank())) {
                        _uiState.update { it.copy(isConnectionSheetOpen = false) }
                        connectToHost(remote.host, remote.port)
                    } else if (!settings.lastHost.isNullOrBlank()) {
                        _uiState.update { it.copy(isConnectionSheetOpen = false) }
                        connectToHost(settings.lastHost, settings.lastPort)
                    } else {
                        _uiState.update { it.copy(isConnectionSheetOpen = true, isSettingsSheetOpen = false) }
                        discoverHosts()
                    }
                } else {
                    appUpdater?.onSettingsChanged(settings.autoCheckUpdates)
                }
            }
        }
    }

    private fun withoutForgotten(): AppSettings =
        forgotten.fold(storedSettings) { left, (host, port) -> left.without(host, port) }

    private fun UiState.withSaved(settings: AppSettings) = copy(
        localHost = settings.lastHost?.takeUnless { it.isBlank() || isRemoteAddress(it) },
        localPort = settings.lastPort,
        remote = settings.remote,
        saved = settings.savedPcs(),
    )

    private fun showSaved() {
        latestSettings = withoutForgotten()
        _uiState.update { it.withSaved(latestSettings) }
        showPins()
    }

    /** Keeps a login: [write] waits for a Forget that is under way and ends with a new one. */
    private fun saveLogin(host: String, port: Int, write: suspend () -> Unit) {
        val address = host to port
        val before = forgetJob
        saves[address] = viewModelScope.launch {
            before?.join()
            forgotten -= address
            write()
        }
    }

    private fun observeConnectionState() {
        viewModelScope.launch {
            transport.connectionState.collect { newState ->
                if (newState != transport.connectionState.value) return@collect
                val old = previousConnectionState as? ConnectionState.Connected
                val connected = newState as? ConnectionState.Connected
                val changed = old?.sessionId != connected?.sessionId
                val lostTurn = !changed && old?.turns?.lost != connected?.turns?.lost
                if (changed) {
                    leaveContext()
                    locked = false
                    droppedAt = null
                    keyboardAutoOpened = false
                    keyboardClosedAtMs = null
                    restoreMediaSessionId = null
                    mediaPollJob?.cancel()
                    mediaPollJob = null
                    listOf(tabsTimeout, tabsRefresh, jumpNotice, volumeCheck).forEach { it?.cancel() }
                    tabsAskedFor = null
                    tabsAskedAtMs = null
                    tabJumpPending = false
                    jumpingTo = null
                    _uiState.update {
                        it.copy(
                            zoomed = false,
                            pcTextFieldFocused = false,
                            clipboardAvailable = connected?.clipboardText == true,
                            browserRef = "",
                            media = MediaUiState(pinnedSession = it.media.pinnedSession),
                            displays = it.displays.copy(locked = null, displays = reportedDisplays,
                                switching = null).withoutTrial(),
                        )
                    }
                    // The PC reverts by itself when the session ends.
                    revertCountdown?.cancel()
                    switchTimeout?.cancel()
                    lateAnswer = false
                    powerWait?.cancel()
                    val wasPowerAcknowledged = powerAcknowledged
                    val hadUnackedPower = powerAsked != null && !wasPowerAcknowledged
                    powerAsked = null
                    powerAcknowledged = false
                    pcLocked = false
                    _uiState.update {
                        val nextStage = when {
                            connected != null -> null
                            newState is ConnectionState.PowerOffline -> newState.transition.stage
                            newState is ConnectionState.RestartWaiting -> PowerStage.RESTARTING
                            hadUnackedPower -> null
                            else -> it.power.stage?.afterConnectionLost()
                        }
                        val hostLabel = old?.hostname ?: it.power.hostname ?: it.hostname
                        it.copy(power = PowerUiState(stage = nextStage, hostname = hostLabel.takeIf { nextStage != null }))
                    }
                }
                if (newState is ConnectionState.PinRequired) {
                    candidatePin = null
                    // The PC the user is about to enter the PIN for.
                    remoteTarget = remoteTarget?.let { it.copy(newState.remoteIp ?: it.ip, newState.hostname ?: it.hostname) }
                }
                if (connected != null) remoteTarget = remoteTarget?.copy(ip = connected.remoteIp, hostname = connected.hostname)
                previousConnectionState = newState

                _uiState.update { state ->
                    when (newState) {
                        is ConnectionState.PinRequired -> state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = true,
                            isSettingsSheetOpen = false,
                            errorMessage = newState.errorMessage,
                            remoteIp = newState.remoteIp,
                            power = PowerUiState(),
                        )

                        is ConnectionState.RouteFailed -> state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = true,
                            isSettingsSheetOpen = false,
                            errorMessage = newState.problem.help,
                            pcTextFieldFocused = false,
                            displays = state.displays.copy(locked = null, displays = reportedDisplays),
                            power = PowerUiState(),
                        )

                        // The saved PIN stays until the user agrees to go on without it.
                        is ConnectionState.NoPinConfirmation -> state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = true,
                            isSettingsSheetOpen = false,
                            errorMessage = null,
                            power = PowerUiState(),
                        )

                        is ConnectionState.Connected -> if (!changed) state.copy(connectionState = newState) else state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = false,
                            errorMessage = null,
                            movedHost = null,
                            remoteIp = newState.remoteIp,
                        )

                        // Stays where the user is: the pad and the sheet both offer the way on.
                        is ConnectionState.Unreachable -> state.copy(
                            connectionState = newState,
                            errorMessage = if (state.power.stage == PowerStage.RESTARTING) null else UNREACHABLE,
                            pcTextFieldFocused = false,
                            displays = state.displays.copy(locked = null, displays = reportedDisplays),
                        )

                        is ConnectionState.PowerOffline -> state.copy(
                            connectionState = newState,
                            errorMessage = null,
                            pcTextFieldFocused = false,
                            displays = state.displays.copy(locked = null, displays = reportedDisplays),
                            power = PowerUiState(
                                stage = newState.transition.stage,
                                hostname = state.power.hostname ?: state.hostname,
                            ),
                        )

                        is ConnectionState.RestartWaiting -> state.copy(
                            connectionState = newState,
                            errorMessage = null,
                            pcTextFieldFocused = false,
                            displays = state.displays.copy(locked = null, displays = reportedDisplays),
                            power = PowerUiState(
                                stage = PowerStage.RESTARTING,
                                hostname = state.power.hostname ?: state.hostname,
                            ),
                        )

                        is ConnectionState.ReplacedElsewhere,
                        is ConnectionState.TwoPhones,
                        -> state.copy(
                            connectionState = newState,
                            errorMessage = if (newState == ConnectionState.TwoPhones) TWO_PHONES else TAKEN_OVER,
                            power = PowerUiState(),
                        )

                        is ConnectionState.Connecting,
                        is ConnectionState.Authenticating,
                        -> state.copy(
                            connectionState = newState,
                            errorMessage = null,
                        )

                        is ConnectionState.Disconnected,
                        is ConnectionState.Reconnecting,
                        -> state.copy(
                            connectionState = newState,
                            pcTextFieldFocused = false,
                            // The PC drops the cursor lock when the session ends.
                            displays = state.displays.copy(locked = null, displays = reportedDisplays),
                        )
                    }
                }

                if (newState is ConnectionState.Connected && changed) {
                    if (!newState.pinAuthenticated) candidatePin = null
                    val target = _uiState.value
                    val verified = candidatePin
                    val ip = newState.remoteIp
                    if (remoteTarget == null) target.currentHost?.let { host ->
                        saveLogin(host, target.currentPort) {
                            settingsStore.saveLastHost(host, target.currentPort, verified, newState.hostname)
                        }
                    } else if (target.currentHost != null && verified != null && ip != null) {
                        val endpoint = RemoteEndpoint(target.currentHost, target.currentPort, verified, ip, newState.hostname)
                        saveLogin(endpoint.host, endpoint.port) { settingsStore.saveRemote(endpoint) }
                    }
                    sendTransportMessage(currentConfig())
                    // Ask for the PC's displays once: the top bar shows a Displays button for 2+.
                    reportedDisplays = emptyList()
                    renameUnsupported = false
                    _uiState.update { it.copy(displays = DisplayUiState(loading = true)) }
                    sendTransportMessage(GetDisplaysMessage)
                }
                if (changed) {
                    timerLink.sessionChanged(connected)
                    pictureLink.sessionChanged()
                    appsLink.sessionChanged(connected)
                    deskLink.sessionChanged(connected)
                    windowListLink.sessionChanged(connected)
                    displaySetupLink.sessionChanged(connected, _uiState.value.isDisplaySheetOpen)
                    showPins()
                }
                if (lostTurn) onTurnLost()
                updateMediaPolling()
                if (newState == ConnectionState.Unreachable) findMovedPc()
            }
        }
    }

    /**
     * The other phone took control. What this one had begun is over and is not sent again: the PC dropped whatever it
     * hasn't answered by now. Then the PC is asked what is true, because this phone may show what it hoped for.
     */
    private fun onTurnLost() {
        resetPad?.invoke(false)
        cancelTransfer(NOT_DONE.takeIf { transfers.busy })
        droppedAt = null
        val inControls = listOf(appsLink.giveUp(), timerLink.giveUp(), deskLink.giveUp(),
            windowListLink.pick.giveUp()).any { it }
        val gaveUp = displaySetupLink.giveUp() || _uiState.value.displays.switching != null || powerAsked != null ||
            inControls && !_uiState.value.isControlsSheetOpen // there it says so by itself
        switchTimeout?.cancel()
        jumpingTo = null
        tabJumpPending = false
        if (powerAsked != null) endPower(null)
        _uiState.update { it.copy(pcTextFieldFocused = false, displays = it.displays.copy(switching = null)) }
        if (gaveUp) _videoFeedback.tryEmit(NOT_DONE)
        sendTransportMessage(GetDisplaysMessage)
        mediaPollJob?.cancel()
    }

    /**
     * The router may have given the PC a new address: look for its name once, when all attempts have failed.
     * A name is easy to fake, so the user decides, and the saved PIN never goes to the new address.
     */
    private fun findMovedPc() {
        if (remoteTarget != null) return
        val host = _uiState.value.currentHost
        val port = _uiState.value.currentPort
        val name = latestSettings.lastHostname
        if (name.isNullOrBlank() || latestSettings.lastHost != host || latestSettings.lastPort != port) return
        findMovedJob?.cancel()
        findMovedJob = viewModelScope.launch {
            val hosts = try {
                homePcs()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return@launch
            }
            val found = hosts.filter { it.hostname == name }.distinctBy { it.host to it.port }.singleOrNull() ?: return@launch
            if (found.host == host && found.port == port) return@launch
            _uiState.update {
                if (it.connectionState != ConnectionState.Unreachable || it.currentHost != host || it.currentPort != port) return@update it
                it.copy(movedHost = found, discoveredHosts = hosts)
            }
        }
    }

    private fun observeIncomingMessages() {
        viewModelScope.launch {
            transport.incomingMessages.collect { msg ->
                if (msg is ClipboardResultMessage) {
                    if (transfers.finish(msg) && msg.result == "disabled") {
                        _uiState.update { it.copy(clipboardAvailable = false) }
                    }
                    return@collect
                }
                if (msg is ErrorMessage && msg.code == "UNKNOWN_TYPE" &&
                    (msg.message.contains("clipboard_") || (transfers.busy && !msg.message.contains("display") &&
                        !msg.message.contains("media_session")))
                ) {
                    transfers.clear("Update PC and reconnect")
                    _uiState.update { it.copy(clipboardAvailable = false) }
                    return@collect
                }
                if (msg is ErrorMessage && isMediaUnsupportedError(msg)) {
                    // Older PcRemote on the PC: show "update" in the media sheet, not a banner.
                    _uiState.update { it.copy(media = it.media.copy(supported = false, loading = false)) }
                    updateMediaPolling()
                } else if (msg is ErrorMessage && isDisplaysUnsupportedError(msg)) {
                    // Older PcRemote: no Displays button, "update" hint in the sheet, no banner.
                    _uiState.update {
                        it.copy(displays = it.displays.copy(supported = false, loading = false, locked = null))
                    }
                } else if (msg is ErrorMessage && msg.code == "UNKNOWN_TYPE" && msg.message.contains("rename_display")) {
                    renameUnsupported = true
                    reportedDisplays = reportedDisplays.map { it.copy(canRename = false) }
                    _uiState.update { it.copy(displays = it.displays.copy(displays = reportedDisplays)) }
                } else if (msg is ErrorMessage && msg.code == "BROWSER_UNAVAILABLE") {
                    _uiState.update { it.copy(browserRef = "") }
                    _videoFeedback.tryEmit(msg.message)
                } else if (msg is ErrorMessage && msg.code != "AUTH_FAILED") {
                    _uiState.update { it.copy(errorMessage = msg.message) }
                }
                if (msg is FocusMessage) {
                    onRemoteTextFocus(msg)
                }
                if (msg is MediaStateMessage) {
                    onMediaState(msg)
                }
                if (msg is MediaTabsMessage) {
                    onMediaTabs(msg)
                }
                if (msg is DisplaysMessage) {
                    onDisplays(msg)
                }
                if (msg is DisplaySetupMessage) {
                    displaySetupLink.onSetup(msg)
                }
                if (msg is DisplayChangePendingMessage) {
                    onDisplayChangePending(msg)
                }
                if (msg is PowerResultMessage) {
                    onPowerResult(msg)
                }
                if (msg is LockStateMessage) {
                    onLockState(msg.locked)
                }
                if (msg is TimerStateMessage) {
                    timerLink.onState(msg)
                }
                if (msg is AppsStateMessage) {
                    appsLink.onState(msg)
                    windowListLink.approved(_uiState.value.apps.apps.map { it.id })
                    pictureLink.need(_uiState.value.apps.apps.mapNotNull { it.iconKey })
                }
                if (msg is IconMessage) {
                    pictureLink.onIcon(msg)
                }
                if (msg is CursorMessage) {
                    deskLink.onCursor(msg)
                }
                if (msg is WindowsStateMessage) {
                    deskLink.onState(msg)
                }
                if (msg is WindowListMessage) {
                    windowListLink.onList(msg)
                }
                if (msg is WindowResultMessage) {
                    windowListLink.pick.onResult(msg)
                }
                if (msg is AppResultMessage) {
                    appsLink.onResult(msg)
                }
            }
        }
    }

    /**
     * The PC says a text field gained (true) or lost (false) focus.
     *
     * The sheet opens by itself only in [KeyboardPopupMode.SMART] and only for intent
     * "open" (the user clicked into the field, or sent Ctrl+T / Ctrl+L), and not within
     * [KEYBOARD_REOPEN_COOLDOWN_MS] after the user closed it. Everything else just lights
     * the dot on the Keyboard button. "false" closes the sheet only if it opened by itself,
     * so a sheet the user opened by hand is never yanked away.
     */
    private fun onRemoteTextFocus(msg: FocusMessage) {
        val state = _uiState.value
        if (state.keyboardPopupMode == KeyboardPopupMode.DISABLED) return
        if (!msg.textInput) {
            _uiState.update { it.copy(pcTextFieldFocused = false) }
            if (keyboardAutoOpened && !protectDraft) {
                leaveContext()
                val restoreId = restoreMediaSessionId
                keyboardAutoOpened = false
                restoreMediaSessionId = null
                val restoreMedia = canRestoreMedia(state, restoreId)
                _uiState.update {
                    it.copy(
                        isKeyboardSheetOpen = false,
                        isMediaSheetOpen = restoreMedia,
                    )
                }
            }
            return
        }
        _uiState.update { it.copy(pcTextFieldFocused = true, previewEpoch = it.previewEpoch + 1) }
        if (state.keyboardPopupMode != KeyboardPopupMode.SMART || msg.intent != FocusIntent.OPEN) return
        if (state.connectionState !is ConnectionState.Connected || turns.busy ||
            state.isConnectionSheetOpen || state.isSettingsSheetOpen ||
            state.isDisplaySheetOpen || state.isControlsSheetOpen || state.power != PowerUiState()
        ) {
            return
        }
        if (locked || droppedAt?.let { clockMs() - it < KEYBOARD_REOPEN_COOLDOWN_MS } == true) return
        if (!state.isKeyboardSheetOpen) {
            val closedAt = keyboardClosedAtMs
            if (closedAt != null && clockMs() - closedAt < KEYBOARD_REOPEN_COOLDOWN_MS) return
            leaveContext()
            keyboardAutoOpened = true
            if (state.isMediaSheetOpen) {
                val target = state.media.targetSession
                restoreMediaSessionId = target?.id?.takeIf {
                    state.media.supported && state.media.available && target.isEligibleForJump
                }
            }
        }
        _uiState.update {
            it.copy(
                isKeyboardSheetOpen = true,
                isMediaSheetOpen = false,
                keyboardFocusRequest = it.keyboardFocusRequest + 1,
            )
        }
    }

    private fun noteKeyboardClosedByUser(wasOpen: Boolean, nowOpen: Boolean) {
        if (wasOpen && !nowOpen) {
            protectDraft = false
            keyboardClosedAtMs = clockMs()
        }
    }

    fun onAppBackground() {
        foreground.value = false
        leaveContext()
        windowListLink.background(true)
        transport.pause()
    }

    /** Goes on with the attempts that were left. A PC that was given up stays so. */
    fun onAppForeground() {
        transport.resume()
        foreground.value = true
        windowListLink.background(false)
        appUpdater?.onForeground()
    }

    override fun onCleared() {
        // The socket and its timers run outside viewModelScope.
        transport.disconnect()
        appUpdater?.clear()
    }

    /** Wi-Fi is back: don't sit out the rest of the reconnect wait. */
    fun onNetworkAvailable() = transport.retryNow()

    /** The VPN came up or changed. */
    fun onVpnAvailable() = transport.retryRemote()

    fun acceptNoPin() = transport.acceptNoPin()

    private suspend fun homePcs() = discoverHostsFn().filterNot { isRemoteAddress(it.host) }

    fun discoverHosts() {
        discoverJob?.cancel()
        _uiState.update { it.copy(isScanning = true, scanFailed = false) }
        discoverJob = viewModelScope.launch {
            try {
                val hosts = homePcs()
                _uiState.update { it.copy(discoveredHosts = hosts, isScanning = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                _uiState.update { it.copy(isScanning = false, scanFailed = true) }
            }
        }
    }

    /** [host] decides the route: Tailscale addresses go through the VPN only, all others through the home network. */
    fun connectToHost(
        host: String,
        port: Int = BuildConfig.DEFAULT_WS_PORT,
        pin: String? = null,
    ) {
        val remote = isRemoteAddress(host)
        val trimmedHost = if (remote) remoteHostOrNull(host).orEmpty() else host.trim()
        if (remote && trimmedHost.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter the PC's 100.x.y.z address or its full name ending in .ts.net") }
            return
        }
        if (port !in 1..65535 || wsUrlOrNull(trimmedHost, port) == null) {
            _uiState.update { it.copy(errorMessage = "Enter a valid host and port (1-65535)") }
            return
        }

        val explicitPin = pin?.trim()?.takeIf { it.isNotEmpty() }
        leaveContext()
        val previous = _uiState.value
        val switching = previous.currentHost != trimmedHost || previous.currentPort != port
        val paired = latestSettings.remote?.takeIf { remote && it.host == trimmedHost && it.port == port }
        remoteTarget = if (remote) RemoteTarget(paired?.ip, paired?.hostname) else null
        candidatePin = explicitPin ?: if (remote) paired?.pin else latestSettings.savedPin?.takeIf {
            latestSettings.lastHost?.trim() == trimmedHost && latestSettings.lastPort == port
        }
        if (switching) {
            protectDraft = false
            restoreMediaSessionId = null
            reportedDisplays = emptyList()
            _uiState.update { it.withoutPc() }
        }
        findMovedJob?.cancel()

        _uiState.update {
            it.copy(
                currentHost = trimmedHost,
                currentPort = port,
                onRemote = remote,
                remoteIp = paired?.ip,
                errorMessage = null,
                forgetError = null,
                movedHost = null,
            )
        }

        transport.connect(trimmedHost, port, candidatePin, remoteTarget)
    }

    /** Switches between the saved home network PC and the one paired over Tailscale. */
    fun selectRoute(remote: Boolean) {
        val state = _uiState.value
        if (state.onRemote == remote && state.currentHost != null) return
        if (remote) state.remote?.let { connectToHost(it.host, it.port) }
        else state.localHost?.let { connectToHost(it, state.localPort) }
    }

    /**
     * Forgets the PC saved at exactly this address, with its PIN, also offline. A connection to it ends first,
     * and nothing else is dialed instead. The PC itself is not told: its settings and timer go on.
     */
    fun forgetPc(host: String, port: Int) {
        val pc = _uiState.value.saved.find { it.isAt(host, port) } ?: return
        if (pc.isAt(_uiState.value.currentHost, _uiState.value.currentPort)) leavePc()
        val address = pc.host to pc.port
        forgotten += address
        val saving = saves.remove(address)
        _uiState.update { it.copy(forgetError = null) }
        showSaved()
        if (_uiState.value.currentHost == null) offerSaved()
        val before = forgetJob
        forgetJob = viewModelScope.launch {
            before?.join()
            saving?.cancelAndJoin()
            try {
                settingsStore.forget(pc.host, pc.port)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                forgotten -= address
                showSaved()
                _uiState.update {
                    it.copy(forgetError = "Couldn’t forget ${pc.name} (${pc.address}). It is still saved. Try again.")
                }
            }
        }
    }

    /** Ends the connection to the current PC for good, and drops what is known about it. */
    private fun leavePc() {
        findMovedJob?.cancel()
        leaveContext()
        transport.forget()
        candidatePin = null
        remoteTarget = null
        protectDraft = false
        restoreMediaSessionId = null
        reportedDisplays = emptyList()
        _uiState.update {
            it.withoutPc().copy(currentHost = null, currentPort = BuildConfig.DEFAULT_WS_PORT, onRemote = false,
                remoteIp = null, errorMessage = null, movedHost = null)
        }
    }

    /** Shows the other saved PC, if there is one. Only the user connects to it. */
    private fun offerSaved() {
        val pc = _uiState.value.saved.firstOrNull() ?: return
        val paired = latestSettings.remote?.takeIf { pc.isAt(it.host, it.port) }
        candidatePin = if (pc.remote) paired?.pin else latestSettings.savedPin
        remoteTarget = if (pc.remote) RemoteTarget(paired?.ip, paired?.hostname) else null
        _uiState.update {
            it.copy(currentHost = pc.host, currentPort = pc.port, onRemote = pc.remote, remoteIp = paired?.ip)
        }
    }

    /** Another PC is chosen: nothing of the last one stays on screen. */
    private fun UiState.withoutPc() = copy(browserRef = "", media = MediaUiState(), displays = DisplayUiState(),
        displaySetup = DisplaySetupState(), power = PowerUiState(), timer = TimerUiState(), apps = AppsUiState(),
        isKeyboardSheetOpen = false, isMediaSheetOpen = false, isDisplaySheetOpen = false, isControlsSheetOpen = false,
        controlsReturnTo = ControlsReturnTarget.HOME, fromControls = false, displaysReturnPage = ControlsPage.HOME,
        profilePreviewFromControls = false, clipboardAvailable = false)

    fun submitPin(pin: String) {
        val cleanPin = pin.trim()
        if (cleanPin.length != 4 || cleanPin.any { it !in '0'..'9' }) {
            _uiState.update { it.copy(errorMessage = "Enter the 4-digit PIN") }
            return
        }
        _uiState.update { it.copy(errorMessage = null) }
        if (transport.connectionState.value !is ConnectionState.PinRequired) return
        candidatePin = cleanPin
        transport.submitPin(cleanPin)
    }

    /** The PC may still hold a button for this phone. It doesn't if the other one was in control since. */
    fun releaseFailed(session: String?, lost: Int = turns.lost) {
        if (session != null && !turns.busy && lost == turns.lost) transport.disconnect(session)
    }

    /** Disconnect, and Cancel on the way to a PC. The pairing stays. */
    fun disconnect() {
        leaveContext()
        findMovedJob?.cancel()
        _uiState.update {
            // Cancelled: the PC is still asleep, restarting, or off.
            it.copy(movedHost = null, power = if (it.connectionState.isTrying) it.power else PowerUiState())
        }
        transport.disconnect()
    }

    /** The user's own wish: a new cycle, and the usual connection status counts again. */
    fun reconnect() {
        if (transport.connectionState.value.isTrying) return // a second tap: it is on its way
        findMovedJob?.cancel()
        _uiState.update { it.copy(movedHost = null, power = PowerUiState()) }
        leaveContext()
        val host = _uiState.value.currentHost
        val port = _uiState.value.currentPort
        if (!host.isNullOrBlank()) {
            transport.connect(host, port, candidatePin, remoteTarget)
        } else {
            openConnectionSheet()
        }
    }

    fun openConnectionSheet() {
        leaveContext()
        _uiState.update {
            it.copy(isConnectionSheetOpen = true, isSettingsSheetOpen = false, isControlsSheetOpen = false,
                fromControls = false, power = it.power.closed(), forgetError = null)
        }
        discoverHosts()
    }

    fun dismissConnectionSheet() {
        _uiState.update { it.copy(isConnectionSheetOpen = false) }
    }

    fun openSettingsSheet(startOnUpdates: Boolean = false) {
        if (_uiState.value.displays.pendingRevertSeconds != null) return // it would cover Keep / Revert
        leaveContext()
        _uiState.update {
            it.copy(
                isSettingsSheetOpen = true,
                settingsStartOnUpdates = startOnUpdates,
                isConnectionSheetOpen = false,
                isControlsSheetOpen = false,
                fromControls = false,
                power = it.power.closed(),
            )
        }
    }

    fun dismissSettingsSheet() {
        _uiState.update {
            it.copy(isSettingsSheetOpen = false, settingsStartOnUpdates = false, fromControls = false)
        }
    }

    // -- in-app updates ------------------------------------------------------------------

    fun setAutoCheckUpdates(enabled: Boolean) {
        _uiState.update { it.copy(update = it.update.copy(autoCheckEnabled = enabled)) }
        appUpdater?.onSettingsChanged(enabled)
        viewModelScope.launch { settingsStore.saveAutoCheckUpdates(enabled) }
    }

    fun checkForUpdates() {
        appUpdater?.checkForUpdates(manual = true)
    }

    fun downloadUpdate() {
        appUpdater?.downloadUpdate()
    }

    fun cancelUpdateOperation() {
        appUpdater?.cancelOperation()
    }

    fun installUpdate() {
        appUpdater?.installVerifiedUpdate()
    }

    fun openInstallPermissionSettings() {
        appUpdater?.openInstallPermissionSettings()
    }

    fun openUpdateReleasePage() {
        appUpdater?.openReleasePage()
    }

    fun dismissUpdateNotice() {
        appUpdater?.dismissUpdateNotice()
    }

    fun deleteDownloadedUpdate() {
        appUpdater?.deleteDownloadedUpdate()
    }

    // -- controls: one place for displays, windows, power and settings -------------------

    fun toggleControls() {
        if (_uiState.value.isControlsSheetOpen) closeControls() else openControls()
    }

    /** Opens the list, also as the way back from a panel that was opened from it. */
    fun openControls() {
        // Keep / Revert must stay reachable until the PC has answered.
        if (_uiState.value.displays.pendingRevertSeconds != null) return
        closePanels()
        _uiState.update {
            it.copy(isControlsSheetOpen = true, controlsPage = ControlsPage.HOME, controlsTrail = emptyList(),
                controlsReturnTo = ControlsReturnTarget.HOME, isSettingsSheetOpen = false,
                isConnectionSheetOpen = false, power = it.power.closed())
        }
        appsLink.shown() // the favorites are on the first page
        // Whether there is a Cinema profile to offer. Once is enough: the Displays panel asks again.
        if (!_uiState.value.displaySetup.ready && !_uiState.value.displaySetup.loading) displaySetupLink.refresh()
    }

    fun closeControls() {
        leaveContext()
        _uiState.update {
            it.copy(isControlsSheetOpen = false, controlsReturnTo = ControlsReturnTarget.HOME,
                fromControls = false, profilePreviewFromControls = false)
        }
    }

    fun showControlsPage(page: ControlsPage) {
        leaveContext()
        _uiState.update {
            it.copy(
                controlsPage = page,
                controlsTrail = emptyList(),
                controlsReturnTo = if (page == ControlsPage.HOME) ControlsReturnTarget.HOME else it.controlsReturnTo,
            )
        }
        if (page == ControlsPage.TIMER) timerLink.opened()
        if (page == ControlsPage.APPS) appsLink.shown()
    }

    /** One page up; from the first one out of the panel or back to the originating panel (F-04). */
    fun controlsBack() {
        val state = _uiState.value
        when {
            state.controlsPage == ControlsPage.HOME -> closeControls()
            state.controlsPage == ControlsPage.FAVORITES -> showControlsPage(ControlsPage.APPS)
            state.controlsTrail.isNotEmpty() -> {
                leaveContext()
                _uiState.update { it.copy(controlsPage = state.controlsTrail.last(), controlsTrail = state.controlsTrail.dropLast(1)) }
            }
            state.controlsReturnTo == ControlsReturnTarget.TOUCHPAD -> closeControls()
            state.controlsReturnTo == ControlsReturnTarget.DISPLAYS -> setDisplaySheetOpen(true)
            else -> showControlsPage(ControlsPage.HOME)
        }
    }

    /** To a page that can be opened from several others. */
    private fun openFromHere(page: ControlsPage) {
        leaveContext()
        _uiState.update { it.copy(controlsPage = page, controlsTrail = it.controlsTrail + it.controlsPage) }
    }

    // -- approved apps -------------------------------------------------------------------

    /**
     * [display]: where its window should go; null leaves it where it is. Without [start] it only comes forward: that is
     * for an app that was shown as running, and may have been closed since.
     */
    fun openApp(app: AppInfo, display: String? = null, start: Boolean = true) {
        resetPad?.invoke(false) // a drag must not go on in the window that comes forward
        appsLink.open(app, _uiState.value.displays.displays.find { it.id == display }, start)
    }

    /** Check current windows even if Apps last saw it closed. Never restart a green-dot favorite. */
    fun openFavorite(app: AppInfo) {
        val state = _uiState.value
        if (!state.isControlsSheetOpen || state.controlsPage != ControlsPage.HOME ||
            state.power.stage != null || !state.apps.canOpen || app !in state.apps.favorites || turns.busy) return
        if (!app.canSwitch || state.onRemote || state.windows.allowed != true || state.windows.canAct != true) {
            openApp(app, start = app.running != true)
            return
        }
        val lost = turns.lost
        windowListLink.choose(app.id) {
            val now = _uiState.value
            val current = now.apps.favorites.find { it.id == app.id && it.canSwitch }
            if (now.isControlsSheetOpen && now.controlsPage == ControlsPage.APP_WINDOWS &&
                now.windows.app == app.id && now.power.stage == null && !turns.busy && turns.lost == lost &&
                current != null) {
                controlsBack()
                if (app.running == true || current.running == true) {
                    appsLink.refresh()
                    _videoFeedback.tryEmit("Window gone. Tap again to launch.")
                } else openApp(current)
            }
        }
        openFromHere(ControlsPage.APP_WINDOWS)
    }

    fun refreshApps() {
        appsLink.shown()
        windowListLink.changed()
    }

    /** [ids]: the favorites that are visible now, in their new order. */
    fun setFavorites(ids: List<String>) {
        val pc = pcName ?: return
        if (!_uiState.value.apps.loaded) return // without the list, a hidden one would look removed
        val pins = _uiState.value.apps.pinsWith(ids)
        _uiState.update { it.copy(apps = it.apps.copy(pins = pins)) }
        viewModelScope.launch { settingsStore.saveFavorites(pc, pins) }
    }

    /** Favorites belong to a PC, whichever way it is reached. */
    private val pcName: String?
        get() = (_uiState.value.connectionState as? ConnectionState.Connected)?.let { it.hostname ?: _uiState.value.currentHost }

    private fun showPins() {
        val pins = pcName?.let { latestSettings.favorites[it] }.orEmpty()
        _uiState.update { it.copy(apps = it.apps.copy(pins = pins)) }
    }

    // -- windows -------------------------------------------------------------------------

    /** A shortcut for the window in front, such as Previous app. */
    fun windowKey(message: KeyMessage, session: String?): Boolean {
        resetPad?.invoke(true)
        return sendTransportMessage(message, session).also { if (it) deskLink.changed() }
    }

    fun moveWindow(to: DisplayInfo, from: DisplayInfo?) {
        resetPad?.invoke(false)
        deskLink.move(to, from)
    }

    fun showWindowsByDisplay(byDisplay: Boolean) = windowListLink.choose(byDisplay)

    fun refreshWindows() = windowListLink.refresh()

    /** One listed window, from whichever page shows it. */
    fun openWindow(window: ListedWindow) {
        openFromHere(ControlsPage.WINDOW)
        windowListLink.open(window)
    }

    /** The app's windows, or its only one. */
    fun openAppWindows(app: AppInfo) {
        val only = windowListLink.choose(app.id)
        if (only != null) openWindow(only) else openFromHere(ControlsPage.APP_WINDOWS)
    }

    /** Instead of a list with nothing to choose: Back skips it, too. */
    private fun showWindow(window: ListedWindow) {
        _uiState.update { it.copy(controlsPage = ControlsPage.WINDOW) }
        windowListLink.open(window)
    }

    private fun leaveWindowPages() {
        val inside = setOf(ControlsPage.WINDOW, ControlsPage.APP_WINDOWS)
        _uiState.update {
            if (it.controlsPage !in inside) it
            else it.copy(controlsPage = it.controlsTrail.lastOrNull { page -> page !in inside } ?: ControlsPage.HOME, controlsTrail = emptyList())
        }
    }

    fun bringWindowForward() {
        resetPad?.invoke(false)
        windowListLink.pick.bringForward()
    }

    fun moveListedWindow(to: DisplayInfo) {
        resetPad?.invoke(false)
        windowListLink.pick.move(to.id, to.label)
    }

    fun manageWindow(ref: String, action: String) {
        resetPad?.invoke(false)
        windowListLink.pick.manage(ref, action)
    }

    /** A finger is on the touchpad, or the last one has just left it. */
    fun padTouched(active: Boolean) = deskLink.touching(active)

    // -- sleep timer ---------------------------------------------------------------------

    /** From the Power menu (F-04: Back returns straight to Touchpad). */
    fun openTimer() {
        openControls()
        if (_uiState.value.isControlsSheetOpen) {
            showControlsPage(ControlsPage.TIMER)
            _uiState.update { it.copy(controlsReturnTo = ControlsReturnTarget.TOUCHPAD) }
        }
    }

    fun refreshTimer() = timerLink.opened()

    fun setTimer(action: TimerAction, seconds: Int, replaces: PcTimer?) = timerLink.set(action, seconds, replaces)

    fun cancelTimer(timer: PcTimer) = timerLink.cancel(timer)

    private fun onTimerBegins(action: TimerAction?) {
        val stage = when (action) {
            TimerAction.SLEEP -> PowerStage.GOING_TO_SLEEP
            TimerAction.SHUTDOWN -> PowerStage.SHUTTING_DOWN
            TimerAction.HIBERNATE -> PowerStage.HIBERNATING
            null -> return
        }
        closePanels()
        powerAcknowledged = true
        _uiState.update { it.copy(power = PowerUiState(stage = stage, hostname = it.hostname)) }
        waitForPower(POWER_WAIT_MS) {
            if (action == TimerAction.SHUTDOWN) STILL_ON else "The PC didn’t go to sleep."
        }
    }

    private fun onTimerEnded(text: String?, stillGoing: Boolean) {
        val stage = _uiState.value.power.stage
        when {
            stillGoing -> Unit // off once the connection ends
            stage != null && stage != PowerStage.LOCKED -> endPower(text)
            text != null -> _videoFeedback.tryEmit(text)
        }
    }

    fun openDisplaysFromControls() {
        val originPage = if (_uiState.value.isControlsSheetOpen && _uiState.value.controlsPage == ControlsPage.WINDOWS) {
            ControlsPage.WINDOWS
        } else {
            ControlsPage.HOME
        }
        setDisplaySheetOpen(true)
        _uiState.update {
            it.copy(
                fromControls = it.isDisplaySheetOpen,
                displaysReturnPage = originPage,
                profilePreviewFromControls = false,
            )
        }
    }

    /** Back to the desk: shows the saved Desktop profile, which the user then tries. */
    fun openDesktopFromControls() = openProfileFromControls(DisplayProfile.DESKTOP)

    /** Shows what a profile would do. Nothing changes before the user tries it (F-04: cancel returns to Controls). */
    fun openProfileFromControls(id: String) {
        openDisplaysFromControls()
        openDisplayProfiles(id)
        if (_uiState.value.isDisplaySheetOpen) {
            _uiState.update { it.copy(profilePreviewFromControls = true) }
        }
    }

    /** From the Displays panel (F-04: Back returns to Displays). */
    fun openWindows() {
        openControls()
        if (_uiState.value.isControlsSheetOpen) {
            showControlsPage(ControlsPage.WINDOWS)
            _uiState.update { it.copy(controlsReturnTo = ControlsReturnTarget.DISPLAYS) }
        }
    }

    fun openSettingsFromControls() {
        openSettingsSheet(startOnUpdates = false)
        _uiState.update { it.copy(fromControls = it.isSettingsSheetOpen) }
    }

    fun openUpdatesFromControls() {
        openSettingsSheet(startOnUpdates = true)
        _uiState.update { it.copy(fromControls = it.isSettingsSheetOpen) }
    }

    fun toggleKeyboardSheet() = setKeyboardSheetOpen(!_uiState.value.isKeyboardSheetOpen)

    fun setKeyboardSheetOpen(open: Boolean) {
        leaveContext()
        droppedAt = null
        keyboardAutoOpened = false
        val state = _uiState.value
        val wasOpen = state.isKeyboardSheetOpen
        val restoreId = restoreMediaSessionId
        restoreMediaSessionId = null
        noteKeyboardClosedByUser(wasOpen, open)
        val restoreMedia = wasOpen && !open && canRestoreMedia(state, restoreId)
        _uiState.update {
            it.copy(
                isKeyboardSheetOpen = open,
                isMediaSheetOpen = if (open) false else (restoreMedia || it.isMediaSheetOpen),
                isDisplaySheetOpen = it.isDisplaySheetOpen && !open,
                isControlsSheetOpen = it.isControlsSheetOpen && !open,
                fromControls = it.fromControls && !open,
                power = it.power.closed(),
            )
        }
    }

    // -- media sheet (browser videos etc. on the PC) -------------------------------------

    fun toggleMediaSheet() = setMediaSheetOpen(!_uiState.value.isMediaSheetOpen)

    fun setMediaSheetOpen(open: Boolean) {
        leaveContext()
        restoreMediaSessionId = null
        if (open) {
            keyboardAutoOpened = false
            noteKeyboardClosedByUser(_uiState.value.isKeyboardSheetOpen, false)
        }
        _uiState.update {
            it.copy(
                isMediaSheetOpen = open,
                isKeyboardSheetOpen = it.isKeyboardSheetOpen && !open,
                isDisplaySheetOpen = it.isDisplaySheetOpen && !open,
                isControlsSheetOpen = it.isControlsSheetOpen && !open,
                fromControls = it.fromControls && !open,
                power = it.power.closed(),
                media = if (open) it.media.copy(loading = it.media.receivedAtMs == 0L, lastResult = null) else it.media,
            )
        }
        if (open) { // show the current state at once, not at the next slow idle poll
            mediaPollJob?.cancel()
            updateMediaPolling()
        }
    }

    /** Send a media command to the picked session (or the PC's choice). */
    fun sendMediaCommand(
        action: MediaSessionAction,
        offsetSeconds: Float = 0f,
        expectedSession: String? = (_uiState.value.connectionState as? ConnectionState.Connected)?.sessionId,
    ): Boolean {
        val media = _uiState.value.media
        if (!media.supported) return false
        val session = media.pinnedSession ?: media.target
        val message = MediaSessionMessage(action = action, session = session, offset = offsetSeconds,
            followCursor = media.followCursor)
        if (!sendTransportMessage(message, expectedSession)) return false
        if (action == MediaSessionAction.PLAY_PAUSE) {
            // Instant feedback; the PC's answer (a moment later) has the final word.
            _uiState.update { state ->
                val sessions = state.media.sessions.map { s ->
                    if (s.id == session && s.canPlayPause) {
                        s.copy(
                            status = if (s.isPlaying) "paused" else "playing",
                            position = currentPosition(s, state.media.receivedAtMs),
                        )
                    } else {
                        s.copy(position = currentPosition(s, state.media.receivedAtMs))
                    }
                }
                state.copy(media = state.media.copy(sessions = sessions, receivedAtMs = clockMs()))
            }
        }
        return true
    }

    /** Continue at [seconds] from the start; Windows only knows relative jumps from this phone. */
    fun seekTo(seconds: Double, expectedSession: String?): Boolean {
        val media = _uiState.value.media
        val target = media.targetSession ?: return false
        val from = currentPosition(target, media.receivedAtMs) ?: return false
        val offset = (seconds - from).toFloat()
        if (offset == 0f || !sendMediaCommand(MediaSessionAction.SEEK, offset, expectedSession)) return false
        _uiState.update { state ->
            val sessions = state.media.sessions.map {
                it.copy(position = if (it.id == target.id) seconds else currentPosition(it, state.media.receivedAtMs))
            }
            state.copy(media = state.media.copy(sessions = sessions, receivedAtMs = clockMs()))
        }
        return true
    }

    fun sendVideoKey(message: KeyMessage, expectedSession: String?): Boolean {
        val state = _uiState.value
        val action = when (message) {
            KeyMessage("f") -> MediaSessionAction.TOGGLE_FULLSCREEN
            KeyMessage("escape") -> MediaSessionAction.EXIT_FULLSCREEN
            else -> null
        }
        val contextual = state.media.multipleSources && state.media.canTargetFullscreen
        if ((!state.focusVideoForFullscreen && !contextual) || action == null) return sendTransportMessage(message, expectedSession)
        if (expectedSession == null || (state.connectionState as? ConnectionState.Connected)?.sessionId != expectedSession) {
            return false
        }
        val id = state.media.targetSession?.id
        if (!state.media.available || !state.media.canTargetFullscreen || id == null) {
            _videoFeedback.tryEmit(
                if (!state.media.canTargetFullscreen && !state.media.loading)
                    "Targeted fullscreen is unavailable on this PC."
                else "Start a video on the PC first.",
            )
            return false
        }
        return sendTransportMessage(MediaSessionMessage(action, session = id, followCursor = state.media.followCursor), expectedSession)
    }

    /** Pin a session (tap on its chip); null or the pinned one again = automatic choice. */
    fun selectMediaSession(id: String?): Boolean {
        val state = _uiState.value
        val pinned = id?.takeUnless { it == state.media.pinnedSession }
        if (state.isMediaSheetOpen &&
            !sendTransportMessage(MediaSessionMessage(MediaSessionAction.QUERY, session = pinned))
        ) return false
        _uiState.update { current ->
            val target = pinned ?: current.media.target
            current.copy(media = current.media.copy(
                pinnedSession = pinned,
                target = target,
                videoFullscreen = current.media.videoFullscreen.takeIf { target == current.media.target },
            ))
        }
        return true
    }

    /** The player that is not pinned but would be jumped to. */
    fun autoJumpTarget(sessions: List<MediaSessionInfo> = _uiState.value.media.sessions): MediaSessionInfo? =
        autoJumpPreview(sessions.filter { it.isEligibleForJump })

    fun jumpToAutoMedia(expectedSession: String?): Boolean {
        val state = _uiState.value
        if (expectedSession == null || (state.connectionState as? ConnectionState.Connected)?.sessionId != expectedSession) {
            return false
        }
        val eligible = state.media.sessions.filter { it.isEligibleForJump }
        val pinned = eligible.firstOrNull { it.id == state.media.pinnedSession }
        if (pinned != null) return jumpToMedia(pinned.id, expectedSession)
        val target = autoJumpTarget(eligible)
        if (target == null || !state.media.supported || !state.media.available) {
            _videoFeedback.tryEmit("The selected video is no longer available.")
            return false
        }
        if (!target.canJump && eligible.none { it.canJump }) {
            _videoFeedback.tryEmit("Can’t locate ${target.app}. Show the playing tab or player window on the PC.")
            return false
        }
        val followCursor = eligible.size >= 2
        return sendJump(
            MediaSessionMessage(MediaSessionAction.JUMP, session = target.id, followCursor = followCursor),
            target.app, expectedSession,
        )
    }

    private fun sendJump(message: MediaSessionMessage, app: String, expectedSession: String?): Boolean {
        if (!sendTransportMessage(message, expectedSession)) return false
        tabJumpPending = message.action == MediaSessionAction.JUMP_TAB
        jumpingTo = app
        jumpNotice?.cancel()
        _uiState.update { it.copy(media = it.media.copy(jumpedTo = null)) }
        return true
    }

    /** Picked in the Jump list: control this player from now on, and jump to it. */
    fun chooseMedia(id: String, fullscreen: Boolean, expectedSession: String?): Boolean {
        val media = _uiState.value.media
        val pin = media.multipleSources && media.pinnedSession != id &&
            media.sessions.any { it.id == id && it.isEligibleForJump }
        if (pin && !selectMediaSession(id)) return false
        return jumpToMedia(id, expectedSession, fullscreen)
    }

    fun jumpToMedia(id: String, expectedSession: String?, fullscreen: Boolean = false): Boolean {
        val state = _uiState.value
        if (expectedSession == null || (state.connectionState as? ConnectionState.Connected)?.sessionId != expectedSession) {
            return false
        }
        val source = state.media.sessions.firstOrNull { it.id == id && it.isEligibleForJump }
        if (source == null || !state.media.supported || !state.media.available) {
            _videoFeedback.tryEmit("The selected video is no longer available.")
            return false
        }
        if (!source.canJump) {
            _videoFeedback.tryEmit("Can’t locate ${source.app}. Show the playing tab or player window on the PC.")
            return false
        }
        return sendJump(
            MediaSessionMessage(MediaSessionAction.JUMP, session = id, followCursor = false, fullscreen = fullscreen),
            source.app, expectedSession,
        )
    }

    /** A fullscreen transition can hide or restore a tab strip without changing the player. */
    private fun tabsKey() = _uiState.value.media.run {
        jumpSources.map { it.id to it.title }.toSet() to (videoFullscreen == true)
    }

    /**
     * The quick row shows how many places there are, so the tabs are also listed when the set of
     * players changes. Never with every poll: a list takes the PC up to 2 s.
     */
    private fun refreshMediaTabs() {
        if (!_uiState.value.media.canListTabs) {
            tabsAskedFor = null
            tabsRefresh?.cancel()
            tabsTimeout?.cancel()
            return
        }
        if (tabsKey() == tabsAskedFor || tabsRefresh?.isActive == true) return
        val session = (_uiState.value.connectionState as? ConnectionState.Connected)?.sessionId
        val wait = tabsAskedAtMs?.let { MEDIA_TABS_REFRESH_MS - (clockMs() - it) } ?: 0L
        if (wait <= 0) requestMediaTabs(session)
        else tabsRefresh = viewModelScope.launch {
            delay(wait)
            if (tabsKey() != tabsAskedFor) requestMediaTabs(session)
        }
    }

    /** Ask for the browser tabs with sound; the last answer stays until the new one arrives. */
    fun requestMediaTabs(expectedSession: String?) {
        val media = _uiState.value.media
        if (!foreground.value || !media.canListTabs || media.tabsLoading) return
        val sent = expectedSession != null &&
            sendTransportMessage(MediaSessionMessage(MediaSessionAction.LIST_TABS), expectedSession)
        tabsAskedFor = tabsKey()
        tabsAskedAtMs = clockMs()
        _uiState.update { it.copy(media = it.media.copy(tabsLoading = sent, tabsComplete = sent && it.media.tabsComplete)) }
        tabsTimeout?.cancel()
        if (sent) tabsTimeout = viewModelScope.launch {
            delay(MEDIA_TABS_TIMEOUT_MS)
            _uiState.update { it.copy(media = it.media.copy(tabsLoading = false, tabsComplete = false)) }
        }
    }

    private fun onMediaTabs(msg: MediaTabsMessage) {
        if (!_uiState.value.media.canListTabs) return
        tabsTimeout?.cancel()
        _uiState.update {
            it.copy(media = it.media.copy(tabs = msg.tabs, tabsLoading = false,
                tabsComplete = msg.available && msg.complete))
        }
    }

    /** Show a listed browser tab on the PC, and with [fullscreen] its video fullscreen. */
    fun jumpToTab(id: String, fullscreen: Boolean, expectedSession: String?): Boolean {
        val media = _uiState.value.media
        val tab = media.tabs.firstOrNull { it.id == id }
        if (tab == null || expectedSession == null) {
            _videoFeedback.tryEmit(TAB_GONE)
            return false
        }
        if (!sendJump(MediaSessionMessage(MediaSessionAction.JUMP_TAB, tab = id, fullscreen = fullscreen),
                tab.app, expectedSession)) return false
        // The playback buttons must follow to this tab, not stay with another pinned player.
        if (media.sessions.any { it.id == media.pinnedSession && it.app != tab.app }) {
            _uiState.update { it.copy(media = it.media.copy(pinnedSession = null)) }
        }
        return true
    }

    private fun onMediaState(msg: MediaStateMessage) {
        msg.browserRef?.let { ref ->
            _uiState.update { state ->
                if (!state.browser.enabled || state.onRemote || state.power.stage != null) state
                else state.copy(browserRef = ref.takeIf { it.length == 16 && it.all { c -> c in "0123456789abcdef" } }.orEmpty())
            }
        }
        if (msg.result == "jump_failed") {
            _videoFeedback.tryEmit(
                if (tabJumpPending) TAB_GONE
                else "Couldn’t locate that player. Make its window visible and try again.",
            )
            tabJumpPending = false
            jumpingTo = null
            return
        }
        if (msg.result?.startsWith("fullscreen_") == true) {
            val hint = when (msg.result) {
                "fullscreen_ok" -> return
                "fullscreen_no_session" -> "The selected video is no longer available."
                "fullscreen_window_not_found" -> "Open the video tab in its browser window and try again."
                "fullscreen_focus_denied" -> "Windows couldn’t focus the video window. Select it on the PC and try again."
                "fullscreen_busy" -> "A fullscreen command is already in progress."
                "fullscreen_unavailable" -> "Targeted fullscreen is unavailable on this PC."
                else -> "The video didn’t go fullscreen. Tap again, or use the button in the player."
            }
            _videoFeedback.tryEmit(hint)
            return
        }
        val now = clockMs()
        _uiState.update { state ->
            // "Not available" may be a one-off hiccup: only a real list can end a pin.
            val pinned = state.media.pinnedSession?.takeIf { id -> !msg.available || msg.sessions.any { it.id == id } }
            val target = pinned ?: msg.target
            // A command's result stays visible for a few seconds, not just until the next poll.
            val keepOld = now - state.media.lastResultAtMs < MEDIA_RESULT_SHOWN_MS
            val media = state.media.copy(
                supported = true,
                available = msg.available,
                canTargetFullscreen = msg.canTargetFullscreen,
                loading = false,
                sessions = msg.sessions,
                target = target,
                videoFullscreen = msg.videoFullscreen.takeIf { target != null && target == msg.target },
                pinnedSession = pinned,
                lastResult = msg.result ?: state.media.lastResult.takeIf { keepOld },
                lastResultAtMs = if (msg.result != null) now else state.media.lastResultAtMs,
                receivedAtMs = now,
                canListTabs = msg.canListTabs,
                tabs = if (msg.canListTabs) state.media.tabs else emptyList(),
                tabsLoading = msg.canListTabs && state.media.tabsLoading,
                tabsComplete = !msg.canListTabs || state.media.tabsComplete,
                systemMuted = msg.systemMuted,
            )
            // Nothing plays and nothing changed: keep the old object, so the screen isn't redrawn.
            val same = media.sessions.none { it.isPlaying } &&
                media.copy(receivedAtMs = state.media.receivedAtMs) == state.media
            if (same) state else state.copy(media = media)
        }
        refreshMediaTabs()
    }

    /** The volume keys answer nothing: show the likely mute state now and the real one soon. */
    private fun onVolumeKey(action: MediaAction) {
        val muted = _uiState.value.media.systemMuted ?: return
        if (action !in VOLUME_KEYS) return
        if (action == MediaAction.VOLUME_MUTE) {
            _uiState.update { it.copy(media = it.media.copy(systemMuted = !muted)) }
        }
        volumeCheck?.cancel()
        volumeCheck = viewModelScope.launch {
            delay(VOLUME_CHECK_DELAY_MS)
            sendTransportMessage(MediaSessionMessage(MediaSessionAction.QUERY, session = _uiState.value.media.pinnedSession))
        }
    }

    // -- displays: jump the cursor to the TV, lock it there ------------------------------

    fun toggleDisplaySheet() = setDisplaySheetOpen(!_uiState.value.isDisplaySheetOpen)

    fun setDisplaySheetOpen(open: Boolean) {
        // Keep / Revert must stay reachable until the PC has answered.
        if (!open && _uiState.value.displays.pendingRevertSeconds != null) return
        leaveContext()
        if (open) {
            restoreMediaSessionId = null
            keyboardAutoOpened = false
            noteKeyboardClosedByUser(_uiState.value.isKeyboardSheetOpen, false)
        }
        _uiState.update {
            it.copy(
                isDisplaySheetOpen = open,
                isKeyboardSheetOpen = it.isKeyboardSheetOpen && !open,
                isMediaSheetOpen = it.isMediaSheetOpen && !open,
                isControlsSheetOpen = it.isControlsSheetOpen && !open,
                fromControls = false,
                displaysReturnPage = ControlsPage.HOME,
                profilePreviewFromControls = false,
                power = it.power.closed(),
                displaySetup = it.displaySetup.copy(page = DisplayPage.DISPLAYS, preview = null),
                displays = if (open) {
                    it.displays.copy(loading = it.displays.displays.isEmpty(), lastResult = null, lastDetail = null)
                } else {
                    it.displays
                },
            )
        }
        if (open && _uiState.value.displays.supported) {
            sendTransportMessage(GetDisplaysMessage) // fresh list: a TV may have been switched on
            displaySetupLink.refresh()
        }
    }

    /** Cursor to the centre of [id]. Jumping to another display releases a lock. */
    fun jumpToDisplay(id: String): Boolean {
        val displays = _uiState.value.displays
        if (!displays.supported) return false
        val keepLock = displays.locked == id
        if (!sendTransportMessage(FocusDisplayMessage(id = id, lock = keepLock, jump = true))) return false
        _uiState.update {
            it.copy(displays = it.displays.copy(locked = displays.locked.takeIf { keepLock }, lastResult = null))
        }
        return true
    }

    /** Lock the cursor to [id] (it jumps there first if it's elsewhere), or unlock. */
    fun setDisplayLock(id: String, lock: Boolean): Boolean {
        if (!_uiState.value.displays.supported) return false
        val message = if (lock) {
            FocusDisplayMessage(id = id, lock = true, jump = false)
        } else {
            FocusDisplayMessage(id = null, lock = false, jump = false)
        }
        if (!sendTransportMessage(message)) return false
        // Instant feedback; the PC's answer has the final word.
        _uiState.update { it.copy(displays = it.displays.copy(locked = if (lock) id else null, lastResult = null)) }
        return true
    }

    fun setBrightness(id: String, value: Int) {
        val state = _uiState.value.displays
        if (state.supported && state.available && value in 0..100 &&
            state.displays.any { it.id == id && it.brightness?.let { level -> level in 0..100 } == true }) {
            if (sendTransportMessage(SetBrightnessMessage(id, value))) {
                _uiState.update { state ->
                    val displays = state.displays.displays.map { if (it.id == id) it.copy(brightness = value) else it }
                    state.copy(displays = state.displays.copy(displays = displays))
                }
            }
        }
    }

    /** [muted] null = a plain level change, which also ends a mute, like the PC's own mixer. */
    fun setAppVolume(id: String, value: Int, muted: Boolean? = null, allowFollowCursor: Boolean = true) {
        val target = _uiState.value.media.targetSession
        if (target?.id == id && target.appVolume?.let { it in 0..100 } == true &&
            value in 0..100 && _uiState.value.media.available && _uiState.value.media.supported) {
            val followCursor = allowFollowCursor && _uiState.value.media.followCursor
            // The PC may skip a level for a newer one, so each message carries the mute state too.
            val mute = target.appMuted?.let { muted ?: false }
            if (sendTransportMessage(SetAppVolumeMessage(id, value, followCursor, mute))) {
                _uiState.update { state ->
                    val sessions = state.media.sessions.map { if (it.id == id) it.copy(appVolume = value, appMuted = mute) else it }
                    state.copy(media = state.media.copy(sessions = sessions))
                }
            }
        }
    }

    /** Update the nickname immediately, then replace it with the next list from the PC. */
    fun renameDisplay(id: String, name: String?) {
        val displays = _uiState.value.displays
        if (!displays.supported || displays.displays.none { it.id == id && it.canRename }) return
        val nickname = name?.trim()?.takeIf { it.isNotEmpty() }
        if (nickname != null && nickname.codePointCount(0, nickname.length) > ProtocolConstants.MAX_DISPLAY_NICKNAME_LENGTH) return

        if (!sendTransportMessage(RenameDisplayMessage(id, nickname))) {
            _uiState.update { it.copy(displays = it.displays.copy(lastResult = "failed", resultCount = it.displays.resultCount + 1)) }
            return
        }
        _uiState.update { state ->
            state.copy(
                displays = state.displays.copy(
                    displays = state.displays.displays.map { if (it.id == id) it.copy(nickname = nickname) else it },
                    lastResult = null,
                ),
            )
        }
    }

    /** Ask for the list again; the PC also checks whether [DisplayUiState.note] is still true. */
    fun refreshDisplays() {
        if (sendTransportMessage(GetDisplaysMessage)) {
            _uiState.update { it.copy(displays = it.displays.copy(loading = true, lastResult = null, lastDetail = null)) }
            displaySetupLink.refresh()
        }
    }

    /**
     * Switch the Windows display setup; the PC reverts it unless [confirmDisplayChange] follows.
     * [primary] is for `profile` only: another primary display than the profile's own.
     */
    fun switchDisplays(action: String, id: String? = null, primary: String? = null): Boolean {
        val d = _uiState.value.displays
        if (!d.supported || !d.available || !d.canSwitch || d.pendingRevertSeconds != null || d.switching != null) return false
        val setup = _uiState.value.displaySetup
        val fromSetup = action == "enable" || action == "profile"
        if (fromSetup && !setup.ready) return false
        if (!sendTransportMessage(SetDisplayConfigMessage(action, id, setup.setup?.revision.takeIf { fromSetup }, primary))) return false
        lateAnswer = false
        _uiState.update {
            it.copy(
                profilePreviewFromControls = false,
                displaySetup = it.displaySetup.copy(preview = null),
                displays = it.displays.copy(switching = action, lastResult = null, lastDetail = null,
                    newDefaultFor = setup.profiles.find { p -> primary != null && p.id == id }?.name),
            )
        }
        switchTimeout?.cancel()
        switchTimeout = viewModelScope.launch {
            delay(DISPLAY_CHANGE_TIMEOUT_MS)
            loseTrack()
        }
        return true
    }

    /** The profiles, with the [preview] of one of them once the PC has told what it looks like now. */
    fun openDisplayProfiles(preview: String? = null) {
        val state = _uiState.value
        if (!state.isDisplaySheetOpen || !state.displaySetup.offered) return
        _uiState.update { it.copy(displaySetup = it.displaySetup.copy(page = DisplayPage.PROFILES, preview = preview)) }
        if (!state.displaySetup.ready && !state.displaySetup.loading) displaySetupLink.refresh()
    }

    /** null closes the preview; if opened from Controls → Presets, returns straight to Controls (F-04). */
    fun previewProfile(id: String?) {
        if (id == null && _uiState.value.profilePreviewFromControls) {
            openControls()
            return
        }
        _uiState.update {
            it.copy(
                profilePreviewFromControls = if (id == null) false else it.profilePreviewFromControls,
                displaySetup = it.displaySetup.copy(preview = id),
            )
        }
    }

    /** One page up; from the first one back to where the panel was opened (F-04). */
    fun displaysBack() {
        val state = _uiState.value
        when {
            state.displaySetup.page == DisplayPage.PROFILES && state.profilePreviewFromControls ->
                openControls()
            state.displaySetup.page == DisplayPage.PROFILES ->
                _uiState.update { it.copy(displaySetup = it.displaySetup.copy(page = DisplayPage.DISPLAYS, preview = null)) }
            state.fromControls -> {
                val targetPage = state.displaysReturnPage
                openControls()
                if (targetPage != ControlsPage.HOME && _uiState.value.isControlsSheetOpen) {
                    showControlsPage(targetPage)
                }
            }
            else -> setDisplaySheetOpen(false)
        }
    }

    fun saveProfile(name: String, id: String?, primary: String?, capture: Boolean) =
        displaySetupLink.save(name, id, primary, capture)

    fun deleteProfile(id: String) = displaySetupLink.delete(id)

    fun refreshDisplaySetup() = displaySetupLink.refresh()

    /** Keep the changed layout, or undo it right now. The PC's answer ends the countdown. */
    fun confirmDisplayChange(keep: Boolean) {
        val d = _uiState.value.displays
        if (d.pendingAnswer != null || (d.pendingRevertSeconds ?: 0) == 0) return
        if (!sendTransportMessage(ConfirmDisplayChangeMessage(keep))) return
        _uiState.update { it.copy(displays = it.displays.copy(pendingAnswer = keep)) }
    }

    private fun onDisplayChangePending(msg: DisplayChangePendingMessage) {
        revertCountdown?.cancel()
        switchTimeout?.cancel()
        lateAnswer = false
        leaveContext()
        val total = (msg.remainingMs?.toLong() ?: (msg.seconds * 1000L)).coerceIn(0L, 60_000L)
        val deadline = clockMs() + total
        _uiState.update {
            it.copy(
                isSettingsSheetOpen = false, isConnectionSheetOpen = false,
                isDisplaySheetOpen = true, // where the result and a way out appear afterwards
                isKeyboardSheetOpen = false, isMediaSheetOpen = false,
                isControlsSheetOpen = false, fromControls = false,
                power = it.power.closed(),
                displays = it.displays.withoutTrial().copy(switching = null, lastResult = null, lastDetail = null,
                    note = null, pendingRevertSeconds = secondsLeft(total)),
                displaySetup = it.displaySetup.copy(preview = null),
            )
        }
        revertCountdown = viewModelScope.launch {
            while (true) {
                val left = (deadline - clockMs()).coerceAtLeast(0L)
                _uiState.update { it.copy(displays = it.displays.copy(pendingRevertSeconds = secondsLeft(left))) }
                if (left == 0L) break
                delay((left - 1) % 1000 + 1) // to the next full second
            }
            delay(DISPLAY_OUTCOME_TIMEOUT_MS)
            loseTrack()
        }
    }

    private fun secondsLeft(ms: Long): Int = ((ms + 999) / 1000).toInt()

    /** The PC never told how a display change ended: say so and ask what is on. */
    private fun loseTrack() {
        _uiState.update {
            it.copy(displays = it.displays.withoutTrial().copy(switching = null, lastResult = "failed",
                lastDetail = DisplayChangeDetail.UNVERIFIED, note = DisplayChangeDetail.UNVERIFIED,
                newDefaultFor = null, resultCount = it.displays.resultCount + 1),
                displaySetup = it.displaySetup.copy(page = DisplayPage.DISPLAYS)) // where the way out is
        }
        sendTransportMessage(GetDisplaysMessage)
    }

    private fun DisplayUiState.withoutTrial() =
        copy(pendingRevertSeconds = null, pendingAnswer = null, pendingListed = false)

    private fun onDisplays(msg: DisplaysMessage) {
        val before = _uiState.value.displays
        val lasting = msg.changeDetail?.takeIf { it in DisplayChangeDetail.LASTING }
        var detail = msg.changeDetail
        // A plain "failed" can belong to another display command: it ends nothing.
        val finished = before.pendingRevertSeconds != null && (msg.result == "confirmed" || msg.result == "reverted" ||
            (msg.result == "failed" && lasting != null && lasting != DisplayChangeDetail.TEMPORARY) ||
            (before.pendingAnswer != null && msg.result == "no_change"))
        val answeredTooLate = lateAnswer && msg.result == "no_change"
        if (msg.result != null) lateAnswer = false
        if (finished) {
            revertCountdown?.cancel()
            // Older PCs don't say why they went back although Keep was tapped.
            if (before.pendingAnswer == true && msg.result in setOf("reverted", "no_change") && detail == null) {
                detail = DisplayChangeDetail.EXPIRED
                lateAnswer = msg.result == "reverted"
            }
        }
        // "ok" can belong to a jump. It ends a profile only where the PC had just its default to save.
        val saved = msg.result == "ok" && before.switching == "profile" && before.newDefaultFor != null
        if (saved) detail = DEFAULT_SAVED
        val answered = saved || (msg.result != null && msg.result != "ok")
        if (answered) switchTimeout?.cancel()
        _uiState.update {
            val d = if (finished) it.displays.withoutTrial() else it.displays
            it.copy(
                displays = d.copy(
                    note = lasting,
                    switching = d.switching.takeIf { !answered },
                    newDefaultFor = d.newDefaultFor.takeIf { !answered || msg.result == "pending" },
                    pendingListed = d.pendingListed || (d.pendingRevertSeconds != null && msg.result == "pending"),
                ),
                // Only the list of displays says what is wrong, and has a way out.
                displaySetup = if (lasting == null || lasting == DisplayChangeDetail.TEMPORARY) it.displaySetup
                    else it.displaySetup.copy(page = DisplayPage.DISPLAYS, preview = null),
            )
        }
        val changeOver = finished || (before.switching != null && answered && msg.result != "pending")
        if (changeOver && _uiState.value.isDisplaySheetOpen) displaySetupLink.refresh()
        val result = msg.result.takeUnless { answeredTooLate }
        if (!msg.available && msg.result == "failed" && before.displays.isNotEmpty()) {
            _uiState.update { it.copy(displays = it.displays.copy(loading = false, lastResult = "failed",
                lastDetail = detail, resultCount = it.displays.resultCount + 1)) }
            return
        }
        reportedDisplays = if (renameUnsupported) msg.displays.map { it.copy(canRename = false) } else msg.displays
        _uiState.update {
            it.copy(
                displays = it.displays.copy(
                    supported = true,
                    available = msg.available,
                    canSwitch = msg.canSwitch,
                    loading = false,
                    displays = reportedDisplays,
                    locked = msg.locked,
                    lastResult = result ?: it.displays.lastResult,
                    lastDetail = if (result != null) detail else it.displays.lastDetail,
                    lastAction = before.switching ?: it.displays.lastAction,
                    resultCount = it.displays.resultCount + if (result != null) 1 else 0,
                ),
            )
        }
        val hint = when (msg.jumpDetail) {
            "focus_denied" -> "Cursor moved, but Windows couldn’t focus the player window."
            "window_only" -> "Switched to browser window. Open the playing tab manually."
            "cursor_only" -> "Cursor moved to the display, but the player window wasn’t found."
            else -> null
        }
        if (hint != null) _videoFeedback.tryEmit(hint)
        if (msg.jumpDetail != null) {
            val app = jumpingTo
            jumpingTo = null
            val display = reportedDisplays.firstOrNull { it.cursor }?.label
            if (hint == null && app != null) showJumped(listOfNotNull(app, display).joinToString(", "))
        }
        if (msg.jumpDetail != null && tabJumpPending) {
            tabJumpPending = false
            // The browser's media session moves to the shown tab a moment later: show that video soon.
            viewModelScope.launch {
                delay(TAB_SESSION_DELAY_MS)
                val media = _uiState.value.media
                if (media.canListTabs) {
                    sendTransportMessage(MediaSessionMessage(MediaSessionAction.QUERY, session = media.pinnedSession))
                }
            }
        }
    }

    // -- power menu ----------------------------------------------------------------------

    fun togglePowerMenu() {
        val state = _uiState.value
        if (state.power.menuOpen) {
            _uiState.update { it.copy(power = it.power.closed()) }
            return
        }
        // Keep / Revert must stay reachable until the PC has answered.
        if (state.displays.pendingRevertSeconds != null) return
        closePanels()
        _uiState.update { it.copy(power = it.power.copy(menuOpen = true)) }
    }

    private fun closePanels() {
        leaveContext()
        restoreMediaSessionId = null
        keyboardAutoOpened = false
        noteKeyboardClosedByUser(_uiState.value.isKeyboardSheetOpen, false)
        _uiState.update {
            it.copy(isKeyboardSheetOpen = false, isMediaSheetOpen = false, isDisplaySheetOpen = false,
                isControlsSheetOpen = false, controlsReturnTo = ControlsReturnTarget.HOME,
                fromControls = false, displaysReturnPage = ControlsPage.HOME, profilePreviewFromControls = false)
        }
    }

    /** Picked in the menu. Restart and shut down can't be undone from the phone, so they ask first. */
    fun choosePower(action: PowerAction) {
        if (action != PowerAction.LOCK && _uiState.value.timer.active) { // the PC would refuse it
            _uiState.update { it.copy(power = it.power.closed()) }
            _videoFeedback.tryEmit(TIMER_FIRST)
        } else if (action == PowerAction.RESTART || action == PowerAction.SHUTDOWN) {
            _uiState.update { it.copy(power = it.power.copy(menuOpen = false, asking = action)) }
        } else {
            sendPower(action)
        }
    }

    fun confirmPower(yes: Boolean) {
        val action = _uiState.value.power.asking ?: return
        if (yes) sendPower(action) else _uiState.update { it.copy(power = it.power.closed()) }
    }

    private fun sendPower(action: PowerAction) {
        closePanels()
        _uiState.update { it.copy(power = it.power.closed()) }
        if (!sendTransportMessage(PowerMessage(action))) return
        _uiState.update { it.copy(power = PowerUiState(stage = action.stage, hostname = it.hostname)) }
        powerAsked = action
        powerAcknowledged = false
        waitForPower(if (action == PowerAction.LOCK) LOCK_WAIT_MS else POWER_WAIT_MS) {
            when (action) {
                PowerAction.LOCK, PowerAction.SLEEP -> action.failure
                else -> STILL_ON
            }
        }
    }

    private fun waitForPower(ms: Long, failure: () -> String) {
        powerWait?.cancel()
        powerWait = viewModelScope.launch {
            delay(ms)
            endPower(failure())
        }
    }

    private fun onPowerResult(msg: PowerResultMessage) {
        val action = PowerAction.of(msg.action) ?: return
        if (_uiState.value.power.stage != action.stage) return
        powerAsked = null
        when (msg.result) {
            // A locked PC stays connected; the others are done when the connection ends.
            "ok" -> {
                powerAcknowledged = true
                if (action == PowerAction.LOCK) powerWait?.cancel()
            }
            "other_users" -> endPower("Someone else is signed in too, so the PC has to be " +
                "${if (action == PowerAction.RESTART) "restarted" else "turned off"} there.")
            "timer_active" -> {
                endPower(TIMER_FIRST)
                timerLink.refresh()
            }
            else -> endPower(action.failure)
        }
    }

    private fun onLockState(locked: Boolean) {
        pcLocked = locked
        val stage = _uiState.value.power.stage
        if (locked && stage == null) {
            leaveContext()
            _uiState.update { it.copy(power = PowerUiState(stage = PowerStage.LOCKED)) }
        } else if (!locked && stage == PowerStage.LOCKED) {
            endPower(null)
        }
    }

    /** The PC can be controlled (again), unless it is locked. */
    private fun endPower(message: String?) {
        _uiState.update { it.copy(power = PowerUiState(stage = PowerStage.LOCKED.takeIf { pcLocked })) }
        if (message != null) _videoFeedback.tryEmit(message)
        powerWait?.cancel()
        powerAsked = null
        powerAcknowledged = false
        transport.clearExpectedPower()
    }

    private val PowerTransition.stage: PowerStage get() = when (this) {
        PowerTransition.SHUTDOWN -> PowerStage.OFF
        PowerTransition.RESTART -> PowerStage.RESTARTING
        PowerTransition.SLEEP -> PowerStage.ASLEEP
        PowerTransition.HIBERNATE -> PowerStage.HIBERNATING
    }

    private val PowerAction.stage: PowerStage get() = when (this) {
        PowerAction.LOCK -> PowerStage.LOCKED
        PowerAction.SLEEP -> PowerStage.GOING_TO_SLEEP
        PowerAction.RESTART -> PowerStage.RESTARTING
        PowerAction.SHUTDOWN -> PowerStage.SHUTTING_DOWN
    }

    private val PowerAction.failure: String get() = when (this) {
        PowerAction.LOCK -> "The PC didn’t lock."
        PowerAction.SLEEP -> "The PC didn’t go to sleep."
        PowerAction.RESTART -> "The PC didn’t restart."
        PowerAction.SHUTDOWN -> "The PC didn’t shut down."
    }

    private fun showJumped(place: String) {
        _uiState.update { it.copy(media = it.media.copy(jumpedTo = place)) }
        jumpNotice?.cancel()
        jumpNotice = viewModelScope.launch {
            delay(JUMP_NOTICE_MS)
            _uiState.update { it.copy(media = it.media.copy(jumpedTo = null)) }
        }
    }

    private fun isDisplaysUnsupportedError(msg: ErrorMessage): Boolean =
        msg.code == "UNKNOWN_TYPE" &&
            (msg.message.contains("get_displays") || msg.message.contains("focus_display"))

    private fun currentPosition(s: MediaSessionInfo, receivedAtMs: Long): Double? =
        mediaPositionNow(s, receivedAtMs, clockMs())

    private fun isMediaUnsupportedError(msg: ErrorMessage): Boolean =
        msg.code == "UNKNOWN_TYPE" && msg.message.contains("media_session")

    private fun mediaBusy(): Boolean = _uiState.value.let { state ->
        state.isMediaSheetOpen || state.media.sessions.any { it.isPlaying }
    }

    /**
     * Keep playback controls current while the app is connected in the foreground:
     * every 1.5 s while something plays or the media sheet is open, otherwise every 5 s.
     */
    private fun updateMediaPolling() {
        val state = _uiState.value
        val session = (state.connectionState as? ConnectionState.Connected)?.sessionId
        if (session == null || !state.media.supported) {
            mediaPollJob?.cancel()
            mediaPollJob = null
            return
        }
        if (mediaPollJob?.isActive == true) return
        mediaPollJob = viewModelScope.launch {
            while (true) {
                sendTransportMessage(
                    MediaSessionMessage(MediaSessionAction.QUERY, session = _uiState.value.media.pinnedSession,
                        browser = _uiState.value.browser.enabled && !_uiState.value.onRemote),
                    session,
                )
                delay(MEDIA_POLL_INTERVAL_MS)
                if (!mediaBusy()) delay(MEDIA_IDLE_POLL_INTERVAL_MS - MEDIA_POLL_INTERVAL_MS)
            }
        }
    }

    fun setSensitivity(value: Float) {
        val clamped = sanitizeScale(value)
        _uiState.update { it.copy(sensitivity = clamped) }
        viewModelScope.launch {
            settingsStore.saveSensitivity(clamped)
        }
        if (transport.connectionState.value is ConnectionState.Connected) {
            sendTransportMessage(currentConfig())
        }
    }

    /** Off / Manual / Smart: saved on the phone and told to the PC (it skips work when off). */
    fun setKeyboardPopupMode(mode: KeyboardPopupMode) {
        _uiState.update {
            it.copy(
                keyboardPopupMode = mode,
                pcTextFieldFocused = it.pcTextFieldFocused && mode != KeyboardPopupMode.DISABLED,
            )
        }
        viewModelScope.launch {
            settingsStore.saveKeyboardPopupMode(mode)
        }
        if (transport.connectionState.value is ConnectionState.Connected) {
            sendTransportMessage(currentConfig())
        }
    }

    private fun currentConfig(): ConfigMessage = _uiState.value.let {
        ConfigMessage(sensitivity = it.sensitivity, keyboardPopupMode = it.keyboardPopupMode)
    }

    fun setScrollSpeed(value: Float) {
        val clamped = sanitizeScale(value)
        _uiState.update { it.copy(scrollSpeed = clamped) }
        viewModelScope.launch {
            settingsStore.saveScrollSpeed(clamped)
        }
    }

    private fun sanitizeScale(value: Float): Float =
        (if (value.isFinite()) value else 1.0f).coerceIn(0.5f, 2.5f)

    fun setNaturalScroll(enabled: Boolean) {
        _uiState.update { it.copy(naturalScroll = enabled) }
        viewModelScope.launch {
            settingsStore.saveNaturalScroll(enabled)
        }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(hapticsEnabled = enabled) }
        viewModelScope.launch {
            settingsStore.saveHapticsEnabled(enabled)
        }
    }

    fun setFocusVideoForFullscreen(enabled: Boolean) {
        _uiState.update { it.copy(focusVideoForFullscreen = enabled) }
        viewModelScope.launch { settingsStore.saveFocusVideoForFullscreen(enabled) }
    }

    /** What the connection knows by now, which may be more than the screen shows. */
    private val turns: Turns get() = (transport.connectionState.value as? ConnectionState.Connected)?.turns ?: Turns()

    /** [lost]: [Turns.lost] as the screen knows it. A touch from before the other phone took control is over. */
    fun sendTransportMessage(
        message: ClientMessage,
        session: String? = (_uiState.value.connectionState as? ConnectionState.Connected)?.sessionId,
        lost: Int = turns.lost,
    ): Boolean {
        if (session != (_uiState.value.connectionState as? ConnectionState.Connected)?.sessionId) return false
        if (message.isAction && lost != turns.lost) return false
        if (message is BrowserActionMessage) {
            val state = _uiState.value
            if (!state.browser.enabled || state.power.stage != null || state.onRemote ||
                message.browserRef.isEmpty() || message.browserRef != state.browserRef) return false
        }
        if (session == null || !transport.send(message, session)) {
            // Waiting for one's turn is no error, and the pad says it.
            if (!turns.busy) _uiState.update { it.copy(errorMessage = "Disconnected · tap connection status") }
            return false
        }
        if (message is ClickMessage || message is KeyMessage || message is BrowserActionMessage) droppedAt = null
        if (message == ZOOM_IN || message == ZOOM_OFF) _uiState.update { it.copy(zoomed = message == ZOOM_IN) }
        if (message is MediaMessage) onVolumeKey(message.action)
        return true
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        const val MEDIA_POLL_INTERVAL_MS = 1500L
        const val MEDIA_IDLE_POLL_INTERVAL_MS = 5000L

        const val UNREACHABLE = "No answer after 3 attempts. Check that the PC is on and PcRemote is running."
        const val MEDIA_RESULT_SHOWN_MS = 4000L

        /** The PC needs at most about 2 s to list its tabs. */
        const val MEDIA_TABS_TIMEOUT_MS = 4000L
        /** Shortest time between two lists of tabs that nobody asked for. */
        const val MEDIA_TABS_REFRESH_MS = 10_000L
        const val TAB_SESSION_DELAY_MS = 400L
        const val VOLUME_CHECK_DELAY_MS = 400L
        const val JUMP_NOTICE_MS = 1800L
        /** The PC checks for up to 3 s whether it really locked. */
        const val LOCK_WAIT_MS = 6000L
        /** Closing every app can take a while; after this, one of them probably waits for the user. */
        const val POWER_WAIT_MS = 60_000L
        private const val STILL_ON = "The PC is still on. An app may be waiting for you there."
        private const val TIMER_FIRST = "The sleep timer is running. Cancel it first."

        // Longer than the PC waits for Windows before it says that it doesn't know.
        const val DISPLAY_CHANGE_TIMEOUT_MS = 45_000L
        const val DISPLAY_OUTCOME_TIMEOUT_MS = 30_000L
        private val VOLUME_KEYS = setOf(MediaAction.VOLUME_UP, MediaAction.VOLUME_DOWN, MediaAction.VOLUME_MUTE)
        const val TAB_GONE = "That tab is no longer playing. Open the list again."

        /** No automatic re-open this soon after the user closed the keyboard sheet. */
        const val KEYBOARD_REOPEN_COOLDOWN_MS = 1500L

        fun factory(
            transport: RemoteTransport,
            settingsStore: SettingsStore,
            discoveryClient: UdpDiscoveryClient,
            updateServices: UpdateServices? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(RemoteViewModel::class.java)) {
                    "Unknown ViewModel class: ${modelClass.name}"
                }
                return RemoteViewModel(transport, settingsStore, discoveryClient, updateServices) as T
            }
        }
    }
}

/** The Windows magnifier: on (or one step closer), and off. */
internal val ZOOM_IN = KeyMessage("plus", listOf(KeyModifier.WIN))
internal val ZOOM_OFF = KeyMessage("escape", listOf(KeyModifier.WIN))

/** Monotonic milliseconds (plain JVM, so unit tests need no Android clock). */
fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

/** Where playback is now: the reported position plus the time played since it was received. */
fun mediaPositionNow(session: MediaSessionInfo, receivedAtMs: Long, nowMs: Long): Double? {
    val position = session.position ?: return null
    val elapsed = if (session.isPlaying && receivedAtMs > 0) {
        (nowMs - receivedAtMs).coerceAtLeast(0L) / 1000.0
    } else {
        0.0
    }
    val now = position + elapsed
    val duration = session.duration
    return if (duration != null && duration > 0) now.coerceAtMost(duration) else now
}
