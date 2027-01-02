package com.pcremote.client.ui.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

const val MEDIA_SEEK_STEP_SECONDS = 15f

private val BROWSERS = setOf("Brave", "Chrome", "Edge", "Firefox", "Opera", "Vivaldi")
private val panelTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/** One line under the controls explaining why nothing happened (null = nothing to say). */
fun mediaResultHint(result: String?): String? = when (result) {
    "unsupported" -> "This player doesn't allow that from outside (try the PC keyboard)."
    "unavailable" -> "Media control unavailable on this PC"
    "failed" -> "The player didn't respond. Try again."
    "no_session" -> "Nothing to control: start a video on the PC first."
    else -> null
}

internal fun statusLabel(s: MediaSessionInfo): String = when (s.status) {
    "playing" -> "Playing"
    "paused" -> "Paused"
    "stopped" -> "Stopped"
    "changing" -> "Loading"
    else -> "Ready"
}

/**
 * The Media panel, under the touchpad: what plays on the PC (a browser tab's video, Spotify...),
 * its controls through Windows' media sessions, and the volume. The Jump list and the video
 * controls open over the touchpad through [cards].
 */
@Composable
fun MediaSheet(
    media: MediaUiState,
    hapticsEnabled: Boolean,
    onCommand: (MediaSessionAction, Float) -> Boolean,
    onVolume: (MediaAction) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    cards: PadCards = remember { PadCards() },
    connected: Boolean = true,
    liveClock: Boolean = true,
    onSeekTo: (Double) -> Boolean = { false },
    onJumpMedia: (String) -> Boolean = { false },
    volumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM,
    onVolumeTargetChange: (MediaVolumeTarget) -> Unit = {},
    onAppVolume: (String, Int, Boolean?) -> Unit = { _, _, _ -> },
) {
    val haptic = LocalHapticFeedback.current
    fun tick(sent: Boolean = true): Boolean {
        if (sent && hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        return sent
    }
    val ready = connected && media.supported && media.available && !media.loading
    val target = media.targetSession.takeIf { ready }

    Box(modifier.fillMaxWidth(), Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(panelTop).background(PanelSurface)
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .testTag("media_sheet").padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = if (ready && media.hasJumpChoice) 6.dp else 0.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    val line = if (target == null) "Media" else "${target.app} · ${statusLabel(target)}"
                    if (target != null && media.hasJumpChoice) {
                        val open = cards.open == PadCardKind.JUMP
                        CountButton(media.jumpRows().size, open,
                            Modifier.offset(x = (-4).dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                                .background(if (open) Selected else ControlSurface)
                                .testTag("btn_jump_media_selector").padding(horizontal = 16.dp),
                            { tick(); cards.toggle(PadCardKind.JUMP) }) {
                            Text(line, Modifier.weight(1f, fill = false).padding(end = 6.dp).testTag("media_status"),
                                if (open) OnSelectedBlue else TextPrimary, style = CardTitle.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else Text(line, Modifier.testTag("media_status"), TextSecondary, style = Detail)
                }
                OnThisPhone { ActionTile("Close", Modifier.testTag("btn_close_media"), Glyphs.Close, flat = true, click = onClose) }
            }
            LocalNotice.current?.let { Notice(it, Modifier.padding(bottom = 8.dp).testTag("notice")) }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (target == null) Nothing(media, connected)
                else {
                    NowPlaying(target, media.receivedAtMs, liveClock) { tick(onSeekTo(it)) }
                    Transport(target) { action, offset -> tick(onCommand(action, offset)) }
                    val hint = mediaResultHint(media.lastResult)
                        ?: "No timeline, so skipping is off".takeIf { !target.canSeek }
                    if (hint != null) Text(hint, Modifier.padding(top = 12.dp).testTag("media_hint")
                        .semantics { liveRegion = LiveRegionMode.Polite }, TextSecondary, style = Detail)
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp).height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                        JumpHere(target, media, Modifier.weight(1f)) { tick(onJumpMedia(target.id)) }
                        OnThisPhone {
                            CaptionTile("Video", Glyphs.Video, Modifier.width(72.dp).fillMaxHeight().testTag("btn_video_controls"),
                                chosen = cards.open == PadCardKind.VIDEO) { tick(); cards.toggle(PadCardKind.VIDEO) }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                VolumeSection(target, media, connected, volumeTarget, { tick(); onVolumeTargetChange(it) },
                    { tick(onVolume(it)) }, onAppVolume)
            }
        }
    }
}

@Composable
private fun Nothing(media: MediaUiState, connected: Boolean) {
    val (title, detail) = when {
        !connected -> "Not connected" to "Connect to a PC to control what plays there."
        !media.supported -> "Update PcRemote on the PC" to "This version can't control videos and music."
        media.loading -> "Looking for videos and music…" to ""
        !media.available -> "Media control unavailable" to "This PC doesn't share what it plays."
        else -> "Nothing playing" to "Play something on the PC to control it here."
    }
    Text(title, Modifier.testTag("media_message"), style = Headline)
    if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 4.dp), TextSecondary, style = CardTitle.copy(fontWeight = FontWeight.Normal))
}

