package com.pcremote.client

import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.FocusIntent
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MediaSessionMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.SetAppVolumeMessage
import com.pcremote.client.ui.RemoteViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaPolishTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private var nowMs = 1_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        nowMs = 1_000L
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun runPending() = scope.runCurrent()

    private fun advance(ms: Long) {
        nowMs += ms
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    private fun connectedVm(
        transport: LoopbackMockTransport = LoopbackMockTransport(),
        settings: AppSettings = AppSettings(lastHost = "192.168.1.100"),
    ): Pair<RemoteViewModel, InMemorySettingsStore> {
        val store = InMemorySettingsStore(settings)
        val vm = RemoteViewModel(transport, store) { emptyList() }
        vm.clockMs = { nowMs }
        runPending()
        return vm to store
    }

    private fun sess(
        id: String,
        app: String = "Brave",
        status: String = "playing",
        canJump: Boolean = true,
        underCursor: Boolean = false,
        current: Boolean = false,
        appVolume: Int? = 42,
        displayId: String? = "tv",
        displayName: String? = "TCL TV",
    ) = MediaSessionInfo(
        id = id, app = app, title = "Video $id", status = status,
        canPlayPause = true, canJump = canJump, underCursor = underCursor,
        current = current, appVolume = appVolume, displayId = displayId, displayName = displayName,
    )

    @Test
    fun protocolRoundTripsNewOptionalFieldsAndIgnoresUnknown() {
        val oldJson = """{"type":"media_state","available":true,"target":"chrome.exe","result":null,"sessions":[{"id":"chrome.exe","app":"Chrome","status":"playing"}]}"""
        val old = ProtocolJson.decodeFromString<ServerMessage>(oldJson) as MediaStateMessage
        assertFalse(old.sessions[0].underCursor)
        assertNull(old.sessions[0].displayId)
        assertNull(old.sessions[0].displayName)

        val newJson = """{"type":"media_state","available":true,"target":"brave.exe","result":null,"sessions":[{"id":"brave.exe","app":"Brave","status":"playing","under_cursor":true,"display_id":"d1","display_name":"TCL TV","future_field":123}]}"""
        val newer = ProtocolJson.decodeFromString<ServerMessage>(newJson) as MediaStateMessage
        assertTrue(newer.sessions[0].underCursor)
        assertEquals("d1", newer.sessions[0].displayId)
        assertEquals("TCL TV", newer.sessions[0].displayName)

        val dispJson = """{"type":"displays","available":true,"displays":[],"locked":null,"result":"ok","jump_detail":"focus_denied"}"""
        val disp = ProtocolJson.decodeFromString<ServerMessage>(dispJson) as DisplaysMessage
        assertEquals("focus_denied", disp.jumpDetail)
    }

    @Test
    fun autoJumpFollowsThePinElseTheCursorAndNeverChangesThePin() {
        val transport = LoopbackMockTransport()
        val (vm, _) = connectedVm(transport)
        val brave = sess("brave.exe", underCursor = true, displayName = "TCL TV")
        val spotify = sess("spotify.exe", app = "Spotify", current = true, displayId = "main", displayName = "Main")
        transport.simulateServerMessage(MediaStateMessage(true, listOf(brave, spotify), target = spotify.id))
        runPending()

        vm.selectMediaSession(spotify.id)
        assertEquals(spotify.id, vm.uiState.value.media.pinnedSession)
        val sid = (vm.uiState.value.connectionState as ConnectionState.Connected).sessionId
        transport.clearSentMessages()

        // Jump goes where the buttons beside it work: to the pinned player.
        assertTrue(vm.jumpToAutoMedia(sid))
        val pinnedMsg = transport.sentMessages.filterIsInstance<MediaSessionMessage>().single()
        assertEquals(spotify.id, pinnedMsg.session)
        assertFalse(pinnedMsg.followCursor)
        assertEquals(spotify.id, vm.uiState.value.media.pinnedSession)

        // Without a pin, the player on the cursor's display comes first.
        vm.selectMediaSession(null)
        transport.clearSentMessages()
        assertTrue(vm.jumpToAutoMedia(sid))
        val autoMsg = transport.sentMessages.filterIsInstance<MediaSessionMessage>().single()
        assertEquals(MediaSessionAction.JUMP, autoMsg.action)
        assertEquals(brave.id, autoMsg.session)
        assertTrue(autoMsg.followCursor)
        vm.selectMediaSession(spotify.id)

        // Explicit selection sends followCursor = false and preserves pinnedSession.
        transport.clearSentMessages()
        assertTrue(vm.jumpToMedia(brave.id, sid))
        val explicitMsg = transport.sentMessages.filterIsInstance<MediaSessionMessage>().single()
        assertEquals(brave.id, explicitMsg.session)
        assertFalse(explicitMsg.followCursor)
        assertEquals(spotify.id, vm.uiState.value.media.pinnedSession)

        // Primary auto Jump skips unlocatable playing session in favor of a locatable session.
        vm.selectMediaSession(null)
        val unlocatable = sess("vlc.exe", app = "VLC", status = "playing", canJump = false, displayName = null)
        val locatable = sess("spotify.exe", app = "Spotify", status = "paused", canJump = true, displayName = "Main")
        transport.simulateServerMessage(MediaStateMessage(true, listOf(unlocatable, locatable), target = unlocatable.id))
        runPending()
        transport.clearSentMessages()
        assertTrue(vm.jumpToAutoMedia(sid))
        val fallbackMsg = transport.sentMessages.filterIsInstance<MediaSessionMessage>().single()
        assertEquals(locatable.id, fallbackMsg.session)
        assertTrue(fallbackMsg.followCursor)
    }

    @Test
    fun jumpDetailPartialOutcomesEmitFeedbackHints() {
        val transport = LoopbackMockTransport()
        val (vm, _) = connectedVm(transport)
        val hints = mutableListOf<String>()
        val job = scope.launch { vm.videoFeedback.collect { hints.add(it) } }
        runPending()

        transport.simulateServerMessage(DisplaysMessage(true, emptyList(), null, "ok", jumpDetail = "focus_denied"))
        runPending()
        transport.simulateServerMessage(DisplaysMessage(true, emptyList(), null, "ok", jumpDetail = "window_only"))
        runPending()
        transport.simulateServerMessage(DisplaysMessage(true, emptyList(), null, "ok", jumpDetail = "cursor_only"))
        runPending()
        transport.simulateServerMessage(DisplaysMessage(true, emptyList(), null, "ok", jumpDetail = "tab_activated"))
        runPending()

        assertEquals(3, hints.size)
        assertTrue(hints[0].contains("focus", ignoreCase = true))
        assertTrue(hints[1].contains("browser window", ignoreCase = true))
        assertTrue(hints[2].contains("wasn’t found", ignoreCase = true))
        job.cancel()
    }

    @Test
    fun mediaVolumeTargetPersistsAndIsNeverResetWhenUnavailable() {
        val transport = LoopbackMockTransport()
        val (vm, store) = connectedVm(transport)
        assertEquals(MediaVolumeTarget.SYSTEM, vm.uiState.value.mediaVolumeTarget)

        vm.setMediaVolumeTarget(MediaVolumeTarget.ACTIVE_MEDIA)
        runPending()
        assertEquals(MediaVolumeTarget.ACTIVE_MEDIA, store.current.mediaVolumeTarget)

        // Session vanishes or lacks appVolume -> preference MUST remain ACTIVE_MEDIA.
        transport.simulateServerMessage(MediaStateMessage(true, emptyList(), target = null))
        runPending()
        assertEquals(MediaVolumeTarget.ACTIVE_MEDIA, vm.uiState.value.mediaVolumeTarget)

        val brave = sess("brave.exe", appVolume = 50)
        val spotify = sess("spotify.exe", app = "Spotify", appVolume = 40)
        transport.simulateServerMessage(MediaStateMessage(true, listOf(brave, spotify), target = brave.id))
        runPending()
        transport.clearSentMessages()

        // Labeled Active Media slider passes allowFollowCursor = false.
        vm.setAppVolume(brave.id, 30, allowFollowCursor = false)
        val volMsg = transport.sentMessages.filterIsInstance<SetAppVolumeMessage>().single()
        assertEquals(brave.id, volMsg.session)
        assertEquals(30, volMsg.appVolume)
        assertFalse(volMsg.followCursor)
    }

    @Test
    fun smartKeyboardMediaCoordinationFullMatrix() {
        val transport = LoopbackMockTransport()
        val (vm, _) = connectedVm(transport)
        val brave = sess("brave.exe", status = "playing")
        transport.simulateServerMessage(MediaStateMessage(true, listOf(brave), target = brave.id))
        runPending()

        // HINT never closes Media.
        vm.setMediaSheetOpen(true)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.HINT))
        runPending()
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // MANUAL mode never closes Media.
        vm.setKeyboardPopupMode(KeyboardPopupMode.MANUAL)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // SMART + OPEN closes Media atomically and opens Keyboard.
        vm.setKeyboardPopupMode(KeyboardPopupMode.SMART)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.isMediaSheetOpen)

        // Second OPEN preserves restoreMediaSessionId.
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()

        // Unfocus while protectDraft is true keeps Keyboard open.
        vm.protectDraft = true
        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)

        // Manual close restores Media AND arms 1500 ms cooldown.
        vm.setKeyboardSheetOpen(false)
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // Trailing OPEN within cooldown does not reopen Keyboard.
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // After cooldown, OPEN takes over again; Settings modal preserves restore.
        advance(1600L)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        vm.openSettingsSheet()
        vm.dismissSettingsSheet()
        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        // Opening Displays cancels deferred restore.
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        vm.setDisplaySheetOpen(true)
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        vm.setDisplaySheetOpen(false)
        assertFalse(vm.uiState.value.isMediaSheetOpen)

        // If session stops while Keyboard is open, unfocus returns to touchpad (not empty Media).
        advance(1600L)
        vm.setMediaSheetOpen(true)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        transport.simulateServerMessage(MediaStateMessage(true, listOf(brave.copy(status = "stopped")), target = brave.id))
        runPending()
        transport.simulateServerMessage(FocusMessage(textInput = false))
        runPending()
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.isMediaSheetOpen)

        // Disconnect clears restore state.
        transport.simulateServerMessage(MediaStateMessage(true, listOf(brave), target = brave.id))
        runPending()
        vm.setMediaSheetOpen(true)
        transport.simulateServerMessage(FocusMessage(textInput = true, intent = FocusIntent.OPEN))
        runPending()
        transport.simulateNetworkDrop()
        runPending()
        vm.setKeyboardSheetOpen(false)
        assertFalse(vm.uiState.value.isMediaSheetOpen)
    }
}
