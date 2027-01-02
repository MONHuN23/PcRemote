package com.pcremote.client

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.pcremote.client.data.transport.RouteProblem
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.SavedPc
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.connection.SettingsSheetContent
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectionSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun connectionSheet_showsDiscoveredHosts_manualConnect_andHidesPinWhenConnected() {
        var rescanCount = 0
        var connectedArgs: Triple<String, Int, String?>? = null
        var disconnectCount = 0
        var reconnectClicks = 0

        val state = UiState(
            connectionState = ConnectionState.Connected("LIVINGROOM-PC", "s1"),
            currentHost = "192.168.1.10",
            currentPort = 9876,
            discoveredHosts = listOf(
                DiscoveredHost("192.168.1.10", 9876, "LIVINGROOM-PC", authRequired = false),
            ),
        )

        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(
                    uiState = state,
                    onRescan = { rescanCount += 1 },
                    onConnectToHost = { h, p, pin -> connectedArgs = Triple(h, p, pin) },
                    onSubmitPin = {},
                    onDisconnect = { disconnectCount += 1 },
                    onReconnect = { reconnectClicks += 1 },
                )
            }
        }

        // PIN prompt hidden when Connected
        composeRule.onNodeWithTag("pin_prompt_section").assertDoesNotExist()
        composeRule.onNodeWithTag("discovered_host_192.168.1.10_9876").performScrollTo().assertIsDisplayed()

        // Rescan
        composeRule.onNodeWithTag("btn_rescan").performClick()
        assertEquals(1, rescanCount)

        // Manual IP + Port connect.
        composeRule.onNodeWithTag("manual_host_input").assertDoesNotExist()
        composeRule.onNodeWithTag("manual_connection").performScrollTo().performClick()
        composeRule.onNodeWithTag("manual_host_input").performScrollTo().performTextReplacement("192.168.1.99")
        composeRule.onNodeWithTag("manual_port_input").performScrollTo().performTextReplacement("9880")
        composeRule.onNodeWithTag("btn_manual_connect").performScrollTo().performClick()
        assertEquals(Triple("192.168.1.99", 9880, null), connectedArgs)

        // F-03: Redundant Reconnect button is hidden while already connected and healthy.
        composeRule.onNodeWithTag("btn_reconnect").assertDoesNotExist()
        // Connected LAN host in Nearby PCs is badged as "Connected".
        composeRule.onNodeWithTag("discovered_host_connected_badge", useUnmergedTree = true).assertExists()
        // Disconnect
        composeRule.onNodeWithTag("btn_disconnect").performScrollTo().performClick()
        assertEquals(1, disconnectCount)
    }

    @Test
    fun connectionSheet_showsPinPromptWithErrorAndSubmitsFourDigitPin() {
        var submittedPin: String? = null

        val state = UiState(
            connectionState = ConnectionState.PinRequired(
                hostname = "LIVINGROOM-PC",
                errorMessage = "Invalid PIN (attempt 1/3)",
            ),
            currentHost = "192.168.1.10",
            currentPort = 9876,
        )

        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(
                    uiState = state,
                    onRescan = {},
                    onConnectToHost = { _, _, _ -> },
                    onSubmitPin = { submittedPin = it },
                    onDisconnect = {},
                )
            }
        }

        composeRule.onNodeWithTag("pin_prompt_section").assertIsDisplayed()
        composeRule.onNodeWithTag("pin_error_text").assertIsDisplayed()
        composeRule.onNodeWithText("Invalid PIN (attempt 1/3)").assertIsDisplayed()

        composeRule.onNodeWithTag("pin_input").performTextReplacement("4829")
        composeRule.onNodeWithTag("btn_submit_pin").performClick()
        assertEquals("4829", submittedPin)
    }

    @Test
    fun settingsSheet_triggersTogglesReconnectAndSwitchPc() {
        var naturalScrollSet: Boolean? = null
        var hapticsSet: Boolean? = null
        var switchPcClicks = 0

        val state = UiState(
            sensitivity = 1.25f,
            scrollSpeed = 1.50f,
            naturalScroll = true,
            hapticsEnabled = true,
            currentHost = "192.0.2.108",
        )

        composeRule.setContent {
            PcRemoteTheme {
                SettingsSheetContent(
                    uiState = state,
                    onSensitivityChange = {},
                    onScrollSpeedChange = {},
                    onNaturalScrollChange = { naturalScrollSet = it },
                    onHapticsEnabledChange = { hapticsSet = it },
                    onReconnect = {},
                    onSwitchPc = { switchPcClicks += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("slider_sensitivity").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_scroll_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_natural_scroll").performScrollTo().performClick()
        composeRule.onNodeWithTag("switch_haptics").performScrollTo().performClick()
        // F-08: Single Connect to PC row opens ConnectionSheet directly; redundant Switch PC removed.
        composeRule.onNodeWithTag("btn_switch_pc").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_connect").performScrollTo().performClick()

        assertEquals(false, naturalScrollSet)
        assertEquals(false, hapticsSet)
        assertTrue(switchPcClicks == 1)
    }

    @Test
    fun settingsSheet_autoKeyboardModePicker() {
        val mode = mutableStateOf(KeyboardPopupMode.SMART)
        val picked = mutableListOf<KeyboardPopupMode>()

        composeRule.setContent {
            PcRemoteTheme {
                SettingsSheetContent(
                    uiState = UiState(keyboardPopupMode = mode.value),
                    onSensitivityChange = {},
                    onScrollSpeedChange = {},
                    onNaturalScrollChange = {},
                    onHapticsEnabledChange = {},
                    onReconnect = {},
                    onSwitchPc = {},
                    onKeyboardPopupModeChange = {
                        mode.value = it
                        picked += it
                    },
                )
            }
        }

        composeRule.onNodeWithTag("popup_mode_picker").performScrollTo()
        composeRule.onNodeWithTag("popup_mode_description").assertTextContains("Ctrl+T", substring = true)
        composeRule.onNodeWithTag("popup_mode_smart").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("popup_mode_manual").assertIsDisplayed().assertIsNotSelected()
        composeRule.onNodeWithTag("popup_mode_disabled").assertIsDisplayed().assertIsNotSelected()

        composeRule.onNodeWithTag("popup_mode_manual").performClick()
        assertEquals(listOf(KeyboardPopupMode.MANUAL), picked)
        composeRule.onNodeWithTag("popup_mode_manual").assertIsSelected()
        composeRule.onNodeWithTag("popup_mode_smart").assertIsNotSelected()
        composeRule.onNodeWithTag("popup_mode_description").assertTextContains("Show a dot", substring = true)

        composeRule.onNodeWithTag("popup_mode_disabled").performClick()
        assertEquals(listOf(KeyboardPopupMode.MANUAL, KeyboardPopupMode.DISABLED), picked)
        composeRule.onNodeWithTag("popup_mode_disabled").assertIsSelected()
        composeRule.onNodeWithTag("popup_mode_description").assertTextContains("No automatic", substring = true)

        composeRule.onNodeWithTag("popup_mode_smart").performClick()
        assertEquals(listOf(KeyboardPopupMode.MANUAL, KeyboardPopupMode.DISABLED, KeyboardPopupMode.SMART), picked)
        composeRule.onNodeWithTag("popup_mode_smart").assertIsSelected()
    }

    @Test
    fun invalidPortNeverReroutesAndEmptyUsesDefault() {
        val sent = mutableListOf<Int>()
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(UiState(currentHost = "pc"), {}, { _, p, _ -> sent += p }, {}, {})
            }
        }
        composeRule.onNodeWithTag("manual_connection").performScrollTo().performClick()
        val port = composeRule.onNodeWithTag("manual_port_input")
        val connect = composeRule.onNodeWithTag("btn_manual_connect")
        for (invalid in listOf("0", "-1", "65536", "abc", "8x")) {
            port.performScrollTo().performTextReplacement(invalid)
            connect.performScrollTo().assertIsNotEnabled()
        }
        assertTrue(sent.isEmpty())
        port.performTextReplacement("")
        connect.performClick()
        assertEquals(listOf(9876), sent)
    }

    @Test
    fun fe24_addressErrorIsShownWhileDisconnected() {
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(UiState(errorMessage = "Enter a valid host and port (1-65535)"), {}, { _, _, _ -> }, {}, {})
            }
        }
        composeRule.onNodeWithTag("connection_error").assertTextContains("valid host", substring = true)
    }

    @Test
    fun fe01_pastedAddressWithPortConnects() {
        val sent = mutableListOf<Pair<String, Int>>()
        composeRule.setContent {
            PcRemoteTheme { ConnectionSheetContent(UiState(), {}, { h, p, _ -> sent += h to p }, {}, {}) }
        }
        composeRule.onNodeWithTag("manual_connection").performScrollTo().performClick()
        val host = composeRule.onNodeWithTag("manual_host_input")
        val connect = composeRule.onNodeWithTag("btn_manual_connect")
        for (address in listOf(" 192.168.1.5:9880 ", "192.168.1.5", "fe80::1")) {
            host.performScrollTo().performTextReplacement(address)
            connect.performScrollTo().performClick()
        }
        assertEquals(listOf("192.168.1.5" to 9880, "192.168.1.5" to 9876, "fe80::1" to 9876), sent)
        host.performScrollTo().performTextReplacement("192.168.1.5:99999")
        connect.performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun sec03_noPinQuestionOffersBothAnswers() {
        val answers = mutableListOf<String>()
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(
                    UiState(connectionState = ConnectionState.NoPinConfirmation("TV-PC"), currentHost = "10.0.0.2"),
                    {}, { _, _, _ -> }, {}, onDisconnect = { answers += "cancel" }, onAcceptNoPin = { answers += "accept" },
                )
            }
        }
        composeRule.onNodeWithTag("btn_reconnect").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_accept_no_pin").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_cancel_no_pin").performScrollTo().performClick()
        assertEquals(listOf("accept", "cancel"), answers)
    }

    @Test
    fun fe12_movedPcConnectsOnTap() {
        val sent = mutableListOf<String>()
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(
                    UiState(connectionState = ConnectionState.Unreachable, currentHost = "10.0.0.2",
                        movedHost = DiscoveredHost("10.0.0.9", 9876, "TV-PC", true)),
                    {}, { h, _, _ -> sent += h }, {}, {},
                )
            }
        }
        composeRule.onNodeWithTag("moved_host").assertTextContains("TV-PC", substring = true)
        composeRule.onNodeWithTag("btn_moved_host").performScrollTo().performClick()
        assertEquals(listOf("10.0.0.9"), sent)
    }

    @Test
    fun fe09_sliderSavesOnceOnRelease() {
        val saved = mutableListOf<Float>()
        composeRule.setContent {
            PcRemoteTheme { SettingsSheetContent(UiState(), { saved += it }, {}, {}, {}, {}, {}) }
        }
        val slider = composeRule.onNodeWithTag("slider_sensitivity")
        slider.performTouchInput {
            down(center)
            for (i in 1..8) moveBy(Offset(width / 20f, 0f))
        }
        composeRule.runOnIdle { assertEquals(emptyList<Float>(), saved) }
        slider.performTouchInput { up() }
        composeRule.runOnIdle { assertEquals(1, saved.size) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) } // what TalkBack does
        composeRule.runOnIdle { assertEquals(listOf(2f), saved.drop(1)) }
    }

    @Test
    fun forget_everySavedAddressAsksFirstAndNamesItself() {
        val home = SavedPc("192.168.1.5", 9876, "TV-PC")
        val away = SavedPc(paired.host, paired.port, "TV-PC", true)
        val forgot = mutableListOf<SavedPc>()
        val sent = mutableListOf<String>()
        var state by mutableStateOf(UiState(currentHost = home.host, localHost = home.host, remote = paired, saved = listOf(home, away)))
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(state, {}, { h, _, _ -> sent += h }, {}, { sent += "disconnect" }, onForget = {
                    forgot += it
                    state = state.copy(saved = state.saved - it)
                })
            }
        }
        // F-03: Active paired Tailscale alternate route is managed via Local | Tailscale & Remote access,
        // so it isn't duplicated in Saved PCs while active. Forgetting the active PC works in every state,
        // and forgetting the Tailscale route works from Remote access.
        for (now in listOf(ConnectionState.Disconnected, ConnectionState.Connecting(), ConnectionState.Reconnecting(2), ConnectionState.Unreachable,
            ConnectionState.PinRequired("TV-PC"), ConnectionState.NoPinConfirmation("TV-PC"), ConnectionState.ReplacedElsewhere,
            ConnectionState.Authenticating("TV-PC"), ConnectionState.Connected("TV-PC", "s"))) {
            state = state.copy(connectionState = now)
            composeRule.onNodeWithTag("btn_forget").performScrollTo().assertIsEnabled()
            composeRule.onNodeWithTag("saved_${away.host}_9876").assertDoesNotExist()
        }
        composeRule.onNodeWithTag("btn_disconnect").assertExists()

        composeRule.onNodeWithTag("btn_forget").performScrollTo().performClick()
        composeRule.onNodeWithText("Local · 192.168.1.5:9876").assertIsDisplayed()
        composeRule.onNodeWithText("The connection ends.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Tailscale · ${away.address} stays saved.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("forget_cancel").performClick()
        composeRule.onNodeWithTag("forget_dialog").assertDoesNotExist()
        assertTrue(forgot.isEmpty() && sent.isEmpty())

        composeRule.onNodeWithTag("remote_access").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_forget_remote").performScrollTo().performClick()
        composeRule.onNode(hasText("Tailscale · ${away.address}") and hasAnyAncestor(hasTestTag("forget_dialog"))).assertIsDisplayed()
        composeRule.onNodeWithText("The connection ends.", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("forget_confirm").performClick()
        assertEquals(listOf(away), forgot)
        composeRule.onNodeWithTag("connection_back").performClick()
        composeRule.onNodeWithTag("saved_${away.host}_9876").assertDoesNotExist()

        // Another PC is chosen: the saved one stays in reach. A failure is told.
        state = state.copy(currentHost = "192.168.1.9", connectionState = ConnectionState.PinRequired("OTHER"),
            saved = listOf(home.copy(takesFavorites = true)), forgetError = "Couldn’t forget TV-PC")
        composeRule.onNodeWithTag("btn_forget").assertDoesNotExist()
        composeRule.onNodeWithTag("forget_error").assertExists()
        composeRule.onNodeWithTag("btn_forget_192.168.1.5_9876").performScrollTo().performClick()
        composeRule.onNodeWithText("favorite apps", substring = true).assertIsDisplayed()
        state = state.copy(saved = emptyList()) // gone meanwhile: nothing left to ask
        composeRule.onNodeWithTag("forget_dialog").assertDoesNotExist()
        assertTrue(sent.isEmpty())
    }

    private val paired = RemoteEndpoint("tv-pc.example.ts.net", 9876, "2222", "100.101.102.103", "TV-PC")

    @Test
    fun remote_firstPairingChecksTheAddress() {
        val sent = mutableListOf<Triple<String, Int, String?>>()
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(UiState(currentHost = "192.168.1.5", localHost = "192.168.1.5"), {},
                    { h, p, pin -> sent += Triple(h, p, pin) }, {}, {})
            }
        }
        composeRule.onNodeWithTag("route_choice").assertDoesNotExist() // nothing to choose between yet
        composeRule.onNodeWithTag("remote_access").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_forget_remote").assertDoesNotExist()
        val address = composeRule.onNodeWithTag("remote_host_input")
        val connect = composeRule.onNodeWithTag("btn_remote_connect")
        connect.performScrollTo().assertIsNotEnabled()
        for (bad in listOf("192.168.1.5", "tv-pc", "fd7a:115c:a1e0::1")) {
            address.performScrollTo().performTextReplacement(bad)
            composeRule.onNodeWithTag("remote_host_error").performScrollTo().assertIsDisplayed()
            connect.performScrollTo().assertIsNotEnabled()
        }
        for ((i, good) in listOf("100.101.102.103:9880", "TV-PC.example.ts.net").withIndex()) {
            if (i > 0) composeRule.onNodeWithTag("remote_access").performScrollTo().performClick() // it went back to the status
            address.performScrollTo().performTextReplacement(good)
            connect.performScrollTo().performClick()
        }
        assertEquals(listOf(Triple("100.101.102.103", 9880, null), Triple("tv-pc.example.ts.net", 9876, null)), sent)
    }

    @Test
    fun remote_showsRouteAddressAndProblem() {
        val routes = mutableListOf<Boolean>()
        val forgot = mutableListOf<SavedPc>()
        var state by mutableStateOf(UiState(connectionState = ConnectionState.Connected("TV-PC", "s1", true, remoteIp = paired.ip),
            currentHost = paired.host, onRemote = true, remoteIp = paired.ip, remote = paired, localHost = "192.168.1.5",
            saved = listOf(SavedPc("192.168.1.5", 9876, "TV-PC"), SavedPc(paired.host, paired.port, "TV-PC", true))))
        composeRule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(state, {}, { _, _, _ -> }, {}, {}, onSelectRoute = { routes += it },
                    onForget = { forgot += it })
            }
        }
        composeRule.onNodeWithText("Connected · Tailscale").assertIsDisplayed()
        composeRule.onNodeWithTag("remote_ip").assertTextContains("100.101.102.103", substring = true)
        composeRule.onNodeWithTag("route_tailscale").assertIsSelected()
        composeRule.onNodeWithTag("route_local").assertIsNotSelected().performClick()
        assertEquals(listOf(false), routes)
        composeRule.onNodeWithTag("remote_access").performScrollTo().performClick()
        composeRule.onNodeWithText("100.101.102.103").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_remote_ip").performScrollTo().performClick()
        composeRule.onNodeWithTag("remote_host_input").assertTextContains("100.101.102.103")
        composeRule.onNodeWithTag("btn_remote_name").performScrollTo().performClick()
        composeRule.onNodeWithTag("remote_host_input").assertTextContains(paired.host)
        composeRule.onNodeWithTag("btn_forget_remote").performScrollTo().performClick()
        assertTrue(forgot.isEmpty()) // it asks first
        composeRule.onNodeWithTag("forget_confirm").performClick()
        assertEquals(listOf(paired.host), forgot.map { it.host })
        composeRule.onNodeWithTag("connection_back").performClick()

        for (problem in RouteProblem.entries) {
            state = state.copy(connectionState = ConnectionState.RouteFailed(problem), errorMessage = problem.help)
            composeRule.onNodeWithText(problem.title).assertExists()
            composeRule.onNodeWithTag("connection_error").assertTextContains(problem.help)
            composeRule.onNodeWithTag("btn_accept_no_pin").assertDoesNotExist()
        }
        // The home address form never fills itself with the remote one.
        composeRule.onNodeWithTag("manual_connection").performScrollTo().performClick()
        composeRule.onNodeWithTag("manual_host_input").assertTextContains("192.168.1.5")
    }
}
