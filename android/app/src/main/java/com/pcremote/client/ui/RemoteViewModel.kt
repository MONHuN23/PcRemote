package com.pcremote.client.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.SettingsStore
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.RemoteTransport
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ConfigMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.ProtocolConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val currentHost: String? = null,
    val currentPort: Int = ProtocolConstants.DEFAULT_WS_PORT,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val isScanning: Boolean = false,
    val sensitivity: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    val naturalScroll: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val isConnectionSheetOpen: Boolean = false,
    val isSettingsSheetOpen: Boolean = false,
    val isKeyboardSheetOpen: Boolean = false,
    /** Bumped each time the PC reports a focused text field: re-shows the soft keyboard. */
    val keyboardFocusRequest: Int = 0,
    val errorMessage: String? = null,
)

class RemoteViewModel(
    private val transport: RemoteTransport,
    private val settingsStore: SettingsStore,
    private val discoverHostsFn: suspend () -> List<DiscoveredHost>,
) : ViewModel() {

    constructor(
        transport: RemoteTransport,
        settingsStore: SettingsStore,
        discoveryClient: UdpDiscoveryClient,
    ) : this(
        transport = transport,
        settingsStore = settingsStore,
        discoverHostsFn = { discoveryClient.discover() },
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var latestSettings: AppSettings = AppSettings()
    private var initialSettingsHandled = false
    private var wasPausedByLifecycle = false
    private var previousConnectionState: ConnectionState = ConnectionState.Disconnected
    private var discoverJob: Job? = null

    /** True while the keyboard sheet is open only because the PC focused a text field. */
    private var keyboardAutoOpened = false

    init {
        observeSettings()
        observeConnectionState()
        observeIncomingMessages()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsStore.settings.collect { settings ->
                latestSettings = settings
                _uiState.update { state ->
                    state.copy(
                        sensitivity = settings.sensitivity,
                        scrollSpeed = settings.scrollSpeed,
                        naturalScroll = settings.naturalScroll,
                        hapticsEnabled = settings.hapticsEnabled,
                        currentHost = settings.lastHost ?: state.currentHost,
                        currentPort = if (settings.lastHost != null) settings.lastPort else state.currentPort,
                    )
                }
                if (!initialSettingsHandled) {
                    initialSettingsHandled = true
                    if (!settings.lastHost.isNullOrBlank()) {
                        _uiState.update { it.copy(isConnectionSheetOpen = false) }
                        transport.connect(settings.lastHost, settings.lastPort, settings.savedPin)
                    } else {
                        _uiState.update { it.copy(isConnectionSheetOpen = true) }
                        discoverHosts()
                    }
                }
            }
        }
    }

    private fun observeConnectionState() {
        viewModelScope.launch {
            transport.connectionState.collect { newState ->
                val wasConnected = previousConnectionState is ConnectionState.Connected
                previousConnectionState = newState

                _uiState.update { state ->
                    when (newState) {
                        is ConnectionState.PinRequired -> state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = true,
                            errorMessage = newState.errorMessage,
                        )

                        is ConnectionState.Connected -> state.copy(
                            connectionState = newState,
                            isConnectionSheetOpen = false,
                            errorMessage = null,
                        )

                        is ConnectionState.ReplacedElsewhere -> state.copy(
                            connectionState = newState,
                            errorMessage = "Session replaced by another device",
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
                        )
                    }
                }

                if (newState is ConnectionState.Connected && !wasConnected) {
                    transport.send(ConfigMessage(sensitivity = _uiState.value.sensitivity))
                }
            }
        }
    }

    private fun observeIncomingMessages() {
        viewModelScope.launch {
            transport.incomingMessages.collect { msg ->
                if (msg is ErrorMessage && msg.code != "AUTH_FAILED") {
                    _uiState.update { it.copy(errorMessage = msg.message) }
                }
                if (msg is FocusMessage) {
                    onRemoteTextFocus(msg.textInput)
                }
            }
        }
    }

    /**
     * The PC says a text field gained (true) or lost (false) focus. Opens the keyboard
     * sheet automatically and closes it again only if it was opened that way, so a
     * sheet the user opened by hand is never yanked away.
     */
    private fun onRemoteTextFocus(textInput: Boolean) {
        val state = _uiState.value
        if (textInput) {
            if (state.connectionState !is ConnectionState.Connected ||
                state.isConnectionSheetOpen || state.isSettingsSheetOpen
            ) {
                return
            }
            if (!state.isKeyboardSheetOpen) keyboardAutoOpened = true
            _uiState.update {
                it.copy(isKeyboardSheetOpen = true, keyboardFocusRequest = it.keyboardFocusRequest + 1)
            }
        } else if (keyboardAutoOpened) {
            keyboardAutoOpened = false
            _uiState.update { it.copy(isKeyboardSheetOpen = false) }
        }
    }

    fun onAppBackground() {
        val current = transport.connectionState.value
        val activeOrRetrying = current is ConnectionState.Connected ||
            current is ConnectionState.Connecting ||
            current is ConnectionState.Authenticating ||
            current is ConnectionState.Reconnecting
        if (activeOrRetrying) {
            wasPausedByLifecycle = true
            transport.disconnect()
        } else {
            wasPausedByLifecycle = false
        }
    }

    fun onAppForeground() {
        if (!wasPausedByLifecycle) return
        wasPausedByLifecycle = false

        val host = latestSettings.lastHost ?: _uiState.value.currentHost
        val port = if (latestSettings.lastHost != null) latestSettings.lastPort else _uiState.value.currentPort
        if (!host.isNullOrBlank()) {
            transport.connect(host, port, latestSettings.savedPin)
        }
    }

    fun discoverHosts() {
        discoverJob?.cancel()
        _uiState.update { it.copy(isScanning = true) }
        discoverJob = viewModelScope.launch {
            try {
                val hosts = discoverHostsFn()
                _uiState.update { it.copy(discoveredHosts = hosts, isScanning = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun connectToHost(
        host: String,
        port: Int = ProtocolConstants.DEFAULT_WS_PORT,
        pin: String? = null,
    ) {
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty() || port !in 1..65535) {
            _uiState.update { it.copy(errorMessage = "Enter a valid host and port (1-65535)") }
            return
        }

        val explicitPin = pin?.trim()?.takeIf { it.isNotEmpty() }
        val effectivePin = explicitPin ?: latestSettings.savedPin
        wasPausedByLifecycle = false

        _uiState.update {
            it.copy(
                currentHost = trimmedHost,
                currentPort = port,
                errorMessage = null,
                isConnectionSheetOpen = false,
            )
        }

        viewModelScope.launch {
            settingsStore.saveLastHost(trimmedHost, port, explicitPin)
        }
        transport.connect(trimmedHost, port, effectivePin)
    }

    fun submitPin(pin: String) {
        val cleanPin = pin.trim()
        if (cleanPin.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter the 4-digit PIN") }
            return
        }
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            settingsStore.savePin(cleanPin)
        }
        transport.submitPin(cleanPin)
    }

    fun disconnect() {
        wasPausedByLifecycle = false
        transport.disconnect()
    }

    fun reconnect() {
        wasPausedByLifecycle = false
        val host = _uiState.value.currentHost ?: latestSettings.lastHost
        val port = _uiState.value.currentPort
        if (!host.isNullOrBlank()) {
            transport.connect(host, port, latestSettings.savedPin)
        } else {
            openConnectionSheet()
        }
    }

    fun openConnectionSheet() {
        _uiState.update { it.copy(isConnectionSheetOpen = true) }
        discoverHosts()
    }

    fun dismissConnectionSheet() {
        _uiState.update { it.copy(isConnectionSheetOpen = false) }
    }

    fun openSettingsSheet() {
        _uiState.update { it.copy(isSettingsSheetOpen = true) }
    }

    fun dismissSettingsSheet() {
        _uiState.update { it.copy(isSettingsSheetOpen = false) }
    }

    fun toggleKeyboardSheet() {
        keyboardAutoOpened = false
        _uiState.update { it.copy(isKeyboardSheetOpen = !it.isKeyboardSheetOpen) }
    }

    fun setKeyboardSheetOpen(open: Boolean) {
        keyboardAutoOpened = false
        _uiState.update { it.copy(isKeyboardSheetOpen = open) }
    }

    fun setSensitivity(value: Float) {
        val clamped = sanitizeScale(value)
        _uiState.update { it.copy(sensitivity = clamped) }
        viewModelScope.launch {
            settingsStore.saveSensitivity(clamped)
        }
        if (transport.connectionState.value is ConnectionState.Connected) {
            transport.send(ConfigMessage(sensitivity = clamped))
        }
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

    fun sendTransportMessage(message: ClientMessage): Boolean = transport.send(message)

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    companion object {
        fun factory(
            transport: RemoteTransport,
            settingsStore: SettingsStore,
            discoveryClient: UdpDiscoveryClient,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(RemoteViewModel::class.java)) {
                    "Unknown ViewModel class: ${modelClass.name}"
                }
                return RemoteViewModel(transport, settingsStore, discoveryClient) as T
            }
        }
    }
}
