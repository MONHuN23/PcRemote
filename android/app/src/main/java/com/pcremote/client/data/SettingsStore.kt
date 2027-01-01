package com.pcremote.client.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pcremote.client.data.transport.isRemoteAddress
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.ProtocolConstants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val UI_SENSITIVITY_MIN = 0.5f
private const val UI_SENSITIVITY_MAX = 2.5f

private fun sanitizeUiScale(value: Float): Float =
    (if (value.isFinite()) value else 1.0f).coerceIn(UI_SENSITIVITY_MIN, UI_SENSITIVITY_MAX)

enum class TwoTap(val label: String) {
    RIGHT("Right click"), MIDDLE("Middle click"), PLAY("Play/Pause"), OFF("Off")
}
enum class ThreeTap(val label: String) {
    OFF("Off"), KEYBOARD("Keyboard"), PLAY("Play/Pause"), MUTE("Mute"), FULLSCREEN("Fullscreen")
}
enum class ThreeSwipe(val label: String) {
    OFF("Off"), BROWSER("Browser Back / Forward"), SEEK("Seek −15 / +15 seconds")
}
data class GesturePreferences(
    val twoTap: TwoTap = TwoTap.RIGHT,
    val threeTap: ThreeTap = ThreeTap.OFF,
    val swipe: ThreeSwipe = ThreeSwipe.OFF,
)

enum class MediaVolumeTarget {
    SYSTEM, ACTIVE_MEDIA
}

/** The button at the end of the quick row on the touchpad. */
enum class LastButton { DOUBLE_CLICK, ZOOM, CONTROLS }

/** The PC paired over Tailscale. Its PIN is only ever sent to [ip], and never to the home address. */
data class RemoteEndpoint(
    /** What the user entered: a 100.x.y.z address or a full MagicDNS name. */
    val host: String,
    val port: Int,
    val pin: String,
    /** The address [host] led to when the PIN was accepted. */
    val ip: String,
    val hostname: String? = null,
)

data class AppSettings(
    val lastHost: String? = null,
    /** Name the PC at [lastHost] gave, to find it again at a new address. */
    val lastHostname: String? = null,
    val lastPort: Int = ProtocolConstants.DEFAULT_WS_PORT,
    val savedPin: String? = null,
    val remote: RemoteEndpoint? = null,
    /** The last connection used [remote]. */
    val useRemote: Boolean = false,
    val shortcuts: List<KeyboardShortcut> = KeyboardShortcut.defaults,
    val gestures: GesturePreferences = GesturePreferences(),
    val dragLockEnabled: Boolean = lastHost.isNullOrBlank(),
    val sensitivity: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    val naturalScroll: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val keyboardPopupMode: KeyboardPopupMode = KeyboardPopupMode.SMART,
    val focusVideoForFullscreen: Boolean = false,
    val mediaVolumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM,
    val browser: BrowserSettings = BrowserSettings(),
    val lastButton: LastButton = LastButton.DOUBLE_CLICK,
    /** Smart typing sends Enter after the text. */
    val autoEnter: Boolean = true,
    /** Live typing shows on the phone what was typed. */
    val livePreview: Boolean = true,
    /** Periodically checks GitHub Releases for stable Android app updates. */
    val autoCheckUpdates: Boolean = true,
    /** The IDs of the favorite apps on each PC, by its name. The one changed last comes last. */
    val favorites: Map<String, List<String>> = emptyMap(),
)

private fun parseKeyboardPopupMode(name: String?): KeyboardPopupMode =
    KeyboardPopupMode.entries.firstOrNull { it.name == name } ?: KeyboardPopupMode.SMART

private fun parseMediaVolumeTarget(name: String?): MediaVolumeTarget =
    MediaVolumeTarget.entries.firstOrNull { it.name == name } ?: MediaVolumeTarget.SYSTEM

interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun saveLastHost(host: String, port: Int, pin: String? = null, hostname: String? = null)
    /** Leaves the home address and its PIN alone. */
    suspend fun saveRemote(value: RemoteEndpoint)
    /** Removes the PC saved at exactly this address, with its PIN, in one step. Everything else stays. */
    suspend fun forget(host: String, port: Int)
    suspend fun saveShortcuts(value: List<KeyboardShortcut>)
    suspend fun saveGestures(value: GesturePreferences)
    suspend fun saveDragLock(enabled: Boolean)
    suspend fun saveSensitivity(value: Float)
    suspend fun saveScrollSpeed(value: Float)
    suspend fun saveNaturalScroll(enabled: Boolean)
    suspend fun saveHapticsEnabled(enabled: Boolean)
    suspend fun saveKeyboardPopupMode(mode: KeyboardPopupMode)
    suspend fun saveFocusVideoForFullscreen(enabled: Boolean)
    suspend fun saveMediaVolumeTarget(target: MediaVolumeTarget)
    suspend fun saveBrowser(browser: BrowserSettings)
    suspend fun saveLastButton(button: LastButton)
    suspend fun saveAutoEnter(enabled: Boolean)
    suspend fun saveLivePreview(enabled: Boolean)
    suspend fun saveAutoCheckUpdates(enabled: Boolean) = Unit
    suspend fun saveFavorites(pc: String, ids: List<String>)
}

private const val MAX_FAVORITE_PCS = 8

private fun Map<String, List<String>>.with(pc: String, ids: List<String>): Map<String, List<String>> =
    ((this - pc) + (if (ids.isEmpty()) emptyMap() else mapOf(pc to ids))).entries.toList()
        .takeLast(MAX_FAVORITE_PCS).associate { it.key to it.value }

private fun parseFavorites(text: String?): Map<String, List<String>> =
    text?.let { runCatching { Json.decodeFromString<Map<String, List<String>>>(it) }.getOrNull() }.orEmpty()

private val Context.pcRemoteDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pcremote_settings",
)

