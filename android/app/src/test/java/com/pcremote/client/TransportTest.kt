package com.pcremote.client

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.data.transport.WebSocketConnector
import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.PingMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class TransportTest {

    private class FakeWebSocket(
        val request: Request,
        val listener: WebSocketListener,
    ) : WebSocket {
        val sentTexts = mutableListOf<String>()
        val closedCodes = mutableListOf<Pair<Int, String?>>()
        var sendResult: Boolean = true
        var isClosed: Boolean = false

        override fun request(): Request = request

        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (isClosed || !sendResult) return false
            sentTexts += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = false

        override fun close(code: Int, reason: String?): Boolean {
            isClosed = true
            closedCodes += code to reason
            return true
        }

        override fun cancel() {
            isClosed = true
        }

        fun receiveServer(msg: ServerMessage) {
            listener.onMessage(this, ProtocolJson.encodeToString(ServerMessage.serializer(), msg))
        }

        fun simulateClosed(code: Int, reason: String = "") {
            isClosed = true
            listener.onClosed(this, code, reason)
        }

        fun simulateFailure(t: Throwable = IOException("Connection reset")) {
            isClosed = true
            listener.onFailure(this, t, null)
        }
    }

    private class RecordingConnector : WebSocketConnector {
        val connections = mutableListOf<FakeWebSocket>()
        val latest: FakeWebSocket
            get() = connections.last()

        override fun connect(request: Request, listener: WebSocketListener): WebSocket {
            val ws = FakeWebSocket(request, listener)
            connections += ws
            return ws
        }
    }

    private fun TestScope.createTransport(connector: RecordingConnector): OkHttpWebSocketTransport {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return OkHttpWebSocketTransport(
            scope = backgroundScope,
            clientName = "TestPhone",
            backoffDispatcher = dispatcher,
            connector = connector,
        )
    }

    @Test
    fun connect_noAuthRequired_reachesConnectedWithoutSendingAuth() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, null)
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)

        val ws = connector.latest
        assertEquals("http://192.168.1.50:9876/ws", ws.request.url.toString())
        assertNull(ws.request.header("Origin"))
        assertFalse(transport.send(PingMessage(1L)))

        ws.receiveServer(HelloMessage(version = 1, hostname = "LIVINGROOM-PC", authRequired = false))
        assertEquals(ConnectionState.Authenticating("LIVINGROOM-PC"), transport.connectionState.value)
        assertTrue(ws.sentTexts.isEmpty())

        ws.receiveServer(AuthOkMessage(sessionId = "sess-1"))
        assertEquals(
            ConnectionState.Connected(hostname = "LIVINGROOM-PC", sessionId = "sess-1"),
            transport.connectionState.value,
        )
        assertTrue(transport.send(MoveMessage(1.0f, -0.5f, 8)))
        assertEquals(1, ws.sentTexts.size)
    }

    @Test
    fun connect_authRequiredWithSavedPin_sendsAuthAndConnects() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, "4829")
        val ws = connector.latest

        ws.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        assertEquals(ConnectionState.Authenticating("TV-PC"), transport.connectionState.value)
        assertEquals(1, ws.sentTexts.size)
        val sentAuth = ProtocolJson.decodeFromString(ClientMessage.serializer(), ws.sentTexts.single())
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone"), sentAuth)

        ws.receiveServer(AuthOkMessage(sessionId = "abc123"))
        assertEquals(ConnectionState.Connected("TV-PC", "abc123", true), transport.connectionState.value)
        assertFalse(transport.send(PingMessage(1), "previous"))
        transport.disconnect("previous")
        assertTrue(transport.send(PingMessage(2), "abc123"))
        assertEquals(2, ws.sentTexts.size)
    }

    @Test
    fun connect_authRequiredWithBlankPin_promptsImmediatelyAndClosesSocketWithoutRetry() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, "   ")
        val ws = connector.latest

        ws.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        assertEquals(ConnectionState.PinRequired(hostname = "TV-PC", errorMessage = null), transport.connectionState.value)
        assertTrue(ws.sentTexts.isEmpty())
        assertEquals(listOf(1000 to "PIN needed"), ws.closedCodes)

        testScheduler.advanceTimeBy(10_000L)
        testScheduler.runCurrent()
        assertEquals(1, connector.connections.size)

        // Submitting PIN re-opens a fresh connection since pre-close closed the socket
        transport.submitPin("4829")
        assertEquals(2, connector.connections.size)
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)
        val ws2 = connector.latest
        ws2.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        val sentAuth = ProtocolJson.decodeFromString(ClientMessage.serializer(), ws2.sentTexts.single())
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone"), sentAuth)
    }

    @Test
    fun wrongPinAttempt_transitionsToPinRequiredImmediatelyAndReusesOpenSocketOnSubmitPin() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, "0000")
        val ws = connector.latest
        ws.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        assertEquals(1, ws.sentTexts.size)

        ws.receiveServer(ErrorMessage(code = "AUTH_FAILED", message = "Invalid PIN (attempt 1/3)"))
        assertEquals(
            ConnectionState.PinRequired(hostname = "TV-PC", errorMessage = "Invalid PIN (attempt 1/3)"),
            transport.connectionState.value,
        )

        transport.submitPin("4829")
        assertEquals(1, connector.connections.size)
        assertEquals(ConnectionState.Authenticating("TV-PC"), transport.connectionState.value)
        assertEquals(2, ws.sentTexts.size)
        val secondAuth = ProtocolJson.decodeFromString(ClientMessage.serializer(), ws.sentTexts[1])
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone"), secondAuth)

        ws.receiveServer(AuthOkMessage(sessionId = "sess-ok"))
        assertEquals(ConnectionState.Connected("TV-PC", "sess-ok", true), transport.connectionState.value)
    }

    @Test
    fun closeCode4001_setsPinRequiredAndHaltsAutoRetry() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, "0000")
        val ws = connector.latest
        ws.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        ws.receiveServer(ErrorMessage(code = "AUTH_FAILED", message = "Bad PIN"))
        ws.simulateClosed(ProtocolConstants.CLOSE_AUTH_FAILED, "AUTH_FAILED")

        assertEquals(
            ConnectionState.PinRequired(hostname = "TV-PC", errorMessage = "Bad PIN"),
            transport.connectionState.value,
        )

        testScheduler.advanceTimeBy(30_000L)
        testScheduler.runCurrent()
        assertEquals(1, connector.connections.size)
    }

    @Test
    fun closeCode4002_setsReplacedElsewhereAndHaltsAutoRetry() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, null)
        val ws = connector.latest
        ws.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = false))
        ws.receiveServer(AuthOkMessage("sess-1"))

        ws.simulateClosed(ProtocolConstants.CLOSE_SESSION_REPLACED, "REPLACED_BY_NEW_SESSION")
        assertEquals(ConnectionState.ReplacedElsewhere, transport.connectionState.value)

        testScheduler.advanceTimeBy(30_000L)
        testScheduler.runCurrent()
        assertEquals(1, connector.connections.size)
    }

    @Test
    fun unexpectedFailure_usesCappedExponentialBackoffAndResetsOnAuthOk() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, null)
        assertEquals(1, connector.connections.size)

        // Attempt 1: 500ms
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        testScheduler.advanceTimeBy(499L)
        testScheduler.runCurrent()
        assertEquals(1, connector.connections.size)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals(2, connector.connections.size)
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)

        // Attempt 2: 1000ms
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(2), transport.connectionState.value)
        testScheduler.advanceTimeBy(999L)
        testScheduler.runCurrent()
        assertEquals(2, connector.connections.size)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals(3, connector.connections.size)

        // Attempt 3: 2000ms
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(3), transport.connectionState.value)
        testScheduler.advanceTimeBy(1999L)
        testScheduler.runCurrent()
        assertEquals(3, connector.connections.size)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals(4, connector.connections.size)

        // Attempt 4: 5000ms
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(4), transport.connectionState.value)
        testScheduler.advanceTimeBy(4999L)
        testScheduler.runCurrent()
        assertEquals(4, connector.connections.size)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals(5, connector.connections.size)

        // Attempt 5: capped at 5000ms
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(5), transport.connectionState.value)
        testScheduler.advanceTimeBy(4999L)
        testScheduler.runCurrent()
        assertEquals(5, connector.connections.size)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals(6, connector.connections.size)

        // AuthOk resets attempt counter back to 1 on next drop
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("sess-2"))
        assertEquals(ConnectionState.Connected("TV-PC", "sess-2"), transport.connectionState.value)

        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)

        // Manual disconnect stops pending reconnect
        transport.disconnect()
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
        testScheduler.advanceTimeBy(10_000L)
        testScheduler.runCurrent()
        assertEquals(6, connector.connections.size)
    }

    @Test
    fun loopbackMockTransport_exercisesAllStatesAndMessages() = runTest {
        val mock = LoopbackMockTransport(
            mockAuthRequired = true,
            mockExpectedPin = "4829",
            mockHostname = "MOCK-LIVINGROOM",
            mockSessionId = "s-99",
        )

        val received = mutableListOf<ServerMessage>()
        val collectJob = backgroundScope.launch {
            mock.incomingMessages.take(4).toList(received)
        }
        testScheduler.runCurrent()

        // Blank PIN -> PinRequired
        mock.connect("192.168.1.10", 9876, null)
        assertEquals(ConnectionState.PinRequired("MOCK-LIVINGROOM", null), mock.connectionState.value)
        assertFalse(mock.send(MoveMessage(1f, 1f, 8)))

        // Wrong PIN -> Error + PinRequired
        mock.submitPin("1111")
        assertEquals(ConnectionState.PinRequired("MOCK-LIVINGROOM", "Wrong PIN"), mock.connectionState.value)

        // Correct PIN -> Connected
        mock.submitPin("4829")
        assertEquals(ConnectionState.Connected("MOCK-LIVINGROOM", "s-99", true), mock.connectionState.value)

        assertTrue(mock.send(MoveMessage(2.5f, -1.0f, 8)))
        assertEquals(listOf(MoveMessage(2.5f, -1.0f, 8)), mock.getSentMessages())
        mock.clearSentMessages()
        assertTrue(mock.getSentMessages().isEmpty())

        mock.simulateServerMessage(PongMessage(12345L))
        testScheduler.runCurrent()
        assertTrue(received.any { it == PongMessage(12345L) })

        mock.simulateNetworkDrop(attempt = 2)
        assertEquals(ConnectionState.Reconnecting(2), mock.connectionState.value)

        mock.simulateCloseCode(ProtocolConstants.CLOSE_AUTH_FAILED)
        assertEquals(ConnectionState.PinRequired("MOCK-LIVINGROOM", "Authentication failed"), mock.connectionState.value)

        mock.simulateCloseCode(ProtocolConstants.CLOSE_SESSION_REPLACED)
        assertEquals(ConnectionState.ReplacedElsewhere, mock.connectionState.value)

        mock.disconnect()
        assertEquals(ConnectionState.Disconnected, mock.connectionState.value)
        collectJob.cancel()
    }
}
