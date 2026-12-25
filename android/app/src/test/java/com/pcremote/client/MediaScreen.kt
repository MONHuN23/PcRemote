package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.media.MediaSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import java.io.File

/** The touchpad with the Media panel under it, as MainActivity puts them together; notes every call. */
class MediaScreen {
    val messages = mutableListOf<ClientMessage>()
    val commands = mutableListOf<Pair<MediaSessionAction, Float>>()
    val keys = mutableListOf<KeyMessage>()
    val volume = mutableListOf<MediaAction>()
    val appVolume = mutableListOf<Triple<String, Int, Boolean?>>()
    val seeks = mutableListOf<Double>()

    /** "auto", "here <id>", "player <id>[ fullscreen]", "tab <id>[ fullscreen]", "unpin" */
    val jumps = mutableListOf<String>()
    val volumeTargets = mutableListOf<MediaVolumeTarget>()
    var listed = 0
    var closed = 0

    @Composable
    fun Content(state: UiState) = PcRemoteTheme {
        fun note(what: String, fullscreen: Boolean = false) = jumps.add(if (fullscreen) "$what fullscreen" else what)
        TouchpadScreen(
            state, {}, {}, {}, { messages.add(it) },
            onMediaCommand = { action, offset -> commands.add(action to offset) },
            onVideoKey = { keys.add(it) },
            onChooseMedia = { id, fullscreen -> note("player $id", fullscreen) },
            onAutoMedia = { note("unpin") },
            onAutoJumpMedia = { note("auto") },
            onOpenMediaTabs = { listed++ },
            onJumpTab = { id, fullscreen -> note("tab $id", fullscreen) },
            mediaPanel = { cards, place ->
                MediaSheet(
                    state.media, hapticsEnabled = false, cards = cards, modifier = place, liveClock = false,
                    connected = true,
                    onCommand = { action, offset -> commands.add(action to offset) },
                    onSeekTo = { seeks.add(it) },
                    onVolume = { volume.add(it) },
                    onJumpMedia = { note("here $it") },
                    volumeTarget = state.mediaVolumeTarget,
                    onVolumeTargetChange = { volumeTargets.add(it) },
                    onAppVolume = { id, value, muted -> appVolume.add(Triple(id, value, muted)) },
                    onClose = { closed++ },
                )
            },
        )
    }
}

/** Draws the app's window into build/reports/tests/screenshots, which CI uploads. */
fun ComponentActivity.saveScreenshot(name: String) = saveScreenshot(window.decorView, name)

fun saveScreenshot(view: View, name: String) {
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    val out = File("build/reports/tests/screenshots/$name.png")
    out.parentFile?.mkdirs()
    out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
}
