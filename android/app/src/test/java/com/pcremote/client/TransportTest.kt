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
            simulateFailure(IOException("Canceled"))
        }

        fun receiveServer(msg: ServerMessage) {
            listener.onMessage(this, ProtocolJson.encodeToString(ServerMessage.serializer(), msg))
        }

        fun simulateClosed(code: Int, reason: String = "") {
            isClosed = true
            listener.onClosed(this, code, reason)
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
        repeat(3) {
            connector.latest.simulateFailure()
            advance(5000)
        }
        connector.latest.simulateFailure()
        assertEquals(ConnectionState.Reconnecting(4), transport.connectionState.value)
        transport.retryNow()
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)
        assertEquals(5, connector.connections.size)
        advance(10_000) // the cancelled wait must not open a second socket
        assertEquals(5, connector.connections.size)

        connector.latest.receiveServer(HelloMessage(1, "TV-PC", false))
        connector.latest.receiveServer(AuthOkMessage("s1"))
        transport.retryNow()
        assertEquals(ConnectionState.Connected("TV-PC", "s1"), transport.connectionState.value)
        assertEquals(5, connector.connections.size)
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
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)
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
        assertEquals(ConnectionState.Connecting, transport.connectionState.value)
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
        assertEquals(listOf(AuthMessage("1234", "TestPhone")), tail.latest.sent())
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
    fun remote_refusalStopsButHomeKeepsTrying() = runTest {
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
        advance(600)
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
        assertEquals(listOf(AuthMessage("9999", "TestPhone")), tail.latest.sent())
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
}
