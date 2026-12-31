package com.pcremote.client

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.data.LastButton
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.connection.SettingsSheetContent
import com.pcremote.client.ui.connection.ShortcutSettings
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.theme.SlateSurface
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the screens of the "Media controls v2" mockup and the other panels to PNG files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class MediaScreenshotTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val harbour = MediaSessionInfo("Brave", "Brave", "Harbour timelapse at dusk", "Slow Shores", "playing",
        position = 520.0, duration = 2553.0, canPlayPause = true, canSeek = true, canNext = true, canPrevious = true,
        current = true, appVolume = 80, appMuted = false, canJump = true, displayName = "Main display")
    private val others = listOf(
        harbour.copy(id = "2", title = "Sourdough basics, part 2: shaping, proofing and baking", status = "paused"),
        harbour.copy(id = "3", app = "Firefox", title = "Evening piano, two hours", displayName = "Display 2"),
        harbour.copy(id = "4", app = "Chrome", title = "Building a cedar bench", status = "paused", displayName = "Display 3"),
        harbour.copy(id = "5", app = "Spotify", title = "Weekly tech round-up", displayName = "Display 2"),
    )

    private fun media(count: Int) = MediaUiState(available = true, loading = false, target = harbour.id.takeIf { count > 0 },
        sessions = (listOf(harbour) + others).take(count), canTargetFullscreen = true, videoFullscreen = false, systemMuted = false)

    private val main = DisplayInfo("main", "Main display", 0, 0, 3840, 2160, 1.75, 60.0, primary = true)
    private val base = UiState(
        connectionState = ConnectionState.Connected("DESKTOP-4K7TV2B", "s"), hapticsEnabled = false,
        displays = DisplayUiState(available = true, displays = listOf(main, main.copy(id = "2"), main.copy(id = "3"))),
        media = media(2),
    )
    private val panel = base.copy(isMediaSheetOpen = true)
    private val state = mutableStateOf(base)
    private val screen = MediaScreen()

    private fun shoot(name: String, value: UiState, list: Boolean = false, video: Boolean = false) {
        rule.runOnIdle { state.value = value }
        if (list) rule.onNodeWithTag("btn_jump_media_selector").performClick()
        if (video) rule.onNodeWithTag("btn_video_controls").performClick()
        rule.runOnIdle { rule.activity.saveScreenshot(name) }
        // Another panel state closes the card again.
        if (list || video) rule.runOnIdle { state.value = value.copy(isKeyboardSheetOpen = true) }
        rule.waitForIdle()
    }

    private fun mainScreens(size: String) {
        rule.setContent { screen.Content(state.value) }
        shoot("main$size", base)
        shoot("main-one$size", base.copy(media = media(1)))
        shoot("main-idle$size", base.copy(media = media(0), lastButton = LastButton.ZOOM))
        shoot("main-list$size", base, list = true)
        shoot("main-many$size", base.copy(media = media(5)), list = true)
        shoot("main-jumped$size", base.copy(media = media(2).copy(jumpedTo = "Brave, Main display", systemMuted = true)))
        shoot("main-zoomed$size", base.copy(lastButton = LastButton.ZOOM, zoomed = true))
        shoot("media$size", panel)
        shoot("media-one$size", panel.copy(media = media(1)))
        shoot("media-idle$size", panel.copy(media = media(0)))
        shoot("media-app$size", panel.copy(mediaVolumeTarget = MediaVolumeTarget.ACTIVE_MEDIA))
        shoot("media-app-muted$size", panel.copy(mediaVolumeTarget = MediaVolumeTarget.ACTIVE_MEDIA, media = media(2).copy(
            sessions = listOf(harbour.copy(appMuted = true, status = "paused", canSeek = false, position = null), others[0]))))
        shoot("media-list$size", panel, list = true)
        shoot("media-video$size", panel, video = true)
    }

    @Test
    fun mockupScreens() = mainScreens("")

    @Test
    @Config(qualifiers = "w360dp-h752dp-xhdpi")
    fun mockupScreensOnASmallPhone() = mainScreens("-small")

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun mockupScreensOnATinyPhone() = mainScreens("-tiny")

    @Test
    @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun mockupScreensOnASide() = mainScreens("-side")

    @Test
    fun otherPanels() {
        val link = ConnectionState.Connected("Living Room PC", "synthetic")
        val state = base.copy(connectionState = link, currentHost = "192.0.2.108", focusVideoForFullscreen = true,
            discoveredHosts = listOf(DiscoveredHost("192.0.2.108", 9876, "Living Room PC", authRequired = true)))
        val scene = mutableStateOf("settings")
        rule.setContent {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize()) {
                    val sheet = Modifier.background(SlateSurface).padding(horizontal = 16.dp, vertical = 8.dp)
                    when (scene.value) {
                        "pin" -> ConnectionSheetContent(state.copy(
                            connectionState = ConnectionState.PinRequired("Living room", "Check the PC PIN and try again."),
                            scanFailed = true), {}, { _, _, _ -> }, {}, {})
                        "connect" -> ConnectionSheetContent(state, {}, { _, _, _ -> }, {}, {}, sheet)
                        "settings", "settings-end" -> SettingsSheetContent(state.copy(dragLockEnabled = false),
                            {}, {}, {}, {}, {}, {}, sheet)
                        "shortcuts" -> ShortcutSettings(KeyboardShortcut.defaults, {}, {})
                        "keyboard" -> KeyboardSheet(false, { false }, {}, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
        for (name in listOf("settings", "settings-end", "connect", "shortcuts", "keyboard", "pin")) {
            scene.value = name
            if (name == "settings-end") rule.onNodeWithTag("btn_quick_buttons").performScrollTo()
            rule.runOnIdle { rule.activity.saveScreenshot(name) }
        }
    }
}
