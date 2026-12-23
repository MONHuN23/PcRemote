package com.pcremote.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.ui.RemoteViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActivityRecreationTest {
    private val link = LoopbackMockTransport()

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() } as T
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test
    fun fe06_rotationKeepsTheSessionAndLeavingEndsIt() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        // First to ask for it, so the activity gets this one instead of a real connection.
        ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume()
        idle()
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        link.clearSentMessages()

        controller.recreate()
        idle()
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        assertTrue("no new session was started", link.getSentMessages().none { it is com.pcremote.client.protocol.ConfigMessage })

        controller.pause().stop()
        idle()
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
        controller.start().resume() // registering the Wi-Fi callback again must work
        idle()
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        controller.pause().stop().destroy()
    }
}
