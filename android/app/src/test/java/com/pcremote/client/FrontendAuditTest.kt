package com.pcremote.client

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
}
