package com.pcremote.client

import com.pcremote.client.ui.display.layoutRects
import com.pcremote.client.data.ThreeTap
import com.pcremote.client.data.GesturePreferences
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.mediaPositionNow
import com.pcremote.client.ui.touchpad.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Regression tests for the frontend audit; each name starts with its finding. */
@OptIn(ExperimentalCoroutinesApi::class)
class FrontendAuditTest {
    @get:Rule val main = MainDispatcherRule()

    // 254 dpi: 10 px = 1 mm.
    private fun ptr(id: Long, x: Float, y: Float, down: Boolean = true) = TouchPointer(id, x, y, down)
    private fun GestureProcessor.feed(t: Long, vararg p: TouchPointer) =
        processFrame(listOf(TouchSample(t, p.toList()))).filterIsInstance<GestureEvent.Message>().map { it.message }

    private fun run() = main.dispatcher.scheduler.runCurrent()
    private fun connected(): Pair<RemoteViewModel, LoopbackMockTransport> {
        val link = LoopbackMockTransport()
        val vm = RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() }
        run()
        return vm to link
    }

    @Test
    fun fe01_malformedAddressIsRejectedWithoutCrash() {
        val link = OkHttpWebSocketTransport(CoroutineScope(Dispatchers.IO), clientName = "test")
        val vm = RemoteViewModel(link, InMemorySettingsStore(AppSettings())) { emptyList() }
        run()
        for (host in listOf("192.168.1.5:9876", "my pc", "http://192.168.1.5", "192.168.1.5/")) {
            vm.connectToHost(host)
            assertNotNull(host, vm.uiState.value.errorMessage)
            link.connect(host, 9876, null) // the transport alone must not throw either
            assertEquals(host, ConnectionState.Disconnected, link.connectionState.value)
        }
    }

    @Test
    fun fe03_slowMovementMovesThePointerInsteadOfDragging() {
        for (lock in listOf(false, true)) for (speed in listOf(5f, 8f, 10f)) { // mm/s
            val pad = GestureProcessor(254f, 254f, lock)
            val sent = pad.feed(0, ptr(1, 0f, 0f)).toMutableList()
            for (t in 8L..800L step 8) sent += pad.feed(t, ptr(1, speed * t / 100f, 0f))
            assertTrue("$speed mm/s lock=$lock", sent.none { it is MouseButtonMessage })
            assertTrue("$speed mm/s lock=$lock", sent.any { it is MoveMessage })
        }
    }

    @Test
    fun fe08_clickBeforeScrollIsKeptWithDragLock() {
        for (staggered in listOf(false, true)) {
            val pad = GestureProcessor(254f, 254f, true)
            val sent = pad.feed(0, ptr(1, 0f, 0f)).toMutableList()
            sent += pad.feed(40, ptr(1, 0f, 0f, false))
            if (staggered) sent += pad.feed(140, ptr(2, 0f, 0f))
            for (i in 0..20) sent += pad.feed(160L + i * 8, ptr(2, 0f, i * 10f), ptr(3, 100f, i * 10f))
            assertEquals("staggered=$staggered", 1, sent.count { it is ClickMessage })
            assertTrue(sent.any { it is ScrollMessage })
        }
    }

    @Test
    fun fe10_failedAnswerKeepsTheDisplayList() {
        val (vm, link) = connected()
        link.simulateServerMessage(DisplaysMessage(true, listOf(DisplayInfo("a", "A"), DisplayInfo("b", "B"))))
        link.simulateServerMessage(DisplaysMessage(false, result = "failed"))
        run()
        assertTrue(vm.uiState.value.displays.hasChoice)
        assertEquals("failed", vm.uiState.value.displays.lastResult)
        vm.jumpToDisplay("b") // FE-22: a new command clears the old result
        assertNull(vm.uiState.value.displays.lastResult)
    }

    @Test
    fun fe17_pinchWithOneFingerRestingZooms() {
        val pad = GestureProcessor(254f, 254f)
        val sent = pad.feed(0, ptr(1, 0f, 0f), ptr(2, 200f, 0f)).toMutableList()
        for (i in 1..40) sent += pad.feed(i * 8L, ptr(1, 0f, 0f), ptr(2, 200f + i * 5f, 0f))
        assertTrue(sent.any { it is KeyMessage })
        assertTrue(sent.none { it is ScrollMessage })
    }

    @Test
    fun fe20_pinnedPlayerSurvivesOneUnavailableAnswer() {
        val (vm, link) = connected()
        val a = MediaSessionInfo("a", "Chrome", status = "playing")
        val both = MediaStateMessage(true, listOf(a, a.copy(id = "b")), target = "a")
        link.simulateServerMessage(both)
        run()
        vm.selectMediaSession("b")
        link.simulateServerMessage(MediaStateMessage(false))
        link.simulateServerMessage(both)
        run()
        assertEquals("b", vm.uiState.value.media.pinnedSession)
        link.simulateServerMessage(MediaStateMessage(true, listOf(a), target = "a"))
        run()
        assertNull(vm.uiState.value.media.pinnedSession)
    }

    @Test
    fun fe21_playPauseKeepsTheOtherPlayersClock() {
        val (vm, link) = connected()
        var now = 10_000L
        vm.clockMs = { now }
        val a = MediaSessionInfo("a", "Chrome", status = "playing", position = 100.0, duration = 500.0, canPlayPause = true)
        link.simulateServerMessage(MediaStateMessage(true, listOf(a, a.copy(id = "b", app = "Edge")), target = "a"))
        run()
        now += 1400
        vm.sendMediaCommand(MediaSessionAction.PLAY_PAUSE)
        val media = vm.uiState.value.media
        assertEquals(101.4, mediaPositionNow(media.sessions.first { it.id == "b" }, media.receivedAtMs, now)!!, .01)
    }

    @Test
    fun fe08_clickBeforeThreeFingerTapIsKeptOnce() {
        for (staggered in listOf(false, true)) {
            val pad = GestureProcessor(254f, 254f, true, GesturePreferences(threeTap = ThreeTap.MUTE))
            val sent = pad.feed(0, ptr(1, 0f, 0f)).toMutableList()
            sent += pad.feed(40, ptr(1, 0f, 0f, false))
            if (staggered) {
                sent += pad.feed(140, ptr(2, 0f, 0f))
                sent += pad.feed(150, ptr(2, 0f, 0f), ptr(3, 100f, 0f))
            }
            val three = { down: Boolean -> arrayOf(ptr(2, 0f, 0f, down), ptr(3, 100f, 0f, down), ptr(4, 200f, 0f, down)) }
            sent += pad.feed(160, *three(true))
            sent += pad.feed(200, *three(false))
            sent += pad.feed(900, ptr(5, 0f, 0f))
            assertEquals("staggered=$staggered",
                listOf(ClickMessage(MouseButton.LEFT, 1), MediaMessage(MediaAction.VOLUME_MUTE)), sent)
        }
    }

    @Test
    fun fe29_firstScrollIncludesTheDistanceSpentRecognisingIt() {
        val pad = GestureProcessor(254f, 254f)
        val sent = pad.feed(0, ptr(1, 0f, 0f), ptr(2, 100f, 0f)).toMutableList()
        for (i in 1..10) sent += pad.feed(i * 8L, ptr(1, 0f, i * 10f), ptr(2, 100f, i * 10f)) // 10 mm in all
        val scrolls = sent.filterIsInstance<ScrollMessage>()
        assertEquals(.5f, scrolls.first().dy, .001f) // 5 mm: past the 4.5 mm tap limit
        assertEquals(1f, scrolls.map { it.dy }.sum(), .001f)
    }

    @Test
    fun fe12_movedPcIsOfferedOnlyWhenItsNameIsUnique() {
        val old = DiscoveredHost("10.0.0.2", 9876, "TV-PC", true)
        val moved = old.copy(host = "10.0.0.9")
        for ((found, offer) in listOf(
            listOf(moved, DiscoveredHost("10.0.0.5", 9876, "OTHER", true)) to moved,
            listOf(moved, old.copy(host = "10.0.0.10")) to null,
            listOf(old) to null,
            emptyList<DiscoveredHost>() to null,
        )) {
            val link = LoopbackMockTransport(mockAuthRequired = true, mockHostname = "TV-PC")
            val store = InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234"))
            var searches = 0
            val vm = RemoteViewModel(link, store) { searches++; found }
            run()
            assertEquals("TV-PC", store.current.lastHostname)
            for (attempt in 1..3) {
                link.simulateNetworkDrop(attempt)
                run()
                link.simulateState(ConnectionState.Connecting(attempt))
                run()
            }
            assertEquals("not before all attempts failed", 0, searches)
            link.simulateState(ConnectionState.Unreachable)
            run()
            assertEquals("once per outage", 1, searches)
            assertEquals(offer, vm.uiState.value.movedHost)
            assertEquals("never by itself", "10.0.0.2", link.lastConnectedHost)
            assertFalse("no sheet jumps up", vm.uiState.value.isConnectionSheetOpen)
            if (offer == null) continue

            vm.connectToHost(offer.host, offer.port)
            run()
            assertNull("the PIN stays with the old address", link.lastConnectedPin)
            assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)
            assertEquals("1234", store.current.savedPin)
            assertNull(vm.uiState.value.movedHost)
        }
    }

    @Test
    fun sec03_savedPinSurvivesUntilTheUserAgrees() {
        val link = LoopbackMockTransport(mockAuthRequired = false)
        val store = InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234"))
        val vm = RemoteViewModel(link, store) { emptyList() }
        run()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.NoPinConfirmation)
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        assertEquals("1234", store.current.savedPin)
        vm.disconnect()
        run()
        assertEquals("1234", store.current.savedPin)

        vm.reconnect()
        run()
        vm.acceptNoPin()
        run()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        assertNull(store.current.savedPin)
    }

    @Test
    fun fe15_idleMediaIsPolledSlowlyAndCausesNoRedraw() {
        val (vm, link) = connected()
        var now = 10_000L
        vm.clockMs = { now }
        fun polls() = link.getSentMessages().count { it is MediaSessionMessage }
        fun advance(ms: Long) { main.dispatcher.scheduler.advanceTimeBy(ms); run() }
        val paused = MediaStateMessage(true, listOf(MediaSessionInfo("a", "Chrome", status = "paused", position = 5.0)), target = "a")

        link.simulateServerMessage(paused)
        run()
        val before = vm.uiState.value
        now += 5000
        link.simulateServerMessage(paused)
        run()
        assertSame(before, vm.uiState.value)

        assertEquals(1, polls())
        advance(4900)
        assertEquals(1, polls())
        advance(100)
        assertEquals(2, polls())

        val playing = paused.copy(sessions = listOf(paused.sessions[0].copy(status = "playing")))
        link.simulateServerMessage(playing)
        run()
        advance(1500)
        assertEquals("playback seen: fast again", 3, polls())
        now += 1500
        link.simulateServerMessage(playing)
        run()
        assertEquals("the clock needs this while playing", now, vm.uiState.value.media.receivedAtMs)
    }

    @Test
    fun sec13_boundsKeepRealDataAndLimitTheRest() {
        val ok = DisplayInfo("a", "TV", -3840, 0, 3840, 2160, nickname = "Couch")
        val real = DisplaysMessage(true, listOf(ok), locked = "a")
        assertEquals(real, real.bounded())
        val wild = listOf(ok.copy(width = 0), ok.copy(height = Int.MAX_VALUE), ok.copy(x = Int.MIN_VALUE), ok.copy(y = 200_001))
        val shown = DisplaysMessage(true, wild + List(100) { ok.copy(id = "$it", name = "n".repeat(9999)) }).bounded() as DisplaysMessage
        assertEquals(16, shown.displays.size)
        assertTrue(shown.displays.all { it.width == 3840 && it.name.length == 256 })

        val player = MediaSessionInfo("p", "a".repeat(9999), "t".repeat(9999), "r".repeat(9999))
        val media = MediaStateMessage(true, List(100) { player }).bounded() as MediaStateMessage
        assertEquals(32, media.sessions.size)
        assertTrue(media.sessions.all { it.app.length == 256 && it.title.length == 256 && it.artist.length == 256 })
        assertEquals("TVPC", (HelloMessage(1, "TV\n\u0000PC", false).bounded() as HelloMessage).hostname)

        val edges = layoutRects(listOf(ok.copy(x = Int.MAX_VALUE), ok.copy(x = Int.MIN_VALUE)), 100f, 50f, 0f)
        assertTrue(edges.all { it.left >= -1f && it.right <= 101f && it.left <= it.right })
    }
}
