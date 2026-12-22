package com.pcremote.client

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

        composeRule.onNodeWithTag("btn_reconnect").performScrollTo().performClick()
        assertEquals(1, reconnectClicks)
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
        composeRule.onNodeWithTag("btn_switch_pc").performScrollTo().performClick()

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
}