class DataStoreSettingsStore(
    private val context: Context,
) : SettingsStore {

    private object Keys {
        val SHORTCUTS = stringPreferencesKey("keyboard_shortcuts")
        val TWO_TAP = stringPreferencesKey("two_tap")
        val THREE_TAP = stringPreferencesKey("three_tap")
        val THREE_SWIPE = stringPreferencesKey("three_swipe")
        val DRAG_LOCK = booleanPreferencesKey("drag_lock")
        val LAST_HOST = stringPreferencesKey("last_host")
        val LAST_HOSTNAME = stringPreferencesKey("last_hostname")
        val LAST_PORT = intPreferencesKey("last_port")
        val SAVED_PIN = stringPreferencesKey("saved_pin")
        val REMOTE_HOST = stringPreferencesKey("remote_host")
        val REMOTE_PORT = intPreferencesKey("remote_port")
        val REMOTE_PIN = stringPreferencesKey("remote_pin")
        val REMOTE_IP = stringPreferencesKey("remote_ip")
        val REMOTE_HOSTNAME = stringPreferencesKey("remote_hostname")
        val USE_REMOTE = booleanPreferencesKey("use_remote")
        val SENSITIVITY = floatPreferencesKey("sensitivity")
        val SCROLL_SPEED = floatPreferencesKey("scroll_speed")
        val NATURAL_SCROLL = booleanPreferencesKey("natural_scroll")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val KEYBOARD_POPUP_MODE = stringPreferencesKey("keyboard_popup_mode")
        val FOCUS_VIDEO_FOR_FULLSCREEN = booleanPreferencesKey("focus_video_for_fullscreen")
        val MEDIA_VOLUME_TARGET = stringPreferencesKey("media_volume_target")
        val BROWSER = stringPreferencesKey("browser_controls")
        val LAST_BUTTON = stringPreferencesKey("last_button")
        val AUTO_ENTER = booleanPreferencesKey("auto_enter")
        val LIVE_PREVIEW = booleanPreferencesKey("live_preview")
        val AUTO_CHECK_UPDATES = booleanPreferencesKey("auto_check_updates")
        val FAVORITES = stringPreferencesKey("favorite_apps")
    }

    override val settings: Flow<AppSettings> = context.pcRemoteDataStore.data.map(::read)

    private fun read(prefs: Preferences) =
        AppSettings(
            lastHost = prefs[Keys.LAST_HOST],
            lastHostname = prefs[Keys.LAST_HOSTNAME],
            shortcuts = KeyboardShortcut.decode(prefs[Keys.SHORTCUTS]),
            gestures = GesturePreferences(
                TwoTap.entries.find { it.name == prefs[Keys.TWO_TAP] } ?: TwoTap.RIGHT,
                ThreeTap.entries.find { it.name == prefs[Keys.THREE_TAP] } ?: ThreeTap.OFF,
                ThreeSwipe.entries.find { it.name == prefs[Keys.THREE_SWIPE] } ?: ThreeSwipe.OFF,
            ),
            dragLockEnabled = prefs[Keys.DRAG_LOCK] ?: prefs[Keys.LAST_HOST].isNullOrBlank(),
            lastPort = prefs[Keys.LAST_PORT] ?: ProtocolConstants.DEFAULT_WS_PORT,
            savedPin = prefs[Keys.SAVED_PIN],
            remote = remoteEndpoint(prefs),
            useRemote = prefs[Keys.USE_REMOTE] ?: false,
            sensitivity = sanitizeUiScale(prefs[Keys.SENSITIVITY] ?: 1.0f),
            scrollSpeed = sanitizeUiScale(prefs[Keys.SCROLL_SPEED] ?: 1.0f),
            naturalScroll = prefs[Keys.NATURAL_SCROLL] ?: true,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            keyboardPopupMode = parseKeyboardPopupMode(prefs[Keys.KEYBOARD_POPUP_MODE]),
            focusVideoForFullscreen = prefs[Keys.FOCUS_VIDEO_FOR_FULLSCREEN] ?: false,
            mediaVolumeTarget = parseMediaVolumeTarget(prefs[Keys.MEDIA_VOLUME_TARGET]),
            browser = BrowserSettings.decode(prefs[Keys.BROWSER]),
            lastButton = LastButton.entries.find { it.name == prefs[Keys.LAST_BUTTON] } ?: LastButton.DOUBLE_CLICK,
            autoEnter = prefs[Keys.AUTO_ENTER] ?: true,
            livePreview = prefs[Keys.LIVE_PREVIEW] ?: true,
            autoCheckUpdates = prefs[Keys.AUTO_CHECK_UPDATES] ?: true,
            favorites = parseFavorites(prefs[Keys.FAVORITES]),
        )

    override suspend fun saveLastHost(host: String, port: Int, pin: String?, hostname: String?) {
        val trimmedHost = host.trim()
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.DRAG_LOCK] = prefs[Keys.DRAG_LOCK] ?: prefs[Keys.LAST_HOST].isNullOrBlank()
            prefs[Keys.LAST_HOST] = trimmedHost
            prefs[Keys.LAST_PORT] = port
            if (pin != null) prefs[Keys.SAVED_PIN] = pin else prefs.remove(Keys.SAVED_PIN)
            if (hostname != null) prefs[Keys.LAST_HOSTNAME] = hostname else prefs.remove(Keys.LAST_HOSTNAME)
            prefs[Keys.USE_REMOTE] = false
        }
    }

    private fun remoteEndpoint(prefs: Preferences): RemoteEndpoint? {
        return RemoteEndpoint(
            host = prefs[Keys.REMOTE_HOST] ?: return null,
            port = prefs[Keys.REMOTE_PORT] ?: return null,
            pin = prefs[Keys.REMOTE_PIN] ?: return null,
            ip = prefs[Keys.REMOTE_IP] ?: return null,
            hostname = prefs[Keys.REMOTE_HOSTNAME],
        )
    }

    override suspend fun saveRemote(value: RemoteEndpoint) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.REMOTE_HOST] = value.host
            prefs[Keys.REMOTE_PORT] = value.port
            prefs[Keys.REMOTE_PIN] = value.pin
            prefs[Keys.REMOTE_IP] = value.ip
            if (value.hostname != null) prefs[Keys.REMOTE_HOSTNAME] = value.hostname else prefs.remove(Keys.REMOTE_HOSTNAME)
            prefs[Keys.USE_REMOTE] = true
            // Older versions kept a Tailscale address in the place of the home address.
            if (prefs[Keys.LAST_HOST]?.let(::isRemoteAddress) == true) {
                prefs[Keys.DRAG_LOCK] = prefs[Keys.DRAG_LOCK] ?: false
                listOf(Keys.LAST_HOST, Keys.LAST_HOSTNAME, Keys.LAST_PORT, Keys.SAVED_PIN).forEach { prefs.remove(it) }
            }
        }
    }

    override suspend fun forget(host: String, port: Int) {
        context.pcRemoteDataStore.edit { prefs ->
            val now = read(prefs)
            val left = now.without(host, port)
            if (left == now) return@edit
            // Without a value of its own it follows from the saved PC, and would change with it.
            prefs[Keys.DRAG_LOCK] = now.dragLockEnabled
            if (left.lastHost == null) {
                listOf(Keys.LAST_HOST, Keys.LAST_HOSTNAME, Keys.LAST_PORT, Keys.SAVED_PIN).forEach { prefs.remove(it) }
            }
            if (left.remote == null) {
                listOf(Keys.REMOTE_HOST, Keys.REMOTE_PORT, Keys.REMOTE_PIN, Keys.REMOTE_IP, Keys.REMOTE_HOSTNAME,
                    Keys.USE_REMOTE).forEach { prefs.remove(it) }
            }
            if (left.favorites != now.favorites) prefs[Keys.FAVORITES] = Json.encodeToString(left.favorites)
        }
    }

    override suspend fun saveShortcuts(value: List<KeyboardShortcut>) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.SHORTCUTS] = value.distinct().take(KeyboardShortcut.LIMIT).joinToString(",") { it.name }
        }
    }

    override suspend fun saveGestures(value: GesturePreferences) {
        context.pcRemoteDataStore.edit {
            it[Keys.TWO_TAP] = value.twoTap.name
            it[Keys.THREE_TAP] = value.threeTap.name
            it[Keys.THREE_SWIPE] = value.swipe.name
        }
    }

    override suspend fun saveDragLock(enabled: Boolean) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.DRAG_LOCK] = enabled
        }
    }

    override suspend fun saveSensitivity(value: Float) {
        val clamped = sanitizeUiScale(value)
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.SENSITIVITY] = clamped
        }
    }

    override suspend fun saveScrollSpeed(value: Float) {
        val clamped = sanitizeUiScale(value)
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.SCROLL_SPEED] = clamped
        }
    }

    override suspend fun saveNaturalScroll(enabled: Boolean) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.NATURAL_SCROLL] = enabled
        }
    }

    override suspend fun saveHapticsEnabled(enabled: Boolean) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.HAPTICS_ENABLED] = enabled
        }
    }

    override suspend fun saveKeyboardPopupMode(mode: KeyboardPopupMode) {
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.KEYBOARD_POPUP_MODE] = mode.name
        }
    }

    override suspend fun saveFocusVideoForFullscreen(enabled: Boolean) {
        context.pcRemoteDataStore.edit { it[Keys.FOCUS_VIDEO_FOR_FULLSCREEN] = enabled }
    }

    override suspend fun saveMediaVolumeTarget(target: MediaVolumeTarget) {
        context.pcRemoteDataStore.edit { it[Keys.MEDIA_VOLUME_TARGET] = target.name }
    }

    override suspend fun saveBrowser(browser: BrowserSettings) {
        context.pcRemoteDataStore.edit { it[Keys.BROWSER] = browser.encode() }
    }

    override suspend fun saveLastButton(button: LastButton) {
        context.pcRemoteDataStore.edit { it[Keys.LAST_BUTTON] = button.name }
    }

    override suspend fun saveAutoEnter(enabled: Boolean) {
        context.pcRemoteDataStore.edit { it[Keys.AUTO_ENTER] = enabled }
    }

    override suspend fun saveLivePreview(enabled: Boolean) {
        context.pcRemoteDataStore.edit { it[Keys.LIVE_PREVIEW] = enabled }
    }

    override suspend fun saveAutoCheckUpdates(enabled: Boolean) {
        context.pcRemoteDataStore.edit { it[Keys.AUTO_CHECK_UPDATES] = enabled }
    }

    override suspend fun saveFavorites(pc: String, ids: List<String>) {
        context.pcRemoteDataStore.edit {
            it[Keys.FAVORITES] = Json.encodeToString(parseFavorites(it[Keys.FAVORITES]).with(pc, ids))
        }
    }
}

