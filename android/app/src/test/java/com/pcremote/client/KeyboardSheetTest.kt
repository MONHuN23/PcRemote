package com.pcremote.client

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.keyboard.LIVE_SENTINEL
import com.pcremote.client.ui.keyboard.diffLiveInput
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
class KeyboardSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun diffLiveInput_handlesSentinelAppendNewlineBackspaceAndFallback() {
        // Recomposition no-op on sentinel
        assertEquals(emptyList<Any>(), diffLiveInput(LIVE_SENTINEL, LIVE_SENTINEL))

        // Sentinel deleted -> backspace
        assertEquals(listOf(KeyMessage("backspace")), diffLiveInput(LIVE_SENTINEL, ""))

        // Single char appended after sentinel
        assertEquals(listOf(TextMessage("a")), diffLiveInput(LIVE_SENTINEL, "${LIVE_SENTINEL}a"))

        // Newlines inside appended text split into Enter keys
        assertEquals(
            listOf(TextMessage("hi"), KeyMessage("enter"), TextMessage("pc")),
            diffLiveInput(LIVE_SENTINEL, "${LIVE_SENTINEL}hi\npc"),
        )

        // Fallback when IME removes or shifts sentinel while inserting text
        assertEquals(listOf(TextMessage("z")), diffLiveInput(LIVE_SENTINEL, "z"))
        assertEquals(listOf(TextMessage("a")), diffLiveInput(LIVE_SENTINEL, "a$LIVE_SENTINEL"))
    }

    @Test
    fun smartInput_sendsTextAndOptionalEnter_andChunksOver1024Chars() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(
                    hapticsEnabled = false,
                    onSendMessage = transport::send,
                    onClose = {},
                )
            }
        }

        // Default Send + Enter enabled
        composeRule.onNodeWithTag("keyboard_smart_input").performTextReplacement("sci-fi movies")
        composeRule.onNodeWithTag("keyboard_send_button").performClick()

        assertEquals(
            listOf(TextMessage("sci-fi movies"), KeyMessage("enter")),
            transport.getSentMessages(),
        )

        // Disable Send + Enter and send > 1024 chars -> chunked into 1024 + 476 without trailing Enter
        transport.clearSentMessages()
        composeRule.onNodeWithTag("keyboard_send_enter_toggle").performClick()
        val longText = "x".repeat(1500)
        composeRule.onNodeWithTag("keyboard_smart_input").performTextReplacement(longText)
        composeRule.onNodeWithTag("keyboard_send_button").performClick()

        assertEquals(
            listOf(TextMessage("x".repeat(1024)), TextMessage("x".repeat(476))),
            transport.getSentMessages(),
        )
    }

    @Test
    fun liveModeAndShortcutPills_dispatchExpectedKeysAndBackspaceAutoRepeat() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)
        var closeCalls = 0

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(
                    hapticsEnabled = false,
                    onSendMessage = transport::send,
                    onClose = { closeCalls += 1 },
                )
            }
        }

        // Switch to Live mode and type a character
        composeRule.onNodeWithTag("keyboard_mode_toggle").performClick()
        composeRule.onNodeWithTag("keyboard_live_input").performTextInput("k")
        assertTrue(transport.getSentMessages().contains(TextMessage("k")))

        // Verify all shortcut pills
        transport.clearSentMessages()
        val expectedPills = listOf(
            "key_escape" to KeyMessage("escape"),
            "key_tab" to KeyMessage("tab"),
            "key_backspace" to KeyMessage("backspace"),
            "key_enter" to KeyMessage("enter"),
            "key_left" to KeyMessage("left"),
            "key_up" to KeyMessage("up"),
            "key_down" to KeyMessage("down"),
            "key_right" to KeyMessage("right"),
            "key_space" to KeyMessage("space"),
            "key_f" to KeyMessage("f"),
            "key_ctrl_l" to KeyMessage("l", listOf(KeyModifier.CTRL)),
            "key_ctrl_t" to KeyMessage("t", listOf(KeyModifier.CTRL)),
            "key_ctrl_w" to KeyMessage("w", listOf(KeyModifier.CTRL)),
        )
        for ((tag, _) in expectedPills) {
            composeRule.onNodeWithTag(tag).performScrollTo().performClick()
        }
        assertEquals(expectedPills.map { it.second }, transport.getSentMessages())

        // Verify Backspace hold-repeat
        transport.clearSentMessages()
        composeRule.onNodeWithTag("key_backspace").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("key_backspace").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(500L)
        val backspaceCount = transport.getSentMessages().count { it == KeyMessage("backspace") }
        assertTrue("Expected repeated backspace on hold, got $backspaceCount", backspaceCount >= 3)
        composeRule.onNodeWithTag("key_backspace").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(100L)
        val countAtRelease = transport.getSentMessages().size
        composeRule.mainClock.advanceTimeBy(300L)
        assertEquals(countAtRelease, transport.getSentMessages().size)

        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithTag("btn_close_keyboard").performClick()
        assertEquals(1, closeCalls)
    }
}
