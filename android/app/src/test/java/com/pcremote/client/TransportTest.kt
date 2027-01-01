package com.pcremote.client

import okhttp3.Protocol
import okhttp3.Response
import kotlin.concurrent.thread
import javax.net.SocketFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue
import java.net.UnknownHostException
import java.net.URI
import java.net.SocketAddress
import java.net.Socket
import java.net.ServerSocket
import java.net.ProxySelector
import java.net.Proxy
import java.net.InetSocketAddress
import java.net.InetAddress
import com.pcremote.client.data.transport.remoteHostOrNull
import com.pcremote.client.data.transport.isRemoteAddress
import com.pcremote.client.data.transport.SharedAddressException
import com.pcremote.client.data.transport.VpnAccess
import com.pcremote.client.data.transport.VpnLink
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.data.transport.RemoteTarget
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.data.transport.NoDelaySocketFactory
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.PowerTransition
import com.pcremote.client.data.transport.RESTART_MAX_ATTEMPTS
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.data.transport.WebSocketConnector
import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ClipboardGetMessage
import com.pcremote.client.protocol.ControlMessage
import com.pcremote.client.protocol.TurnAckMessage
import com.pcremote.client.protocol.TurnInfo
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.PingMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.PowerResultMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.TimerInfo
import com.pcremote.client.protocol.TimerOutcome
import com.pcremote.client.protocol.TimerStateMessage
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
            simulateFailure(IOException("Canceled"))
        }

        fun receiveServer(msg: ServerMessage) {
            listener.onMessage(this, ProtocolJson.encodeToString(ServerMessage.serializer(), msg))
        }

        fun simulateClosed(code: Int, reason: String = "") {
            isClosed = true
            listener.onClosed(this, code, reason)
        }

        fun simulateClosingThenFailure(code: Int, reason: String = "") {
            listener.onClosing(this, code, reason)
            simulateFailure(IOException("Reset after close frame"))
        }

        fun simulateFailure(t: Throwable = IOException("Connection reset"), httpCode: Int? = null) {
            isClosed = true
            listener.onFailure(this, t, httpCode?.let {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(it).message("").build()
            })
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
            clockMs = { testScheduler.currentTime },
            shareId = "this-app",
        )
    }

    private fun FakeWebSocket.sent() = sentTexts.map { ProtocolJson.decodeFromString(ClientMessage.serializer(), it) }

    private fun TestScope.advance(ms: Long) {
        testScheduler.advanceTimeBy(ms)
        testScheduler.runCurrent()
    }

    private fun TestScope.connected(connector: RecordingConnector): OkHttpWebSocketTransport {
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, null)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s1"))
        return transport
    }

    @Test
    fun connect_noAuthRequired_reachesConnectedWithoutSendingAuth() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, null)
        assertEquals(ConnectionState.Connecting(), transport.connectionState.value)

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
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone", shareId = "this-app"), sentAuth)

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
        assertEquals(ConnectionState.Connecting(), transport.connectionState.value)
        val ws2 = connector.latest
        ws2.receiveServer(HelloMessage(version = 1, hostname = "TV-PC", authRequired = true))
        val sentAuth = ProtocolJson.decodeFromString(ClientMessage.serializer(), ws2.sentTexts.single())
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone", shareId = "this-app"), sentAuth)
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
        assertEquals(AuthMessage(pin = "4829", clientName = "TestPhone", shareId = "this-app"), secondAuth)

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

    /** Fails every attempt until the transport gives up. */
    private fun TestScope.giveUp(transport: OkHttpWebSocketTransport, connector: RecordingConnector) {
        while (transport.connectionState.value != ConnectionState.Unreachable) {
            if (transport.connectionState.value is ConnectionState.Reconnecting) advance(5000)
            else connector.latest.simulateFailure()
        }
    }

    @Test
    fun threeAttemptsThenNothingMore() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)

        transport.connect("192.168.1.50", 9876, null)
        assertEquals(ConnectionState.Connecting(1), transport.connectionState.value)
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(2), transport.connectionState.value)
        advance(1999)
        assertEquals(1, connector.connections.size)
        advance(1)
        assertEquals(2, connector.connections.size)
        assertEquals(ConnectionState.Connecting(2), transport.connectionState.value)
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(3), transport.connectionState.value)
        advance(4999)
        assertEquals(2, connector.connections.size)
        advance(1)
        assertEquals(ConnectionState.Connecting(3), transport.connectionState.value)
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)

        // Neither time, nor the network, nor coming back to the app opens a fourth socket.
        repeat(5) {
            advance(60_000)
            transport.retryNow()
            transport.retryRemote()
            transport.pause()
            transport.resume()
        }
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
        assertEquals(3, connector.connections.size)

        // The user starts again: three new ones.
        transport.connect("192.168.1.50", 9876, null)
        giveUp(transport, connector)
        assertEquals(6, connector.connections.size)
    }

    @Test
    fun cancelClosesSilentUpgradeImmediately() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val job = kotlinx.coroutines.SupervisorJob()
            val transport = OkHttpWebSocketTransport(kotlinx.coroutines.CoroutineScope(job), "TestPhone")
            try {
                transport.connect("127.0.0.1", server.localPort, null)
                server.accept().use { socket ->
                    socket.soTimeout = 2000
                    val reader = socket.getInputStream().bufferedReader()
                    while (checkNotNull(reader.readLine()).isNotEmpty()) Unit
                    // Leave the upgrade unanswered. A queued WebSocket close can't reach this peer.
                    val start = System.nanoTime()
                    transport.disconnect()
                    try {
                        assertEquals(-1, reader.read())
                    } catch (_: java.net.SocketException) {
                        // Reset is also a closed TCP connection.
                    } finally {
                        println("Cancel to TCP close or timeout: ${(System.nanoTime() - start) / 1e6} ms")
                    }
                    assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
                }
            } finally {
                transport.disconnect()
                job.cancel()
            }
        }
    }

    @Test
    fun replacingAnUpgradeCancelsButConnectedPauseFlushesInput() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("pc", 9876, null)
        val first = connector.latest
        transport.connect("other", 9876, null)
        assertTrue(first.isClosed && first.closedCodes.isEmpty())
        val second = connector.latest
        second.receiveServer(HelloMessage(1, "other", false))
        second.receiveServer(AuthOkMessage("session"))
        transport.pause()
        assertEquals(listOf(1000 to "Client disconnect"), second.closedCodes)
    }

    @Test
    fun realSocketsAreCountedTheSame() {
        // OkHttp itself must not dial again behind our back.
        java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val dialed = java.util.concurrent.atomic.AtomicInteger()
            Thread {
                runCatching { while (true) { val socket = server.accept(); dialed.incrementAndGet(); socket.close() } }
            }.apply { isDaemon = true }.start()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
            val transport = OkHttpWebSocketTransport(scope, "TestPhone", backoffDelaysMs = listOf(20L))
            transport.connect("127.0.0.1", server.localPort, null)
            val end = System.nanoTime() + 10_000_000_000L
            while (transport.connectionState.value != ConnectionState.Unreachable && System.nanoTime() < end) Thread.sleep(10)
            transport.retryNow()
            Thread.sleep(300)
            assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
            assertEquals(3, dialed.get())
            scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        }
    }

    @Test
    fun aLostLinkGetsThreeNewAttemptsEachTime() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)
        repeat(2) { outage ->
            val before = connector.connections.size
            connector.latest.simulateFailure()
            assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
            advance(500)
            connector.latest.simulateFailure()
            advance(2000)
            connector.latest.simulateFailure()
            advance(5000)
            assertEquals(ConnectionState.Connecting(3), transport.connectionState.value)
            assertEquals(before + 3, connector.connections.size)
            connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
            assertEquals(ConnectionState.Authenticating("TV-PC", 3), transport.connectionState.value)
            connector.latest.receiveServer(AuthOkMessage("again-$outage"))
            assertTrue(transport.connectionState.value is ConnectionState.Connected)
        }
        connector.latest.simulateFailure()
        giveUp(transport, connector)
        assertEquals(1 + 3 + 3 + 3, connector.connections.size)
    }

    @Test
    fun oneAttemptCountsOnceHoweverItEnds() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, null)
        val first = connector.latest
        first.simulateClosed(1006)
        first.simulateFailure()
        first.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(2), transport.connectionState.value)
        advance(2000)
        first.simulateFailure() // a late echo of the first
        assertEquals(ConnectionState.Connecting(2), transport.connectionState.value)
        connector.latest.simulateFailure()
        connector.latest.simulateClosed(1006)
        advance(5000)
        val last = connector.latest
        last.simulateFailure()
        last.simulateClosed(1006)
        last.receiveServer(HelloMessage(1, "TV-PC", false))
        last.receiveServer(AuthOkMessage("too-late"))
        advance(60_000)
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
        assertEquals(3, connector.connections.size)
    }

    @Test
    fun aSilentPcEndsEachAttempt() = runTest {
        // Nothing at all, a hello without an auth_ok, and no answer to the PIN.
        for ((pin, hello) in listOf(null to null, null to HelloMessage(1, "TV-PC", false), "4829" to HelloMessage(1, "TV-PC", true))) {
            val connector = RecordingConnector()
            val transport = createTransport(connector)
            transport.connect("192.168.1.50", 9876, pin)
            for (n in 1..3) {
                assertEquals(n, connector.connections.size)
                advance(3000)
                hello?.let { connector.latest.receiveServer(it) }
                assertEquals(n, transport.connectionState.value.attempt)
                advance(4999)
                assertEquals(n, transport.connectionState.value.attempt)
                assertFalse(connector.latest.isClosed)
                advance(1)
                assertTrue("the socket is not left open", connector.latest.isClosed)
                if (n < 3) {
                    assertEquals(ConnectionState.Reconnecting(n + 1), transport.connectionState.value)
                    advance(if (n == 1) 2000 else 5000)
                }
            }
        }
    }

    @Test
    fun cancelStopsAtEveryStageForGood() = runTest {
        val stages: List<Pair<String, (RecordingConnector) -> Unit>> = listOf(
            "dialing" to { _ -> },
            "login" to { c -> c.latest.receiveServer(HelloMessage(1, "TV-PC", true)) },
            "first wait" to { c -> c.latest.simulateFailure() },
            "second attempt" to { c -> c.latest.simulateFailure(); advance(2000) },
            "last wait" to { c -> c.latest.simulateFailure(); advance(2000); c.latest.simulateFailure() },
            "last attempt" to { c -> c.latest.simulateFailure(); advance(2000); c.latest.simulateFailure(); advance(5000) },
        )
        for ((name, reach) in stages) {
            val connector = RecordingConnector()
            val transport = createTransport(connector)
            transport.connect("192.168.1.50", 9876, "4829")
            reach(connector)
            assertTrue(name, transport.connectionState.value.attempt != null)
            val dialed = connector.connections.size
            transport.disconnect()
            assertEquals(name, ConnectionState.Disconnected, transport.connectionState.value)
            assertTrue(name, connector.latest.isClosed)

            // The PC answers a moment too late, then everything that could start again happens.
            connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
            connector.latest.receiveServer(AuthOkMessage("late"))
            connector.latest.simulateFailure()
            transport.retryNow()
            transport.retryRemote()
            transport.pause()
            transport.resume()
            advance(60_000)
            assertEquals(name, ConnectionState.Disconnected, transport.connectionState.value)
            assertEquals(name, dialed, connector.connections.size)
        }
    }

    @Test
    fun leavingTheAppGivesNoNewAttempts() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, "4829")
        transport.pause() // during attempt 1: it was dialed, so it counts
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
        assertTrue(connector.latest.isClosed)
        advance(60_000)
        assertEquals(1, connector.connections.size)
        transport.resume()
        assertEquals(ConnectionState.Connecting(2), transport.connectionState.value)
        connector.latest.simulateFailure()
        transport.pause() // during the wait: attempt 3 is still to come
        transport.resume()
        assertEquals(ConnectionState.Connecting(3), transport.connectionState.value)
        transport.resume() // only once per pause
        assertEquals(3, connector.connections.size)
        transport.pause()
        transport.resume()
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
        assertEquals(3, connector.connections.size)

        // A session that worked starts over, with the same PIN.
        transport.connect("192.168.1.50", 9876, "4829")
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(AuthOkMessage("s1"))
        transport.pause()
        transport.resume()
        assertEquals(ConnectionState.Connecting(1), transport.connectionState.value)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        assertEquals(AuthMessage("4829", "TestPhone", "this-app"), connector.latest.sent().single())
        connector.latest.receiveServer(AuthOkMessage("s2"))

        // What the user did in between wins.
        transport.pause()
        transport.forget()
        transport.resume()
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
    }

    @Test
    fun theUsersOwnPinStartsOverAndIsBoundedToo() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, "0000")
        connector.latest.simulateFailure()
        advance(2000)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(ErrorMessage("AUTH_FAILED", "Bad PIN"))
        advance(120_000) // typing takes as long as it takes
        assertTrue(transport.connectionState.value is ConnectionState.PinRequired)
        transport.submitPin("4829")
        assertEquals(ConnectionState.Authenticating("TV-PC", 1), transport.connectionState.value)
        advance(OkHttpWebSocketTransport.ATTEMPT_TIMEOUT_MS)
        assertEquals(ConnectionState.Reconnecting(2), transport.connectionState.value)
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

    @Test
    fun fe04_socketsDisableNagle() {
        NoDelaySocketFactory().createSocket().use { assertTrue(it.tcpNoDelay) }
    }

    @Test
    fun fe11_silentPcDropsOldMovementThenReconnects() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)
        val ws = connector.latest

        advance(1000)
        assertEquals(1, ws.sent().count { it is PingMessage })
        advance(600) // a slow answer is no reason to drop anything yet
        assertTrue(transport.send(MoveMessage(1f, 1f, 8)))
        assertEquals(1, ws.sent().count { it is MoveMessage })

        advance(200)
        val release = MouseButtonMessage(MouseButton.LEFT, MouseAction.UP)
        assertTrue("dropped, but not an error", transport.send(MoveMessage(2f, 2f, 8)))
        assertTrue(transport.send(ScrollMessage(0f, 1f)))
        assertTrue(transport.send(release))
        assertEquals(1, ws.sent().count { it is MoveMessage })
        assertTrue(ws.sent().none { it is ScrollMessage })
        assertEquals(release, ws.sent().last())

        advance(4000)
        assertTrue(transport.connectionState.value is ConnectionState.Connected)
        advance(1300)
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        assertEquals("one unanswered ping at a time", 1, ws.sent().count { it is PingMessage })
    }

    @Test
    fun fe11_answeredPingsKeepTheSessionAndStopWithIt() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)
        val ws = connector.latest
        repeat(20) {
            advance(1000)
            ws.receiveServer(PongMessage(1))
        }
        assertTrue(transport.connectionState.value is ConnectionState.Connected)
        assertEquals(20, ws.sent().count { it is PingMessage })
        transport.disconnect()
        advance(20_000)
        assertEquals(20, ws.sent().count { it is PingMessage })
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
    }

    @Test
    fun fe13_retryNowEndsTheWaitAndIsIgnoredOtherwise() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.retryNow()
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
        assertEquals(0, connector.connections.size)

        transport.connect("192.168.1.50", 9876, null)
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(2), transport.connectionState.value)
        transport.retryNow()
        transport.retryNow() // the attempt under way is left alone
        assertEquals("sooner, but not one more", ConnectionState.Connecting(2), transport.connectionState.value)
        assertEquals(2, connector.connections.size)
        advance(5_000) // the cancelled wait must not open another socket
        assertEquals(2, connector.connections.size)

        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s1"))
        transport.retryNow()
        assertEquals(ConnectionState.Connected("TV-PC", "s1"), transport.connectionState.value)
        assertEquals(2, connector.connections.size)
        connector.latest.simulateFailure()
        assertEquals("attempts start over", ConnectionState.Reconnecting(1), transport.connectionState.value)

        transport.connect("192.168.1.50", 9876, null)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        transport.retryNow()
        assertTrue(transport.connectionState.value is ConnectionState.PinRequired)
    }

    @Test
    fun sec03_pcThatStopsAskingForThePinNeedsConsent() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, "4829")
        val first = connector.latest
        first.receiveServer(HelloMessage(1, "TV-PC", false))
        first.receiveServer(AuthOkMessage("s1"))
        assertEquals(ConnectionState.NoPinConfirmation("TV-PC"), transport.connectionState.value)
        assertTrue(first.isClosed)
        assertTrue("nothing is sent, least of all the PIN", first.sentTexts.isEmpty())
        advance(30_000)
        assertEquals(1, connector.connections.size)

        transport.acceptNoPin()
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s2"))
        assertEquals(ConnectionState.Connected("TV-PC", "s2"), transport.connectionState.value)

        // The consent also covers automatic reconnects.
        connector.latest.simulateFailure()
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s3"))
        assertEquals(ConnectionState.Connected("TV-PC", "s3"), transport.connectionState.value)
    }

    @Test
    fun sec13_oversizedMessageIsIgnored() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, null)
        connector.latest.receiveServer(HelloMessage(1, "x".repeat(300_000), false))
        assertEquals(ConnectionState.Connecting(), transport.connectionState.value)
        connector.latest.receiveServer(HelloMessage(1, "x".repeat(1000), false))
        assertEquals(ConnectionState.Authenticating("x".repeat(64)), transport.connectionState.value)
    }

    // -- remote route (Tailscale) ---------------------------------------------------------

    private class FakeVpn(
        var on: Boolean = true,
        var routes: Boolean = true,
        var dns: Map<String, List<String>> = emptyMap(),
        override val socketFactory: SocketFactory = SocketFactory.getDefault(),
    ) : VpnLink, VpnAccess {
        var onResolve: () -> Unit = {}
        override fun current(): VpnLink? = takeIf { on }
        override fun reaches(ip: String) = routes
        override fun resolve(name: String): List<InetAddress> {
            onResolve()
            return dns[name]?.map(InetAddress::getByName) ?: throw UnknownHostException(name)
        }
    }

    private fun TestScope.remoteTransport(home: RecordingConnector, tail: RecordingConnector, vpn: FakeVpn) =
        OkHttpWebSocketTransport(
            scope = backgroundScope, clientName = "TestPhone", backoffDispatcher = StandardTestDispatcher(testScheduler),
            connector = home, clockMs = { testScheduler.currentTime }, vpn = vpn, remoteConnector = { tail },
            shareId = "this-app",
        )

    private fun OkHttpWebSocketTransport.problem() = (connectionState.value as? ConnectionState.RouteFailed)?.problem

    private val name = "tv-pc.example.ts.net"

    @Test
    fun remoteAddresses_areToldApartFromHomeOnes() {
        for (ip in listOf("100.64.0.1", "100.127.255.255")) assertEquals(ip, remoteHostOrNull(" $ip "))
        assertEquals(name, remoteHostOrNull("TV-PC.Example.ts.net."))
        for (bad in listOf("100.63.1.1", "100.128.0.1", "100.064.0.1", "100.64.0", "ts.net", "pc.ts.net", "tv-pc",
            "192.168.1.5", "fd7a:115c:a1e0::1", "pc.example.ts.net.evil.com", "a b.example.ts.net", "")) {
            assertNull(bad, remoteHostOrNull(bad))
        }
        // Not usable, but not a home address either.
        for (odd in listOf("fd7a:115c:a1e0::1", "[fd7a:115c:a1e0:ab::1]", "pc.ts.net")) assertTrue(odd, isRemoteAddress(odd))
        for (home in listOf("192.168.1.5", "10.0.0.2", "tv-pc", "fd00::1", "100.63.1.1")) assertFalse(home, isRemoteAddress(home))
    }

    @Test
    fun remote_usesOnlyTheVpnAndTheCheckedAddress() = runTest {
        val home = RecordingConnector()
        val tail = RecordingConnector()
        val vpn = FakeVpn(dns = mapOf(name to listOf("100.101.102.103", "fd7a:115c:a1e0::5")))
        val transport = remoteTransport(home, tail, vpn)
        transport.connect(name, 9876, null, RemoteTarget())
        assertEquals(ConnectionState.Connecting(), transport.connectionState.value)
        testScheduler.runCurrent()
        assertEquals("http://100.101.102.103:9876/ws", tail.latest.request.url.toString())
        tail.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        assertEquals(ConnectionState.PinRequired("TV-PC", null, "100.101.102.103"), transport.connectionState.value)

        // Between showing the PC and the PIN, the name starts to lead elsewhere: the PIN stays here.
        vpn.dns = mapOf(name to listOf("100.66.6.6"))
        transport.submitPin("1234")
        testScheduler.runCurrent()
        assertEquals(RouteProblem.ADDRESS_CHANGED, transport.problem())
        assertEquals(1, tail.connections.size)

        vpn.dns = mapOf(name to listOf("100.101.102.103"))
        transport.submitPin("1234")
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        assertEquals(listOf(AuthMessage("1234", "TestPhone", "this-app")), tail.latest.sent())
        tail.latest.receiveServer(AuthOkMessage("s1"))
        assertEquals(ConnectionState.Connected("TV-PC", "s1", true, remoteIp = "100.101.102.103"), transport.connectionState.value)
        assertTrue(home.connections.isEmpty())
        transport.disconnect()
    }

    @Test
    fun remote_withoutVpnOpensNothingAndWaitsForIt() = runTest {
        val home = RecordingConnector()
        val tail = RecordingConnector()
        val vpn = FakeVpn(on = false)
        val transport = remoteTransport(home, tail, vpn)
        transport.connect("100.101.102.103", 9876, "1234", RemoteTarget("100.101.102.103", "TV-PC"))
        advance(60_000)
        assertEquals(RouteProblem.VPN_OFF, transport.problem())
        vpn.on = true
        vpn.routes = false // another VPN, or Tailscale without this PC
        transport.retryRemote()
        testScheduler.runCurrent()
        assertEquals(RouteProblem.VPN_OFF, transport.problem())
        transport.retryNow() // Wi-Fi alone doesn't help
        assertEquals(RouteProblem.VPN_OFF, transport.problem())
        assertTrue(home.connections.isEmpty() && tail.connections.isEmpty())

        vpn.routes = true
        transport.retryRemote()
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        tail.latest.receiveServer(AuthOkMessage("s1"))
        assertTrue(transport.connectionState.value is ConnectionState.Connected)

        // The VPN drops during the session: again no other way is tried.
        vpn.on = false
        tail.latest.simulateFailure()
        advance(60_000)
        assertEquals(RouteProblem.VPN_OFF, transport.problem())
        assertEquals(1, tail.connections.size)
        transport.disconnect()
        vpn.on = true
        transport.retryRemote() // the user stopped it
        advance(60_000)
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
        assertTrue(home.connections.isEmpty())
    }

    @Test
    fun remote_vpnThatComesAndGoesGivesNoNewAttempts() = runTest {
        val tail = RecordingConnector()
        val vpn = FakeVpn()
        val transport = remoteTransport(RecordingConnector(), tail, vpn)
        transport.connect("100.64.0.1", 9876, "1234", RemoteTarget())
        for (n in 1..3) {
            testScheduler.runCurrent()
            assertEquals(ConnectionState.Connecting(n), transport.connectionState.value)
            assertEquals(n, tail.connections.size)
            tail.latest.simulateFailure()
            if (n == 3) break
            // Off during the wait, and back several times: nothing was dialed meanwhile, so nothing is lost either.
            vpn.on = false
            transport.retryRemote()
            testScheduler.runCurrent()
            assertEquals(RouteProblem.VPN_OFF, transport.problem())
            repeat(3) {
                transport.retryRemote()
                testScheduler.runCurrent()
            }
            transport.pause()
            transport.resume()
            testScheduler.runCurrent()
            assertEquals(RouteProblem.VPN_OFF, transport.problem())
            vpn.on = true
            transport.retryRemote()
        }
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
        repeat(5) {
            transport.retryRemote()
            advance(60_000)
        }
        assertEquals(3, tail.connections.size)
    }

    @Test
    fun remote_rejectsUnclearNames() = runTest {
        val tail = RecordingConnector()
        val vpn = FakeVpn()
        val transport = remoteTransport(RecordingConnector(), tail, vpn)
        for (answer in listOf(emptyList(), listOf("192.168.1.5"), listOf("100.64.0.1", "100.64.0.2"),
            listOf("100.64.0.1", "8.8.8.8"), listOf("100.64.0.1", "2001:db8::1"), listOf("fd7a:115c:a1e0::5"))) {
            vpn.dns = mapOf(name to answer)
            transport.connect(name, 9876, "1234", RemoteTarget())
            testScheduler.runCurrent()
            assertEquals("$answer", RouteProblem.NAME_NOT_FOUND, transport.problem())
        }
        vpn.dns = emptyMap()
        transport.connect(name, 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        assertEquals(RouteProblem.NAME_NOT_FOUND, transport.problem())
        assertTrue(tail.connections.isEmpty())
    }

    @Test
    fun remote_dnsGapDuringASessionIsWaitedOut() = runTest {
        val tail = RecordingConnector()
        val vpn = FakeVpn(dns = mapOf(name to listOf("100.64.0.1")))
        val transport = remoteTransport(RecordingConnector(), tail, vpn)
        transport.connect(name, 9876, "1234", RemoteTarget("100.64.0.1", "TV-PC"))
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        tail.latest.receiveServer(AuthOkMessage("s1"))
        vpn.dns = emptyMap()
        tail.latest.simulateFailure()
        advance(2_000)
        assertTrue(transport.connectionState.value is ConnectionState.Reconnecting)
        vpn.dns = mapOf(name to listOf("100.64.0.9"))
        advance(10_000)
        assertEquals(RouteProblem.ADDRESS_CHANGED, transport.problem())
        assertEquals(1, tail.connections.size)
    }

    @Test
    fun remote_refusalStopsButHomeUsesItsAttempts() = runTest {
        val home = RecordingConnector()
        val tail = RecordingConnector()
        val transport = remoteTransport(home, tail, FakeVpn())
        transport.connect("100.64.0.1", 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        tail.latest.simulateFailure(httpCode = 403)
        advance(60_000)
        assertEquals(RouteProblem.REFUSED, transport.problem())
        transport.retryRemote()
        advance(60_000)
        assertEquals(1, tail.connections.size)

        transport.connect("192.168.1.5", 9876, null)
        home.latest.simulateFailure(httpCode = 403)
        advance(2000)
        assertEquals(2, home.connections.size)
        transport.disconnect()
    }

    @Test
    fun remote_neverGoesOnWithoutPin() = runTest {
        val tail = RecordingConnector()
        val transport = remoteTransport(RecordingConnector(), tail, FakeVpn())
        for (pin in listOf(null, "1234")) {
            transport.connect("100.64.0.1", 9876, pin, RemoteTarget())
            testScheduler.runCurrent()
            val socket = tail.latest
            socket.receiveServer(HelloMessage(1, "TV-PC", false))
            socket.receiveServer(AuthOkMessage("s1"))
            assertEquals(RouteProblem.PIN_OFF, transport.problem())
            assertTrue(socket.isClosed && socket.sentTexts.isEmpty())
            transport.acceptNoPin()
            advance(60_000)
            assertEquals(RouteProblem.PIN_OFF, transport.problem())
        }
        assertEquals(2, tail.connections.size)
    }

    @Test
    fun remote_otherPcAtTheAddressGetsNoSavedPin() = runTest {
        val tail = RecordingConnector()
        val transport = remoteTransport(RecordingConnector(), tail, FakeVpn())
        transport.connect("100.64.0.1", 9876, "1234", RemoteTarget("100.64.0.1", "TV-PC"))
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "OTHER-PC", true))
        val asked = transport.connectionState.value as ConnectionState.PinRequired
        assertEquals("OTHER-PC", asked.hostname)
        assertTrue(asked.errorMessage!!.contains("TV-PC"))
        assertTrue(tail.latest.sentTexts.isEmpty())
        transport.submitPin("9999")
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "OTHER-PC", true))
        assertEquals(listOf(AuthMessage("9999", "TestPhone", "this-app")), tail.latest.sent())
    }

    @Test
    fun forget_dropsTheTargetAndIgnoresWhatWasUnderWay() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        for (stage in listOf("dialing", "login", "waiting", "connected")) {
            transport.connect("192.168.1.50", 9876, "1111")
            val ws = connector.latest
            when (stage) {
                "login" -> ws.receiveServer(HelloMessage(1, "TV-PC", true))
                "waiting" -> ws.simulateFailure()
                "connected" -> { ws.receiveServer(HelloMessage(1, "TV-PC", true)); ws.receiveServer(AuthOkMessage("s")) }
            }
            val dials = connector.connections.size
            transport.forget()
            ws.receiveServer(HelloMessage(1, "TV-PC", true))
            ws.receiveServer(AuthOkMessage("late"))
            ws.simulateClosed(1006)
            transport.retryNow()
            transport.submitPin("1111") // without an address there is nowhere to send it
            advance(60_000)
            assertEquals(stage, ConnectionState.Disconnected, transport.connectionState.value)
            assertEquals(stage, dials, connector.connections.size)
        }
    }

    @Test
    fun remote_wrongPinAndTakeoverStopLikeAtHome() = runTest {
        val tail = RecordingConnector()
        val transport = remoteTransport(RecordingConnector(), tail, FakeVpn())
        transport.connect("100.64.0.1", 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        tail.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        tail.latest.simulateClosed(ProtocolConstants.CLOSE_AUTH_FAILED)
        transport.retryRemote()
        advance(60_000)
        assertTrue(transport.connectionState.value is ConnectionState.PinRequired)
        transport.connect("100.64.0.1", 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        tail.latest.simulateClosed(ProtocolConstants.CLOSE_SESSION_REPLACED)
        transport.retryRemote()
        advance(60_000)
        assertEquals(ConnectionState.ReplacedElsewhere, transport.connectionState.value)
        assertEquals(2, tail.connections.size)
    }

    @Test
    fun remote_lateNameAnswerIsIgnored() = runTest {
        val home = RecordingConnector()
        val tail = RecordingConnector()
        val vpn = FakeVpn(dns = mapOf(name to listOf("100.64.0.1")))
        val transport = remoteTransport(home, tail, vpn)
        vpn.onResolve = { transport.connect("192.168.1.5", 9876, null) }
        transport.connect(name, 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        assertTrue(tail.connections.isEmpty())
        home.latest.receiveServer(HelloMessage(1, "HOME-PC", false))
        home.latest.receiveServer(AuthOkMessage("s1"))
        assertEquals(ConnectionState.Connected("HOME-PC", "s1"), transport.connectionState.value)
        vpn.onResolve = { transport.disconnect() }
        transport.connect(name, 9876, "1234", RemoteTarget())
        testScheduler.runCurrent()
        assertEquals(ConnectionState.Disconnected, transport.connectionState.value)
        assertTrue(tail.connections.isEmpty())
    }

    @Test
    fun home_neverOpensATailscaleAddress() = runTest {
        val home = RecordingConnector()
        val transport = remoteTransport(home, RecordingConnector(), FakeVpn())
        transport.connect("100.64.0.1", 9876, "1234")
        assertEquals(RouteProblem.FULL_NAME_NEEDED, transport.problem())
        assertTrue(home.connections.isEmpty())
        transport.connect("tv-pc", 9876, "1234") // a short MagicDNS name: found out when it is looked up
        home.latest.simulateFailure(SharedAddressException("tv-pc"))
        advance(60_000)
        assertEquals(RouteProblem.FULL_NAME_NEEDED, transport.problem())
        assertEquals(1, home.connections.size)
    }

    @Test
    fun remoteClient_followsNoRedirectAndUsesNoProxy() {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            val asked = LinkedBlockingQueue<String>()
            thread(isDaemon = true) {
                while (true) {
                    val socket = try { server.accept() } catch (_: IOException) { return@thread }
                    socket.use {
                        val lines = it.getInputStream().bufferedReader()
                        val request = StringBuilder()
                        while (true) request.append(lines.readLine().takeUnless(String?::isNullOrEmpty) ?: break).append('\n')
                        asked += request.toString()
                        it.getOutputStream().write(("HTTP/1.1 302 Found\r\nLocation: http://100.64.0.2:9876/ws\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                    }
                }
            }
            val targets = mutableListOf<InetSocketAddress>()
            // The "VPN": notes where the app wants to go, and leads to the test server.
            val vpn = FakeVpn(socketFactory = object : SocketFactory() {
                override fun createSocket() = object : Socket() {
                    override fun connect(address: SocketAddress, timeout: Int) {
                        targets += address as InetSocketAddress
                        super.connect(server.localSocketAddress, timeout)
                    }
                }
                override fun createSocket(host: String?, port: Int) = error("unused")
                override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = error("unused")
                override fun createSocket(host: InetAddress?, port: Int) = error("unused")
                override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = error("unused")
            })
            val before = ProxySelector.getDefault()
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI) = listOf(Proxy(Proxy.Type.HTTP, server.localSocketAddress))
                override fun connectFailed(uri: URI?, address: SocketAddress?, e: IOException?) = Unit
            })
            try {
                val failure = LinkedBlockingQueue<Int>()
                OkHttpWebSocketTransport.defaultConnector(OkHttpWebSocketTransport.remoteOkHttpClient(vpn)).connect(
                    Request.Builder().url("http://100.64.0.1:9876/ws").build(),
                    object : WebSocketListener() {
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            failure += response?.code ?: -1
                        }
                    })
                assertEquals(302, failure.poll(10, TimeUnit.SECONDS))
            } finally {
                ProxySelector.setDefault(before)
            }
            assertEquals(listOf(InetSocketAddress("100.64.0.1", 9876)), targets)
            assertTrue(asked.single().startsWith("GET /ws HTTP/1.1")) // a proxy would get the whole URL
        }
    }

    /** Logged in at a PC that lets two phones take turns. */
    private fun TestScope.sharing(connector: RecordingConnector, turns: TurnInfo? = TurnInfo("free", 4)): OkHttpWebSocketTransport {
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, "4829")
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(AuthOkMessage("s1", turns = turns))
        connector.latest.sentTexts.clear()
        return transport
    }

    private val OkHttpWebSocketTransport.turns get() = (connectionState.value as ConnectionState.Connected).turns

    @Test
    fun turns_theShareIdIsTheSameForTheWholeRun() = runTest {
        // The app doesn't pass one, and never saves it.
        fun id(): String {
            val connector = RecordingConnector()
            val transport = OkHttpWebSocketTransport(backgroundScope, "TestPhone", StandardTestDispatcher(testScheduler), connector = connector)
            transport.connect("192.168.1.50", 9876, "4829")
            connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
            transport.disconnect()
            return (connector.latest.sent().single() as AuthMessage).shareId!!
        }
        val first = id()
        assertTrue(first, first.matches(Regex("[A-Za-z0-9-]{8,64}")))
        assertEquals(first, id())
    }

    @Test
    fun turns_onlyThePhoneInControlActs() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector)
        val ws = connector.latest
        assertEquals(Turns(), transport.turns)
        assertTrue(transport.send(MoveMessage(1f, 1f, 8), "s1"))
        ws.receiveServer(ControlMessage("yours", 5))
        assertEquals(Turns(), transport.turns)
        assertTrue(transport.send(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN), "s1"))

        ws.sentTexts.clear()
        ws.receiveServer(ControlMessage("busy", 6))
        assertEquals(Turns(busy = true, lost = 1), transport.turns)
        for (action in listOf(MoveMessage(1f, 1f, 8), ScrollMessage(0f, 1f), MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN),
            ClipboardGetMessage("c1"))) assertFalse("$action", transport.send(action, "s1"))
        // A release and what only reads still go out, and the connection is alive.
        assertTrue(transport.send(MouseButtonMessage(MouseButton.LEFT, MouseAction.UP), "s1"))
        assertTrue(transport.send(PingMessage(1), "s1"))
        assertEquals(listOf(TurnAckMessage(6), MouseButtonMessage(MouseButton.LEFT, MouseAction.UP), PingMessage(1)), ws.sent())

        ws.receiveServer(ControlMessage("free", 6))
        assertEquals(Turns(busy = false, lost = 1), transport.turns)
        assertTrue(transport.send(MoveMessage(1f, 1f, 8), "s1"))
        ws.receiveServer(ControlMessage("yours", 7))
        assertEquals("a turn of our own loses nothing", Turns(busy = false, lost = 1), transport.turns)
    }

    @Test
    fun turns_theAnswerGoesOutBeforeAnythingNew() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector, TurnInfo("busy", 4))
        assertEquals("the other phone was there first", Turns(busy = true), transport.turns)
        // Whoever acts as soon as the state changes is behind the answer in the queue.
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            transport.connectionState.collect {
                if ((it as? ConnectionState.Connected)?.turns?.busy == false) transport.send(MoveMessage(1f, 0f, 8), "s1")
            }
        }
        connector.latest.receiveServer(ControlMessage("free", 4))
        assertEquals(listOf(TurnAckMessage(4), MoveMessage(1f, 0f, 8)), connector.latest.sent())
    }

    @Test
    fun turns_anInterruptionCountsAlsoWhenItIsOverAlready() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector)
        val ws = connector.latest
        ws.receiveServer(ControlMessage("yours", 5))
        ws.receiveServer(ControlMessage("free", 6)) // turn 6 was the other phone's
        assertEquals(Turns(busy = false, lost = 1), transport.turns)
        ws.receiveServer(ControlMessage("free", 6)) // said again
        ws.receiveServer(ControlMessage("yours", 7))
        ws.receiveServer(ControlMessage("free", 7)) // our own pause
        assertEquals(Turns(busy = false, lost = 1), transport.turns)
        ws.receiveServer(ControlMessage("busy", 8))
        ws.receiveServer(ControlMessage("free", 8))
        assertEquals(Turns(busy = false, lost = 2), transport.turns)
        // A word from a newer PC: not ours, but nobody is in the way as far as this app knows.
        ws.receiveServer(ControlMessage("resting", 9))
        assertEquals(Turns(busy = false, lost = 3), transport.turns)
    }

    @Test
    fun turns_withoutThemEverythingIsAsBefore() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector, turns = null)
        assertNull(transport.turns)
        connector.latest.receiveServer(ControlMessage("busy", 9))
        assertNull(transport.turns)
        assertTrue(connector.latest.sentTexts.isEmpty())
        assertTrue(transport.send(MoveMessage(1f, 1f, 8), "s1"))
    }

    @Test
    fun turns_waitingIsConnectedAndUsesNoAttempts() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector)
        val ws = connector.latest
        ws.receiveServer(ControlMessage("busy", 5))
        repeat(120) { // two minutes in which only the other phone is used
            advance(1000)
            ws.receiveServer(PongMessage(0))
        }
        assertEquals(Turns(busy = true, lost = 1), transport.turns)
        assertEquals(1, connector.connections.size)
        assertTrue(ws.sent().drop(1).all { it is PingMessage })

        // A lost link gets all three attempts, and the wait counts for nothing.
        ws.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(AuthOkMessage("s2", turns = TurnInfo("busy", 5)))
        assertEquals("a new session starts to count again", Turns(busy = true), transport.turns)
        connector.latest.receiveServer(ControlMessage("free", 5))
        assertEquals(Turns(), transport.turns)
    }

    @Test
    fun turns_aThirdPhoneIsToldAndDoesNotTryAgain() = runTest {
        val connector = RecordingConnector()
        val transport = createTransport(connector)
        transport.connect("192.168.1.50", 9876, "4829")
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.simulateClosed(ProtocolConstants.CLOSE_TWO_PHONES, "TWO_PHONES")
        assertEquals(ConnectionState.TwoPhones, transport.connectionState.value)
        advance(60_000)
        transport.retryNow()
        assertEquals(1, connector.connections.size)
        // The user can: with the same PIN.
        transport.connect("192.168.1.50", 9876, "4829")
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(AuthOkMessage("s1", turns = TurnInfo("free", 1)))
        assertEquals(Turns(), transport.turns)
    }

    @Test
    fun turns_aLateWordOfAnOldConnectionChangesNothing() = runTest {
        val connector = RecordingConnector()
        val transport = sharing(connector)
        val old = connector.latest
        old.simulateFailure()
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", true))
        connector.latest.receiveServer(AuthOkMessage("s2", turns = TurnInfo("free", 9)))
        old.sentTexts.clear()
        old.receiveServer(ControlMessage("busy", 10))
        assertEquals(Turns(), transport.turns)
        assertTrue(old.sentTexts.isEmpty())
    }

    // -- intentional power transitions vs unexpected connection losses ---------------------

    @Test
    fun acknowledgedShutdownSuppressesAutoReconnectEvenOnAbruptTcpFailure() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)
        val ws = connector.latest

        ws.receiveServer(PowerResultMessage("shutdown", "ok"))
        ws.simulateFailure()

        assertEquals(ConnectionState.PowerOffline(PowerTransition.SHUTDOWN), transport.connectionState.value)
        repeat(5) {
            advance(60_000)
            transport.retryNow()
            transport.retryRemote()
            transport.pause()
            transport.resume()
        }
        assertEquals(ConnectionState.PowerOffline(PowerTransition.SHUTDOWN), transport.connectionState.value)
        assertEquals("zero reconnect attempts after acknowledged shutdown", 1, connector.connections.size)

        // Manual reconnect starts a fresh normal cycle.
        transport.connect("192.168.1.50", 9876, null)
        assertEquals(ConnectionState.Connecting(1), transport.connectionState.value)
        assertEquals(2, connector.connections.size)
    }

    @Test
    fun failedOrExpiredOrCanceledPowerCommandStillReconnectsOnUnexpectedDrop() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)

        // 1. Failed shutdown -> unexpected drop reconnects normally.
        connector.latest.receiveServer(PowerResultMessage("shutdown", "failed"))
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s2"))

        // 2. Sleep ok followed by sleep failed -> disarmed -> unexpected drop reconnects.
        connector.latest.receiveServer(PowerResultMessage("sleep", "ok"))
        connector.latest.receiveServer(PowerResultMessage("sleep", "failed"))
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s3"))

        // 3. Shutdown ok, then explicitly cleared (e.g. blocked by an app past 60 s) -> reconnects.
        connector.latest.receiveServer(PowerResultMessage("shutdown", "ok"))
        transport.clearExpectedPower()
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
        advance(500)
        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s4"))

        // 4. Shutdown ok, then expectation TTL expires while still connected -> reconnects.
        connector.latest.receiveServer(PowerResultMessage("shutdown", "ok"))
        repeat(70) {
            advance(1000)
            connector.latest.receiveServer(PongMessage(it.toLong()))
        }
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), transport.connectionState.value)
    }

    @Test
    fun manualWindowsShutdownAndSleepCloseReasonsSuppressReconnect() = runTest {
        val cases = listOf(
            ProtocolConstants.REASON_PC_SHUTTING_DOWN to PowerTransition.SHUTDOWN,
            ProtocolConstants.REASON_PC_SLEEPING to PowerTransition.SLEEP,
            ProtocolConstants.REASON_PC_HIBERNATING to PowerTransition.HIBERNATE,
        )
        for ((reason, expected) in cases) {
            // Normal WebSocket close handshake (onClosed)
            val c1 = RecordingConnector()
            val t1 = connected(c1)
            c1.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, reason)
            assertEquals(reason, ConnectionState.PowerOffline(expected), t1.connectionState.value)
            advance(60_000)
            assertEquals(reason, 1, c1.connections.size)

            // Close frame received in onClosing followed by abrupt TCP reset (onFailure)
            val c2 = RecordingConnector()
            val t2 = connected(c2)
            c2.latest.simulateClosingThenFailure(ProtocolConstants.CLOSE_GOING_AWAY, reason)
            assertEquals("$reason via onClosing", ConnectionState.PowerOffline(expected), t2.connectionState.value)
            advance(60_000)
            assertEquals("$reason via onClosing", 1, c2.connections.size)
        }

        // Ordinary 1001 (server restart / settings changed) still auto-reconnects.
        val c3 = RecordingConnector()
        val t3 = connected(c3)
        c3.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, "SETTINGS_CHANGED")
        assertEquals(ConnectionState.Reconnecting(1), t3.connectionState.value)
    }

    @Test
    fun restartEntersWaitingStateThenBoundedGentleReconnectAndSupportsCancelAndPause() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)

        // Server notifies PC_RESTARTING -> enters RestartWaiting (15 s grace wait, 0 dials).
        connector.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, ProtocolConstants.REASON_PC_RESTARTING)
        assertEquals(ConnectionState.RestartWaiting, transport.connectionState.value)
        assertTrue(transport.connectionState.value.isTrying)

        // Wi-Fi callback does not skip the reboot grace period.
        transport.retryNow()
        advance(OkHttpWebSocketTransport.DEFAULT_RESTART_INITIAL_DELAY_MS - 1)
        assertEquals(ConnectionState.RestartWaiting, transport.connectionState.value)
        assertEquals(1, connector.connections.size)

        // Grace period ends -> attempt 1 of RESTART_MAX_ATTEMPTS.
        advance(1)
        assertEquals(ConnectionState.Connecting(1, RESTART_MAX_ATTEMPTS), transport.connectionState.value)
        assertEquals(2, connector.connections.size)

        // Fail all remaining restart attempts -> bounded stop at Unreachable (no 7th dial).
        val restartDelays = OkHttpWebSocketTransport.DEFAULT_RESTART_BACKOFF_DELAYS_MS
        for (i in 1 until RESTART_MAX_ATTEMPTS) {
            connector.latest.simulateFailure()
            assertEquals(ConnectionState.Reconnecting(i + 1, RESTART_MAX_ATTEMPTS), transport.connectionState.value)
            val wait = restartDelays[(i - 1).coerceAtMost(restartDelays.lastIndex)]
            advance(wait - 1)
            assertEquals(ConnectionState.Reconnecting(i + 1, RESTART_MAX_ATTEMPTS), transport.connectionState.value)
            advance(1)
            assertEquals(ConnectionState.Connecting(i + 1, RESTART_MAX_ATTEMPTS), transport.connectionState.value)
        }
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Unreachable, transport.connectionState.value)
        val totalDials = connector.connections.size
        assertEquals(1 + RESTART_MAX_ATTEMPTS, totalDials)
        advance(120_000)
        assertEquals(totalDials, connector.connections.size)

        // Successful reconnect on attempt 2 after restart resets normal 3-attempt budget.
        val c2 = RecordingConnector()
        val t2 = connected(c2)
        c2.latest.receiveServer(PowerResultMessage("restart", "ok"))
        c2.latest.simulateFailure()
        assertEquals(ConnectionState.RestartWaiting, t2.connectionState.value)
        advance(OkHttpWebSocketTransport.DEFAULT_RESTART_INITIAL_DELAY_MS)
        c2.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(2, RESTART_MAX_ATTEMPTS), t2.connectionState.value)
        advance(10_000)
        c2.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        assertEquals(ConnectionState.Authenticating("TV-PC", 2, RESTART_MAX_ATTEMPTS), t2.connectionState.value)
        c2.latest.receiveServer(AuthOkMessage("after-reboot"))
        assertTrue(t2.connectionState.value is ConnectionState.Connected)
        c2.latest.simulateFailure()
        assertEquals("normal 3-attempt budget restored", ConnectionState.Reconnecting(1, 3), t2.connectionState.value)

        // Cancel during RestartWaiting stops immediately and never dials again.
        val c3 = RecordingConnector()
        val t3 = connected(c3)
        c3.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, ProtocolConstants.REASON_PC_RESTARTING)
        assertEquals(ConnectionState.RestartWaiting, t3.connectionState.value)
        t3.disconnect()
        assertEquals(ConnectionState.Disconnected, t3.connectionState.value)
        advance(120_000)
        assertEquals(1, c3.connections.size)

        // Background pause during RestartWaiting stops timers; foreground resume dials attempt 1 of 6.
        val c4 = RecordingConnector()
        val t4 = connected(c4)
        c4.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, ProtocolConstants.REASON_PC_RESTARTING)
        t4.pause()
        assertEquals(ConnectionState.Disconnected, t4.connectionState.value)
        advance(60_000)
        assertEquals("no background activity", 1, c4.connections.size)
        t4.resume()
        assertEquals(ConnectionState.Connecting(1, RESTART_MAX_ATTEMPTS), t4.connectionState.value)
        assertEquals(2, c4.connections.size)
    }

    @Test
    fun briefPauseDoesNotSpendRestartGracePeriodOrBackoffEarly() = runTest {
        val connector = RecordingConnector()
        val link = connected(connector)
        connector.latest.simulateClosed(ProtocolConstants.CLOSE_GOING_AWAY, ProtocolConstants.REASON_PC_RESTARTING)
        advance(1_000)
        link.pause()
        advance(2_000)
        link.resume()
        assertEquals(ConnectionState.RestartWaiting, link.connectionState.value)
        advance(11_999)
        assertEquals(1, connector.connections.size)
        advance(1)
        assertEquals(ConnectionState.Connecting(1, RESTART_MAX_ATTEMPTS), link.connectionState.value)
        connector.latest.simulateFailure()
        link.pause()
        advance(500)
        link.resume()
        link.retryNow() // registering the foreground Wi-Fi callback can report the same network
        advance(9_499)
        assertEquals(2, connector.connections.size)
        advance(1)
        assertEquals(ConnectionState.Connecting(2, RESTART_MAX_ATTEMPTS), link.connectionState.value)
    }

    @Test
    fun sleepTimerExecutingSuppressesReconnectAndBlockedDisarmsIt() = runTest {
        val connector = RecordingConnector()
        val transport = connected(connector)
        connector.latest.receiveServer(TimerStateMessage(
            actions = listOf("sleep", "shutdown", "hibernate"),
            timer = TimerInfo("t1", 1, "executing", "hibernate", 60, 0),
        ))
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.PowerOffline(PowerTransition.HIBERNATE), transport.connectionState.value)
        advance(60_000)
        assertEquals(1, connector.connections.size)

        // Timer shutdown blocked -> disarms expectation -> later unexpected drop reconnects.
        val c2 = RecordingConnector()
        val t2 = connected(c2)
        c2.latest.receiveServer(TimerStateMessage(
            actions = listOf("shutdown"),
            timer = TimerInfo("t2", 1, "executing", "shutdown", 60, 0),
        ))
        c2.latest.receiveServer(TimerStateMessage(
            actions = listOf("shutdown"),
            timer = null,
            last = TimerOutcome("shutdown", "blocked", 100L),
        ))
        c2.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(1), t2.connectionState.value)
    }
}
