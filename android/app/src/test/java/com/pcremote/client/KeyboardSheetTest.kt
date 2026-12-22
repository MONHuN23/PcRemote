package com.pcremote.client

import com.pcremote.client.data.KeyboardShortcut
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithText
import com.pcremote.client.protocol.ClientMessage
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertTextContains
import com.pcremote.client.ui.keyboard.EscapeIcon
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.keyboard.LIVE_SENTINEL
import com.pcremote.client.ui.keyboard.UndoKeyIcon
import com.pcremote.client.ui.keyboard.diffLiveInput
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
                    shortcuts = listOf(KeyboardShortcut.BACKSPACE, KeyboardShortcut.LEFT),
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
            "key_paste" to KeyMessage("v", listOf(KeyModifier.CTRL)),
            "key_cut" to KeyMessage("x", listOf(KeyModifier.CTRL)),
            "key_undo" to KeyMessage("z", listOf(KeyModifier.CTRL)),
            "key_copy" to KeyMessage("c", listOf(KeyModifier.CTRL)),
            "key_select_all" to KeyMessage("a", listOf(KeyModifier.CTRL)),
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
        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithTag("pc_edit_panel").assertExists()
        for ((tag, _) in expectedPills) {
            if (tag in listOf("key_left", "key_backspace")) {
                composeRule.onNodeWithTag(tag).performClick()
            } else {
                composeRule.onNodeWithTag(tag.replace("key_", "menu_")).performScrollTo().performClick()
            }
        }
        composeRule.onNodeWithTag("btn_close_pc_edit").performClick()
        composeRule.onNodeWithTag("pc_edit_panel").assertDoesNotExist()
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

    @Test
    fun sendEnterToggle_showsItsStateAndControlsTrailingEnter() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(hapticsEnabled = false, onSendMessage = transport::send, onClose = {})
            }
        }

        // On by default and visibly selected
        composeRule.onNodeWithText("Auto Enter").assertIsDisplayed()
        composeRule.onNodeWithTag("keyboard_send_enter_toggle").assertIsSelected()
        composeRule.onNodeWithTag("keyboard_mode_hint").assertTextContains("Send text and press Enter on PC")

        // Empty field + Send presses just Enter while the toggle is on
        composeRule.onNodeWithTag("keyboard_send_button").performClick()
        assertEquals(listOf(KeyMessage("enter")), transport.getSentMessages())

        // Switch off: visibly not selected, Send types the text only
        transport.clearSentMessages()
        composeRule.onNodeWithTag("keyboard_send_enter_toggle").performClick()
        composeRule.onNodeWithTag("keyboard_send_enter_toggle").assertIsNotSelected()
        composeRule.onNodeWithTag("keyboard_mode_hint").assertTextContains("Send text without Enter")
        composeRule.onNodeWithTag("keyboard_smart_input").performTextReplacement("hello")
        composeRule.onNodeWithTag("keyboard_send_button").performClick()
        assertEquals(listOf(TextMessage("hello")), transport.getSentMessages())
    }

    @Test
    fun heldKeys_repeatUntilReleased_evenIfFingerWandersOutsideThePill() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(hapticsEnabled = false, onSendMessage = transport::send, onClose = {})
            }
        }

        // Arrow keys repeat too; the finger may drift a little (less than 3 touch slops)
        // even out of the 38dp pill without cancelling the repeat.
        composeRule.onNodeWithTag("key_left").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("key_left").performTouchInput {
            down(center)
            moveBy(Offset(0f, -viewConfiguration.touchSlop * 2f))
        }
        composeRule.mainClock.advanceTimeBy(600L)
        val leftCount = transport.getSentMessages().count { it == KeyMessage("left") }
        assertTrue("Expected repeated left arrow on hold, got $leftCount", leftCount >= 4)
        composeRule.onNodeWithTag("key_left").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(50L)
        val atRelease = transport.getSentMessages().size
        composeRule.mainClock.advanceTimeBy(400L)
        assertEquals(atRelease, transport.getSentMessages().size)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun heldKey_stopsRepeatingWhenFingerDragsAway() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(false, transport::send, {}, shortcuts = listOf(KeyboardShortcut.BACKSPACE))
            }
        }

        // A real drag away (e.g. scrolling the strip) stops the repeat
        composeRule.onNodeWithTag("key_backspace").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("key_backspace").performTouchInput {
            down(center)
            moveBy(Offset(viewConfiguration.touchSlop * 6f, 0f))
        }
        composeRule.mainClock.advanceTimeBy(50L)
        val afterDrag = transport.getSentMessages().size
        assertEquals(0, afterDrag)
        composeRule.mainClock.advanceTimeBy(600L)
        assertEquals(afterDrag, transport.getSentMessages().size)
        composeRule.onNodeWithTag("key_backspace").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun pinnedEditKeysLeaveDraftAloneAndSelectAllClearsLiveEstimate() {
        val sent = mutableListOf<ClientMessage>()
        composeRule.setContent {
            KeyboardSheet(false, { sent.add(it) }, {},
                shortcuts = listOf(KeyboardShortcut.COPY, KeyboardShortcut.SELECT_ALL))
        }
        val smart = composeRule.onNodeWithTag("keyboard_smart_input")
        smart.performTextReplacement("keep this")
        composeRule.onNodeWithTag("key_copy").performClick()
        composeRule.onNodeWithTag("keyboard_mode_toggle").performClick()
        val live = composeRule.onNodeWithTag("keyboard_live_input")
        live.performTextInput("é😀")
        live.performClick()
        composeRule.onNodeWithTag("key_select_all").performClick()
        assertEquals("", live.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        composeRule.onNodeWithTag("keyboard_smart").performClick()
        smart.assertTextEquals("keep this")
        assertEquals(listOf(KeyboardShortcut.COPY.message, TextMessage("é😀"), KeyboardShortcut.SELECT_ALL.message), sent)
    }

    @Test
    fun smartFailureRetainsOnlyUnsentTextAndCanRetryEnterAlone() {
        var accepts = 0
        val sent = mutableListOf<ClientMessage>()
        composeRule.setContent {
            KeyboardSheet(false, { accepts-- > 0 && sent.add(it) }, {})
        }
        val text = "a".repeat(1024) + "tail"
        val field = composeRule.onNodeWithTag("keyboard_smart_input")
        val button = composeRule.onNodeWithTag("keyboard_send_button")
        field.performTextReplacement(text)
        button.performClick()
        field.assertTextEquals(text)
        accepts = 1
        button.performClick()
        field.assertTextEquals("tail")
        accepts = 1
        button.performClick()
        assertEquals("", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        accepts = 1
        button.performClick()
        assertEquals(listOf(TextMessage("a".repeat(1024)), TextMessage("tail"), KeyMessage("enter")), sent)
    }

    @Test
    fun pinnedEditActionsPreserveDraftAndNeverTransfer() {
        val sent = mutableListOf<ClientMessage>()
        composeRule.setContent {
            KeyboardSheet(false, { sent.add(it) }, {}, onTransfer = { error("unexpected transfer") })
        }
        val field = composeRule.onNodeWithTag("keyboard_smart_input")
        field.performTextReplacement("draft")
        composeRule.onNodeWithTag("pc_edit").performClick()
        for (action in listOf("Copy", "Paste", "Cut", "Undo")) {
            composeRule.onNodeWithText("Phone to PC").performScrollTo().assertIsNotEnabled()
            composeRule.onNodeWithText("PC to phone").performScrollTo().assertIsNotEnabled()
            composeRule.onNodeWithTag("menu_${action.lowercase()}").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("btn_close_pc_edit").performClick()
        field.assertTextEquals("draft")
        assertEquals(listOf("c", "v", "x", "z").map { KeyMessage(it, listOf(KeyModifier.CTRL)) }, sent)
    }

    @Test
    fun livePreviewClearsOnChangeAndHide() {
        val session = mutableStateOf("A")
        composeRule.setContent {
            KeyboardSheet(false, { true }, {}, sessionId = session.value)
        }
        composeRule.onNodeWithTag("keyboard_mode_toggle").performClick()
        val field = composeRule.onNodeWithTag("keyboard_live_input")
        field.performTextInput("a")
        field.performTextInput("a")
        fun preview() = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("aa", preview())
        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithTag("menu_backspace").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_close_pc_edit").performClick()
        assertEquals("a", preview())
        session.value = "B"
        assertEquals("", preview())
        composeRule.onNodeWithTag("hide_preview").performClick()
        field.performClick().performTextInput("z")
        assertEquals("", preview())

    }

    @Test
    fun compactWidthAndLargeTextKeepPrimaryButtonsReachable() {
        val width = mutableStateOf(320)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                Box(Modifier.width(width.value.dp)) {
                    KeyboardSheet(false, { true }, {})
                }
            }
        }
        for (size in listOf(320, 360)) {
            width.value = size
            for (tag in listOf("pc_edit", "key_left", "key_right", "btn_close_keyboard", "keyboard_send_button")) {
                composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHasClickAction()
                    .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            }
        }
    }

    @Test
    fun transferMenuOnlyInvokesChosenDirectionAndShowsConfirmation() {
        val transfers = mutableListOf<Boolean>()
        val feedback = mutableStateOf<String?>(null)
        composeRule.setContent {
            KeyboardSheet(
                false, { error("transfer must never type") }, {},
                clipboardAvailable = true,
                transferFeedback = feedback.value,
                onTransfer = { transfers.add(it) },
            )
        }
        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithText("Phone to PC").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_edit_panel").assertDoesNotExist()
        assertEquals(listOf(true), transfers)
        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithText("PC to phone").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pc_edit_panel").assertDoesNotExist()
        assertEquals(listOf(true, false), transfers)
        feedback.value = "Copied to phone clipboard"
        composeRule.onNodeWithText("Copied to phone clipboard").assertIsDisplayed()
    }

    @Test
    fun shortLandscapeViewportCanScrollToEachPrimaryAction() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                Box(Modifier.width(320.dp).height(160.dp)) {
                    KeyboardSheet(false, { true }, {})
                }
            }
        }
        composeRule.onNodeWithTag("btn_close_keyboard").assertIsDisplayed()
        composeRule.onNodeWithTag("keyboard_send_enter_toggle").assertIsDisplayed()
        for (tag in listOf("keyboard_send_button", "pc_edit")) {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("btn_close_keyboard").assertIsDisplayed()
            composeRule.onNodeWithTag("keyboard_send_enter_toggle").assertIsDisplayed()
        }
    }

    @Test
    fun heldKeyCannotCrossSessionBoundary() {
        val session = mutableStateOf("A")
        val sent = mutableListOf<String>()
        composeRule.setContent {
            val owner = session.value
            KeyboardSheet(false, { sent.add(owner) }, {}, sessionId = owner, shortcuts = listOf(KeyboardShortcut.BACKSPACE))
        }
        val key = composeRule.onNodeWithTag("key_backspace").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        key.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(410)
        assertTrue(sent.isNotEmpty())
        composeRule.runOnIdle { session.value = "B" }
        composeRule.mainClock.advanceTimeBy(600)
        key.performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue(sent.all { it == "A" })
    }

    @Test
    fun touchFiresOnlyOnCleanUpAndFailureStopsHold() {
        val attempts = mutableListOf<ClientMessage>()
        composeRule.setContent {
            KeyboardSheet(false, {
                attempts.add(it)
                false
            }, {}, shortcuts = listOf(KeyboardShortcut.BACKSPACE))
        }
        val back = composeRule.onNodeWithTag("key_backspace").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        back.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(150)
        assertTrue(attempts.isEmpty())
        back.performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(150)
        assertEquals(listOf(KeyMessage("backspace")), attempts)
        back.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(700)
        back.performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals(List(2) { KeyMessage("backspace") }, attempts)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun pcEditPanel_usesDedicatedEscapeIconDistinctTransferTilesBoundedScrollAndBackDismiss() {
        assertNotEquals(EscapeIcon, UndoKeyIcon)
        assertNotEquals(EscapeIcon.name, UndoKeyIcon.name)

        var keyboardClosed = 0
        var backDispatcher: OnBackPressedDispatcher? = null
        composeRule.setContent {
            PcRemoteTheme {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                Box(Modifier.width(320.dp).height(340.dp)) {
                    KeyboardSheet(
                        hapticsEnabled = false,
                        onSendMessage = { true },
                        onClose = { keyboardClosed += 1 },
                        clipboardAvailable = true,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithTag("pc_edit_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("pc_edit").assertIsSelected()
        composeRule.onNodeWithTag("btn_close_pc_edit").assertIsDisplayed()
        composeRule.onNodeWithText("EDIT ACTIONS").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("CLIPBOARD TRANSFER").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            "Replaces the destination clipboard once. Unencrypted transfer — avoid sensitive text.",
        ).performScrollTo().assertIsDisplayed()
        for (tag in listOf("transfer_phone_to_pc", "transfer_pc_to_phone")) {
            val config = composeRule.onNodeWithTag(tag).performScrollTo().fetchSemanticsNode().config
            assertFalse("Transfer tile $tag must not be toggle-selected", config.contains(SemanticsProperties.Selected))
        }
        composeRule.onNodeWithText("NAVIGATION & KEYS").performScrollTo().assertIsDisplayed()
        for (tag in listOf("menu_up", "menu_left", "menu_down", "menu_right", "menu_escape", "menu_tab", "menu_backspace", "menu_enter")) {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }

        // Back closes PcEditPanel and returns to the keyboard panel instead of closing the sheet
        composeRule.runOnIdle { requireNotNull(backDispatcher).onBackPressed() }
        composeRule.onNodeWithTag("pc_edit_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("keyboard_sheet").assertIsDisplayed()
        assertEquals(0, keyboardClosed)
    }

    @Test
    fun pcEditPanel_arrowKeyHoldRepeatsAndStopsOnRelease() {
        val transport = LoopbackMockTransport()
        transport.connect("127.0.0.1", 9876, null)

        composeRule.setContent {
            PcRemoteTheme {
                KeyboardSheet(hapticsEnabled = false, onSendMessage = transport::send, onClose = {})
            }
        }

        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithTag("menu_left").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("menu_left").performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(600L)
        val leftCount = transport.getSentMessages().count { it == KeyMessage("left") }
        assertTrue("Expected repeated left arrow inside PcEditPanel, got $leftCount", leftCount >= 4)
        composeRule.onNodeWithTag("menu_left").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(50L)
        val atRelease = transport.getSentMessages().size
        composeRule.mainClock.advanceTimeBy(400L)
        assertEquals(atRelease, transport.getSentMessages().size)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun pcEditPanel_preservesKeyboardControlsAtImeOpenHeight376dp() {
        val sent = mutableListOf<ClientMessage>()
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.width(390.dp).height(376.dp)) {
                    KeyboardSheet(
                        hapticsEnabled = false,
                        onSendMessage = { sent.add(it); true },
                        onClose = {},
                        clipboardAvailable = true,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("pc_edit").performClick()
        composeRule.onNodeWithTag("pc_edit_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_enter").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_close_keyboard").assertIsDisplayed()
        composeRule.onNodeWithTag("keyboard_smart_input").assertIsDisplayed().performTextInput("hi")
        composeRule.onNodeWithTag("keyboard_send_button").assertIsDisplayed().performClick()
        assertEquals(listOf(TextMessage("hi"), KeyMessage("enter")), sent)
    }

    @Test
    fun pcEditPanel_preservesKeyboardControlsAtShortLandscapeHeight160dp() {
        val sent = mutableListOf<ClientMessage>()
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.width(320.dp).height(160.dp)) {
                    KeyboardSheet(
                        hapticsEnabled = false,
                        onSendMessage = { sent.add(it); true },
                        onClose = {},
                        clipboardAvailable = true,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("pc_edit").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_close_keyboard").assertIsDisplayed()
        composeRule.onNodeWithTag("keyboard_smart_input").performScrollTo().assertIsDisplayed().performTextInput("ok")
        composeRule.onNodeWithTag("keyboard_send_button").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf(TextMessage("ok"), KeyMessage("enter")), sent)
    }
}
