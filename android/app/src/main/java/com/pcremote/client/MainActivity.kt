package com.pcremote.client

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pcremote.client.data.DataStoreSettingsStore
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.connection.ConnectionSheet
import com.pcremote.client.ui.connection.SettingsSheet
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MainActivity : ComponentActivity() {

    private val viewModel: RemoteViewModel by viewModels {
        val settingsStore = DataStoreSettingsStore(applicationContext)
        val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = OkHttpWebSocketTransport(scope = transportScope)
        val discoveryClient = UdpDiscoveryClient()
        RemoteViewModel.factory(
            transport = transport,
            settingsStore = settingsStore,
            discoveryClient = discoveryClient,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    viewModel.onAppForeground()
                }

                override fun onStop(owner: LifecycleOwner) {
                    viewModel.onAppBackground()
                }
            },
        )

        setContent {
            PcRemoteTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    TouchpadScreen(
                        uiState = uiState,
                        onOpenConnectionSheet = viewModel::openConnectionSheet,
                        onOpenSettingsSheet = viewModel::openSettingsSheet,
                        onToggleKeyboard = viewModel::toggleKeyboardSheet,
                        onSendMessage = viewModel::sendTransportMessage,
                        onToggleMedia = viewModel::toggleMediaSheet,
                        onToggleDisplays = viewModel::toggleDisplaySheet,
                    )

                    if (uiState.isDisplaySheetOpen) {
                        DisplaySheet(
                            state = uiState.displays,
                            hapticsEnabled = uiState.hapticsEnabled,
                            onJump = viewModel::jumpToDisplay,
                            onLock = viewModel::setDisplayLock,
                            onRename = viewModel::renameDisplay,
                            onClose = { viewModel.setDisplaySheetOpen(false) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }

                    if (uiState.isMediaSheetOpen) {
                        MediaSheet(
                            media = uiState.media,
                            hapticsEnabled = uiState.hapticsEnabled,
                            onCommand = viewModel::sendMediaCommand,
                            onVolume = { action -> viewModel.sendTransportMessage(MediaMessage(action)) },
                            onSelectSession = viewModel::selectMediaSession,
                            onClose = { viewModel.setMediaSheetOpen(false) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }

                    if (uiState.isKeyboardSheetOpen) {
                        KeyboardSheet(
                            hapticsEnabled = uiState.hapticsEnabled,
                            onSendMessage = viewModel::sendTransportMessage,
                            onClose = { viewModel.setKeyboardSheetOpen(false) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                            focusRequest = uiState.keyboardFocusRequest,
                        )
                    }

                    if (uiState.isConnectionSheetOpen) {
                        ConnectionSheet(
                            uiState = uiState,
                            onRescan = viewModel::discoverHosts,
                            onConnectToHost = viewModel::connectToHost,
                            onSubmitPin = viewModel::submitPin,
                            onDisconnect = viewModel::disconnect,
                            onDismiss = viewModel::dismissConnectionSheet,
                        )
                    }

                    if (uiState.isSettingsSheetOpen) {
                        SettingsSheet(
                            uiState = uiState,
                            onSensitivityChange = viewModel::setSensitivity,
                            onScrollSpeedChange = viewModel::setScrollSpeed,
                            onNaturalScrollChange = viewModel::setNaturalScroll,
                            onHapticsEnabledChange = viewModel::setHapticsEnabled,
                            onKeyboardPopupModeChange = viewModel::setKeyboardPopupMode,
                            onOpenDisplays = { viewModel.setDisplaySheetOpen(true) },
                            onReconnect = viewModel::reconnect,
                            onSwitchPc = viewModel::openConnectionSheet,
                            onDismiss = viewModel::dismissSettingsSheet,
                        )
                    }
                }
            }
        }
    }
}
