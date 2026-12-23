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
}
