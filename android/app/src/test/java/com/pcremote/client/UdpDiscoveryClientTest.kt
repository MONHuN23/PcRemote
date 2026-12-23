package com.pcremote.client

import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.DiscoverySocket
import com.pcremote.client.data.UdpDiscoveryClient
import com.pcremote.client.protocol.AnnounceReply
import com.pcremote.client.protocol.DiscoverProbe
import com.pcremote.client.protocol.DiscoveryMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException

class UdpDiscoveryClientTest {

    private data class ScriptedDatagram(
        val bytes: ByteArray,
        val sender: InetAddress,
    )

    private class FakeDiscoverySocket(
        private val failingTargets: Set<InetAddress> = emptySet(),
        private val incoming: ArrayDeque<ScriptedDatagram> = ArrayDeque(),
        private val answerFromProbe: Int = 1,
    ) : DiscoverySocket {
        override var broadcast: Boolean = false
        override var soTimeout: Int = 0
        var closed: Boolean = false
        val sentPackets = mutableListOf<Pair<InetAddress, String>>()

        override fun send(packet: DatagramPacket) {
            if (packet.address in failingTargets) {
                throw IOException("Simulated interface send error for ${packet.address}")
            }
            val payload = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
            sentPackets += packet.address to payload
            assertEquals(ProtocolConstants.DEFAULT_DISCOVERY_PORT, packet.port)
        }

        override fun receive(packet: DatagramPacket) {
            if (incoming.isEmpty() || sentPackets.size < answerFromProbe) {
                throw SocketTimeoutException("No more packets")
            }
            val next = incoming.removeFirst()
            next.bytes.copyInto(packet.data, destinationOffset = 0)
            packet.length = next.bytes.size
            packet.address = next.sender
            packet.port = ProtocolConstants.DEFAULT_DISCOVERY_PORT
        }

        override fun close() {
            closed = true
        }
    }

    private fun announceBytes(
        hostname: String,
        wsPort: Int = 9876,
        authRequired: Boolean = true,
        app: String = "pcremote",
        version: Int = 1,
    ): ByteArray {
        val json = """
            {"type":"announce","app":"$app","version":$version,"hostname":"$hostname","ws_port":$wsPort,"auth_required":$authRequired}
        """.trimIndent()
        return json.toByteArray(Charsets.UTF_8)
    }

    @Test
    fun discover_sendsProbeToAllBroadcastsAndCollectsReplies() = runTest {
        val bcast1 = InetAddress.getByName("192.168.1.255")
        val bcast2 = InetAddress.getByName("255.255.255.255")
        val sender1 = InetAddress.getByName("192.168.1.42")

        val fakeSocket = FakeDiscoverySocket(
            incoming = ArrayDeque(
                listOf(
                    ScriptedDatagram(
                        bytes = announceBytes("LIVINGROOM-PC", wsPort = 9876, authRequired = true),
                        sender = sender1,
                    ),
                ),
            ),
        )

        var now = 1000L
        val client = UdpDiscoveryClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            socketFactory = { fakeSocket },
            broadcastAddressProvider = { listOf(bcast1, bcast2) },
            clockMs = { now },
        )

        val hosts = client.discover(timeoutMs = 1500L)

