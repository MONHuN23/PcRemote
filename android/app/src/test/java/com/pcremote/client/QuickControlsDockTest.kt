package com.pcremote.client

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaMessage
import com.pcremote.client.protocol.ScrollMessage
import com.pcremote.client.ui.controls.QuickControlsDock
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
class QuickControlsDockTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allQuickControlButtons_dispatchExpectedWireMessagesAndToggleKeyboard() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)
        var keyboardToggles = 0

        composeRule.setContent {
            PcRemoteTheme {
                QuickControlsDock(
                    hapticsEnabled = false,
                    isKeyboardOpen = false,
                    onSendMessage = transport::send,
                    onToggleKeyboard = { keyboardToggles += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("btn_back").performClick()
        composeRule.onNodeWithTag("btn_forward").performClick()
        composeRule.onNodeWithTag("btn_mute").performClick()
        composeRule.onNodeWithTag("btn_scroll_up").performClick()
        composeRule.onNodeWithTag("btn_scroll_down").performClick()
        composeRule.onNodeWithTag("btn_vol_down").performClick()
        composeRule.onNodeWithTag("btn_vol_up").performClick()
        composeRule.onNodeWithTag("btn_keyboard").performClick()

        assertEquals(1, keyboardToggles)
        assertEquals(
            listOf(
                KeyMessage("browser_back"),
                KeyMessage("browser_forward"),
                MediaMessage(MediaAction.VOLUME_MUTE),
                ScrollMessage(dx = 0f, dy = 1.0f),
                ScrollMessage(dx = 0f, dy = -1.0f),
                MediaMessage(MediaAction.VOLUME_DOWN),
                MediaMessage(MediaAction.VOLUME_UP),
            ),
            transport.getSentMessages(),
        )
    }

    @Test
    fun holdRepeat_onVolUpAndScrollDown_repeatsAfter300msAndStopsOnRelease() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                QuickControlsDock(
                    hapticsEnabled = false,
                    isKeyboardOpen = false,
                    onSendMessage = transport::send,
                    onToggleKeyboard = {},
                )
            }
        }

        composeRule.mainClock.autoAdvance = false

        // Press and hold Vol +
        composeRule.onNodeWithTag("btn_vol_up").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(50L)
        assertEquals(1, transport.getSentMessages().size)

        // Advance past 300ms initial delay + 2 * 80ms repeat intervals (total 500ms)
        composeRule.mainClock.advanceTimeBy(450L)
        val volCountAfterHold = transport.getSentMessages().count { it == MediaMessage(MediaAction.VOLUME_UP) }
        assertTrue("Expected repeated VOLUME_UP messages, got $volCountAfterHold", volCountAfterHold >= 3)

        // Release and verify no further repeats
        composeRule.onNodeWithTag("btn_vol_up").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(100L)
        val countAtRelease = transport.getSentMessages().size
        composeRule.mainClock.advanceTimeBy(400L)
        assertEquals(countAtRelease, transport.getSentMessages().size)

        // Press and hold Scroll Down
        transport.clearSentMessages()
        composeRule.onNodeWithTag("btn_scroll_down").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(500L)
        val scrollCount = transport.getSentMessages().count { it == ScrollMessage(dx = 0f, dy = -1.0f) }
        assertTrue("Expected repeated Scroll DOWN messages, got $scrollCount", scrollCount >= 3)

        composeRule.onNodeWithTag("btn_scroll_down").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(100L)
        val scrollAtRelease = transport.getSentMessages().size
        composeRule.mainClock.advanceTimeBy(400L)
        assertEquals(scrollAtRelease, transport.getSentMessages().size)
    }

    @Test
    fun keyboardHint_showsDotOnlyWhileKeyboardIsClosed() {
        var hint by mutableStateOf(false)
        var open by mutableStateOf(false)

        composeRule.setContent {
            PcRemoteTheme {
                QuickControlsDock(
                    hapticsEnabled = false,
                    isKeyboardOpen = open,
                    onSendMessage = { true },
                    onToggleKeyboard = {},
                    keyboardHint = hint,
                )
            }
        }

        // The dot sits inside the clickable button, whose semantics merge its children.
        composeRule.onNodeWithTag("keyboard_hint_badge", useUnmergedTree = true).assertDoesNotExist()
        hint = true
        composeRule.onNodeWithTag("keyboard_hint_badge", useUnmergedTree = true).assertExists()
        open = true
        composeRule.onNodeWithTag("keyboard_hint_badge", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun repeatStopsAfterRejectedFirstMessage() {
        var count = 0
        composeRule.setContent {
            PcRemoteTheme {
                QuickControlsDock(false, false, { count++; false }, {})
            }
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("btn_vol_up").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithTag("btn_vol_up").performTouchInput { up() }
        assertEquals(1, count)
    }

    @Test
    fun offlineLeavesOnlyLocalKeyboardEnabled() {
        var opened = false
        composeRule.setContent {
            PcRemoteTheme {
                QuickControlsDock(false, false, { error("Offline send") }, { opened = true },
                    connected = false, keyboardHint = true)
            }
        }
        for (tag in listOf("back", "forward", "scroll_up", "scroll_down", "vol_up", "vol_down", "mute")) {
            composeRule.onNodeWithTag("btn_$tag").assertIsNotEnabled()
        }
        composeRule.onNodeWithTag("keyboard_hint_badge", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("btn_keyboard").performClick()
        assertTrue(opened)
    }
}
