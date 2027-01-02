package com.pcremote.client

import android.content.ClipboardManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pcremote.client.data.DataStoreSettingsStore
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.data.transport.AndroidVpnAccess
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.LocalPictures
import com.pcremote.client.ui.connection.ConnectionSheet
import com.pcremote.client.ui.connection.SettingsSheet
import com.pcremote.client.ui.connection.UpdateActions
import com.pcremote.client.ui.controls.ControlsSheet
import com.pcremote.client.ui.update.androidUpdateServices
import com.pcremote.client.ui.display.DisplayPage
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.display.DisplayTrialDialog
import com.pcremote.client.ui.display.ProfilesSheet
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val viewModel: RemoteViewModel by viewModels {
        val settingsStore = DataStoreSettingsStore(applicationContext)
        val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = OkHttpWebSocketTransport(
            scope = transportScope,
            vpn = AndroidVpnAccess(applicationContext.getSystemService(ConnectivityManager::class.java)),
        )
        val discoveryClient = UdpDiscoveryClient(discoveryPort = BuildConfig.DEFAULT_DISCOVERY_PORT)
        RemoteViewModel.factory(
            transport = transport,
            settingsStore = settingsStore,
            discoveryClient = discoveryClient,
            updateServices = if (BuildConfig.IS_PREVIEW) null else androidUpdateServices(applicationContext),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiBack = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = viewModel.onNetworkAvailable()
        }
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()

        val vpnBack = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = viewModel.onVpnAvailable()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = viewModel.onVpnAvailable()
        }
        val vpn = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()

        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    viewModel.onAppForeground()
                    connectivity.registerNetworkCallback(wifi, wifiBack, Handler(Looper.getMainLooper()))
                    connectivity.registerNetworkCallback(vpn, vpnBack, Handler(Looper.getMainLooper()))
                }

                override fun onPause(owner: LifecycleOwner) {
                    viewModel.cancelTransfer()
                    viewModel.resetPad?.invoke(false)
                }

                override fun onStop(owner: LifecycleOwner) {
                    connectivity.unregisterNetworkCallback(wifiBack)
                    connectivity.unregisterNetworkCallback(vpnBack)
                    // Rotation, theme or fold changes recreate the activity: keep the session.
                    if (!isChangingConfigurations) viewModel.onAppBackground()
                }
            },
        )

        val clipboard = AndroidClipboard(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus()
        }

        setContent {
            PcRemoteTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                // Read only where it is drawn: it changes up to 30 times a second.
                val cursor = viewModel.cursor.collectAsStateWithLifecycle()
                val session = (uiState.connectionState as? ConnectionState.Connected)?.sessionId
                val turns = uiState.turns
                val modal = uiState.isConnectionSheetOpen || uiState.isSettingsSheetOpen
                val panel = uiState.isKeyboardSheetOpen || uiState.isMediaSheetOpen || uiState.isDisplaySheetOpen ||
                    uiState.isControlsSheetOpen
                var notice by remember(session) { mutableStateOf<String?>(null) }
                var revision by remember(session) { mutableIntStateOf(0) }
                val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
                    4000L, containsText = true) ?: 4000L
                fun show(message: String) {
                    notice = message
                    revision++
                }
                LaunchedEffect(session) { viewModel.videoFeedback.collect { show(it) } }
                LaunchedEffect(uiState.errorMessage, modal, session) {
                    if (!modal && session != null) uiState.errorMessage?.let { show(it); viewModel.clearError() }
                }
                LaunchedEffect(revision) {
                    delay(timeout)
                    notice = null
                }
                val covered = remember { mutableIntStateOf(0) }
                val cover = remember { { height: Int -> covered.intValue = height } }
                CompositionLocalProvider(LocalNotice provides notice, LocalBlocked provides modal, LocalPictures provides uiState.pictures,
                    LocalPanelCover provides cover, LocalTurns provides turns) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .then(if (modal) Modifier.clearAndSetSemantics {} else Modifier)) {
                        CardBackHandler(
                            uiState, onKeyboardClose = { viewModel.setKeyboardSheetOpen(false) },
                            onMediaClose = { viewModel.setMediaSheetOpen(false) },
                            onDisplayClose = viewModel::displaysBack,
                            onControlsBack = viewModel::controlsBack,
                        )
                        key(session) {
                            TouchpadScreen(
                                feedback = ::show,
                                registerReset = { viewModel.resetPad = it },
                                onDragLockChange = viewModel::dragLockChanged,
                                onReleaseFailure = { viewModel.releaseFailed(session, turns.lost) },
                                uiState = uiState,
                                onOpenConnectionSheet = viewModel::openConnectionSheet,
                                onToggleControls = viewModel::toggleControls,
                                onBrowser = viewModel::openBrowser,
                                onMediaCommand = { action, offset -> viewModel.sendMediaCommand(action, offset, session) },
                                onToggleKeyboard = viewModel::toggleKeyboardSheet,
                                onSendMessage = { viewModel.sendTransportMessage(it, session, turns.lost) },
                                onChooseMedia = { id, fullscreen -> viewModel.chooseMedia(id, fullscreen, session) },
                                onAutoMedia = { viewModel.selectMediaSession(null) },
                                onAutoJumpMedia = { viewModel.jumpToAutoMedia(session) },
                                onOpenMediaTabs = { viewModel.requestMediaTabs(session) },
                                onJumpTab = { id, fullscreen -> viewModel.jumpToTab(id, fullscreen, session) },
                                onVideoKey = { viewModel.sendVideoKey(it, session) },
                                onToggleMedia = viewModel::toggleMediaSheet,
                                onToggleDisplays = viewModel::toggleDisplaySheet,
                                onTogglePower = viewModel::togglePowerMenu,
                                onPower = viewModel::choosePower,
                                onConfirmPower = viewModel::confirmPower,
                                onOpenTimer = viewModel::openTimer,
                                timerClock = { viewModel.timerClockMs() },
                                cursor = { cursor.value },
                                onTouching = viewModel::padTouched,
                                onReconnect = viewModel::reconnect,
                                onDisconnect = viewModel::disconnect,
                                onConnectToHost = { host, port -> viewModel.connectToHost(host, port) },
                                covered = { covered.intValue },
                                mediaPanel = { cards, place ->
                                    MediaSheet(
                                        media = uiState.media,
                                        hapticsEnabled = uiState.hapticsEnabled,
                                        cards = cards,
                                        connected = session != null,
                                        onCommand = { action, offset -> viewModel.sendMediaCommand(action, offset, session) },
                                        onSeekTo = { viewModel.seekTo(it, session) },
                                        onJumpMedia = { viewModel.jumpToMedia(it, session) },
                                        volumeTarget = uiState.mediaVolumeTarget,
                                        onVolumeTargetChange = viewModel::setMediaVolumeTarget,
                                        onVolume = { action -> viewModel.sendTransportMessage(MediaMessage(action), session, turns.lost) },
                                        onAppVolume = { id, value, muted ->
                                            viewModel.setAppVolume(id, value, muted, allowFollowCursor = false)
                                        },
                                        onClose = { viewModel.setMediaSheetOpen(false) },
                                        modifier = place,
                                    )
                                },
                            )

                            val profiles = session != null && uiState.displaySetup.offered &&
                                uiState.displaySetup.page == DisplayPage.PROFILES
                            if (uiState.isDisplaySheetOpen && profiles) {
                                ProfilesSheet(
                                    state = uiState.displaySetup,
                                    displays = uiState.displays,
                                    onSwitch = viewModel::switchDisplays,
                                    onPreview = viewModel::previewProfile,
                                    onSave = viewModel::saveProfile,
                                    onDelete = viewModel::deleteProfile,
                                    onRefresh = viewModel::refreshDisplaySetup,
                                    onBack = viewModel::displaysBack,
                                    onClose = { viewModel.setDisplaySheetOpen(false) },
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                )
                            } else if (uiState.isDisplaySheetOpen) {
                                DisplaySheet(
                                    connected = session != null,
                                    onBrightness = viewModel::setBrightness,
                                    state = uiState.displays,
                                    hapticsEnabled = uiState.hapticsEnabled,
                                    onJump = viewModel::jumpToDisplay,
                                    onLock = viewModel::setDisplayLock,
                                    onRename = viewModel::renameDisplay,
                                    onSwitch = { action, id -> viewModel.switchDisplays(action, id) },
                                    onRefresh = viewModel::refreshDisplays,
                                    onWindows = viewModel::openWindows,
                                    cursor = { cursor.value },
                                    onClose = { viewModel.setDisplaySheetOpen(false) },
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                    onBack = if (uiState.fromControls) viewModel::displaysBack else null,
                                    setup = uiState.displaySetup,
                                    onProfiles = { viewModel.openDisplayProfiles() },
                                )
                            }

                            if (uiState.isControlsSheetOpen) {
                                val stage = uiState.power.stage
                                val connected = session != null && stage == null
                                ControlsSheet(
                                    page = uiState.controlsPage,
                                    connected = connected,
                                    status = stage?.status ?: uiState.status,
                                    displays = uiState.displays,
                                    power = (uiState.connectionState as? ConnectionState.Connected)?.power.orEmpty(),
                                    hapticsEnabled = uiState.hapticsEnabled,
                                    onPage = viewModel::showControlsPage,
                                    browserRef = uiState.browserRef.takeIf { uiState.browser.enabled && !uiState.onRemote },
                                    onBrowser = {
                                        viewModel.resetPad?.invoke(true)
                                        if (viewModel.sendTransportMessage(it, session, turns.lost)) viewModel.closeControls()
                                    },
                                    onBack = viewModel::controlsBack,
                                    onOpenDisplays = viewModel::openDisplaysFromControls,
                                    onOpenSettings = viewModel::openSettingsFromControls,
                                    onConnect = viewModel::openConnectionSheet,
                                    onPower = viewModel::choosePower,
                                    onKey = { viewModel.windowKey(it, session) },
                                    onClose = viewModel::closeControls,
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                    timer = uiState.timer,
                                    timerReachable = session != null && (stage == null || stage == PowerStage.LOCKED),
                                    timerClock = { viewModel.timerClockMs() },
                                    onSetTimer = viewModel::setTimer,
                                    onCancelTimer = viewModel::cancelTimer,
                                    onRefreshTimer = viewModel::refreshTimer,
                                    apps = uiState.apps,
                                    onOpenApp = viewModel::openApp,
                                    onFavorite = viewModel::openFavorite,
                                    onFavorites = viewModel::setFavorites,
                                    onRefreshApps = viewModel::refreshApps,
                                    onDesktop = if (uiState.displaySetup.offered) viewModel::openDesktopFromControls else null,
                                    onCinema = uiState.displaySetup.cinema?.let { { viewModel.openProfileFromControls(it.id) } },
                                    desk = uiState.desk,
                                    onMoveWindow = viewModel::moveWindow,
                                    windows = uiState.windows,
                                    onWindowView = viewModel::showWindowsByDisplay,
                                    onRefreshWindows = viewModel::refreshWindows,
                                    trail = uiState.controlsTrail,
                                    onAppWindows = viewModel::openAppWindows,
                                    onWindow = viewModel::openWindow,
                                    onFocusWindow = viewModel::bringWindowForward,
                                    onMoveListed = viewModel::moveListedWindow,
                                    onManageWindow = viewModel::manageWindow,
                                    hasUpdate = uiState.update.hasUnseenUpdate,
                                    updateVersion = uiState.update.availableRelease?.versionName,
                                    onOpenUpdates = viewModel::openUpdatesFromControls,
                                )
                            }
                        }
                        if (uiState.isKeyboardSheetOpen) key(uiState.currentHost, uiState.currentPort) {
                            KeyboardSheet(
                                hapticsEnabled = uiState.hapticsEnabled,
                                sessionId = session,
                                shortcuts = uiState.shortcuts,
                                autoEnter = uiState.autoEnter,
                                onAutoEnterChange = viewModel::setAutoEnter,
                                livePreview = uiState.livePreview,
                                onLivePreviewChange = viewModel::setLivePreview,
                                previewEpoch = uiState.previewEpoch,
                                onSendMessage = {
                                    viewModel.resetPad?.invoke(true)
                                    viewModel.sendTransportMessage(it, session, turns.lost)
                                },
                                clipboardAvailable = uiState.clipboardAvailable,
                                transferBusy = uiState.transferBusy,
                                transferFeedback = uiState.transferFeedback,
                                onTransfer = { viewModel.transfer(it, session, clipboard) },
                                onDraftChange = { viewModel.protectDraft = it },
                                onClose = { viewModel.setKeyboardSheetOpen(false) },
                                modifier = Modifier.align(Alignment.BottomCenter),
                                focusRequest = uiState.keyboardFocusRequest,
                            )
                        }

                        if (!panel && !modal) notice?.let {
                            val place = if (uiState.power.menuOpen) {
                                Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = 146.dp)
                            } else {
                                Modifier.align(Alignment.TopCenter).padding(horizontal = 16.dp).padding(top = 72.dp)
                            }
                            Notice(it, place.testTag("floating_notice"))
                        }
                    }
                }
                Box {
                    if (uiState.isConnectionSheetOpen) {
                        ConnectionSheet(
                            uiState = uiState,
                            onReconnect = viewModel::reconnect,
                            onAcceptNoPin = viewModel::acceptNoPin,
                            onRescan = viewModel::discoverHosts,
                            onConnectToHost = viewModel::connectToHost,
                            onSubmitPin = viewModel::submitPin,
                            onDisconnect = viewModel::disconnect,
                            onDismiss = viewModel::dismissConnectionSheet,
                            onSelectRoute = viewModel::selectRoute,
                            onForget = { viewModel.forgetPc(it.host, it.port) },
                        )
                    }

                    if (uiState.isSettingsSheetOpen) {
                        SettingsSheet(
                            uiState = uiState,
                            onShortcutsChange = viewModel::setShortcuts,
                            onGesturesChange = viewModel::setGestures,
                            onFocusVideoForFullscreenChange = viewModel::setFocusVideoForFullscreen,
                            onLastButtonChange = viewModel::setLastButton,
                            onBrowserChange = viewModel::setBrowser,
                            onMediaVolumeChange = viewModel::setMediaVolumeTarget,
                            onAutoEnterChange = viewModel::setAutoEnter,
                            onLivePreviewChange = viewModel::setLivePreview,
                            onDragLockChange = viewModel::setDragLock,
                            onSensitivityChange = viewModel::setSensitivity,
                            onScrollSpeedChange = viewModel::setScrollSpeed,
                            onNaturalScrollChange = viewModel::setNaturalScroll,
                            onHapticsEnabledChange = viewModel::setHapticsEnabled,
                            onKeyboardPopupModeChange = viewModel::setKeyboardPopupMode,
                            onOpenDisplays = { viewModel.setDisplaySheetOpen(true) },
                            onReconnect = viewModel::reconnect,
                            onSwitchPc = viewModel::openConnectionSheet,
                            onDismiss = viewModel::dismissSettingsSheet,
                            onBack = if (uiState.fromControls) viewModel::openControls else null,
                            updateActions = UpdateActions(
                                onAutoCheckChange = viewModel::setAutoCheckUpdates,
                                onCheckNow = viewModel::checkForUpdates,
                                onDownload = viewModel::downloadUpdate,
                                onCancel = viewModel::cancelUpdateOperation,
                                onInstall = viewModel::installUpdate,
                                onOpenInstallSettings = viewModel::openInstallPermissionSettings,
                                onOpenReleasePage = viewModel::openUpdateReleasePage,
                                onDismissNotice = viewModel::dismissUpdateNotice,
                                onDeleteDownload = viewModel::deleteDownloadedUpdate,
                            ),
                            startOnUpdates = uiState.settingsStartOnUpdates,
                        )
                    }
                }
                if (session != null) DisplayTrialDialog(uiState.displays, viewModel::confirmDisplayChange)
            }
        }
    }
}

// Compose this before the pad so its active drag handler receives Back first.
@androidx.compose.runtime.Composable
internal fun CardBackHandler(
    state: com.pcremote.client.ui.UiState,
    onKeyboardClose: () -> Unit,
    onMediaClose: () -> Unit,
    onDisplayClose: () -> Unit,
    onControlsBack: () -> Unit = {},
    imeVisible: Boolean = WindowInsets.ime.getBottom(LocalDensity.current) > 0,
) {
    val cardOpen = state.isKeyboardSheetOpen || state.isMediaSheetOpen || state.isDisplaySheetOpen ||
        state.isControlsSheetOpen
    BackHandler(enabled = cardOpen && !imeVisible && !state.isSettingsSheetOpen && !state.isConnectionSheetOpen) {
        when {
            state.isKeyboardSheetOpen -> onKeyboardClose()
            state.isMediaSheetOpen -> onMediaClose()
            state.isDisplaySheetOpen -> onDisplayClose()
            state.isControlsSheetOpen -> onControlsBack()
        }
    }
}
