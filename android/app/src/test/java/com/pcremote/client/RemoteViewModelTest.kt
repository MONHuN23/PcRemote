package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ConfigMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusIntent
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.GetDisplaysMessage
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.ui.RemoteViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val storesToClear = mutableListOf<ViewModelStore>()

    private fun createViewModel(
        transport: LoopbackMockTransport = LoopbackMockTransport(),
        settingsStore: InMemorySettingsStore = InMemorySettingsStore(),
        discoverFn: suspend () -> List<DiscoveredHost> = { emptyList() },
    ): RemoteViewModel {
        val store = ViewModelStore()
        storesToClear += store
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return RemoteViewModel(transport, settingsStore, discoverFn) as T
            }
        }
        return ViewModelProvider(store, factory)[RemoteViewModel::class.java]
    }

    private fun runPending() {
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
    }

    @After
    fun tearDown() {
        storesToClear.forEach { it.clear() }
        storesToClear.clear()
    }

    @Test
    fun startupWithSavedLastHost_autoConnectsDirectlyAndSendsConfig() {
        val transport = LoopbackMockTransport(mockAuthRequired = false, mockHostname = "TV-PC")
        val settings = InMemorySettingsStore(
            AppSettings(
                lastHost = "192.168.1.100",
                lastPort = 9876,
                sensitivity = 1.6f,
            ),
        )
        var discoveryCalled = false
        val vm = createViewModel(transport, settings) {
            discoveryCalled = true
            emptyList()
        }

        runPending()

        val state = vm.uiState.value
        assertFalse(state.isConnectionSheetOpen)
        assertFalse(discoveryCalled)
        assertEquals("192.168.1.100", state.currentHost)
        assertEquals(9876, state.currentPort)
        assertEquals(ConnectionState.Connected("TV-PC", "mock-session-1"), state.connectionState)
        assertEquals(
            listOf(
                ConfigMessage(sensitivity = 1.6f, keyboardPopupMode = KeyboardPopupMode.SMART),
                GetDisplaysMessage,
            ),
            transport.getSentMessages(),
        )
    }

    @Test
    fun startupWithoutSavedHost_opensConnectionSheetAndDiscoversHosts() {
        val discovered = listOf(
            DiscoveredHost("192.168.1.25", 9876, "LIVINGROOM-PC", authRequired = true),
            DiscoveredHost("192.168.1.26", 9876, "OFFICE-PC", authRequired = false),
        )
        val transport = LoopbackMockTransport()
        val settings = InMemorySettingsStore(AppSettings(lastHost = null))

        val vm = createViewModel(transport, settings) { discovered }
        runPending()

        val state = vm.uiState.value
        assertTrue(state.isConnectionSheetOpen)
        assertFalse(state.isScanning)
        assertEquals(discovered, state.discoveredHosts)
        assertEquals(ConnectionState.Disconnected, state.connectionState)
    }

    @Test
    fun wrongPinAndClose4001_opensSheetWithErrorAndSubmitPinRecovers() {
        val transport = LoopbackMockTransport(
            mockAuthRequired = true,
            mockExpectedPin = "4829",
            mockHostname = "TV-PC",
        )
        val settings = InMemorySettingsStore(
            AppSettings(lastHost = "192.168.1.100", lastPort = 9876, savedPin = "0000"),
        )
        val vm = createViewModel(transport, settings)
        runPending()

        // Initial wrong PIN opens sheet with error
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        assertEquals(ConnectionState.PinRequired("TV-PC", "Wrong PIN"), vm.uiState.value.connectionState)
        assertEquals("Wrong PIN", vm.uiState.value.errorMessage)

        // Simulate 4001 close
        transport.simulateCloseCode(ProtocolConstants.CLOSE_AUTH_FAILED)
        runPending()
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        assertEquals("Authentication failed", vm.uiState.value.errorMessage)

        // Submit correct PIN -> persists PIN, connects, closes sheet, sends ConfigMessage
        vm.submitPin("4829")
        runPending()
        assertEquals("4829", settings.current.savedPin)
        assertFalse(vm.uiState.value.isConnectionSheetOpen)
        assertNull(vm.uiState.value.errorMessage)
        assertEquals(ConnectionState.Connected("TV-PC", "mock-session-1"), vm.uiState.value.connectionState)
        assertTrue(transport.getSentMessages().contains(ConfigMessage(1.0f, KeyboardPopupMode.SMART)))
    }

    @Test
    fun closeCode4002_setsReplacedElsewhereStateAndMessage() {
        val transport = LoopbackMockTransport()
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
        val vm = createViewModel(transport, settings)
        runPending()

        transport.simulateCloseCode(ProtocolConstants.CLOSE_SESSION_REPLACED)
        runPending()

        assertEquals(ConnectionState.ReplacedElsewhere, vm.uiState.value.connectionState)
        assertEquals("Session replaced by another device", vm.uiState.value.errorMessage)
    }

    @Test
    fun connectToHost_validatesPersistsAndConnects() {
        val transport = LoopbackMockTransport(mockAuthRequired = false, mockHostname = "MANUAL-PC")
        val settings = InMemorySettingsStore(AppSettings(lastHost = null))
        val vm = createViewModel(transport, settings)
        runPending()

        vm.connectToHost("   ", 9876, null)
        runPending()
        assertEquals("Enter a valid host and port (1-65535)", vm.uiState.value.errorMessage)

        vm.connectToHost("192.168.1.77", 0, null)
        runPending()
        assertEquals("Enter a valid host and port (1-65535)", vm.uiState.value.errorMessage)

        vm.connectToHost("  192.168.1.77  ", 9876, " 1234 ")
        runPending()

        assertEquals("192.168.1.77", settings.current.lastHost)
        assertEquals(9876, settings.current.lastPort)
        assertEquals("1234", settings.current.savedPin)
        assertFalse(vm.uiState.value.isConnectionSheetOpen)
        assertNull(vm.uiState.value.errorMessage)
        assertEquals(ConnectionState.Connected("MANUAL-PC", "mock-session-1"), vm.uiState.value.connectionState)
    }

    @Test
    fun lifecycleBackgroundAndForeground_disconnectsAndReconnectsOnlyWhenPausedByLifecycle() {
        val transport = LoopbackMockTransport(mockHostname = "TV-PC")
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100", savedPin = "4829"))
        val vm = createViewModel(transport, settings)
        runPending()
        assertEquals(ConnectionState.Connected("TV-PC", "mock-session-1"), vm.uiState.value.connectionState)

        vm.onAppBackground()
        runPending()
        assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)

        vm.onAppForeground()
        runPending()
        assertEquals(ConnectionState.Connected("TV-PC", "mock-session-1"), vm.uiState.value.connectionState)

        // Explicit disconnect should NOT auto-reconnect on foreground
        vm.disconnect()
        runPending()
        vm.onAppBackground()
        vm.onAppForeground()
        runPending()
        assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
    }

    @Test
    fun setSensitivity_clampsAndSendsConfigOnlyWhenConnected() {
        val transport = LoopbackMockTransport()
        val settings = InMemorySettingsStore(AppSettings(lastHost = null))
        val vm = createViewModel(transport, settings)
        runPending()

        // Disconnected: updates state & persists, does not send ConfigMessage
        vm.setSensitivity(0.1f)
        runPending()
        assertEquals(0.5f, vm.uiState.value.sensitivity, 0.0001f)
        assertEquals(0.5f, settings.current.sensitivity, 0.0001f)
        assertTrue(transport.getSentMessages().isEmpty())

        // Connect -> sends initial ConfigMessage(0.5f)
        vm.connectToHost("192.168.1.100")
        runPending()
        transport.clearSentMessages()

        // Connected: clamps upper bound to 2.5f and sends ConfigMessage(2.5f)
        vm.setSensitivity(5.0f)
        runPending()
        assertEquals(2.5f, vm.uiState.value.sensitivity, 0.0001f)
        assertEquals(2.5f, settings.current.sensitivity, 0.0001f)
        assertEquals(listOf(ConfigMessage(2.5f, KeyboardPopupMode.SMART)), transport.getSentMessages())

        // Scroll speed, natural scroll, haptics, and non-auth server error
        vm.setScrollSpeed(3.0f)
        vm.setNaturalScroll(false)
        vm.setHapticsEnabled(false)
        transport.simulateServerMessage(ErrorMessage("INVALID_PAYLOAD", "Bad key"))
        runPending()
        assertEquals(2.5f, vm.uiState.value.scrollSpeed, 0.0001f)
        assertFalse(vm.uiState.value.naturalScroll)
        assertFalse(vm.uiState.value.hapticsEnabled)
        assertEquals("Bad key", vm.uiState.value.errorMessage)
    }

    private var fakeNowMs = 100_000L

    private fun connectedViewModel(
        transport: LoopbackMockTransport,
        settings: InMemorySettingsStore = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100")),
    ): RemoteViewModel {
        val vm = createViewModel(transport, settings)
        vm.clockMs = { fakeNowMs }
        runPending()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        return vm
    }

    @Test
    fun pcTextFieldFocus_opensKeyboardSheetAndClosesItWhenFocusLeaves() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertEquals(1, vm.uiState.value.keyboardFocusRequest)

        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertEquals(2, vm.uiState.value.keyboardFocusRequest)

        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
    }

    @Test
    fun pcFocusLeavingTextField_neverClosesManuallyOpenedKeyboard() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)

        vm.toggleKeyboardSheet()
        transport.simulateServerMessage(FocusMessage(textInput = true))
        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)

        // Auto-opened, then the user closes it by hand: a later "false" changes nothing,
        // and the next focused field opens it again (once the re-open cooldown is over).
        vm.setKeyboardSheetOpen(false)
        fakeNowMs += RemoteViewModel.KEYBOARD_REOPEN_COOLDOWN_MS
        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        vm.setKeyboardSheetOpen(false)
        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        fakeNowMs += RemoteViewModel.KEYBOARD_REOPEN_COOLDOWN_MS
        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
    }

    @Test
    fun pcTextFieldFocus_ignoredWhileOtherSheetsOpen() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)

        vm.openSettingsSheet()
        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertEquals(0, vm.uiState.value.keyboardFocusRequest)
    }

    // ---- M5.1 smart auto-keyboard: Off / Manual / Smart -------------------------------

    private val hint = FocusMessage(textInput = true, intent = FocusIntent.HINT)
    private val open = FocusMessage(textInput = true, intent = FocusIntent.OPEN)
    private val gone = FocusMessage(textInput = false)

    @Test
    fun smartMode_opensOnlyForOpenIntent_hintShowsBadge() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        assertEquals(KeyboardPopupMode.SMART, vm.uiState.value.keyboardPopupMode)

        // ChatGPT sidebar button: the page focused the prompt box by script
        transport.simulateServerMessage(hint)
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertTrue(vm.uiState.value.showKeyboardHint)

        transport.simulateServerMessage(gone)
        runPending()
        assertFalse(vm.uiState.value.showKeyboardHint)

        // A real click into the field
        transport.simulateServerMessage(open)
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.showKeyboardHint) // no dot while the sheet is open

        // A hint while the auto-opened sheet is open changes nothing; "false" closes it
        transport.simulateServerMessage(hint)
        transport.simulateServerMessage(gone)
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // Unknown future intent values are treated like a hint
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = "maybe"))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertTrue(vm.uiState.value.showKeyboardHint)
    }

    @Test
    fun manualMode_neverOpensButShowsBadge_andTellsThePc() {
        val transport = LoopbackMockTransport()
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
        val vm = connectedViewModel(transport, settings)
        transport.clearSentMessages()

        vm.setKeyboardPopupMode(KeyboardPopupMode.MANUAL)
        runPending()
        assertEquals(KeyboardPopupMode.MANUAL, settings.current.keyboardPopupMode)
        assertEquals(listOf(ConfigMessage(1.0f, KeyboardPopupMode.MANUAL)), transport.getSentMessages())

        transport.simulateServerMessage(open)
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertTrue(vm.uiState.value.showKeyboardHint)

        vm.toggleKeyboardSheet() // the user taps the glowing Keyboard button
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.showKeyboardHint)
        transport.simulateServerMessage(gone)
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen) // opened by hand: stays open
    }

    @Test
    fun disabledMode_ignoresFocusCompletely() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(hint)
        runPending()
        assertTrue(vm.uiState.value.showKeyboardHint)

        transport.clearSentMessages()
        vm.setKeyboardPopupMode(KeyboardPopupMode.DISABLED)
        runPending()
        assertEquals(listOf(ConfigMessage(1.0f, KeyboardPopupMode.DISABLED)), transport.getSentMessages())
        assertFalse(vm.uiState.value.showKeyboardHint) // the dot goes away at once

        transport.simulateServerMessage(open) // e.g. an older PcRemote that doesn't know modes
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.showKeyboardHint)
    }

    @Test
    fun savedMode_isSentWithTheFirstConfig() {
        val transport = LoopbackMockTransport()
        val settings = InMemorySettingsStore(
            AppSettings(lastHost = "192.168.1.100", keyboardPopupMode = KeyboardPopupMode.MANUAL),
        )
        val vm = connectedViewModel(transport, settings)
        assertEquals(KeyboardPopupMode.MANUAL, vm.uiState.value.keyboardPopupMode)
        assertEquals(
            listOf(ConfigMessage(1.0f, KeyboardPopupMode.MANUAL), GetDisplaysMessage),
            transport.getSentMessages(),
        )
    }

    @Test
    fun smartMode_cooldownAfterUserClosedKeyboard() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)

        transport.simulateServerMessage(open)
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)

        vm.setKeyboardSheetOpen(false) // user closes it
        fakeNowMs += RemoteViewModel.KEYBOARD_REOPEN_COOLDOWN_MS - 100
        transport.simulateServerMessage(open)
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen) // too soon: dot only
        assertTrue(vm.uiState.value.showKeyboardHint)

        fakeNowMs += 200
        transport.simulateServerMessage(open)
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)

        // The toggle button counts as closing too
        vm.toggleKeyboardSheet()
        transport.simulateServerMessage(open)
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
    }

    @Test
    fun disconnect_clearsKeyboardHint() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateServerMessage(hint)
        runPending()
        assertTrue(vm.uiState.value.showKeyboardHint)
        transport.simulateNetworkDrop()
        runPending()
        assertFalse(vm.uiState.value.showKeyboardHint)
    }
}
