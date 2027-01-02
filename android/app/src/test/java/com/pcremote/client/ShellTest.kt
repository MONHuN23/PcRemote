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
        val sizes = listOf(320 to 568, 360 to 800, 390 to 844, 412 to 915, 640 to 320, 800 to 360, 600 to 960, 960 to 600)
        var size by mutableStateOf(sizes.first())
        var scale by mutableStateOf(1f)
        var panel by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                PcRemoteTheme {
                    Box(Modifier.size(size.first.dp, size.second.dp)) {
                        TouchpadScreen(state.copy(isDisplaySheetOpen = panel), {}, {}, {}, link::send)
                    }
                }
            }
        }
        for (pane in sizes) for (font in listOf(1f, 1.5f, 2f)) {
            rule.runOnIdle { size = pane; scale = font }
            for (tag in listOf("btn_media", "btn_controls", "btn_displays", "btn_keyboard", "double_click", "quick_playback")) {
                rule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            }
            rule.onNodeWithTag("btn_media").assertContentDescriptionEquals("Media")
            rule.onNodeWithContentDescription("Cursor locked to ${monitor.label}").assertExists()
            val playback = rule.onNodeWithTag("quick_playback").fetchSemanticsNode().boundsInRoot
            val double = rule.onNodeWithTag("double_click").fetchSemanticsNode().boundsInRoot
            val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
            val dock = rule.onNodeWithTag("quick_controls_dock").fetchSemanticsNode().boundsInRoot
            val where = "$pane at $font"
            val (width, height) = pane
            val low = height < 480
            assertEquals(where, (if (low) 48f else 64f) + 4f, pad.top, 1f)
            assertEquals(where, height.toFloat(), dock.bottom, 1f)
            assertEquals(where, if (low) 56f else 128f, dock.height, 1f)
            assertEquals("$where: the row's ends are level", playback.bottom, double.bottom, 1f)
            assertEquals(where, 8f, double.left - playback.right, 1f)
            if (low) { // the row lies in the pad, which is all the height there is
                assertEquals(where, dock.top, pad.bottom, 1f)
                assertEquals(where, pad.bottom - 8f, playback.bottom, 1f)
            } else {
                assertEquals(where, pad.bottom + 8f, playback.top, 1f)
                assertEquals(where, dock.top, playback.bottom, 1f)
                // F-01: QuickRow height refined from 56 dp to 58 dp (52 dp buttons + 3 dp top/bottom padding).
                assertTrue(where, playback.height <= if (width >= 390 && font == 1f) 58.5f else 116.5f)
            }
            assertTrue(where, pad.height >= if (low) 200f else 250f)
            assertTrue(height.dp - 48.dp - panelHeight(height.dp, false) >= 80.dp)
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
        rule.onNodeWithTag("btn_media").assertContentDescriptionEquals("Media")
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

        // The row is under the pad: the pad's lower edge is free for the finger.
        assertTrue(playback.top >= pad.bottom && double.top >= pad.bottom)
        padNode.performTouchInput {
            down(Offset(pad.width - 40f, pad.height - 30f))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            advanceEventTime(20)
            moveBy(Offset(0f, -60f))
            up()
        }
        assertTrue(link.getSentMessages().any { it is MoveMessage })

        // Tapping double_click triggers only ClickMessage(LEFT, 2), no move.
        link.clearSentMessages()
        rule.onNodeWithTag("double_click").performTouchInput { click() }
        assertEquals(listOf(ClickMessage(MouseButton.LEFT, 2)), link.getSentMessages())

        // With nothing playing, the button lies in the pad's corner and the pad works around it.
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
        for (state in listOf(ConnectionState.Connected(sessionId = "s"), ConnectionState.Connecting(),
            ConnectionState.Authenticating(), ConnectionState.Reconnecting(2), ConnectionState.PinRequired(),
            ConnectionState.ReplacedElsewhere, ConnectionState.Unreachable, ConnectionState.Disconnected)) {
            connection = state
            rule.onNodeWithTag("connection_status_badge").assertContentDescriptionEquals(state.status)
                .assertWidthIsAtLeast(48.dp).assertHasClickAction()
        }
    }
}
