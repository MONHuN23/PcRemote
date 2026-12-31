package com.pcremote.client

import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.savedPcs
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.OkHttpWebSocketTransport
import com.pcremote.client.ui.RemoteViewModel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Forget PC against a real `python -m pcremote --dry-run`, with or without a PIN. See LiveBackendIntegrationTest. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveForgetTest {
    @Test
    fun aForgottenPcStaysDisconnectedAndIsNewWhenChosenAgain() {
        assumeTrue(System.getProperty("pcremote.liveIntegration") == "true")
        val port = System.getProperty("pcremote.testPort")?.toInt() ?: 9876
        val pin = System.getProperty("pcremote.testPin")
        val executor = Executors.newSingleThreadExecutor()
        val main = executor.asCoroutineDispatcher()
        val owner = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        Dispatchers.setMain(main)
        try {
            runBlocking(main) {
                val store = InMemorySettingsStore(AppSettings(lastHost = "127.0.0.1", lastPort = port, savedPin = pin))
                val link = OkHttpWebSocketTransport(scope)
                val vm = RemoteViewModel(link, store) { emptyList() }
                owner.put("vm", vm)
                suspend fun <T : ConnectionState> reach(type: Class<T>) = withTimeout(10_000) {
                    vm.uiState.first { type.isInstance(it.connectionState) }
                }
                reach(ConnectionState.Connected::class.java)
                withTimeout(5000) { vm.uiState.first { it.saved.singleOrNull()?.hostname != null } }

                vm.forgetPc("127.0.0.1", port)
                delay(1500) // longer than the first retries
                assertEquals(ConnectionState.Disconnected, vm.uiState.value.connectionState)
                assertTrue(store.current.savedPcs().isEmpty())

                vm.connectToHost("127.0.0.1", port)
                if (pin != null) {
                    reach(ConnectionState.PinRequired::class.java)
                    assertTrue(vm.uiState.value.saved.isEmpty())
                    vm.submitPin(pin)
                }
                reach(ConnectionState.Connected::class.java)
                withTimeout(5000) { vm.uiState.first { it.saved.isNotEmpty() } }
                assertEquals(pin, store.current.savedPin)
                vm.disconnect()
            }
        } finally {
            // The ViewModel may still be busy with the last disconnect: it has to end before its main thread does.
            runBlocking(main) { owner.clear() }
            scope.cancel()
            main.close()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            Dispatchers.resetMain()
        }
    }
}
