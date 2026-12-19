package com.pcremote.client.data.transport

import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data class Authenticating(val hostname: String? = null) : ConnectionState
    data class Connected(val hostname: String? = null, val sessionId: String? = null) : ConnectionState
    data class PinRequired(val hostname: String? = null, val errorMessage: String? = null) : ConnectionState
    data object ReplacedElsewhere : ConnectionState
    data class Reconnecting(val attempt: Int) : ConnectionState
}

interface RemoteTransport {
    val connectionState: StateFlow<ConnectionState>
    val incomingMessages: Flow<ServerMessage>
    fun connect(host: String, port: Int, pin: String?)
    fun submitPin(pin: String)
    fun disconnect()
    fun send(message: ClientMessage): Boolean
}
