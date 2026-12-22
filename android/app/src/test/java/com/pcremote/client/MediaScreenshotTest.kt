package com.pcremote.client

import androidx.compose.runtime.mutableStateOf
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.connection.SettingsSheetContent
import com.pcremote.client.ui.connection.ShortcutSettings
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.data.KeyboardShortcut
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.theme.SlateSurface
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the media card on the main screen to a PNG (CI uploads it with the test reports). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class MediaScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun mediaCardOnMainScreen() {
        val chrome = MediaSessionInfo(
            id = "Brave", app = "Brave", title = "Evening playlist",
            artist = "Living room", status = "playing", position = 102.0, duration = 536.0,
            appVolume = 42, canJump = true, canPlayPause = true, canSeek = true,
            canNext = true, canPrevious = true, current = true,
        )
        val spotify = MediaSessionInfo(
            id = "Music", app = "Music", title = "Song", status = "paused",
            canPlayPause = true, canNext = true, canPrevious = true,
        )
        val media = MediaUiState(
            available = true, loading = false, sessions = listOf(chrome, spotify), target = chrome.id,
        )
        val state = UiState(
            connectionState = ConnectionState.Connected("Living Room PC", "s1"),
            isMediaSheetOpen = true,
            media = media,
        )
        composeRule.setContent {
            PcRemoteTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    TouchpadScreen(
                        uiState = state,
                        onOpenConnectionSheet = {},
                        onOpenSettingsSheet = {},
                        onToggleKeyboard = {},
                        onSendMessage = { true },
                    )
                    MediaSheet(
                        media = media,
                        hapticsEnabled = false,
                        onCommand = { _, _ -> true },
                        onVideoKey = { true },
                        onVolume = { true },
                        onSelectSession = { true },
                        onClose = {},
                        modifier = Modifier.align(Alignment.BottomCenter),
                        liveClock = false,
                    )
                }
            }
        }
        try {
            composeRule.waitForIdle()
            val view = composeRule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val out = File("build/reports/tests/screenshots/media-card.png")
            out.parentFile?.mkdirs()
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("wrote ${out.absolutePath}")
        } catch (e: Throwable) {
            assumeNoException("screenshot rendering not available here", e)
        }
    }

    @Test
    fun syntheticPanelExamples() {
        val link = ConnectionState.Connected("Living Room PC", "synthetic")
        val song = MediaSessionInfo("brave", "Brave", "Evening playlist", status = "playing",
            canJump = true, canPlayPause = true, canSeek = true)
        val main = DisplayInfo("main", "Main", 0, 0, 3840, 2160, 1.75, 60.0, primary = true)
        val state = UiState(connectionState = link, currentHost = "192.0.2.108", focusVideoForFullscreen = true,
            discoveredHosts = listOf(DiscoveredHost("192.0.2.108", 9876, "Living Room PC", authRequired = true)),
            media = MediaUiState(available = true, loading = false, sessions = listOf(song), target = song.id),
            displays = DisplayUiState(available = true, displays = listOf(main,
                main.copy(id = "bal", name = "Bal", x = 3840, primary = false),
                main.copy(id = "tv", name = "TCL TV", x = 7680, primary = false, cursor = true))))
        val scene = mutableStateOf("home")
        composeRule.setContent {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize()) {
                    when (scene.value) {
                        "pin" -> ConnectionSheetContent(state.copy(
                            connectionState = ConnectionState.PinRequired("Living room", "Check the PC PIN and try again."),
                            scanFailed = true), {}, { _, _, _ -> }, {}, {})
                        "connect" -> ConnectionSheetContent(state, {}, { _, _, _ -> }, {}, {},
                            Modifier.background(SlateSurface).padding(horizontal = 16.dp, vertical = 8.dp))
                        "settings" -> SettingsSheetContent(state.copy(dragLockEnabled = false),
                            {}, {}, {}, {}, {}, {},
                            Modifier.background(SlateSurface).padding(horizontal = 16.dp, vertical = 8.dp))
                        "shortcuts" -> ShortcutSettings(KeyboardShortcut.defaults, {}, {})
                        "keyboard" -> KeyboardSheet(false, { false }, {}, Modifier.align(Alignment.BottomCenter))
                        "empty" -> MediaSheet(MediaUiState(available = true, loading = false), false,
                            { _, _ -> false }, { false }, { false }, { false }, {}, Modifier.align(Alignment.BottomCenter),
                            liveClock = false)
                        else -> TouchpadScreen(state, {}, {}, {}, { false })
                    }
                }
            }
        }
        for (name in listOf("home", "settings", "connect", "shortcuts", "keyboard", "empty", "pin")) {
            scene.value = name
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                val view = composeRule.activity.window.decorView
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                val out = File("build/reports/tests/screenshots/$name.png")
                out.parentFile?.mkdirs()
                out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
    }
}
