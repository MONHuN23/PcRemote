package com.pcremote.client

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.PowerUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The four screens of the "Power gomb" mockup: used as a user would, and drawn to PNG files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class PowerScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val display = DisplayInfo("1", "Main display", 0, 0, 3840, 2160, 1.75, 60.0, primary = true)
    private val video = MediaSessionInfo("Brave", "Brave", "Harbour timelapse", "", "playing", position = 5.0,
        duration = 90.0, canPlayPause = true, canSeek = true, current = true, canJump = true)
    private val base = UiState(
        connectionState = ConnectionState.Connected("DESKTOP-EJ70I1V", "s", power = PowerAction.entries), hapticsEnabled = false,
        displays = DisplayUiState(available = true, displays = listOf(display, display.copy(id = "2"), display.copy(id = "3"))),
        media = MediaUiState(available = true, loading = false, sessions = listOf(video), target = video.id, canTargetFullscreen = true),
    )
    private val state = mutableStateOf(base)
    private val sent = mutableListOf<ClientMessage>()
    private val calls = mutableListOf<String>()

    private fun show() = rule.setContent {
        PcRemoteTheme {
            TouchpadScreen(state.value, {}, {}, { calls += "keyboard" }, { sent.add(it) },
                onTogglePower = { calls += "toggle" }, onPower = { calls += it.name },
                onConfirmPower = { calls += if (it) "yes" else "no" }, onReconnect = { calls += "reconnect" })
        }
    }

    private fun set(power: PowerUiState, connection: ConnectionState = base.connectionState) {
        rule.runOnIdle { state.value = base.copy(power = power, connectionState = connection) }
        rule.waitForIdle()
    }

    private fun drawAll(size: String) {
        show()
        rule.runOnIdle { rule.activity.saveScreenshot("power-main$size") }
        set(PowerUiState(menuOpen = true))
        for (action in PowerAction.entries) {
            rule.onNodeWithTag("power_${action.name.lowercase()}").performScrollTo().assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }
        rule.onNodeWithTag("power_lock").performScrollTo()
        rule.runOnIdle { rule.activity.saveScreenshot("power-menu$size") }
        set(PowerUiState(asking = PowerAction.SHUTDOWN))
        rule.onNodeWithTag("power_cancel").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("power_confirm").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { ShadowDialog.getLatestDialog().window!!.decorView.let { saveScreenshot(it, "power-confirm$size") } }
        for (stage in PowerStage.entries) {
            set(PowerUiState(stage = stage, hostname = "DESKTOP-EJ70I1V"),
                if (stage == PowerStage.OFF) ConnectionState.Unreachable else base.connectionState)
            // F-05: Connected live states show calm status/progress instead of a futile Reconnect button.
            when (stage) {
                PowerStage.LOCKED -> {
                    rule.onNodeWithTag("power_locked_status").performScrollTo().assertIsDisplayed()
                    rule.onNodeWithTag("power_reconnect").assertDoesNotExist()
                }
                PowerStage.GOING_TO_SLEEP, PowerStage.SHUTTING_DOWN -> {
                    rule.onNodeWithTag("power_transition_status").performScrollTo().assertIsDisplayed()
                    rule.onNodeWithTag("power_reconnect").assertDoesNotExist()
                }
                else -> rule.onNodeWithTag("power_reconnect").performScrollTo().assertIsDisplayed()
            }
            rule.runOnIdle { rule.activity.saveScreenshot("power-${stage.name.lowercase()}$size") }
        }
        set(PowerUiState(stage = PowerStage.RESTARTING), ConnectionState.RestartWaiting)
        rule.onNode(hasText("PC restarting") and hasAnyAncestor(hasTestTag("power_notice")))
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Waiting for PC").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("btn_cancel_connect").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("power_reconnect").assertDoesNotExist()
        set(PowerUiState(stage = PowerStage.RESTARTING), ConnectionState.Reconnecting(2))
        rule.onNode(hasText("PC restarting") and hasAnyAncestor(hasTestTag("power_notice")))
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("btn_cancel_connect").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("power_reconnect").assertDoesNotExist()
        rule.runOnIdle { rule.activity.saveScreenshot("power-trying$size") }
    }

    @Test fun mockupScreens() = drawAll("")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun mockupScreensOnATinyPhone() = drawAll("-tiny")

    @Test @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun mockupScreensOnASide() = drawAll("-side")

    @Test @Config(fontScale = 2f)
    fun mockupScreensWithLargeText() = drawAll("-large")

    @Test
    fun menuPicksAndClosesWithoutTouchingThePc() {
        show()
        rule.onNodeWithTag("btn_power").assertContentDescriptionEquals("Power").performClick()
        set(PowerUiState(menuOpen = true))
        rule.onNodeWithTag("btn_power").assertIsSelected()
        for (action in PowerAction.entries) rule.onNodeWithTag("power_${action.name.lowercase()}").performClick()
        rule.onNodeWithTag("power_scrim").performTouchInput { click(bottomLeft) }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(listOf("toggle", "LOCK", "SLEEP", "RESTART", "SHUTDOWN", "toggle", "toggle"), calls)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun dialogAnswers() {
        show()
        set(PowerUiState(asking = PowerAction.RESTART))
        rule.onNodeWithText("Restart the PC?").assertExists()
        rule.onNodeWithTag("power_confirm").performClick()
        rule.onNodeWithTag("power_cancel").performClick()
        assertEquals(listOf("yes", "no"), calls)
    }

    @Test
    fun onlyWhatThePcOffers() {
        show()
        val some = ConnectionState.Connected("PC", "s", power = listOf(PowerAction.LOCK, PowerAction.SHUTDOWN))
        set(PowerUiState(menuOpen = true), some)
        rule.onNodeWithTag("power_sleep").assertDoesNotExist()
        rule.onNodeWithTag("power_restart").assertDoesNotExist()
        rule.onNodeWithTag("power_shutdown").assertExists()
        set(PowerUiState(menuOpen = true), ConnectionState.Connected("Older PC", "s"))
        rule.onNodeWithTag("btn_power").assertDoesNotExist()
        rule.onNodeWithTag("power_menu").assertDoesNotExist()
    }

    @Test
    fun aLockedPcGetsNoInput() {
        show()
        set(PowerUiState(stage = PowerStage.LOCKED))
        rule.onNodeWithTag("touchpad_surface").performTouchInput { swipe(topLeft, bottomRight); click(center) }
        for (tag in listOf("btn_back", "btn_scroll_up", "btn_mute", "btn_keyboard")) rule.onNodeWithTag(tag).assertIsNotEnabled()
        for (tag in listOf("btn_power", "btn_displays", "quick_playback", "double_click")) rule.onNodeWithTag(tag).assertDoesNotExist()
        rule.onNodeWithTag("connection_status_badge").assertContentDescriptionEquals("Locked, DESKTOP-EJ70I1V")
        // F-05: Locked PC stays connected; no futile Reconnect button, calm status + Switch PC shown.
        rule.onNodeWithTag("power_reconnect").assertDoesNotExist()
        rule.onNodeWithTag("power_locked_status").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("power_switch_pc").performScrollTo().assertIsDisplayed()
        assertTrue(sent.isEmpty())
        set(PowerUiState())
        rule.onNodeWithTag("btn_keyboard").assertIsEnabled()
        rule.onNodeWithTag("btn_power").assertExists()
    }
}
