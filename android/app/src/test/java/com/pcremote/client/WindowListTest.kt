package com.pcremote.client

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.apps.PictureLink
import com.pcremote.client.ui.controls.ControlsPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** M9.1: the phone asks for the PC's open windows when somebody looks, believes only the right answer, and forgets it. */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowListTest {
    @get:Rule val main = MainDispatcherRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVINGROOM-PC", mockAuthRequired = true, mockApps = true, mockDesk = true,
        mockWindowList = true)
    private val saved = InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234"))
    private val store = ViewModelStore()
    private val scheduler get() = main.dispatcher.scheduler
    private val feedback = mutableListOf<String>()
    private val listening = CoroutineScope(main.dispatcher)
    private lateinit var vm: RemoteViewModel
    private val list get() = vm.uiState.value.windows

    private val desk = DisplaysMessage(true, listOf(DisplayInfo("a", "Desk", primary = true), DisplayInfo("tv", "TV", x = 1920)))
    private val rows = listOf(ListedWindow("r1", "Brave", "maximized", 1, "a", true, "k1", "Private title", listOf("brave")),
        ListedWindow("r2", "Brave", "normal", 2, "tv", iconKey = "k1"), ListedWindow("r3", "Notepad", "minimized", iconKey = "k2"))

    private fun start() {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = RemoteViewModel(link, saved) { emptyList() } as T
        }
        vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        vm.timerClockMs = { scheduler.currentTime }
        vm.clockMs = { scheduler.currentTime }
        listening.launch { vm.videoFeedback.collect { feedback += it } }
        scheduler.runCurrent()
        receive(desk)
    }

    @After
    fun end() {
        store.clear()
        listening.cancel()
    }

    private val asked get() = link.getSentMessages().filterIsInstance<WindowListGetMessage>()

    private fun receive(message: ServerMessage) {
        link.simulateServerMessage(message)
        scheduler.runCurrent()
    }

    private fun pass(ms: Long) {
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    private fun answer(ask: WindowListGetMessage = asked.last(), windows: List<ListedWindow> = rows, result: String = "ok",
        partial: Boolean = false, allowed: Boolean = true) =
        receive(WindowListMessage(allowed, if (result == "ok") windows else emptyList(), ask.requestId, result, partial))

    private fun open() {
        vm.openWindows()
        scheduler.runCurrent()
    }

    private fun shut() {
        vm.closeControls()
        scheduler.runCurrent()
    }

    @Test
    fun itIsAskedForWhenThePageOpensAndNeverOnATimer() {
        start()
        assertTrue(asked.isEmpty()) // allowed is not wanted
        open()
        assertEquals(listOf(null to null), asked.map { it.displayId to it.appId })
        assertTrue(list.asking && !list.loaded)
        answer(partial = true)
        assertEquals(rows, list.windows)
        assertTrue(list.loaded && list.partial && !list.asking)
        pass(60_000)
        assertEquals(1, asked.size)
        // Leaving the page is enough to forget it.
        shut()
        assertTrue(list.windows.isEmpty() && !list.loaded)
        open()
        assertEquals(2, asked.size)
    }

    @Test
    fun onlyTheAnswerToTheLastQuestionCounts() {
        start()
        open()
        val first = asked.last()
        receive(desk.copy(displays = desk.displays.take(1))) // the TV was switched off
        answer(first) // it says where the windows were
        assertFalse(list.loaded)
        pass(400)
        assertEquals(2, asked.size)
        answer(asked.last(), rows.take(1))
        answer(first)
        answer(WindowListGetMessage("somebody-else"))
        assertEquals(rows.take(1), list.windows)
        // The same screens again are no reason to ask.
        receive(desk.copy(displays = desk.displays.take(1)))
        pass(1_000)
        assertEquals(2, asked.size)
    }

    @Test
    fun aLostAnswerIsSaidAndALateOneIgnored() {
        start()
        open()
        pass(5_001)
        assertFalse(list.asking)
        assertTrue(list.problem!!.contains("didn’t answer"))
        answer()
        assertFalse(list.loaded)
        vm.refreshWindows()
        vm.refreshWindows() // once is enough
        assertEquals(2, asked.size)
        answer()
        assertEquals(null, list.problem)
        assertEquals(rows, list.windows)
        assertEquals(listOf("Window list refreshed"), feedback)
    }

    @Test
    fun aBusyPcIsAskedTwiceMoreAndNotForever() {
        start()
        open()
        answer(result = "busy")
        assertEquals(1, asked.size)
        for (more in 2..3) {
            pass(700)
            assertEquals(more, asked.size)
            assertTrue(list.asking)
            answer(result = "busy")
        }
        pass(30_000)
        assertEquals(3, asked.size)
        assertTrue(list.problem!!.contains("busy"))
        // Windows itself failed: the user decides.
        vm.refreshWindows()
        answer(result = "failed")
        pass(30_000)
        assertEquals(4, asked.size)
        assertTrue(list.problem!!.contains("didn’t list"))
        vm.refreshWindows()
        answer(result = "something-new")
        assertTrue(!list.loaded && list.problem != null)
    }

    @Test
    fun theOwnersSwitchesWorkAtOnce() {
        start()
        open()
        answer()
        receive(WindowListMessage(false))
        assertEquals(false, list.allowed)
        assertTrue(list.windows.isEmpty())
        assertEquals(1, asked.size)
        vm.refreshWindows()
        assertEquals(1, asked.size)
        receive(WindowListMessage(true)) // and, for example, without titles from now on
        assertEquals(2, asked.size)
        answer()
        answer(result = "disabled", allowed = false) // not the current question
        assertTrue(list.loaded)
        vm.refreshWindows()
        answer(result = "disabled", allowed = false)
        assertEquals(false to null, list.allowed to list.problem)
    }

    @Test
    fun aPcThatDoesntAllowItIsAskedOnceSoThatItTellsUsLater() {
        link.mockWindowList = false
        start()
        assertEquals(1, asked.size)
        answer(result = "disabled", allowed = false)
        open()
        pass(30_000)
        assertEquals(1, asked.size)
        receive(WindowListMessage(true))
        assertEquals(2, asked.size)
        answer()
        assertEquals(rows, list.windows)
    }

    @Test
    fun anOlderPcIsNeverAsked() {
        link.mockWindowList = null
        start()
        open()
        pass(10_000)
        vm.refreshWindows()
        assertTrue(asked.isEmpty())
        assertNull(list.allowed)
    }

    @Test
    fun lockingEndsItAndUnlockingBringsANewOne() {
        start()
        open()
        answer()
        receive(LockStateMessage(true))
        assertTrue(list.windows.isEmpty())
        answer() // it was on its way
        assertTrue(list.windows.isEmpty())
        receive(LockStateMessage(false))
        assertEquals(2, asked.size)
        answer(result = "locked")
        assertTrue(list.problem!!.contains("locked"))
    }

    @Test
    fun nothingIsKeptInTheBackground() {
        start()
        open()
        answer()
        vm.onAppBackground()
        scheduler.runCurrent()
        assertTrue(list.windows.isEmpty())
        val before = asked.size
        receive(desk.copy(displays = desk.displays.take(1)))
        receive(WindowListMessage(true))
        pass(10_000)
        assertEquals(before, asked.size)
        vm.onAppForeground()
        scheduler.runCurrent()
        assertTrue(asked.size > before)
        answer()
        assertEquals(rows, list.windows)
    }

    @Test
    fun anotherSessionStartsWithNothing() {
        start()
        open()
        vm.showWindowsByDisplay(true)
        answer()
        val old = asked.last()
        link.simulateState(ConnectionState.Reconnecting(1))
        scheduler.runCurrent()
        assertTrue(list.windows.isEmpty() && list.allowed == null)
        link.simulateState(ConnectionState.Connected("LIVINGROOM-PC", "s2", true, windowList = true, windows = true))
        scheduler.runCurrent()
        assertNotEquals(old, asked.last())
        answer(old)
        assertFalse(list.loaded)
        assertTrue(list.byDisplay) // only the choice of the view stays
        answer()
        assertEquals(rows, list.windows)
        // The other route or PC may have no list at all.
        link.simulateState(ConnectionState.Connected("OTHER-PC", "s3", true, windows = true))
        scheduler.runCurrent()
        assertTrue(list.windows.isEmpty() && list.allowed == null)
    }

    @Test
    fun theViewByDisplayAsksAgainAndTheWindowInFrontGetsItsNumber() {
        start()
        open()
        val front = { link.getSentMessages().filterIsInstance<WindowsGetMessage>().size }
        val before = front()
        answer()
        assertEquals(before + 1, front()) // the PC knows the numbers only now
        vm.showWindowsByDisplay(true)
        assertEquals(2, asked.size)
        assertEquals(rows, list.windows) // nothing flickers meanwhile
        answer()
        vm.showWindowsByDisplay(false)
        vm.showWindowsByDisplay(false)
        assertEquals(2, asked.size)
        assertTrue(feedback.isEmpty())
    }

    @Test
    fun lookingNeedsNoTurn() {
        link.mockTurns = Turns(busy = true)
        start()
        open()
        answer()
        assertEquals(rows, list.windows)
    }

    @Test
    fun nothingOfItIsSavedOrShownAsText() = runBlocking {
        start()
        open()
        answer()
        assertFalse(saved.settings.first().toString().contains("Private"))
        assertTrue(vm.uiState.value.errorMessage == null && feedback.isEmpty())
    }

    // -- icons (W5) ------------------------------------------------------------------------

    private val image = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ImageBitmap::class.java)) { _, call, _ ->
        if (call.name == "hashCode") 1 else null
    } as ImageBitmap
    private val pictures = mutableMapOf<String, ImageBitmap>()
    private val icons = mutableListOf<IconGetMessage>()
    private var online = true
    private var now = 0L
    private val fetch = PictureLink({ if (online) icons.add(it as IconGetMessage) else false }, { pictures },
        { pictures.clear(); pictures.putAll(it) }, { now }, { if (it == "png") image else null })

    private fun picture(ask: IconGetMessage, png: String? = "png") = fetch.onIcon(IconMessage(ask.requestId, ask.key, png))

    @Test
    fun iconsComeAFewAtATimeAndOnlyOnce() {
        val keys = List(20) { "k$it" }
        fetch.need(keys + keys)
        assertEquals(2, icons.size)
        var done = 0
        while (done < icons.size) {
            assertTrue(icons.size - done <= 2)
            fetch.need(keys)
            picture(icons[done++])
        }
        assertEquals(keys, icons.map { it.key })
        assertEquals(keys.toSet(), pictures.keys)
    }

    @Test
    fun anIconThatWasNotSentOrDidNotComeIsAskedForAgainButNotForever() {
        online = false
        fetch.need(listOf("a"))
        online = true
        fetch.need(listOf("a"))
        assertEquals(1, icons.size) // the failed try didn't count as asked
        repeat(10) {
            picture(icons.last(), null)
            fetch.need(listOf("a"))
        }
        assertEquals(3, icons.size)
        fetch.sessionChanged()
        fetch.need(listOf("a"))
        picture(icons.last())
        assertEquals(setOf("a"), pictures.keys)
        // Lost answers don't block the others.
        fetch.need(listOf("b", "c", "d"))
        assertEquals("c", icons.last().key)
        now = 6_000
        fetch.need(listOf("d"))
        assertEquals("d", icons.last().key)
        picture(icons.first { it.key == "b" }) // late, but still the right picture
        fetch.onIcon(IconMessage("x", "never-asked", "png"))
        assertEquals(setOf("a", "b"), pictures.keys)
    }

    // -- what M9.2 and M9.3 have to repair (research/OPEN_QUESTIONS.md#r9-issues) ----------

    /** Passes only as long as [outcome] is wrong, so that nobody forgets to turn it around. */
    private fun knownIssue(why: String, outcome: () -> Unit) {
        val wrong = try {
            outcome()
            false
        } catch (_: AssertionError) {
            true
        }
        assertTrue("$why seems to be repaired: make this a plain test", wrong)
    }

    private inline fun <reified T : ClientMessage> sent() = link.getSentMessages().filterIsInstance<T>()

    @Test
    fun w1TheChosenDisplayIsForTheAppThatWasTapped() {
        val brave = AppInfo("brave", "Brave", "browser", true, true, "k1", "a")
        start()
        receive(AppsStateMessage(true, listOf(brave)))
        vm.openControls()
        vm.showControlsPage(ControlsPage.APPS)
        vm.openApp(brave, "tv")
        receive(AppResultMessage(sent<AppLaunchMessage>().last().requestId, "brave", "focused"))
        receive(WindowsStateMessage(sent<WindowsGetMessage>().last().requestId, DeskWindow("Brave", "a", "k1", 2)))
        knownIssue("W1 (B1)") {
            // The user may have brought something else forward since, and Brave has two windows.
            assertTrue("the move names no window: ${sent<WindowMoveMessage>()}", sent<WindowMoveMessage>().isEmpty())
        }
    }

    @Test
    fun w6ATapOnARunningAppOnlySwitchesToIt() {
        val brave = AppInfo("brave", "Brave", "browser", true, true, "k1", "a")
        start()
        receive(AppsStateMessage(true, listOf(brave)))
        vm.openApp(brave)
        knownIssue("W6 (B2)") {
            // It may have been closed since the list came: then the PC starts it, and nobody was asked.
            assertTrue("this may start it", sent<AppLaunchMessage>().isEmpty())
        }
    }
}