class InMemorySettingsStore(
    initial: AppSettings = AppSettings(),
) : SettingsStore {

    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state.asStateFlow()

    override suspend fun saveShortcuts(value: List<KeyboardShortcut>) {
        state.update { it.copy(shortcuts = value.distinct().take(KeyboardShortcut.LIMIT)) }
    }

    override suspend fun saveGestures(value: GesturePreferences) {
        state.update { it.copy(gestures = value) }
    }

    val current: AppSettings
        get() = state.value

    override suspend fun saveLastHost(host: String, port: Int, pin: String?, hostname: String?) {
        val trimmedHost = host.trim()
        state.update { curr ->
            curr.copy(
                lastHost = trimmedHost,
                lastPort = port,
                savedPin = pin,
                lastHostname = hostname,
                useRemote = false,
            )
        }
    }

    override suspend fun saveRemote(value: RemoteEndpoint) {
        state.update { curr ->
            val home = if (curr.lastHost?.let(::isRemoteAddress) == true) {
                curr.copy(lastHost = null, lastHostname = null, savedPin = null,
                    lastPort = ProtocolConstants.DEFAULT_WS_PORT)
            } else curr
            home.copy(remote = value, useRemote = true)
        }
    }

    override suspend fun forget(host: String, port: Int) {
        state.update { it.without(host, port) }
    }

    override suspend fun saveDragLock(enabled: Boolean) {
        state.update { it.copy(dragLockEnabled = enabled) }
    }

    override suspend fun saveSensitivity(value: Float) {
        val clamped = sanitizeUiScale(value)
        state.update { it.copy(sensitivity = clamped) }
    }

    override suspend fun saveScrollSpeed(value: Float) {
        val clamped = sanitizeUiScale(value)
        state.update { it.copy(scrollSpeed = clamped) }
    }

    override suspend fun saveNaturalScroll(enabled: Boolean) {
        state.update { it.copy(naturalScroll = enabled) }
    }

    override suspend fun saveHapticsEnabled(enabled: Boolean) {
        state.update { it.copy(hapticsEnabled = enabled) }
    }

    override suspend fun saveKeyboardPopupMode(mode: KeyboardPopupMode) {
        state.update { it.copy(keyboardPopupMode = mode) }
    }

    override suspend fun saveFocusVideoForFullscreen(enabled: Boolean) {
        state.update { it.copy(focusVideoForFullscreen = enabled) }
    }

    override suspend fun saveMediaVolumeTarget(target: MediaVolumeTarget) {
        state.update { it.copy(mediaVolumeTarget = target) }
    }

    override suspend fun saveBrowser(browser: BrowserSettings) {
        state.update { it.copy(browser = browser) }
    }

    override suspend fun saveLastButton(button: LastButton) {
        state.update { it.copy(lastButton = button) }
    }

    override suspend fun saveAutoEnter(enabled: Boolean) {
        state.update { it.copy(autoEnter = enabled) }
    }

    override suspend fun saveLivePreview(enabled: Boolean) {
        state.update { it.copy(livePreview = enabled) }
    }

    override suspend fun saveAutoCheckUpdates(enabled: Boolean) {
        state.update { it.copy(autoCheckUpdates = enabled) }
    }

    override suspend fun saveFavorites(pc: String, ids: List<String>) {
        state.update { it.copy(favorites = it.favorites.with(pc, ids)) }
    }
}
