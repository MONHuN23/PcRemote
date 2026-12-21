package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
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
            id = "Chrome", app = "Chrome", title = "Lofi hip hop radio - beats to relax/study to",
            artist = "Lofi Girl", status = "playing", position = 754.0, duration = 3600.0,
            canPlayPause = true, canSeek = true, canNext = false, canPrevious = true, current = true,
        )
        val spotify = MediaSessionInfo(
            id = "Spotify.exe", app = "Spotify", title = "Song", status = "paused",
            canPlayPause = true, canNext = true, canPrevious = true,
        )
        val media = MediaUiState(
            available = true, loading = false, sessions = listOf(chrome, spotify), target = "Chrome",
        )
        val state = UiState(
            connectionState = ConnectionState.Connected("LIVINGROOM-PC", "s1"),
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
}