        assertTrue(fakeSocket.broadcast)
        assertTrue(fakeSocket.closed)
        // Three rounds: Wi-Fi may drop a single broadcast.
        assertEquals(List(3) { listOf(bcast1, bcast2) }.flatten(), fakeSocket.sentPackets.map { it.first })
        for ((_, payload) in fakeSocket.sentPackets) {
            assertEquals(DiscoverProbe(), ProtocolJson.decodeFromString(DiscoveryMessage.serializer(), payload))
        }
        assertEquals(
            listOf(
                DiscoveredHost(
                    host = "192.168.1.42",
                    port = 9876,
                    hostname = "LIVINGROOM-PC",
                    authRequired = true,
                ),
            ),
            hosts,
        )
    }

    @Test
    fun discover_stripsZoneIdAndDeduplicatesByHostAndPort() = runTest {
        val bcast = InetAddress.getByName("255.255.255.255")
        val scopedV6 = Inet6Address.getByAddress(
            "fe80::1",
            byteArrayOf(0xfe.toByte(), 0x80.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            5,
        )
        assertTrue(scopedV6.hostAddress!!.contains("%"))
        val v4Host = InetAddress.getByName("192.168.1.50")

        val fakeSocket = FakeDiscoverySocket(
            incoming = ArrayDeque(
                listOf(
                    ScriptedDatagram(announceBytes("V6-PC", wsPort = 9876, authRequired = false), scopedV6),
                    ScriptedDatagram(announceBytes("V6-PC-DUP", wsPort = 9876, authRequired = true), scopedV6),
                    ScriptedDatagram(announceBytes("V4-PC", wsPort = 9876, authRequired = true), v4Host),
                    ScriptedDatagram(announceBytes("V4-PC-SECOND", wsPort = 9900, authRequired = false), v4Host),
                ),
            ),
        )

        val client = UdpDiscoveryClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            socketFactory = { fakeSocket },
            broadcastAddressProvider = { listOf(bcast) },
        )

        val hosts = client.discover()
        assertEquals(3, hosts.size)
        assertFalse(hosts[0].host.contains("%"))
        assertEquals(
            DiscoveredHost("fe80:0:0:0:0:0:0:1", 9876, "V6-PC", false),
            hosts[0],
        )
        assertEquals(
            DiscoveredHost("192.168.1.50", 9876, "V4-PC", true),
            hosts[1],
        )
        assertEquals(
            DiscoveredHost("192.168.1.50", 9900, "V4-PC-SECOND", false),
            hosts[2],
        )
    }

    @Test
    fun discover_ignoresMalformedNonMatchingAndProbePackets() = runTest {
        val bcast = InetAddress.getByName("255.255.255.255")
        val validSender = InetAddress.getByName("192.168.1.77")

        val probeBytes = ProtocolJson.encodeToString(DiscoveryMessage.serializer(), DiscoverProbe()).toByteArray()
        val fakeSocket = FakeDiscoverySocket(
            incoming = ArrayDeque(
                listOf(
                    ScriptedDatagram("not json at all".toByteArray(), validSender),
                    ScriptedDatagram("""{"type":"unknown"}""".toByteArray(), validSender),
                    ScriptedDatagram(probeBytes, validSender),
                    ScriptedDatagram(announceBytes("OTHER-APP", app = "other"), validSender),
                    ScriptedDatagram(announceBytes("OLD-VER", version = 2), validSender),
                    ScriptedDatagram(announceBytes("GOOD-PC", wsPort = 9876, authRequired = false), validSender),
                ),
            ),
        )

        val client = UdpDiscoveryClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            socketFactory = { fakeSocket },
            broadcastAddressProvider = { listOf(bcast) },
        )

        val hosts = client.discover()
        assertEquals(
            listOf(DiscoveredHost("192.168.1.77", 9876, "GOOD-PC", false)),
            hosts,
        )
    }

    @Test
    fun discover_isolatesPerInterfaceSendFailuresAndHandlesEmptyTargets() = runTest {
        val badVirtualBcast = InetAddress.getByName("172.20.0.255")
        val lanBcast = InetAddress.getByName("192.168.1.255")
        val replySender = InetAddress.getByName("192.168.1.88")

        val fakeSocket = FakeDiscoverySocket(
            failingTargets = setOf(badVirtualBcast),
            incoming = ArrayDeque(
                listOf(
                    ScriptedDatagram(
                        ProtocolJson.encodeToString(
                            DiscoveryMessage.serializer(),
                            AnnounceReply(hostname = "DEN-PC", wsPort = 9876, authRequired = true),
                        ).toByteArray(),
                        replySender,
                    ),
                ),
            ),
        )

        val client = UdpDiscoveryClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            socketFactory = { fakeSocket },
            broadcastAddressProvider = { listOf(badVirtualBcast, lanBcast) },
        )

        val hosts = client.discover()
        assertEquals(3, fakeSocket.sentPackets.size)
        assertTrue(fakeSocket.sentPackets.all { it.first == lanBcast })
        assertEquals(listOf(DiscoveredHost("192.168.1.88", 9876, "DEN-PC", true)), hosts)

        // Empty broadcast list returns immediately without opening a socket
        var socketOpened = false
        val emptyClient = UdpDiscoveryClient(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            socketFactory = {
                socketOpened = true
                fakeSocket
            },
            broadcastAddressProvider = { emptyList() },
        )
        assertEquals(emptyList<DiscoveredHost>(), emptyClient.discover())
        assertFalse(socketOpened)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.search(socket: FakeDiscoverySocket) = UdpDiscoveryClient(
        ioDispatcher = StandardTestDispatcher(testScheduler),
        socketFactory = { socket },
        broadcastAddressProvider = { listOf(InetAddress.getByName("255.255.255.255")) },
        clockMs = { 1000L },
    ).discover()

    @Test
    fun fe19_answerToTheSecondProbeIsFound() = runTest {
        val reply = ScriptedDatagram(announceBytes("TV-PC"), InetAddress.getByName("192.168.1.42"))
        val hosts = search(FakeDiscoverySocket(incoming = ArrayDeque(listOf(reply)), answerFromProbe = 2))
        assertEquals(listOf("TV-PC"), hosts.map { it.hostname })
    }

    @Test
    fun sec13_resultsAreLimitedAndCleaned() = runTest {
        val sender = InetAddress.getByName("192.168.1.42")
        val replies = listOf(ScriptedDatagram(announceBytes("BAD", wsPort = 0), sender),
            ScriptedDatagram(announceBytes("BAD", wsPort = 70_000), sender)) +
            List(100) { ScriptedDatagram(announceBytes("n".repeat(200), wsPort = 1000 + it), sender) }
        val hosts = search(FakeDiscoverySocket(incoming = ArrayDeque(replies)))
        assertEquals(32, hosts.size)
        assertTrue(hosts.all { it.hostname == "n".repeat(64) })
    }
}
