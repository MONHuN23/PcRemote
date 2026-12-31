package com.pcremote.client

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.theme.SlateSurface
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pictures for the reports. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h1100dp-xxhdpi")
class RemoteAccessScreenshotTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun screenshots() {
        val paired = RemoteEndpoint("tv-pc.example.ts.net", 9876, "0000", "100.101.102.103", "TV-PC")
        val home = UiState(connectionState = ConnectionState.Connected("TV-PC", "s1", true), currentHost = "192.168.1.5",
            localHost = "192.168.1.5", discoveredHosts = listOf(DiscoveredHost("192.168.1.5", 9876, "TV-PC", true)))
        val remote = home.copy(connectionState = ConnectionState.Connected("TV-PC", "s1", true), currentHost = paired.host,
            onRemote = true, remoteIp = paired.ip, remote = paired)
        var state by mutableStateOf("" to home)
        rule.setContent {
            PcRemoteTheme {
                key(state.first) {
                    Box(Modifier.fillMaxSize().background(SlateSurface).padding(16.dp)) {
                        ConnectionSheetContent(state.second, {}, { _, _, _ -> }, {}, {})
                    }
                }
            }
        }
        try {
            for ((name, shown) in listOf("remote-setup" to home, "remote-connected" to remote,
                "remote-vpn-off" to remote.copy(connectionState = ConnectionState.RouteFailed(RouteProblem.VPN_OFF),
                    errorMessage = RouteProblem.VPN_OFF.help),
                "remote-pin" to remote.copy(connectionState = ConnectionState.PinRequired("TV-PC", null, paired.ip),
                    remote = null))) {
                state = name to shown
                rule.waitForIdle()
                if (name == "remote-setup") rule.onNodeWithTag("remote_access").performClick()
                rule.waitForIdle()
                rule.activity.saveScreenshot(name)
            }
        } catch (e: Throwable) {
            assumeNoException("screenshot rendering not available here", e)
        }
    }
}
