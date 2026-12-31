package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.controls.ControlsPage
import com.pcremote.client.ui.controls.ControlsPage.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** M9.2: a command is for exactly the window that was picked, goes out once, and the page shows what the PC says afterwards. */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowActionTest {
    @get:Rule val main = MainDispatcherRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVINGROOM-PC", mockAuthRequired = true, mockApps = true, mockDesk = true,
        mockWindowList = true, mockWindowActions = true, mockTurns = Turns())
    private val store = ViewModelStore()
    private val scheduler get() = main.dispatcher.scheduler
    private val feedback = mutableListOf<String>()
    private val listening = CoroutineScope(main.dispatcher)
    private lateinit var vm: RemoteViewModel
    private val list get() = vm.uiState.value.windows
    private val picked get() = list.picked
    private val page get() = vm.uiState.value.controlsPage

    private val both = listOf("focus", "move")
    private val desk = DisplaysMessage(true, listOf(DisplayInfo("a", "Desk", primary = true), DisplayInfo("tv", "TV", x = 1920)))
    private val one = ListedWindow("r1", "Brave", "maximized", 1, "a", true, "k1", "Private title", listOf("brave"), both)
    private val two = ListedWindow("r2", "Brave", "normal", 2, "a", appIds = listOf("brave"), actions = both)
    private val note = ListedWindow("r3", "Notepad", "normal", null, "a", actions = both)
    private val vlc = ListedWindow("r4", "VLC", "normal", null, "tv", appIds = listOf("vlc"), actions = both)
    private val rows = listOf(one, two, note, vlc)
    private val brave = AppInfo("brave", "Brave", "browser", true, true, "k1", "a", true)
    private val player = AppInfo("vlc", "VLC", "player", true, true, "k2", "tv", true)

    private fun start() {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234"))) { emptyList() } as T
        }
        vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        vm.timerClockMs = { scheduler.currentTime }
        vm.clockMs = { scheduler.currentTime }
        listening.launch { vm.videoFeedback.collect { feedback += it } }
        scheduler.runCurrent()
        receive(desk)
        receive(AppsStateMessage(true, listOf(brave, player)))
    }

    @After
    fun end() {
        store.clear()
        listening.cancel()
    }

    private inline fun <reified T : ClientMessage> sent() = link.getSentMessages().filterIsInstance<T>()
    private val asked get() = sent<WindowListGetMessage>()
    private val commands get() = sent<WindowActionMessage>()

    private fun receive(message: ServerMessage) {
        link.simulateServerMessage(message)
        scheduler.runCurrent()
    }

    private fun pass(ms: Long) {
        scheduler.advanceTimeBy(ms)
        scheduler.runCurrent()
    }

    private fun run(what: () -> Unit) {
        what()
        scheduler.runCurrent()
    }

    private fun answer(windows: List<ListedWindow> = rows, result: String = "ok", partial: Boolean = false, act: Boolean = true) =
        receive(WindowListMessage(true, windows, asked.last().requestId, result, partial, act))

    private fun result(result: String, window: ListedWindow? = null) =
        receive(WindowResultMessage(commands.last().requestId, result, window))

    /** On the page of the second Brave window, which the PC has looked at again. */
    private fun pickTwo(current: ListedWindow = two) {
        run(vm::openWindows)
        run { vm.showWindowsByDisplay(true) }
        answer()
        run { vm.openWindow(two) }
        assertEquals("r2", asked.last().ref)
        answer(listOf(current.copy(ref = "n2")))
        assertEquals("n2", picked!!.window.ref)
    }

    @Test
    fun aLostCloseOnlyReadsTheSameWindowAndIgnoresALateReply() {
        start()
        val canClose = two.copy(actions = both + "close")
        pickTwo(canClose)
        run { vm.manageWindow("n2", "close") }
        run { vm.manageWindow("n2", "close") }
        pass(6_001)
        assertEquals("n2", asked.last().ref)
        result("gone")
        answer(listOf(canClose.copy(ref = "next")))
        assertTrue(picked!!.note!!.contains("unverified"))
        run { vm.manageWindow("n2", "close") }
        assertEquals(1, commands.size)
        assertEquals("next", picked!!.window.ref)
    }

    @Test
    fun oldOfferOrChangedSelectionNeverClosesAnotherWindow() {
        start()
        pickTwo()
        run { vm.manageWindow("n2", "close") }
        run { vm.manageWindow("n2", "maximize") }
        run { vm.openWindow(one) }
        answer(listOf(one.copy(ref = "next", actions = both + "close")))
        run { vm.manageWindow("n2", "close") }
        assertTrue(commands.isEmpty())
    }

    @Test
    fun closeResultsNeverClaimAnAppExited() {
        start()
        for ((result, message) in listOf("requested" to "Close requested", "gone" to "Window no longer listed",
            "unverified" to "Close unverified", "denied" to "Windows denied the close request")) {
            pickTwo(two.copy(actions = both + "close"))
            run { vm.manageWindow("n2", "close") }
            result(result)
            assertEquals(WINDOWS, page)
            assertTrue(feedback.last().startsWith(message))
            run(vm::closeControls)
        }
    }

    @Test
    fun theSecondOfTwoBraveWindowsComesForwardAndMoves() {
        start()
        run(vm::openWindows)
        answer()
        run { vm.openWindow(two) }
        assertTrue(picked!!.checking)
        run(vm::bringWindowForward) // it may be another window by now
        assertTrue(commands.isEmpty())
        answer(listOf(two.copy(ref = "n2")))
        run(vm::bringWindowForward)
        run(vm::bringWindowForward)
        assertEquals(listOf("n2" to "focus"), commands.map { it.ref to it.action })
        result("ok", two.copy(ref = "n3", front = true))
        assertEquals(listOf("Window in front"), feedback)
        run { vm.moveListedWindow(desk.displays[1]) }
        assertEquals("n3" to "tv", commands.last().ref to commands.last().displayId)
        result("ok", two.copy(ref = "n4", front = true, displayId = "tv"))
        assertEquals("Moved to TV · Normal", feedback.last())
        assertEquals("tv", picked!!.window.displayId)
        // The list behind it says the same, and it is asked for again on the way back.
        assertEquals(listOf(false, true), list.windows.take(2).map { it.front })
        val before = asked.size
        run(vm::controlsBack)
        assertEquals(WINDOWS, page)
        assertNull(picked)
        assertEquals(before + 1, asked.size)
        assertTrue(sent<WindowMoveMessage>().isEmpty()) // never the window in front instead
    }

    @Test
    fun aRefusedFocusAndAnOldSelectionGoBackToTheList() {
        for ((answer, said) in listOf("denied" to "Windows denied focus.", "expired" to "Selection expired.", "gone" to "Window gone.")) {
            if (!::vm.isInitialized) start()
            pickTwo()
            run(vm::bringWindowForward)
            result(answer, two.copy(ref = "n3").takeIf { answer == "denied" })
            assertEquals("$said Choose a window again.", feedback.last())
            assertEquals(WINDOWS, page)
            assertNull(picked)
        }
        assertEquals(3, commands.size) // none of them again
    }

    @Test
    fun whatTheSecondLookFindsDecides() {
        start()
        for ((result, said) in listOf("ok" to "Window gone.", "not_found" to "Selection expired.", "failed" to "The PC couldn’t check this window.")) {
            run(vm::openWindows)
            answer()
            run { vm.openWindow(two) }
            answer(emptyList(), result)
            assertEquals("$said Choose a window again.", feedback.last())
            assertEquals(WINDOWS, page)
        }
        run(vm::openWindows)
        answer()
        run { vm.openWindow(two) }
        pass(5_001)
        assertEquals("The PC didn’t answer. Choose a window again.", feedback.last())
        assertTrue(picked == null && commands.isEmpty())
    }

    @Test
    fun aBusyPcIsAskedAboutTheWindowAgainButNotForever() {
        start()
        run(vm::openWindows)
        answer()
        run { vm.openWindow(two) }
        repeat(2) {
            answer(emptyList(), "busy")
            pass(700)
            assertEquals("r2", asked.last().ref)
        }
        answer(emptyList(), "busy")
        assertNull(picked)
    }

    @Test
    fun aLostAnswerIsNeverSentAgain() {
        start()
        pickTwo()
        run { vm.moveListedWindow(desk.displays[1]) }
        val before = asked.size
        pass(6_001)
        assertTrue(picked!!.note!!.contains("didn’t answer") && picked!!.checking && !picked!!.acting)
        assertEquals("n2", asked.last().ref) // only a look at how it is now
        assertEquals(before + 1, asked.size)
        result("ok", two.copy(ref = "late", displayId = "tv"))
        assertEquals("n2", picked!!.window.ref) // too late to be believed
        answer(listOf(two.copy(ref = "n5", displayId = "tv")))
        assertEquals("tv", picked!!.window.displayId)
        assertTrue(picked!!.note != null && !picked!!.checking)
        assertEquals(1, commands.size)
        run(vm::bringWindowForward)
        assertNull(picked!!.note)
    }

    @Test
    fun aRefusalStaysOnThePageAndLooksAgain() {
        start()
        pickTwo()
        for (why in listOf("busy", "not_found", "unverified", "locked", "disabled", "something-new")) {
            run { vm.moveListedWindow(desk.displays[1]) }
            val before = asked.size
            result(why)
            assertEquals(before + 1, asked.size)
            answer(listOf(two.copy(ref = "n-$why")))
            assertTrue(why, picked!!.note != null && !picked!!.checking)
        }
        run { vm.moveListedWindow(desk.displays[1]) }
        val before = asked.size
        result("failed", two.copy(ref = "n9"))
        assertEquals(before, asked.size)
        assertTrue(picked!!.note!!.contains("didn’t do it") && picked!!.window.ref == "n9")
        assertTrue(feedback.isEmpty()) // nothing was claimed
    }

    @Test
    fun aListThatWasOnItsWayChangesNoSelection() {
        start()
        run(vm::openWindows)
        val old = asked.last()
        answer()
        run(vm::refreshWindows)
        val late = asked.last()
        run { vm.openWindow(two) }
        receive(WindowListMessage(true, rows.reversed(), late.requestId, "ok", canAct = true))
        receive(WindowListMessage(true, listOf(note), old.requestId, "ok", canAct = true))
        assertEquals("r2", picked!!.window.ref)
        answer(listOf(two.copy(ref = "n2")))
        pass(60_000)
        assertEquals("n2", picked!!.window.ref)
        val before = asked.size
        // The displays changed: only this window is looked at.
        receive(desk.copy(displays = desk.displays.take(1)))
        pass(400)
        assertEquals(before + 1, asked.size)
        assertEquals("n2", asked.last().ref)
    }

    @Test
    fun theSelectionEndsWithWhatItIsAbout() {
        start()
        val ends = listOf<Pair<String, () -> Unit>>(
            "lock" to { receive(LockStateMessage(true)); receive(LockStateMessage(false)) },
            "switch" to { receive(WindowListMessage(true, canAct = false)); receive(WindowListMessage(true, canAct = true)) },
            "background" to { run(vm::onAppBackground); run(vm::onAppForeground) },
            "session" to {
                link.simulateState(ConnectionState.Reconnecting(1))
                scheduler.runCurrent()
                link.simulateState(ConnectionState.Connected("LIVINGROOM-PC", "s2", true, windowList = true, windowActions = true, windows = true,
                    apps = true))
                scheduler.runCurrent()
            },
        )
        for ((why, end) in ends) {
            pickTwo()
            end()
            assertNull(why, picked)
            assertEquals(why, WINDOWS, page)
        }
        pickTwo()
        receive(DisplayChangePendingMessage(15))
        assertNull(picked)
        assertFalse(vm.uiState.value.isControlsSheetOpen)
    }

    @Test
    fun theOtherPhoneTakesOver() {
        start()
        pickTwo()
        run(vm::bringWindowForward)
        link.simulateTurn(true)
        scheduler.runCurrent()
        assertEquals(NOT_DONE, picked!!.note)
        result("ok", two.copy(ref = "n3", front = true))
        assertTrue(feedback.isEmpty())
        answer(listOf(two.copy(ref = "n4"))) // looking needs no turn
        run(vm::bringWindowForward)
        assertEquals(1, commands.size)
        assertFalse(picked!!.acting)
    }

    // -- from the apps ---------------------------------------------------------------------

    private fun openApps() {
        run(vm::openControls)
        run { vm.showControlsPage(APPS) }
        receive(AppsStateMessage(true, listOf(brave, player)))
        answer()
    }

    @Test
    fun theAppsPageCountsAndItsButtonLeadsToTheSameWindows() {
        start()
        openApps()
        assertEquals(mapOf("brave" to 2, "vlc" to 1), list.counts)
        run { vm.openAppWindows(brave) }
        assertEquals(APP_WINDOWS, page)
        assertEquals("brave", asked.last().appId)
        answer(listOf(one, two))
        assertEquals(mapOf("brave" to 2, "vlc" to 1), list.counts)
        run { vm.openWindow(two) }
        answer(listOf(two.copy(ref = "n2")))
        assertEquals(WINDOW, page)
        run(vm::controlsBack)
        assertEquals(APP_WINDOWS, page)
        assertEquals("brave", asked.last().appId)
        run(vm::controlsBack)
        assertEquals(APPS, page)
        assertNull(asked.last().appId)
        // One window: nothing to choose, and Back doesn't stop at a list of one.
        answer()
        run { vm.openAppWindows(player) }
        assertEquals(WINDOW, page)
        assertEquals("r4", asked.last().ref)
        run(vm::controlsBack)
        assertEquals(APPS, page)
        run(vm::controlsBack)
        assertEquals(HOME, page)
    }

    @Test
    fun aListOfOneIsSkippedOnlyWhenNothingIsMissing() {
        start()
        run(vm::openControls)
        run { vm.showControlsPage(APPS) }
        run { vm.openAppWindows(player) } // before the PC has listed anything
        assertEquals(APP_WINDOWS, page)
        answer(listOf(vlc), partial = true)
        assertEquals(APP_WINDOWS, page)
        run(vm::controlsBack)
        run { vm.openAppWindows(player) }
        answer(listOf(vlc))
        assertEquals(WINDOW, page)
        answer(emptyList())
        assertEquals("Window gone. Choose a window again.", feedback.last())
        assertEquals(APPS, page)
        run { vm.openAppWindows(player) }
        answer(emptyList())
        assertEquals(APP_WINDOWS, page)
        // The owner takes the app off the list.
        receive(AppsStateMessage(true, listOf(brave)))
        assertEquals(APPS, page)
        assertNull(list.app)
    }

    @Test
    fun w6ATapOnARunningAppOnlySwitchesToIt() {
        start()
        openApps()
        run { vm.openApp(player, "tv", start = false) }
        assertEquals(AppLaunchMessage(sent<AppLaunchMessage>().last().requestId, "vlc", false, "tv"), sent<AppLaunchMessage>().last())
        receive(AppResultMessage(sent<AppLaunchMessage>().last().requestId, "vlc", "closed"))
        assertEquals("Window gone. Nothing launched. Review the refreshed list.", vm.uiState.value.apps.problem)
        assertEquals(1, sent<AppLaunchMessage>().size)
        assertNull(asked.last().appId)
    }

    @Test
    fun w1TheChosenDisplayIsForTheAppThatWasTapped() {
        start()
        openApps()
        run { vm.openApp(player, "tv", start = false) }
        val id = { sent<AppLaunchMessage>().last().requestId }
        receive(AppResultMessage(id(), "vlc", "focused", "ok"))
        assertEquals("VLC is in front on TV", vm.uiState.value.apps.done)
        run { vm.openApp(player, "tv", start = false) }
        receive(AppResultMessage(id(), "vlc", "focused", "failed"))
        assertTrue(vm.uiState.value.apps.problem!!.contains("stayed where it was"))
        assertTrue(sent<WindowMoveMessage>().isEmpty() && commands.isEmpty()) // the PC did it, or nobody
        // A project and Sound settings have no window of their own to place.
        val sound = AppInfo("sound", "Sound settings", "sound", true)
        receive(AppsStateMessage(true, listOf(sound)))
        run { vm.openApp(sound, "tv") }
        assertEquals(AppLaunchMessage(id(), "sound"), sent<AppLaunchMessage>().last())
        receive(AppResultMessage(id(), "sound", "opened"))
        assertEquals("Sound settings opened on the PC", vm.uiState.value.apps.done)
    }

    @Test
    fun severalWindowsOfAFavoriteAreOfferedToChooseFrom() {
        start()
        run(vm::openControls)
        run { vm.openApp(brave) } // one tap, and it may start
        assertTrue(sent<AppLaunchMessage>().last().start)
        receive(AppResultMessage(sent<AppLaunchMessage>().last().requestId, "brave", "multiple"))
        assertEquals(APP_WINDOWS, page)
        assertNull(vm.uiState.value.apps.problem)
        answer(listOf(one, two))
        run(vm::controlsBack)
        assertEquals(HOME, page)
        // Without the list it is said, as before.
        receive(WindowListMessage(false))
        run { vm.openApp(brave) }
        receive(AppResultMessage(sent<AppLaunchMessage>().last().requestId, "brave", "multiple"))
        assertEquals(HOME, page)
        assertTrue(vm.uiState.value.apps.problem!!.contains("several windows"))
    }

    @Test
    fun anOlderPcGetsNothingNew() {
        link.mockWindowActions = null
        start()
        run(vm::openWindows)
        receive(WindowListMessage(true, listOf(one.copy(actions = emptyList())), asked.last().requestId, "ok"))
        assertNull(list.canAct)
        receive(AppsStateMessage(true, listOf(brave.copy(canSwitch = false))))
        run { vm.openApp(brave.copy(canSwitch = false), "tv", start = false) }
        assertEquals(AppLaunchMessage(sent<AppLaunchMessage>().last().requestId, "brave"), sent<AppLaunchMessage>().last())
    }
}
