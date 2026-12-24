package com.pcremote.client

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.jumpRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Jump list over the touchpad, opened from the quick row and from the Media panel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // the legacy mode cannot hit-test the panel's rounded shape
@Config(sdk = [35], qualifiers = "w412dp-h924dp-mdpi")
class JumpListTest {

    @get:Rule
    val rule = createComposeRule()

    private val brave = MediaSessionInfo("Brave", "Brave", "Relaxing jazz for a slow evening", artist = "Cozy Cafe",
        status = "playing", position = 754.0, duration = 3600.0, canPlayPause = true, canSeek = true, current = true,
        canJump = true, underCursor = true, displayName = "Main")
    private val spotify = MediaSessionInfo("Spotify", "Spotify", "Night Drive", status = "paused", canJump = true,
        displayName = "Main")
    private val tabs = listOf(
        BrowserTab("1-1", "Brave", "Rain sounds for deep sleep - YouTube", "muted", displayName = "Bal"),
        BrowserTab("1-2", "Brave", "Relaxing jazz for a slow evening - YouTube", selected = true, underCursor = true,
            displayName = "Main"),
        BrowserTab("1-3", "Brave", "Aurora borealis in 4K - YouTube", selected = true, displayName = "TCL TV"),
        BrowserTab("1-4", "Brave", "Football highlights, matchday 14: all the goals - YouTube", displayName = "TCL TV"),
    )
    private val plain = MediaUiState(available = true, loading = false, sessions = listOf(brave, spotify),
        target = brave.id, canTargetFullscreen = true)
    private val listed = plain.copy(canListTabs = true, tabs = tabs)
    private val state = mutableStateOf(UiState(connectionState = ConnectionState.Connected("PC", "s"),
        hapticsEnabled = false, media = listed))
    private val screen = MediaScreen()
    private lateinit var back: OnBackPressedDispatcher

    private fun show(media: MediaUiState, panel: Boolean = false) {
        state.value = state.value.copy(media = media, isMediaSheetOpen = panel)
        rule.setContent {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            screen.Content(state.value)
        }
    }

    private fun set(media: MediaUiState) = rule.runOnIdle { state.value = state.value.copy(media = media) }
    private fun open() = rule.onNodeWithTag("btn_jump_media_selector").performClick()
    private fun assertClosed() = rule.onNodeWithTag("jump_list").assertDoesNotExist()

    @Test
    fun rowsAreTabsWithSoundAndPlayersWithoutSuchATab() {
        val rows = listed.jumpRows()
        assertEquals(listOf("1-1", "1-2", "1-3", "1-4", "Spotify"), rows.map { it.id })
        assertEquals("only the controlled one is lit", listOf("1-2"), rows.filter { it.current }.map { it.id })
        assertEquals(listOf("Brave · Bal · Muted", "Brave · Main"), rows.take(2).map { it.about })
        assertEquals("Spotify · Main · Paused", rows.last().about)
        assertEquals("Football highlights, matchday 14: all the goals", rows[3].title)
        assertEquals("tabs count only while the PC lists them", listOf("Brave", "Spotify"),
            listed.copy(canListTabs = false).jumpRows().map { it.id })
        val lost = plain.copy(target = null, sessions = listOf(brave.copy(canJump = false, title = ""), spotify.copy(status = "stopped")))
        assertEquals("Brave · Window not located", lost.jumpRows().single().about)
        assertTrue(lost.jumpRows().single().run { this.lost && !canFullscreen && title == "Brave" })
        assertFalse(plain.copy(canTargetFullscreen = false).jumpRows().any { it.canFullscreen })
    }

    @Test
    fun everyRowJumpsAndCanEndInFullscreen() {
        show(listed)
        rule.onNodeWithTag("btn_jump_media_selector").assertTextEquals("5")
            .assertContentDescriptionEquals("Choose media, 5 places")
        rule.onNodeWithContentDescription("Jump to media").performClick()
        open()
        rule.waitForIdle()
        assertEquals("opening asks for a fresh list", 1, screen.listed)
        rule.onNodeWithTag("jump_tab_1-2").assertIsSelected().assertHeightIsAtLeast(60.dp)
        rule.onNodeWithTag("jump_tab_1-1").assertIsNotSelected()
        rule.onNodeWithTag("jump_tab_1-4").performScrollTo().performClick()
        assertClosed()
        open()
        rule.onNodeWithTag("jump_tab_fullscreen_1-3").performClick()
        open()
        rule.onNodeWithTag("jump_player_Spotify").performScrollTo().performClick()
        open()
        rule.onNodeWithTag("jump_player_fullscreen_Spotify").performScrollTo().performClick()
        assertEquals(listOf("auto", "tab 1-4", "tab 1-3 fullscreen", "player Spotify", "player Spotify fullscreen"), screen.jumps)
    }

    @Test
    fun tapOutsideBackAndTheButtonCloseItWithoutTouchingThePc() {
        show(plain)
        open()
        rule.onNodeWithTag("pad_card_scrim").performTouchInput { click(Offset(40f, 40f)) }
        assertClosed()
        open()
        open()
        assertClosed()
        open()
        rule.runOnIdle { back.onBackPressed() }
        assertClosed()
        assertTrue(screen.messages.isEmpty() && screen.jumps.isEmpty())
    }

    @Test
    fun oneSourceHasNoListUnlessThePcCouldNotCheckEveryTab() {
        val one = plain.copy(sessions = listOf(brave), canListTabs = true)
        show(one)
        rule.onNodeWithTag("btn_jump_media_selector").assertDoesNotExist()
        rule.onNodeWithText("Jump").assertIsDisplayed().performClick()
        assertEquals(listOf("auto"), screen.jumps)
        set(one.copy(tabs = tabs.take(2)))
        rule.onNodeWithTag("btn_jump_media_selector").assertTextEquals("2")
        set(one.copy(tabsComplete = false))
        open()
        rule.onNodeWithText("Some tabs could not be checked.").assertIsDisplayed()
        set(one.copy(tabsComplete = false, tabsLoading = true))
        rule.onNodeWithText("Looking for playing tabs…").assertIsDisplayed()
    }

    @Test
    fun aPinnedPlayerCanBeLetGo() {
        show(plain)
        open()
        rule.onNodeWithTag("jump_auto").assertDoesNotExist()
        set(plain.copy(pinnedSession = spotify.id, target = spotify.id))
        rule.onNodeWithTag("jump_player_Spotify").assertIsSelected()
        rule.onNodeWithTag("jump_auto").performClick()
        assertEquals(listOf("unpin"), screen.jumps)
    }

    @Test
    fun theMediaPanelOpensTheSameListOverThePad() {
        show(listed, panel = true)
        rule.onNodeWithTag("media_status", useUnmergedTree = true).assertTextEquals("Brave · Playing")
        open()
        rule.onNodeWithTag("jump_tab_fullscreen_1-1").performClick()
        assertClosed()
        assertEquals(listOf("tab 1-1 fullscreen"), screen.jumps)
        val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
        val sheet = rule.onNodeWithTag("media_sheet").fetchSemanticsNode().boundsInRoot
        assertTrue("the pad stays usable above the panel", pad.height >= 128 && pad.bottom <= sheet.top)
    }
}
