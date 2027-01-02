package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.controls.ControlsPage
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.timer.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** M8.5: the phone shows and changes the PC's timer, and never runs one of its own. */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest {
    @get:Rule val main = MainDispatcherRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVINGROOM-PC", mockPower = PowerAction.entries,
        mockTimer = TimerAction.entries)
    private val store = ViewModelStore()
    private val scheduler get() = main.dispatcher.scheduler
    private val feedback = mutableListOf<String>()
    private val listening = CoroutineScope(main.dispatcher)
    private lateinit var vm: RemoteViewModel
    private val state get() = vm.uiState.value
    private val timer get() = state.timer
    private val names = listOf("sleep", "shutdown", "hibernate")

    private fun start() {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "192.0.2.7"))) { emptyList() } as T
        }
        vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        vm.timerClockMs = { scheduler.currentTime }
        listening.launch { vm.videoFeedback.collect { feedback += it } }
        scheduler.runCurrent()
    }

    @After
    fun end() {
        store.clear()
        listening.cancel()
    }

    private val sent get() = link.getSentMessages().filter {
        it is TimerGetMessage || it is TimerSetMessage || it is TimerCancelMessage
    }

    private fun receive(message: ServerMessage) {
        link.simulateServerMessage(message)
        scheduler.runCurrent()
    }

    private fun info(left: Long = 1_800_000, action: String = "sleep", revision: Long = 1, state: String = "running",
        id: String = "t1", seconds: Int = 1800) = TimerInfo(id, revision, state, action, seconds, left)

    /** The PC reports by itself. */
    private fun report(info: TimerInfo? = null, last: TimerOutcome? = null, actions: List<String> = names) =
        receive(TimerStateMessage(actions, info, last))

    /** The PC answers the last command. */
    private fun answer(result: String, info: TimerInfo? = null, last: TimerOutcome? = null, actions: List<String> = names) =
        receive(TimerStateMessage(actions, info, last, when (val command = sent.last()) {
            is TimerSetMessage -> command.requestId
            is TimerCancelMessage -> command.requestId
            else -> error("no command: $command")
        }, result))

    private fun ready(info: TimerInfo? = null) {
        start()
        report(info)
        link.clearSentMessages()
        feedback.clear()
    }

    private fun lose() {
        link.simulateNetworkDrop()
        scheduler.runCurrent()
    }

    private fun comeBack() {
        link.mockSessionId += "+"
        link.connect("192.0.2.7", 9876, null)
        scheduler.runCurrent()
    }

    // -- wire ------------------------------------------------------------------------------

    @Test
    fun theWireIsTheOneOfTheContract() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(message)
        assertEquals("""{"type":"timer_get","request_id":"q"}""", json(TimerGetMessage("q")))
        assertEquals("""{"type":"timer_set","request_id":"q","action":"hibernate","seconds":60}""",
            json(TimerSetMessage("q", TimerAction.HIBERNATE, 60)))
        assertEquals("""{"type":"timer_set","request_id":"q","action":"sleep","seconds":1,"id":"t","revision":3}""",
            json(TimerSetMessage("q", TimerAction.SLEEP, 1, "t", 3)))
        assertEquals("""{"type":"timer_cancel","request_id":"q","id":"t","revision":3}""",
            json(TimerCancelMessage("q", "t", 3)))
        assertEquals(TimerStateMessage(listOf("sleep", "nap"), TimerInfo("t", 2, "running", "sleep", 60, 59_500),
            TimerOutcome("shutdown", "blocked", 1_700_000_000), "q", "ok"),
            ProtocolJson.decodeFromString<ServerMessage>("""{"type":"timer_state","actions":["sleep","nap"],
                "timer":{"id":"t","revision":2,"state":"running","action":"sleep","seconds":60,"remaining_ms":59500},
                "last":{"action":"shutdown","result":"blocked","at":1700000000},"request_id":"q","result":"ok","new":1}"""))
        val hello = """{"type":"auth_ok","session_id":"s","screen_width":1,"screen_height":1,"hostname":"PC"%s}"""
        fun offer(extra: String) =
            (ProtocolJson.decodeFromString<ServerMessage>(hello.format(extra)) as AuthOkMessage).timer
        assertNull(offer("")) // an older PC
        assertEquals(emptyList<String>(), offer(""","timer":[]"""))
        assertEquals(listOf("sleep"), offer(""","timer":["sleep"]"""))
    }

    // -- durations and words ---------------------------------------------------------------

    @Test
    fun aDurationIsAWholeNumberFromOneSecondToADay() {
        assertNull(TimerUnit.SECONDS.toSeconds(""))
        assertNull(TimerUnit.SECONDS.toSeconds("0"))
        assertEquals(1, TimerUnit.SECONDS.toSeconds("1"))
        assertEquals(86_400, TimerUnit.SECONDS.toSeconds("86400"))
        assertNull(TimerUnit.SECONDS.toSeconds("86401"))
        assertEquals(86_400, TimerUnit.MINUTES.toSeconds("1440"))
        assertNull(TimerUnit.MINUTES.toSeconds("1441"))
        assertEquals(86_400, TimerUnit.HOURS.toSeconds("24"))
        assertNull(TimerUnit.HOURS.toSeconds("25"))
        assertNull("no overflow into a valid number", TimerUnit.HOURS.toSeconds("999999"))
        for (text in listOf("9999999999", "-5", "1.5", "1,5", " 5", "5 ", "٣", "a")) assertNull(text, TimerUnit.HOURS.toSeconds(text))
    }

    @Test
    fun timesReadNaturally() {
        assertEquals("0:09", countdown(9))
        assertEquals("28:42", countdown(1722))
        assertEquals("1:02:05", countdown(3725))
        assertEquals("24:00:00", countdown(86_400))
        assertEquals("1 hour 30 minutes", duration(5400))
        assertEquals("1 second", duration(1))
        assertEquals(TimerUnit.MINUTES, TimerUnit.of(5400))
        assertEquals(TimerUnit.SECONDS, TimerUnit.of(90))
        assertEquals(1, PcTimer("t", 1, null, 60, endsAtMs = 1).secondsLeft(0))
        assertEquals(0, PcTimer("t", 1, null, 60, endsAtMs = 1).secondsLeft(5))
        assertEquals("The timer ended without its action.", outcomeText(TimerOutcome("sleep", "newer", 0)))
    }

    // -- starting, changing, canceling -----------------------------------------------------

    @Test
    fun aConnectionAsksForTheTimerButAnOlderPcIsLeftAlone() {
        start()
        assertEquals(1, sent.count { it is TimerGetMessage })
        assertTrue(timer.stale)
        report()
        assertEquals(TimerUiState(TimerAction.entries), timer)

        lose()
        link.mockTimer = null
        link.clearSentMessages()
        comeBack()
        assertEquals(TimerUiState(), timer)
        report(info()) // out of nowhere
        assertEquals(TimerUiState(), timer)
        vm.refreshTimer()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun startShowsTheTimerOnlyOnceThePcHasIt() {
        ready()
        vm.setTimer(TimerAction.SHUTDOWN, 1800, null)
        val command = sent.single() as TimerSetMessage
        assertEquals(TimerSetMessage(command.requestId, TimerAction.SHUTDOWN, 1800), command)
        assertTrue(timer.busy)
        assertNull(timer.running)
        vm.setTimer(TimerAction.SHUTDOWN, 1800, null) // a second tap
        assertEquals(1, sent.size)
        scheduler.advanceTimeBy(1000)
        answer("ok", info(1_799_900, "shutdown"))
        assertFalse(timer.busy)
        assertEquals(PcTimer("t1", 1, TimerAction.SHUTDOWN, 1800, 1_000 + 1_799_900), timer.running)
        assertEquals(listOf("Timer started on the PC"), feedback)
        scheduler.advanceTimeBy(6000) // the answer came, so nothing asks again
        assertEquals(1, sent.size)
        assertNull(timer.problem)
    }

    @Test
    fun changesNameTheTimerThatWasSeen() {
        ready(info(revision = 4))
        val seen = timer.running!!
        vm.setTimer(TimerAction.SLEEP, 60, seen)
        (sent.last() as TimerSetMessage).let { assertEquals("t1" to 4L, it.id to it.revision) }
        answer("stale", info(900_000, revision = 5))
        assertEquals(5L, timer.running!!.revision)
        assertTrue(timer.problem!!.contains("changed meanwhile"))
        vm.cancelTimer(timer.running!!)
        assertNull("a new try starts clean", timer.problem)
        (sent.last() as TimerCancelMessage).let { assertEquals("t1" to 5L, it.id to it.revision) }
        answer("ok", last = TimerOutcome("sleep", "canceled", 1))
        assertNull(timer.running)
        assertFalse(timer.active)
        assertEquals("Timer canceled.", feedback.last())
    }

    @Test
    fun aLostAnswerAsksForTheStateAndNeverRepeatsTheCommand() {
        ready()
        vm.setTimer(TimerAction.SLEEP, 60, null)
        scheduler.advanceTimeBy(TimerLink.ANSWER_WAIT_MS + 1)
        assertEquals(listOf(TimerSetMessage::class, TimerGetMessage::class), sent.map { it::class })
        assertFalse(timer.busy)
        assertTrue(timer.problem!!.contains("didn’t answer"))
        report(info(50_000, seconds = 60)) // it had arrived
        assertTrue(timer.active)
        // The late answer belongs to nothing that is waiting: it only tells the state.
        receive(TimerStateMessage(names, info(50_000, seconds = 60), null, (sent.first() as TimerSetMessage).requestId, "ok"))
        assertTrue(feedback.isEmpty())
        scheduler.advanceTimeBy(60_000)
        assertEquals(2, sent.size)
    }

    @Test
    fun refusalsSayWhatHappened() {
        ready(info(500))
        vm.cancelTimer(timer.running!!)
        answer("too_late", info(0, state = "executing"))
        assertTrue(timer.problem!!.startsWith("Too late"))
        report()
        vm.setTimer(TimerAction.SLEEP, 60, null)
        answer("disabled", actions = emptyList())
        assertEquals(emptyList<TimerAction>(), timer.actions)
        assertNull("the page explains it", timer.problem)
        report()
        for (result in listOf("unavailable", "failed", "something_new")) {
            vm.setTimer(TimerAction.HIBERNATE, 60, null)
            answer(result)
            assertTrue(result, timer.problem!!.isNotEmpty())
            assertNull(timer.running)
        }
        vm.refreshTimer()
        assertNull(timer.problem)
        assertTrue(sent.last() is TimerGetMessage)
    }

    @Test
    fun anotherPhonesChangesArriveByThemselves() {
        ready()
        report(info(revision = 1))
        assertTrue(timer.active)
        report(info(600_000, "shutdown", revision = 2))
        assertEquals(TimerAction.SHUTDOWN, timer.running!!.action)
        report(last = TimerOutcome("shutdown", "canceled", 5))
        assertEquals(listOf("Timer canceled."), feedback)
        report(last = TimerOutcome("shutdown", "canceled", 5)) // the same news again
        assertEquals(1, feedback.size)
        assertTrue("nothing was sent for it", sent.isEmpty())
    }

    // -- connection ------------------------------------------------------------------------

    @Test
    fun offlineItIsOnlyLastSeenAndAReconnectAsks() {
        ready(info())
        lose()
        assertTrue(timer.stale)
        assertFalse(timer.active)
        assertEquals("t1", timer.running!!.id)
        link.clearSentMessages()
        comeBack()
        assertEquals(1, sent.count { it is TimerGetMessage })
        assertFalse("not trusted before the PC says so", timer.active)
        report(last = TimerOutcome("sleep", "missed", 9))
        assertNull(timer.running)
        assertEquals(listOf("Skipped: the PC was asleep or too busy at that time."), feedback)
        // On the next connection that is old news.
        lose()
        comeBack()
        report(last = TimerOutcome("sleep", "missed", 9))
        assertEquals(1, feedback.size)
    }

    @Test
    fun aCommandInFlightWhenTheConnectionEndsIsNotSentAgain() {
        ready()
        vm.setTimer(TimerAction.SLEEP, 60, null)
        lose()
        assertFalse(timer.busy)
        link.clearSentMessages()
        comeBack()
        scheduler.advanceTimeBy(20_000)
        assertTrue(sent.all { it is TimerGetMessage })
    }

    @Test
    fun anotherPcStartsWithoutTheOldTimer() {
        ready(info())
        link.mockSessionId = "other"
        link.mockTimer = null
        vm.connectToHost("192.0.2.9", 9876)
        scheduler.runCurrent()
        assertEquals(TimerUiState(), timer)
    }

    // -- the end ---------------------------------------------------------------------------

    @Test
    fun theLastMinuteIsAnnouncedOnce() {
        ready(info(120_000, seconds = 120))
        scheduler.advanceTimeBy(59_000)
        assertTrue(feedback.isEmpty())
        scheduler.advanceTimeBy(2000)
        assertEquals(listOf("The PC goes to sleep in less than a minute. Save your work."), feedback)
        report(info(58_000, seconds = 120))
        scheduler.advanceTimeBy(10_000)
        assertEquals(1, feedback.size)
        // Extended: the new end gets its own.
        report(info(90_000, seconds = 90, revision = 2))
        scheduler.advanceTimeBy(31_000)
        assertEquals(2, feedback.size)
    }

    @Test
    fun aCanceledOrVeryShortTimerIsNotAnnounced() {
        ready(info(120_000, seconds = 120))
        report(last = TimerOutcome("sleep", "canceled", 1))
        feedback.clear()
        scheduler.advanceTimeBy(120_000)
        report(info(30_000, seconds = 30, id = "t2"))
        scheduler.advanceTimeBy(30_000)
        assertTrue(feedback.isEmpty())
    }

    @Test
    fun executingClosesThePanelsAndTheDisconnectIsExpected() {
        for ((name, stage) in listOf("sleep" to PowerStage.GOING_TO_SLEEP, "shutdown" to PowerStage.SHUTTING_DOWN,
            "hibernate" to PowerStage.HIBERNATING)) {
            if (name == "sleep") ready(info(action = name)) else {
                comeBack()
                report(info(action = name))
            }
            vm.openTimer()
            assertEquals(ControlsPage.TIMER, state.controlsPage)
            report(info(0, name, state = "executing"))
            assertEquals(stage, state.power.stage)
            assertFalse(state.isControlsSheetOpen)
            lose()
            assertEquals(when (name) {
                "sleep" -> PowerStage.ASLEEP
                "shutdown" -> PowerStage.OFF
                else -> PowerStage.HIBERNATING
            }, state.power.stage)
            assertNull(state.errorMessage)
            assertNull("no longer running, whatever came of it", timer.running)
        }
    }

    @Test
    fun aShutdownThatIsHeldUpGivesTheRemoteBack() {
        ready(info(action = "shutdown"))
        report(info(0, "shutdown", state = "executing"))
        report(last = TimerOutcome("shutdown", "accepted", 1))
        assertEquals(PowerStage.SHUTTING_DOWN, state.power.stage)
        report(last = TimerOutcome("shutdown", "blocked", 60))
        assertNull(state.power.stage)
        assertEquals(listOf("The PC is still on. An app may be waiting for you there."), feedback)
    }

    @Test
    fun withoutAnyWordFromThePcTheRemoteComesBackToo() {
        ready(info())
        report(info(0, state = "executing"))
        scheduler.advanceTimeBy(RemoteViewModel.POWER_WAIT_MS + 1)
        assertNull(state.power.stage)
        assertEquals(1, feedback.size)
    }

    @Test
    fun aSleepThatDidNotWorkSaysSo() {
        ready(info())
        report(info(0, state = "executing"))
        report(last = TimerOutcome("sleep", "failed", 1))
        assertNull(state.power.stage)
        assertEquals(listOf("Windows didn’t go to sleep."), feedback)
    }

    @Test
    fun aLockedPcStaysLockedWhenTheTimerEnds() {
        ready(info())
        receive(LockStateMessage(true))
        assertEquals(PowerStage.LOCKED, state.power.stage)
        vm.cancelTimer(timer.running!!)
        answer("ok", last = TimerOutcome("sleep", "canceled", 1))
        assertEquals(PowerStage.LOCKED, state.power.stage)
    }

    // -- together with the Power menu --------------------------------------------------------

    @Test
    fun theOtherPowerActionsWaitForTheTimerButLockWorks() {
        ready(info())
        for (action in listOf(PowerAction.SLEEP, PowerAction.RESTART, PowerAction.SHUTDOWN)) {
            vm.togglePowerMenu()
            vm.choosePower(action)
            assertNull(state.power.asking)
            assertNull(state.power.stage)
            assertFalse(state.power.menuOpen)
            scheduler.runCurrent()
        }
        assertEquals(3, feedback.size)
        assertTrue(link.getSentMessages().none { it is PowerMessage })
        vm.choosePower(PowerAction.LOCK)
        assertEquals(listOf(PowerMessage(PowerAction.LOCK)), link.getSentMessages().filterIsInstance<PowerMessage>())
    }

    @Test
    fun aTimerThatThisPhoneDidNotKnowOfStopsThePowerAction() {
        ready()
        vm.choosePower(PowerAction.SLEEP)
        receive(PowerResultMessage("sleep", "timer_active"))
        assertNull(state.power.stage)
        assertTrue(feedback.single().contains("sleep timer is running"))
        assertTrue(sent.single() is TimerGetMessage)
    }

    @Test
    fun backFromTimerReturnsToOrigin() {
        ready()
        // F-04: Opened from Header Power menu -> Back returns straight to Touchpad.
        vm.openTimer()
        assertTrue(state.isControlsSheetOpen)
        assertTrue("opening it asks the PC", sent.single() is TimerGetMessage)
        vm.controlsBack()
        assertFalse(state.isControlsSheetOpen)

        // Opened from Controls HOME -> Back returns to Controls HOME, then closes.
        vm.openControls()
        vm.showControlsPage(ControlsPage.TIMER)
        vm.controlsBack()
        assertTrue(state.isControlsSheetOpen)
        assertEquals(ControlsPage.HOME, state.controlsPage)
        vm.controlsBack()
        assertFalse(state.isControlsSheetOpen)
    }
}
