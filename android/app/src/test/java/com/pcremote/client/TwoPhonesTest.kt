package com.pcremote.client

import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import com.pcremote.client.ui.OTHER_PHONE
import com.pcremote.client.ui.PhoneClipboard
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.connection.TAKEN_OVER
import com.pcremote.client.ui.connection.TWO_PHONES
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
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
import org.robolectric.shadows.ShadowDialog

/** M9.8 in the whole app: this phone shares the PC with another one that takes the turn, and gives it back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class TwoPhonesTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val pc = "LIVING-ROOM-PC"
    private val link = LoopbackMockTransport(mockClipboard = true, mockAuthRequired = true, mockHostname = pc, mockPower = PowerAction.entries,
        mockTimer = TimerAction.entries, mockApps = true, mockDisplaySetup = true, mockDesk = true, mockTurns = Turns())
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var model: RemoteViewModel

    private val main = DisplayInfo("main", "Philips 27E1N1800A", 0, 0, 3840, 2160, 1.75, 60.0, true, true, "Main", true, 100)
    private val tv = DisplayInfo("tv", "TCL 55C6K Google TV", 3840, 0, 3840, 2160, 3.0, 30.0, nickname = "TCL TV", canRename = true)
    private val app = AppInfo("brave", "Brave", "browser", true, true, null, "main")
    private val video = MediaSessionInfo("m", "Brave", "Harbour timelapse", "", "playing", 5.0, 90.0, true, true, true, true, true, 80, false,
        true, true, "main", "Main")

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RemoteViewModel(link, InMemorySettingsStore(AppSettings(
            lastHost = "10.0.0.2", savedPin = "1234", dragLockEnabled = true, favorites = mapOf(pc to listOf("brave"))))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        model = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        tellAll()
    }

    @After
    fun end() {
        controller.pause().stop().destroy()
    }

    private fun tellAll() {
        receive(DisplaysMessage(true, listOf(main, tv)))
        receive(TimerStateMessage(actions = listOf("sleep", "shutdown")))
        receive(AppsStateMessage(true, listOf(app)))
        receive(MediaStateMessage(true, listOf(video), "m"))
    }

    private fun settle() {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun receive(message: ServerMessage) {
        settle()
        link.simulateServerMessage(message)
        settle()
    }

    /** The other phone takes the turn (true) or its turn ends (false). */
    private fun other(busy: Boolean, seen: Boolean = true) {
        settle()
        link.simulateTurn(busy, seen)
        settle()
    }

    private fun pass(ms: Long) {
        rule.mainClock.advanceTimeBy(ms)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        settle()
    }

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        settle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo()
        press(tag)
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag)
    private val pad get() = node("touchpad_surface")
    private val state get() = model.uiState.value
    private val actions get() = link.getSentMessages().filter { it.isAction }
    private inline fun <reified T : ClientMessage> sent() = link.getSentMessages().filterIsInstance<T>()

    private fun shoot(name: String) = rule.runOnIdle { saveScreenshot(topRoot(), "two-$name") }

    /** Sheets and dialogs have a window of their own. */
    private fun topRoot(): View {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST")
        return (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>).last()
    }

    /** Everything on the screen that a tap would do. */
    private fun usable() = rule.onAllNodes(hasClickAction() and isEnabled()).fetchSemanticsNodes().mapNotNull {
        it.config.getOrNull(SemanticsProperties.TestTag)
    }

    @Test
    fun theOtherPhoneIsNamedAndOnlyWhatActsOnThePcRests() {
        val before = usable()
        assertTrue("$before", before.containsAll(listOf("btn_scroll_up", "btn_scroll_down", "btn_keyboard", "btn_controls", "btn_media")))
        other(true)
        link.clearSentMessages()
        node("busy_notice").assertIsDisplayed()
        rule.onNodeWithText(OTHER_PHONE).assertIsDisplayed()
        node("connection_status_badge").assertContentDescriptionEquals("Connected, $pc")
        assertNull("waiting is no error", state.errorMessage)
        for (tag in listOf("btn_scroll_up", "btn_scroll_down", "btn_back", "btn_forward")) node(tag).assertIsNotEnabled()
        for (tag in listOf("btn_keyboard", "btn_controls", "btn_media", "btn_displays", "btn_power")) node(tag).assertIsEnabled()
        pad.performTouchInput { swipeLeft(); click(); swipeUp() }
        pass(1000)
        assertEquals(emptyList<Any>(), actions)

        other(false)
        node("busy_notice").assertDoesNotExist()
        assertEquals("the layout is as it was", before, usable())
        pad.performTouchInput { swipeLeft() }
        settle()
        assertTrue(actions.any { it is MoveMessage })
        press("btn_scroll_up")
        assertTrue(actions.any { it is ScrollMessage })
    }

    @Test
    fun everyPanelStaysOpenAndCanBeLeft() {
        other(true)
        link.clearSentMessages()
        press("btn_controls")
        node("favorite_brave").assertIsNotEnabled()
        for ((entry, resting) in listOf("controls_apps" to "app_brave", "controls_windows" to "controls_minimize_window",
            "controls_power" to "power_lock")) {
            tap(entry)
            if (rule.onAllNodesWithTag(resting).fetchSemanticsNodes().isNotEmpty()) node(resting).assertIsNotEnabled()
            press("controls_back")
        }
        tap("controls_power")
        for (action in PowerAction.entries) node("power_${action.name.lowercase()}").assertIsNotEnabled()
        tap("controls_timer")
        node("timer_review").assertIsNotEnabled()
        press("controls_back")
        press("controls_back")
        tap("controls_displays")
        node("display_jump_1").performScrollTo().assertIsNotEnabled()
        node("display_lock_1").performScrollTo().assertIsNotEnabled()
        press("display_close")
        press("btn_media")
        node("btn_media_play_pause").performScrollTo().assertIsNotEnabled()
        press("btn_close_media")
        press("btn_keyboard")
        node("keyboard_send_button").assertIsNotEnabled()
        node("key_escape").assertIsNotEnabled()
        press("btn_close_keyboard")
        press("connection_status_badge")
        node("connection_state").assertTextEquals("Connected · Local")
        node("btn_disconnect").performScrollTo().assertIsEnabled()

        // A turn that starts or ends leaves the open sheet alone.
        other(false)
        other(true)
        node("connection_sheet").assertExists()
        assertEquals(emptyList<Any>(), actions)
        tap("btn_disconnect")
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
        node("busy_notice").assertDoesNotExist()
    }

    @Test
    fun aFingerThatWasDownHasToComeDownAgain() {
        for (seen in listOf(true, false)) { // false: over before this phone heard of it
            pad.performTouchInput { down(center); repeat(5) { moveBy(Offset(20f, 0f)) } }
            settle()
            assertTrue(sent<MoveMessage>().isNotEmpty())
            if (seen) other(true)
            other(false, seen)
            link.clearSentMessages()
            pad.performTouchInput { repeat(5) { moveBy(Offset(20f, 0f)) }; up() }
            pass(1000)
            assertEquals("seen: $seen", emptyList<Any>(), actions)
            pad.performTouchInput { swipeLeft() }
            settle()
            assertTrue(sent<MoveMessage>().isNotEmpty())
        }
    }

    @Test
    fun aDragEndsAndTheConnectionStays() {
        pad.performTouchInput { doubleClick() } // drag lock
        settle()
        node("touchpad_hint").assertTextEquals("Dragging · tap to drop")
        assertEquals(MouseAction.DOWN, sent<MouseButtonMessage>().single().action)
        other(true)
        node("touchpad_hint").assertDoesNotExist()
        node("busy_notice").assertExists()
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        assertEquals(1, link.connectCount)
        assertTrue(sent<MouseButtonMessage>().drop(1).all { it.action == MouseAction.UP })
        other(false)
        node("touchpad_hint").assertDoesNotExist()
        link.clearSentMessages()
        pad.performTouchInput { swipeLeft() }
        settle()
        assertTrue(sent<MouseButtonMessage>().isEmpty())
        assertTrue(sent<MoveMessage>().isNotEmpty())
    }

    @Test
    fun heldKeysAndSlidersEnd() {
        press("btn_keyboard")
        node("key_left").performScrollTo().performTouchInput { down(center) }
        pass(600)
        assertTrue(sent<KeyMessage>().size > 1)
        other(true)
        link.clearSentMessages()
        pass(600)
        other(false)
        pass(600)
        assertEquals("the finger is still down", emptyList<Any>(), actions)
        node("key_left").performTouchInput { up() }
        settle()
        assertEquals(emptyList<Any>(), actions)
        node("key_left").performTouchInput { click() }
        settle()
        assertEquals(1, sent<KeyMessage>().size)
        press("btn_close_keyboard")

        press("btn_media")
        tap("volume_target_active_media")
        val slider = node("slider_app_volume").performScrollTo()
        slider.performTouchInput { down(center); moveBy(Offset(60f, 0f)) }
        pass(200)
        assertTrue(sent<SetAppVolumeMessage>().isNotEmpty())
        other(true)
        link.clearSentMessages()
        other(false)
        slider.performTouchInput { moveBy(Offset(60f, 0f)); up() }
        pass(200)
        assertEquals(emptyList<Any>(), actions)
        node("slider_app_volume").performTouchInput { down(center); moveBy(Offset(40f, 0f)); up() }
        pass(200)
        assertTrue(sent<SetAppVolumeMessage>().isNotEmpty())
    }

    @Test
    fun aHeldScrollButtonEnds() {
        node("btn_scroll_down").performTouchInput { down(center) }
        pass(800)
        assertTrue(sent<ScrollMessage>().size > 1)
        other(true)
        link.clearSentMessages()
        other(false)
        pass(800)
        node("btn_scroll_down").performTouchInput { up() }
        settle()
        assertEquals(emptyList<Any>(), actions)
        press("btn_scroll_down")
        assertEquals(1, sent<ScrollMessage>().size)
    }

    @Test
    fun aDraftSurvivesAndIsSentOnlyByANewTap() {
        press("btn_keyboard")
        node("keyboard_smart_input").performTextInput("sci-fi")
        other(true)
        node("keyboard_send_button").assertIsNotEnabled()
        node("keyboard_smart_input").performTextInput(" 4k") // writing goes on
        other(false)
        pass(2000)
        node("keyboard_smart_input").assertTextContains("sci-fi 4k")
        assertEquals(emptyList<Any>(), actions)

        // Sent just when the other phone had the turn already: the PC never typed it.
        press("keyboard_send_button")
        assertEquals("sci-fi 4k", sent<TextMessage>().single().text)
        pass(300)
        other(true)
        node("keyboard_smart_input").assertTextContains("sci-fi 4k")
        rule.onNodeWithText("$OTHER_PHONE · draft kept").assertExists()
        other(false)
        pass(2000)
        assertEquals(1, sent<TextMessage>().size)

        // Typed long before the other phone came: that stays done.
        press("keyboard_send_button")
        pass(1500)
        other(true)
        assertTrue(rule.onAllNodesWithText("sci-fi 4k").fetchSemanticsNodes().isEmpty())
        assertEquals(2, sent<TextMessage>().size)
    }

    @Test
    fun whatWasNotAnsweredIsGivenUpAndNeverSentAgain() {
        fun lose(what: String) {
            link.clearSentMessages()
            other(true)
            other(false)
            pass(500)
            assertEquals(what, emptyList<Any>(), actions)
        }
        press("btn_controls")
        press("favorite_brave")
        val launch = sent<AppLaunchMessage>().single()
        assertNotNull(state.apps.opening)
        lose("app")
        assertNull(state.apps.opening)
        assertEquals(NOT_DONE, state.apps.problem)
        receive(AppResultMessage(launch.requestId, "brave", "opened")) // too late to count
        assertEquals(NOT_DONE, state.apps.problem)

        tap("controls_windows")
        receive(WindowsStateMessage(sent<WindowsGetMessage>().last().requestId, DeskWindow("Brave", "main")))
        tap("windows_to_tv")
        assertTrue(state.desk.moving)
        lose("window")
        assertFalse(state.desk.moving)
        assertEquals(NOT_DONE, state.desk.problem)
        press("controls_back")

        tap("controls_power")
        tap("controls_timer")
        tap("timer_review")
        press("timer_start_confirm")
        assertTrue(state.timer.busy)
        lose("timer")
        assertFalse(state.timer.busy)
        assertEquals(NOT_DONE, state.timer.problem)
        assertTrue("asks what is true", sent<TimerGetMessage>().isNotEmpty())
        press("controls_close")

        rule.runOnIdle { model.choosePower(PowerAction.LOCK) }
        settle()
        assertNotNull(state.power.stage)
        lose("lock")
        assertNull("the PC was not locked", state.power.stage)
        rule.onNodeWithText(NOT_DONE).assertIsDisplayed()
        // This phone's lock went through before the other one came: it stays locked for both.
        rule.runOnIdle { model.choosePower(PowerAction.LOCK) }
        receive(PowerResultMessage("lock", "ok"))
        lose("locked")
        assertNotNull(state.power.stage)
        receive(LockStateMessage(true))
        node("busy_notice").assertDoesNotExist()
        receive(LockStateMessage(false))
        assertNull(state.power.stage)
    }

    @Test
    fun aClipboardOfTheOtherPhoneIsNotTaken() {
        val written = mutableListOf<String>()
        val phone = object : PhoneClipboard {
            override fun focused() = true
            override fun read() = "mine"
            override fun write(text: String) { written += text }
        }
        press("btn_keyboard")
        rule.runOnIdle { model.transfer(false, "mock-session-1", phone) }
        val ask = sent<ClipboardGetMessage>().single()
        other(true)
        assertFalse(state.transferBusy)
        assertEquals(NOT_DONE, state.transferFeedback)
        receive(ClipboardResultMessage(ask.requestId, "ok", "theirs"))
        assertEquals(emptyList<String>(), written)
        rule.runOnIdle { model.transfer(true, "mock-session-1", phone) }
        settle()
        assertEquals(NOT_DONE, state.transferFeedback)
        assertTrue(sent<ClipboardSetMessage>().isEmpty())
    }

    @Test
    fun anOpenQuestionCanOnlyBeCancelled() {
        rule.runOnIdle { model.choosePower(PowerAction.SHUTDOWN) }
        settle()
        node("power_confirm").assertIsEnabled()
        other(true)
        node("power_confirm").assertIsNotEnabled()
        node("power_cancel").assertIsEnabled()
        other(false)
        node("power_confirm").assertIsEnabled()
        assertTrue(sent<PowerMessage>().isEmpty())
        press("power_cancel")
        node("power_dialog").assertDoesNotExist()
    }

    @Test
    fun aTextFieldOfTheOtherPhoneOpensNoKeyboardHere() {
        other(true)
        receive(FocusMessage(true, FocusIntent.OPEN))
        assertFalse(state.isKeyboardSheetOpen)
        other(false)
        receive(FocusMessage(false))
        receive(FocusMessage(true, FocusIntent.OPEN))
        assertTrue(state.isKeyboardSheetOpen)
    }

    @Test
    fun rotationAndComingBackKeepTheWaitOutOfTheWay() {
        other(true)
        controller.recreate()
        settle()
        node("busy_notice").assertExists()
        assertEquals(1, link.connectCount)

        // Back from another app: a new connection that starts by waiting.
        link.mockSessionId = "second"
        link.mockTurns = Turns(busy = true)
        controller.pause().stop()
        settle()
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
        controller.start().resume()
        settle()
        node("busy_notice").assertExists()
        assertNull(state.errorMessage)
        link.clearSentMessages()
        pad.performTouchInput { swipeLeft() }
        pass(500)
        assertEquals(emptyList<Any>(), actions)
        other(false)
        pad.performTouchInput { swipeLeft() }
        settle()
        assertTrue(actions.isNotEmpty())
    }

    @Test
    fun aReleaseThatFailsEndsOnlyAConnectionThatMayHoldAButton() {
        val session = "mock-session-1"
        other(true)
        rule.runOnIdle { model.releaseFailed(session, 0) }
        other(false)
        rule.runOnIdle { model.releaseFailed(session, 0) } // from before the other phone came
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        rule.runOnIdle { model.releaseFailed(session, 1) }
        assertEquals(ConnectionState.Disconnected, link.connectionState.value)
    }

    @Test
    fun theOldTakeoverAndAThirdPhoneSaySo() {
        link.simulateCloseCode(ProtocolConstants.CLOSE_SESSION_REPLACED)
        settle()
        rule.onNodeWithText(TAKEN_OVER).assertIsDisplayed()
        node("pad_switch").assertDoesNotExist()
        shoot("taken")
        press("pad_retry")
        assertTrue(link.connectionState.value is ConnectionState.Connected)
        assertEquals(2, link.connectCount)

        link.simulateCloseCode(ProtocolConstants.CLOSE_TWO_PHONES)
        settle()
        node("connection_status_badge").assertContentDescriptionEquals("Two phones connected, $pc")
        rule.onNodeWithText(TWO_PHONES).assertIsDisplayed()
        node("pad_switch").assertIsEnabled()
        shoot("third")
        press("connection_status_badge")
        node("connection_state").assertTextEquals("Two phones connected")
        rule.onNodeWithText(TWO_PHONES).assertExists()
        shoot("third-sheet")
        tap("btn_reconnect")
        assertEquals(3, link.connectCount)
        assertTrue(link.connectionState.value is ConnectionState.Connected)
    }

    private fun drawAll(size: String) {
        shoot("free$size")
        other(true)
        node("busy_notice").assertIsDisplayed()
        rule.onNodeWithText(OTHER_PHONE).assertIsDisplayed()
        shoot("busy$size")
        press("btn_controls")
        shoot("controls$size")
        tap("controls_power")
        shoot("power$size")
        press("controls_close")
        press("btn_media")
        shoot("media$size")
        press("btn_close_media")
        press("btn_displays")
        shoot("displays$size")
        press("display_close")
        press("btn_keyboard")
        shoot("keyboard$size")
        press("btn_close_keyboard")
        press("connection_status_badge")
        shoot("sheet$size")
    }

    @Test fun screens() = drawAll("")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun screensOnATinyPhone() = drawAll("-tiny")

    @Test @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun screensOnASide() = drawAll("-side")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun screensWithLargeText() = drawAll("-large")
}
