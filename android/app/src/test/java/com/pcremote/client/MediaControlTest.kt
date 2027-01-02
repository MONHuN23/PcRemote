package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MediaSessionMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.SetAppVolumeMessage
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.ZOOM_IN
import com.pcremote.client.ui.ZOOM_OFF
import com.pcremote.client.ui.media.formatMediaTime
import com.pcremote.client.ui.mediaPositionNow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaControlTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val stores = mutableListOf<ViewModelStore>()
    private var nowMs = 1_000L

    @Test
    fun browserRefStaysWithTheWindowAndSettingsSwapSlots() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val ref = "0123456789abcdef"
        val back = com.pcremote.client.protocol.BrowserActionMessage("back", ref)
        assertFalse(vm.sendTransportMessage(back))
        transport.simulateServerMessage(MediaStateMessage(false, browserRef = ref))
        runPending()
        assertTrue(vm.sendTransportMessage(back))
        vm.openBrowser()
        assertTrue(vm.uiState.value.isControlsSheetOpen)
        vm.controlsBack()
        // F-04: Browser shortcuts opened directly from the touchpad dock return straight to Touchpad.
        assertFalse(vm.uiState.value.isControlsSheetOpen)
        transport.simulateServerMessage(MediaStateMessage(false, browserRef = "a".repeat(16)))
        runPending()
        assertFalse(vm.sendTransportMessage(back))
        val defaults = vm.uiState.value.browser
        val changed = defaults.choose(0, defaults.quick.last())
        assertEquals(defaults.quick.reversed(), changed.quick)
        assertEquals(changed, com.pcremote.client.data.BrowserSettings.decode(changed.encode()))
        vm.setBrowser(changed.copy(enabled = false))
        runPending()
        assertEquals("", vm.uiState.value.browserRef)
        assertFalse(vm.uiState.value.browser.enabled)
    }

    private val chrome = MediaSessionInfo(
        id = "chrome.exe", app = "Chrome", title = "Cat video", status = "playing",
        position = 10.0, duration = 100.0, canPlayPause = true, canSeek = true,
    )
    private val spotify = MediaSessionInfo(
        id = "Spotify.exe", app = "Spotify", title = "Song", status = "paused",
        canPlayPause = true, canNext = true, current = true,
    )

    private fun connectedViewModel(transport: LoopbackMockTransport): RemoteViewModel {
        val store = ViewModelStore()
        stores += store
        val settings = InMemorySettingsStore(AppSettings(lastHost = "192.168.1.100"))
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(transport, settings) { emptyList() }.also { it.clockMs = { nowMs } } as T
        }
        val vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        runPending()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        return vm
    }

    private fun runPending() = mainDispatcherRule.dispatcher.scheduler.runCurrent()

    private fun advance(ms: Long) {
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(ms)
        runPending()
    }

    private fun mediaSent(transport: LoopbackMockTransport): List<MediaSessionMessage> =
        transport.getSentMessages().filterIsInstance<MediaSessionMessage>()

    @After
    fun tearDown() {
        stores.forEach { it.clear() }
    }

    // ---- wire format -----------------------------------------------------------------

    @Test
    fun mediaSessionMessage_matchesWireContract() {
        val json = ProtocolJson.encodeToString(
            ClientMessage.serializer(),
            MediaSessionMessage(MediaSessionAction.SEEK, session = "chrome.exe", offset = -15f),
        )
        assertEquals(
            Json.parseToJsonElement("""{"type":"media_session","action":"seek","session":"chrome.exe","offset":-15.0}"""),
            Json.parseToJsonElement(json),
        )
        val actions = MediaSessionAction.entries.map {
            val id = when (it) {
                MediaSessionAction.JUMP, MediaSessionAction.TOGGLE_FULLSCREEN, MediaSessionAction.EXIT_FULLSCREEN -> "chrome.exe"
                else -> null
            }
            Json.parseToJsonElement(
                ProtocolJson.encodeToString(ClientMessage.serializer(), MediaSessionMessage(it, session = id)),
            ).toString()
        }
        assertEquals(
            listOf(
                """{"type":"media_session","action":"jump","session":"chrome.exe","offset":0.0}""",
                """{"type":"media_session","action":"list_tabs","session":null,"offset":0.0}""",
                """{"type":"media_session","action":"jump_tab","session":null,"offset":0.0}""",
                """{"type":"media_session","action":"query","session":null,"offset":0.0}""",
                """{"type":"media_session","action":"toggle_fullscreen","session":"chrome.exe","offset":0.0}""",
                """{"type":"media_session","action":"exit_fullscreen","session":"chrome.exe","offset":0.0}""",
            ) + listOf("play_pause", "play", "pause", "next", "previous", "seek")
                .map { """{"type":"media_session","action":"$it","session":null,"offset":0.0}""" },
            actions,
        )
    }

    @Test
    fun mediaStateMessage_decodesServerFrame() {
        val wire = """
            {"type":"media_state","available":true,"target":"chrome.exe","result":null,
             "sessions":[{"id":"chrome.exe","app":"Chrome","title":"Cat video","artist":"",
             "status":"playing","position":10.0,"duration":100.0,"can_play_pause":true,
             "can_seek":true,"can_next":false,"can_previous":false,"current":false,
             "future_field":1}]}
        """.trimIndent()
        assertEquals(
            MediaStateMessage(available = true, sessions = listOf(chrome), target = "chrome.exe"),
            ProtocolJson.decodeFromString(ServerMessage.serializer(), wire),
        )
        assertEquals(
            MediaStateMessage(available = false),
            ProtocolJson.decodeFromString(
                ServerMessage.serializer(),
                """{"type":"media_state","available":false,"sessions":[],"target":null,"result":null}""",
            ),
        )
    }

    @Test
    fun fullscreenStateFollowsTheReportedTargetAndClearsWhenUnknown() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val sessions = listOf(chrome, spotify)
        val frame = """
            {"type":"media_state","available":true,"target":"chrome.exe","video_fullscreen":true,
             "sessions":[{"id":"chrome.exe","app":"Chrome"},{"id":"Spotify.exe","app":"Spotify"}]}
        """.trimIndent()
        val fullscreen = ProtocolJson.decodeFromString(ServerMessage.serializer(), frame) as MediaStateMessage
        transport.simulateServerMessage(fullscreen.copy(sessions = sessions))
        runPending()
        assertEquals(true, vm.uiState.value.media.videoFullscreen)

        assertTrue(vm.selectMediaSession(spotify.id))
        assertNull(vm.uiState.value.media.videoFullscreen)
        transport.simulateServerMessage(fullscreen.copy(sessions = sessions))
        runPending()
        assertEquals(spotify, vm.uiState.value.media.targetSession)
        assertNull(vm.uiState.value.media.videoFullscreen)

        transport.simulateServerMessage(fullscreen.copy(sessions = sessions, target = spotify.id, videoFullscreen = false))
        runPending()
        assertEquals(false, vm.uiState.value.media.videoFullscreen)
        transport.simulateServerMessage(fullscreen.copy(sessions = sessions, target = spotify.id, videoFullscreen = null))
        runPending()
        assertNull(vm.uiState.value.media.videoFullscreen)
    }

    @Test
    fun positionAndTimeHelpers() {
        assertEquals(15.0, mediaPositionNow(chrome, receivedAtMs = 1_000, nowMs = 6_000)!!, 0.001)
        assertEquals(100.0, mediaPositionNow(chrome, receivedAtMs = 1_000, nowMs = 500_000)!!, 0.001)
        assertEquals(10.0, mediaPositionNow(chrome.copy(status = "paused"), 1_000, 6_000)!!, 0.001)
        assertEquals(10.0, mediaPositionNow(chrome, receivedAtMs = 0, nowMs = 6_000)!!, 0.001) // never received
        assertNull(mediaPositionNow(spotify, 1_000, 6_000))
        assertEquals("0:00", formatMediaTime(0.0))
        assertEquals("1:05", formatMediaTime(65.4))
        assertEquals("1:02:03", formatMediaTime(3723.0))
    }

    // ---- view model --------------------------------------------------------------------

    @Test
    fun playbackIsDiscoveredAndPolledWithTheMediaSheetClosed() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        assertFalse(vm.uiState.value.isMediaSheetOpen)
        assertTrue(vm.uiState.value.media.loading)
        assertEquals(listOf(MediaSessionMessage(MediaSessionAction.QUERY, browser = true)), mediaSent(transport))

        transport.simulateServerMessage(MediaStateMessage(available = true, sessions = listOf(chrome), target = chrome.id))
        runPending()
        assertEquals(chrome, vm.uiState.value.media.targetSession)

        vm.setMediaSheetOpen(true)
        runPending()
        assertEquals("opening the sheet asks at once", 2, mediaSent(transport).size)
        advance(RemoteViewModel.MEDIA_POLL_INTERVAL_MS)
        assertEquals(3, mediaSent(transport).size)

        vm.setMediaSheetOpen(false)
        advance(RemoteViewModel.MEDIA_POLL_INTERVAL_MS)
        assertEquals(4, mediaSent(transport).size)
        vm.sendMediaCommand(MediaSessionAction.PLAY_PAUSE)
        assertEquals(MediaSessionMessage(MediaSessionAction.PLAY_PAUSE, session = chrome.id), mediaSent(transport).last())
        assertEquals("paused", vm.uiState.value.media.targetSession?.status)

        vm.onAppBackground()
        runPending()
        transport.clearSentMessages()
        advance(RemoteViewModel.MEDIA_POLL_INTERVAL_MS)
        assertTrue(mediaSent(transport).isEmpty())
        assertNull(vm.uiState.value.media.targetSession)
    }

    @Test
    fun mediaState_updatesUiAndCommandsGoToTheShownSession() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.setMediaSheetOpen(true)
        runPending()

        transport.simulateServerMessage(
            MediaStateMessage(available = true, sessions = listOf(chrome, spotify), target = "chrome.exe"),
        )
        runPending()
        val media = vm.uiState.value.media
        assertFalse(media.loading)
        assertTrue(media.available)
        assertEquals(chrome, media.targetSession)
        assertEquals(1_000L, media.receivedAtMs)

        transport.clearSentMessages()
        vm.sendMediaCommand(MediaSessionAction.SEEK, 15f)
        vm.sendMediaCommand(MediaSessionAction.PLAY_PAUSE)
        assertEquals(
            listOf(
                MediaSessionMessage(MediaSessionAction.SEEK, session = "chrome.exe", offset = 15f, followCursor = true),
                MediaSessionMessage(MediaSessionAction.PLAY_PAUSE, session = "chrome.exe", followCursor = true),
            ),
            mediaSent(transport),
        )
        // play/pause flips the shown state at once, before the PC answers
        assertEquals("paused", vm.uiState.value.media.targetSession?.status)
    }

    @Test
    fun automaticControlsFollowCursorButJumpUsesTheChosenSession() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val session = transport.mockSessionId
        transport.simulateServerMessage(MediaStateMessage(
            available = true,
            sessions = listOf(chrome.copy(appVolume = 40), spotify.copy(canJump = true)),
            target = chrome.id,
            canTargetFullscreen = true,
        ))
        runPending()
        transport.clearSentMessages()
        assertTrue(vm.sendVideoKey(KeyMessage("f"), session))
        vm.setAppVolume(chrome.id, 30)
        assertFalse(vm.jumpToMedia(chrome.id, session))
        assertFalse(vm.jumpToMedia(spotify.id, "stale"))
        assertTrue(vm.jumpToMedia(spotify.id, session))
        assertEquals(listOf(
            MediaSessionMessage(MediaSessionAction.TOGGLE_FULLSCREEN, chrome.id, followCursor = true),
            SetAppVolumeMessage(chrome.id, 30, followCursor = true),
            MediaSessionMessage(MediaSessionAction.JUMP, spotify.id),
        ), transport.getSentMessages())
    }

    @Test
    fun fullscreenOptInTargetsTheSelectedSessionAndNeverFallsBackToAKey() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val session = transport.mockSessionId
        val snapshot = MediaStateMessage(available = true, sessions = listOf(chrome), target = chrome.id)
        transport.clearSentMessages()

        assertTrue(vm.sendVideoKey(KeyMessage("f"), session))
        assertEquals(listOf(KeyMessage("f")), transport.getSentMessages())
        vm.setFocusVideoForFullscreen(true)
        transport.simulateServerMessage(snapshot)
        runPending()
        transport.clearSentMessages()
        assertFalse(vm.sendVideoKey(KeyMessage("f"), session))
        assertTrue(transport.getSentMessages().isEmpty())

        transport.simulateServerMessage(snapshot.copy(canTargetFullscreen = true))
        runPending()
        assertTrue(vm.sendVideoKey(KeyMessage("f"), session))
        assertTrue(vm.sendVideoKey(KeyMessage("escape"), session))
        assertFalse(vm.sendVideoKey(KeyMessage("escape"), "stale-session"))
        assertEquals(listOf(
            MediaSessionMessage(MediaSessionAction.TOGGLE_FULLSCREEN, chrome.id),
            MediaSessionMessage(MediaSessionAction.EXIT_FULLSCREEN, chrome.id),
        ), transport.getSentMessages())
        transport.simulateServerMessage(MediaStateMessage(available = true, result = "fullscreen_focus_denied"))
        runPending()
        assertEquals(chrome, vm.uiState.value.media.targetSession)
        assertTrue(vm.uiState.value.media.canTargetFullscreen)

        vm.setFocusVideoForFullscreen(false)
        runPending()
        transport.clearSentMessages()
        assertTrue(vm.sendVideoKey(KeyMessage("escape"), session))
        assertEquals(listOf(KeyMessage("escape")), transport.getSentMessages())
    }

    @Test
    fun commandResult_staysVisibleForAFewSecondsAcrossPolls() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.setMediaSheetOpen(true)
        val sessions = listOf(chrome)
        transport.simulateServerMessage(
            MediaStateMessage(available = true, sessions = sessions, target = "chrome.exe", result = "unsupported"),
        )
        runPending()
        assertEquals("unsupported", vm.uiState.value.media.lastResult)

        nowMs += 1_500
        transport.simulateServerMessage(MediaStateMessage(available = true, sessions = sessions, target = "chrome.exe"))
        runPending()
        assertEquals("unsupported", vm.uiState.value.media.lastResult)

        nowMs += RemoteViewModel.MEDIA_RESULT_SHOWN_MS
        transport.simulateServerMessage(MediaStateMessage(available = true, sessions = sessions, target = "chrome.exe"))
        runPending()
        assertNull(vm.uiState.value.media.lastResult)
    }

    @Test
    fun pickingASession_pinsItUntilItDisappears() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.setMediaSheetOpen(true)
        transport.simulateServerMessage(
            MediaStateMessage(available = true, sessions = listOf(chrome, spotify), target = "chrome.exe"),
        )
        runPending()
        transport.clearSentMessages()

        vm.selectMediaSession("Spotify.exe")
        assertEquals("Spotify.exe", vm.uiState.value.media.pinnedSession)
        assertEquals(spotify, vm.uiState.value.media.targetSession)
        assertEquals(listOf(MediaSessionMessage(MediaSessionAction.QUERY, session = "Spotify.exe")), mediaSent(transport))

        // the PC's answer still names Chrome as its pick, but the user's choice wins
        transport.simulateServerMessage(
            MediaStateMessage(available = true, sessions = listOf(chrome, spotify), target = "chrome.exe"),
        )
        runPending()
        assertEquals("Spotify.exe", vm.uiState.value.media.target)
        vm.sendMediaCommand(MediaSessionAction.NEXT)
        assertEquals(MediaSessionMessage(MediaSessionAction.NEXT, session = "Spotify.exe"), mediaSent(transport).last())

        // Spotify closed: back to the PC's automatic choice
        transport.simulateServerMessage(
            MediaStateMessage(available = true, sessions = listOf(chrome), target = "chrome.exe"),
        )
        runPending()
        assertNull(vm.uiState.value.media.pinnedSession)
        assertEquals("chrome.exe", vm.uiState.value.media.target)

        vm.selectMediaSession("chrome.exe")
        vm.selectMediaSession(null)
        assertNull(vm.uiState.value.media.pinnedSession)
    }

    @Test
    fun olderPcWithoutMediaControl_showsUpdateHintInsteadOfErrorBanner() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        vm.setMediaSheetOpen(true)
        runPending()

        transport.simulateServerMessage(ErrorMessage("UNKNOWN_TYPE", "Unknown message type: 'media_session'"))
        runPending()
        assertFalse(vm.uiState.value.media.supported)
        assertNull(vm.uiState.value.errorMessage)

        transport.clearSentMessages()
        advance(RemoteViewModel.MEDIA_POLL_INTERVAL_MS * 3)
        vm.sendMediaCommand(MediaSessionAction.PLAY_PAUSE)
        assertTrue(mediaSent(transport).isEmpty())

        // other errors still show as before
        transport.simulateServerMessage(ErrorMessage("INVALID_PAYLOAD", "Unsupported key identifier: 'x'"))
        runPending()
        assertEquals("Unsupported key identifier: 'x'", vm.uiState.value.errorMessage)
    }

    @Test
    fun mediaAndKeyboardSheets_replaceEachOther_andSmartFocusTakesOver() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        var t = 1_000L
        vm.clockMs = { t }
        val chrome = MediaSessionInfo(id = "chrome.exe", app = "Chrome", title = "Video", status = "playing", canPlayPause = true)
        transport.simulateServerMessage(MediaStateMessage(available = true, sessions = listOf(chrome), target = chrome.id))
        runPending()

        vm.toggleKeyboardSheet()
        vm.toggleMediaSheet()
        assertTrue(vm.uiState.value.isMediaSheetOpen)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)

        t += RemoteViewModel.KEYBOARD_REOPEN_COOLDOWN_MS + 1L
        transport.simulateServerMessage(FocusMessage(textInput = true))
        runPending()
        assertTrue(vm.uiState.value.isKeyboardSheetOpen)
        assertFalse(vm.uiState.value.isMediaSheetOpen)

        // Dismissing restores the active Media session and arms cooldown.
        vm.setKeyboardSheetOpen(false)
        assertFalse(vm.uiState.value.isKeyboardSheetOpen)
        assertTrue(vm.uiState.value.isMediaSheetOpen)
    }

    @Test
    fun pollingPausesWhileDisconnectedAndResumesOnReconnect() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        transport.simulateNetworkDrop()
        runPending()
        transport.clearSentMessages()
        advance(RemoteViewModel.MEDIA_POLL_INTERVAL_MS * 2)
        assertTrue(mediaSent(transport).isEmpty())

        val oldSession = transport.mockSessionId
        transport.mockSessionId = "reconnected"
        transport.connect("192.168.1.100", 9876, null)
        runPending()
        assertFalse(vm.sendMediaCommand(MediaSessionAction.PLAY_PAUSE, expectedSession = oldSession))
        assertEquals(listOf(MediaSessionMessage(MediaSessionAction.QUERY, browser = true)), mediaSent(transport))
    }

    @Test
    fun theTimelineSeeksFromWhereTheVideoIsNow() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val session = transport.mockSessionId
        val long = chrome.copy(status = "playing", position = 100.0, duration = 9_000.0, canSeek = true)
        transport.simulateServerMessage(MediaStateMessage(true, listOf(long), target = long.id))
        runPending()
        nowMs += 20_000
        assertTrue(vm.seekTo(7_120.0, session))
        val sent = transport.getSentMessages().last() as MediaSessionMessage
        assertEquals(MediaSessionAction.SEEK to 7_000f, sent.action to sent.offset)
        nowMs += 5_000
        val media = vm.uiState.value.media
        assertEquals("shown at once", 7_125.0, mediaPositionNow(media.targetSession!!, media.receivedAtMs, nowMs)!!, .01)
        assertFalse(vm.seekTo(10.0, "old session"))
    }

    @Test
    fun muteStatesAreShownAtOnceAndCheckedOnThePc() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val loud = chrome.copy(status = "playing", appVolume = 80, appMuted = false)
        fun answer(muted: Boolean?) {
            transport.simulateServerMessage(MediaStateMessage(true, listOf(loud), target = loud.id, systemMuted = muted))
            runPending()
        }
        answer(null) // an older PC says nothing, so nothing is guessed
        vm.sendTransportMessage(MediaMessage(MediaAction.VOLUME_MUTE))
        assertNull(vm.uiState.value.media.systemMuted)

        answer(false)
        transport.clearSentMessages()
        vm.sendTransportMessage(MediaMessage(MediaAction.VOLUME_MUTE))
        assertEquals(true, vm.uiState.value.media.systemMuted)
        advance(RemoteViewModel.VOLUME_CHECK_DELAY_MS + 1)
        assertEquals(MediaSessionAction.QUERY, (transport.getSentMessages().last() as MediaSessionMessage).action)

        vm.setAppVolume(loud.id, 80, muted = true)
        assertEquals(SetAppVolumeMessage(loud.id, 80, muted = true), transport.getSentMessages().last())
        assertEquals(true, vm.uiState.value.media.targetSession?.appMuted)
        vm.setAppVolume(loud.id, 60) // moving the level ends the mute
        assertEquals(SetAppVolumeMessage(loud.id, 60, muted = false), transport.getSentMessages().last())
        assertEquals(false, vm.uiState.value.media.targetSession?.appMuted)
    }

    @Test
    fun zoomIsRememberedUntilItIsSwitchedOffOrTheSessionEnds() {
        val transport = LoopbackMockTransport()
        val vm = connectedViewModel(transport)
        val session = transport.mockSessionId
        vm.setLastButton(LastButton.ZOOM)
        runPending()
        assertEquals(LastButton.ZOOM, vm.uiState.value.lastButton)
        vm.sendTransportMessage(ZOOM_IN)
        assertTrue(vm.uiState.value.zoomed)
        vm.sendTransportMessage(KeyMessage("escape"))
        assertTrue(vm.uiState.value.zoomed)
        vm.sendVideoKey(ZOOM_OFF, session)
        assertFalse(vm.uiState.value.zoomed)
        vm.sendTransportMessage(ZOOM_IN)
        transport.simulateNetworkDrop()
        runPending()
        assertFalse(vm.uiState.value.zoomed)
    }

    @Test
    fun jumpKeepsPinAndStaleOrStoppedPlayersCannotReceiveCommands() {
        val link = LoopbackMockTransport()
        val vm = connectedViewModel(link)
        val snapshot = MediaStateMessage(available = true, target = chrome.id,
            sessions = listOf(chrome.copy(appVolume = 0), spotify.copy(canJump = true)))
        link.simulateServerMessage(snapshot)
        runPending()
        vm.selectMediaSession(chrome.id)
        link.clearSentMessages()
        vm.setAppVolume(chrome.id, 101)
        vm.setAppVolume(chrome.id, 99)
        assertTrue(vm.jumpToMedia(spotify.id, link.mockSessionId))
        assertEquals(chrome.id, vm.uiState.value.media.pinnedSession)
        link.simulateServerMessage(snapshot.copy(sessions = listOf(chrome, spotify.copy(status = "stopped", canJump = true))))
        runPending()
        assertFalse(vm.jumpToMedia(spotify.id, link.mockSessionId))
        link.simulateServerMessage(snapshot.copy(sessions = listOf(chrome)))
        runPending()
        assertFalse(vm.jumpToMedia(spotify.id, link.mockSessionId))
        assertEquals(listOf(SetAppVolumeMessage(chrome.id, 99, followCursor = false),
            MediaSessionMessage(MediaSessionAction.JUMP, spotify.id)), link.getSentMessages())
    }
}
