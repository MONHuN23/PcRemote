package com.pcremote.client

import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.media.VideoControlsPanel
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val video = MediaSessionInfo(
        id = "chrome.exe", app = "Chrome", title = "Lofi beats to relax to", artist = "Lofi Girl",
        status = "playing", position = 65.0, duration = 3600.0,
        canPlayPause = true, canSeek = true, canNext = false, canPrevious = true,
    )

    private val jumps = mutableListOf<String>()
    private val keys = mutableListOf<KeyMessage>()

    @Test
    fun videoMenuSendsOneKeyPerSelectionWithoutSession() {
        show(MediaUiState())
        composeRule.onNodeWithText("Video").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertExists()
        composeRule.onNodeWithText("Video controls").assertIsDisplayed()
        composeRule.onNodeWithText("FULLSCREEN").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("WINDOWS MAGNIFIER").performScrollTo().assertIsDisplayed()
        for (label in listOf("Toggle fullscreen", "Exit fullscreen", "Zoom in", "Zoom out", "Zoom off")) {
            composeRule.onNodeWithText(label).performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("btn_close_video_controls").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertDoesNotExist()
        val win = listOf(KeyModifier.WIN)
        assertEquals(listOf(KeyMessage("f"), KeyMessage("escape"), KeyMessage("plus", win),
            KeyMessage("minus", win), KeyMessage("escape", win)), keys)
        assertEquals(0, commands.size + selected.size + volume.size)
    }

    @Test
    fun videoControlsPanel_targetedHintDisabledStateAndShortViewportScroll() {
        val targeted = mutableStateOf(true)
        val enabled = mutableStateOf(false)
        var closeCount = 0
        val sent = mutableListOf<KeyMessage>()
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.width(320.dp).height(220.dp)) {
                    VideoControlsPanel(
                        targeted = targeted.value,
                        enabled = enabled.value,
                        onClose = { closeCount += 1 },
                        send = { sent += it },
                    )
                }
            }
        }
        composeRule.onNodeWithText("Brings the selected video window forward. Keep its tab visible.")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_toggle_fullscreen").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("video_zoom_out").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_close_video_controls").assertIsDisplayed().performClick()
        assertEquals(1, closeCount)
        assertTrue(sent.isEmpty())

        composeRule.runOnIdle {
            targeted.value = false
            enabled.value = true
        }
        composeRule.onNodeWithText("If fullscreen doesn't respond, click the video once and retry.")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Magnifies the screen around your cursor.")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_zoom_out").performScrollTo().performClick()
        assertEquals(listOf(KeyMessage("minus", listOf(KeyModifier.WIN))), sent)
    }

    private val commands = mutableListOf<Pair<MediaSessionAction, Float>>()
    private val volume = mutableListOf<MediaAction>()
    private val selected = mutableListOf<String?>()
    private var closed = 0

    private fun show(
        media: MediaUiState,
        volumeTarget: com.pcremote.client.data.MediaVolumeTarget = com.pcremote.client.data.MediaVolumeTarget.SYSTEM,
        onVolumeTargetChange: (com.pcremote.client.data.MediaVolumeTarget) -> Unit = {},
        onAutoJumpMedia: (() -> Boolean)? = null,
    ) {
        composeRule.setContent {
            PcRemoteTheme {
                MediaSheet(
                    media = media,
                    hapticsEnabled = false,
                    onCommand = { action, offset -> commands += action to offset; true },
                    onVideoKey = { keys += it; true },
                    onVolume = { volume += it; true },
                    onJumpMedia = { jumps += it; true },
                    onAutoJumpMedia = onAutoJumpMedia,
                    volumeTarget = volumeTarget,
                    onVolumeTargetChange = onVolumeTargetChange,
                    onSelectSession = { selected += it; true },
                    onClose = { closed += 1 },
                    liveClock = false,
                )
            }
        }
    }

    @Test
    fun volumeNamesTheTargetApp() {
        show(
            MediaUiState(available = true, loading = false, sessions = listOf(video.copy(appVolume = 0)), target = video.id),
            volumeTarget = com.pcremote.client.data.MediaVolumeTarget.ACTIVE_MEDIA,
        )
        composeRule.onNodeWithText("Chrome volume").assertExists()
        composeRule.onNodeWithTag("slider_app_volume").assertExists()
        composeRule.onNodeWithText("0%").assertExists()
    }

    @Test
    fun activeMediaUnavailableShowsDisabledSliderAndFallbackButton() {
        val switched = mutableListOf<com.pcremote.client.data.MediaVolumeTarget>()
        show(
            MediaUiState(available = true, loading = false, sessions = listOf(video.copy(app = "VLC", appVolume = null)), target = video.id),
            volumeTarget = com.pcremote.client.data.MediaVolumeTarget.ACTIVE_MEDIA,
            onVolumeTargetChange = { switched += it },
        )
        composeRule.onNodeWithText("VLC volume").assertExists()
        composeRule.onNodeWithText("—").assertExists()
        composeRule.onNodeWithTag("slider_app_volume").assertIsNotEnabled()
        composeRule.onNodeWithTag("btn_fallback_system_volume").performScrollTo().performClick()
        assertEquals(listOf(com.pcremote.client.data.MediaVolumeTarget.SYSTEM), switched)
    }

    @Test
    fun nowPlaying_showsTitleAndPosition_andButtonsSendCommands() {
        show(MediaUiState(available = true, loading = false, sessions = listOf(video), target = "chrome.exe"))

        composeRule.onNodeWithTag("slider_app_volume").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_jump_media_selector").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Jump to Media").assertIsDisplayed()
        composeRule.onNodeWithTag("media_title").assertTextContains("Lofi beats to relax to")
        composeRule.onNodeWithTag("media_status").assertTextContains("Chrome · Playing")
        composeRule.onNodeWithTag("media_position").assertTextContains("1:05")

        composeRule.onNodeWithTag("btn_media_back15").performClick()
        composeRule.onNodeWithTag("btn_media_play_pause").performClick()
        composeRule.onNodeWithTag("btn_media_fwd15").performClick()
        composeRule.onNodeWithTag("btn_media_previous").performClick()
        composeRule.onNodeWithTag("btn_media_next").assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag("btn_media_mute").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_media").performClick()

        assertEquals(
            listOf(
                MediaSessionAction.SEEK to -15f,
                MediaSessionAction.PLAY_PAUSE to 0f,
                MediaSessionAction.SEEK to 15f,
                MediaSessionAction.PREVIOUS to 0f,
            ),
            commands,
        )
        assertEquals(listOf(MediaAction.VOLUME_MUTE), volume)
        assertEquals(1, closed)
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
                    onOpenSettingsSheet = {},
                    onToggleKeyboard = {},
                    onJumpMedia = { jumps += it; true },
                    onSendMessage = { padMessages += it; true },
                    onMediaCommand = { action, offset -> commands += action to offset; true },
                    onVideoKey = { keys += it; true },
                )
            }
        }

        composeRule.onNodeWithTag("quick_playback").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = state.value.copy(
                media = MediaUiState(available = true, loading = false, sessions = listOf(video), target = video.id),
            )
        }
        composeRule.onNodeWithContentDescription("Jump to Media").performTouchInput { click() }
        assertEquals(listOf(video.id), jumps)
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
            commands,
        )
        assertEquals(emptyList<ClientMessage>(), padMessages)
        assertEquals(listOf(KeyMessage("f"), KeyMessage("escape")), keys)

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

    @Test
    fun jumpOffersPlayingAndPausedDestinations() {
        var autoJumps = 0
        val tvVideo = video.copy(
            id = "brave.exe", app = "Brave", title = "TV video",
            canJump = true, underCursor = true, displayName = "TCL TV",
        )
        val paused = video.copy(
            id = "vlc", app = "VLC", title = "Paused movie", status = "paused",
            canJump = false, displayName = null,
        )
        show(
            MediaUiState(available = true, loading = false, sessions = listOf(tvVideo, paused), target = tvVideo.id),
            onAutoJumpMedia = { autoJumps += 1; true },
        )
        // Primary Jump executes immediately without opening selector.
        composeRule.onNodeWithContentDescription("Jump to Media").performClick()
        assertEquals(1, autoJumps)
        assertTrue(jumps.isEmpty())

        // Upward chevron opens selector showing display name, cursor badge, and unlocatable warning.
        composeRule.onNodeWithTag("btn_jump_media_selector").performClick()
        composeRule.onNodeWithText("Brave · Playing · TCL TV").assertIsDisplayed()
        composeRule.onNodeWithText("Cursor display").assertIsDisplayed()
        composeRule.onNodeWithText("VLC · Paused · Window not located").assertIsDisplayed()
        // An older PC can't list tabs: no empty section, no frame button.
        composeRule.onNodeWithText("BROWSER TABS WITH SOUND").assertDoesNotExist()
        composeRule.onNodeWithText("Tap a row to jump there.").assertIsDisplayed()
        composeRule.onNodeWithText("Paused movie").performClick()
        assertEquals(listOf(paused.id), jumps)
    }

    @Test
    fun severalSessions_showChips_andTappingOnePinsIt() {
        val spotify = MediaSessionInfo(id = "Spotify.exe", app = "Spotify", title = "Song", status = "paused")
        show(MediaUiState(available = true, loading = false, sessions = listOf(video, spotify), target = "chrome.exe"))

        composeRule.onNodeWithTag("media_chip_Spotify.exe").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("media_chip_auto").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("Spotify.exe", null), selected)
    }

    @Test
    fun emptyAndUnsupportedStates_explainWhatToDo() {
        show(MediaUiState(available = true, loading = false))
        composeRule.onNodeWithTag("media_message").assertTextContains("Nothing is playing", substring = true)
        composeRule.onNodeWithTag("btn_media_play_pause").assertIsNotEnabled()
    }

    @Test
    fun olderPc_asksForUpdate() {
        show(MediaUiState(supported = false, loading = false))
        composeRule.onNodeWithTag("media_message").assertTextContains("Update PcRemote", substring = true)
    }

    @Test
    fun playerWithoutTimeline_explainsWhySeekIsOff() {
        val radio = video.copy(canSeek = false, position = null, duration = null)
        show(MediaUiState(available = true, loading = false, sessions = listOf(radio), target = "chrome.exe"))
        composeRule.onNodeWithTag("btn_media_fwd15").assertIsNotEnabled()
        composeRule.onNodeWithTag("media_hint").assertTextContains("timeline", substring = true)
    }

    @Test
    fun videoControlsPanel_insideMediaSheet_remainsUsableAtCompact320x470dp() {
        val active = video.copy(appVolume = 65)
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.width(320.dp).height(470.dp)) {
                    MediaSheet(
                        media = MediaUiState(available = true, loading = false, sessions = listOf(active), target = active.id),
                        hapticsEnabled = false,
                        onCommand = { action, offset -> commands += action to offset; true },
                        onVideoKey = { keys += it; true },
                        onVolume = { volume += it; true },
                        onJumpMedia = { jumps += it; true },
                        onSelectSession = { selected += it; true },
                        onClose = { closed += 1 },
                        liveClock = false,
                    )
                }
            }
        }
        composeRule.onNodeWithTag("btn_video_controls").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("media_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("video_toggle_fullscreen").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_zoom_in").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_media").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_media_play_pause").performScrollTo().assertIsDisplayed()
        assertEquals(listOf(KeyMessage("plus", listOf(KeyModifier.WIN))), keys)
    }

    @Test
    @Config(qualifiers = "w390dp-h628dp-mdpi")
    fun videoControlsPanel_insideMediaSheet_remainsUsableAtPortrait390x628dp() {
        val active = video.copy(appVolume = 65)
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.width(390.dp).height(628.dp)) {
                    MediaSheet(
                        media = MediaUiState(available = true, loading = false, sessions = listOf(active), target = active.id),
                        hapticsEnabled = false,
                        onCommand = { action, offset -> commands += action to offset; true },
                        onVideoKey = { keys += it; true },
                        onVolume = { volume += it; true },
                        onJumpMedia = { jumps += it; true },
                        onSelectSession = { selected += it; true },
                        onClose = { closed += 1 },
                        liveClock = false,
                    )
                }
            }
        }
        composeRule.onNodeWithTag("btn_video_controls").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("media_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("video_toggle_fullscreen").assertIsDisplayed()
        composeRule.onNodeWithTag("video_zoom_off").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("btn_close_media").assertIsDisplayed()
        assertEquals(listOf(KeyMessage("escape", listOf(KeyModifier.WIN))), keys)
    }

    @Test
    fun backHandler_closesVideoControlsWithoutClosingMediaSheet() {
        var backDispatcher: OnBackPressedDispatcher? = null
        composeRule.setContent {
            PcRemoteTheme {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                MediaSheet(
                    media = MediaUiState(available = true, loading = false, sessions = listOf(video), target = video.id),
                    hapticsEnabled = false,
                    onCommand = { action, offset -> commands += action to offset; true },
                    onVideoKey = { keys += it; true },
                    onVolume = { volume += it; true },
                    onJumpMedia = { jumps += it; true },
                    onSelectSession = { selected += it; true },
                    onClose = { closed += 1 },
                    liveClock = false,
                )
            }
        }

        composeRule.onNodeWithTag("btn_video_controls").performClick()
        composeRule.onNodeWithTag("video_controls_panel").assertIsDisplayed()
        composeRule.runOnIdle { requireNotNull(backDispatcher).onBackPressed() }
        composeRule.onNodeWithTag("video_controls_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("media_sheet").assertIsDisplayed()
        assertEquals(0, closed)
    }
}
