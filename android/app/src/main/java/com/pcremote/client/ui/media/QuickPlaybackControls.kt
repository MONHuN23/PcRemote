package com.pcremote.client.ui.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private fun playbackIcon(name: String, data: String): ImageVector =
    ImageVector.Builder(name, 20.dp, 20.dp, 24f, 24f)
        .addPath(PathParser().parsePathString(data).toNodes(), stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        .build()

internal val PlaybackPauseIcon = playbackIcon("Pause", "M9 5v14m6-14v14")
internal val EnterFullscreenIcon = playbackIcon("Enter fullscreen", "M4 9V4h5m6 0h5v5m0 6v5h-5m-6 0H4v-5")
private val ExitFullscreenIcon = playbackIcon("Exit fullscreen", "M4 9h5V4m6 0v5h5m0 6h-5v5m-6 0v-5H4")
internal val PlaybackJumpIcon = playbackIcon("Jump to Media",
    "M20 12a8 8 0 1 1-16 0 8 8 0 1 1 16 0M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0M12 2v3m0 14v3M2 12h3m14 0h3")

@Composable
internal fun QuickPlaybackControls(
    glyph: Boolean = false,
    seekWidth: androidx.compose.ui.unit.Dp = 48.dp,
    wrap: Boolean = false,
    target: MediaSessionInfo,
    media: MediaUiState,
    onJump: (String) -> Unit,
    fullscreen: Boolean?,
    onCommand: (MediaSessionAction, Float) -> Unit,
    onVideoKey: (KeyMessage) -> Unit,
    modifier: Modifier = Modifier,
    onAutoJump: (() -> Unit)? = null,
    onOpenTabs: () -> Unit = {},
    onJumpTab: (String, Boolean) -> Unit = { _, _ -> },
) {
    Surface(
        modifier = modifier.testTag("quick_playback"),
        shape = RoundedCornerShape(12.dp),
        color = PanelSurface,
        contentColor = TextPrimary,
        border = BorderStroke(1.dp, SlateBorder),
    ) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides
            androidx.compose.ui.unit.LayoutDirection.Ltr) {
            val main: @Composable () -> Unit = {
                Seek(false, glyph, if (glyph) 48.dp else seekWidth, target.canSeek, onCommand)
                IconButton(enabled = target.canPlayPause,
                    modifier = Modifier.size(48.dp),
                    onClick = { onCommand(MediaSessionAction.PLAY_PAUSE, 0f) }) {
                    Box(Modifier.requiredSize(40.dp)
                        .background(if (target.canPlayPause) AccentBlue else ButtonSurface, CircleShape),
                        Alignment.Center) {
                        Icon(if (target.isPlaying) PlaybackPauseIcon else Icons.Default.PlayArrow,
                            if (target.isPlaying) "Pause" else "Play", Modifier.size(20.dp),
                            tint = if (target.canPlayPause) OnAccent else DisabledInk)
                    }
                }
                Seek(true, glyph, if (glyph) 48.dp else seekWidth, target.canSeek, onCommand)
            }
            val extra: @Composable () -> Unit = {
                val isFullscreen = fullscreen == true
                IconButton(modifier = Modifier.size(48.dp),
                    onClick = { onVideoKey(KeyMessage(if (isFullscreen) "escape" else "f")) }) {
                    Icon(
                        imageVector = if (isFullscreen) ExitFullscreenIcon else EnterFullscreenIcon,
                        contentDescription = when (fullscreen) {
                            true -> "Exit fullscreen"
                            false -> "Enter fullscreen"
                            null -> "Toggle fullscreen"
                        },
                        modifier = Modifier.size(20.dp),
                        tint = TextPrimary,
                    )
                }
                JumpToMedia(media, onAutoJump = onAutoJump, onJump = onJump,
                    onOpenTabs = onOpenTabs, onJumpTab = onJumpTab)
            }
            if (wrap) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row { main() }
                Row { extra() }
            } else Row { main(); extra() }
        }
    }
}

@Composable
private fun Seek(forward: Boolean, glyph: Boolean, width: androidx.compose.ui.unit.Dp, enabled: Boolean,
    send: (MediaSessionAction, Float) -> Unit) {
    ActionTile(if (forward) "Forward 15 seconds" else "Back 15 seconds", Modifier.width(width),
        if (!glyph) null else if (forward) Icons.Default.FastForward else Icons.Default.FastRewind,
        if (glyph) null else if (forward) "+15s" else "−15s", enabled, flat = true, padding = 0.dp, style = Detail) {
        send(MediaSessionAction.SEEK, if (forward) MEDIA_SEEK_STEP_SECONDS else -MEDIA_SEEK_STEP_SECONDS)
    }
}
