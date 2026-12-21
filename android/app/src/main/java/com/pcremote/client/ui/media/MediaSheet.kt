package com.pcremote.client.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.MediaUiState
import com.pcremote.client.ui.mediaPositionNow
import com.pcremote.client.ui.monotonicMs
import kotlinx.coroutines.delay
import java.util.Locale

const val MEDIA_SEEK_STEP_SECONDS = 15f

private val videoKeys = listOf(
    "Toggle fullscreen" to KeyMessage("f"),
    "Exit fullscreen" to KeyMessage("escape"),
    "Zoom in" to KeyMessage("plus", listOf(KeyModifier.WIN)),
    "Zoom out" to KeyMessage("minus", listOf(KeyModifier.WIN)),
    "Zoom off" to KeyMessage("escape", listOf(KeyModifier.WIN)),
)

/** "1:05" / "1:02:03" for a position in seconds. */
fun formatMediaTime(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** One line under the controls explaining why nothing happened (null = nothing to say). */
fun mediaResultHint(result: String?): String? = when (result) {
    "unsupported" -> "This player doesn't allow that from outside (try the PC keyboard)."
    "failed" -> "The player didn't respond. Try again."
    "no_session" -> "Nothing to control: start a video on the PC first."
    else -> null
}

/**
 * Media card: controls the video/music playing on the PC (a browser tab's video, Spotify...)
 * through Windows' media sessions, so nothing needs fullscreen or focus. Sessions come from
 * [media]; commands go out through [onCommand]; volume uses the PC's system volume.
 */
@Composable
fun MediaSheet(
    media: MediaUiState,
    hapticsEnabled: Boolean,
    onCommand: (MediaSessionAction, Float) -> Boolean,
    onVideoKey: (KeyMessage) -> Boolean,
    onVolume: (MediaAction) -> Boolean,
    onSelectSession: (String?) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    liveClock: Boolean = true,
    focusVideoForFullscreen: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    fun tick() {
        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val target = media.targetSession
    var nowMs by remember { mutableLongStateOf(monotonicMs()) }
    LaunchedEffect(liveClock, target?.isPlaying, media.receivedAtMs) {
        nowMs = monotonicMs()
        while (liveClock && target?.isPlaying == true) {
            delay(500)
            nowMs = monotonicMs()
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Surface(
            modifier = Modifier.heightIn(max = maxHeight * 0.74f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("media_sheet"),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = target?.let { "${it.app} · ${statusLabel(it)}" } ?: "Media on the PC",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("media_status"),
                    )
                    Box {
                        var expanded by remember { mutableStateOf(false) }
                        TextButton(onClick = { expanded = true }) { Text("Video") }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            Text(
                                if (focusVideoForFullscreen) {
                                    "Fullscreen brings the selected video window forward. Keep its browser tab open. Windows Magnifier enlarges the screen around the pointer."
                                } else {
                                    "Click the video once if fullscreen does nothing. Windows Magnifier enlarges the screen around the pointer."
                                },
                                modifier = Modifier.widthIn(max = 280.dp).padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            for ((label, message) in videoKeys) {
                                DropdownMenuItem(text = { Text(label) }, onClick = {
                                    expanded = false
                                    if (onVideoKey(message)) tick()
                                })
                            }
                        }
                    }
                    IconButton(onClick = onClose, modifier = Modifier.testTag("btn_close_media")) {
                        Icon(Icons.Default.Close, contentDescription = "Close media controls")
                    }
                }

                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val message = when {
                        !media.supported -> "Update PcRemote on the PC to control videos from here."
                        media.loading -> "Looking for videos and music on the PC..."
                        !media.available -> "Media control is not available on this PC."
                        target == null -> "Nothing is playing. Start a video in the browser on the PC."
                        else -> null
                    }
                    if (message != null) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("media_message"),
                        )
                    }

                    if (target != null) {
                        NowPlaying(target, mediaPositionNow(target, media.receivedAtMs, nowMs))
                    }

                    if (media.sessions.size > 1) {
                        SessionChips(media, onSelect = { if (onSelectSession(it)) tick() })
                    }

                    val enabled = target != null && media.supported
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MediaButton(
                            icon = Icons.Default.SkipPrevious, label = "Previous", testTag = "btn_media_previous",
                            enabled = enabled && target?.canPrevious == true,
                        ) { if (onCommand(MediaSessionAction.PREVIOUS, 0f)) tick() }
                        MediaButton(
                            icon = Icons.Default.FastRewind, label = "-15s", testTag = "btn_media_back15",
                            enabled = enabled && target?.canSeek == true, showLabel = true,
                        ) { if (onCommand(MediaSessionAction.SEEK, -MEDIA_SEEK_STEP_SECONDS)) tick() }
                        MediaButton(
                            icon = if (target?.isPlaying == true) Icons.Default.Pause else Icons.Default.PlayArrow,
                            label = if (target?.isPlaying == true) "Pause" else "Play",
                            testTag = "btn_media_play_pause",
                            enabled = enabled && target?.canPlayPause == true,
                            primary = true,
                        ) { if (onCommand(MediaSessionAction.PLAY_PAUSE, 0f)) tick() }
                        MediaButton(
                            icon = Icons.Default.FastForward, label = "+15s", testTag = "btn_media_fwd15",
                            enabled = enabled && target?.canSeek == true, showLabel = true,
                        ) { if (onCommand(MediaSessionAction.SEEK, MEDIA_SEEK_STEP_SECONDS)) tick() }
                        MediaButton(
                            icon = Icons.Default.SkipNext, label = "Next", testTag = "btn_media_next",
                            enabled = enabled && target?.canNext == true,
                        ) { if (onCommand(MediaSessionAction.NEXT, 0f)) tick() }
                    }

                    val hint = mediaResultHint(media.lastResult)
                        ?: if (target != null && !target.canSeek && target.canPlayPause) {
                            "This player doesn't report a timeline, so -15s/+15s are off."
                        } else {
                            null
                        }
                    if (hint != null) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("media_hint"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MediaButton(
                            icon = Icons.AutoMirrored.Filled.VolumeDown, label = "Vol -", testTag = "btn_media_vol_down",
                            showLabel = true, compact = true,
                        ) { if (onVolume(MediaAction.VOLUME_DOWN)) tick() }
                        MediaButton(
                            icon = Icons.AutoMirrored.Filled.VolumeOff, label = "Mute", testTag = "btn_media_mute",
                            showLabel = true, compact = true,
                        ) { if (onVolume(MediaAction.VOLUME_MUTE)) tick() }
                        MediaButton(
                            icon = Icons.AutoMirrored.Filled.VolumeUp, label = "Vol +", testTag = "btn_media_vol_up",
                            showLabel = true, compact = true,
                        ) { if (onVolume(MediaAction.VOLUME_UP)) tick() }
                    }
                }
            }
        }
    }
}

