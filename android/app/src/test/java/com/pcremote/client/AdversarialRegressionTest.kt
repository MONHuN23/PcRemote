package com.pcremote.client

import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.GesturePreferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.SettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.data.transport.WebSocketConnector
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.keyboard.LIVE_SENTINEL
import com.pcremote.client.ui.keyboard.chunkTextForWire
import com.pcremote.client.ui.keyboard.diffLiveInput
import com.pcremote.client.ui.touchpad.GestureEvent
import com.pcremote.client.ui.touchpad.GestureProcessor
import com.pcremote.client.ui.touchpad.HapticCue
import com.pcremote.client.ui.touchpad.TouchPointer
import com.pcremote.client.ui.touchpad.TouchSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AdversarialRegressionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun sample(uptimeMs: Long, vararg pointers: TouchPointer): TouchSample =
        TouchSample(uptimeMs = uptimeMs, pointers = pointers.toList())

    private fun ptr(id: Long, x: Float, y: Float, pressed: Boolean = true): TouchPointer =
        TouchPointer(id = id, xPx = x, yPx = y, pressed = pressed)

    private fun messages(events: List<GestureEvent>) =
        events.filterIsInstance<GestureEvent.Message>().map { it.message }

    private fun haptics(events: List<GestureEvent>) =
        events.filterIsInstance<GestureEvent.Haptic>().map { it.cue }

    @Test
    fun asymmetricTwoFingerTap_fingerALiftsBeforeFingerB_stillEmitsRightClick() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f) // 10 px == 1 mm

        // Two fingers spaced 20 mm (200 px) apart land without moving.
        assertTrue(
            processor.processFrame(
                listOf(sample(100L, ptr(1L, 100f, 100f), ptr(2L, 300f, 100f))),
            ).isEmpty(),
        )

        // Finger A (id=1) lifts first while Finger B (id=2) stays stationary.
        assertTrue(
            processor.processFrame(
                listOf(sample(140L, ptr(1L, 100f, 100f, pressed = false), ptr(2L, 300f, 100f))),
            ).isEmpty(),
        )

        // Finger B lifts within < 220 ms and < 4.5 mm travel -> must emit RIGHT click.
        val releaseEvents = processor.processFrame(
            listOf(sample(180L, ptr(2L, 302f, 100f, pressed = false))),
        )
        assertEquals(listOf(ClickMessage(MouseButton.RIGHT, 1)), messages(releaseEvents))
        assertEquals(listOf(HapticCue.TAP_MEDIUM), haptics(releaseEvents))
    }

    @Test
    fun gestureProcessor_zeroDt_doubleTapDragCancel_andExtremeScrollSpeeds() {
        val processor = GestureProcessor(xdpi = 254f, ydpi = 254f)

        // Double-tap drag followed by onCancel()
        processor.processFrame(listOf(sample(100L, ptr(1L, 100f, 100f))))
        processor.processFrame(listOf(sample(140L, ptr(1L, 100f, 100f, pressed = false))))
        processor.processFrame(listOf(sample(220L, ptr(2L, 102f, 100f))))
        val dragEngage = processor.processFrame(listOf(sample(220L, ptr(2L, 130f, 100f)))) // zero-dt sample
        val move = messages(dragEngage).filterIsInstance<MoveMessage>().single()
        assertTrue(move.dt >= 1)
        assertTrue(processor.isDraggingActive)
        assertTrue(messages(dragEngage).contains(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)))

        // Cancel guarantees LEFT UP and clears dragging state
        val cancelEvents = processor.onCancel()
        assertEquals(listOf(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)), messages(cancelEvents))
        assertFalse(processor.isDraggingActive)
        assertTrue(processor.onCancel().isEmpty())

        // Zero scrollSpeed emits no ScrollMessage; 2.5f scrollSpeed scales cleanly and stays finite
        processor.processFrame(listOf(sample(500L, ptr(3L, 0f, 0f), ptr(4L, 50f, 0f))))
        val zeroScroll = processor.processFrame(
            listOf(sample(516L, ptr(3L, 0f, 60f), ptr(4L, 50f, 60f))),
            scrollSpeed = 0f,
            naturalScroll = true,
        )
        assertTrue(zeroScroll.isEmpty())

        val fastScroll = processor.processFrame(
            listOf(sample(532L, ptr(3L, 0f, 160f), ptr(4L, 50f, 160f))),
            scrollSpeed = 2.5f,
            naturalScroll = true,
        )
        val scrollMsg = messages(fastScroll).single() as ScrollMessage
        assertTrue(scrollMsg.dx.isFinite() && scrollMsg.dy.isFinite())
        assertEquals(2.5f, scrollMsg.dy, 0.01f)
    }

    @Test
    fun keyboardHelpers_handleEmojiSurrogateBoundaryAt1024AndSwipeBursts() {
        // Surrogate pair straddling index 1024 must never be split mid-pair
        val emoji = "\uD83C\uDF89" // U+1F389 (length 2 in UTF-16)
        val payload = "a".repeat(1023) + emoji + "b".repeat(10)
        val chunks = chunkTextForWire(payload)
        assertEquals(2, chunks.size)
        assertEquals(1023, chunks[0].length)
        assertEquals(emoji + "b".repeat(10), chunks[1])
        assertFalse(Character.isHighSurrogate(chunks[0].last()))
        assertFalse(Character.isLowSurrogate(chunks[1].first()))

        // Multi-char Gboard swipe burst + emoji + newline + empty->empty
        assertEquals(
            listOf(TextMessage("hello $emoji"), KeyMessage("enter"), TextMessage("world")),
            diffLiveInput(LIVE_SENTINEL, "${LIVE_SENTINEL}hello $emoji\nworld"),
        )
        assertEquals(listOf(KeyMessage("backspace")), diffLiveInput("", ""))
    }

    @Test
    fun transport_supersededSocketLateError_doesNotLeakToNewSession() = runTest {
        class ScriptedSocket(val request: Request, val listener: WebSocketListener) : WebSocket {
            override fun request(): Request = request
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean = true
            override fun send(bytes: ByteString): Boolean = false
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }

        val sockets = mutableListOf<ScriptedSocket>()
        val transport = OkHttpWebSocketTransport(
            scope = backgroundScope,
            clientName = "TestPhone",
            backoffDispatcher = StandardTestDispatcher(testScheduler),
            connector = WebSocketConnector { req, listener ->
                ScriptedSocket(req, listener).also { sockets += it }
            },
        )

        val observed = mutableListOf<ServerMessage>()
        val job = transport.incomingMessages.onEach { observed += it }.launchIn(backgroundScope)
        testScheduler.runCurrent()

        // Connect to host A, then rapidly switch to host B
        transport.connect("192.168.1.10", 9876, null)
        val wsA = sockets[0]
        transport.connect("192.168.1.20", 9876, null)
        val wsB = sockets[1]

        // Complete connection on host B
        wsB.listener.onMessage(
            wsB,
            ProtocolJson.encodeToString(ServerMessage.serializer(), HelloMessage(1, "HOST-B", false)),
        )
        wsB.listener.onMessage(
            wsB,
            ProtocolJson.encodeToString(ServerMessage.serializer(), AuthOkMessage("sess-b")),
        )
        assertEquals(ConnectionState.Connected("HOST-B", "sess-b"), transport.connectionState.value)

        // Late error frame arriving from superseded socket A must be ignored
        wsA.listener.onMessage(
            wsA,
            ProtocolJson.encodeToString(ServerMessage.serializer(), ErrorMessage("INVALID_PAYLOAD", "stale host A error")),
        )
        wsA.listener.onFailure(wsA, IOException("stale drop"), null)
        testScheduler.runCurrent()

        assertEquals(ConnectionState.Connected("HOST-B", "sess-b"), transport.connectionState.value)
        assertFalse(observed.any { it is ErrorMessage && it.message == "stale host A error" })
        job.cancel()
    }

    @Test
    fun remoteViewModel_backgroundWhilePinRequired_andForegroundBeforeSettingsLoad() {
        val transport = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "4829", mockHostname = "TV-PC")
        val delayedSettings = MutableSharedFlow<AppSettings>(replay = 0)
        val store = object : SettingsStore {
            override val settings: Flow<AppSettings> = delayedSettings
            override suspend fun saveLastHost(host: String, port: Int, pin: String?, hostname: String?) = Unit
            override suspend fun saveRemote(value: com.pcremote.client.data.RemoteEndpoint) = Unit
            override suspend fun forget(host: String, port: Int) = Unit
            override suspend fun saveShortcuts(value: List<KeyboardShortcut>) = Unit
            override suspend fun saveGestures(value: GesturePreferences) = Unit
            override suspend fun saveDragLock(enabled: Boolean) = Unit
            override suspend fun saveSensitivity(value: Float) = Unit
            override suspend fun saveScrollSpeed(value: Float) = Unit
            override suspend fun saveNaturalScroll(enabled: Boolean) = Unit
            override suspend fun saveHapticsEnabled(enabled: Boolean) = Unit
            override suspend fun saveKeyboardPopupMode(mode: KeyboardPopupMode) = Unit
            override suspend fun saveFocusVideoForFullscreen(enabled: Boolean) = Unit
            override suspend fun saveMediaVolumeTarget(target: com.pcremote.client.data.MediaVolumeTarget) = Unit
            override suspend fun saveBrowser(browser: com.pcremote.client.data.BrowserSettings) = Unit
            override suspend fun saveLastButton(button: com.pcremote.client.data.LastButton) = Unit
            override suspend fun saveAutoEnter(enabled: Boolean) = Unit
            override suspend fun saveLivePreview(enabled: Boolean) = Unit
            override suspend fun saveFavorites(pc: String, ids: List<String>) = Unit
        }
        val vmStore = ViewModelStore()
        val vm = ViewModelProvider(
            vmStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    return RemoteViewModel(transport, store) { emptyList() } as T
                }
            },
        )[RemoteViewModel::class.java]

        try {
            // Foreground before initial SettingsStore emission must be a safe no-op
            vm.onAppForeground()
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)

            // Connect -> enters PinRequired
            vm.connectToHost("192.168.1.50", 9876, null)
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)

            // Background while PinRequired must NOT clear PinRequired or disconnect prompt
            vm.onAppBackground()
            vm.onAppForeground()
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)
            assertTrue(vm.uiState.value.isConnectionSheetOpen)
        } finally {
            vmStore.clear()
        }
    }
}
