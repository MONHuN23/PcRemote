package com.pcremote.client.ui.media

import com.pcremote.client.data.MediaVolumeTarget
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import java.util.Locale
import kotlinx.coroutines.delay

const val MEDIA_SEEK_STEP_SECONDS = 15f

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
    "unavailable" -> "Media control unavailable on this PC"
    "failed" -> "The player didn't respond. Try again."
    "no_session" -> "Nothing to control: start a video on the PC first."
    else -> null
}

/**
 * Media card: controls the video/music playing on the PC (a browser tab's video, Spotify...)
 * through Windows' media sessions, so nothing needs fullscreen or focus. Sessions come from
 * [media]; commands go out through [onCommand]; volume switches between System and Active Media.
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
    connected: Boolean = true,
    liveClock: Boolean = true,
    focusVideoForFullscreen: Boolean = false,
    onJumpMedia: (String) -> Boolean = { false },
    onAutoJumpMedia: (() -> Boolean)? = null,
    volumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM,
    onVolumeTargetChange: (MediaVolumeTarget) -> Unit = {},
    onAppVolume: (String, Int) -> Unit = { _, _ -> },
) {
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(hapticsEnabled)
    fun tick() {
        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    val ready = connected && media.supported && media.available && !media.loading
    val target = media.targetSession.takeIf { ready }

    val blocked = LocalBlocked.current
    var showVideoControls by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connected, blocked) {
        if (!connected || blocked) showVideoControls = false
    }
    BackHandler(enabled = showVideoControls && connected && !blocked) {
        showVideoControls = false
    }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        val width = minOf(maxWidth, 560.dp) - if (maxWidth < 360.dp) 24.dp else 32.dp
        val measure = widths()
        val compactMeasure = widths(Compact)
        val sessions = if (ready) media.sessions else emptyList()
        val hasJumpChoice = sessions.count { it.isEligibleForJump } >= 2
        val jumpExtra = if (hasJumpChoice) 49.dp else 0.dp
        val videoWidth = maxOf(48.dp, measure("Video") + 52.dp)
        val jumpWidth = maxOf(48.dp, measure("Jump") + 52.dp) + jumpExtra
        val jumpIconWidth = 48.dp + jumpExtra
        val spare = width - widths(Title)("Media") - videoWidth - 60.dp
        val jump: (String) -> Unit = { if (onJumpMedia(it)) tick() }
        val autoJump: () -> Unit = {
            val ok = onAutoJumpMedia?.invoke() ?: false
            if (ok) tick()
        }
        val sendVideoKey: (KeyMessage) -> Unit = { if (onVideoKey(it)) tick() }
        val videoOpen = showVideoControls && connected && !blocked
        val workPanelModifier = if (videoOpen) {
            val workMax = maxOf(maxHeight * 0.42f, maxHeight - 360.dp).coerceAtMost(maxHeight)
            Modifier.heightIn(max = workMax).testTag("media_sheet")
        } else {
            Modifier.testTag("media_sheet")
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
            if (videoOpen) {
                Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.BottomCenter) {
                    VideoControlsPanel(
                        targeted = focusVideoForFullscreen || (media.multipleSources && media.canTargetFullscreen),
                        enabled = connected,
                        onClose = { showVideoControls = false },
                        send = sendVideoKey,
                    )
                }
            }
            WorkPanel(workPanelModifier, header = {
                if (spare >= 0.dp) Text("Media", Modifier.weight(1f), style = Title)
                else Spacer(Modifier.weight(1f))
                if (spare >= jumpWidth) JumpToMedia(
                    sessions, label = "Jump", panel = true,
                    onAutoJump = onAutoJumpMedia?.let { { autoJump() } }, onJump = jump,
                )
                else if (spare >= jumpIconWidth) JumpToMedia(
                    sessions, panel = true,
                    onAutoJump = onAutoJumpMedia?.let { { autoJump() } }, onJump = jump,
                )
                VideoMenuButton(expanded = videoOpen, enabled = connected) {
                    showVideoControls = !showVideoControls
                }
                Close("btn_close_media", onClose)
            }) {
                if (spare < 0.dp) Text("Media", style = Title)
                if (spare < jumpIconWidth) JumpToMedia(
                    sessions, label = "Jump to Media", panel = true,
                    onAutoJump = onAutoJumpMedia?.let { { autoJump() } }, onJump = jump,
                )
                val message = when {
                    !connected -> "Connect to a PC"
                    !media.supported -> "Update PcRemote on the PC to control videos"
                    media.loading -> "Looking for videos and music…"
                    !media.available -> "Media control unavailable on this PC"
                    target == null -> "Nothing is playing. Start a video on the PC."
                    else -> null
                }
                if (message != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (connected && media.supported && media.loading) CircularProgressIndicator(Modifier.size(16.dp))
                    Text(message, Modifier.testTag("media_message"), style = Detail)
                }
                if (target != null) {
                    NowPlaying(target, media.receivedAtMs, liveClock)
                }
                key(target?.id) {
                    Transport(target, width) { action, offset -> if (onCommand(action, offset)) tick() }
                }
                val hint = mediaResultHint(media.lastResult)
                    ?: "This player doesn't report a timeline, so −15s/+15s are off.".takeIf { target != null && !target.canSeek }
                if (hint != null) Text(hint, Modifier.testTag("media_hint").semantics { liveRegion = LiveRegionMode.Polite },
                    TextSecondary, style = Detail)
                if (ready && (sessions.size > 1 || media.pinnedSession != null)) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = SlateBorder)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("PLAYER", color = TextSecondary, style = Category)
                        SessionChips(media) { if (onSelectSession(it)) tick() }
                        if (media.pinnedSession != null) {
                            Text("Using ${target?.app} until you choose Auto or the player closes.",
                                color = TextSecondary, style = Detail)
                        } else if (media.multipleSources) {
                            Text("Follows playback on the cursor’s display when available.",
                                color = TextSecondary, style = Detail)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = SlateBorder)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val toggleMinWidth = maxOf(180.dp, compactMeasure("System") + compactMeasure("Active Media") + 46.dp)
                    val toggleInline = width >= toggleMinWidth + widths(Category)("VOLUME") + 16.dp
                    val volumeToggle: @Composable (Modifier) -> Unit = { toggleModifier ->
                        Row(
                            modifier = toggleModifier
                                .background(OledBackground, RoundedCornerShape(10.dp))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(
                                MediaVolumeTarget.SYSTEM to ("System" to "volume_target_system"),
                                MediaVolumeTarget.ACTIVE_MEDIA to ("Active Media" to "volume_target_active_media"),
                            ).forEach { (mode, meta) ->
                                val (modeLabel, modeTag) = meta
                                val selected = volumeTarget == mode
                                Box(
                                    modifier = Modifier
                                        .weight(1f, fill = !toggleInline)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) Selected else Color.Transparent)
                                        .semantics { this.selected = selected }
                                        .clickable(role = Role.RadioButton) {
                                            if (!selected) {
                                                tick()
                                                onVolumeTargetChange(mode)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                        .testTag(modeTag),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = modeLabel,
                                        color = if (selected) OnSelectedBlue else TextSecondary,
                                        style = Compact.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    if (toggleInline) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("VOLUME", Modifier.weight(1f), color = TextSecondary, style = Category)
                            volumeToggle(Modifier)
                        }
                    } else {
                        Text("VOLUME", color = TextSecondary, style = Category)
                        volumeToggle(Modifier.fillMaxWidth())
                    }

                    if (volumeTarget == MediaVolumeTarget.SYSTEM) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val labels = listOf("Vol −", "Mute", "Vol +")
                            val icons = listOf(Icons.AutoMirrored.Filled.VolumeDown, Icons.AutoMirrored.Filled.VolumeOff,
                                Icons.AutoMirrored.Filled.VolumeUp)
                            val tags = listOf("vol_down", "mute", "vol_up")
                            val commands = listOf(MediaAction.VOLUME_DOWN, MediaAction.VOLUME_MUTE, MediaAction.VOLUME_UP)
                            val tileWidth = (width - 12.dp) / 3
                            val fitsWithIcon = labels.all { compactMeasure(it) + 36.dp <= tileWidth }
                            for (i in labels.indices) ActionTile(
                                labels[i],
                                Modifier.weight(1f).testTag("btn_media_${tags[i]}"),
                                icon = icons[i],
                                label = labels[i].takeIf { fitsWithIcon },
                                enabled = connected,
                                padding = 4.dp,
                                style = Compact,
                                fill = ControlSurface,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                if (onVolume(commands[i])) tick()
                            }
                        }
                    } else {
                        val activeLevel = target?.appVolume?.takeIf { it in 0..100 }
                        if (ready && target != null && activeLevel != null) {
                            val activeLabel = playerName(target, sessions)
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = null,
                                    modifier = Modifier.padding(bottom = 15.dp).size(18.dp),
                                    tint = TextPrimary,
                                )
                                Box(Modifier.weight(1f)) {
                                    PercentSlider(target.id, "$activeLabel volume", activeLevel, "slider_app_volume", enabled = true) {
                                        onAppVolume(target.id, it)
                                    }
                                }
                            }
                            Text(
                                "Changes all audio from ${target.app} on the current output.",
                                style = Detail,
                                color = TextSecondary,
                            )
                        } else {
                            val reason = when {
                                !connected -> "Connect to a PC to control media volume."
                                !media.supported -> "Update PcRemote on the PC for per-app volume."
                                media.loading -> "Checking active media session…"
                                !media.available -> "Per-app volume unavailable on this PC."
                                target == null -> "No active media session."
                                else -> "Per-app volume unavailable for ${target.app} (no active audio stream on default output)."
                            }
                            val disabledLabel = if (target != null) "${playerName(target, sessions)} volume" else "Active media volume"
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = null,
                                    modifier = Modifier.padding(bottom = 15.dp).size(18.dp),
                                    tint = DisabledInk,
                                )
                                Box(Modifier.weight(1f)) {
                                    PercentSlider(
                                        id = "disabled_app_volume",
                                        label = disabledLabel,
                                        percent = 0,
                                        tag = "slider_app_volume",
                                        enabled = false,
                                        valueOverride = "—",
                                    ) {}
                                }
                            }
                            Text(reason, style = Detail, color = TextSecondary)
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button) {
                                        tick()
                                        onVolumeTargetChange(MediaVolumeTarget.SYSTEM)
                                    }
                                    .testTag("btn_fallback_system_volume"),
                                shape = RoundedCornerShape(12.dp),
                                color = ControlSurface,
                                border = BorderStroke(1.dp, SlateBorder),
                            ) {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        "Switch to System volume",
                                        color = AccentBlue,
                                        style = Compact.copy(fontWeight = FontWeight.SemiBold),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun statusLabel(s: MediaSessionInfo): String = when (s.status) {
    "playing" -> "Playing"
    "paused" -> "Paused"
    "stopped" -> "Stopped"
    "changing" -> "Loading"
    else -> "Ready"
}

@Composable
private fun NowPlaying(target: MediaSessionInfo, receivedAtMs: Long, liveClock: Boolean) {
    Column {
        Text("${target.app} · ${statusLabel(target)}", Modifier.testTag("media_status"), TextSecondary,
            style = Detail)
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
        Progress(target, receivedAtMs, liveClock)
    }
}

/** Owns the clock, so only this row is redrawn twice a second. */
@Composable
private fun Progress(target: MediaSessionInfo, receivedAtMs: Long, liveClock: Boolean) {
    var nowMs by remember { mutableLongStateOf(if (liveClock) monotonicMs() else receivedAtMs) }
    LaunchedEffect(liveClock, target.isPlaying, receivedAtMs) {
        nowMs = if (liveClock) monotonicMs() else receivedAtMs
        while (liveClock && target.isPlaying) {
            delay(500)
            nowMs = monotonicMs()
        }
    }
    val position = mediaPositionNow(target, receivedAtMs, nowMs)
    val duration = target.duration
    Column {
        if (position != null && duration != null && duration > 0) {
            val fraction = (position / duration).toFloat().coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).height(4.dp)
                .progressSemantics(fraction).testTag("media_progress").background(SlateBorder, CircleShape)) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(AccentBlue, CircleShape))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = formatMediaTime(position),
                    style = Compact,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("media_position"),
                )
                Text(
                    text = formatMediaTime(duration),
                    style = Compact,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionChips(media: MediaUiState, select: (String?) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().testTag("media_session_chips"), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ActionTile("Auto", Modifier.testTag("media_chip_auto"), padding = 8.dp,
            chosen = media.pinnedSession == null) { select(null) }
        for (player in media.sessions) key(player.id) {
            val pinned = player.id == media.pinnedSession
            val name = playerName(player, media.sessions)
            val detail = player.title.ifBlank { player.id }
            ActionTile("$name · ${statusLabel(player)} · $detail", Modifier.testTag("media_chip_${player.id}"),
                label = if (name == player.app) name else "$name\n$detail", chosen = pinned, padding = 8.dp) { select(player.id) }
        }
    }
}

