package com.pcremote.client

import com.pcremote.client.data.*
import com.pcremote.client.data.transport.*
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.power.PowerStage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M9.7: what the app does around the three attempts. The attempts themselves are counted in [TransportTest]. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectionCycleTest {
    @get:Rule
    val main = MainDispatcherRule()

    private fun run() = main.dispatcher.scheduler.runCurrent()

    private val home = AppSettings(lastHost = "192.168.1.5", lastHostname = "TV-PC", savedPin = "1111")
    private val moved = DiscoveredHost("192.168.1.9", 9876, "TV-PC", true)
    private val store = InMemorySettingsStore(home)
    private val link = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "1111", mockHostname = "TV-PC",
        mockPower = PowerAction.entries).apply { mockSilent = true }
    private var scans = 0

    private fun start(find: suspend () -> List<DiscoveredHost> = { emptyList() }) =
        RemoteViewModel(link, store) { scans++; find() }.also { run() }

    private fun state(state: ConnectionState) {
        link.simulateState(state)
        run()
    }

    @Test
    fun cancelKeepsThePairingAndSearchesNothing() {
        val vm = start()
        assertEquals(ConnectionState.Connecting(1), vm.uiState.value.connectionState)
        for (stage in listOf(ConnectionState.Connecting(1), ConnectionState.Authenticating("TV-PC", 2), ConnectionState.Reconnecting(3))) {
            state(stage)
            vm.disconnect()
            run()
            assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
            vm.onAppBackground()
            vm.onAppForeground()
            vm.onNetworkAvailable()
            vm.onVpnAvailable()
            run()
            assertEquals(ConnectionState.Disconnected, link.connectionState.value)
        }
        assertEquals(1, link.connectCount)
        assertEquals(0, scans)
        assertEquals(home, store.current)
        assertEquals("192.168.1.5", vm.uiState.value.currentHost)

        link.mockSilent = false
        vm.reconnect()
        run()
        assertTrue("with the PIN that was kept", vm.uiState.value.connectionState is ConnectionState.Connected)
    }

    @Test
    fun closingTheSheetIsNotCancel() {
        val vm = start()
        vm.openConnectionSheet()
        vm.dismissConnectionSheet()
        run()
        assertEquals(ConnectionState.Connecting(1), vm.uiState.value.connectionState)
        assertFalse(vm.uiState.value.isConnectionSheetOpen)
    }

    @Test
    fun retryStartsOneCycleHoweverOftenItIsTapped() {
        val vm = start()
        state(ConnectionState.Unreachable)
        assertEquals(RemoteViewModel.UNREACHABLE, vm.uiState.value.errorMessage)
        assertFalse("the pad tells it", vm.uiState.value.isConnectionSheetOpen)
        repeat(3) { vm.reconnect() }
        run()
        assertEquals(2, link.connectCount)
        assertEquals(ConnectionState.Connecting(1), vm.uiState.value.connectionState)
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun aMovedPcIsOfferedOnceAlsoWithANewPort() {
        val vm = start { listOf(moved.copy(host = "192.168.1.5", port = 9880)) }
        state(ConnectionState.Unreachable)
        assertEquals(1, scans)
        assertEquals(9880, vm.uiState.value.movedHost?.port)
        assertEquals("nothing is dialed by itself", 1, link.connectCount)
        link.mockSilent = false
        vm.connectToHost("192.168.1.5", 9880)
        run()
        assertNull("the PIN stays with the old address", link.lastConnectedPin)
        assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)
        assertNull(vm.uiState.value.movedHost)
    }

    @Test
    fun aSearchThatEndsTooLateOffersNothing() {
        val endings = listOf<Pair<String, (RemoteViewModel) -> Unit>>(
            "retry" to { it.reconnect() },
            "cancelled retry" to { it.reconnect(); it.disconnect() },
            "disconnect" to { it.disconnect() },
            "another PC" to { it.connectToHost("192.168.1.77") },
            "forget" to { it.forgetPc("192.168.1.5", 9876) },
        )
        for ((name, end) in endings) {
            val answer = CompletableDeferred<List<DiscoveredHost>>()
            val vm = RemoteViewModel(link, InMemorySettingsStore(home)) { answer.await() }
            run()
            state(ConnectionState.Unreachable)
            end(vm)
            run()
            answer.complete(listOf(moved))
            run()
            assertNull(name, vm.uiState.value.movedHost)
            assertFalse(name, vm.uiState.value.isConnectionSheetOpen)
        }
    }

    @Test
    fun aRetryDropsTheOldOffer() {
        val vm = start { listOf(moved) }
        state(ConnectionState.Unreachable)
        assertEquals(moved, vm.uiState.value.movedHost)
        vm.reconnect()
        run()
        assertNull(vm.uiState.value.movedHost)
    }

    @Test
    fun aSleepingOrPoweredOffPcStaysOfflineWithoutRetriesOrScans() {
        link.mockSilent = false
        val vm = start()
        vm.choosePower(PowerAction.SLEEP)
        run()
        link.simulateServerMessage(com.pcremote.client.protocol.PowerResultMessage("sleep", "ok"))
        run()
        link.simulatePowerOffline(PowerTransition.SLEEP)
        run()
        assertEquals(PowerStage.ASLEEP, vm.uiState.value.power.stage)
        assertEquals(ConnectionState.PowerOffline(PowerTransition.SLEEP), vm.uiState.value.connectionState)
        assertNull(vm.uiState.value.errorMessage)
        assertEquals("no UDP discovery scan on intentional sleep", 0, scans)

        // Background/foreground does not dial a sleeping PC.
        val before = link.connectCount
        vm.onAppBackground()
        vm.onAppForeground()
        run()
        assertEquals(before, link.connectCount)
        assertEquals(PowerStage.ASLEEP, vm.uiState.value.power.stage)

        // Manual Reconnect starts a fresh connection and restores normal status.
        link.mockSilent = true
        vm.reconnect()
        run()
        assertNull("from here on the usual status counts", vm.uiState.value.power.stage)
        assertEquals(ConnectionState.Connecting(1), vm.uiState.value.connectionState)
    }

    @Test
    fun aRestartingPcStaysRestartingThroughWaitAttemptsAndCancel() {
        for (cancel in listOf(false, true)) {
            link.mockSilent = false
            val vm = start()
            vm.choosePower(PowerAction.RESTART)
            vm.confirmPower(true)
            run()
            link.simulateServerMessage(com.pcremote.client.protocol.PowerResultMessage("restart", "ok"))
            run()
            link.simulatePowerOffline(PowerTransition.RESTART)
            run()
            assertEquals(PowerStage.RESTARTING, vm.uiState.value.power.stage)
            assertEquals(ConnectionState.RestartWaiting, vm.uiState.value.connectionState)
            if (cancel) vm.disconnect() else link.simulateState(ConnectionState.Unreachable)
            run()
            assertEquals("cancel=$cancel", PowerStage.RESTARTING, vm.uiState.value.power.stage)
            assertNull("restart unreachable should not show generic error", vm.uiState.value.errorMessage)
            link.mockSilent = true
            vm.reconnect()
            run()
            assertNull("from here on the usual status counts", vm.uiState.value.power.stage)
            assertEquals(ConnectionState.Connecting(1), vm.uiState.value.connectionState)
        }
    }
}
