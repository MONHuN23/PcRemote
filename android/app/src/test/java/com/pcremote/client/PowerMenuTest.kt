package com.pcremote.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.PowerTransition
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.PowerUiState
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.hostname
import com.pcremote.client.ui.power.PowerStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Power menu's way from the tap to the PC being gone and back. */
@OptIn(ExperimentalCoroutinesApi::class)
class PowerMenuTest {
    @get:Rule val main = MainDispatcherRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVINGROOM-PC", mockPower = PowerAction.entries)
    private val store = ViewModelStore()
    private val scheduler get() = main.dispatcher.scheduler
    private val feedback = mutableListOf<String>()
    private val listening = CoroutineScope(main.dispatcher)
    private lateinit var vm: RemoteViewModel
    private val state get() = vm.uiState.value

    private fun start() {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "192.0.2.7"))) { emptyList() } as T
        }
        vm = ViewModelProvider(store, factory)[RemoteViewModel::class.java]
        listening.launch { vm.videoFeedback.collect { feedback += it } }
        scheduler.runCurrent()
        assertTrue(state.connectionState is ConnectionState.Connected)
        link.clearSentMessages()
    }

    @After
    fun end() {
        store.clear()
        listening.cancel()
    }

    private fun receive(message: ServerMessage) {
        link.simulateServerMessage(message)
        scheduler.runCurrent()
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

    private val sent get() = link.getSentMessages().filterIsInstance<PowerMessage>().map { it.action }

    private fun shutDown() {
        vm.togglePowerMenu()
        vm.choosePower(PowerAction.SHUTDOWN)
        vm.confirmPower(true)
        scheduler.runCurrent()
    }

    @Test
    fun restartAndShutDownAskFirst() {
        start()
        for (action in listOf(PowerAction.RESTART, PowerAction.SHUTDOWN)) {
            vm.togglePowerMenu()
            assertTrue(state.power.menuOpen)
            vm.choosePower(action)
            assertEquals(PowerUiState(asking = action), state.power)
            vm.confirmPower(false)
            assertEquals(PowerUiState(), state.power)
        }
        assertTrue(sent.isEmpty())
        vm.confirmPower(true) // a second tap on a dialog that is closing
        assertTrue(sent.isEmpty())
        shutDown()
        assertEquals(listOf(PowerAction.SHUTDOWN), sent)
    }

    @Test
    fun shutDownIsOffOnlyOnceTheConnectionEnds() {
        start()
        shutDown()
        receive(PowerResultMessage("shutdown", "ok"))
        assertEquals(PowerStage.SHUTTING_DOWN, state.power.stage)
        lose()
        assertEquals(PowerStage.OFF, state.power.stage)
        assertEquals("LIVINGROOM-PC", state.hostname)
        scheduler.advanceTimeBy(300_000)
        assertEquals(PowerStage.OFF, state.power.stage)
        assertTrue(feedback.isEmpty())
        comeBack()
        assertNull(state.power.stage)
    }

    @Test
    fun shutDownThatAnAppStopsGivesTheRemoteBack() {
        start()
        shutDown()
        receive(PowerResultMessage("shutdown", "ok"))
        scheduler.advanceTimeBy(RemoteViewModel.POWER_WAIT_MS + 1)
        assertNull(state.power.stage)
        assertEquals(listOf("The PC is still on. An app may be waiting for you there."), feedback)
        assertTrue("clears transport power expectation when shutdown stays blocked", link.clearExpectedPowerCount > 0)
    }

    @Test
    fun unacknowledgedPowerCommandDoesNotAssumePcIsOffOnUnexpectedDrop() {
        start()
        shutDown()
        assertEquals(PowerStage.SHUTTING_DOWN, state.power.stage)
        // Drop BEFORE PowerResultMessage("shutdown", "ok") arrives -> never claim PC powered off!
        lose()
        assertNull(state.power.stage)
        assertEquals(ConnectionState.Reconnecting(1), state.connectionState)
    }

    @Test
    fun manualWindowsShutdownAndSleepUpdatePowerStageWithoutError() {
        start()
        link.simulatePowerOffline(PowerTransition.SHUTDOWN)
        scheduler.runCurrent()
        assertEquals(PowerStage.OFF, state.power.stage)
        assertEquals("LIVINGROOM-PC", state.hostname)
        assertNull(state.errorMessage)

        comeBack()
        link.simulatePowerOffline(PowerTransition.SLEEP)
        scheduler.runCurrent()
        assertEquals(PowerStage.ASLEEP, state.power.stage)
        assertNull(state.errorMessage)
    }

    @Test
    fun refusedCommandsSayWhy() {
        start()
        for ((result, message) in listOf(
            "failed" to "The PC didn’t shut down.",
            "other_users" to "Someone else is signed in too, so the PC has to be turned off there.",
        )) {
            shutDown()
            receive(PowerResultMessage("lock", "failed")) // not the answer to this one
            assertEquals(PowerStage.SHUTTING_DOWN, state.power.stage)
            receive(PowerResultMessage("shutdown", result))
            assertNull(state.power.stage)
            assertEquals(message, feedback.last())
        }
    }

    @Test
    fun lockLastsUntilThePcIsUnlocked() {
        start()
        vm.togglePowerMenu()
        vm.choosePower(PowerAction.LOCK)
        scheduler.runCurrent()
        assertEquals(listOf(PowerAction.LOCK), sent)
        receive(PowerResultMessage("lock", "ok"))
        receive(LockStateMessage(true))
        scheduler.advanceTimeBy(600_000)
        assertEquals(PowerStage.LOCKED, state.power.stage)
        assertTrue(feedback.isEmpty())
        receive(LockStateMessage(false))
        assertEquals(PowerUiState(), state.power)
    }

    @Test
    fun lockedAtThePcClosesTheMenuAndSurvivesAFailedCommand() {
        start()
        vm.togglePowerMenu()
        receive(LockStateMessage(true))
        assertEquals(PowerUiState(stage = PowerStage.LOCKED), state.power)
        lose() // only the network: nothing says that the PC is still locked
        assertNull(state.power.stage)
        comeBack()
        shutDown()
        receive(LockStateMessage(true))
        assertEquals(PowerStage.SHUTTING_DOWN, state.power.stage)
        receive(PowerResultMessage("shutdown", "failed"))
        assertEquals(PowerStage.LOCKED, state.power.stage)
    }

    @Test
    fun sleepAndRestart() {
        start()
        vm.choosePower(PowerAction.SLEEP)
        scheduler.runCurrent()
        receive(PowerResultMessage("sleep", "ok"))
        assertEquals(PowerStage.GOING_TO_SLEEP, state.power.stage)
        link.simulatePowerOffline(PowerTransition.SLEEP)
        scheduler.runCurrent()
        assertEquals(PowerStage.ASLEEP, state.power.stage)
        comeBack()
        vm.choosePower(PowerAction.RESTART)
        vm.confirmPower(true)
        scheduler.runCurrent()
        receive(PowerResultMessage("restart", "ok"))
        link.simulatePowerOffline(PowerTransition.RESTART)
        scheduler.runCurrent()
        assertEquals(PowerStage.RESTARTING, state.power.stage)
        assertEquals(ConnectionState.RestartWaiting, state.connectionState)
        vm.onAppBackground()
        vm.onAppForeground()
        scheduler.runCurrent()
        assertNull("the PC answered again", state.power.stage)
    }

    @Test
    fun reconnectButtonAndOtherPcsEndTheNotice() {
        start()
        for (leave in listOf({ vm.reconnect() }, { vm.disconnect() }, { vm.connectToHost("192.0.2.9") })) {
            shutDown()
            receive(PowerResultMessage("shutdown", "ok"))
            link.simulatePowerOffline(PowerTransition.SHUTDOWN)
            scheduler.runCurrent()
            assertEquals(PowerStage.OFF, state.power.stage)
            leave()
            scheduler.runCurrent()
            assertNull(state.power.stage)
            comeBack()
        }
    }

    @Test
    fun menuAndPanelsReplaceEachOther() {
        start()
        val panels = listOf(vm::setMediaSheetOpen, vm::setKeyboardSheetOpen, vm::setDisplaySheetOpen)
        for (open in panels) {
            open(true)
            vm.togglePowerMenu()
            assertTrue(state.power.menuOpen)
            assertFalse(state.isMediaSheetOpen || state.isKeyboardSheetOpen || state.isDisplaySheetOpen)
            open(true)
            assertFalse(state.power.menuOpen)
            open(false)
        }
        vm.togglePowerMenu()
        vm.togglePowerMenu()
        assertFalse(state.power.menuOpen)
        // A text field on the PC doesn't put the keyboard over the menu.
        vm.togglePowerMenu()
        receive(FocusMessage(true, FocusIntent.OPEN))
        assertFalse(state.isKeyboardSheetOpen)
        assertTrue(state.power.menuOpen)
        // The buttons that undo a display change stay reachable.
        receive(DisplayChangePendingMessage(15))
        assertFalse(state.power.menuOpen)
        vm.togglePowerMenu()
        assertFalse(state.power.menuOpen)
    }

    @Test
    fun wireFormat() {
        fun read(text: String) = ProtocolJson.decodeFromString(ServerMessage.serializer(), text)
        assertEquals("""{"type":"power","action":"shutdown"}""",
            ProtocolJson.encodeToString(ClientMessage.serializer(), PowerMessage(PowerAction.SHUTDOWN)))
        assertEquals(AuthOkMessage("s", power = listOf("lock", "hibernate")),
            read("""{"type":"auth_ok","session_id":"s","power":["lock","hibernate"]}"""))
        assertEquals(PowerResultMessage("sleep", "ok"), read("""{"type":"power_result","action":"sleep","result":"ok"}"""))
        assertEquals(LockStateMessage(true), read("""{"type":"lock_state","locked":true}"""))
        assertEquals(PowerAction.LOCK, PowerAction.of("lock"))
        assertNull(PowerAction.of("hibernate"))
    }
}
