package com.pcremote.client.data.transport

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import javax.net.SocketFactory

/**
 * The PC a remote address was paired with. An address proves nothing about who answers there:
 * [ip] and [hostname] only notice a change, so that the saved PIN isn't sent after one.
 */
data class RemoteTarget(val ip: String? = null, val hostname: String? = null)

/** Why a connection can't or mustn't go on until the user does something. */
enum class RouteProblem(val title: String, val help: String, val retryable: Boolean = false) {
    VPN_OFF("Tailscale is off", "Turn on Tailscale on this phone, then reconnect.", true),
    NAME_NOT_FOUND("PC name not found",
        "Tailscale's DNS doesn't know this name, or knows several addresses for it. Try the PC's 100.x.y.z address.", true),
    ADDRESS_CHANGED("Address changed",
        "This name now leads to a different address than the PC you paired. If that is expected, forget the remote address and pair again."),
    REFUSED("Refused by the PC", "On the PC, open Settings > Tailscale, turn it on and check that it allows this phone's address."),
    PIN_OFF("PIN is off", "The PC at this address asks for no PIN. Remote access needs one, so nothing was sent."),
    FULL_NAME_NEEDED("Full address needed",
        "This name leads to a Tailscale address. Enter the PC's 100.x.y.z address or its full name ending in .ts.net."),
}

/** The VPN this app's traffic goes through right now. */
interface VpnLink {
    val socketFactory: SocketFactory
    fun reaches(ip: String): Boolean
    /** Asks the VPN's own DNS. */
    fun resolve(name: String): List<InetAddress>
}

fun interface VpnAccess {
    /** Null when no VPN with an address in Tailscale's range is on. */
    fun current(): VpnLink?
}

class AndroidVpnAccess(private val connectivity: ConnectivityManager) : VpnAccess {
    override fun current(): VpnLink? {
        val network = connectivity.activeNetwork ?: return null
        if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return null
        val link = connectivity.getLinkProperties(network) ?: return null
        if (link.linkAddresses.none { isSharedAddress(it.address.hostAddress.orEmpty()) }) return null
        return object : VpnLink {
            override val socketFactory: SocketFactory = network.socketFactory
            override fun reaches(ip: String): Boolean =
                InetAddress.getByName(ip).let { address -> link.routes.any { it.matches(address) } }
            override fun resolve(name: String): List<InetAddress> = network.getAllByName(name).toList()
        }
    }
}

internal sealed interface RouteResult {
    data class Found(val ip: String, val link: VpnLink) : RouteResult
    data class Failed(val problem: RouteProblem) : RouteResult
}

/** The one address behind [host], reached through the VPN and no other way. May block on DNS. */
internal fun findRemoteRoute(link: VpnLink?, host: String, target: RemoteTarget): RouteResult {
    if (link == null) return RouteResult.Failed(RouteProblem.VPN_OFF)
    val ip = if (isSharedAddress(host)) host else {
        val found = try {
            link.resolve(host).distinct()
        } catch (_: UnknownHostException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        // The PC also has a Tailscale IPv6 address: skipped. Anything else makes the name ambiguous.
        found.filterNot { it !is Inet4Address && isTailnetIpv6(it.hostAddress.orEmpty()) }
            .singleOrNull()?.hostAddress?.takeIf(::isSharedAddress)
            ?: return RouteResult.Failed(RouteProblem.NAME_NOT_FOUND)
    }
    if (target.ip != null && target.ip != ip) return RouteResult.Failed(RouteProblem.ADDRESS_CHANGED)
    if (!link.reaches(ip)) return RouteResult.Failed(RouteProblem.VPN_OFF)
    return RouteResult.Found(ip, link)
}

/** Plain IPv4 in 100.64.0.0/10, the range Tailscale (and some mobile networks) use. */
fun isSharedAddress(ip: String): Boolean {
    val parts = ip.split('.')
    if (parts.size != 4) return false
    val n = parts.map { p -> p.takeIf { it.length in 1..3 && it.all { c -> c in '0'..'9' } && (it.length == 1 || it[0] != '0') }
        ?.toInt()?.takeIf { it <= 255 } ?: return false }
    return n[0] == 100 && n[1] in 64..127
}

fun isTailnetIpv6(ip: String): Boolean =
    ip.trim('[', ']').substringBefore('%').lowercase().startsWith("fd7a:115c:a1e0:")

private val magicDnsName = Regex("""([a-z0-9]([a-z0-9-]*[a-z0-9])?\.){2,}ts\.net""")

/** [text] as an address the remote route may use (100.x.y.z or a full MagicDNS name), else null. */
fun remoteHostOrNull(text: String): String? {
    val host = text.trim().removeSuffix(".").lowercase()
    return host.takeIf { isSharedAddress(it) || (it.length <= 253 && magicDnsName.matches(it)) }
}

/** Never to be used as a home network address, also when the remote route can't use it either. */
fun isRemoteAddress(text: String): Boolean = text.trim().removeSuffix(".").let {
    isSharedAddress(it) || isTailnetIpv6(it) || it.endsWith(".ts.net", ignoreCase = true)
}

/** A home network name that leads into Tailscale's range, such as a short MagicDNS name. */
internal class SharedAddressException(host: String) : UnknownHostException(host)
