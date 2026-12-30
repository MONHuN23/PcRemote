package com.pcremote.client

import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ConfirmDisplayChangeMessage
import com.pcremote.client.protocol.DisplayChangePendingMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.ui.RemoteViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import com.pcremote.client.protocol.GetDisplaysMessage
import com.pcremote.client.ui.display.displayResultHint

/** FE-05 and FE-18: Keep / Revert must stay usable while a display change is pending. */
@OptIn(ExperimentalCoroutinesApi::class)
class DisplaySwitchAuditTest {
    @get:Rule val main = MainDispatcherRule()

    private val list = DisplaysMessage(true, listOf(DisplayInfo("a", "A", cursor = true), DisplayInfo("b", "B")))
    private val link = LoopbackMockTransport()
    private lateinit var vm: RemoteViewModel
    private val pending get() = vm.uiState.value.displays.pendingRevertSeconds

    private fun run() = main.dispatcher.scheduler.runCurrent()
    private fun receive(vararg messages: com.pcremote.client.protocol.ServerMessage) {
        messages.forEach { link.simulateServerMessage(it) }
        run()
    }

    @Before
    fun connect() {
        vm = RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() }
        vm.clockMs = { main.dispatcher.scheduler.currentTime }
        run()
        receive(list)
        link.clearSentMessages()
    }

    @Test
    fun secondTapIsNotSentAndKeepStillWorks() { // FE-05
        assertTrue(vm.switchDisplays("only", "b"))
        assertFalse(vm.switchDisplays("only", "b"))
        receive(DisplayChangePendingMessage(15), list.copy(result = "pending"), list.copy(result = "busy"))
        assertEquals(15, pending)
        link.clearSentMessages()
        vm.confirmDisplayChange(true)
        assertEquals(listOf(ConfirmDisplayChangeMessage(true)), link.getSentMessages())
        receive(list.copy(result = "confirmed"))
        assertNull(pending)
        assertTrue(vm.switchDisplays("extend_all"))
    }

    @Test
    fun refusedChangeAllowsAnotherTry() { // FE-05
        assertTrue(vm.switchDisplays("only", "b"))
        receive(list.copy(result = "rejected"))
        assertTrue(vm.switchDisplays("only", "b"))
    }

    @Test
    fun unrelatedFailureKeepsTheCountdown() { // FE-18
        receive(DisplayChangePendingMessage(15), DisplaysMessage(false, result = "failed"))
        assertEquals(15, pending)
    }

    @Test
    fun pendingClosesSettingsAndTheSheetCannotBeClosed() { // FE-18
        vm.openSettingsSheet()
        receive(DisplayChangePendingMessage(15))
        assertFalse(vm.uiState.value.isSettingsSheetOpen)
        vm.setDisplaySheetOpen(false)
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        receive(list.copy(result = "reverted"))
        vm.setDisplaySheetOpen(false)
        assertFalse(vm.uiState.value.isDisplaySheetOpen)
    }

    @Test
    fun connectionLossEndsTheCountdown() { // FE-18
        receive(DisplayChangePendingMessage(15))
        link.simulateNetworkDrop()
        run()
        assertNull(pending)
    }

    // ---- M8.2c: the PC's own deadline, and what it says afterwards --------------------------

    private val state get() = vm.uiState.value.displays
    private val hint get() = displayResultHint(state.lastResult, state.lastDetail, state.lastAction)
    private fun pass(ms: Long) {
        main.dispatcher.scheduler.advanceTimeBy(ms)
        run()
    }

    @Test
    fun countdownFollowsThePcsDeadlineAndWaitsForItsAnswer() {
        receive(DisplayChangePendingMessage(9, remainingMs = 8_400))
        assertEquals(9, pending)
        pass(400)
        assertEquals(8, pending)
        pass(7_000)
        assertEquals(1, pending)
        pass(1_000)
        assertEquals(0, pending) // time is up: only the PC knows how it went
        link.clearSentMessages()
        vm.confirmDisplayChange(true)
        assertTrue(link.getSentMessages().isEmpty())
        pass(5_000)
        assertEquals(0, pending)
        receive(list.copy(result = "reverted"))
        assertNull(pending)
        assertEquals("Back to the previous display setup.", hint)
    }

    @Test
    fun sleepingPhoneDoesNotStretchTheCountdown() {
        var asleep = 0L
        vm.clockMs = { main.dispatcher.scheduler.currentTime + asleep }
        receive(DisplayChangePendingMessage(15, remainingMs = 15_000))
        asleep = 12_000
        pass(1_000)
        assertEquals(2, pending)
    }

    @Test
    fun oneAnswerIsSentAndTheFirstOneCounts() {
        receive(DisplayChangePendingMessage(15), list.copy(result = "pending"))
        assertTrue(state.pendingListed)
        vm.confirmDisplayChange(true)
        vm.confirmDisplayChange(false)
        assertEquals(listOf(ConfirmDisplayChangeMessage(true)), link.getSentMessages())
        assertEquals(true, state.pendingAnswer)
        receive(list) // a plain list is not the outcome
        assertEquals(true, state.pendingAnswer)
        receive(list.copy(result = "confirmed", changeDetail = "temporary"))
        assertNull(pending)
        assertNull(state.pendingAnswer)
        assertEquals("temporary", state.note)
        assertEquals("Windows could not save. Temporary layout only.", hint)
        receive(list) // the PC no longer mentions it
        assertNull(state.note)
    }

    @Test
    fun failedUndoEndsTheCountdownAndStaysMarked() {
        for (detail in listOf("not_restored", "unverified")) {
            receive(DisplayChangePendingMessage(15))
            assertNull(state.note)
            vm.confirmDisplayChange(false)
            receive(list.copy(result = "failed", changeDetail = detail))
            assertNull(pending)
            assertEquals(detail, state.note)
            assertTrue(hint!!.contains("Check the picture"))
            receive(list.copy(changeDetail = detail))
            assertEquals(detail, state.note)
        }
        // the PC finished after all
        receive(list.copy(result = "reverted"))
        assertNull(state.note)
        // even when it can't list its displays
        receive(DisplayChangePendingMessage(15), DisplaysMessage(false, result = "failed", changeDetail = "unverified"))
        assertNull(pending)
        assertEquals("unverified", state.note)
        assertEquals(2, state.displays.size)
    }

    @Test
    fun keepThatCameTooLateIsNotCalledSaved() {
        receive(DisplayChangePendingMessage(15))
        vm.confirmDisplayChange(true)
        receive(list.copy(result = "reverted", changeDetail = "expired"))
        assertTrue(hint!!.contains("too late"))

        // An older PC: it went back just before Keep arrived, then finds nothing to confirm.
        receive(DisplayChangePendingMessage(15))
        vm.confirmDisplayChange(true)
        receive(list.copy(result = "reverted"))
        val shown = state.resultCount
        assertTrue(hint!!.contains("too late"))
        receive(list.copy(result = "no_change"))
        assertTrue(hint!!.contains("too late"))
        assertEquals(shown, state.resultCount)

        // That answer belongs to the old change only.
        assertTrue(vm.switchDisplays("extend_all"))
        receive(list.copy(result = "no_change"))
        assertEquals("Windows changed nothing. A connected screen can still be off.", hint)
    }

    @Test
    fun screensThatChangedAreExplained() {
        receive(DisplayChangePendingMessage(15))
        vm.confirmDisplayChange(true)
        receive(list.copy(result = "reverted", changeDetail = "screens_changed"))
        assertTrue(hint!!.contains("screens changed"))
    }

    @Test
    fun silentPcIsReportedAsUnknownAndAskedAgain() {
        receive(DisplayChangePendingMessage(15))
        vm.confirmDisplayChange(true)
        link.clearSentMessages()
        pass(15_000 + RemoteViewModel.DISPLAY_OUTCOME_TIMEOUT_MS)
        assertNull(pending)
        assertEquals("unverified", state.note)
        assertEquals(1, link.getSentMessages().count { it is GetDisplaysMessage })
        receive(list)
        assertNull(state.note)

        assertTrue(vm.switchDisplays("only", "b"))
        assertEquals("only", state.switching)
        pass(RemoteViewModel.DISPLAY_CHANGE_TIMEOUT_MS)
        assertNull(state.switching)
        assertEquals("unverified", state.note)
    }

    @Test
    fun answeredChangeNeverTimesOutLater() {
        assertTrue(vm.switchDisplays("only", "b"))
        receive(DisplayChangePendingMessage(15), list.copy(result = "pending"), list.copy(result = "confirmed"))
        pass(120_000)
        assertNull(state.note)
        assertEquals("Display setup kept.", hint)
    }
}
