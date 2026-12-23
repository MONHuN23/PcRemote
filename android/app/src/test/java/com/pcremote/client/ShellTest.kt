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
import androidx.compose.ui.geometry.Offset
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.protocol.MoveMessage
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
            rule.onNodeWithTag("touchpad_surface").assertHeightIsEqualTo((pane[2] - 4).dp)
            for (tag in listOf("btn_media", "btn_settings", "btn_displays", "btn_keyboard", "double_click", "quick_playback")) {
                rule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            }
            rule.onNodeWithTag("btn_media").assertTextContains("Media")
            rule.onNodeWithContentDescription("Cursor locked to ${monitor.label}").assertExists()
            val playback = rule.onNodeWithTag("quick_playback").fetchSemanticsNode().boundsInRoot
            val double = rule.onNodeWithTag("double_click").fetchSemanticsNode().boundsInRoot
            val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
            val dock = rule.onNodeWithTag("quick_controls_dock").fetchSemanticsNode().boundsInRoot
            assertEquals(pad.bottom, dock.top, 1f)
            assertTrue(playback.top >= pad.top)
            assertTrue(double.top >= pad.top)
            assertEquals(pad.left + 8f, playback.left, 1f)
            assertEquals(pad.bottom - 8f, playback.bottom, 1f)
            assertEquals(pad.right - 8f, double.right, 1f)
            assertEquals(pad.bottom - 8f, double.bottom, 1f)
            if (pane[0] >= 360) assertEquals(playback.center.y, double.center.y, 1f)
            assertTrue(playback.right + 7f <= double.left)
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
    fun unlockedDisplaysShowLiveCountAndStackedHostname() {
        val link = LoopbackMockTransport(mockHostname = "StudioHost")
        link.connect("pc", 9876, null)
        val first = DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0)
        val second = DisplayInfo("d2", "Side", 1920, 0, 1920, 1080, 1.0, 60.0)
        val third = DisplayInfo("d3", "TV", 3840, 0, 3840, 2160, 2.0, 60.0)
        var displays by mutableStateOf(DisplayUiState(available = true, displays = listOf(first, second)))
        val connection = link.connectionState.value
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(390.dp, 844.dp)) {
                        TouchpadScreen(
                            UiState(connectionState = connection, displays = displays),
                            {}, {}, {}, link::send,
                        )
                    }
                }
            }
        }
        val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
        val dock = rule.onNodeWithTag("quick_controls_dock").fetchSemanticsNode().boundsInRoot
        assertEquals(pad.bottom, dock.top, 1f)
        rule.onNodeWithTag("quick_playback").assertDoesNotExist()
        rule.onNodeWithTag("btn_media").assertTextContains("Media")
        rule.onNodeWithTag("btn_displays").assertContentDescriptionEquals("2 displays")
        rule.onNodeWithTag("displays_count", useUnmergedTree = true).assertTextEquals("2")
        rule.onNodeWithTag("displays_chip_label", useUnmergedTree = true).assertDoesNotExist()

        val hostBounds = rule.onNodeWithText("StudioHost", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val statusBounds = rule.onNodeWithText("Connected", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(hostBounds.bottom <= statusBounds.top + 1f)

        rule.runOnIdle { displays = displays.copy(displays = listOf(first, second, third)) }
        rule.onNodeWithTag("btn_displays").assertContentDescriptionEquals("3 displays")
        rule.onNodeWithTag("displays_count", useUnmergedTree = true).assertTextEquals("3")
    }

    @Test
    fun overlayTouchPassThroughAndDoubleClickIsolation() {
        val link = LoopbackMockTransport(mockHostname = "StudioHost")
        link.connect("pc", 9876, null)
        val session = MediaSessionInfo("id", "Player", status = "playing", canPlayPause = true, canSeek = true)
        var media by mutableStateOf(
            MediaUiState(available = true, loading = false, sessions = listOf(session), target = session.id),
        )
        val connection = link.connectionState.value
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(412.dp, 915.dp)) {
                        TouchpadScreen(
                            UiState(
                                connectionState = connection,
                                media = media,
                                dragLockEnabled = true,
                                hapticsEnabled = false,
                            ),
                            {}, {}, {}, link::send,
                        )
                    }
                }
            }
        }
        val padNode = rule.onNodeWithTag("touchpad_surface")
        val pad = padNode.fetchSemanticsNode().boundsInRoot
        val playback = rule.onNodeWithTag("quick_playback").fetchSemanticsNode().boundsInRoot
        val double = rule.onNodeWithTag("double_click").fetchSemanticsNode().boundsInRoot
        assertTrue(double.left - playback.right > 4f)

        // Swipe starting in the gap between quick_playback and double_click reaches the touchpad.
        val gapX = (playback.right + double.left) / 2f - pad.left
        val gapY = playback.center.y - pad.top
        padNode.performTouchInput {
            down(Offset(gapX, gapY))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            up()
        }
        assertTrue(link.getSentMessages().any { it is MoveMessage })

        // Tapping double_click at its root coordinates triggers only ClickMessage(LEFT, 2), no move.
        link.clearSentMessages()
        padNode.performTouchInput {
            click(Offset(double.center.x - pad.left, double.center.y - pad.top))
        }
        assertEquals(listOf(ClickMessage(MouseButton.LEFT, 2)), link.getSentMessages())

        // With playback hidden, BottomStart area and the 8dp inset below double_click pass touches through.
        link.clearSentMessages()
        rule.runOnIdle { media = MediaUiState(available = true, loading = false, sessions = emptyList()) }
        rule.onNodeWithTag("quick_playback").assertDoesNotExist()
        val updatedPad = padNode.fetchSemanticsNode().boundsInRoot
        val dock = rule.onNodeWithTag("quick_controls_dock").fetchSemanticsNode().boundsInRoot
        assertEquals(updatedPad.bottom, dock.top, 1f)
        padNode.performTouchInput {
            down(Offset(40f, updatedPad.height - 28f))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            up()
        }
        assertTrue(link.getSentMessages().any { it is MoveMessage })

        link.clearSentMessages()
        val updatedDouble = rule.onNodeWithTag("double_click").fetchSemanticsNode().boundsInRoot
        padNode.performTouchInput {
            down(Offset(updatedDouble.center.x - updatedPad.left, updatedPad.height - 4f))
            advanceEventTime(20)
            moveBy(Offset(-60f, 0f))
            advanceEventTime(20)
            moveBy(Offset(-60f, 0f))
            up()
        }
        assertTrue(link.getSentMessages().any { it is MoveMessage })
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
