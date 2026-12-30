package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.apps.AppsUiState
import com.pcremote.client.ui.controls.ControlsPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** M8.6: the phone shows the PC's approved apps, asks for one at a time and never asks twice. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppFavoritesTest {
    @get:Rule val main = MainDispatcherRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVINGROOM-PC", mockApps = true)
    private val saved = InMemorySettingsStore(AppSettings(lastHost = HOME))
    private val store = ViewModelStore()
    private val scheduler get() = main.dispatcher.scheduler
    private val feedback = mutableListOf<String>()
    private val listening = CoroutineScope(main.dispatcher)
    private lateinit var vm: RemoteViewModel
    private val apps get() = vm.uiState.value.apps

    private fun app(id: String, pin: Boolean = true, running: Boolean? = false) = AppInfo(id, id.uppercase(), "app", pin, running)
    private val five = listOf("a", "b", "c", "d", "e").map(::app)

    private fun start() {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(link, saved) { emptyList() } as T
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

    private val asked get() = link.getSentMessages().filterIsInstance<AppsGetMessage>()
    private val launches get() = link.getSentMessages().filterIsInstance<AppLaunchMessage>()

    private fun receive(message: ServerMessage) {
        link.simulateServerMessage(message)
        scheduler.runCurrent()
    }

    private fun list(apps: List<AppInfo> = five, allowed: Boolean = true) = receive(AppsStateMessage(allowed, apps))

    private fun answer(result: String) = launches.last().let { receive(AppResultMessage(it.requestId, it.id, result)) }

    private fun ready(apps: List<AppInfo> = five) {
        start()
        list(apps)
        link.clearSentMessages()
        feedback.clear()
    }

    private fun connect(host: String = HOME, session: String = link.mockSessionId + "+") {
        link.mockSessionId = session
        vm.connectToHost(host, 9876)
        scheduler.runCurrent()
    }

    private fun pin(vararg ids: String) {
        vm.setFavorites(ids.toList())
        scheduler.runCurrent()
    }

    private fun stored() = runBlocking { saved.settings.first().favorites }

    // -- wire ------------------------------------------------------------------------------

    @Test
    fun theWireIsTheOneOfTheContract() {
        fun json(message: ClientMessage) = ProtocolJson.encodeToString(message)
        fun read(text: String) = ProtocolJson.decodeFromString<ServerMessage>(text)
        assertEquals("""{"type":"apps_get","request_id":"q"}""", json(AppsGetMessage("q")))
        assertEquals("""{"type":"app_launch","request_id":"q","id":"a-1"}""", json(AppLaunchMessage("q", "a-1")))
        assertEquals(AppsStateMessage(true, listOf(AppInfo("a", "Brave", "browser", true, true), AppInfo("b", "Odd")), "q"),
            read("""{"type":"apps_state","request_id":"q","allowed":true,"new":1,"apps":[
                {"id":"a","name":"Brave","icon":"browser","pin":true,"running":true,"new":1},{"id":"b","name":"Odd"}]}"""))
        assertEquals(AppsStateMessage(false), read("""{"type":"apps_state","allowed":false,"apps":[]}"""))
        assertEquals(AppResultMessage("q", "a", "opened"),
            read("""{"type":"app_result","request_id":"q","id":"a","result":"opened"}"""))
        val hello = """{"type":"auth_ok","session_id":"s","screen_width":1,"screen_height":1,"hostname":"PC"%s}"""
        fun offer(extra: String) = (read(hello.format(extra)) as AuthOkMessage).apps
        assertNull(offer("")) // an older PC
        assertEquals(false, offer(""","apps":false"""))
        assertEquals(true, offer(""","apps":true"""))
    }

    // -- the list --------------------------------------------------------------------------

    @Test
    fun anOlderPcIsNeverAsked() {
        link.mockApps = null
        start()
        vm.showControlsPage(ControlsPage.APPS)
        vm.openApp(five[0])
        list() // not even an answer nobody asked for turns it on
        assertNull(apps.allowed)
        assertTrue(apps.apps.isEmpty() && asked.isEmpty() && launches.isEmpty())
    }

    @Test
    fun nothingOpensBeforeThisConnectionsList() {
        start()
        assertEquals(1, asked.size)
        vm.openApp(five[0])
        assertTrue(launches.isEmpty())
        list()
        link.simulateNetworkDrop()
        scheduler.runCurrent()
        assertNull(apps.allowed)
        connect()
        assertTrue(apps.apps.isEmpty() && !apps.loaded)
        vm.openApp(five[0])
        assertTrue(launches.isEmpty())
    }

    @Test
    fun aPcThatStopsAllowingItEmptiesTheList() {
        ready()
        list(emptyList(), allowed = false)
        assertEquals(false, apps.allowed)
        assertTrue(apps.apps.isEmpty())
        vm.openApp(five[0])
        assertTrue(launches.isEmpty())
        list()
        assertEquals(five, apps.apps)
    }

    @Test
    fun onlyAnAppOfTheListIsAskedFor() {
        ready()
        vm.openApp(app("gone"))
        assertTrue(launches.isEmpty())
    }

    // -- opening one -----------------------------------------------------------------------

    @Test
    fun aDoubleTapAsksOnce() {
        ready()
        vm.openApp(five[0])
        vm.openApp(five[0])
        vm.openApp(five[1])
        assertEquals("a", launches.single().id)
        assertEquals("a", apps.opening)
        answer("focused")
        assertNull(apps.opening)
        assertNull(apps.problem)
        assertEquals("A is in front on the PC", apps.done)
        assertTrue(feedback.isEmpty()) // the PC's screen shows it
        assertEquals(1, asked.size) // whether it runs now
        vm.openApp(five[0])
        assertEquals(2, launches.map { it.requestId }.toSet().size)
    }

    @Test
    fun anotherAnswerDoesNotEndTheWait() {
        ready()
        vm.openApp(five[0])
        receive(AppResultMessage("other", "a", "opened"))
        assertEquals("a", apps.opening)
        answer("opened")
        answer("failed") // late and double
        assertNull(apps.problem)
        assertEquals("A opened on the PC", apps.done)
        vm.openApp(five[1])
        assertNull(apps.done)
    }

    @Test
    fun everyRefusalSaysWhatToDo() {
        ready()
        val seen = mutableSetOf<String>()
        for (result in listOf("focus_denied", "multiple", "missing", "changed", "stale", "disabled", "locked", "admin", "busy",
            "failed", "unverified")) {
            vm.openApp(five[0])
            answer(result)
            assertTrue(result, seen.add(apps.problem!!))
            list()
        }
        assertEquals(11, launches.size)
        vm.openApp(five[0])
        answer("something_new")
        assertEquals("Windows couldn’t open A.", apps.problem)
        assertEquals(12, feedback.size) // Controls is closed: the screen says it
        vm.openControls()
        assertNull(apps.problem)
        list()
        vm.openApp(five[0])
        answer("failed")
        assertEquals(12, feedback.size) // the panel does
        assertEquals("Windows couldn’t open A.", apps.problem)
    }

    @Test
    fun withoutAnAnswerItOnlyAsksForTheList() {
        ready()
        vm.openApp(five[0])
        val late = launches.single()
        scheduler.advanceTimeBy(14_900)
        scheduler.runCurrent()
        assertEquals("a", apps.opening)
        scheduler.advanceTimeBy(200)
        scheduler.runCurrent()
        assertNull(apps.opening)
        assertTrue(apps.problem!!.contains("Look at its screen"))
        assertEquals(1, launches.size)
        assertEquals(1, asked.size)
        vm.openApp(five[0]) // not before the PC answered
        assertEquals(1, launches.size)
        list(five.map { it.copy(running = it.id == "a") })
        receive(AppResultMessage(late.requestId, "a", "opened")) // too late to matter
        vm.openApp(five[0])
        assertEquals(2, launches.size)
        assertNotEquals(late.requestId, launches[1].requestId)
    }

    @Test
    fun aLostConnectionIsNotFollowedByASecondTry() {
        ready()
        vm.openApp(five[0])
        link.simulateNetworkDrop()
        scheduler.runCurrent()
        assertNull(apps.opening)
        assertTrue(apps.problem!!.contains("Look at its screen"))
        connect()
        list()
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(1, launches.size)
        assertTrue(apps.problem!!.contains("Look at its screen")) // still there to read
        assertTrue(apps.canOpen)
    }

    @Test
    fun aDragEndsBeforeAnotherWindowComesForward() {
        ready()
        var releases = 0
        vm.resetPad = { releases++ }
        vm.openApp(five[0])
        assertTrue(releases > 0)
    }

    // -- favorites -------------------------------------------------------------------------

    @Test
    fun favoritesKeepTheirOrderAndTheirPc() {
        ready()
        pin("a", "b")
        pin("b", "a")
        assertEquals(listOf("b", "a"), apps.favorites.map { it.id })
        assertEquals(mapOf("LIVINGROOM-PC" to listOf("b", "a")), stored())
        link.mockHostname = "DESK-PC"
        connect("192.0.2.9")
        list(listOf(app("a"), app("x")))
        assertTrue(apps.favorites.isEmpty()) // the same ID on another PC is another app
        pin("x")
        link.mockHostname = "LIVINGROOM-PC"
        connect(HOME)
        list()
        assertEquals(listOf("b", "a"), apps.favorites.map { it.id })
        assertEquals(setOf("LIVINGROOM-PC", "DESK-PC"), stored().keys)
        pin()
        assertEquals(setOf("DESK-PC"), stored().keys)
    }

    @Test
    fun onlyFourAndOnlyThoseThePcAllows() {
        ready(five.map { it.copy(pin = it.id != "b") })
        pin("a", "b", "c", "d", "e")
        assertEquals(listOf("a", "b", "c", "d"), stored().values.single())
        assertEquals(listOf("a", "c", "d"), apps.favorites.map { it.id })
        assertEquals(3, apps.pinned)
        pin("a", "c", "d", "e")
        assertEquals(listOf("a", "c", "d", "e"), stored().values.single())
    }

    @Test
    fun anAppRemovedOnThePcFreesItsPlace() {
        ready()
        pin("a", "b", "c", "d")
        list(five.filter { it.id != "b" })
        assertEquals(listOf("a", "c", "d"), apps.favorites.map { it.id })
        assertTrue(apps.hidden.isEmpty())
        pin("a", "c", "d", "e")
        assertEquals(listOf("a", "c", "d", "e"), stored().values.single())
    }

    @Test
    fun aFavoriteThatIsNotForTailscaleWaitsAtHome() = runBlocking<Unit> {
        saved.saveRemote(RemoteEndpoint("100.101.102.103", 9876, "1234", "100.101.102.103", "LIVINGROOM-PC"))
        link.mockAuthRequired = true
        start()
        connect("100.101.102.103")
        assertTrue(apps.remote)
        saved.saveFavorites("LIVINGROOM-PC", listOf("a", "b", "c"))
        scheduler.runCurrent()
        pin() // the list isn't there yet: nothing may be dropped
        assertEquals(listOf("a", "b", "c"), stored().values.single())
        list(listOf(app("a"), app("c"), app("e")))
        assertEquals(listOf("a", "c"), apps.favorites.map { it.id })
        assertEquals(listOf("b"), apps.hidden)
        assertEquals(3, apps.pinned)
        pin("c", "a")
        assertEquals(listOf("c", "b", "a"), stored().values.single())
        pin("a")
        assertEquals(listOf("a", "b"), stored().values.single())
        pin("a", "e")
        assertEquals(listOf("a", "b", "e"), stored().values.single())
    }

    @Test
    fun hiddenFavoritesNeverPushOutVisibleOnes() {
        val state = AppsUiState(true, listOf(app("a"), app("x")), loaded = true, pins = listOf("a", "b", "c", "d"), remote = true)
        assertEquals(4, state.pinned)
        assertEquals(listOf("b", "c", "d"), state.pinsWith(emptyList()))
        assertEquals(listOf("x", "b", "c", "d"), state.pinsWith(listOf("x")))
    }

    @Test
    fun onlyTheEightLastPcsAreRemembered() = runBlocking<Unit> {
        for (pc in 1..9) saved.saveFavorites("PC$pc", listOf("a"))
        saved.saveFavorites("PC2", listOf("b"))
        saved.saveFavorites("PC10", listOf("a"))
        assertEquals(listOf("PC4", "PC5", "PC6", "PC7", "PC8", "PC9", "PC2", "PC10"), stored().keys.toList())
    }

    // -- the pages -------------------------------------------------------------------------

    @Test
    fun backGoesOnePageUp() {
        ready()
        vm.openControls()
        assertEquals(1, asked.size)
        vm.showControlsPage(ControlsPage.APPS)
        assertEquals(2, asked.size)
        vm.showControlsPage(ControlsPage.FAVORITES)
        vm.controlsBack()
        assertEquals(ControlsPage.APPS, vm.uiState.value.controlsPage)
        vm.controlsBack()
        assertEquals(ControlsPage.HOME, vm.uiState.value.controlsPage)
        vm.controlsBack()
        assertFalse(vm.uiState.value.isControlsSheetOpen)
    }

    private companion object {
        const val HOME = "192.0.2.7"
    }
}
