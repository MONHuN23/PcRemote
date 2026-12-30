package com.pcremote.client

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.controls.ControlsPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** M8.4 in the real activity: one Controls panel, the same touchpad. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class ControlsTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val link = LoopbackMockTransport(mockHostname = "DESKTOP-EJ70I1V", mockPower = PowerAction.entries)
    private val screen = DisplayInfo("a", "Main display", 0, 0, 3840, 2160, 1.75, 60.0, primary = true)
    private val desk = DisplaysMessage(true, listOf(screen, screen.copy(id = "b", name = "TV", primary = false, x = 3840)))
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var vm: RemoteViewModel
    private val state get() = vm.uiState.value
    private var releases = 0

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        // First to ask for it, so the activity gets this one instead of a real connection.
        vm = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        receive(desk)
        link.clearSentMessages()
    }

    @After
    fun end() {
        controller.pause().stop().destroy()
    }

    private fun receive(message: ServerMessage) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        link.simulateServerMessage(message)
        rule.waitForIdle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnIdle { controller.get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot(name) }

    private fun target(tag: String) = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    private fun walkThrough(size: String) {
        rule.onNodeWithTag("btn_controls").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        tap("btn_controls")
        for (tag in listOf("controls_displays", "controls_windows", "controls_power", "controls_settings",
            "controls_close")) {
            if (tag == "controls_close") rule.onNodeWithTag(tag).assertIsDisplayed() else target(tag)
        }
        rule.onNodeWithTag("controls_offline").assertDoesNotExist()
        rule.onNodeWithTag("controls_back").assertDoesNotExist()
        rule.onNodeWithTag("btn_controls").assertIsSelected()
        rule.onNodeWithTag("btn_keyboard").assertDoesNotExist() // the panel takes the dock's place
        rule.onNodeWithTag("controls_displays").performScrollTo()
        shoot("controls$size")
        rule.onNodeWithTag("controls_windows").performScrollTo().performClick()
        for (tag in listOf("controls_previous_app", "controls_move_window_left", "controls_move_window_right")) target(tag)
        shoot("controls-windows$size")
        tap("controls_back")
        rule.onNodeWithTag("controls_power").performScrollTo().performClick()
        for (action in PowerAction.entries) {
            rule.onNodeWithTag("power_${action.name.lowercase()}").performScrollTo().assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }
        rule.onNodeWithTag("power_lock").performScrollTo()
        shoot("controls-power$size")
        tap("controls_close")
        rule.onNodeWithTag("controls_sheet").assertDoesNotExist()
        rule.onNodeWithTag("btn_keyboard").assertIsDisplayed()
        assertTrue(link.getSentMessages().none { it is KeyMessage || it is PowerMessage })
    }

    @Test fun usual() = walkThrough("")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun tinyPhone() = walkThrough("-tiny")

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f)
    fun largerText() = walkThrough("-large")

    @Test @Config(qualifiers = "w360dp-h780dp-xhdpi", fontScale = 2f)
    fun largestText() = walkThrough("-largest")

    @Test @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun onItsSide() = walkThrough("-side")

    @Test
    fun displaysAndSettingsOpenFromItAndGoBackToIt() {
        tap("btn_controls")
        tap("controls_displays")
        rule.onNodeWithTag("display_sheet").assertIsDisplayed()
        rule.onNodeWithTag("controls_sheet").assertDoesNotExist()
        shoot("controls-displays")
        tap("display_back")
        rule.onNodeWithTag("controls_sheet").assertIsDisplayed()
        rule.onNodeWithTag("display_sheet").assertDoesNotExist()
        tap("controls_displays")
        back()
        rule.onNodeWithTag("controls_sheet").assertIsDisplayed()

        tap("controls_settings")
        rule.onNodeWithTag("settings_sheet").assertIsDisplayed()
        tap("settings_back")
        rule.onNodeWithTag("settings_sheet").assertDoesNotExist()
        rule.onNodeWithTag("controls_sheet").assertIsDisplayed()

        // Close leaves both, and Displays from the header has no way "back" to here.
        tap("controls_settings")
        tap("close_settings")
        rule.onNodeWithTag("controls_sheet").assertDoesNotExist()
        tap("btn_displays")
        rule.onNodeWithTag("display_back").assertDoesNotExist()
        back()
        rule.onNodeWithTag("display_sheet").assertDoesNotExist()
        rule.onNodeWithTag("controls_sheet").assertDoesNotExist()
    }

    @Test
    fun backLeavesOnePageAtATime() {
        tap("btn_controls")
        tap("controls_windows")
        back()
        assertEquals(ControlsPage.HOME, state.controlsPage)
        assertTrue(state.isControlsSheetOpen)
        back()
        assertFalse(state.isControlsSheetOpen)
    }

    @Test
    fun windowMovesSendOneShortcutEach() {
        vm.resetPad.let { real -> vm.resetPad = { releases++; real?.invoke(it) } }
        tap("btn_controls")
        assertTrue("the pad lets go once a panel opens", releases > 0)
        tap("controls_windows")
        tap("controls_previous_app")
        tap("controls_move_window_right")
        assertEquals(listOf(KeyMessage("tab", listOf(KeyModifier.ALT)),
            KeyMessage("right", listOf(KeyModifier.WIN, KeyModifier.SHIFT))),
            link.getSentMessages().filterIsInstance<KeyMessage>())
    }

    @Test
    fun oneScreenHasNowhereToMoveAWindow() {
        receive(DisplaysMessage(true, listOf(screen)))
        tap("btn_controls")
        rule.onNodeWithTag("controls_displays").assertIsDisplayed() // still the way to turn screens on
        tap("controls_windows")
        rule.onNodeWithTag("controls_previous_app").assertIsEnabled()
        rule.onNodeWithTag("controls_move_window_left").assertIsNotEnabled()
        rule.onNodeWithTag("controls_move_window_right").assertIsNotEnabled()
    }

    @Test
    fun powerAsksBeforeRestartAndLockClosesThePanel() {
        tap("btn_controls")
        tap("controls_power")
        tap("power_restart")
        rule.onNodeWithTag("power_dialog").assertIsDisplayed()
        tap("power_cancel")
        assertEquals(ControlsPage.POWER, state.controlsPage)
        assertTrue(state.isControlsSheetOpen)
        assertTrue(link.getSentMessages().none { it is PowerMessage })
        tap("power_lock")
        assertEquals(listOf(PowerMessage(PowerAction.LOCK)), link.getSentMessages().filterIsInstance<PowerMessage>())
        assertFalse(state.isControlsSheetOpen)
    }

    @Test
    fun thePowerButtonAndTheOtherPanelsReplaceIt() {
        tap("btn_controls")
        tap("btn_power")
        assertFalse(state.isControlsSheetOpen)
        assertTrue(state.power.menuOpen)
        back()
        tap("btn_controls")
        tap("btn_media")
        assertFalse(state.isControlsSheetOpen)
        tap("btn_controls")
        assertTrue(state.isControlsSheetOpen)
        assertFalse(state.isMediaSheetOpen)
        tap("btn_controls")
        assertFalse(state.isControlsSheetOpen)
    }

    @Test
    fun theKeyboardDoesNotPopUpOverIt() {
        tap("btn_controls")
        receive(FocusMessage(true))
        assertFalse(state.isKeyboardSheetOpen)
        assertTrue(state.isControlsSheetOpen)
    }

    @Test
    fun aDisplayTrialTakesOverAndItCannotBeCovered() {
        tap("btn_controls")
        vm.clockMs = { 0L }
        receive(DisplayChangePendingMessage(15, remainingMs = 15_000))
        receive(desk.copy(result = "pending"))
        rule.onNodeWithTag("display_trial").assertIsDisplayed()
        assertFalse(state.isControlsSheetOpen)
        rule.runOnIdle { vm.toggleControls() }
        assertFalse(state.isControlsSheetOpen)
    }

    @Test
    fun rotationKeepsThePage() {
        tap("btn_controls")
        tap("controls_windows")
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("controls_previous_app").assertIsDisplayed()
        assertNull(link.getSentMessages().firstOrNull { it is KeyMessage })
    }

    @Test
    fun offlineItKeepsSettingsAndSaysSo() {
        tap("btn_controls")
        rule.runOnIdle { link.simulateNetworkDrop() }
        rule.waitForIdle()
        rule.onNodeWithTag("controls_offline").assertIsDisplayed()
        rule.onNodeWithTag("controls_connect").assertIsDisplayed()
        rule.onNodeWithTag("controls_settings").assertIsDisplayed()
        for (tag in listOf("controls_displays", "controls_windows", "controls_power")) {
            rule.onNodeWithTag(tag).assertDoesNotExist()
        }
        shoot("controls-offline")
    }

    @Test
    fun theLastQuickButtonCanOnlyOpenIt() {
        rule.runOnIdle { vm.setLastButton(LastButton.CONTROLS) }
        rule.waitForIdle()
        rule.onNodeWithTag("quick_controls").assertIsDisplayed().assertContentDescriptionEquals("Controls")
        shoot("controls-last-button")
        tap("quick_controls")
        assertTrue(state.isControlsSheetOpen)
        assertTrue(link.getSentMessages().none { it is ClickMessage || it is KeyMessage || it is PowerMessage })
        rule.onNodeWithTag("controls_settings").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("btn_quick_buttons").performScrollTo().assertTextContains("Controls").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("last_button_controls").performScrollTo().assertIsSelected()
        shoot("controls-settings-choice")
    }
}
