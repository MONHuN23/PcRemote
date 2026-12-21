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
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.protocol.ProtocolConstants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

private const val UI_SENSITIVITY_MIN = 0.5f
private const val UI_SENSITIVITY_MAX = 2.5f

private fun sanitizeUiScale(value: Float): Float =
    (if (value.isFinite()) value else 1.0f).coerceIn(UI_SENSITIVITY_MIN, UI_SENSITIVITY_MAX)

data class AppSettings(
    val lastHost: String? = null,
    val lastPort: Int = ProtocolConstants.DEFAULT_WS_PORT,
    val savedPin: String? = null,
    val dragLockEnabled: Boolean = lastHost.isNullOrBlank(),
    val sensitivity: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    val naturalScroll: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val keyboardPopupMode: KeyboardPopupMode = KeyboardPopupMode.SMART,
)

private fun parseKeyboardPopupMode(name: String?): KeyboardPopupMode =
    KeyboardPopupMode.entries.firstOrNull { it.name == name } ?: KeyboardPopupMode.SMART

interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun saveLastHost(host: String, port: Int, pin: String? = null)
    suspend fun saveDragLock(enabled: Boolean)
    suspend fun saveSensitivity(value: Float)
    suspend fun saveScrollSpeed(value: Float)
    suspend fun saveNaturalScroll(enabled: Boolean)
    suspend fun saveHapticsEnabled(enabled: Boolean)
    suspend fun saveKeyboardPopupMode(mode: KeyboardPopupMode)
}

private val Context.pcRemoteDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pcremote_settings",
)

class DataStoreSettingsStore(
    private val context: Context,
) : SettingsStore {

    private object Keys {
        val DRAG_LOCK = booleanPreferencesKey("drag_lock")
        val LAST_HOST = stringPreferencesKey("last_host")
        val LAST_PORT = intPreferencesKey("last_port")
        val SAVED_PIN = stringPreferencesKey("saved_pin")
        val SENSITIVITY = floatPreferencesKey("sensitivity")
        val SCROLL_SPEED = floatPreferencesKey("scroll_speed")
        val NATURAL_SCROLL = booleanPreferencesKey("natural_scroll")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val KEYBOARD_POPUP_MODE = stringPreferencesKey("keyboard_popup_mode")
    }

    override val settings: Flow<AppSettings> = context.pcRemoteDataStore.data.map { prefs ->
        AppSettings(
            lastHost = prefs[Keys.LAST_HOST],
            dragLockEnabled = prefs[Keys.DRAG_LOCK] ?: prefs[Keys.LAST_HOST].isNullOrBlank(),
            lastPort = prefs[Keys.LAST_PORT] ?: ProtocolConstants.DEFAULT_WS_PORT,
            savedPin = prefs[Keys.SAVED_PIN],
            sensitivity = sanitizeUiScale(prefs[Keys.SENSITIVITY] ?: 1.0f),
            scrollSpeed = sanitizeUiScale(prefs[Keys.SCROLL_SPEED] ?: 1.0f),
            naturalScroll = prefs[Keys.NATURAL_SCROLL] ?: true,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            keyboardPopupMode = parseKeyboardPopupMode(prefs[Keys.KEYBOARD_POPUP_MODE]),
        )
    }

    override suspend fun saveLastHost(host: String, port: Int, pin: String?) {
        val trimmedHost = host.trim()
        context.pcRemoteDataStore.edit { prefs ->
            prefs[Keys.DRAG_LOCK] = prefs[Keys.DRAG_LOCK] ?: prefs[Keys.LAST_HOST].isNullOrBlank()
            prefs[Keys.LAST_HOST] = trimmedHost
            prefs[Keys.LAST_PORT] = port
            if (pin != null) prefs[Keys.SAVED_PIN] = pin else prefs.remove(Keys.SAVED_PIN)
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
}

class InMemorySettingsStore(
    initial: AppSettings = AppSettings(),
) : SettingsStore {

    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state.asStateFlow()

    val current: AppSettings
        get() = state.value

    override suspend fun saveLastHost(host: String, port: Int, pin: String?) {
        val trimmedHost = host.trim()
        state.update { curr ->
            curr.copy(
                lastHost = trimmedHost,
                lastPort = port,
                savedPin = pin,
            )
        }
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
}
