package com.pcremote.client

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.SavedPc
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.PowerTransition
import com.pcremote.client.data.transport.RESTART_MAX_ATTEMPTS
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.ui.PowerUiState
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.AttemptCard
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.theme.PanelSurface
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** M9.7 on the pad and in Connect to PC: the attempt with Cancel, and what comes after three. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class ConnectionNoticeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val pc = SavedPc("192.0.2.10", 9876, "LIVING-ROOM-PC")
    private val base = UiState(currentHost = pc.host, localHost = pc.host, saved = listOf(pc))
    private var state by mutableStateOf(base)
    private val calls = mutableListOf<String>()
    private val sent = mutableListOf<ClientMessage>()

    private fun pad() = rule.setContent {
        PcRemoteTheme {
            TouchpadScreen(state, { calls += "sheet" }, {}, {}, { sent.add(it) }, onReconnect = { calls += "reconnect" },
                onDisconnect = { calls += "cancel" }, onConnectToHost = { host, port -> calls += "$host:$port" })
        }
    }

    private fun set(connection: ConnectionState, change: UiState.() -> UiState = { this }) {
        rule.runOnIdle { state = base.copy(connectionState = connection).change() }
        rule.waitForIdle()
    }

    private val trying = listOf(ConnectionState.Connecting(1) to "Connecting", ConnectionState.Authenticating("LIVING-ROOM-PC", 2) to
        "Authenticating", ConnectionState.Reconnecting(3) to "Reconnecting")
    private val offer: UiState.() -> UiState = { copy(movedHost = DiscoveredHost("192.0.2.57", 9876, "LIVING-ROOM-PC", true)) }

    @Test
    fun padShowsTheAttemptAndCancel() {
        pad()
        for ((connection, doing) in trying) {
            set(connection)
            rule.onNodeWithTag("connection_status_badge")
                .assertContentDescriptionEquals("$doing · ${connection.attempt}/3, LIVING-ROOM-PC")
            rule.onNodeWithText("Attempt ${connection.attempt} of 3").assertIsDisplayed()
            rule.onNodeWithTag("btn_cancel_connect").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        }
        assertEquals(List(3) { "cancel" }, calls)
        set(ConnectionState.Connecting(2)) { copy(onRemote = true) }
        rule.onNodeWithText("Connecting via Tailscale").assertIsDisplayed()

        // An open panel needs the room: a word is enough there.
        set(ConnectionState.Reconnecting(2)) { copy(isControlsSheetOpen = true) }
        rule.onNodeWithTag("attempt_card").assertDoesNotExist()
        rule.onNodeWithTag("touchpad_hint").assertTextEquals("Reconnecting · 2/3")
    }

    @Test
    fun padOffersTheWayOnAfterwards() {
        pad()
        set(ConnectionState.Unreachable)
        rule.onNodeWithText("Attempt", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("connection_notice").performTouchInput { swipeLeft() }
        rule.onNodeWithTag("pad_retry").assertTextEquals("Retry").performClick()
        rule.onNodeWithTag("pad_switch").assertTextEquals("Switch PC").performClick()
        rule.onNodeWithTag("pad_connect_moved").assertDoesNotExist()
        set(ConnectionState.Unreachable, offer)
        rule.onNodeWithText("192.0.2.57:9876", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("pad_connect_moved").performClick()
        set(ConnectionState.Disconnected)
        rule.onNodeWithTag("pad_retry").assertTextEquals("Reconnect").performClick()
        set(ConnectionState.Disconnected) { UiState() }
        rule.onNodeWithTag("pad_retry").assertDoesNotExist()
        rule.onNodeWithTag("pad_switch").assertTextEquals("Connect to PC")
        assertEquals(listOf("reconnect", "sheet", "192.0.2.57:9876", "reconnect"), calls)
        assertTrue(sent.isEmpty())

        for (other in listOf(ConnectionState.Connected(sessionId = "s"), ConnectionState.PinRequired())) {
            set(other)
            rule.onNodeWithTag("connection_notice").assertDoesNotExist()
        }
    }

    @Test
    fun sheetShowsTheSame() {
        rule.setContent {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize().background(PanelSurface).padding(16.dp)) {
                    ConnectionSheetContent(state, { calls += "scan" }, { h, _, _ -> calls += h }, {}, { calls += "cancel" },
                        onReconnect = { calls += "reconnect" }, close = { calls += "close" })
                }
            }
        }
        for ((connection, _) in trying) {
            set(connection)
            rule.onNodeWithText("Attempt ${connection.attempt} of 3").assertIsDisplayed()
            rule.onNodeWithTag("btn_reconnect").assertDoesNotExist()
            rule.onNodeWithTag("btn_cancel_connect").performClick()
            rule.onNodeWithTag("btn_forget").assertIsEnabled()
        }
        rule.onNodeWithTag("close_connection").performClick()
        assertEquals(listOf("cancel", "cancel", "cancel", "close"), calls)
        calls.clear()

        set(ConnectionState.Unreachable) { copy(errorMessage = RemoteViewModel.UNREACHABLE) }
        rule.onNodeWithTag("connection_state").assertTextEquals("PC unavailable")
        rule.onNodeWithTag("connection_error").assertTextEquals(RemoteViewModel.UNREACHABLE)
        rule.onNodeWithTag("btn_reconnect").assertTextEquals("Retry").performClick()
        rule.onNodeWithTag("btn_switch").assertTextEquals("Switch PC").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Nearby PCs").assertIsDisplayed()
        assertEquals(listOf("reconnect", "scan"), calls)
        set(ConnectionState.Disconnected)
        rule.onNodeWithTag("btn_reconnect").assertTextEquals("Reconnect")
        rule.onNodeWithTag("btn_switch").assertDoesNotExist()

        // Known PC power states render clear labels in the sheet without red error banners.
        for ((transition, label) in listOf(
            PowerTransition.SHUTDOWN to "PC powered off",
            PowerTransition.SLEEP to "PC sleeping",
            PowerTransition.HIBERNATE to "PC hibernating",
        )) {
            set(ConnectionState.PowerOffline(transition))
            rule.onNodeWithTag("connection_state").assertTextEquals(label)
            rule.onNodeWithTag("connection_error").assertDoesNotExist()
            rule.onNodeWithTag("btn_reconnect").assertTextEquals("Reconnect")
        }
    }

    @Test
    fun spinnerAndIndeterminateBarAnimateWithoutExtraRecompositions() {
        var compositions = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            PcRemoteTheme {
                compositions += 1
                AttemptCard(state.connectionState, state.onRemote) { calls += "cancel" }
            }
        }
        set(ConnectionState.Reconnecting(2))
        rule.mainClock.advanceTimeByFrame()
        val afterSet = compositions
        rule.onNodeWithTag("connecting_spinner", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("connecting_progress", useUnmergedTree = true).assertIsDisplayed()

        // Advance across ~2 seconds of animation frames (120 frames at 16 ms): zero extra recompositions.
        repeat(120) { rule.mainClock.advanceTimeBy(16L) }
        assertEquals("animation runs in draw/graphics layer with zero recompositions", afterSet, compositions)

        // Cancel stays immediately responsive during animation.
        rule.onNodeWithTag("btn_cancel_connect").performClick()
        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun restartWaitingAndRestartAttemptsRenderClearStatesAndCancelCleanly() {
        pad()
        set(ConnectionState.RestartWaiting) { copy(power = PowerUiState(stage = PowerStage.RESTARTING, hostname = pc.hostname)) }
        rule.onNodeWithTag("connection_status_badge").assertContentDescriptionEquals("PC restarting, LIVING-ROOM-PC")
        rule.onNodeWithText("Waiting for PC").assertIsDisplayed()
        rule.onNodeWithText("Reconnecting automatically soon").assertIsDisplayed()
        rule.onNodeWithTag("connecting_spinner", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("connecting_progress", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("btn_cancel_connect").performClick()

        set(ConnectionState.Connecting(2, RESTART_MAX_ATTEMPTS)) {
            copy(power = PowerUiState(stage = PowerStage.RESTARTING, hostname = pc.hostname))
        }
        rule.onNodeWithText("Attempt 2 of $RESTART_MAX_ATTEMPTS").assertIsDisplayed()
        assertEquals(listOf("cancel"), calls)
    }

    private fun drawAll(size: String) {
        pad()
        for ((name, shown) in listOf("trying" to ConnectionState.Reconnecting(2), "lost" to ConnectionState.Unreachable,
            "moved" to ConnectionState.Unreachable, "cancelled" to ConnectionState.Disconnected)) {
            set(shown, if (name == "moved") offer else ({ this }))
            for (tag in if (name == "trying") listOf("btn_cancel_connect") else listOf("pad_switch", "pad_retry"))
                rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            rule.runOnIdle { rule.activity.saveScreenshot("pad-$name$size") }
        }
    }

    @Test fun screens() = drawAll("")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun screensOnATinyPhone() = drawAll("-tiny")

    @Test @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun screensOnASide() = drawAll("-side")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun screensWithLargeText() = drawAll("-large")
}
