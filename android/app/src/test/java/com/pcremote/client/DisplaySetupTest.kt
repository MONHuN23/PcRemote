package com.pcremote.client

import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.display.DisplayPage
import com.pcremote.client.ui.display.DisplaySetupLink
import com.pcremote.client.ui.display.displayResultHint
import com.pcremote.client.ui.display.profileProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** M8.7: displays that are off, and profiles, without a screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class DisplaySetupTest {
    @get:Rule val main = MainDispatcherRule()

    private val desk = listOf(DisplayDesk.left, DisplayDesk.main)
    private val link = LoopbackMockTransport(mockDisplaySetup = true)
    private lateinit var vm: RemoteViewModel
    private lateinit var watch: CoroutineScope
    private val said = mutableListOf<String>()
    private val state get() = vm.uiState.value.displaySetup
    private val displays get() = vm.uiState.value.displays
    private val hint get() = displayResultHint(displays.lastResult, displays.lastDetail, displays.lastAction)

    private inline fun <reified T> sent() = link.getSentMessages().filterIsInstance<T>()
    private fun run() = main.dispatcher.scheduler.runCurrent()
    private fun pass(ms: Long) {
        main.dispatcher.scheduler.advanceTimeBy(ms)
        run()
    }

    private fun receive(vararg messages: ServerMessage) {
        messages.forEach { link.simulateServerMessage(it) }
        run()
    }

    private fun answer(message: DisplaySetupMessage) {
        receive(message)
        link.clearSentMessages()
    }

    private fun looked(on: List<DisplayInfo> = desk, revision: String = "r1") =
        answer(DisplayDesk.setup(sent<DisplaySetupGetMessage>().last().requestId, on, revision = revision))

    private fun open() {
        vm.setDisplaySheetOpen(true)
        run()
        looked()
    }

    @Before
    fun connect() {
        vm = RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() }
        vm.clockMs = { main.dispatcher.scheduler.currentTime }
        watch = CoroutineScope(main.dispatcher)
        watch.launch { vm.videoFeedback.collect { said += it } }
        run()
        receive(DisplayDesk.displays(desk))
    }

    @After
    fun stop() = watch.cancel()

    @Test
    fun thePcIsAskedWhenThePanelOpensAndNeverOtherwise() {
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty()) // connecting doesn't ask
        open()
        assertTrue(state.ready)
        assertEquals(listOf("tv"), state.off.map { it.id })
        assertEquals("Desktop", state.activeProfile?.name)

        vm.jumpToDisplay("left")
        vm.setDisplayLock("left", true)
        receive(DisplayDesk.displays(desk, "ok"))
        vm.openDisplayProfiles()
        vm.displaysBack()
        pass(120_000)
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty())

        vm.refreshDisplays()
        assertEquals(1, sent<DisplaySetupGetMessage>().size)
    }

    @Test
    fun anOlderPcIsAskedNothingNew() {
        link.mockDisplaySetup = false
        link.mockSessionId = "older"
        link.connect("10.0.0.2", 9876, null)
        run()
        receive(DisplayDesk.displays(desk))
        vm.setDisplaySheetOpen(true)
        vm.openDisplayProfiles("desktop")
        assertEquals(DisplayPage.DISPLAYS, state.page)
        assertFalse(vm.switchDisplays("enable", "tv"))
        assertFalse(vm.switchDisplays("profile", "desktop"))
        vm.saveProfile("Desk", null, null, true)
        vm.deleteProfile("desktop")
        run()
        assertTrue(link.getSentMessages().none {
            it is DisplaySetupGetMessage || it is DisplayProfileSaveMessage || it is DisplayProfileDeleteMessage ||
                it is SetDisplayConfigMessage
        })
        assertTrue(vm.switchDisplays("extend_all")) // as before
        assertEquals(SetDisplayConfigMessage("extend_all"), sent<SetDisplayConfigMessage>().single())
    }

    @Test
    fun aChangeNamesWhatTheUserSawAndIsSentOnce() {
        vm.setDisplaySheetOpen(true)
        assertFalse(vm.switchDisplays("enable", "tv")) // the PC hasn't answered yet
        run()
        looked()
        assertTrue(vm.switchDisplays("enable", "tv"))
        assertFalse(vm.switchDisplays("enable", "tv"))
        assertFalse(vm.switchDisplays("profile", "cinema"))
        assertEquals(listOf(SetDisplayConfigMessage("enable", "tv", "r1")), sent<SetDisplayConfigMessage>())

        // Somebody moved the displays: nothing is repeated, the new list is loaded instead.
        link.clearSentMessages()
        receive(DisplayDesk.displays(desk, "stale"))
        assertEquals("The displays changed in the meantime. Look at the list, then try again.", hint)
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        assertFalse(state.ready)
        looked(revision = "r2")
        assertTrue(vm.switchDisplays("profile", "cinema"))
        assertEquals(listOf(SetDisplayConfigMessage("profile", "cinema", "r2")), sent<SetDisplayConfigMessage>())
    }

    @Test
    fun aTrialSaysWhatKeepSavesAndTheSetupIsReadAfterwards() {
        open()
        vm.openDisplayProfiles()
        vm.previewProfile("all")
        assertEquals("all", state.previewed?.id)
        assertTrue(vm.switchDisplays("profile", "all", "tv"))
        assertNull(state.preview)
        assertEquals(listOf(SetDisplayConfigMessage("profile", "all", "r1", "tv")), sent<SetDisplayConfigMessage>())
        link.clearSentMessages()
        receive(DisplayChangePendingMessage(15, 15_000),
            DisplayDesk.displays(DisplayDesk.screens, "pending").copy(changeDetail = "adjusted"))
        assertEquals("All displays", displays.newDefaultFor)
        assertEquals("pending" to "adjusted", displays.lastResult to displays.lastDetail)
        assertNull(hint)
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty()) // not in the middle of it
        assertEquals(DisplayPage.PROFILES, state.page)
        vm.confirmDisplayChange(true)
        receive(DisplayDesk.displays(DisplayDesk.screens, "confirmed"))
        assertNull(displays.newDefaultFor)
        assertEquals("Display setup kept.", hint)
        assertEquals(1, sent<DisplaySetupGetMessage>().size)
        assertEquals(DisplayPage.PROFILES, state.page) // where the user was
    }

    @Test
    fun onlyANewDefaultIsSavedWithoutATrial() {
        open()
        assertTrue(vm.switchDisplays("profile", "desktop", "left"))
        receive(DisplayDesk.displays(desk, "ok"))
        assertNull(displays.switching)
        assertEquals("Default primary display saved.", hint)
        looked()
        assertTrue(vm.switchDisplays("profile", "desktop"))
        receive(DisplayDesk.displays(desk, "ok")) // a jump's answer: the change is still on its way
        assertEquals("profile", displays.switching)
        assertNull(hint)
        receive(DisplayDesk.displays(desk, "no_change"))
        assertNull(displays.switching)
        assertEquals("This layout is already on.", hint)
    }

    @Test
    fun profilesAreSavedAndDeletedOnceEach() {
        open()
        vm.saveProfile("Desk", null, "left", true)
        vm.saveProfile("Desk", null, "left", true)
        vm.refreshDisplaySetup() // the answer brings it anyway
        val save = sent<DisplayProfileSaveMessage>().single()
        assertEquals(DisplayProfileSaveMessage(save.requestId, "r1", "Desk", null, "left", true), save)
        assertTrue(state.saving && !state.ready)
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty())
        assertFalse(vm.switchDisplays("profile", "all"))

        receive(DisplayDesk.setup("somebody-else", desk, result = "ok"))
        assertTrue(state.saving)
        answer(DisplayDesk.setup(save.requestId, desk, revision = "r2", result = "ok"))
        assertEquals(listOf("Profile saved."), said)
        vm.deleteProfile("cinema")
        val delete = sent<DisplayProfileDeleteMessage>().single()
        assertEquals("cinema", delete.id)
        answer(DisplayDesk.setup(delete.requestId, desk, profiles = listOf(DisplayDesk.all), result = "ok"))
        assertEquals("Profile deleted.", said.last())
        assertEquals(listOf("all"), state.profiles.map { it.id })
    }

    @Test
    fun aRefusedSaveSaysWhy() {
        open()
        for ((result, text) in listOf(
            "stale" to "The displays changed in the meantime. Look at the list, then try again.",
            "name_taken" to "Choose a unique profile name.",
            "limit" to "There is no room for another profile. Delete one first.",
            "ambiguous" to "This layout can’t be saved: a display is mirrored or can’t be told apart from another.",
            "from_the_future" to "The PC couldn’t save that.",
        )) {
            vm.saveProfile("Desk", "desktop", null, false)
            answer(DisplayDesk.setup(sent<DisplayProfileSaveMessage>().single().requestId, desk, result = result))
            assertEquals(text, said.last())
            assertTrue(state.ready)
        }
    }

    @Test
    fun aLostAnswerOnlyLeadsToAnotherLook() {
        open()
        vm.saveProfile("Desk", null, null, true)
        val lost = sent<DisplayProfileSaveMessage>().single().requestId
        pass(DisplaySetupLink.ANSWER_WAIT_MS)
        assertEquals(listOf(DisplaySetupLink.NO_ANSWER), said)
        assertEquals(1, sent<DisplayProfileSaveMessage>().size)
        assertEquals(1, sent<DisplaySetupGetMessage>().size)
        receive(DisplayDesk.setup(lost, desk, revision = "old", result = "ok")) // too late to be the news
        assertEquals("r1", state.setup?.revision)
        looked(revision = "r3")
        assertEquals("r3", state.setup?.revision)
        vm.refreshDisplaySetup()
        pass(DisplaySetupLink.ANSWER_WAIT_MS)
        assertFalse(state.loading)
        assertEquals(1, sent<DisplaySetupGetMessage>().size) // no endless asking
    }

    @Test
    fun aNewConnectionForgetsTheOldPcsDisplays() {
        open()
        vm.openDisplayProfiles("desktop")
        link.simulateNetworkDrop()
        run()
        assertNull(state.setup)
        assertFalse(state.offered)
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        link.clearSentMessages()
        link.mockSessionId = "again"
        link.connect("10.0.0.2", 9876, null)
        run()
        assertTrue(state.offered)
        assertNull(state.preview)
        assertEquals(1, sent<DisplaySetupGetMessage>().size) // the panel is still open
        assertFalse(state.ready)
    }

    @Test
    fun anUnverifiedLayoutLeadsToThePageWithTheWayOut() {
        open()
        vm.openDisplayProfiles()
        assertTrue(vm.switchDisplays("profile", "cinema"))
        receive(DisplayDesk.displays(emptyList(), "failed").copy(changeDetail = "unverified"))
        assertEquals(DisplayPage.DISPLAYS, state.page)
        assertEquals(DisplayChangeDetail.UNVERIFIED, displays.note)
        looked()
        vm.openDisplayProfiles()
        assertTrue(vm.switchDisplays("profile", "cinema"))
        pass(RemoteViewModel.DISPLAY_CHANGE_TIMEOUT_MS)
        assertEquals(DisplayPage.DISPLAYS, state.page)
    }

    @Test
    fun backGoesOnePageUpAndTheDesktopShortcutOpensThePreview() {
        vm.openControls()
        vm.openDesktopFromControls()
        run()
        assertEquals(DisplayPage.PROFILES, state.page)
        assertNull(state.previewed) // nothing to look at before the PC has answered
        assertEquals(2, sent<DisplaySetupGetMessage>().size)
        looked()
        assertEquals("desktop", state.previewed?.id)
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        // F-04: Cancelling or pressing Back from a Controls -> Presets preview returns straight to Controls.
        vm.displaysBack()
        assertTrue(vm.uiState.value.isControlsSheetOpen)
        assertFalse(vm.uiState.value.isDisplaySheetOpen)
        open()
        assertEquals(DisplayPage.DISPLAYS, state.page)
        vm.openDisplayProfiles()
        assertEquals(DisplayPage.PROFILES, state.page)
        vm.displaysBack()
        assertEquals(DisplayPage.DISPLAYS, state.page)
        vm.displaysBack()
        assertFalse(vm.uiState.value.isDisplaySheetOpen || vm.uiState.value.isControlsSheetOpen)
    }

    @Test
    fun aProfileThatCannotBeUsedSaysWhich() {
        val lost = DisplayDesk.cinema.copy(state = "missing", displays = emptyList(), primary = null, missing = listOf("Living room"))
        assertEquals("Not connected, or on another port now: Living room", profileProblem(lost))
        assertEquals("Can’t be told apart from another display: LG", profileProblem(lost.copy(state = "ambiguous", missing = listOf("LG"))))
        assertEquals("The graphics card can’t show all of its displays together.", profileProblem(lost.copy(state = "from_the_future")))
        assertNull(profileProblem(DisplayDesk.all.copy(missing = listOf("LG 2"))))
    }

    @Test
    fun aBrokenPcCannotOverloadThePanel() {
        val real = DisplayDesk.setup("d1", desk)
        assertEquals(real, real.bounded())
        val wild = DisplayDesk.desktop.copy(displays = listOf(ProfilePlace("main", 0, 0, Int.MAX_VALUE, 1)))
        val shown = real.copy(
            targets = List(100) { real.targets[0].copy(id = "t$it", name = "n".repeat(9999)) },
            profiles = listOf(wild) + List(100) { DisplayDesk.cinema.copy(id = "p$it", missing = List(100) { "m".repeat(9999) }) } + wild,
        ).bounded() as DisplaySetupMessage
        assertEquals(16, shown.targets.size)
        assertEquals(256, shown.targets[0].name.length)
        assertEquals(13, shown.profiles.size)
        assertFalse(shown.profiles[0].ready)
        assertEquals(16 to 256, shown.profiles[1].missing.size to shown.profiles[1].missing[0].length)
    }
}
