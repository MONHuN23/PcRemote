package com.pcremote.client

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ConfirmDisplayChangeMessage
import com.pcremote.client.protocol.DisplayChangePendingMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplaysMessage
import com.pcremote.client.ui.RemoteViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M8.2c in the real activity: the question replaces Settings and survives a rotation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp")
class DisplayTrialActivityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val link = LoopbackMockTransport()

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() } as T
    }

    @Test
    fun questionReplacesSettingsAndSurvivesRotation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        // First to ask for it, so the activity gets this one instead of a real connection.
        val vm = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        vm.clockMs = { 0L }
        val desk = DisplaysMessage(true, listOf(DisplayInfo("a", "A", primary = true)))
        vm.openSettingsSheet()
        rule.waitForIdle()
        link.simulateServerMessage(DisplayChangePendingMessage(15, remainingMs = 15_000))
        link.simulateServerMessage(desk.copy(result = "pending"))
        rule.waitForIdle()
        rule.onNodeWithTag("display_trial").assertIsDisplayed()
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Reverting in 15 s")
        assertFalse(vm.uiState.value.isSettingsSheetOpen)
        vm.openSettingsSheet()
        assertFalse(vm.uiState.value.isSettingsSheetOpen)

        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("display_trial").assertIsDisplayed()
        rule.onNodeWithTag("display_keep").performClick()
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Saving…")
        assertTrue(ConfirmDisplayChangeMessage(true) in link.getSentMessages())

        link.simulateServerMessage(desk.copy(result = "confirmed"))
        rule.waitForIdle()
        rule.onNodeWithTag("display_trial").assertDoesNotExist()
        rule.onNodeWithTag("display_sheet").assertIsDisplayed()
        controller.pause().stop().destroy()
    }
}
