package com.pcremote.client.data.update

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class CachedUpdateState(
    val etag: String? = null,
    val lastCheckEpochMs: Long? = null,
    val lastAttemptEpochMs: Long? = null,
    val rateLimitResetEpochSec: Long? = null,
    val cachedRelease: ReleaseInfo? = null,
    val dismissedTag: String? = null,
)

interface UpdateCache {
    fun read(): CachedUpdateState
    fun write(state: CachedUpdateState)
}

class SharedPreferencesUpdateCache(
    context: Context,
) : UpdateCache {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun read(): CachedUpdateState {
        val releaseJson = prefs.getString(KEY_CACHED_RELEASE, null)
        val cachedRelease = releaseJson?.let {
            runCatching { json.decodeFromString<ReleaseInfo>(it) }.getOrNull()
        }
        return CachedUpdateState(
            etag = prefs.getString(KEY_ETAG, null),
            lastCheckEpochMs = prefs.getLongOrNull(KEY_LAST_CHECK_MS),
            lastAttemptEpochMs = prefs.getLongOrNull(KEY_LAST_ATTEMPT_MS),
            rateLimitResetEpochSec = prefs.getLongOrNull(KEY_RATE_LIMIT_RESET_SEC),
            cachedRelease = cachedRelease,
            dismissedTag = prefs.getString(KEY_DISMISSED_TAG, null),
        )
    }

    override fun write(state: CachedUpdateState) {
        prefs.edit {
            if (state.etag != null) putString(KEY_ETAG, state.etag) else remove(KEY_ETAG)
            if (state.lastCheckEpochMs != null) putLong(KEY_LAST_CHECK_MS, state.lastCheckEpochMs) else remove(KEY_LAST_CHECK_MS)
            if (state.lastAttemptEpochMs != null) putLong(KEY_LAST_ATTEMPT_MS, state.lastAttemptEpochMs) else remove(KEY_LAST_ATTEMPT_MS)
            if (state.rateLimitResetEpochSec != null) putLong(KEY_RATE_LIMIT_RESET_SEC, state.rateLimitResetEpochSec) else remove(KEY_RATE_LIMIT_RESET_SEC)
            if (state.cachedRelease != null) {
                putString(KEY_CACHED_RELEASE, json.encodeToString(state.cachedRelease))
            } else {
                remove(KEY_CACHED_RELEASE)
            }
            if (state.dismissedTag != null) putString(KEY_DISMISSED_TAG, state.dismissedTag) else remove(KEY_DISMISSED_TAG)
        }
    }

    private fun android.content.SharedPreferences.getLongOrNull(key: String): Long? =
        if (contains(key)) getLong(key, 0L) else null

    companion object {
        private const val PREFS_NAME = "pcremote_update_cache"
        private const val KEY_ETAG = "etag"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_LAST_ATTEMPT_MS = "last_attempt_ms"
        private const val KEY_RATE_LIMIT_RESET_SEC = "rate_limit_reset_sec"
        private const val KEY_CACHED_RELEASE = "cached_release"
        private const val KEY_DISMISSED_TAG = "dismissed_tag"
    }
}

class InMemoryUpdateCache(
    initial: CachedUpdateState = CachedUpdateState(),
) : UpdateCache {
    @Volatile
    private var state: CachedUpdateState = initial

    override fun read(): CachedUpdateState = state

    override fun write(state: CachedUpdateState) {
        this.state = state
    }
}
