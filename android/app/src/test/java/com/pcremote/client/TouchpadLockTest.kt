package com.pcremote.client

import androidx.compose.ui.test.assertIsEnabled

import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.MoveMessage
import com.pcremote.client.protocol.MouseAction
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MouseButtonMessage
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TouchpadLockTest {
    @get:Rule val rule = createComposeRule()

    @Test
    @Config(qualifiers = "w393dp-h852dp-xhdpi")
    fun motionOnlyRedrawsThePad() = checkMotion()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun motionOnSmallPad() = checkMotion()

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun browserDockAndOverlaySendOnlyGuardedActions() {
        val transport = LoopbackMockTransport()
        transport.connect("a", 9876, null)
        val ref = "0123456789abcdef"
        var state by mutableStateOf(UiState(connectionState = transport.connectionState.value, hapticsEnabled = false))
        var more = 0
        rule.setContent {
            PcRemoteTheme {
                TouchpadScreen(state, {}, {}, {}, transport::send, onBrowser = { more++ })
            }
        }
        val pad = rule.onNodeWithTag("touchpad_surface")
        val height = pad.fetchSemanticsNode().size.height
        rule.onNodeWithTag("browser_more").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(browserRef = ref) }
        rule.onNodeWithTag("browser_back").performClick()
        rule.onNodeWithTag("browser_more").performClick()
        assertEquals(1, more)
        assertEquals(height, pad.fetchSemanticsNode().size.height)
        rule.runOnIdle { state = state.copy(browser = state.browser.copy(placement = com.pcremote.client.data.BrowserPlacement.OVERLAY)) }
        rule.onNodeWithTag("browser_close_tab").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(listOf("back", "close_tab"), transport.getSentMessages().map {
            val msg = it as com.pcremote.client.protocol.BrowserActionMessage
            assertEquals(ref, msg.browserRef)
            msg.action
        })
        rule.runOnIdle { state = state.copy(browser = state.browser.copy(placement = com.pcremote.client.data.BrowserPlacement.PANEL)) }
        rule.onNodeWithTag("browser_more").performClick()
        assertEquals(2, more)
        rule.onNodeWithTag("btn_back").assertIsEnabled()
        rule.onNodeWithTag("browser_close_tab").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(browserRef = "") }
        rule.onNodeWithTag("browser_more").assertDoesNotExist()
    }

    private fun checkMotion() {
        val transport = LoopbackMockTransport()
        transport.connect("a", 9876, null)
        val state = UiState(connectionState = transport.connectionState.value, hapticsEnabled = false)
        val contacts = mutableListOf<Boolean>()
        rule.setContent {
            PcRemoteTheme {
                TouchpadScreen(state, {}, {}, {}, transport::send, onTouching = { contacts.add(it) })
            }
        }
        val pad = rule.onNodeWithTag("touchpad_surface")
        pad.performTouchInput {
            down(center)
            moveBy(Offset(-100f, 0f))
        }
        rule.waitForIdle()
        val recomposers = Recomposer.runningRecomposers.value
        check(recomposers.isNotEmpty())
        val before = recomposers.sumOf { it.changeCount }
        transport.clearSentMessages()
        repeat(30) {
            pad.performTouchInput { moveBy(Offset(4f, 0f), delayMillis = 16) }
            rule.waitForIdle()
        }
        val changes = recomposers.sumOf { it.changeCount } - before
        pad.performTouchInput { up() }
        rule.waitForIdle()
        val moves = transport.getSentMessages().filterIsInstance<MoveMessage>()
        println("Motion: ${moves.size} moves, $changes composition changes")
        assertEquals(30, moves.size)
        assertEquals(listOf(false, true, false), contacts)
        assertEquals(0L, changes)
    }

    @Test
    fun overlayReleasesLockAndSessionChangeCancelsPendingTap() {
        val transport = LoopbackMockTransport()
        transport.connect("a", 9876, null)
        var state by mutableStateOf(
            UiState(connectionState = transport.connectionState.value, dragLockEnabled = true, hapticsEnabled = false),
        )
        var reject = false
        var failedReleases = 0
        rule.setContent {
            PcRemoteTheme {
                val session = (state.connectionState as ConnectionState.Connected).sessionId
                androidx.compose.runtime.key(session) {
                    TouchpadScreen(
                        uiState = state,
                        uptimeMs = { rule.mainClock.currentTime },
                        onOpenConnectionSheet = {},
                        onToggleControls = {},
                        onToggleKeyboard = {},
                        onSendMessage = { !reject && transport.send(it, session) },
                        onReleaseFailure = { failedReleases++ },
                    )
                }
            }
        }
        val pad = rule.onNodeWithTag("touchpad_surface")
        val hint = rule.onNodeWithTag("touchpad_hint")
        rule.onNodeWithTag("double_click").performClick()
        pad.performTouchInput { doubleClick() }
        hint.assertTextEquals("Dragging · tap to drop")
        rule.onNodeWithTag("double_click").assertDoesNotExist()
        state = state.copy(isKeyboardSheetOpen = true)
        hint.assertDoesNotExist()
        rule.onNodeWithTag("touchpad_surface").assertExists()
        assertEquals(
            listOf(
                ClickMessage(MouseButton.LEFT, 2),
                MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN),
                MouseButtonMessage(MouseButton.LEFT, MouseAction.UP),
            ),
            transport.getSentMessages(),
        )

        transport.clearSentMessages()
        rule.mainClock.autoAdvance = false
        pad.performTouchInput { click() }
        assertEquals(emptyList<Any>(), transport.getSentMessages())
        transport.mockSessionId = "second"
        transport.connect("b", 9876, null)
        rule.runOnIdle { state = state.copy(connectionState = transport.connectionState.value) }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(600)
        assertEquals(0, transport.getSentMessages().size)
        rule.mainClock.autoAdvance = true
        reject = true
        pad.performTouchInput { doubleClick() }
        hint.assertDoesNotExist()
        rule.onNodeWithTag("touchpad_surface").assertExists()
        assertEquals(0, failedReleases)
        reject = false
        pad.performTouchInput { doubleClick() }
        hint.assertTextEquals("Dragging · tap to drop")
        reject = true
        pad.performTouchInput { click() }
        hint.assertDoesNotExist()
        rule.onNodeWithTag("touchpad_surface").assertExists()
        assertEquals(1, failedReleases)
    }
}
