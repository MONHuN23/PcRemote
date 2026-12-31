package com.pcremote.client.data

import com.pcremote.client.data.transport.isRemoteAddress
import com.pcremote.client.data.transport.remoteHostOrNull
import com.pcremote.client.protocol.ProtocolConstants

/** An address this phone has saved. One PC can have two: at home and over Tailscale, each with its own PIN. */
data class SavedPc(
    val host: String,
    val port: Int,
    val hostname: String? = null,
    val remote: Boolean = false,
    /** Forgetting it also removes the favorite apps: no other saved address may lead to the same PC. */
    val takesFavorites: Boolean = false,
) {
    val name: String get() = hostname ?: host
    val address: String get() = "$host:$port"
    fun isAt(host: String?, port: Int): Boolean = host == this.host && port == this.port
}

/** The form a connection uses, so that a saved address and the current one compare. */
private fun usual(host: String): String = remoteHostOrNull(host) ?: host.trim()

/** The first place for a saved PC. Older versions kept a Tailscale address there, too. */
private fun AppSettings.first() = lastHost?.takeUnless { it.isBlank() }
    ?.let { SavedPc(usual(it), lastPort, lastHostname, isRemoteAddress(it)) }

private fun AppSettings.second() = remote?.let { SavedPc(usual(it.host), it.port, it.hostname, true) }

/** The home PC first. */
fun AppSettings.savedPcs(): List<SavedPc> {
    val (first, second) = first() to second()
    fun SavedPc.beside(other: SavedPc?) = copy(takesFavorites = name in favorites &&
        (other == null || other.hostname != null && other.hostname != name))
    return listOfNotNull(first?.beside(second), second?.beside(first))
}

/** These settings without the PC saved at exactly [host] and [port]. A PC of the same name elsewhere stays. */
fun AppSettings.without(host: String, port: Int): AppSettings {
    val at = usual(host)
    val gone = savedPcs().filter { it.isAt(at, port) }
    if (gone.isEmpty()) return this
    val kept = if (first()?.isAt(at, port) == true) copy(lastHost = null, lastHostname = null, savedPin = null,
        lastPort = ProtocolConstants.DEFAULT_WS_PORT) else this
    return (if (second()?.isAt(at, port) == true) kept.copy(remote = null, useRemote = false) else kept)
        .copy(favorites = favorites - gone.filter { it.takesFavorites }.map { it.name }.toSet())
}
