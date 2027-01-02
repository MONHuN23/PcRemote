package com.pcremote.client

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.DeskWindow
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import com.pcremote.client.ui.windows.DeskUiState
import com.pcremote.client.ui.windows.WindowsPanel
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

    private val moves = mutableListOf<Pair<String, String?>>()

    private fun windows(vararg displays: DisplayInfo, state: DeskUiState = DeskUiState()) = rule.setContent {
        PcRemoteTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                WindowsPanel(state, DisplayUiState(available = true, displays = displays.toList()), false, { keys.add(it) },
                    { to, from -> moves.add(to.id to from?.id) }, {})
            }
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
    fun anOlderPcStillGetsTheKeys() {
        windows(desk, tv)
        for (tag in listOf("previous_app", "show_desktop", "move_window_left", "move_window_right")) {
            rule.onNodeWithTag("controls_$tag").performScrollTo().performClick()
        }
        assertEquals(listOf<ClientMessage>(previous, KeyMessage("d", listOf(KeyModifier.WIN)), moveLeft, moveRight), keys)
        // It can't say which window that is.
        rule.onNodeWithTag("windows_front").assertDoesNotExist()
        rule.onNodeWithTag("windows_to_a-2").assertDoesNotExist()
        rule.onNodeWithTag("windows_recover").assertDoesNotExist()
    }

    @Test
    fun theWindowInFrontGoesToTheOtherDisplay() {
        windows(desk, tv, state = DeskUiState(true, DeskWindow("Brave", "a-1"), loaded = true))
        rule.onNodeWithTag("windows_front").assertTextContains("Brave").assertTextContains("1 · Desk")
        rule.onNodeWithTag("windows_to_a-1").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("windows_to_a-2").performScrollTo().assertIsEnabled().performClick()
        rule.onNodeWithTag("windows_recover").performScrollTo().performClick()
        assertEquals(listOf("a-2" to null, "a-1" to "a-2"), moves)
    }

    @Test
    fun theEmptyDesktopHasNothingToMove() {
        windows(desk, tv.copy(name = "HDTV-Scaler"), state = DeskUiState(true, null, loaded = true))
        rule.onNodeWithTag("windows_front").assertTextContains("Desktop")
        rule.onNodeWithTag("windows_to_a-2").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("windows_recover").assertDoesNotExist()
    }

    @Test
    fun oneScreenHasNowhereToMoveAWindowTo() {
        windows(desk, state = DeskUiState(true, DeskWindow("Brave", "a-1"), loaded = true))
        // F-09: Blind Move left/right are hidden when explicit display destinations are offered.
        rule.onNodeWithTag("controls_move_window_left").assertDoesNotExist()
        rule.onNodeWithTag("windows_to_a-1").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("controls_show_desktop").performScrollTo().assertIsEnabled()
    }

    @Test
    fun oneScreenKeepsExtendButNothingToDisconnect() {
        rule.setContent {
            PcRemoteTheme {
                DisplaySheet(DisplayUiState(available = true, displays = listOf(desk)), false, { true }, { _, _ -> true }, { _, _ -> }, {})
            }
        }
        rule.onNodeWithTag("display_extend_all").performScrollTo().assertIsEnabled()
        rule.onNodeWithTag("display_setup_hint").assertTextContains("Panel power is unchanged", substring = true)
        rule.onNodeWithTag("display_only").assertIsNotEnabled()
        rule.onNodeWithTag("display_disable").assertIsNotEnabled()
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
                    onOpenConnectionSheet = {}, onToggleControls = {}, onToggleKeyboard = {},
                    onSendMessage = { true },
                )
            }
        }
        rule.onNodeWithTag("btn_displays").assertContentDescriptionEquals("1 display")
    }
}
