package com.pcremote.client

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Assert.assertEquals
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

    private val commands = mutableListOf<Pair<MediaSessionAction, Float>>()
    private val volume = mutableListOf<MediaAction>()
    private val selected = mutableListOf<String?>()
    private var closed = 0

    private fun show(media: MediaUiState) {
        composeRule.setContent {
            PcRemoteTheme {
                MediaSheet(
                    media = media,
                    hapticsEnabled = false,
                    onCommand = { action, offset -> commands += action to offset; true },
                    onVolume = { volume += it; true },
                    onSelectSession = { selected += it; true },
                    onClose = { closed += 1 },
                    liveClock = false,
                )
            }
        }
    }

    @Test
    fun nowPlaying_showsTitleAndPosition_andButtonsSendCommands() {
        show(MediaUiState(available = true, loading = false, sessions = listOf(video), target = "chrome.exe"))

        composeRule.onNodeWithTag("media_title").assertTextContains("Lofi beats to relax to")
        composeRule.onNodeWithTag("media_status").assertTextContains("Chrome · Playing")
        composeRule.onNodeWithTag("media_position").assertTextContains("1:05")

        composeRule.onNodeWithTag("btn_media_back15").performClick()
        composeRule.onNodeWithTag("btn_media_play_pause").performClick()
        composeRule.onNodeWithTag("btn_media_fwd15").performClick()
        composeRule.onNodeWithTag("btn_media_previous").performClick()
        composeRule.onNodeWithTag("btn_media_next").assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag("btn_media_mute").performClick()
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
    fun severalSessions_showChips_andTappingOnePinsIt() {
        val spotify = MediaSessionInfo(id = "Spotify.exe", app = "Spotify", title = "Song", status = "paused")
        show(MediaUiState(available = true, loading = false, sessions = listOf(video, spotify), target = "chrome.exe"))

        composeRule.onNodeWithTag("media_chip_Spotify.exe").performClick()
        composeRule.onNodeWithTag("media_chip_auto").performClick()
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
}
