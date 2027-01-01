package com.pcremote.client

import com.pcremote.client.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GestureSettingsTest {
    @Test
    fun preferencesSurviveStoreRecreationAndResetOnlyGestures() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = DataStoreSettingsStore(context)
        val browser = BrowserSettings(automatic = false, placement = BrowserPlacement.OVERLAY)
            .choose(0, BrowserAction.REFRESH)
        store.saveBrowser(browser)
        assertEquals(browser, DataStoreSettingsStore(context).settings.first().browser)
        store.saveDragLock(false)
        store.saveSensitivity(2f)
        val pins = listOf(KeyboardShortcut.ENTER, KeyboardShortcut.RIGHT, KeyboardShortcut.COPY)
        store.saveShortcuts(pins)
        assertEquals(pins, DataStoreSettingsStore(context).settings.first().shortcuts)
        store.saveShortcuts(emptyList())
        assertEquals(emptyList<KeyboardShortcut>(), DataStoreSettingsStore(context).settings.first().shortcuts)
        val before = store.settings.first()
        val custom = GesturePreferences(TwoTap.MIDDLE, ThreeTap.MUTE, ThreeSwipe.BROWSER)
        store.saveGestures(custom)
        val reopened = DataStoreSettingsStore(context)
        assertEquals(before.copy(gestures = custom), reopened.settings.first())
        reopened.saveGestures(GesturePreferences())
        assertEquals(before.copy(gestures = GesturePreferences()), store.settings.first())
    }

    @Test
    fun remoteAddressIsKeptApartFromTheHomeOne() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = DataStoreSettingsStore(context)
        store.saveLastHost("192.168.1.5", 9876, "1111", "TV-PC")
        val home = store.settings.first()
        val remote = RemoteEndpoint("tv-pc.example.ts.net", 9880, "2222", "100.64.0.1", "TV-PC")
        store.saveRemote(remote)
        assertEquals(home.copy(remote = remote, useRemote = true), DataStoreSettingsStore(context).settings.first())
        store.saveLastHost("192.168.1.5", 9876, "1111", "TV-PC")
        assertEquals(home.copy(remote = remote), store.settings.first())
        store.forget(remote.host, remote.port)
        assertEquals(home, store.settings.first())

        // An address from before the two were kept apart moves over.
        store.saveLastHost("100.64.0.1", 9876, "1111", "TV-PC")
        store.saveRemote(remote)
        assertEquals(home.copy(lastHost = null, lastHostname = null, savedPin = null, remote = remote, useRemote = true),
            store.settings.first())
    }
}
