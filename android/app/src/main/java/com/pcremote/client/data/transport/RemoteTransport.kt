package com.pcremote.client.data.transport

import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data class Authenticating(val hostname: String? = null) : ConnectionState
    data class Connected(
        val hostname: String? = null,
        val sessionId: String,
        val pinAuthenticated: Boolean = false,
        val clipboardText: Boolean = false,
        /** The checked address of a remote route; null on the home network. */
        val remoteIp: String? = null,
        /** What the Power menu can offer; empty = no Power button. */
        val power: List<PowerAction> = emptyList(),
        /** What the PC's sleep timer can offer; empty = not allowed now, null = no timer. */
        val timer: List<TimerAction>? = null,
        /** May this phone open the PC's approved apps; null = this PC has none for us. */
        val apps: Boolean? = null,
        /** The PC lists displays that are off and keeps display profiles. */
        val displaySetup: Boolean = false,
        /** The PC says which window is in front and moves it to another display. */
        val windows: Boolean = false,
        /** The PC tells where its cursor is while asked to. */
        val cursor: Boolean = false,
    ) : ConnectionState
    data class PinRequired(
        val hostname: String? = null,
        val errorMessage: String? = null,
        val remoteIp: String? = null,
    ) : ConnectionState
    /** A PC we have a PIN for says it needs none: nothing is sent until the user agrees. */
    data class NoPinConfirmation(val hostname: String? = null) : ConnectionState
    data object ReplacedElsewhere : ConnectionState
    data class Reconnecting(val attempt: Int) : ConnectionState
    data class RouteFailed(val problem: RouteProblem) : ConnectionState
}

interface RemoteTransport {
    val connectionState: StateFlow<ConnectionState>
    val incomingMessages: Flow<ServerMessage>
    /** [remote] is null on the home network; otherwise the connection may only use the VPN. */
    fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget? = null)
    fun submitPin(pin: String)
    /** Answer to [ConnectionState.NoPinConfirmation]: connect without a PIN. */
    fun acceptNoPin()
    /** The network is back: end a reconnect wait early. Does nothing in any other state. */
    fun retryNow() {}
    /** The VPN is (back) on: like [retryNow] for a remote route, also after it failed without one. */
    fun retryRemote() {}
    fun disconnect(expectedSession: String? = null)
    /** Disconnects and drops the address and its PIN: nothing can dial it again but a new [connect]. */
    fun forget()
    fun send(message: ClientMessage, expectedSession: String? = null): Boolean
}
