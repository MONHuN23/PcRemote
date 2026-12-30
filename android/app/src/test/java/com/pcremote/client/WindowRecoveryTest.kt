package com.pcremote.client

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M8.1: bring a window back, and keep a way into Displays with one screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp")
class WindowRecoveryTest {
    @get:Rule val rule = createComposeRule()

    private val desk = DisplayInfo("a-1", "Desk", 0, 0, 2560, 1440, 1.0, 144.0, primary = true, cursor = true)
    private val tv = DisplayInfo("a-2", "TV", 2560, 0, 3840, 2160, 2.0, 60.0)
    private val previous = KeyMessage("tab", listOf(KeyModifier.ALT))
    private val moveLeft = KeyMessage("left", listOf(KeyModifier.WIN, KeyModifier.SHIFT))
    private val moveRight = KeyMessage("right", listOf(KeyModifier.WIN, KeyModifier.SHIFT))
    private val keys = mutableListOf<ClientMessage>()

    private fun sheet(vararg displays: DisplayInfo) = rule.setContent {
        PcRemoteTheme {
            DisplaySheet(DisplayUiState(available = true, displays = displays.toList()), false, { true },
                { _, _ -> true }, { _, _ -> }, {}, onKey = { keys.add(it) })
        }
    }

    @Test
    fun shortcutsAreSingleTapsAndTheDefaultsStay() {
        assertEquals(previous, KeyboardShortcut.PREVIOUS_APP.message)
        assertEquals(moveLeft, KeyboardShortcut.MOVE_WINDOW_LEFT.message)
        assertEquals(moveRight, KeyboardShortcut.MOVE_WINDOW_RIGHT.message)
        for (shortcut in listOf(KeyboardShortcut.PREVIOUS_APP, KeyboardShortcut.MOVE_WINDOW_LEFT,
            KeyboardShortcut.MOVE_WINDOW_RIGHT)) assertFalse(shortcut.repeatable)
        assertEquals(listOf("LEFT", "RIGHT", "COPY", "SELECT_ALL", "ESCAPE"),
            KeyboardShortcut.defaults.map { it.name })
    }

    @Test
    fun holdingAPinnedShortcutSendsItOnceOnLift() {
        rule.setContent {
            PcRemoteTheme {
                KeyboardSheet(false, { keys.add(it) }, {}, shortcuts = listOf(KeyboardShortcut.MOVE_WINDOW_LEFT))
            }
        }
        val pill = rule.onNodeWithTag("key_move_window_left")
        pill.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(emptyList<ClientMessage>(), keys)
        pill.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf<ClientMessage>(moveLeft), keys)
    }

    @Test
    fun pcEditOffersAllThree() {
        rule.setContent { PcRemoteTheme { KeyboardSheet(false, { keys.add(it) }, {}) } }
        rule.onNodeWithTag("pc_edit").performClick()
        for (tag in listOf("menu_previous_app", "menu_move_window_left", "menu_move_window_right")) {
            rule.onNodeWithTag(tag).performScrollTo().performClick()
        }
        assertEquals(listOf<ClientMessage>(previous, moveLeft, moveRight), keys)
    }

    @Test
    fun displaysCardMovesTheFrontWindow() {
        sheet(desk, tv)
        rule.onNodeWithTag("display_move_window_left").performScrollTo().performClick()
        rule.onNodeWithTag("display_move_window_right").performScrollTo().performClick()
        assertEquals(listOf<ClientMessage>(moveLeft, moveRight), keys)
        rule.onNodeWithText("Disconnect from desktop").assertExists()
        rule.onNodeWithTag("display_setup_hint").assertTextContains("not a screen's power", substring = true)
    }

    @Test
    fun oneScreenKeepsExtendAllButNothingToMoveOrDisconnect() {
        sheet(desk)
        rule.onNodeWithTag("display_extend_all").assertExists()
        rule.onNodeWithTag("display_setup_hint").assertExists()
        rule.onNodeWithTag("display_disable").assertDoesNotExist()
        rule.onNodeWithTag("display_move_window_left").assertDoesNotExist()
    }

    @Test
    fun headerStillLeadsToDisplaysWithOneScreen() {
        rule.setContent {
            PcRemoteTheme {
                TouchpadScreen(
                    uiState = UiState(
                        connectionState = ConnectionState.Connected("PC", "s1"),
                        displays = DisplayUiState(available = true, displays = listOf(desk)),
                    ),
                    onOpenConnectionSheet = {}, onOpenSettingsSheet = {}, onToggleKeyboard = {},
                    onSendMessage = { true },
                )
            }
        }
        rule.onNodeWithTag("btn_displays").assertContentDescriptionEquals("1 display")
    }
}
