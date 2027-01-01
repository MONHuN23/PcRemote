package com.pcremote.client.data.transport

import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** A PC that doesn't answer is dialed this often, then only the user starts again. */
const val MAX_ATTEMPTS = 3

/** Bounded reconnection attempts after an acknowledged PC restart. */
const val RESTART_MAX_ATTEMPTS = 6

/** Reliably known OS power transition, from an acknowledged command or the PC itself. */
enum class PowerTransition {
    SHUTDOWN,
    RESTART,
    SLEEP,
    HIBERNATE,
}

/** Two phones share one PC: only one of them controls it at a time, and waiting is not a lost connection. */
data class Turns(
    /** The other phone is in control. What this one sends to the PC now is refused. */
    val busy: Boolean = false,
    /** How often the other phone took control. When it goes up, what was going on before is over: only a new touch counts. */
    val lost: Int = 0,
)

sealed interface ConnectionState {
    /** On the way to the PC by itself: the attempt under way or waited for, 1..[maxAttempts]. Null in all other states. */
    val attempt: Int? get() = null

    /** Total attempts in the current connection cycle ([MAX_ATTEMPTS] normally, [RESTART_MAX_ATTEMPTS] after restart). */
    val maxAttempts: Int get() = MAX_ATTEMPTS

    /** True while dialing, authenticating, waiting for retry, or waiting for a restarting PC. */
    val isTrying: Boolean get() = attempt != null || this is RestartWaiting

    data object Disconnected : ConnectionState
    data class Connecting(
        override val attempt: Int = 1,
        override val maxAttempts: Int = MAX_ATTEMPTS,
    ) : ConnectionState
    data class Authenticating(
        val hostname: String? = null,
        override val attempt: Int = 1,
        override val maxAttempts: Int = MAX_ATTEMPTS,
    ) : ConnectionState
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
        /** Two phones can share this PC; null = the last one to log in has it for itself. */
        val turns: Turns? = null,
        /** May this phone read the PC's list of open windows; null = this PC has none for us. It allows nothing else. */
        val windowList: Boolean? = null,
        /** May it bring them forward and move them, too; null = this PC can't do that for us. */
        val windowActions: Boolean? = null,
    ) : ConnectionState
    data class PinRequired(
        val hostname: String? = null,
        val errorMessage: String? = null,
        val remoteIp: String? = null,
    ) : ConnectionState
    /** A PC we have a PIN for says it needs none: nothing is sent until the user agrees. */
    data class NoPinConfirmation(val hostname: String? = null) : ConnectionState
    data object ReplacedElsewhere : ConnectionState
    /** Two other phones share the PC already. Nothing goes on by itself. */
    data object TwoPhones : ConnectionState
    /** Waits before [attempt]. */
    data class Reconnecting(
        override val attempt: Int,
        override val maxAttempts: Int = MAX_ATTEMPTS,
    ) : ConnectionState
    /** PC is intentionally powered off, sleeping, or hibernating: automatic reconnection is suppressed. */
    data class PowerOffline(val transition: PowerTransition) : ConnectionState
    /** PC is restarting: waiting briefly before gentle bounded reconnection attempts begin. */
    data object RestartWaiting : ConnectionState
    /** All attempts failed. Nothing goes on by itself. */
    data object Unreachable : ConnectionState
    data class RouteFailed(val problem: RouteProblem) : ConnectionState
}

interface RemoteTransport {
    val connectionState: StateFlow<ConnectionState>
    val incomingMessages: Flow<ServerMessage>
    /**
     * Starts a new cycle of [MAX_ATTEMPTS] attempts. Only a login ends one early; the network, the VPN and
     * [resume] go on with the attempts that are left.
     * [remote] is null on the home network; otherwise the connection may only use the VPN.
     */
    fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget? = null)
    fun submitPin(pin: String)
    /** Answer to [ConnectionState.NoPinConfirmation]: connect without a PIN. */
    fun acceptNoPin()
    /** The network is back. End an ordinary reconnect wait early, preserving reboot delays. */
    fun retryNow() {}
    /** The VPN is (back) on: like [retryNow] for a remote route, also after it failed without one. */
    fun retryRemote() {}
    /** The app leaves the screen: disconnects, unless the user has to decide something first. */
    fun pause()
    /** The app is back: goes on after a [pause], unless something else was asked for since. */
    fun resume()
    fun disconnect(expectedSession: String? = null)
    /** Clears any armed power-transition expectation (e.g. when a shutdown stayed blocked on the PC). */
    fun clearExpectedPower() {}
    /** Disconnects and drops the address and its PIN: nothing can dial it again but a new [connect]. */
    fun forget()
    /** False if it wasn't sent, such as an action while the other phone is in control. */
    fun send(message: ClientMessage, expectedSession: String? = null): Boolean
}
