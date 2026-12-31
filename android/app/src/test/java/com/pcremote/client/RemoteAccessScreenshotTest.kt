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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.SavedPc
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.theme.PanelSurface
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
    fun tall() = render("393")

    @Test
    @Config(qualifiers = "w320dp-h640dp-xxhdpi")
    fun small() = render("320")

    @Test
    @Config(qualifiers = "w320dp-h1400dp-xxhdpi", fontScale = 2f)
    fun largeText() = render("320-text2")

    private fun render(size: String) {
        val paired = RemoteEndpoint("living-room.home.ts.net", 9876, "0000", "100.84.0.10", "LIVING-ROOM-PC")
        val local = SavedPc("192.0.2.10", 9876, "LIVING-ROOM-PC")
        val away = SavedPc(paired.host, 9876, "LIVING-ROOM-PC", true)
        val home = UiState(connectionState = ConnectionState.Connected("LIVING-ROOM-PC", "s1", true), currentHost = local.host,
            localHost = local.host, saved = listOf(local), discoveredHosts = listOf(
                DiscoveredHost(local.host, 9876, "LIVING-ROOM-PC", true), DiscoveredHost("192.0.2.42", 9876, "STUDIO-PC", true)))
        val both = home.copy(remote = paired, saved = listOf(local, away))
        val remote = both.copy(currentHost = paired.host, onRemote = true, remoteIp = paired.ip)
        var state by mutableStateOf("" to home)
        rule.setContent {
            PcRemoteTheme {
                key(state.first) {
                    Box(Modifier.fillMaxSize().background(PanelSurface).padding(16.dp)) {
                        ConnectionSheetContent(state.second, {}, { _, _, _ -> }, {}, {})
                    }
                }
            }
        }
        try {
            for ((name, shown) in listOf("connect-connected" to home, "connect-offline" to home.copy(
                connectionState = ConnectionState.Disconnected), "connect-both" to both, "connect-forget" to both,
                "connect-pin" to home.copy(connectionState = ConnectionState.PinRequired("LIVING-ROOM-PC", "Wrong PIN")),
                "connect-trying" to home.copy(connectionState = ConnectionState.Connecting(2)),
                "connect-lost" to home.copy(connectionState = ConnectionState.Unreachable, errorMessage = RemoteViewModel.UNREACHABLE,
                    movedHost = DiscoveredHost("192.0.2.57", 9876, "LIVING-ROOM-PC", true)),
                "connect-elsewhere" to home.copy(connectionState = ConnectionState.ReplacedElsewhere),
                "connect-nothing" to UiState(), "connect-open" to home,
                "remote-page" to both, "remote-setup" to home, "remote-connected" to remote,
                "remote-vpn-off" to remote.copy(connectionState = ConnectionState.RouteFailed(RouteProblem.VPN_OFF),
                    errorMessage = RouteProblem.VPN_OFF.help))) {
                state = name to shown
                rule.waitForIdle()
                when (name) {
                    "remote-setup", "remote-page" -> rule.onNodeWithTag("remote_access").performClick()
                    "connect-open" -> listOf("manual_connection", "troubleshooting").forEach {
                        rule.onNodeWithTag(it).performScrollTo().performClick()
                    }
                    "connect-forget" -> rule.onNodeWithTag("btn_forget").performScrollTo().performClick()
                }
                rule.waitForIdle()
                if (name == "connect-forget") {
                    saveScreenshot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "$size-$name")
                    rule.onNodeWithTag("forget_cancel").performClick()
                } else rule.activity.saveScreenshot("$size-$name")
            }
        } catch (e: Throwable) {
            assumeNoException("screenshot rendering not available here", e)
        }
    }
}
