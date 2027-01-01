package com.pcremote.client

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.WindowsGetMessage
import com.pcremote.client.ui.windows.DeskLink
import com.pcremote.client.ui.windows.DeskUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DeskLinkTest {
    @Test
    fun asksOnOpenEvenWhenLaunchRunsImmediately() = runTest(UnconfinedTestDispatcher()) {
        var state = DeskUiState()
        val times = mutableListOf<Long>()
        val desk = DeskLink(backgroundScope, {
            if (it is WindowsGetMessage) times.add(currentTime)
            true
        }, { state }, { state = it }, {}, {})
        desk.sessionChanged(ConnectionState.Connected("PC", "s", true, windows = true))
        desk.shown(true)
        advanceTimeBy(2100)
        desk.shown(false)
        advanceTimeBy(6000)
        println("Foreground window requests (virtual ms): $times")
        assertEquals(listOf(0L, 2000L), times)
        desk.sessionChanged(null)
        desk.shown(true)
        advanceTimeBy(3000)
        desk.sessionChanged(ConnectionState.Connected("PC", "s2", true, windows = true))
        desk.sessionChanged(null)
        advanceTimeBy(3000)
        assertEquals(listOf(0L, 2000L, 11100L), times)
    }
}