private fun statusLabel(s: MediaSessionInfo): String = when (s.status) {
    "playing" -> "Playing"
    "paused" -> "Paused"
    "stopped" -> "Stopped"
    "changing" -> "Loading"
    else -> "Ready"
}

@Composable
private fun NowPlaying(target: MediaSessionInfo, position: Double?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = target.title.ifBlank { "Untitled" },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("media_title"),
        )
        if (target.artist.isNotBlank()) {
            Text(
                text = target.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val duration = target.duration
        if (position != null && duration != null && duration > 0) {
            LinearProgressIndicator(
                progress = { (position / duration).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("media_progress"),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = formatMediaTime(position),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("media_position"),
                )
                Text(
                    text = formatMediaTime(duration),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SessionChips(media: MediaUiState, onSelect: (String?) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("media_session_chips"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = media.pinnedSession == null,
            onClick = { onSelect(null) },
            label = { Text("Auto") },
            modifier = Modifier.testTag("media_chip_auto"),
        )
        for (s in media.sessions) {
            FilterChip(
                selected = s.id == media.pinnedSession,
                onClick = { onSelect(s.id) },
                leadingIcon = {
                    Icon(
                        imageVector = if (s.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (s.isPlaying) "Playing" else "Not playing",
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        text = if (s.title.isBlank()) s.app else "${s.app}: ${s.title}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                },
                modifier = Modifier.testTag("media_chip_${s.id}"),
            )
        }
    }
}

@Composable
private fun RowScope.MediaButton(
    icon: ImageVector,
    label: String,
    testTag: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    showLabel: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val container = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val content = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier
            .weight(1f)
            .defaultMinSize(minHeight = if (compact) 48.dp else 56.dp)
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f)
            .testTag(testTag),
        shape = shape,
        color = container,
        contentColor = content,
        border = if (primary) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = if (showLabel) null else label,
                modifier = Modifier.size(if (primary) 28.dp else 22.dp),
                tint = content,
            )
            if (showLabel) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = content,
                    maxLines = 1,
                )
            }
        }
    }
}
