package com.pcremote.client.data.transport

import android.os.Build
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.AuthMessage
import com.pcremote.client.protocol.AuthOkMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.protocol.ErrorMessage
import com.pcremote.client.protocol.FocusMessage
import com.pcremote.client.protocol.HelloMessage
import com.pcremote.client.protocol.MediaStateMessage
import com.pcremote.client.protocol.PongMessage
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.protocol.ProtocolJson
import com.pcremote.client.protocol.ServerMessage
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

fun interface WebSocketConnector {
    fun connect(request: Request, listener: WebSocketListener): WebSocket
}

class OkHttpWebSocketTransport(
    private val scope: CoroutineScope,
    private val clientName: String = defaultClientName(),
    private val backoffDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_DELAYS_MS,
    private val connector: WebSocketConnector = defaultConnector(),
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
    private var activeSocket: WebSocket? = null
    private var activeGen: Long = 0L
    private var closedGen: Long = 0L
    private var manualDisconnect: Boolean = false
    private var reconnectHalted: Boolean = false
    private var reconnectAttempt: Int = 0
    private var reconnectJob: Job? = null
    private var currentHostname: String? = null
    private var lastAuthErrorMessage: String? = null

    override fun connect(host: String, port: Int, pin: String?) {
        val oldSocket: WebSocket?
        val gen: Long
        synchronized(lock) {
            reconnectJob?.cancel()
            reconnectJob = null
            oldSocket = activeSocket
            activeSocket = null
            activeGen += 1L
            gen = activeGen

            targetHost = host.trim()
            targetPort = port
            targetPin = pin
            manualDisconnect = false
            reconnectHalted = false
            reconnectAttempt = 0
            currentHostname = null
            lastAuthErrorMessage = null
            _connectionState.value = ConnectionState.Connecting
        }
        oldSocket?.close(1000, "Reconnect")
        openWebSocket(host.trim(), port, gen)
    }

    override fun submitPin(pin: String) {
        val wsToUse: WebSocket?
        val hostToConnect: String?
        val portToConnect: Int
        val jsonPayload: String
        synchronized(lock) {
            targetPin = pin
            lastAuthErrorMessage = null
            reconnectHalted = false
            wsToUse = activeSocket
            hostToConnect = targetHost
            portToConnect = targetPort
            if (wsToUse != null) {
                _connectionState.value = ConnectionState.Authenticating(currentHostname)
            }
            jsonPayload = ProtocolJson.encodeToString(
                ClientMessage.serializer(),
                AuthMessage(pin = pin, clientName = clientName),
            )
        }

        if (wsToUse != null) {
            val sent = wsToUse.send(jsonPayload)
            if (sent) return
        }

        if (hostToConnect != null) {
            connect(hostToConnect, portToConnect, pin)
        }
    }

    override fun disconnect(expectedSession: String?) {
        val socketToClose: WebSocket?
        synchronized(lock) {
            if (expectedSession != null &&
                (_connectionState.value as? ConnectionState.Connected)?.sessionId != expectedSession
            ) return
            manualDisconnect = true
            reconnectHalted = true
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            activeGen += 1L
            socketToClose = activeSocket
            activeSocket = null
            _connectionState.value = ConnectionState.Disconnected
        }
        socketToClose?.close(1000, "Client disconnect")
    }

    override fun send(message: ClientMessage, expectedSession: String?): Boolean {
        val socket = synchronized(lock) {
            val state = _connectionState.value
            if (expectedSession != null && (state as? ConnectionState.Connected)?.sessionId != expectedSession) return false
            if (state !is ConnectionState.Connected) return false
            activeSocket ?: return false
        }
        val encoded = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
        return socket.send(encoded)
    }

    private fun openWebSocket(host: String, port: Int, gen: Long) {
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
            if (activeGen == gen && closedGen != gen && !manualDisconnect && !reconnectHalted) {
                activeSocket = ws
            } else if (activeGen != gen || manualDisconnect) {
                shouldCloseSuperseded = true
            }
        }
        if (shouldCloseSuperseded) {
            ws.close(1000, "Superseded")
        }
    }

    private fun scheduleReconnectLocked() {
        val host = targetHost ?: return
        val port = targetPort
        if (reconnectJob?.isActive == true) return

        reconnectAttempt += 1
        val attempt = reconnectAttempt
        val scheduledGen = activeGen
        val delayMs = if (backoffDelaysMs.isEmpty()) {
            500L
        } else {
            val index = (attempt - 1).coerceAtMost(backoffDelaysMs.lastIndex)
            backoffDelaysMs[index]
        }

        _connectionState.value = ConnectionState.Reconnecting(attempt)
        reconnectJob = scope.launch(backoffDispatcher) {
            delay(delayMs)
            val nextGen: Long? = synchronized(lock) {
                if (activeGen != scheduledGen || manualDisconnect || reconnectHalted) {
                    null
                } else {
                    activeGen += 1L
                    _connectionState.value = ConnectionState.Connecting
                    activeGen
                }
            }
            if (nextGen != null) {
                openWebSocket(host, port, nextGen)
            }
        }
    }

    private inner class TransportListener(
        private val gen: Long,
    ) : WebSocketListener() {
        private var requiresPin = false

        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) {
                if (gen == activeGen && closedGen != gen && !manualDisconnect && !reconnectHalted) {
                    activeSocket = webSocket
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = try {
                ProtocolJson.decodeFromString(ServerMessage.serializer(), text)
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
                        if (!requiresPin) targetPin = null
                        currentHostname = msg.hostname
                        if (!msg.authRequired) {
                            _connectionState.value = ConnectionState.Authenticating(msg.hostname)
                        } else if (!targetPin.isNullOrBlank()) {
                            _connectionState.value = ConnectionState.Authenticating(msg.hostname)
                            authPayloadToSend = ProtocolJson.encodeToString(
                                ClientMessage.serializer(),
                                AuthMessage(pin = targetPin!!, clientName = clientName),
                            )
                        } else {
                            reconnectHalted = true
                            activeGen += 1L
                            activeSocket = null
                            _connectionState.value = ConnectionState.PinRequired(
                                hostname = msg.hostname,
                                errorMessage = null,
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
                            )
                        }
                    }

                    is AuthOkMessage -> {
                        if (_connectionState.value !is ConnectionState.Authenticating || msg.sessionId.isBlank()) return
                        reconnectAttempt = 0
                        lastAuthErrorMessage = null
                        reconnectHalted = false
                        _connectionState.value = ConnectionState.Connected(
                            hostname = currentHostname,
                            sessionId = msg.sessionId,
                            pinAuthenticated = requiresPin,
                            clipboardText = requiresPin && msg.clipboardText,
                        )
                    }

                    is ClipboardResultMessage, is PongMessage, is FocusMessage, is MediaStateMessage, is DisplaysMessage -> Unit
                }
                _incomingMessages.tryEmit(gen to msg)
            }
            if (authPayloadToSend != null) {
                webSocket.send(authPayloadToSend!!)
            }
            socketToCloseForPin?.close(1000, "PIN needed")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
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

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(lock) {
                if (gen != activeGen) return
                closedGen = gen
                activeSocket = null
                if (manualDisconnect) {
                    _connectionState.value = ConnectionState.Disconnected
                    return
                }
                when (code) {
                    ProtocolConstants.CLOSE_AUTH_FAILED -> {
                        reconnectHalted = true
                        reconnectJob?.cancel()
                        reconnectJob = null
                        _connectionState.value = ConnectionState.PinRequired(
                            hostname = currentHostname,
                            errorMessage = lastAuthErrorMessage ?: "Authentication failed",
                        )
                    }

                    ProtocolConstants.CLOSE_SESSION_REPLACED -> {
                        reconnectHalted = true
                        reconnectJob?.cancel()
                        reconnectJob = null
                        _connectionState.value = ConnectionState.ReplacedElsewhere
                    }

                    else -> {
                        if (!reconnectHalted) {
                            scheduleReconnectLocked()
                        }
                    }
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(lock) {
                if (gen != activeGen) return
                closedGen = gen
                activeSocket = null
                if (manualDisconnect || reconnectHalted) return
                scheduleReconnectLocked()
            }
        }
    }

    companion object {
        val DEFAULT_BACKOFF_DELAYS_MS: List<Long> = listOf(500L, 1000L, 2000L, 5000L)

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
                .socketFactory(NoDelaySocketFactory)
                .connectTimeout(3, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .build()

        fun defaultConnector(client: OkHttpClient = defaultOkHttpClient()): WebSocketConnector =
            WebSocketConnector { request, listener -> client.newWebSocket(request, listener) }
    }
}

/** OkHttp leaves Nagle on; small move frames then wait for the previous ACK. */
internal object NoDelaySocketFactory : javax.net.SocketFactory() {
    private val delegate = getDefault()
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
