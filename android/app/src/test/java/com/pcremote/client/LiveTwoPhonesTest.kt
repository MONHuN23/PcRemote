package com.pcremote.client

import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.turns
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Two phones that take turns on a real `python -m pcremote --dry-run` with a PIN and `two_phones_enabled`:
 * `-Dpcremote.liveTwoPhones=true -Dpcremote.testPin=…`. Prints how long the handoff takes. See LiveBackendIntegrationTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTwoPhonesTest {
    private val port = System.getProperty("pcremote.testPort")?.toInt() ?: 9876
    private val pin = System.getProperty("pcremote.testPin")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun phone(shareId: String) = OkHttpWebSocketTransport(scope, "Phone $shareId", shareId = shareId)

    private suspend fun OkHttpWebSocketTransport.until(what: String, test: (ConnectionState) -> Boolean) =
        withTimeoutOrNull(10_000) { connectionState.first(test) } ?: throw AssertionError("$what: ${connectionState.value}")

    private val ConnectionState.turns get() = (this as? ConnectionState.Connected)?.turns

    /** From the last action of [from] to the first moment in which [to] may act, in ms. */
    private suspend fun handOff(from: OkHttpWebSocketTransport, to: OkHttpWebSocketTransport): Double {
        assertTrue(from.send(MoveMessage(3f, 1f, 8)))
        to.until("waits") { it.turns?.busy == true }
        repeat(20) {
            delay(8)
            assertTrue(from.send(MoveMessage(3f, 1f, 8)))
            assertFalse("only one phone acts", to.send(MoveMessage(3f, 1f, 8)))
        }
        val last = System.nanoTime()
        to.until("has the turn") { it.turns?.busy == false }
        return (System.nanoTime() - last) / 1e6
    }

    @Test
    fun twoPhonesTakeTurns(): Unit = runBlocking {
        assumeTrue(System.getProperty("pcremote.liveTwoPhones") == "true")
        val a = phone("phone-aaaa")
        val b = phone("phone-bbbb")
        val c = phone("phone-cccc")
        try {
            for (phone in listOf(a, b)) {
                phone.connect("127.0.0.1", port, pin)
                phone.until("logs in") { it is ConnectionState.Connected }
                assertEquals("set two_phones_enabled", Turns(), phone.connectionState.value.turns)
            }
            // In turns, and then with the roles reversed.
            val waits = List(3) { listOf(handOff(a, b), handOff(b, a)) }.flatten().sorted()
            println("Handoff after the last action, ms: " + waits.joinToString { "%.0f".format(it) })
            assertTrue("$waits", waits.first() > 1400 && waits.last() < 2500)
            assertEquals(3, a.connectionState.value.turns?.lost)
            assertEquals(3, b.connectionState.value.turns?.lost)

            // What only reads works for the waiting phone, too.
            assertTrue(a.send(ClickMessage(MouseButton.LEFT)))
            b.until("waits") { it.turns?.busy == true }
            val displays = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5000) { b.incomingMessages.filterIsInstance<DisplaysMessage>().first() }
            }
            assertTrue(b.send(GetDisplaysMessage))
            assertTrue(displays.await().available)
            val windows = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5000) { b.incomingMessages.filterIsInstance<WindowListMessage>().first() }
            }
            assertTrue(b.send(WindowListGetMessage("l")))
            assertEquals("l", windows.await().requestId)
            b.until("is free") { it.turns?.busy == false }

            // Both at the same moment, many times: one of them wins, and nobody is thrown out.
            repeat(5) {
                val sent = listOf(a, b).map { async(Dispatchers.IO) { it.send(MoveMessage(1f, 0f, 8)) } }.awaitAll()
                assertTrue(sent.any { it })
                withTimeout(5000) { while (listOf(a, b).count { it.connectionState.value.turns?.busy == true } != 1) delay(5) }
                withTimeout(5000) { while (listOf(a, b).any { it.connectionState.value.turns?.busy != false }) delay(5) }
            }

            // A third phone is told, and the two go on.
            c.connect("127.0.0.1", port, pin)
            c.until("is refused") { it == ConnectionState.TwoPhones }
            assertTrue(listOf(a, b).all { it.connectionState.value is ConnectionState.Connected })

            // The phone in control goes away in the middle of a drag: the other one can go on at once.
            assertTrue(a.send(MouseButtonMessage(MouseButton.LEFT, MouseAction.DOWN)))
            b.until("waits for the drag") { it.turns?.busy == true }
            delay(2500) // a held button keeps the turn
            assertEquals(true, b.connectionState.value.turns?.busy)
            val left = System.nanoTime()
            a.disconnect()
            b.until("goes on") { it.turns?.busy == false }
            println("Handoff after the other phone left, ms: %.0f".format((System.nanoTime() - left) / 1e6))
            assertTrue(b.send(MoveMessage(1f, 0f, 8)))
            c.connect("127.0.0.1", port, pin)
            c.until("takes the free place") { it is ConnectionState.Connected }
        } finally {
            listOf(a, b, c).forEach { it.disconnect() }
            scope.cancel()
        }
    }

    /** The app itself on both: what one has begun is given up when the other takes the turn. */
    @Test
    fun twoAppsShareThePc() {
        assumeTrue(System.getProperty("pcremote.liveTwoPhones") == "true")
        val executor = Executors.newSingleThreadExecutor()
        val main = executor.asCoroutineDispatcher()
        val owner = ViewModelStore()
        Dispatchers.setMain(main)
        try {
            runBlocking(main) {
                val (a, b) = listOf("app-aaaa", "app-bbbb").map {
                    RemoteViewModel(phone(it), InMemorySettingsStore(AppSettings(lastHost = "127.0.0.1", lastPort = port, savedPin = pin))) { emptyList() }
                        .also { app -> owner.put(it, app) }
                }
                suspend fun RemoteViewModel.until(what: String, test: (com.pcremote.client.ui.UiState) -> Boolean) =
                    withTimeoutOrNull(10_000) { uiState.first(test) } ?: throw AssertionError("$what: ${uiState.value}")
                for (app in listOf(a, b)) app.until("starts") { it.displays.displays.size > 1 && it.media.sessions.isNotEmpty() }
                val tv = a.uiState.value.displays.displays.last().id
                a.jumpToDisplay(tv)
                b.until("waits") { it.turns.busy }
                assertNull(b.uiState.value.errorMessage)
                assertFalse(b.sendTransportMessage(KeyMessage("a")))
                assertNull(b.uiState.value.errorMessage)
                b.until("is free") { !it.turns.busy }
                assertTrue(b.sendTransportMessage(KeyMessage("a")))
                a.until("waits") { it.turns.busy }
                a.until("is free") { !it.turns.busy }
                a.choosePower(PowerAction.LOCK)
                for (app in listOf(a, b)) app.until("both see the lock") { it.power.stage != null }
                a.disconnect()
                b.until("stays") { it.connectionState is ConnectionState.Connected }
                b.disconnect()
            }
        } finally {
            // As in LiveForgetTest: the ViewModels end before their main thread does.
            runBlocking(main) { owner.clear() }
            scope.cancel()
            main.close()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            Dispatchers.resetMain()
        }
    }
}
