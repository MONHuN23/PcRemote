package com.pcremote.client

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.touchpad.TouchpadScreen

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1080dp-h1100dp-mdpi")
class ShellTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun measuredDockAndPadAndOverlaysAcrossSafePanes() {
        val link = LoopbackMockTransport(mockHostname = "P".repeat(64))
        link.connect("pc", 9876, null)
        val monitor = DisplayInfo("a", "TV", 0, 0, 1920, 1080, 1.0, 60.0, nickname = "L".repeat(32))
        val session = MediaSessionInfo("id", "Player", status = "paused", canPlayPause = true, canSeek = true)
        val state = UiState(connectionState = link.connectionState.value,
            displays = DisplayUiState(available = true, displays = listOf(monitor), locked = monitor.id),
            media = MediaUiState(available = true, loading = false, sessions = listOf(session), target = session.id))
        val sizes = listOf(listOf(320,568,412), listOf(360,800,644), listOf(390,844,688),
            listOf(412,915,759), listOf(640,320,216), listOf(800,360,256), listOf(600,960,804), listOf(960,600,444))
        var size by mutableStateOf(sizes.first())
        var scale by mutableStateOf(1f)
        var panel by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                PcRemoteTheme {
                    Box(Modifier.size(size[0].dp, size[1].dp)) {
                        TouchpadScreen(state.copy(isDisplaySheetOpen = panel), {}, {}, {}, link::send)
                    }
                }
            }
        }
        for (pane in sizes) for (font in listOf(1f, 1.5f, 2f)) {
            rule.runOnIdle { size = pane; scale = font }
            rule.onNodeWithTag("touchpad_surface").assertHeightIsEqualTo((pane[2] - 60).dp)
            for (tag in listOf("btn_media", "btn_settings", "btn_displays", "btn_keyboard", "double_click")) {
                rule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            }
            rule.onNodeWithContentDescription("Cursor locked to ${monitor.label}").assertExists()
            val playback = rule.onNodeWithTag("quick_playback").fetchSemanticsNode().boundsInRoot
            val double = rule.onNodeWithTag("double_click").fetchSemanticsNode().boundsInRoot
            val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
            val dock = rule.onNodeWithTag("quick_controls_dock").fetchSemanticsNode().boundsInRoot
            assertTrue(playback.top >= pad.bottom + 7f)
            assertEquals(playback.center.y, double.center.y, 1f)
            assertTrue(playback.bottom <= dock.top)
            assertTrue(playback.right + 7f <= double.left)
            assertEquals(pane[0] - 8f, double.right, 1f)
            assertTrue(pane[1].dp - 48.dp - panelHeight(pane[1].dp, false) >= 80.dp)
        }
        panel = true
        rule.onNodeWithTag("quick_controls_dock").assertDoesNotExist()
        rule.onNodeWithTag("double_click").assertDoesNotExist()
        rule.onNodeWithTag("quick_playback").assertDoesNotExist()
        rule.onNodeWithTag("btn_displays").assertIsSelected()
        assertTrue(link.getSentMessages().isEmpty())
    }

    @Test
    fun allStatesRetainFullStatusAtLargeScale() {
        var connection by mutableStateOf<ConnectionState>(ConnectionState.Disconnected)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                PcRemoteTheme {
                    Box(Modifier.size(320.dp, 568.dp)) {
                        TouchpadScreen(UiState(connectionState = connection), {}, {}, {}, { false })
                    }
                }
            }
        }
        for (state in listOf(ConnectionState.Connected(sessionId = "s"), ConnectionState.Connecting,
            ConnectionState.Authenticating(), ConnectionState.Reconnecting(2), ConnectionState.PinRequired(),
            ConnectionState.ReplacedElsewhere, ConnectionState.Disconnected)) {
            connection = state
            rule.onNodeWithTag("connection_status_badge").assertContentDescriptionEquals(state.status)
                .assertWidthIsAtLeast(48.dp).assertHasClickAction()
        }
    }
}
