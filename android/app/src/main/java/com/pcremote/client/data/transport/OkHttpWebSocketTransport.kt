package com.pcremote.client.data.transport

import android.os.Build
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.CursorMessage
import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AppResultMessage
import com.pcremote.client.protocol.AppsStateMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ControlMessage
import com.pcremote.client.protocol.DisplaySetupMessage
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.IconMessage
import com.pcremote.client.protocol.LockStateMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.MediaTabsMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.PingMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.protocol.PowerResultMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.protocol.ServerMessage
import com.pcremote.client.protocol.TimerAction
import com.pcremote.client.protocol.TimerOutcome
import com.pcremote.client.protocol.TimerStateMessage
import com.pcremote.client.protocol.TurnAckMessage
import com.pcremote.client.protocol.WindowListMessage
import com.pcremote.client.protocol.WindowResultMessage
import com.pcremote.client.protocol.WindowsStateMessage
import com.pcremote.client.protocol.bounded
import com.pcremote.client.protocol.isAction
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.InetAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

fun interface WebSocketConnector {
    fun connect(request: Request, listener: WebSocketListener): WebSocket
}

class OkHttpWebSocketTransport(
    private val scope: CoroutineScope,
    private val clientName: String = defaultClientName(),
    private val backoffDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_DELAYS_MS,
    private val restartInitialDelayMs: Long = DEFAULT_RESTART_INITIAL_DELAY_MS,
    private val restartBackoffDelaysMs: List<Long> = DEFAULT_RESTART_BACKOFF_DELAYS_MS,
    private val connector: WebSocketConnector = defaultConnector(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val vpn: VpnAccess = VpnAccess { null },
    private val remoteConnector: (VpnLink) -> WebSocketConnector = { defaultConnector(remoteOkHttpClient(it)) },
    /** The same for all connections of this running app, so that the PC never takes it for two phones. */
    private val shareId: String = SHARE_ID,
) : RemoteTransport {

    private val lock = Any()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<Pair<Long, ServerMessage>>(extraBufferCapacity = 64)
    override val incomingMessages: Flow<ServerMessage> = _incomingMessages.mapNotNull { (generation, message) ->
        synchronized(lock) { message.takeIf { generation == activeGen && generation != closedGen } }
    }

    private var targetHost: String? = null
    private var targetPort: Int = ProtocolConstants.DEFAULT_WS_PORT
    private var targetPin: String? = null
    /** Null on the home network. Its IP is kept from the first answer on, so retries can't drift elsewhere. */
    private var targetRemote: RemoteTarget? = null
    /** Connected since [connect]: a short DNS gap is then waited out. */
    private var wasConnected: Boolean = false
    private var activeSocket: WebSocket? = null
    private var activeGen: Long = 0L
    private var closedGen: Long = 0L
    private var manualDisconnect: Boolean = false
    private var reconnectHalted: Boolean = false
    /** The attempt under way or waited for; 0 while connected. */
    private var attempt: Int = 0
    /** Attempt budget for the active cycle ([MAX_ATTEMPTS] normally, [RESTART_MAX_ATTEMPTS] after restart). */
    private var currentMaxAttempts: Int = MAX_ATTEMPTS
    /** The attempt [resume] goes on with; null = not paused. */
    private var pausedAttempt: Int? = null
    private var pausedMaxAttempts: Int = MAX_ATTEMPTS
    private var restartDueMs: Long? = null
    private var reconnectJob: Job? = null
    /** Ends an attempt that the PC doesn't answer. */
    private var deadlineJob: Job? = null
    private var currentHostname: String? = null
    private var lastAuthErrorMessage: String? = null

    /** Acknowledged power transition expected to drop the socket soon; cleared on failure/expiry. */
    private var expectedPower: PowerTransition? = null
    private var expectedPowerDeadlineMs: Long = 0L
    /** Tracks sleep-timer changes on this session so old historical outcomes aren't treated as live. */
    private var seenTimerState: Boolean = false
    private var lastTimerOutcome: TimerOutcome? = null

    /** When the unanswered ping was sent; null = none outstanding. */
    private var pingSentAtMs: Long? = null
    private var pingJob: Job? = null

    /** The number of the last turn, this phone's or the other's. */
    private var lastTurn: Long = 0L

    override fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget?) =
        dial(host, port, pin, remote, firstAttempt = 1, maxAttempts = MAX_ATTEMPTS)

    private fun dial(
        host: String,
        port: Int,
        pin: String?,
        remote: RemoteTarget?,
        firstAttempt: Int,
        maxAttempts: Int = MAX_ATTEMPTS,
    ) {
        val closeOld: () -> Unit
        val gen: Long
        synchronized(lock) {
            reconnectJob?.cancel()
            reconnectJob = null
            stopPingLocked()
            closeOld = detachLocked("Reconnect")
            activeGen += 1L
            gen = activeGen

            targetHost = host.trim()
            targetPort = port
            targetPin = pin
            targetRemote = remote
            wasConnected = false
            manualDisconnect = false
            reconnectHalted = false
            pausedAttempt = null
            pausedMaxAttempts = MAX_ATTEMPTS
            restartDueMs = null
            attempt = firstAttempt
            currentMaxAttempts = maxAttempts
            currentHostname = null
            lastAuthErrorMessage = null
            clearExpectedPowerLocked()
            seenTimerState = false
            lastTimerOutcome = null
            _connectionState.value = ConnectionState.Connecting(attempt, currentMaxAttempts)
        }
        closeOld()
        open(host.trim(), port, gen)
    }

    override fun submitPin(pin: String) {
        val wsToUse: WebSocket?
        val hostToConnect: String?
        val portToConnect: Int
        val remote: RemoteTarget?
        val jsonPayload: String
        synchronized(lock) {
            targetPin = pin
            lastAuthErrorMessage = null
            reconnectHalted = false
            wsToUse = activeSocket
            hostToConnect = targetHost
            portToConnect = targetPort
            remote = targetRemote
            if (wsToUse != null) {
                attempt = 1
                currentMaxAttempts = MAX_ATTEMPTS
                _connectionState.value = ConnectionState.Authenticating(currentHostname, attempt, currentMaxAttempts)
                startDeadlineLocked(activeGen)
            }
            jsonPayload = ProtocolJson.encodeToString(
                ClientMessage.serializer(),
                AuthMessage(pin, clientName, shareId),
            )
        }

        if (wsToUse != null) {
            val sent = wsToUse.send(jsonPayload)
            if (sent) return
        }

        if (hostToConnect != null) {
            connect(hostToConnect, portToConnect, pin, remote)
        }
    }

    override fun acceptNoPin() {
        val host: String
        val port: Int
        synchronized(lock) {
            if (_connectionState.value !is ConnectionState.NoPinConfirmation) return
            host = targetHost ?: return
            port = targetPort
        }
        connect(host, port, null)
    }

    override fun retryNow() = retry { it is ConnectionState.Reconnecting }

    override fun retryRemote() = retry {
        targetRemote != null && (it is ConnectionState.Reconnecting ||
            it is ConnectionState.RouteFailed && it.problem.retryable)
    }

    private fun retry(worthIt: (ConnectionState) -> Boolean) {
        val host: String
        val port: Int
        val gen: Long
        synchronized(lock) {
            // Re-registering network callbacks on resume must not drain the reboot budget.
            if (manualDisconnect || restartDueMs != null || !worthIt(_connectionState.value)) return
            reconnectHalted = false
            host = targetHost ?: return
            port = targetPort
            reconnectJob?.cancel()
            // The same attempt, only sooner: a network that comes and goes gives no new ones.
            gen = beginAttemptLocked(activeGen) ?: return
        }
        open(host, port, gen)
    }

    override fun pause() {
        val close = synchronized(lock) {
            val state = _connectionState.value
            val (next, max) = when {
                state is ConnectionState.Connected -> 1 to MAX_ATTEMPTS
                state is ConnectionState.RestartWaiting -> 1 to RESTART_MAX_ATTEMPTS
                state is ConnectionState.Reconnecting -> attempt to currentMaxAttempts
                // It was dialed, so it counts.
                state.attempt != null -> (attempt + 1) to currentMaxAttempts
                // The user may be on the way to the Tailscale app: try again when they come back.
                state is ConnectionState.RouteFailed && state.problem.retryable -> attempt to currentMaxAttempts
                else -> return
            }
            val due = restartDueMs
            stopLocked().also {
                pausedAttempt = next
                pausedMaxAttempts = max
                restartDueMs = due
            }
        }
        close()
    }

    override fun resume() {
        val host: String
        val next: Int
        val max: Int
        synchronized(lock) {
            next = pausedAttempt ?: return
            max = pausedMaxAttempts
            pausedAttempt = null
            pausedMaxAttempts = MAX_ATTEMPTS
            host = targetHost ?: return
            if (next > max) {
                _connectionState.value = ConnectionState.Unreachable
                return
            }
            // A brief trip to another app must not spend a reboot attempt early.
            val remaining = restartDueMs?.minus(clockMs()) ?: 0L
            if (max == RESTART_MAX_ATTEMPTS && remaining > 0) {
                manualDisconnect = false
                reconnectHalted = false
                attempt = next
                currentMaxAttempts = max
                val waiting = if (next == 1) ConnectionState.RestartWaiting
                    else ConnectionState.Reconnecting(next, max)
                waitForAttemptLocked(waiting, remaining)
                return
            }
        }
        dial(host, targetPort, targetPin, targetRemote, next, max)
    }

    override fun clearExpectedPower() {
        synchronized(lock) { clearExpectedPowerLocked() }
    }

    override fun disconnect(expectedSession: String?) = disconnect(expectedSession, forget = false)

    override fun forget() = disconnect(null, forget = true)

    private fun disconnect(expectedSession: String?, forget: Boolean) {
        val close: () -> Unit
        synchronized(lock) {
            if (expectedSession != null &&
                (_connectionState.value as? ConnectionState.Connected)?.sessionId != expectedSession
            ) return
            close = stopLocked()
            if (forget) {
                targetHost = null
                targetPin = null
                targetRemote = null
                currentHostname = null
                lastAuthErrorMessage = null
            }
        }
        close()
    }

    /** Run outside the lock after invalidating the generation. Only a connected session can
     * have input releases to flush. A close frame can't interrupt an unanswered HTTP upgrade. */
    private fun detachLocked(reason: String): () -> Unit {
        val socket = activeSocket ?: return {}
        activeSocket = null
        val connected = _connectionState.value is ConnectionState.Connected
        return { if (connected) socket.close(1000, reason) else socket.cancel() }
    }

    private fun stopLocked(): () -> Unit {
        val close = detachLocked("Client disconnect")
        manualDisconnect = true
        reconnectHalted = true
        attempt = 0
        currentMaxAttempts = MAX_ATTEMPTS
        pausedAttempt = null
        pausedMaxAttempts = MAX_ATTEMPTS
        restartDueMs = null
        clearExpectedPowerLocked()
        seenTimerState = false
        lastTimerOutcome = null
        reconnectJob?.cancel()
        reconnectJob = null
        deadlineJob?.cancel()
        stopPingLocked()
        activeGen += 1L
        _connectionState.value = ConnectionState.Disconnected
        return close
    }

    private fun armExpectedPowerLocked(transition: PowerTransition) {
        expectedPower = transition
        expectedPowerDeadlineMs = clockMs() + POWER_EXPECTATION_MS
    }

    private fun clearExpectedPowerLocked() {
        expectedPower = null
        expectedPowerDeadlineMs = 0L
    }

    private fun resolvePowerTransitionLocked(closeCode: Int?, closeReason: String?): PowerTransition? {
        val expected = expectedPower?.takeIf { clockMs() <= expectedPowerDeadlineMs }
        if (closeCode == ProtocolConstants.CLOSE_GOING_AWAY) {
            when (closeReason) {
                ProtocolConstants.REASON_PC_RESTARTING -> return PowerTransition.RESTART
                ProtocolConstants.REASON_PC_SHUTTING_DOWN ->
                    return if (expected == PowerTransition.RESTART) PowerTransition.RESTART else PowerTransition.SHUTDOWN
                ProtocolConstants.REASON_PC_SLEEPING ->
                    return if (expected == PowerTransition.HIBERNATE) PowerTransition.HIBERNATE else PowerTransition.SLEEP
                ProtocolConstants.REASON_PC_HIBERNATING -> return PowerTransition.HIBERNATE
            }
        }
        return expected
    }

    private fun handlePowerTransitionLocked(transition: PowerTransition) {
        clearExpectedPowerLocked()
        if (transition == PowerTransition.RESTART) {
            scheduleRestartLocked()
            return
        }
        reconnectHalted = true
        reconnectJob?.cancel()
        reconnectJob = null
        deadlineJob?.cancel()
        attempt = 0
        currentMaxAttempts = MAX_ATTEMPTS
        _connectionState.value = ConnectionState.PowerOffline(transition)
    }

    private fun scheduleRestartLocked() {
        if (reconnectJob?.isActive == true) return
        currentMaxAttempts = RESTART_MAX_ATTEMPTS
        attempt = 1
        waitForAttemptLocked(ConnectionState.RestartWaiting, restartInitialDelayMs)
    }

    private fun waitForAttemptLocked(state: ConnectionState, delayMs: Long) {
        val host = targetHost ?: return
        val port = targetPort
        val scheduledGen = activeGen
        restartDueMs = if (currentMaxAttempts == RESTART_MAX_ATTEMPTS) clockMs() + delayMs else null
        _connectionState.value = state
        reconnectJob = scope.launch(backoffDispatcher) {
            delay(delayMs)
            val nextGen = synchronized(lock) { beginAttemptLocked(scheduledGen) }
            if (nextGen != null) {
                open(host, port, nextGen)
            }
        }
    }

    override fun send(message: ClientMessage, expectedSession: String?): Boolean {
        val encoded = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        // Queued under the lock: an action can't slip in behind the answer to a turn that came in between.
        synchronized(lock) {
            val state = _connectionState.value
            if (expectedSession != null && (state as? ConnectionState.Connected)?.sessionId != expectedSession) return false
            if (state !is ConnectionState.Connected) return false
            if (state.turns?.busy == true && message.isAction) return false
            // The PC stopped answering. Old movement is worthless later, so don't queue it.
            // Everything else (releases, clicks, keys, text) still goes out.
            if ((message is MoveMessage || message is ScrollMessage) &&
                pingSentAtMs?.let { clockMs() - it > STALE_AFTER_MS } == true
            ) return true
            return activeSocket?.send(encoded) == true
        }
    }

    private fun open(host: String, port: Int, gen: Long) {
        val remote = synchronized(lock) {
            if (activeGen != gen) return
            startDeadlineLocked(gen)
            targetRemote
        }
        if (remote == null) {
            if (!isRemoteAddress(host)) return openWebSocket(host, port, gen, connector)
            return synchronized(lock) { if (activeGen == gen) failRouteLocked(RouteProblem.FULL_NAME_NEEDED) }
        }
        scope.launch(backoffDispatcher) {
            when (val route = findRemoteRoute(vpn.current(), host, remote)) {
                is RouteResult.Failed -> synchronized(lock) {
                    if (!isLiveLocked(gen)) return@launch
                    if (route.problem == RouteProblem.NAME_NOT_FOUND && wasConnected) scheduleReconnectLocked()
                    else failRouteLocked(route.problem)
                }
                is RouteResult.Found -> {
                    synchronized(lock) {
                        if (!isLiveLocked(gen)) return@launch
                        targetRemote = remote.copy(ip = route.ip)
                    }
                    openWebSocket(route.ip, port, gen, remoteConnector(route.link))
                }
            }
        }
    }

    private fun isLiveLocked(gen: Long) = activeGen == gen && closedGen != gen && !manualDisconnect

    /** Every attempt ends: also when the VPN's DNS, the PC or its login never answers. */
    private fun startDeadlineLocked(gen: Long) {
        deadlineJob?.cancel()
        deadlineJob = scope.launch(backoffDispatcher) {
            delay(ATTEMPT_TIMEOUT_MS)
            val silent = synchronized(lock) {
                val state = _connectionState.value
                if (!isLiveLocked(gen) ||
                    state !is ConnectionState.Connecting && state !is ConnectionState.Authenticating
                ) return@launch
                closedGen = gen
                scheduleReconnectLocked()
                activeSocket.also { activeSocket = null }
            }
            silent?.cancel()
        }
    }

    private fun failRouteLocked(problem: RouteProblem) {
        reconnectHalted = true
        reconnectJob?.cancel()
        reconnectJob = null
        _connectionState.value = ConnectionState.RouteFailed(problem)
    }

    private fun openWebSocket(host: String, port: Int, gen: Long, connector: WebSocketConnector) {
        val url = wsUrlOrNull(host, port)
        if (url == null) { // never throw on the UI thread: a bad address is just "not connected"
            synchronized(lock) {
                if (activeGen == gen) {
                    reconnectHalted = true
                    _connectionState.value = ConnectionState.Disconnected
                }
            }
            return
        }
        val request = Request.Builder().url(url).build()
        val ws = connector.connect(request, TransportListener(gen))
        var shouldCloseSuperseded = false
        synchronized(lock) {
            if (!isLiveLocked(gen)) shouldCloseSuperseded = true
            else if (!reconnectHalted) activeSocket = ws
        }
        // Not close(): that would wait for a PC that may never answer.
        if (shouldCloseSuperseded) ws.cancel()
    }

    /** Ping once a second; a PC silent for [DEAD_AFTER_MS] gets the socket cut, so onFailure reconnects. */
    private fun startPingLocked(socket: WebSocket) {
        stopPingLocked()
        pingJob = scope.launch(backoffDispatcher) {
            while (true) {
                delay(PING_INTERVAL_MS)
                val now = clockMs()
                val sentAt = synchronized(lock) {
                    if (activeSocket !== socket) return@launch
                    pingSentAtMs.also { if (it == null) pingSentAtMs = now }
                }
                if (sentAt == null) {
                    socket.send(ProtocolJson.encodeToString(ClientMessage.serializer(), PingMessage(ts = now)))
                } else if (now - sentAt > DEAD_AFTER_MS) {
                    socket.cancel()
                    return@launch
                }
            }
        }
    }

    private fun stopPingLocked() {
        pingJob?.cancel()
        pingJob = null
        pingSentAtMs = null
    }

    /** Turns the reconnect wait of [scheduledGen] into an attempt; null if it was superseded. */
    private fun beginAttemptLocked(scheduledGen: Long): Long? {
        if (activeGen != scheduledGen || manualDisconnect || reconnectHalted) return null
        reconnectJob = null
        restartDueMs = null
        activeGen += 1L
        _connectionState.value = ConnectionState.Connecting(attempt, currentMaxAttempts)
        return activeGen
    }

    private fun scheduleReconnectLocked() {
        if (reconnectJob?.isActive == true) return

        if (attempt >= currentMaxAttempts) {
            reconnectHalted = true
            currentMaxAttempts = MAX_ATTEMPTS
            _connectionState.value = ConnectionState.Unreachable
            return
        }
        attempt += 1
        val delays = if (currentMaxAttempts == RESTART_MAX_ATTEMPTS) restartBackoffDelaysMs else backoffDelaysMs
        val delayMs = if (delays.isEmpty()) {
            500L
        } else {
            val rawIndex = if (currentMaxAttempts == RESTART_MAX_ATTEMPTS) attempt - 2 else attempt - 1
            delays[rawIndex.coerceIn(0, delays.lastIndex)]
        }

        waitForAttemptLocked(ConnectionState.Reconnecting(attempt, currentMaxAttempts), delayMs)
    }

    private inner class TransportListener(
        private val gen: Long,
    ) : WebSocketListener() {
        private var requiresPin = false
        private var peerCloseCode: Int? = null
        private var peerCloseReason: String? = null

        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) {
                if (gen == activeGen && closedGen != gen && !manualDisconnect && !reconnectHalted) {
                    activeSocket = webSocket
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > MAX_MESSAGE_CHARS) return
            val msg = try {
                ProtocolJson.decodeFromString(ServerMessage.serializer(), text).bounded()
            } catch (_: Exception) {
                return
            }

            var authPayloadToSend: String? = null
            var socketToCloseForPin: WebSocket? = null

            synchronized(lock) {
                if (gen != activeGen || closedGen == gen) return
                if (activeSocket == null && !manualDisconnect && !reconnectHalted) {
                    activeSocket = webSocket
                }
                when (msg) {
                    is HelloMessage -> {
                        requiresPin = msg.authRequired
                        currentHostname = msg.hostname
                        val remote = targetRemote
                        if (remote != null && !msg.authRequired) {
                            activeGen += 1L // ignores the auth_ok that follows at once
                            activeSocket = null
                            failRouteLocked(RouteProblem.PIN_OFF)
                            socketToCloseForPin = webSocket
                        } else if (!msg.authRequired && !targetPin.isNullOrBlank()) {
                            reconnectHalted = true
                            activeGen += 1L // ignores the auth_ok that follows at once
                            activeSocket = null
                            _connectionState.value = ConnectionState.NoPinConfirmation(msg.hostname)
                            socketToCloseForPin = webSocket
                        } else if (!msg.authRequired) {
                            targetPin = null
                            _connectionState.value = ConnectionState.Authenticating(msg.hostname, attempt, currentMaxAttempts)
                        } else if (!targetPin.isNullOrBlank() &&
                            (remote?.hostname == null || remote.hostname == msg.hostname)
                        ) {
                            _connectionState.value = ConnectionState.Authenticating(msg.hostname, attempt, currentMaxAttempts)
                            authPayloadToSend = ProtocolJson.encodeToString(
                                ClientMessage.serializer(),
                                AuthMessage(targetPin!!, clientName, shareId),
                            )
                        } else {
                            reconnectHalted = true
                            activeGen += 1L
                            activeSocket = null
                            // From here the user decides about this name, not the one saved before.
                            targetRemote = remote?.copy(hostname = msg.hostname)
                            _connectionState.value = ConnectionState.PinRequired(
                                hostname = msg.hostname,
                                errorMessage = if (targetPin.isNullOrBlank()) null else
                                    "This address used to be ${remote?.hostname}. Enter the PIN only if this is your PC.",
                                remoteIp = remote?.ip,
                            )
                            socketToCloseForPin = webSocket
                        }
                    }

                    is ErrorMessage -> {
                        val current = _connectionState.value
                        if (msg.code == "AUTH_FAILED" &&
                            (current is ConnectionState.Authenticating || current is ConnectionState.Connecting)
                        ) {
                            lastAuthErrorMessage = msg.message
                            reconnectHalted = true
                            _connectionState.value = ConnectionState.PinRequired(
                                hostname = currentHostname,
                                errorMessage = msg.message,
                                remoteIp = targetRemote?.ip,
                            )
                        }
                    }

                    is AuthOkMessage -> {
                        if (_connectionState.value !is ConnectionState.Authenticating || msg.sessionId.isBlank()) return
                        attempt = 0
                        currentMaxAttempts = MAX_ATTEMPTS
                        deadlineJob?.cancel()
                        lastAuthErrorMessage = null
                        reconnectHalted = false
                        wasConnected = true
                        clearExpectedPowerLocked()
                        seenTimerState = false
                        lastTimerOutcome = null
                        targetRemote = targetRemote?.copy(hostname = currentHostname)
                        lastTurn = msg.turns?.turn ?: 0L
                        _connectionState.value = ConnectionState.Connected(
                            hostname = currentHostname,
                            sessionId = msg.sessionId,
                            pinAuthenticated = requiresPin,
                            clipboardText = requiresPin && msg.clipboardText,
                            remoteIp = targetRemote?.ip,
                            power = msg.power.mapNotNull(PowerAction::of).distinct(),
                            timer = msg.timer?.mapNotNull(TimerAction::of)?.distinct(),
                            apps = msg.apps,
                            displaySetup = msg.displaySetup,
                            windows = msg.windows,
                            cursor = msg.cursor,
                            turns = msg.turns?.let { Turns(busy = it.state == TURN_BUSY) },
                            windowList = msg.windowList,
                            windowActions = msg.windowActions,
                        )
                        startPingLocked(webSocket)
                    }

                    is PongMessage -> pingSentAtMs = null

                    is ControlMessage -> {
                        val state = _connectionState.value as? ConnectionState.Connected ?: return
                        val turns = state.turns ?: return
                        webSocket.send(ProtocolJson.encodeToString(ClientMessage.serializer(), TurnAckMessage(msg.turn)))
                        // A turn that isn't ours was the other phone's, even if it is over by now.
                        val lost = msg.turn > lastTurn && msg.state != TURN_YOURS
                        lastTurn = maxOf(lastTurn, msg.turn)
                        _connectionState.value = state.copy(
                            turns = Turns(busy = msg.state == TURN_BUSY, lost = turns.lost + if (lost) 1 else 0),
                        )
                    }

                    is PowerResultMessage -> {
                        val transition = when (PowerAction.of(msg.action)) {
                            PowerAction.SHUTDOWN -> PowerTransition.SHUTDOWN
                            PowerAction.RESTART -> PowerTransition.RESTART
                            PowerAction.SLEEP -> PowerTransition.SLEEP
                            PowerAction.LOCK, null -> null
                        }
                        if (transition != null) {
                            if (msg.result == "ok") armExpectedPowerLocked(transition)
                            else if (expectedPower == transition) clearExpectedPowerLocked()
                        }
                    }

                    is TimerStateMessage -> {
                        val executing = msg.timer?.takeIf { it.state != "running" }?.action
                        val transition = when (executing?.let(TimerAction::of)) {
                            TimerAction.SHUTDOWN -> PowerTransition.SHUTDOWN
                            TimerAction.SLEEP -> PowerTransition.SLEEP
                            TimerAction.HIBERNATE -> PowerTransition.HIBERNATE
                            null -> null
                        }
                        if (transition != null) {
                            armExpectedPowerLocked(transition)
                        } else if (seenTimerState && msg.last != null && msg.last != lastTimerOutcome) {
                            if (msg.last.result == "accepted" && TimerAction.of(msg.last.action) == TimerAction.SHUTDOWN) {
                                armExpectedPowerLocked(PowerTransition.SHUTDOWN)
                            } else {
                                clearExpectedPowerLocked()
                            }
                        }
                        seenTimerState = true
                        lastTimerOutcome = msg.last
                    }

                    is ClipboardResultMessage, is FocusMessage, is MediaStateMessage,
                    is MediaTabsMessage, is DisplaysMessage, is LockStateMessage,
                    is AppsStateMessage, is AppResultMessage, is DisplaySetupMessage,
                    is IconMessage, is CursorMessage, is WindowsStateMessage, is WindowListMessage,
                    is WindowResultMessage,
                    is com.pcremote.client.protocol.DisplayChangePendingMessage -> Unit
                }
                _incomingMessages.tryEmit(gen to msg)
            }
            if (authPayloadToSend != null) {
                webSocket.send(authPayloadToSend!!)
            }
            socketToCloseForPin?.close(1000, "PIN needed")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(lock) {
                if (gen == activeGen && closedGen != gen) {
                    peerCloseCode = code
                    peerCloseReason = reason
                }
            }
            val replyCode = if (
                code in 1000..4999 &&
                code != 1004 &&
                code != 1005 &&
                code != 1006 &&
                code != 1015 &&
                code !in 1012..2999
            ) {
                code
            } else {
                1000
            }
            webSocket.close(replyCode, reason)
        }

        private fun handleTerminalCloseCodeLocked(code: Int): Boolean {
            return when (code) {
                ProtocolConstants.CLOSE_AUTH_FAILED -> {
                    clearExpectedPowerLocked()
                    reconnectHalted = true
                    reconnectJob?.cancel()
                    reconnectJob = null
                    currentMaxAttempts = MAX_ATTEMPTS
                    _connectionState.value = ConnectionState.PinRequired(
                        hostname = currentHostname,
                        errorMessage = lastAuthErrorMessage ?: "Authentication failed",
                        remoteIp = targetRemote?.ip,
                    )
                    true
                }

                ProtocolConstants.CLOSE_SESSION_REPLACED, ProtocolConstants.CLOSE_TWO_PHONES -> {
                    clearExpectedPowerLocked()
                    reconnectHalted = true
                    reconnectJob?.cancel()
                    reconnectJob = null
                    currentMaxAttempts = MAX_ATTEMPTS
                    _connectionState.value = if (code == ProtocolConstants.CLOSE_TWO_PHONES) ConnectionState.TwoPhones
                        else ConnectionState.ReplacedElsewhere
                    true
                }

                else -> false
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(lock) {
                if (gen != activeGen || closedGen == gen) return
                closedGen = gen
                activeSocket = null
                stopPingLocked()
                if (manualDisconnect) {
                    _connectionState.value = ConnectionState.Disconnected
                    return
                }
                if (handleTerminalCloseCodeLocked(code)) return
                val power = resolvePowerTransitionLocked(code, reason)
                if (power != null) {
                    handlePowerTransitionLocked(power)
                    return
                }
                if (!reconnectHalted) {
                    scheduleReconnectLocked()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(lock) {
                if (gen != activeGen || closedGen == gen) return
                closedGen = gen
                activeSocket = null
                stopPingLocked()
                if (manualDisconnect || reconnectHalted) return
                val savedCode = peerCloseCode
                val savedReason = peerCloseReason
                when {
                    targetRemote != null && response?.code == 403 -> failRouteLocked(RouteProblem.REFUSED)
                    t is SharedAddressException -> failRouteLocked(RouteProblem.FULL_NAME_NEEDED)
                    savedCode != null && handleTerminalCloseCodeLocked(savedCode) -> Unit
                    else -> {
                        val power = resolvePowerTransitionLocked(savedCode, savedReason)
                        if (power != null) handlePowerTransitionLocked(power)
                        else scheduleReconnectLocked()
                    }
                }
            }
        }
    }

    companion object {
        /** Before attempt 1 after a lost link, before attempt 2 and before attempt 3. */
        val DEFAULT_BACKOFF_DELAYS_MS: List<Long> = listOf(500L, 2000L, 5000L)

        /** Initial grace period while Windows shuts down and begins booting after Restart. */
        const val DEFAULT_RESTART_INITIAL_DELAY_MS = 15_000L

        /** Gentle intervals between bounded reconnection attempts after Restart. */
        val DEFAULT_RESTART_BACKOFF_DELAYS_MS: List<Long> = listOf(10_000L, 10_000L, 15_000L, 15_000L, 20_000L)

        /** Window in which a disconnect after an acknowledged power action is treated as expected. */
        const val POWER_EXPECTATION_MS = 65_000L

        /** From dialing to the login, with room for a slow start of the VPN's route. */
        const val ATTEMPT_TIMEOUT_MS = 8000L

        const val PING_INTERVAL_MS = 1000L

        /** No pong for this long: drop movement instead of letting it arrive in a burst. */
        const val STALE_AFTER_MS = 700L

        /** No pong for this long: the link is dead. Slow PC commands may delay a pong, so not shorter. */
        const val DEAD_AFTER_MS = 5000L

        /** Far above anything a real PC sends. */
        const val MAX_MESSAGE_CHARS = 262_144

        /** Made new with every start of the app, and never saved. */
        private val SHARE_ID = UUID.randomUUID().toString()
        private const val TURN_YOURS = "yours"
        private const val TURN_BUSY = "busy"

        fun defaultClientName(): String {
            return try {
                val model = Build.MODEL
                if (model.isNullOrBlank()) "Android" else model
            } catch (_: Throwable) {
                "Android"
            }
        }

        fun defaultOkHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .socketFactory(NoDelaySocketFactory())
                .connectTimeout(3, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                // The home network path stays there: Tailscale addresses have their own route.
                .dns(HomeDns)
                .build()

        /** Only through [link], straight to the address that was checked: no proxy, no redirects. */
        fun remoteOkHttpClient(link: VpnLink): OkHttpClient =
            defaultOkHttpClient().newBuilder()
                .socketFactory(NoDelaySocketFactory(link.socketFactory))
                .proxy(Proxy.NO_PROXY)
                .dns(Dns.SYSTEM)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

        fun defaultConnector(client: OkHttpClient = defaultOkHttpClient()): WebSocketConnector =
            WebSocketConnector { request, listener -> client.newWebSocket(request, listener) }
    }
}

private object HomeDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        Dns.SYSTEM.lookup(hostname).filterNot { isRemoteAddress(it.hostAddress.orEmpty()) }
            .ifEmpty { throw SharedAddressException(hostname) }
}

/** OkHttp leaves Nagle on; small move frames then wait for the previous ACK. */
internal class NoDelaySocketFactory(
    private val delegate: SocketFactory = getDefault(),
) : SocketFactory() {
    private fun java.net.Socket.noDelay() = apply { tcpNoDelay = true }
    override fun createSocket() = delegate.createSocket().noDelay()
    override fun createSocket(host: String?, port: Int) = delegate.createSocket(host, port).noDelay()
    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int) =
        delegate.createSocket(host, port, localHost, localPort).noDelay()
    override fun createSocket(host: java.net.InetAddress?, port: Int) = delegate.createSocket(host, port).noDelay()
    override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int) =
        delegate.createSocket(address, port, localAddress, localPort).noDelay()
}

/** ws:// URL for [host]:[port], or null when OkHttp can't parse it. */
internal fun wsUrlOrNull(host: String, port: Int): okhttp3.HttpUrl? {
    val h = host.trim()
    if (h.isEmpty() || h.any { it.isWhitespace() || it in "/?#@\\" }) return null
    val literal = if (h.contains(':') && !h.startsWith('[')) "[$h]" else h
    return "http://$literal:$port/ws".toHttpUrlOrNull()
}
