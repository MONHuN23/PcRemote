package com.pcremote.client.data.transport

import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.isAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class LoopbackMockTransport(
    var mockClipboard: Boolean = false,
    var mockAuthRequired: Boolean = false,
    var mockExpectedPin: String = "1234",
    var mockHostname: String = "MOCK-PC",
    var mockSessionId: String = "mock-session-1",
    var mockPower: List<PowerAction> = emptyList(),
    var mockTimer: List<TimerAction>? = null,
    var mockApps: Boolean? = null,
    var mockDisplaySetup: Boolean = false,
    /** The PC tells the window in front and its cursor. */
    var mockDesk: Boolean = false,
    /** Two phones share the PC; [simulateTurn] goes on from here. */
    var mockTurns: Turns? = null,
    var mockWindowList: Boolean? = null,
    var mockWindowActions: Boolean? = null,
) : RemoteTransport {

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 64)
    override val incomingMessages: Flow<ServerMessage> = _incomingMessages.asSharedFlow()

    @get:JvmName("mutableSentMessages")
    val sentMessages: MutableList<ClientMessage> = mutableListOf()

    var lastConnectedHost: String? = null
        private set
    var lastConnectedPort: Int? = null
        private set
    var lastConnectedPin: String? = null
        private set

    fun getSentMessages(): List<ClientMessage> = synchronized(sentMessages) {
        sentMessages.toList()
    }

    fun clearSentMessages() {
        synchronized(sentMessages) {
            sentMessages.clear()
        }
    }

    var lastRemote: RemoteTarget? = null
        private set
    /** What the VPN's DNS would answer for a remote name. */
    var mockRemoteIp: String = "100.101.102.103"
    /** Makes the next remote attempts end here. */
    var mockRouteProblem: RouteProblem? = null
    /** The PC is off: attempts stay open until [simulateState] says how they go on. */
    var mockSilent: Boolean = false
    var connectCount: Int = 0
        private set
    private var paused = false

    private val remoteIp: String? get() = lastRemote?.let { mockRemoteIp }

    private fun connected() = ConnectionState.Connected(mockHostname, mockSessionId, mockAuthRequired, mockClipboard && mockAuthRequired,
        remoteIp, mockPower, mockTimer, mockApps, mockDisplaySetup, mockDesk, mockDesk, mockTurns, mockWindowList, mockWindowActions)

    override fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget?) {
        lastConnectedHost = host
        lastConnectedPort = port
        lastConnectedPin = pin
        lastRemote = remote
        connectCount++
        paused = false
        if (mockSilent) {
            _connectionState.value = ConnectionState.Connecting()
            return
        }
        val problem = mockRouteProblem
        if (remote != null && problem != null) {
            _connectionState.value = ConnectionState.RouteFailed(problem)
            return
        }

        _incomingMessages.tryEmit(
            HelloMessage(
                version = ProtocolConstants.PROTOCOL_VERSION,
                hostname = mockHostname,
                authRequired = mockAuthRequired,
            ),
        )

        if (!mockAuthRequired && !pin.isNullOrBlank()) {
            _connectionState.value = ConnectionState.NoPinConfirmation(mockHostname)
            return
        }

        if (!mockAuthRequired) {
            _incomingMessages.tryEmit(AuthOkMessage(mockSessionId, mockClipboard && mockAuthRequired))
            _connectionState.value = connected()
            return
        }

        if (pin.isNullOrBlank()) {
            _connectionState.value = ConnectionState.PinRequired(mockHostname, null, remoteIp)
        } else if (pin == mockExpectedPin) {
            _incomingMessages.tryEmit(AuthOkMessage(mockSessionId, mockClipboard && mockAuthRequired))
            _connectionState.value = connected()
        } else {
            val err = ErrorMessage(code = "AUTH_FAILED", message = "Wrong PIN")
            _incomingMessages.tryEmit(err)
            _connectionState.value = ConnectionState.PinRequired(mockHostname, err.message, remoteIp)
        }
    }

    override fun submitPin(pin: String) {
        lastConnectedPin = pin
        if (!mockAuthRequired || pin == mockExpectedPin) {
            _incomingMessages.tryEmit(AuthOkMessage(mockSessionId, mockClipboard && mockAuthRequired))
            _connectionState.value = connected()
        } else {
            val err = ErrorMessage(code = "AUTH_FAILED", message = "Wrong PIN")
            _incomingMessages.tryEmit(err)
            _connectionState.value = ConnectionState.PinRequired(mockHostname, err.message, remoteIp)
        }
    }

    override fun acceptNoPin() {
        val host = lastConnectedHost
        if (_connectionState.value !is ConnectionState.NoPinConfirmation || host == null) return
        connect(host, lastConnectedPort ?: ProtocolConstants.DEFAULT_WS_PORT, null)
    }

    override fun disconnect(expectedSession: String?) {
        if (expectedSession != null &&
            (_connectionState.value as? ConnectionState.Connected)?.sessionId != expectedSession
        ) return
        paused = false
        _connectionState.value = ConnectionState.Disconnected
    }

    var clearExpectedPowerCount: Int = 0
        private set

    override fun clearExpectedPower() {
        clearExpectedPowerCount++
    }

    override fun pause() {
        val state = _connectionState.value
        if (state !is ConnectionState.Connected && !state.isTrying &&
            (state as? ConnectionState.RouteFailed)?.problem?.retryable != true
        ) return
        disconnect()
        paused = true
    }

    override fun resume() {
        if (paused) connect(lastConnectedHost ?: return, lastConnectedPort ?: return, lastConnectedPin, lastRemote)
    }

    override fun forget() {
        disconnect()
        lastConnectedHost = null
        lastConnectedPort = null
        lastConnectedPin = null
        lastRemote = null
    }

    override fun send(message: ClientMessage, expectedSession: String?): Boolean {
        val state = _connectionState.value
        if (expectedSession != null && (state as? ConnectionState.Connected)?.sessionId != expectedSession) return false
        val allowed = state is ConnectionState.Connected ||
            (message is AuthMessage && state is ConnectionState.Authenticating)
        if (!allowed) return false
        if ((state as? ConnectionState.Connected)?.turns?.busy == true && message.isAction) return false

        synchronized(sentMessages) {
            sentMessages.add(message)
        }
        return true
    }

    fun simulateCloseCode(code: Int) {
        _connectionState.value = when (code) {
            ProtocolConstants.CLOSE_AUTH_FAILED -> ConnectionState.PinRequired(
                hostname = mockHostname,
                errorMessage = "Authentication failed",
            )

            ProtocolConstants.CLOSE_SESSION_REPLACED -> ConnectionState.ReplacedElsewhere
            ProtocolConstants.CLOSE_TWO_PHONES -> ConnectionState.TwoPhones
            else -> ConnectionState.Disconnected
        }
    }

    /** The other phone takes the turn, or gives it back. [seen] = false: both came at once. */
    fun simulateTurn(busy: Boolean, seen: Boolean = true) {
        val state = _connectionState.value as ConnectionState.Connected
        val turns = state.turns ?: Turns()
        _connectionState.value = state.copy(turns = Turns(busy, turns.lost + if (busy || !seen) 1 else 0))
    }

    fun simulateRouteProblem(problem: RouteProblem) {
        _connectionState.value = ConnectionState.RouteFailed(problem)
    }

    fun simulateState(state: ConnectionState) {
        _connectionState.value = state
    }

    fun simulateNetworkDrop(attempt: Int = 1) {
        _connectionState.value = ConnectionState.Reconnecting(attempt)
    }

    fun simulatePowerOffline(transition: PowerTransition) {
        _connectionState.value = if (transition == PowerTransition.RESTART) ConnectionState.RestartWaiting
            else ConnectionState.PowerOffline(transition)
    }

    fun simulateServerMessage(msg: ServerMessage) {
        _incomingMessages.tryEmit(msg)
        when (msg) {
            is AuthOkMessage -> {
                _connectionState.value = ConnectionState.Connected(mockHostname, msg.sessionId, mockAuthRequired, msg.clipboardText && mockAuthRequired)
            }

            is ErrorMessage -> {
                if (msg.code == "AUTH_FAILED" && _connectionState.value is ConnectionState.Authenticating) {
                    _connectionState.value = ConnectionState.PinRequired(mockHostname, msg.message)
                }
            }

            else -> Unit
        }
    }
}
