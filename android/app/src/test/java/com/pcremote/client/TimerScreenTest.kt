package com.pcremote.client

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import org.junit.After
import org.junit.Assert.assertEquals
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

/** M8.5 in the real activity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class TimerScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val link = LoopbackMockTransport(mockHostname = "DESKTOP-EJ70I1V", mockPower = PowerAction.entries,
        mockTimer = TimerAction.entries)
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var vm: RemoteViewModel
    private var now = 1_000_000L
    private val names = listOf("sleep", "shutdown", "hibernate")

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        vm = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        vm.timerClockMs = { now }
        controller.start().resume().visible()
        report()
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

    private fun report(left: Long? = null, action: String = "sleep", state: String = "running", revision: Long = 1,
        actions: List<String> = names, last: TimerOutcome? = null) = receive(TimerStateMessage(actions,
        left?.let { TimerInfo("t1", revision, state, action, 1800, it) }, last))

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** Outside a scrolling panel. */
    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot(name) }

    private fun target(tag: String) = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    /** Opens a field and picks one of its choices. */
    private fun choose(field: String, choice: String) {
        tap(field)
        tap("${field}_$choice")
    }

    private fun openTimer() {
        press("btn_controls")
        tap("controls_power")
        tap("controls_timer")
    }

    private inline fun <reified T> sent() = link.getSentMessages().filterIsInstance<T>()

    private fun walkThrough(size: String) {
        press("btn_controls")
        tap("controls_power")
        rule.onNodeWithTag("controls_timer").performScrollTo().assertIsDisplayed()
        shoot("timer-power$size")
        tap("controls_timer")
        for (tag in listOf("timer_action", "timer_preset_15_min", "timer_preset_60_min", "timer_amount", "timer_unit",
            "timer_review")) target(tag)
        tap("timer_action")
        for (tag in listOf("timer_action_shutdown", "timer_action_hibernate", "timer_action_sleep")) target(tag)
        press("timer_action_sleep")
        tap("timer_unit")
        for (tag in listOf("timer_unit_seconds", "timer_unit_hours", "timer_unit_minutes")) target(tag)
        press("timer_unit_minutes")
        rule.onNodeWithTag("timer_action").performScrollTo()
        shoot("timer-form$size")
        rule.onNodeWithTag("timer_review").performScrollTo()
        shoot("timer-form-end$size")
        report(1_722_000)
        target("timer_edit")
        target("timer_cancel")
        rule.onNodeWithTag("timer_running").performScrollTo()
        shoot("timer-running$size")
        press("controls_back")
        press("controls_back")
        rule.onNodeWithTag("timer_card").performScrollTo().assertIsDisplayed()
        shoot("timer-home$size")
        assertTrue(sent<TimerSetMessage>().isEmpty() && sent<TimerCancelMessage>().isEmpty())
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
    fun startingAsksFirstAndSendsWhatWasChosen() {
        openTimer()
        choose("timer_action", "shutdown")
        choose("timer_unit", "hours")
        rule.onNodeWithTag("timer_amount").performScrollTo().performTextReplacement("0")
        rule.onNodeWithTag("timer_invalid", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("timer_review").performScrollTo().assertIsNotEnabled()
        shoot("timer-invalid")
        rule.onNodeWithTag("timer_amount").performScrollTo().performTextReplacement("24")
        rule.onNodeWithTag("timer_invalid", useUnmergedTree = true).assertDoesNotExist()
        tap("timer_review")
        rule.onNodeWithTag("timer_start_dialog").assertIsDisplayed()
        rule.onNodeWithText("24:00:00 from confirmation", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("Shut down").onLast().assertIsDisplayed()
        press("timer_start_cancel")
        assertTrue(sent<TimerSetMessage>().isEmpty())
        tap("timer_preset_45_min")
        tap("timer_review")
        press("timer_start_confirm")
        val command = sent<TimerSetMessage>().single()
        assertEquals(TimerSetMessage(command.requestId, TimerAction.SHUTDOWN, 2700), command)
        rule.onNodeWithTag("timer_start_dialog").assertDoesNotExist()
        rule.onNodeWithTag("timer_review").performScrollTo().assertIsNotEnabled() // until the PC answers
    }

    @Test
    fun editFromTheFirstPageReplacesTheRunningOne() {
        report(1_722_000, "shutdown", revision = 3)
        press("btn_controls")
        tap("timer_edit")
        rule.onNodeWithTag("timer_replaces").assertIsDisplayed()
        rule.onNodeWithTag("timer_action").assertContentDescriptionEquals("Action, Shut down")
        rule.onNodeWithTag("timer_preset_30_min").assertIsSelected()
        shoot("timer-edit")
        tap("timer_discard")
        rule.onNodeWithTag("timer_running").assertIsDisplayed()
        tap("timer_edit")
        tap("timer_preset_15_min")
        tap("timer_review")
        press("timer_start_confirm")
        val command = sent<TimerSetMessage>().single()
        assertEquals(TimerSetMessage(command.requestId, TimerAction.SHUTDOWN, 900, "t1", 3), command)
        receive(TimerStateMessage(names, TimerInfo("t1", 4, "running", "shutdown", 900, 900_000), null, command.requestId, "ok"))
        rule.onNodeWithTag("timer_running").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("15:00").assertIsDisplayed()
    }

    @Test
    fun cancelAsksAndTheCountdownRuns() {
        report(65_000)
        openTimer()
        rule.onNodeWithText("1:05").assertIsDisplayed()
        now += 10_000
        rule.mainClock.advanceTimeBy(1100)
        rule.onNodeWithText("0:55").assertIsDisplayed()
        shoot("timer-last-minute")
        tap("timer_cancel")
        shoot("timer-cancel")
        press("timer_stop_cancel")
        assertTrue(sent<TimerCancelMessage>().isEmpty())
        tap("timer_cancel")
        press("timer_stop_confirm")
        val command = sent<TimerCancelMessage>().single()
        assertEquals(TimerCancelMessage(command.requestId, "t1", 1), command)
        receive(TimerStateMessage(names, null, TimerOutcome("sleep", "canceled", 1), command.requestId, "ok"))
        rule.onNodeWithTag("timer_last").assertIsDisplayed()
        rule.onNodeWithTag("timer_review").assertExists()
    }

    @Test
    fun aQuestionDoesNotOutliveTheTimerItIsAbout() {
        report(65_000)
        openTimer()
        tap("timer_cancel")
        report(600_000, revision = 2) // another phone changed it meanwhile
        rule.onNodeWithTag("timer_stop_dialog").assertDoesNotExist()
        assertTrue(sent<TimerCancelMessage>().isEmpty())
    }

    @Test
    fun aPcThatDoesNotAllowItSaysHow() {
        report(actions = emptyList())
        openTimer()
        rule.onNodeWithTag("timer_off").assertIsDisplayed()
        rule.onNodeWithTag("timer_review").assertDoesNotExist()
        shoot("timer-off")
        link.clearSentMessages()
        tap("timer_refresh")
        assertEquals(1, sent<TimerGetMessage>().size)
        report()
        rule.onNodeWithTag("timer_review").assertExists()
    }

    @Test
    fun thePowerMenuLeadsThere() {
        report(1_722_000)
        press("btn_power")
        shoot("timer-menu")
        press("power_timer")
        rule.onNodeWithTag("power_menu").assertDoesNotExist()
        rule.onNodeWithTag("timer_running").assertIsDisplayed()
    }

    @Test
    fun anOlderPcKeepsItsPowerPageAsItWas() {
        rule.runOnIdle {
            link.mockTimer = null
            link.mockSessionId = "older"
            link.connect("10.0.0.2", 9876, null)
        }
        rule.waitForIdle()
        press("btn_controls")
        rule.onNodeWithTag("controls_power").assertTextEquals("Power")
        tap("controls_power")
        rule.onNodeWithTag("controls_timer").assertDoesNotExist()
        press("controls_close")
        press("btn_power")
        rule.onNodeWithTag("power_timer").assertDoesNotExist()
    }

    @Test
    fun offlineItShowsWhatWasLastSeenWithoutButtons() {
        report(1_722_000)
        press("btn_controls")
        rule.runOnIdle { link.simulateNetworkDrop() }
        rule.waitForIdle()
        rule.onNodeWithTag("timer_card").assertIsDisplayed()
        rule.onNodeWithText("Last seen · Sleep").assertIsDisplayed()
        rule.onNodeWithTag("timer_cancel").assertDoesNotExist()
        shoot("timer-offline")
    }

    @Test
    fun aLockedPcsTimerCanStillBeCanceled() {
        report(1_722_000)
        receive(LockStateMessage(true))
        press("btn_controls")
        shoot("timer-locked")
        tap("timer_edit")
        rule.onNodeWithTag("timer_replaces").assertExists()
        tap("timer_discard")
        tap("timer_cancel")
        press("timer_stop_confirm")
        assertEquals(1, sent<TimerCancelMessage>().size)
    }

    @Test
    fun hibernatingShowsItsOwnScreen() {
        report(1000, "hibernate")
        report(0, "hibernate", "executing")
        rule.onNode(hasText("PC hibernating") and hasAnyAncestor(hasTestTag("power_notice"))).assertIsDisplayed()
        shoot("timer-hibernating")
    }

    @Test
    fun rotationKeepsTheHalfFilledForm() {
        openTimer()
        choose("timer_action", "hibernate")
        rule.onNodeWithTag("timer_amount").performScrollTo().performTextReplacement("7")
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("timer_action").performScrollTo().assertContentDescriptionEquals("Action, Hibernate")
        rule.onNodeWithTag("timer_amount").performScrollTo().assertTextContains("7")
        assertTrue(sent<TimerSetMessage>().isEmpty())
    }
}
