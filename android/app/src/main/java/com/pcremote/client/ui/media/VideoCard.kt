package com.pcremote.client.ui.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private class VideoKey(val label: String, val icon: ImageVector, val command: KeyMessage, val tag: String)

private val fullscreenKeys = listOf(
    VideoKey("Toggle fullscreen", Glyphs.Fullscreen, KeyMessage("f"), "video_toggle_fullscreen"),
    VideoKey("Exit fullscreen", Glyphs.FullscreenExit, KeyMessage("escape"), "video_exit_fullscreen"),
)

private val magnifierKeys = listOf(
    VideoKey("Zoom out", Glyphs.ZoomOut, KeyMessage("minus", listOf(KeyModifier.WIN)), "video_zoom_out"),
    VideoKey("Zoom in", Glyphs.Zoom, ZOOM_IN, "video_zoom_in"),
    VideoKey("Zoom off", Glyphs.ZoomOff, ZOOM_OFF, "video_zoom_off"),
)

/** Fullscreen and the Windows magnifier. It lies over the touchpad, like the Jump list. */
@Composable
internal fun VideoCard(
    targeted: Boolean,
    enabled: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    send: (KeyMessage) -> Unit,
) {
    PadCard("Video controls", modifier.testTag("video_controls_panel"), action = {
        OnThisPhone { ActionTile("Close", Modifier.testTag("btn_close_video_controls"), Glyphs.Close, flat = true, click = onClose) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            for (keys in listOf(fullscreenKeys, magnifierKeys)) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    for (key in keys) CaptionTile(key.label, key.icon, Modifier.weight(1f).testTag(key.tag), enabled) {
                        send(key.command)
                    }
                }
            }
            Text(
                if (targeted) "Fullscreen brings the selected video window forward. Zoom magnifies around the cursor."
                else "If fullscreen doesn't respond, click the video once and retry. Zoom magnifies around the cursor.",
                Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
                color = TextSecondary, style = Detail,
            )
        }
    }
}

internal val controlShape = RoundedCornerShape(18.dp)
