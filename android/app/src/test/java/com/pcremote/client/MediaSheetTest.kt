package com.pcremote.client

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClickMessage
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.MouseButton
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The quick row on the main screen and the Media panel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // the legacy mode cannot hit-test the panel's rounded shape
@Config(sdk = [35], qualifiers = "w412dp-h924dp-mdpi")
class MediaSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val video = MediaSessionInfo(
        id = "chrome.exe", app = "Chrome", title = "Lofi beats to relax to", artist = "Lofi Girl",
        status = "playing", position = 65.0, duration = 3600.0,
        canPlayPause = true, canSeek = true, canNext = false, canPrevious = true,
    )
    private val playing = MediaUiState(available = true, loading = false, sessions = listOf(video), target = video.id)
    private val state = mutableStateOf(UiState())
    private val screen = MediaScreen()

    private fun show(media: MediaUiState, volumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM) {
        state.value = UiState(connectionState = ConnectionState.Connected("PC", "session"), hapticsEnabled = false,
            media = media, isMediaSheetOpen = true, mediaVolumeTarget = volumeTarget)
        composeRule.setContent { screen.Content(state.value) }
    }

    private fun set(media: MediaUiState) = composeRule.runOnIdle { state.value = state.value.copy(media = media) }
    private fun tap(tag: String) = composeRule.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun nowPlaying_showsTitleAndPosition_andButtonsSendCommands() {
        show(playing)
        composeRule.onNodeWithTag("btn_jump_media_selector").assertDoesNotExist()
        composeRule.onNodeWithTag("quick_playback").assertDoesNotExist()
        composeRule.onNodeWithTag("quick_controls_dock").assertDoesNotExist()
        composeRule.onNodeWithTag("media_title").assertTextContains("Lofi beats to relax to")
        composeRule.onNodeWithTag("media_status").assertTextContains("Chrome · Playing")
        composeRule.onNodeWithTag("media_position").assertTextContains("1:05")

        for (name in listOf("back15", "play_pause", "fwd15", "previous")) tap("btn_media_$name")
        composeRule.onNodeWithTag("btn_media_next").assertIsNotEnabled().performClick()
        tap("btn_media_mute")
        tap("btn_media_jump")
        composeRule.onNodeWithTag("btn_close_media").performClick()

        assertEquals(listOf(MediaSessionAction.SEEK to -15f, MediaSessionAction.PLAY_PAUSE to 0f,
            MediaSessionAction.SEEK to 15f, MediaSessionAction.PREVIOUS to 0f), screen.commands)
        assertEquals(listOf(MediaAction.VOLUME_MUTE), screen.volume)
        assertEquals(listOf("here chrome.exe"), screen.jumps)
        assertEquals(1, screen.closed)
    }

    @Test
    fun draggingTheTimelineSeeksOnceOnRelease() {
        show(playing)
        composeRule.onNodeWithTag("media_progress").performTouchInput {
            down(percentOffset(.03f, .5f))
            moveTo(center)
            moveTo(percentOffset(.75f, .5f))
        }
        assertTrue("nothing is sent while the finger moves", screen.seeks.isEmpty())
        composeRule.onNodeWithTag("media_position").assertTextContains("4", substring = true) // of 60 minutes
        composeRule.onNodeWithTag("media_progress").performTouchInput { up() }
        assertEquals("three quarters, minus the start of the drag", 2640.0, screen.seeks.single(), 120.0)
        composeRule.onNodeWithTag("media_position").assertTextContains("1:05")

        set(playing.copy(sessions = listOf(video.copy(canSeek = false))))
        composeRule.onNodeWithTag("media_progress").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
    }

    @Test
    fun volumeIsForThePcOrOnlyForTheApp() {
        show(playing)
        tap("btn_media_vol_up")
        tap("volume_target_active_media")
        composeRule.onNodeWithText("Chrome only").assertIsNotSelected()
        assertEquals(listOf(MediaVolumeTarget.ACTIVE_MEDIA), screen.volumeTargets)
        set(playing.copy(systemMuted = true))
        composeRule.onNodeWithTag("btn_media_mute").assertIsSelected().assertContentDescriptionEquals("Unmute")

        val sound = playing.copy(sessions = listOf(video.copy(appVolume = 80, appMuted = false)))
        composeRule.runOnIdle { state.value = state.value.copy(mediaVolumeTarget = MediaVolumeTarget.ACTIVE_MEDIA, media = sound) }
        composeRule.onNodeWithTag("btn_media_mute").assertDoesNotExist()
        composeRule.onNodeWithTag("app_volume_value").assertTextEquals("80%")
        tap("btn_app_mute")
        set(sound.copy(sessions = listOf(video.copy(appVolume = 80, appMuted = true))))
        composeRule.onNodeWithTag("app_volume_value").assertTextEquals("Muted")
        tap("btn_app_mute")
        composeRule.onNodeWithTag("slider_app_volume").performTouchInput { click(center) }
        assertEquals(listOf(Triple(video.id, 80, true), Triple(video.id, 80, false)), screen.appVolume.take(2))
        assertEquals("a level change leaves the mute to the sender", null, screen.appVolume.last().third)
        assertEquals(50, screen.appVolume.last().second)

        // An older PC can't mute one app.
        set(sound.copy(sessions = listOf(video.copy(appVolume = 0))))
        composeRule.onNodeWithTag("btn_app_mute").assertDoesNotExist()
        composeRule.onNodeWithTag("app_volume_value").assertTextEquals("0%")
        set(playing)
        composeRule.onNodeWithTag("slider_app_volume").assertDoesNotExist()
        composeRule.onNodeWithTag("app_volume_message").assertTextContains("Chrome has no sound", substring = true)
        set(playing.copy(sessions = emptyList(), target = null))
        composeRule.onNodeWithTag("volume_target_system").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_media_mute").assertExists()
    }

    @Test
    fun statesWithoutAPlayerExplainWhatToDo() {
        show(MediaUiState(available = true, loading = false))
        val message = composeRule.onNodeWithTag("media_message")
        message.assertTextEquals("Nothing playing")
        composeRule.onNodeWithText("Play something on the PC to control it here.").assertExists()
        composeRule.onNodeWithTag("btn_media_play_pause").assertDoesNotExist()
        set(MediaUiState())
        message.assertTextContains("Looking for", substring = true)
        set(MediaUiState(supported = false, loading = false))
        message.assertTextContains("Update PcRemote", substring = true)
        set(MediaUiState(loading = false))
        message.assertTextEquals("Media control unavailable")
        tap("btn_media_vol_down")
        assertEquals("the volume works without a player", listOf(MediaAction.VOLUME_DOWN), screen.volume)
    }

    @Test
    fun playerWithoutTimeline_explainsWhySeekIsOff() {
        show(playing.copy(sessions = listOf(video.copy(canSeek = false, position = null, duration = null))))
        composeRule.onNodeWithTag("btn_media_fwd15").assertIsNotEnabled()
        composeRule.onNodeWithTag("media_progress").assertDoesNotExist()
        composeRule.onNodeWithTag("media_hint").assertTextContains("timeline", substring = true)
    }

    @Test
    fun videoControlsLieOverThePadAndSendOneKeyPerTap() {
        show(playing)
        tap("btn_video_controls")
        composeRule.onNodeWithTag("btn_video_controls").assertIsSelected()
        for (key in listOf("toggle_fullscreen", "exit_fullscreen", "zoom_in", "zoom_out", "zoom_off")) tap("video_$key")
        composeRule.onNodeWithTag("btn_close_video_controls").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("media_sheet").assertIsDisplayed()
        val win = listOf(KeyModifier.WIN)
        assertEquals(listOf(KeyMessage("f"), KeyMessage("escape"), KeyMessage("plus", win),
            KeyMessage("minus", win), KeyMessage("escape", win)), screen.keys)
        assertEquals(0, screen.closed + screen.commands.size + screen.messages.size)
    }

    @Test
    @Config(qualifiers = "w320dp-h470dp-mdpi")
    fun everythingStaysReachableInASmallWindow() = reachable()

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun everythingStaysReachableOnASide() = reachable()

    private fun reachable() {
        show(playing.copy(sessions = listOf(video, video.copy(id = "2", title = "Other"))))
        tap("btn_video_controls")
        tap("video_zoom_in")
        composeRule.onNodeWithTag("btn_close_video_controls").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_jump_media_selector").performClick()
        composeRule.onNodeWithTag("jump_player_2").performScrollTo().assertIsDisplayed().performClick()
        for (tag in listOf("media_title", "btn_media_play_pause", "btn_media_jump", "btn_media_vol_up")) {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithTag("btn_close_media").assertIsDisplayed()
        assertEquals(listOf("player 2"), screen.jumps)
    }

    @Test
    fun theLastButtonIsDoubleClickOrZoomAndStaysWhenNothingPlays() {
        show(MediaUiState(available = true, loading = false))
        composeRule.runOnIdle { state.value = state.value.copy(isMediaSheetOpen = false, dragLockEnabled = false) }
        composeRule.onNodeWithTag("double_click").performClick()
        composeRule.runOnIdle { state.value = state.value.copy(lastButton = LastButton.ZOOM) }
        composeRule.onNodeWithTag("zoom_2x").assertIsNotSelected().performClick()
        composeRule.onNodeWithTag("zoom_note").assertDoesNotExist()
        composeRule.runOnIdle { state.value = state.value.copy(zoomed = true, media = playing) }
        composeRule.onNodeWithText("Zoomed in 2×").assertIsDisplayed()
        composeRule.onNodeWithTag("zoom_2x").assertIsSelected().performClick()
        val win = listOf(KeyModifier.WIN)
        assertEquals(listOf(ClickMessage(MouseButton.LEFT, 2), KeyMessage("plus", win), KeyMessage("escape", win)), screen.messages)
        composeRule.runOnIdle { state.value = state.value.copy(connectionState = ConnectionState.Disconnected) }
        composeRule.onNodeWithTag("zoom_2x").assertDoesNotExist()
    }

    @Test
    fun aJumpSaysWhereTheCursorWent() {
        show(playing.copy(jumpedTo = "Brave, TCL TV"))
        composeRule.runOnIdle { state.value = state.value.copy(isMediaSheetOpen = false) }
        composeRule.onNodeWithTag("jump_note").assertTextEquals("Cursor moved to Brave, TCL TV")
        set(playing)
        composeRule.onNodeWithTag("jump_note").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun mainScreenPlaybackShowsForPlayingAndPausedSessionsAndDoesNotClickTheTouchpad() {
        val state = mutableStateOf(UiState(
            connectionState = ConnectionState.Connected("PC", "session"),
            hapticsEnabled = false,
        ))
        val padMessages = mutableListOf<ClientMessage>()
        composeRule.setContent {
            PcRemoteTheme {
                TouchpadScreen(
                    uiState = state.value,
                    onOpenConnectionSheet = {},
                    onToggleControls = {},
                    onToggleKeyboard = {},
                    onAutoJumpMedia = { screen.jumps += "auto"; true },
                    onSendMessage = { padMessages += it; true },
                    onMediaCommand = { action, offset -> screen.commands += action to offset; true },
                    onVideoKey = { screen.keys += it; true },
                )
            }
        }

        composeRule.onNodeWithTag("quick_playback").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = state.value.copy(
                media = MediaUiState(available = true, loading = false, sessions = listOf(video), target = video.id),
            )
        }
        composeRule.onNodeWithContentDescription("Jump to media").performTouchInput { click() }
        assertEquals(listOf("auto"), screen.jumps)
        composeRule.onNodeWithTag("double_click").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back 15 seconds").performTouchInput { click() }
        composeRule.onNodeWithContentDescription("Pause").performTouchInput { click() }
        composeRule.onNodeWithContentDescription("Forward 15 seconds").performTouchInput { click() }
        composeRule.onNodeWithContentDescription("Exit fullscreen").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Toggle fullscreen").assertIsDisplayed()
        composeRule.runOnIdle {
            state.value = state.value.copy(media = state.value.media.copy(videoFullscreen = false))
        }
        composeRule.onNodeWithContentDescription("Enter fullscreen").performTouchInput { click() }
        composeRule.onNodeWithContentDescription("Exit fullscreen").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = state.value.copy(media = state.value.media.copy(videoFullscreen = true))
        }
        composeRule.onNodeWithContentDescription("Enter fullscreen").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Exit fullscreen").performTouchInput { click() }
        assertEquals(
            listOf(
                MediaSessionAction.SEEK to -15f,
                MediaSessionAction.PLAY_PAUSE to 0f,
                MediaSessionAction.SEEK to 15f,
            ),
            screen.commands,
        )
        assertEquals(emptyList<ClientMessage>(), padMessages)
        assertEquals(listOf(KeyMessage("f"), KeyMessage("escape")), screen.keys)

        composeRule.runOnIdle {
            state.value = state.value.copy(
                media = state.value.media.copy(sessions = listOf(video.copy(status = "paused", canSeek = false))),
            )
        }
        composeRule.onNodeWithContentDescription("Play").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Forward 15 seconds").assertIsNotEnabled()
        composeRule.runOnIdle { state.value = state.value.copy(isMediaSheetOpen = true) }
        composeRule.onNodeWithTag("quick_playback").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = state.value.copy(isMediaSheetOpen = false, connectionState = ConnectionState.Disconnected)
        }
        composeRule.onNodeWithTag("quick_playback").assertDoesNotExist()
    }
}
