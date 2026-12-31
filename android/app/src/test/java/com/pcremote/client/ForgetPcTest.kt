package com.pcremote.client

import com.pcremote.client.data.*
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.RemoteTarget
import com.pcremote.client.ui.RemoteViewModel
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** M9.6: forgetting one saved address, in both stores and while a connection is in any state. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForgetPcTest {
    @get:Rule
    val main = MainDispatcherRule()

    private fun run() = main.dispatcher.scheduler.runCurrent()

    private val away = RemoteEndpoint("tv-pc.example.ts.net", 9876, "2222", "100.64.0.1", "TV-PC")
    private val home = AppSettings(lastHost = "192.168.1.5", lastHostname = "TV-PC", savedPin = "1111", dragLockEnabled = false)

    private class TestStore(val inner: InMemorySettingsStore) : SettingsStore by inner {
        var saveDelay = 0L
        var forgetDelay = 0L
        var stubborn = false
        var broken = false
        override suspend fun saveLastHost(host: String, port: Int, pin: String?, hostname: String?) {
            if (stubborn) withContext(NonCancellable) { delay(saveDelay) } else delay(saveDelay)
            inner.saveLastHost(host, port, pin, hostname)
        }
        override suspend fun forget(host: String, port: Int) {
            delay(forgetDelay)
            if (broken) throw IOException("disk full")
            inner.forget(host, port)
        }
    }

    private fun link(pin: String = "1111") = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = pin, mockHostname = "TV-PC")

    private fun start(link: LoopbackMockTransport, store: SettingsStore, found: List<DiscoveredHost> = emptyList()) =
        RemoteViewModel(link, store) { found }.also { run() }

    // -- the store -----------------------------------------------------------------------

    @Test
    fun bothStoresRemoveOnlyTheChosenAddress() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val real = DataStoreSettingsStore(context)
        val fake = InMemorySettingsStore()
        for (store in listOf(real, fake)) {
            val name = store::class.simpleName
            suspend fun now() = (if (store === real) DataStoreSettingsStore(context) else store).settings.first()
            store.saveSensitivity(2f)
            store.saveLastHost("192.168.1.5", 9880, "1111", "TV-PC")
            store.saveDragLock(false)
            store.saveFavorites("TV-PC", listOf("vlc"))
            store.saveFavorites("OTHER", listOf("codex"))
            store.saveRemote(away)
            val both = now()
            assertEquals(name, listOf("192.168.1.5:9880", "tv-pc.example.ts.net:9876"), both.savedPcs().map { it.address })
            assertTrue(name, both.savedPcs().none { it.takesFavorites }) // both may be the same PC

            for ((host, port) in listOf("192.168.1.5" to 9876, "TV-PC" to 9880, "100.64.0.1" to 9876)) store.forget(host, port)
            assertEquals("$name: never by name or a similar address", both, now())

            store.forget("192.168.1.5", 9880)
            assertEquals(name, both.copy(lastHost = null, lastHostname = null, lastPort = 9876, savedPin = null), now())
            assertTrue(name, now().savedPcs().single().takesFavorites)
            store.forget(away.host, away.port)
            assertEquals(name, both.copy(lastHost = null, lastHostname = null, lastPort = 9876, savedPin = null, remote = null,
                useRemote = false, favorites = mapOf("OTHER" to listOf("codex"))), now())

            store.saveLastHost("192.168.1.5", 9880, "1111", "TV-PC")
            store.saveRemote(away)
            store.forget(away.host, away.port)
            assertEquals(name, "1111" to null, now().savedPin to now().remote)
            store.forget("192.168.1.5", 9880)
        }
    }

    @Test
    fun forgettingKeepsTheDragLockOfAnOlderInstall() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        // Such an install has a saved PC and no Drag Lock value, which means off.
        val file = java.io.File(context.filesDir, "datastore/pcremote_settings.preferences_pb")
        val prefs = androidx.datastore.preferences.core.mutablePreferencesOf(
            androidx.datastore.preferences.core.stringPreferencesKey("last_host") to "192.168.1.5")
        file.parentFile!!.mkdirs()
        val bytes = okio.Buffer()
        androidx.datastore.preferences.core.PreferencesSerializer.writeTo(prefs, bytes)
        file.writeBytes(bytes.readByteArray())
        val store = DataStoreSettingsStore(context)
        assertFalse(store.settings.first().dragLockEnabled)
        store.forget("192.168.1.5", 9876)
        val left = DataStoreSettingsStore(context).settings.first()
        assertNull(left.lastHost)
        assertFalse(left.dragLockEnabled)
    }

    @Test
    fun aTailscaleAddressFromAnOlderVersionCanBeForgotten() {
        val old = AppSettings(lastHost = "100.64.0.9", savedPin = "1111", dragLockEnabled = false)
        assertEquals(listOf(SavedPc("100.64.0.9", 9876, null, true)), old.savedPcs())
        assertEquals(AppSettings(dragLockEnabled = false), old.without("100.64.0.9", 9876))
    }

    // -- the connection ------------------------------------------------------------------

    @Test
    fun forgettingALostPcStopsTheRetriesForGood() {
        val link = link()
        val store = InMemorySettingsStore(home)
        val pc = DiscoveredHost("192.168.1.5", 9876, "TV-PC", true)
        val vm = start(link, store, listOf(pc))
        link.simulateNetworkDrop(2)
        run()
        assertEquals("the name stays readable offline", "TV-PC", vm.uiState.value.saved.single().name)
        vm.forgetPc("192.168.1.5", 9876)
        run()
        assertEquals(AppSettings(dragLockEnabled = false), store.current)
        fun assertIdle() {
            run()
            assertEquals(ConnectionState.Disconnected, link.connectionState.value)
            assertNull(link.lastConnectedHost)
            assertNull(vm.uiState.value.currentHost)
        }
        assertIdle()
        vm.onAppBackground()
        vm.onAppForeground()
        vm.onNetworkAvailable()
        vm.onVpnAvailable()
        assertIdle()
        vm.reconnect() // nothing to go back to: it opens the list
        assertIdle()
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
        assertEquals(listOf(pc), vm.uiState.value.discoveredHosts)

        // Found again, it is a PC like any other: the PIN is asked for.
        vm.connectToHost(pc.host, pc.port)
        run()
        assertNull(link.lastConnectedPin)
        assertTrue(vm.uiState.value.connectionState is ConnectionState.PinRequired)
        assertTrue(vm.uiState.value.saved.isEmpty())
        vm.submitPin("1111")
        run()
        assertEquals("1111", store.current.savedPin)
        assertEquals("192.168.1.5", vm.uiState.value.saved.single().host)
    }

    @Test
    fun forgettingWhileConnectedReleasesFirstAndTellsThePcNothing() {
        val link = link()
        val vm = start(link, InMemorySettingsStore(home))
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
        vm.openControls()
        link.clearSentMessages()
        val order = mutableListOf<Boolean>()
        vm.resetPad = { order += link.connectionState.value is ConnectionState.Connected }
        vm.forgetPc("192.168.1.5", 9876)
        assertTrue("the drag ends while the PC still listens", order.first())
        run()
        assertTrue(link.getSentMessages().isEmpty()) // no timer cancel, no reset
        assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
        assertFalse(vm.uiState.value.isControlsSheetOpen)
    }

    @Test
    fun aLoginStillBeingSavedCannotBringItBack() {
        for (stubborn in listOf(false, true)) {
            val link = link()
            val store = TestStore(InMemorySettingsStore(home)).apply { saveDelay = 1000; this.stubborn = stubborn }
            val vm = start(link, store)
            vm.forgetPc("192.168.1.5", 9876)
            run()
            assertTrue(vm.uiState.value.saved.isEmpty())
            main.dispatcher.scheduler.advanceTimeBy(5000)
            run()
            assertTrue("stubborn=$stubborn", store.inner.current.savedPcs().isEmpty())
            assertTrue(vm.uiState.value.saved.isEmpty())
        }
    }

    @Test
    fun pairingAgainDuringASlowForgetIsKept() {
        val link = link()
        val store = TestStore(InMemorySettingsStore(home)).apply { forgetDelay = 1000 }
        val vm = start(link, store)
        vm.forgetPc("192.168.1.5", 9876)
        run()
        vm.setSensitivity(2f) // the store still has the PC, and says so
        run()
        assertTrue(vm.uiState.value.saved.isEmpty())
        vm.connectToHost("192.168.1.5")
        run()
        assertNull("the old PIN is gone at once", link.lastConnectedPin)
        vm.submitPin("1111")
        run()
        main.dispatcher.scheduler.advanceTimeBy(2000)
        run()
        assertEquals("1111", store.inner.current.savedPin)
        assertEquals("192.168.1.5", vm.uiState.value.saved.single().host)
    }

    @Test
    fun aFailedForgetIsToldAndCanBeRepeated() {
        val link = link()
        val store = TestStore(InMemorySettingsStore(home)).apply { broken = true }
        val vm = start(link, store)
        vm.forgetPc("192.168.1.5", 9876)
        run()
        assertTrue(vm.uiState.value.forgetError!!.contains("192.168.1.5:9876"))
        assertEquals("192.168.1.5", vm.uiState.value.saved.single().host)
        assertEquals("not connected again by itself", ConnectionState.Disconnected, link.connectionState.value)
        store.broken = false
        vm.forgetPc("192.168.1.5", 9876)
        run()
        assertNull(vm.uiState.value.forgetError)
        assertTrue(store.inner.current.savedPcs().isEmpty())
    }

    @Test
    fun anotherPcInUseIsLeftAlone() {
        val link = link("9999")
        val store = InMemorySettingsStore(home)
        val vm = start(link, store)
        vm.connectToHost("192.168.1.9")
        run()
        val asked = vm.uiState.value.connectionState
        assertTrue(asked is ConnectionState.PinRequired)
        vm.forgetPc("192.168.1.5", 9876)
        run()
        assertEquals(asked, vm.uiState.value.connectionState)
        assertEquals("192.168.1.9", vm.uiState.value.currentHost)
        assertTrue(store.current.savedPcs().isEmpty())
        vm.submitPin("9999")
        run()
        assertEquals("192.168.1.9" to "9999", store.current.lastHost to store.current.savedPin)
        vm.forgetPc("192.168.1.5", 9876) // not saved any more
        run()
        assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
    }

    @Test
    fun withTwoRoutesTheOtherOneIsShownButNotDialed() {
        for (remote in listOf(false, true)) {
            val link = link(if (remote) "2222" else "1111")
            val store = InMemorySettingsStore(home.copy(remote = away, useRemote = remote, favorites = mapOf("TV-PC" to listOf("vlc"))))
            val vm = start(link, store)
            assertTrue(vm.uiState.value.connectionState is ConnectionState.Connected)
            val (gone, left) = vm.uiState.value.saved.partition { it.remote == remote }.let { it.first.single() to it.second.single() }
            vm.forgetPc(gone.host, gone.port)
            run()
            vm.onAppBackground()
            vm.onAppForeground()
            vm.onNetworkAvailable()
            run()
            assertEquals(ConnectionState.Disconnected, link.connectionState.value)
            assertNull(link.lastConnectedHost)
            assertEquals(left.host to left.remote, vm.uiState.value.currentHost to vm.uiState.value.onRemote)
            assertEquals(mapOf("TV-PC" to listOf("vlc")), store.current.favorites)
            assertEquals(listOf(left.host), store.current.savedPcs().map { it.host })

            vm.reconnect()
            assertEquals(left.host to (if (remote) "1111" else "2222"), link.lastConnectedHost to link.lastConnectedPin)
            assertEquals(if (remote) null else RemoteTarget("100.64.0.1", "TV-PC"), link.lastRemote)
        }
    }

    @Test
    fun aNewStartDoesNotKnowTheForgottenPc() {
        val store = InMemorySettingsStore(home)
        start(link(), store).forgetPc("192.168.1.5", 9876)
        run()
        val link = link()
        val vm = start(link, store)
        assertNull(link.lastConnectedHost)
        assertTrue(vm.uiState.value.isConnectionSheetOpen)
    }
}
