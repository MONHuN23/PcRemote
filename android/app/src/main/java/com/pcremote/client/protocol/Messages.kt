package com.pcremote.client.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object ProtocolConstants {
    const val APP_NAME = "pcremote"
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_WS_PORT = 9876
    const val DEFAULT_DISCOVERY_PORT = 9877
    const val CLOSE_GOING_AWAY = 1001
    const val CLOSE_AUTH_FAILED = 4001
    const val CLOSE_SESSION_REPLACED = 4002
    const val CLOSE_TWO_PHONES = 4003
    const val REASON_PC_SHUTTING_DOWN = "PC_SHUTTING_DOWN"
    const val REASON_PC_RESTARTING = "PC_RESTARTING"
    const val REASON_PC_SLEEPING = "PC_SLEEPING"
    const val REASON_PC_HIBERNATING = "PC_HIBERNATING"
    const val MAX_TEXT_LENGTH = 1024
    const val MAX_DISPLAY_NICKNAME_LENGTH = 32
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

/** Actions for [MediaSessionMessage] (a browser tab's video, Spotify, ... via Windows media sessions). */
@Serializable
enum class MediaSessionAction {
    @SerialName("jump")
    JUMP,

    @SerialName("list_tabs")
    LIST_TABS,

    @SerialName("jump_tab")
    JUMP_TAB,

    @SerialName("query")
    QUERY,

    @SerialName("toggle_fullscreen")
    TOGGLE_FULLSCREEN,

    @SerialName("exit_fullscreen")
    EXIT_FULLSCREEN,

    @SerialName("play_pause")
    PLAY_PAUSE,

    @SerialName("play")
    PLAY,

    @SerialName("pause")
    PAUSE,

    @SerialName("next")
    NEXT,

    @SerialName("previous")
    PREVIOUS,

    @SerialName("seek")
    SEEK,
}

/**
 * When the phone keyboard pops up for a focused PC text field (Settings > Auto keyboard).
 * Sent in [ConfigMessage]; the PC also skips its UI Automation work for [DISABLED].
 */
@Serializable
enum class KeyboardPopupMode {
    /** Never; the PC doesn't even look for text fields. */
    @SerialName("disabled")
    DISABLED,

    /** Never opens by itself; the dock's Keyboard button shows a dot when a field is focused. */
    @SerialName("manual")
    MANUAL,

    /** Opens only when you click into a field (or Ctrl+T / Ctrl+L); other focus changes = dot. */
    @SerialName("smart")
    SMART,
}

/** Values of [FocusMessage.intent]. */
object FocusIntent {
    /** The user clicked into the field (or sent Ctrl+T / Ctrl+L): open the keyboard. */
    const val OPEN = "open"

    /** Focus moved there by itself (page script, autofocus): show a hint only. */
    const val HINT = "hint"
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("auth")
data class AuthMessage(
    val pin: String,
    @SerialName("client_name")
    val clientName: String = "",
    /** Says that this app can take turns with another phone. Random, and never the same after a restart. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("share_id")
    val shareId: String? = null,
) : ClientMessage

/** The echo of each [ControlMessage], sent before anything else. */
@Serializable
@SerialName("turn_ack")
data class TurnAckMessage(val turn: Long) : ClientMessage

/**
 * Does something at the PC, or reads its clipboard: only the phone whose turn it is may send it (CONTEXT.md §6.4
 * item 22). Whatever is added to the protocol later counts, too.
 */
val ClientMessage.isAction: Boolean
    get() = when (this) {
        is AuthMessage, is TurnAckMessage, is PingMessage, is ConfigMessage, is CursorWatchMessage, is GetDisplaysMessage,
        is DisplaySetupGetMessage, is TimerGetMessage, is AppsGetMessage, is WindowsGetMessage,
        is WindowListGetMessage, is IconGetMessage,
        // The PC itself knows who may answer.
        is ConfirmDisplayChangeMessage -> false
        // A phone that holds a button has the turn.
        is MouseButtonMessage -> action != MouseAction.UP
        is MediaSessionMessage -> action != MediaSessionAction.QUERY && action != MediaSessionAction.LIST_TABS
        else -> true
    }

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

/** Session settings. [keyboardPopupMode] is left out of the JSON when null (older servers ignore it). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("config")
data class ConfigMessage(
    val sensitivity: Float,
    @SerialName("keyboard_popup_mode")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val keyboardPopupMode: KeyboardPopupMode? = null,
) : ClientMessage

@Serializable
@SerialName("ping")
data class PingMessage(
    val ts: Long,
) : ClientMessage

/**
 * Control (or just [MediaSessionAction.QUERY]) a media session on the PC. [session] is an
 * id from the last [MediaStateMessage] and is required for targeted fullscreen.
 * [offset] is the relative jump in seconds for [MediaSessionAction.SEEK].
 * [tab] is an id from the last [MediaTabsMessage], for [MediaSessionAction.JUMP_TAB];
 * [fullscreen] = true also makes the video fullscreen after a jump.
 * The server answers with a [MediaStateMessage], or a [MediaTabsMessage] for [MediaSessionAction.LIST_TABS].
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("media_session")
data class MediaSessionMessage(
    val action: MediaSessionAction,
    val session: String? = null,
    val offset: Float = 0f,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("follow_cursor") val followCursor: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tab: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val fullscreen: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val browser: Boolean = false,
) : ClientMessage

@Serializable
@SerialName("browser_action")
data class BrowserActionMessage(val action: String, @SerialName("browser_ref") val browserRef: String) : ClientMessage

/** Ask for the PC's displays (monitors / TV); the server answers with [DisplaysMessage]. */
@Serializable
@SerialName("get_displays")
data object GetDisplaysMessage : ClientMessage

/**
 * Cursor to a PC display: [jump] warps it to the display's centre; [lock] = true keeps it on
 * that display (phone moves can't leave it; the PC's own mouse stays free); [lock] = false
 * releases any lock. [id] = null (with lock = false, jump = false) just unlocks.
 * The server answers with [DisplaysMessage].
 */
@Serializable
@SerialName("focus_display")
data class FocusDisplayMessage(
    val id: String?,
    val lock: Boolean = false,
    val jump: Boolean = true,
) : ClientMessage

/**
 * Change the Windows display setup (M5.3). [action]: `only` (just [id] stays on), `extend_all`
 * (every connected display on; no [id]), `set_primary`, `disable`. The PC undoes the change
 * after 15 s unless [ConfirmDisplayChangeMessage] arrives.
 *
 * Only for a PC that sent [AuthOkMessage.displaySetup]: `enable` (turns on [id], a display that is
 * off) and `profile` (exactly the displays of the profile [id], with [primary] or its own). Both
 * name the [revision] the user was looking at.
 */
@Serializable
@SerialName("set_display_config")
data class SetDisplayConfigMessage(
    val action: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val revision: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val primary: String? = null,
) : ClientMessage

/** Only for a PC that sent [AuthOkMessage.displaySetup], like the two below; answered with [DisplaySetupMessage]. */
@Serializable
@SerialName("display_setup_get")
data class DisplaySetupGetMessage(@SerialName("request_id") val requestId: String) : ClientMessage

/** A new profile ([id] = null) or a changed one. [capture] saves the layout that is on now; a new one needs it. */
@Serializable
@SerialName("display_profile_save")
data class DisplayProfileSaveMessage(
    @SerialName("request_id") val requestId: String,
    val revision: String,
    val name: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val primary: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val capture: Boolean = false,
) : ClientMessage

@Serializable
@SerialName("display_profile_delete")
data class DisplayProfileDeleteMessage(
    @SerialName("request_id") val requestId: String,
    val id: String,
) : ClientMessage

/** Keep ([keep] = true) or undo right now the display change that is waiting for confirmation. */
@Serializable
@SerialName("confirm_display_change")
data class ConfirmDisplayChangeMessage(val keep: Boolean = true) : ClientMessage

/** Set a display's nickname, or clear it with a null or empty [name]. */
@Serializable
@SerialName("rename_display")
data class RenameDisplayMessage(
    val id: String,
    val name: String?,
) : ClientMessage

@Serializable
@SerialName("set_brightness")
data class SetBrightnessMessage(val id: String, val brightness: Int) : ClientMessage

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("set_app_volume")
data class SetAppVolumeMessage(
    val session: String,
    @SerialName("app_volume") val appVolume: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("follow_cursor") val followCursor: Boolean = false,
    /** Mute or unmute the app too; null leaves it alone (and is all an older PC understands). */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val muted: Boolean? = null,
) : ClientMessage

@Serializable
enum class PowerAction {
    @SerialName("lock")
    LOCK,

    @SerialName("sleep")
    SLEEP,

    @SerialName("restart")
    RESTART,

    @SerialName("shutdown")
    SHUTDOWN,
    ;

    companion object {
        /** The action with this name on the wire; null = one a newer PC knows. */
        fun of(name: String): PowerAction? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** Only for the actions in [AuthOkMessage.power]; answered with [PowerResultMessage]. */
@Serializable
@SerialName("power")
data class PowerMessage(val action: PowerAction) : ClientMessage

/** What the PC's sleep timer can do when it ends. */
@Serializable
enum class TimerAction {
    @SerialName("sleep")
    SLEEP,

    @SerialName("shutdown")
    SHUTDOWN,

    @SerialName("hibernate")
    HIBERNATE,
    ;

    companion object {
        /** null = one a newer PC knows. */
        fun of(name: String): TimerAction? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** Only for a PC that sent [AuthOkMessage.timer], like the two below; answered with [TimerStateMessage]. */
@Serializable
@SerialName("timer_get")
data class TimerGetMessage(@SerialName("request_id") val requestId: String) : ClientMessage

/** Starts the PC's timer. With [id] and [revision] it replaces exactly that one. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("timer_set")
data class TimerSetMessage(
    @SerialName("request_id") val requestId: String,
    val action: TimerAction,
    val seconds: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val id: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val revision: Long? = null,
) : ClientMessage

@Serializable
@SerialName("timer_cancel")
data class TimerCancelMessage(
    @SerialName("request_id") val requestId: String,
    val id: String,
    val revision: Long,
) : ClientMessage

/** Only for a PC that sent [AuthOkMessage.apps], like the one below; answered with [AppsStateMessage]. */
@Serializable
@SerialName("apps_get")
data class AppsGetMessage(@SerialName("request_id") val requestId: String) : ClientMessage

/**
 * Opens one app that the PC's owner approved. Without [start] it only brings its window forward. Its window goes to
 * [displayId]. Both only for an [AppInfo.canSwitch].
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("app_launch")
data class AppLaunchMessage(
    @SerialName("request_id") val requestId: String,
    val id: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val start: Boolean = true,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
) : ClientMessage

/** Asks for the picture behind an [AppInfo.iconKey]; answered with [IconMessage]. */
@Serializable
@SerialName("icon_get")
data class IconGetMessage(@SerialName("request_id") val requestId: String, val key: String) : ClientMessage

/** Only for a PC that sent [AuthOkMessage.cursor]: [CursorMessage] while [on], until the session ends. */
@Serializable
@SerialName("cursor_watch")
data class CursorWatchMessage(val on: Boolean) : ClientMessage

/** Only for a PC that sent [AuthOkMessage.windows], like the one below; answered with [WindowsStateMessage]. */
@Serializable
@SerialName("windows_get")
data class WindowsGetMessage(@SerialName("request_id") val requestId: String) : ClientMessage

/**
 * Asks for the list of open windows, which only reads; answered with [WindowListMessage]. Only for a PC that sent
 * [AuthOkMessage.windowList]. At most one of the filters. [ref] looks at one listed window again, also after an action,
 * and only for a PC that sent [AuthOkMessage.windowActions].
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("window_list_get")
data class WindowListGetMessage(
    @SerialName("request_id") val requestId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("app_id") val appId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val ref: String? = null,
) : ClientMessage

/**
 * Acts on the window listed under [ref]. Only move and restore_move take [displayId].
 * Only for a PC that sent [AuthOkMessage.windowActions]; answered with [WindowResultMessage]. A ref is good for one action.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("window_action")
data class WindowActionMessage(
    @SerialName("request_id") val requestId: String,
    val ref: String,
    val action: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
) : ClientMessage

/** Moves the window in front to [displayId]. With [fromDisplayId], the top window there, which then comes to the front. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("window_move")
data class WindowMoveMessage(
    @SerialName("request_id") val requestId: String,
    @SerialName("display_id") val displayId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("from_display_id") val fromDisplayId: String? = null,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("auth_ok")
data class AuthOkMessage(
    @SerialName("session_id")
    val sessionId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("clipboard_text") val clipboardText: Boolean = false,
    /** The power actions the PC offers, by wire name; empty on an older PC. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val power: List<String> = emptyList(),
    /** What the PC's sleep timer offers; empty: not allowed now, null: this PC has none for us. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val timer: List<String>? = null,
    /** May this phone open the PC's approved apps; null: this PC has none for us. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val apps: Boolean? = null,
    /** The PC lists displays that are off and keeps display profiles. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_setup") val displaySetup: Boolean = false,
    /** The PC says which window is in front and moves it to another display. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val windows: Boolean = false,
    /** The PC tells where its cursor is while asked to. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val cursor: Boolean = false,
    /** This phone takes turns with another one; null: the last one to log in has the PC for itself. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val turns: TurnInfo? = null,
    /** May this phone read the list of open windows, and only read it; null: this PC has none for us. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("window_list") val windowList: Boolean? = null,
    /** May this phone bring listed windows forward and move them; null: this PC can't do that for us. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("window_actions") val windowActions: Boolean? = null,
) : ServerMessage

/** Whose turn it is: "yours", "busy" (the other phone's) or "free". Each new [turn] has a higher number. */
@Serializable
data class TurnInfo(val state: String, val turn: Long)

/** The same whenever a turn starts or ends. */
@Serializable
@SerialName("control")
data class ControlMessage(val state: String, val turn: Long) : ServerMessage

@Serializable
@SerialName("clipboard_set")
data class ClipboardSetMessage(
    @SerialName("request_id") val requestId: String,
    val text: String,
) : ClientMessage

@Serializable
@SerialName("clipboard_get")
data class ClipboardGetMessage(@SerialName("request_id") val requestId: String) : ClientMessage

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("clipboard_result")
data class ClipboardResultMessage(
    @SerialName("request_id") val requestId: String,
    val result: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val text: String? = null,
) : ServerMessage

fun normalizedClipboardText(raw: String): String? {
    if (raw.length !in 1..8192) return null
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')
    var i = 0
    var count = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (cp == 0 || cp in 0xD800..0xDFFF || ++count > 4096) return null
        i += Character.charCount(cp)
    }
    return text
}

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
 * [intent] ([FocusIntent]) says whether the user clicked into the field ("open") or
 * focus just moved there ("hint"); servers before M5.1 don't send it, which means "open".
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("focus")
data class FocusMessage(
    @SerialName("text_input")
    val textInput: Boolean,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val intent: String = FocusIntent.OPEN,
) : ServerMessage

/** One media session on the PC (e.g. Chrome, following its most recently playing tab). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class MediaSessionInfo(
    val id: String,
    val app: String,
    val title: String = "",
    val artist: String = "",
    /** playing | paused | stopped | changing | opened | closed | unknown */
    val status: String = "unknown",
    /** Seconds from the start when it was read (null = the app reports no timeline). */
    val position: Double? = null,
    val duration: Double? = null,
    @SerialName("can_play_pause")
    val canPlayPause: Boolean = false,
    @SerialName("can_seek")
    val canSeek: Boolean = false,
    @SerialName("can_next")
    val canNext: Boolean = false,
    @SerialName("can_previous")
    val canPrevious: Boolean = false,
    /** Windows' own current session (what the keyboard media keys control). */
    val current: Boolean = false,
    @SerialName("app_volume") val appVolume: Int? = null,
    /** null = the PC doesn't say (older PcRemote, or no sound now). */
    @SerialName("app_muted") val appMuted: Boolean? = null,
    @SerialName("can_jump") val canJump: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("under_cursor") val underCursor: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_name") val displayName: String? = null,
) {
    val isPlaying: Boolean get() = status == "playing"
    val isEligibleForJump: Boolean get() = isPlaying || status == "paused"
}

/**
 * Reply to [MediaSessionMessage]: every session, the [target] that commands go to, and
 * the [result] of a command (ok | failed | no_session | unsupported | unavailable; null
 * for a query). [available] is false when the PC can't offer media control.
 */
@Serializable
@SerialName("media_state")
data class MediaStateMessage(
    val available: Boolean,
    val sessions: List<MediaSessionInfo> = emptyList(),
    val target: String? = null,
    val result: String? = null,
    @SerialName("can_target_fullscreen")
    val canTargetFullscreen: Boolean = false,
    @SerialName("video_fullscreen")
    val videoFullscreen: Boolean? = null,
    /** The PC's main volume is muted; null = unknown. */
    @SerialName("system_muted")
    val systemMuted: Boolean? = null,
    /** The PC can answer [MediaSessionAction.LIST_TABS] now (M7.9). */
    @SerialName("can_list_tabs")
    val canListTabs: Boolean = false,
    @SerialName("browser_ref") val browserRef: String? = null,
) : ServerMessage

/** A browser tab with sound; [id] is valid until the next list. */
@Serializable
data class BrowserTab(
    val id: String,
    val app: String,
    val title: String = "",
    /** playing | muted (muted in the browser) */
    val state: String = "playing",
    /** The visible tab of its window. */
    val selected: Boolean = false,
    @SerialName("under_cursor") val underCursor: Boolean = false,
    @SerialName("display_id") val displayId: String? = null,
    @SerialName("display_name") val displayName: String? = null,
)

/** Reply to [MediaSessionAction.LIST_TABS]; [complete] = false when tabs may be missing. */
@Serializable
@SerialName("media_tabs")
data class MediaTabsMessage(
    val available: Boolean,
    val complete: Boolean = true,
    val tabs: List<BrowserTab> = emptyList(),
) : ServerMessage

/** One active display on the PC; position and size are physical pixels on the Windows desktop. */
@Serializable
data class DisplayInfo(
    val id: String,
    /** The monitor's own name, e.g. "TCL TV" ("Display 2" when it reports none). */
    val name: String,
    val x: Int = 0,
    val y: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** Windows display scale: 1.5 = 150 %. */
    val scale: Double = 1.0,
    @SerialName("refresh_hz")
    val refreshHz: Double? = null,
    val primary: Boolean = false,
    /** The cursor is on this display right now. */
    val cursor: Boolean = false,
    val nickname: String? = null,
    @SerialName("can_rename")
    val canRename: Boolean = false,
    val brightness: Int? = null,
) {
    val label: String get() = nickname ?: name
}

/**
 * Windows accepted a power command ("ok") or not ("failed", "other_users", "busy", "unavailable",
 * "timer_active").
 * An app with unsaved work can still stop an accepted restart or shutdown.
 */
@Serializable
@SerialName("power_result")
data class PowerResultMessage(val action: String, val result: String) : ServerMessage

/** The PC's active timer. [state] is "running" or "executing". */
@Serializable
data class TimerInfo(
    val id: String,
    val revision: Long,
    val state: String,
    val action: String,
    val seconds: Int,
    @SerialName("remaining_ms") val remainingMs: Long,
)

/** How the timer before ended. [at] is the PC's time of day. */
@Serializable
data class TimerOutcome(val action: String, val result: String, val at: Long)

/** The PC's sleep timer now. Without [requestId] the PC reports a change by itself. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("timer_state")
data class TimerStateMessage(
    val actions: List<String>,
    val timer: TimerInfo? = null,
    val last: TimerOutcome? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("request_id") val requestId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val result: String? = null,
) : ServerMessage

/** All that a phone learns about an approved app. [running] is null when the PC can't tell. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AppInfo(
    val id: String,
    val name: String,
    val icon: String = "app",
    /** The owner allows it among the favorites. */
    val pin: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val running: Boolean? = null,
    /** Names the app's own icon, see [IconGetMessage]. Another icon has another key. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("icon_key") val iconKey: String? = null,
    /** Where its window is. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
    /** The PC can bring its window forward without starting anything, and place it. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("can_switch") val canSwitch: Boolean = false,
)

/** What this phone may open on this route. Without [requestId] the PC reports a change by itself. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("apps_state")
data class AppsStateMessage(
    val allowed: Boolean,
    val apps: List<AppInfo> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("request_id") val requestId: String? = null,
) : ServerMessage

/** [placed]: what became of its window's way to the wanted display, like [WindowResultMessage.result]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("app_result")
data class AppResultMessage(
    @SerialName("request_id") val requestId: String,
    val id: String,
    val result: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val placed: String? = null,
) : ServerMessage

/** [png] is Base64, or null when the PC has no such icon (any more). */
@Serializable
@SerialName("icon")
data class IconMessage(
    @SerialName("request_id") val requestId: String,
    val key: String,
    val png: String? = null,
) : ServerMessage

/** The PC's cursor, in the same pixels as [DisplayInfo]. */
@Serializable
@SerialName("cursor")
data class CursorMessage(val x: Int, val y: Int) : ServerMessage

/** The window in front on the PC. [name] is its program's, never the window's title. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DeskWindow(
    val name: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("icon_key") val iconKey: String? = null,
    /** Like [ListedWindow.number], for a phone that may see the list. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val number: Int? = null,
)

/** [result] of a [WindowMoveMessage]: ok | no_window | not_found | failed | busy; null for a plain question. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("windows_state")
data class WindowsStateMessage(
    @SerialName("request_id") val requestId: String,
    val window: DeskWindow? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val result: String? = null,
) : ServerMessage

/** One open window. Everything here is for the screen only: never save or log it. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ListedWindow(
    /** This window in this answer, for a short time. */
    val ref: String,
    val name: String,
    /** normal | maximized | minimized | fullscreen */
    val state: String = "normal",
    /** Tells windows of the same program apart. It stays with its window. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val number: Int? = null,
    /** null: the PC isn't sure. For a minimized window it is the last one. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("display_id") val displayId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val front: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("icon_key") val iconKey: String? = null,
    /** Only if the PC's owner allows titles. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val title: String? = null,
    /** The approved apps it belongs to. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("app_ids") val appIds: List<String> = emptyList(),
    /** M9.2 offers focus and move. M9.3 can offer restore_move, minimize, maximize, restore and close. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val actions: List<String> = emptyList(),
)

/**
 * [result]: ok | disabled | locked | not_found | busy | failed. With [partial] something may be missing. Without
 * [requestId] the PC's switches were changed: the list we have is void.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("window_list")
data class WindowListMessage(
    val allowed: Boolean,
    val windows: List<ListedWindow> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("request_id") val requestId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val result: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val partial: Boolean = false,
    /** This phone may act on the windows, too. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("can_act") val canAct: Boolean = false,
) : ServerMessage

/**
 * [result]: ok | requested | denied | failed | gone | expired | unavailable | not_found | busy | locked | disabled | unverified.
 * [window] is the same window as it is afterwards, under a new ref.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("window_result")
data class WindowResultMessage(
    @SerialName("request_id") val requestId: String,
    val result: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val window: ListedWindow? = null,
) : ServerMessage

/** The PC was locked or unlocked, from the phone or at the PC. */
@Serializable
@SerialName("lock_state")
data class LockStateMessage(val locked: Boolean) : ServerMessage

/**
 * A display change was applied; the PC reverts it in [seconds] unless it is confirmed.
 * [remainingMs] is the exact time left when the PC sent this (null from older PCs).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("display_change_pending")
data class DisplayChangePendingMessage(
    val seconds: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("remaining_ms") val remainingMs: Int? = null,
) : ServerMessage

/** Values of [DisplaysMessage.changeDetail]. The last three stay until they are no longer true. */
object DisplayChangeDetail {
    /** Comes with "pending": the right displays, but Windows chose other sizes or positions. */
    const val ADJUSTED = "adjusted"
    const val EXPIRED = "expired"
    const val SCREENS_CHANGED = "screens_changed"
    const val TEMPORARY = "temporary"
    const val NOT_RESTORED = "not_restored"
    const val UNVERIFIED = "unverified"
    val LASTING = setOf(TEMPORARY, NOT_RESTORED, UNVERIFIED)
}

/**
 * Reply to [GetDisplaysMessage], [FocusDisplayMessage], [RenameDisplayMessage] or [SetDisplayConfigMessage].
 * Contains every display (left to right), the id the cursor is [locked] to (null = free),
 * and the [result] of the command (null for a plain query).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("displays")
data class DisplaysMessage(
    val available: Boolean,
    val displays: List<DisplayInfo> = emptyList(),
    val locked: String? = null,
    val result: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("jump_detail") val jumpDetail: String? = null,
    /** What [result] can't say about a display change, see [DisplayChangeDetail]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("change_detail") val changeDetail: String? = null,
    /** False when the PC doesn't let this connection change its display setup (remote route). */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("can_switch") val canSwitch: Boolean = true,
) : ServerMessage

/** One connected display, on or off. Position and size are null when the PC doesn't know them. */
@Serializable
data class DisplayTarget(
    val id: String,
    val name: String,
    val nickname: String? = null,
    /** active | available (off, can be turned on) | busy | ambiguous */
    val state: String,
    val primary: Boolean = false,
    val x: Int? = null,
    val y: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
) {
    val label: String get() = nickname ?: name
}

@Serializable
data class ProfilePlace(val id: String, val x: Int, val y: Int, val width: Int, val height: Int)

/** A saved set of displays. [displays] is what applying it would turn on. */
@Serializable
data class DisplayProfile(
    /** "all" always exists and can't be deleted; "desktop" is the one the Desktop shortcut opens. */
    val id: String,
    val name: String,
    /** ready | missing | ambiguous | busy; only a ready one can be applied */
    val state: String,
    val active: Boolean = false,
    val primary: String? = null,
    val displays: List<ProfilePlace> = emptyList(),
    /** Names of its displays that can't be used now. */
    val missing: List<String> = emptyList(),
) {
    val ready: Boolean get() = state == "ready" && displays.isNotEmpty()

    companion object {
        const val ALL = "all"
        const val DESKTOP = "desktop"
        const val MAX_NAME_LENGTH = 30
    }
}

/** Reply to [DisplaySetupGetMessage], [DisplayProfileSaveMessage] and [DisplayProfileDeleteMessage]. */
@Serializable
@SerialName("display_setup")
data class DisplaySetupMessage(
    @SerialName("request_id") val requestId: String,
    val available: Boolean,
    /** null for a plain question */
    val result: String? = null,
    /** Stands for exactly this answer: a change names it, and the PC refuses if anything moved on. */
    val revision: String = "",
    val targets: List<DisplayTarget> = emptyList(),
    val profiles: List<DisplayProfile> = emptyList(),
) : ServerMessage
