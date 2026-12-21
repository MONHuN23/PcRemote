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
}