@Composable
private fun Transport(target: MediaSessionInfo?, width: androidx.compose.ui.unit.Dp, send: (MediaSessionAction, Float) -> Unit) {
    val wrap = width < 256.dp
    val measure = widths()
    val fits = maxOf(measure("−15s"), measure("+15s")) + 4.dp <= if (wrap) (width - 12.dp) / 3 else (width - 24.dp) / 5
    val tags = listOf("previous", "back15", "play_pause", "fwd15", "next")
    val names = listOf("Previous", "Back 15 seconds", if (target?.isPlaying == true) "Pause" else "Play",
        "Forward 15 seconds", "Next")
    val icons = listOf(Icons.Default.ChevronLeft, Icons.Default.FastRewind,
        if (target?.isPlaying == true) PlaybackPauseIcon else Icons.Default.PlayArrow,
        Icons.Default.FastForward, Icons.Default.ChevronRight)
    val can = listOf(target?.canPrevious, target?.canSeek, target?.canPlayPause, target?.canSeek, target?.canNext)
    val actions = listOf(MediaSessionAction.PREVIOUS, MediaSessionAction.SEEK, MediaSessionAction.PLAY_PAUSE,
        MediaSessionAction.SEEK, MediaSessionAction.NEXT)
    CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        for (group in if (wrap) listOf(listOf(1,2,3), listOf(0,4)) else listOf(tags.indices.toList())) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                for (i in group) {
                    val label = when {
                        fits && i == 1 -> "−15s"
                        fits && i == 3 -> "+15s"
                        else -> null
                    }
                    ActionTile(names[i], Modifier.weight(1f).testTag("btn_media_${tags[i]}"),
                        icons[i].takeIf { label == null }, label, can[i] == true,
                        primary = i == 2, flat = i == 0 || i == 4,
                        ink = if (i == 0 || i == 4) TextSecondary else TextPrimary,
                        padding = 0.dp, style = Action, fill = ControlSurface,
                        shape = RoundedCornerShape(if (i == 2) 14.dp else 12.dp)) {
                        send(actions[i], when (i) {
                            1 -> -MEDIA_SEEK_STEP_SECONDS
                            3 -> MEDIA_SEEK_STEP_SECONDS
                            else -> 0f
                        })
                    }
                }
            }
        }
    }
}
