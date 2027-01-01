package com.pcremote.client

import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.data.transport.RemoteTarget
import com.pcremote.client.data.RemoteEndpoint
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
import com.pcremote.client.ui.connection.TAKEN_OVER
import com.pcremote.client.ui.PhoneClipboard
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.ClipboardGetMessage
import com.pcremote.client.protocol.ClipboardSetMessage
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionMessage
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

    @Test
    fun onlySaveAuthenticatedEndpointAndIsolateSessionActions() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockSessionId = "A")
        val store = InMemorySettingsStore(AppSettings(lastHost = "a", savedPin = "1234"))
        val vm = createViewModel(link, store)
        runPending()
        assertFalse(vm.uiState.value.dragLockEnabled)
        assertEquals("1234", link.lastConnectedPin)
        vm.connectToHost("a", 9888)
        runPending()
        assertNull(link.lastConnectedPin)
        vm.connectToHost("b")
        runPending()
        assertNull(link.lastConnectedPin)
        vm.submitPin("1111")
        runPending()
        vm.setDragLock(true)
        runPending()
        assertEquals("b", vm.uiState.value.currentHost)
        assertEquals("a", store.current.lastHost)
        assertEquals("1234", store.current.savedPin)
        val relaunched = LoopbackMockTransport(mockAuthRequired = true)
        createViewModel(relaunched, store)
        runPending()
        assertEquals("a", relaunched.lastConnectedHost)
        assertEquals("1234", relaunched.lastConnectedPin)
        link.mockSessionId = "B"
        vm.submitPin("1234")
        runPending()
        assertEquals("b", store.current.lastHost)
        assertTrue(store.current.dragLockEnabled)
        link.clearSentMessages()
        link.mockAuthRequired = false
        link.mockSessionId = "C"
        vm.connectToHost(" c ")
        runPending()
        assertNull(link.lastConnectedPin)
        assertNull(store.current.savedPin)
        assertEquals("c", store.current.lastHost)
        assertFalse(vm.sendTransportMessage(KeyMessage("a"), "B"))
        assertEquals(
            listOf(ConfigMessage(1f, KeyboardPopupMode.SMART), GetDisplaysMessage, MediaSessionMessage(MediaSessionAction.QUERY, browser = true)),
            link.getSentMessages(),
        )
        vm.releaseFailed("B")
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        vm.releaseFailed("C")
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
    }

    private class FakePhone : PhoneClipboard {
        var active = true
        var reads = 0
        val writes = mutableListOf<String>()
        override fun focused() = active
        override fun read(): String {
            reads++
            return "a\r\n🎬"
        }
        override fun write(text: String) { writes += text }
    }

    @Test
    fun clipboardOneShotRejectsLateUnfocusedAndInvalidReplies() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockClipboard = true, mockSessionId = "a")
        val vm = createViewModel(link)
        val phone = FakePhone()
        runPending()
        vm.connectToHost("test", pin = "1234")
        runPending()
        vm.toggleKeyboardSheet()
        assertTrue(vm.uiState.value.dragLockEnabled)
        link.clearSentMessages()
        vm.transfer(true, "wrong", phone)
        assertEquals(0, phone.reads)
        vm.transfer(true, "a", phone)
        vm.transfer(true, "a", phone)
        assertEquals(1, phone.reads)
        val set = link.getSentMessages().single() as ClipboardSetMessage
        assertEquals("a\n🎬", set.text)
        assertNull(vm.uiState.value.transferFeedback)
        fun reply(id: String, text: String?) {
            link.simulateServerMessage(ClipboardResultMessage(id, "ok", text))
            runPending()
        }
        reply(set.requestId, null)
        assertEquals("Copied to PC clipboard", vm.uiState.value.transferFeedback)
        fun get(): String {
            vm.transfer(false, "a", phone)
            return (link.getSentMessages().last() as ClipboardGetMessage).requestId
        }
        val id = get()
        reply("wrong", "no")
        reply(id, "yes")
        reply(id, "duplicate")
        reply(get(), "bad\u0000")
        val unfocused = get()
        phone.active = false
        reply(unfocused, "hidden")
        phone.active = true
        val late = get()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(3001)
        reply(late, "late")
        val closed = get()
        vm.toggleKeyboardSheet()
        reply(closed, "closed")
        vm.toggleKeyboardSheet()
        val replaced = get()
        link.simulateServerMessage(AuthOkMessage("b", true))
        runPending()
        reply(replaced, "replaced")
        assertEquals(listOf("yes"), phone.writes)
        assertFalse(vm.uiState.value.transferBusy)
        vm.transfer(false, "b", phone)
        link.simulateServerMessage(ErrorMessage("UNKNOWN_TYPE", "clipboard_get"))
        runPending()
        assertFalse(vm.uiState.value.clipboardAvailable)
        assertFalse(vm.uiState.value.transferBusy)
    }

    @Test
    fun lockedDropAndDraftProtectFocus() {
        val link = LoopbackMockTransport()
        val vm = createViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "pc")))
        runPending()
        var now = 100L
        vm.clockMs = { now }
        fun focus(value: Boolean) {
            link.simulateServerMessage(FocusMessage(value))
            runPending()
        }
        vm.dragLockChanged(true)
        focus(true)
        assertTrue(vm.uiState.value.showKeyboardHint)
        vm.dragLockChanged(false)
        focus(true)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        now += 1500
        focus(true)
        vm.protectDraft = true
        focus(false)
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
    }

    @Test
    fun lifecycleReleasesBeforeDisconnectAndCancelsClipboard() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockClipboard = true, mockSessionId = "a")
        val vm = createViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "pc", savedPin = "1234")))
        val phone = FakePhone()
        runPending()
        vm.toggleKeyboardSheet()
        vm.transfer(false, "a", phone)
        val pending = link.getSentMessages().last() as ClipboardGetMessage
        var held = true
        vm.resetPad = { flush ->
            assertFalse(flush)
            if (held) {
                held = false
                assertTrue(vm.sendTransportMessage(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP), "a"))
            }
        }
        vm.onAppBackground()
        assertFalse(vm.uiState.value.transferBusy)
        assertFalse(held)
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
        link.mockSessionId = "b"
        vm.onAppForeground()
        runPending()
        link.simulateServerMessage(ClipboardResultMessage(pending.requestId, "ok", "stale"))
        runPending()
        assertTrue(phone.writes.isEmpty())
        assertEquals(1, link.getSentMessages().filterIsInstance<MouseButtonMessage>().size)
        vm.transfer(true, "b", phone)
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(3001)
        assertEquals("Transfer unconfirmed", vm.uiState.value.transferFeedback)
        assertEquals(1, phone.reads)
    }

    @After
    fun tearDown() {
        storesToClear.forEach { it.clear() }
        storesToClear.clear()
    }

    @Test
    fun backgroundBeforeSettingsDoesNotStartConnectionOrPolling() {
        val link = LoopbackMockTransport()
        val vm = createViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "pc")))
        vm.onAppBackground()
        runPending()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(30_000)
        println("30 s in background: ${link.connectCount} connections, ${link.getSentMessages().size} sends")
        assertEquals(0, link.connectCount)
        assertTrue(link.getSentMessages().isEmpty())
        vm.onAppForeground()
        runPending()
        assertEquals(1, link.connectCount)
        assertEquals("pc", link.lastConnectedHost)
        storesToClear.single().clear()
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
    }

    @Test
    fun backgroundBeforeSettingsDefersDiscoveryUntilForeground() {
        var scans = 0
        val vm = createViewModel { scans++; emptyList() }
        vm.onAppBackground()
        runPending()
        assertEquals(0, scans)
        vm.onAppForeground()
        runPending()
        vm.onAppForeground()
        runPending()
        assertEquals(1, scans)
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
                MediaSessionMessage(MediaSessionAction.QUERY, browser = true),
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
        assertEquals(ConnectionState.Connected("TV-PC", "mock-session-1", true), vm.uiState.value.connectionState)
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
        assertEquals(TAKEN_OVER, vm.uiState.value.errorMessage)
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
        assertEquals(ConnectionState.NoPinConfirmation("MANUAL-PC"), vm.uiState.value.connectionState)
        vm.acceptNoPin()
        runPending()

        assertEquals("192.168.1.77", settings.current.lastHost)
        assertEquals(9876, settings.current.lastPort)
        assertNull(settings.current.savedPin)
        assertFalse(vm.uiState.value.isConnectionSheetOpen)
        assertNull(vm.uiState.value.errorMessage)
        assertEquals(ConnectionState.Connected("MANUAL-PC", "mock-session-1"), vm.uiState.value.connectionState)
    }

    @Test
    fun lifecycleBackgroundAndForeground_disconnectsAndReconnectsOnlyWhenPausedByLifecycle() {
        val transport = LoopbackMockTransport(mockHostname = "TV-PC")
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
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
            listOf(ConfigMessage(1.0f, KeyboardPopupMode.MANUAL), GetDisplaysMessage, MediaSessionMessage(MediaSessionAction.QUERY, browser = true)),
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

    @Test
    fun scanFailureClearsOnRetryAndChallengeSupersedesSettings() {
        var fail = true
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "0007")
        val vm = createViewModel(link, discoverFn = {
            if (fail) error("network")
            listOf(DiscoveredHost("pc", 9876, "PC", false))
        })
        runPending()
        assertTrue(vm.uiState.value.scanFailed)
        fail = false
        vm.discoverHosts()
        runPending()
        assertFalse(vm.uiState.value.scanFailed)
        vm.openSettingsSheet()
        vm.connectToHost("pc")
        runPending()
        assertFalse(vm.uiState.value.isSettingsSheetOpen)
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        vm.submitPin("１２３４")
        runPending()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)
        vm.submitPin("0007")
        runPending()
        assertFalse(vm.uiState.value.isConnectionSheetOpen)
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
    }

    @Test
    fun allPanelTransitionsAreExclusiveAndEndpointSwitchClearsThem() {
        val vm = createViewModel()
        runPending()
        vm.dismissConnectionSheet()
        val open = listOf<() -> Unit>({ vm.setKeyboardSheetOpen(true) }, { vm.setMediaSheetOpen(true) },
            { vm.setDisplaySheetOpen(true) })
        fun panels() = vm.uiState.value.run { listOf(isKeyboardSheetOpen, isMediaSheetOpen, isDisplaySheetOpen) }
        for (from in open.indices) for (to in open.indices) {
            open[from]()
            open[to]()
            val expected = open.indices.map { it == to }
            assertEquals(expected, panels())
            vm.openSettingsSheet()
            vm.dismissSettingsSheet()
            assertEquals(expected, panels())
            vm.openConnectionSheet()
            vm.dismissConnectionSheet()
            assertEquals(expected, panels())
        }
        vm.connectToHost("another")
        runPending()
        assertEquals(List(3) { false }, panels())
    }

    // -- remote route (Tailscale) ---------------------------------------------------------

    private val home = AppSettings(lastHost = "192.168.1.5", lastHostname = "TV-PC", savedPin = "1111")
    private val paired = RemoteEndpoint("100.64.0.1", 9876, "2222", "100.64.0.1", "TV-PC")

    @Test
    fun remote_isPairedSeparatelyAndNoPinCrossesOver() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "1111", mockHostname = "TV-PC")
        val store = InMemorySettingsStore(home)
        val vm = createViewModel(link, store)
        runPending()
        assertNull(link.lastRemote)

        link.mockRemoteIp = "100.64.0.1"
        vm.connectToHost("TV-PC.example.ts.net")
        runPending()
        assertEquals("tv-pc.example.ts.net", link.lastConnectedHost)
        assertEquals(RemoteTarget(), link.lastRemote)
        assertNull(link.lastConnectedPin)
        assertEquals("100.64.0.1", vm.uiState.value.remoteIp)
        assertNull(store.current.remote)

        vm.submitPin("1111") // the PC has one PIN; the phone still keeps two entries
        runPending()
        assertTrue(vm.uiState.value.onRemote)
        assertEquals(RemoteEndpoint("tv-pc.example.ts.net", 9876, "1111", "100.64.0.1", "TV-PC"), store.current.remote)
        assertEquals(home.copy(remote = store.current.remote, useRemote = true), store.current)

        // Reconnects stay bound to what was paired.
        vm.reconnect()
        assertEquals(RemoteTarget("100.64.0.1", "TV-PC"), link.lastRemote)
        assertEquals("1111", link.lastConnectedPin)

        link.mockSessionId = "s2"
        vm.selectRoute(remote = false)
        runPending()
        assertEquals("192.168.1.5", link.lastConnectedHost)
        assertNull(link.lastRemote)
        assertFalse(store.current.useRemote)
        assertEquals("tv-pc.example.ts.net", store.current.remote?.host)
    }

    @Test
    fun remote_eachEndpointGetsOnlyItsOwnPin() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "none")
        val vm = createViewModel(link, InMemorySettingsStore(home.copy(remote = paired, useRemote = true)))
        runPending()
        assertEquals("100.64.0.1" to "2222", link.lastConnectedHost to link.lastConnectedPin) // the last used route
        vm.selectRoute(remote = false)
        assertEquals("192.168.1.5" to "1111", link.lastConnectedHost to link.lastConnectedPin)
        vm.selectRoute(remote = true)
        assertEquals("100.64.0.1" to "2222", link.lastConnectedHost to link.lastConnectedPin)
        assertEquals(RemoteTarget("100.64.0.1", "TV-PC"), link.lastRemote)
        for ((host, port) in listOf("100.64.0.1" to 9880, "100.64.0.2" to 9876, "tv-pc.example.ts.net" to 9876)) {
            vm.connectToHost(host, port)
            assertNull(host, link.lastConnectedPin)
            assertEquals(RemoteTarget(), link.lastRemote)
        }
    }

    @Test
    fun remote_addressSavedByAnOlderVersionIsPairedAgain() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "1111")
        val store = InMemorySettingsStore(AppSettings(lastHost = "100.101.102.103", savedPin = "1111"))
        val vm = createViewModel(link, store)
        runPending()
        assertEquals(RemoteTarget(), link.lastRemote)
        assertNull(link.lastConnectedPin)
        assertNull(vm.uiState.value.localHost)
        vm.submitPin("1111")
        runPending()
        assertEquals("100.101.102.103", store.current.remote?.host)
        assertNull(store.current.lastHost)
        assertNull(store.current.savedPin)
        assertFalse(store.current.dragLockEnabled) // still not a new install
    }

    @Test
    fun remote_badAddressesAreExplained() {
        val link = LoopbackMockTransport()
        val vm = createViewModel(link, InMemorySettingsStore(AppSettings()))
        runPending()
        for (bad in listOf("fd7a:115c:a1e0::1", "pc.ts.net")) {
            vm.clearError()
            vm.connectToHost(bad)
            assertTrue(vm.uiState.value.errorMessage!!.contains("100.x.y.z"))
        }
        assertNull(link.lastConnectedHost)
    }

    @Test
    fun remote_failuresOpenTheSheetAndComingBackTriesAgain() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "2222")
        link.mockRouteProblem = RouteProblem.VPN_OFF
        val vm = createViewModel(link, InMemorySettingsStore(home.copy(remote = paired, useRemote = true)))
        runPending()
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        assertEquals(RouteProblem.VPN_OFF.help, vm.uiState.value.errorMessage)
        // Off to the Tailscale app and back.
        vm.onAppBackground()
        runPending()
        link.mockRouteProblem = null
        vm.onAppForeground()
        runPending()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        assertEquals("100.64.0.1", link.lastConnectedHost)

        for (final in listOf(RouteProblem.REFUSED, RouteProblem.ADDRESS_CHANGED, RouteProblem.PIN_OFF)) {
            link.simulateRouteProblem(final)
            runPending()
            vm.onAppBackground()
            vm.onAppForeground()
            runPending()
            assertEquals(ConnectionState.RouteFailed(final), vm.uiState.value.connectionState)
        }
    }

    @Test
    fun remote_lostPcIsNotSearchedAtHomeAndDiscoveryListsHomeOnly() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "2222")
        var scans = 0
        val vm = createViewModel(link, InMemorySettingsStore(home.copy(remote = paired, useRemote = true))) {
            scans++
            listOf(DiscoveredHost("192.168.1.9", 9876, "TV-PC", true), DiscoveredHost("100.64.0.1", 9876, "TV-PC", true))
        }
        runPending()
        link.simulateState(ConnectionState.Unreachable)
        runPending()
        assertEquals(0, scans)
        assertNull(vm.uiState.value.movedHost)
        vm.discoverHosts()
        runPending()
        assertEquals(listOf("192.168.1.9"), vm.uiState.value.discoveredHosts.map { it.host })
    }

    @Test
    fun remote_forgetGoesBackToTheHomePc() {
        val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "2222")
        val store = InMemorySettingsStore(home.copy(remote = paired, useRemote = true))
        val vm = createViewModel(link, store)
        runPending()
        vm.forgetPc(paired.host, paired.port)
        runPending()
        assertEquals(home, store.current)
        assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
        assertEquals("192.168.1.5", vm.uiState.value.currentHost)
        assertFalse(vm.uiState.value.onRemote)
        vm.reconnect()
        assertEquals("192.168.1.5" to "1111", link.lastConnectedHost to link.lastConnectedPin)
        assertNull(link.lastRemote)

        // Forgetting while the home PC is in use disturbs nothing.
        val used = InMemorySettingsStore(home.copy(remote = paired))
        link.mockExpectedPin = "1111"
        val other = createViewModel(link, used)
        runPending()
        other.forgetPc(paired.host, paired.port)
        runPending()
        assertTrue(other.uiState.value.connectionState is ConnectionState.Connected)
        assertNull(used.current.remote)
    }

    @Test
    fun remote_displaySetupFollowsThePcsPermission() {
        val link = LoopbackMockTransport()
        val vm = createViewModel(link, InMemorySettingsStore(home.copy(savedPin = null)))
        runPending()
        link.clearSentMessages()
        val tv = DisplayInfo("tv", "TV", 0, 0, 1920, 1080)
        link.simulateServerMessage(DisplaysMessage(true, listOf(tv), canSwitch = false))
        runPending()
        assertFalse(vm.uiState.value.displays.canSwitch)
        assertFalse(vm.switchDisplays("extend_all"))
        assertTrue(link.getSentMessages().isEmpty())
        link.simulateServerMessage(DisplaysMessage(true, listOf(tv)))
        runPending()
        assertTrue(vm.switchDisplays("extend_all"))
    }
}
