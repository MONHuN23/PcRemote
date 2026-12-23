package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** The Jump list on the main screen and in the Media panel, with the mockup's videos. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h924dp-xxhdpi")
class JumpPickerTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
    private val idle = MediaUiState(available = true, loading = false, sessions = listOf(brave, spotify),
        target = brave.id, canListTabs = true)
    private val main = DisplayInfo("main", "Main", width = 3840, height = 2160, primary = true, cursor = true)
    private val media = mutableStateOf(idle)
    private val jumps = mutableListOf<Pair<String, Boolean>>()
    private val players = mutableListOf<String>()
    private var opened = 0

    private fun show(panel: Boolean = false) {
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize()) {
                    val state = UiState(connectionState = ConnectionState.Connected("Living Room PC", "s"),
                        currentHost = "Living Room PC", dragLockEnabled = true, hapticsEnabled = false,
                        isMediaSheetOpen = panel, media = media.value, displays = DisplayUiState(available = true,
                            displays = listOf(main, main.copy(id = "b", cursor = false), main.copy(id = "t", cursor = false))))
                    TouchpadScreen(state, {}, {}, {}, { true },
                        onJumpMedia = { players += it; true },
                        onOpenMediaTabs = { opened += 1 },
                        onJumpTab = { id, fullscreen -> jumps += id to fullscreen; true })
                    if (panel) MediaSheet(media.value, false, { _, _ -> true }, { true }, { true }, { true }, {},
                        Modifier.align(Alignment.BottomCenter), liveClock = false,
                        onJumpMedia = { players += it; true },
                        onOpenMediaTabs = { opened += 1 },
                        onJumpTab = { id, fullscreen -> jumps += id to fullscreen; true })
                }
            }
        }
    }

    private fun open() = composeRule.onNodeWithTag("btn_jump_media_selector").performClick()

    private fun set(value: MediaUiState) {
        composeRule.runOnIdle { media.value = value }
        composeRule.waitForIdle()
    }

    /** Draws every window of the app (the list is a window of its own) into one picture. */
    private fun capture(name: String) = composeRule.runOnIdle {
        val global = ReflectionHelpers.callStaticMethod<Any>(Class.forName("android.view.WindowManagerGlobal"), "getInstance")
        val views = ReflectionHelpers.getField<List<View>>(global, "mViews")
        val bitmap = Bitmap.createBitmap(views[0].width, views[0].height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in views) {
            val at = view.layoutParams as? WindowManager.LayoutParams
            canvas.save()
            if (view !== views[0] && at != null) canvas.translate(at.x.toFloat(), at.y.toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        val out = File("build/reports/tests/screenshots/$name.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test
    fun listShowsEveryTabAndBothTapsJump() {
        show()
        open()
        assertEquals(1, opened)
        set(idle.copy(tabs = tabs))
        composeRule.onNodeWithText("Jump to media").assertIsDisplayed()
        composeRule.onNodeWithText("Football highlights, matchday 14: all the goals").assertIsDisplayed()
        composeRule.onNodeWithText("Brave · Bal").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("Muted in the browser").assertCountEquals(1)
        composeRule.onNodeWithText("Cursor display").assertIsDisplayed()
        composeRule.onNodeWithText("Spotify · Paused · Main").assertIsDisplayed()
        composeRule.onNodeWithTag("jump_player_Brave").assertDoesNotExist() // its tab is listed
        composeRule.onNodeWithTag("jump_tab_1-3").assertHeightIsAtLeast(64.dp)
        capture("jump-list")

        composeRule.onNodeWithTag("jump_tab_1-4").performClick()
        composeRule.onNodeWithTag("jump_list").assertDoesNotExist()
        open()
        composeRule.onNodeWithTag("jump_tab_fullscreen_1-3").performClick()
        open()
        composeRule.onNodeWithTag("jump_player_Spotify").performScrollTo().performClick()
        assertEquals(listOf("1-4" to false, "1-3" to true), jumps)
        assertEquals(listOf("Spotify"), players)
        assertEquals(3, opened)
    }

    @Test
    fun loadingEmptyAndPartialStates() {
        show()
        open()
        set(idle.copy(tabsLoading = true))
        composeRule.onNodeWithText("Looking for playing tabs…").assertIsDisplayed()
        capture("jump-loading")
        set(idle.copy(sessions = listOf(brave.copy(status = "paused"), spotify)))
        composeRule.onNodeWithText("No browser tab is playing sound.").assertIsDisplayed()
        composeRule.onNodeWithText("Brave · Paused · Main").assertIsDisplayed()
        capture("jump-empty")
        set(idle.copy(tabs = tabs.take(2), tabsComplete = false))
        composeRule.onNodeWithText("Some tabs could not be checked.").assertIsDisplayed()
        capture("jump-partial")
        set(idle.copy(tabsComplete = false))
        composeRule.onNodeWithText("Some tabs could not be checked.").assertIsDisplayed()
        composeRule.onNodeWithText("No browser tab is playing sound.").assertDoesNotExist()
        composeRule.onNodeWithText("Looking for playing tabs…").assertDoesNotExist()
    }

    @Test
    fun theArrowShowsForOneBrowserThatCanListItsTabs() {
        media.value = idle.copy(sessions = listOf(brave), canListTabs = false)
        show()
        composeRule.onNodeWithTag("btn_jump_media_selector").assertDoesNotExist()
        set(idle.copy(sessions = listOf(brave)))
        open()
        set(idle.copy(sessions = listOf(brave), tabs = tabs))
        composeRule.onNodeWithText("OTHER PLAYERS").assertDoesNotExist()
        composeRule.onNodeWithTag("jump_tab_1-1").assertIsDisplayed()
    }

    @Test
    fun panelListWorksToo() {
        show(panel = true)
        open()
        set(idle.copy(tabs = tabs))
        capture("jump-panel")
        composeRule.onNodeWithTag("jump_tab_fullscreen_1-1").performScrollTo().performClick()
        assertEquals(listOf("1-1" to true), jumps)
    }
}
