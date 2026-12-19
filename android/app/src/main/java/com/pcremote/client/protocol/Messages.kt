package com.pcremote.client.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object ProtocolConstants {
    const val APP_NAME = "pcremote"
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_WS_PORT = 9876
    const val DEFAULT_DISCOVERY_PORT = 9877
    const val CLOSE_AUTH_FAILED = 4001
    const val CLOSE_SESSION_REPLACED = 4002
    const val MAX_TEXT_LENGTH = 1024
    const val MIN_SENSITIVITY = 0.25f
    const val MAX_SENSITIVITY = 4.0f

    val ALLOWED_KEYS: Set<String> = buildSet {
        addAll(
            listOf(
                "enter", "escape", "backspace", "delete", "tab", "space",
                "up", "down", "left", "right", "home", "end", "page_up", "page_down",
                "browser_back", "browser_forward", "win", "plus", "minus",
            ),
        )
        for (i in 1..12) add("f$i")
        for (c in 'a'..'z') add(c.toString())
        for (c in '0'..'9') add(c.toString())
    }
}

val ProtocolJson: Json = Json {
    classDiscriminator = "type"
    encodeDefaults = true
    ignoreUnknownKeys = true
}

@Serializable
enum class MouseButton {
    @SerialName("left")
    LEFT,

    @SerialName("right")
    RIGHT,

    @SerialName("middle")
    MIDDLE,
}

@Serializable
enum class MouseAction {
    @SerialName("down")
    DOWN,

    @SerialName("up")
    UP,
}

@Serializable
enum class MediaAction {
    @SerialName("volume_up")
    VOLUME_UP,

    @SerialName("volume_down")
    VOLUME_DOWN,

    @SerialName("volume_mute")
    VOLUME_MUTE,

    @SerialName("play_pause")
    PLAY_PAUSE,

    @SerialName("next_track")
    NEXT_TRACK,

    @SerialName("prev_track")
    PREV_TRACK,
}

@Serializable
enum class KeyModifier {
    @SerialName("ctrl")
    CTRL,

    @SerialName("shift")
    SHIFT,

    @SerialName("alt")
    ALT,

    @SerialName("win")
    WIN,
}

@Serializable
sealed interface DiscoveryMessage

@Serializable
@SerialName("discover")
data class DiscoverProbe(
    val app: String = ProtocolConstants.APP_NAME,
    val version: Int = ProtocolConstants.PROTOCOL_VERSION,
) : DiscoveryMessage

@Serializable
@SerialName("announce")
data class AnnounceReply(
    val app: String = ProtocolConstants.APP_NAME,
    val version: Int = ProtocolConstants.PROTOCOL_VERSION,
    val hostname: String,
    @SerialName("ws_port")
    val wsPort: Int,
    @SerialName("auth_required")
    val authRequired: Boolean,
) : DiscoveryMessage

@Serializable
sealed interface ClientMessage

@Serializable
@SerialName("auth")
data class AuthMessage(
    val pin: String,
    @SerialName("client_name")
    val clientName: String = "",
) : ClientMessage

@Serializable
@SerialName("move")
data class MoveMessage(
    val dx: Float,
    val dy: Float,
    val dt: Int,
) : ClientMessage

@Serializable
@SerialName("click")
data class ClickMessage(
    val button: MouseButton,
    val count: Int = 1,
) : ClientMessage

@Serializable
@SerialName("mouse_button")
data class MouseButtonMessage(
    val button: MouseButton,
    val action: MouseAction,
) : ClientMessage

@Serializable
@SerialName("scroll")
data class ScrollMessage(
    val dx: Float = 0f,
    val dy: Float = 0f,
) : ClientMessage

@Serializable
@SerialName("text")
data class TextMessage(
    val text: String,
) : ClientMessage

@Serializable
@SerialName("key")
data class KeyMessage(
    val key: String,
    val modifiers: List<KeyModifier> = emptyList(),
) : ClientMessage

@Serializable
@SerialName("media")
data class MediaMessage(
    val action: MediaAction,
) : ClientMessage

@Serializable
@SerialName("config")
data class ConfigMessage(
    val sensitivity: Float,
) : ClientMessage

@Serializable
@SerialName("ping")
data class PingMessage(
    val ts: Long,
) : ClientMessage

@Serializable
sealed interface ServerMessage

@Serializable
@SerialName("hello")
data class HelloMessage(
    val version: Int,
    val hostname: String,
    @SerialName("auth_required")
    val authRequired: Boolean,
) : ServerMessage

@Serializable
@SerialName("auth_ok")
data class AuthOkMessage(
    @SerialName("session_id")
    val sessionId: String,
) : ServerMessage

@Serializable
@SerialName("pong")
data class PongMessage(
    val ts: Long,
) : ServerMessage

@Serializable
@SerialName("error")
data class ErrorMessage(
    val code: String,
    val message: String,
) : ServerMessage

/**
 * Server hint: keyboard focus on the PC moved into ([textInput] = true) or out of a
 * text field. Optional (backend may not send it); used to open the keyboard sheet.
 */
@Serializable
@SerialName("focus")
data class FocusMessage(
    @SerialName("text_input")
    val textInput: Boolean,
) : ServerMessage
