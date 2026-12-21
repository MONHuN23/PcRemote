package com.pcremote.client.ui.media

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.protocol.KeyMessage

@Composable
internal fun QuickPlaybackControls(
    target: MediaSessionInfo,
    fullscreen: Boolean?,
    onCommand: (MediaSessionAction, Float) -> Unit,
    onVideoKey: (KeyMessage) -> Unit,
) {
    Surface(
        modifier = Modifier.testTag("quick_playback"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onCommand(MediaSessionAction.SEEK, -MEDIA_SEEK_STEP_SECONDS) },
                enabled = target.canSeek,
            ) {
                Text(
                    "−15s",
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Back 15 seconds" },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
            FilledIconButton(
                onClick = { onCommand(MediaSessionAction.PLAY_PAUSE, 0f) },
                enabled = target.canPlayPause,
            ) {
                if (target.isPlaying) {
                    Icon(Icons.Default.Pause, contentDescription = "Pause")
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                }
            }
            IconButton(
                onClick = { onCommand(MediaSessionAction.SEEK, MEDIA_SEEK_STEP_SECONDS) },
                enabled = target.canSeek,
            ) {
                Text(
                    "+15s",
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Forward 15 seconds" },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
            VerticalDivider(modifier = Modifier.height(24.dp))
            val isFullscreen = fullscreen == true
            IconButton(onClick = { onVideoKey(KeyMessage(if (isFullscreen) "escape" else "f")) }) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = when (fullscreen) {
                        true -> "Exit fullscreen"
                        false -> "Enter fullscreen"
                        null -> "Toggle fullscreen"
                    },
                )
            }
        }
    }
}
