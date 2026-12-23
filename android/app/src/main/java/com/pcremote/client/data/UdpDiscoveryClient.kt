package com.pcremote.client.data

import com.pcremote.client.protocol.AnnounceReply
import com.pcremote.client.protocol.DiscoverProbe
import com.pcremote.client.protocol.DiscoveryMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.boundedHostname
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException

data class DiscoveredHost(
    val host: String,
    val port: Int,
    val hostname: String,
    val authRequired: Boolean,
)

interface DiscoverySocket : Closeable {
    var broadcast: Boolean
    var soTimeout: Int
    fun send(packet: DatagramPacket)
    fun receive(packet: DatagramPacket)
}

class DatagramDiscoverySocket(
    private val socket: DatagramSocket = DatagramSocket(),
) : DiscoverySocket {

    override var broadcast: Boolean
        get() = socket.broadcast
        set(value) {
            socket.broadcast = value
        }

    override var soTimeout: Int
        get() = socket.soTimeout
        set(value) {
            socket.soTimeout = value
        }

    override fun send(packet: DatagramPacket) {
        socket.send(packet)
    }

    override fun receive(packet: DatagramPacket) {
        socket.receive(packet)
    }

    override fun close() {
        socket.close()
    }
}

class UdpDiscoveryClient(
    private val discoveryPort: Int = ProtocolConstants.DEFAULT_DISCOVERY_PORT,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val socketFactory: () -> DiscoverySocket = { DatagramDiscoverySocket() },
    private val broadcastAddressProvider: () -> List<InetAddress> = ::defaultBroadcastAddresses,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    suspend fun discover(timeoutMs: Long = 1500L): List<DiscoveredHost> = withContext(ioDispatcher) {
        val discovered = LinkedHashMap<String, DiscoveredHost>()
        val probeBytes = ProtocolJson
            .encodeToString(DiscoveryMessage.serializer(), DiscoverProbe())
            .toByteArray(Charsets.UTF_8)

        val targets = broadcastAddressProvider()
        if (targets.isEmpty()) {
            return@withContext emptyList()
        }

        socketFactory().use { socket ->
            socket.broadcast = true

            fun probe() {
                for (addr in targets) {
                    try {
                        val packet = DatagramPacket(probeBytes, probeBytes.size, addr, discoveryPort)
                        socket.send(packet)
                    } catch (_: IOException) {
                        // Ignore restricted/virtual/disconnected interface send failures.
                    } catch (_: SecurityException) {
                        // Ignore interface permission errors so valid LAN adapters proceed.
                    }
                }
            }

            // Wi-Fi may drop a broadcast, so ask more than once.
            val start = clockMs()
            val total = timeoutMs.coerceAtLeast(1L)
            val ends = PROBE_AT_MS.drop(1).filter { it < total } + total
            for (end in ends) {
                probe()
                val deadline = start + end
                while (discovered.size < MAX_RESULTS) {
                    val remainingMs = deadline - clockMs()
                    if (remainingMs <= 0L) break

                    socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
                    val buffer = ByteArray(2048)
                    val packet = DatagramPacket(buffer, buffer.size)

                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: IOException) {
                        break
                    }

                    val payload = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val msg = try {
                        ProtocolJson.decodeFromString(DiscoveryMessage.serializer(), payload)
                    } catch (_: Exception) {
                        continue
                    }

                    if (msg is AnnounceReply &&
                        msg.app == ProtocolConstants.APP_NAME &&
                        msg.version == ProtocolConstants.PROTOCOL_VERSION &&
                        msg.wsPort in 1..65535
                    ) {
                        val rawAddress = packet.address?.hostAddress ?: continue
                        val cleanHost = rawAddress.substringBefore('%')
                        val key = "$cleanHost:${msg.wsPort}"
                        discovered.putIfAbsent(
                            key,
                            DiscoveredHost(
                                host = cleanHost,
                                port = msg.wsPort,
                                hostname = boundedHostname(msg.hostname),
                                authRequired = msg.authRequired,
                            ),
                        )
                    }
                }
            }
        }

        discovered.values.toList()
    }
}

private const val MAX_RESULTS = 32
private val PROBE_AT_MS = listOf(0L, 300L, 700L)

fun defaultBroadcastAddresses(): List<InetAddress> {
    val byAddress = LinkedHashMap<String, InetAddress>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        if (interfaces != null) {
            for (iface in interfaces) {
                val active = try {
                    iface.isUp && !iface.isLoopback
                } catch (_: SocketException) {
                    false
                }
                if (!active) continue

                for (ifaceAddr in iface.interfaceAddresses) {
                    val broadcast = ifaceAddr.broadcast ?: continue
                    val key = broadcast.hostAddress?.substringBefore('%') ?: continue
                    byAddress.putIfAbsent(key, broadcast)
                }
            }
        }
    } catch (_: Exception) {
        // Fall through to global broadcast address.
    }

    try {
        val limitedBroadcast = InetAddress.getByName("255.255.255.255")
        val key = limitedBroadcast.hostAddress ?: "255.255.255.255"
        byAddress.putIfAbsent(key, limitedBroadcast)
    } catch (_: Exception) {
        // Unlikely, ignore.
    }

    return byAddress.values.toList()
}