@Composable
private fun NowPlaying(target: MediaSessionInfo, receivedAtMs: Long, liveClock: Boolean, seekTo: (Double) -> Unit) {
    Text(target.title.ifBlank { "Untitled" }, Modifier.testTag("media_title"), style = Headline,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (target.artist.isNotBlank()) Text(target.artist, Modifier.padding(top = 2.dp), TextSecondary,
        style = CardTitle.copy(fontWeight = FontWeight.Normal), maxLines = 1, overflow = TextOverflow.Ellipsis)
    key(target.id, LocalTurns.current.lost) { MediaPosition(target, receivedAtMs, liveClock, seekTo) }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun Transport(target: MediaSessionInfo, send: (MediaSessionAction, Float) -> Unit) {
    val measure = widths(Control)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = if (maxWidth < 300.dp) 4.dp else 8.dp
            val play = if (maxWidth < 300.dp) 64.dp else 80.dp
            val text = measure("15s") + 38.dp <= (maxWidth - 96.dp - play - gap * 4) / 2
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.CenterVertically) {
                ActionTile("Previous", Modifier.width(48.dp).height(56.dp).testTag("btn_media_previous"), Glyphs.Previous,
                    enabled = target.canPrevious, fill = Pad, shape = controlShape) { send(MediaSessionAction.PREVIOUS, 0f) }
                ActionTile("Back 15 seconds", Modifier.weight(1f).height(56.dp).testTag("btn_media_back15"), Glyphs.Back15,
                    "15s".takeIf { text }, target.canSeek, padding = 4.dp, style = Control, fill = ControlSurface,
                    shape = controlShape) { send(MediaSessionAction.SEEK, -MEDIA_SEEK_STEP_SECONDS) }
                ActionTile(if (target.isPlaying) "Pause" else "Play",
                    Modifier.size(play, 64.dp).testTag("btn_media_play_pause"),
                    if (target.isPlaying) Glyphs.Pause else Glyphs.Play, enabled = target.canPlayPause, primary = true,
                    iconSize = 30.dp, shape = RoundedCornerShape(32.dp)) { send(MediaSessionAction.PLAY_PAUSE, 0f) }
                ActionTile("Forward 15 seconds", Modifier.weight(1f).height(56.dp).testTag("btn_media_fwd15"), Glyphs.Forward15,
                    "15s".takeIf { text }, target.canSeek, padding = 4.dp, style = Control, fill = ControlSurface,
                    shape = controlShape) { send(MediaSessionAction.SEEK, MEDIA_SEEK_STEP_SECONDS) }
                ActionTile("Next", Modifier.width(48.dp).height(56.dp).testTag("btn_media_next"), Glyphs.Next,
                    enabled = target.canNext, fill = Pad, shape = controlShape) { send(MediaSessionAction.NEXT, 0f) }
            }
        }
    }
}

@Composable
private fun JumpHere(target: MediaSessionInfo, media: MediaUiState, modifier: Modifier, jump: () -> Unit) {
    val enabled = canAct(target.isEligibleForJump)
    val place = when {
        !target.canJump -> "Window not located"
        else -> target.displayName ?: "Location unknown"
    }
    Row(
        modifier.heightIn(min = 56.dp).clip(controlShape).background(ControlSurface)
            .clickable(enabled = enabled, role = Role.Button, onClick = jump).testTag("btn_media_jump")
            .padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(Glyphs.Jump, null, Modifier.size(24.dp), if (enabled) StatusNoteBlue else DisabledInk)
        Column {
            Text(if (target.app in BROWSERS) "Jump to this tab" else "Jump to this player",
                color = if (enabled) TextPrimary else DisabledInk, style = Control)
            Text("${target.app} · $place", color = TextSecondary, style = Detail,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
