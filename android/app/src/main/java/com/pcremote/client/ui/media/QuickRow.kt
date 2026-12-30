package com.pcremote.client.ui.media

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.LastButton
import com.pcremote.client.protocol.MediaSessionAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private val PLAY_WIDTH = 44.dp
private val FULLSCREEN_WIDTH = 44.dp

/** Playback, fullscreen and Jump for what plays on the PC, and the button the user picked for the end. */
@Composable
internal fun QuickRow(
    media: MediaUiState,
    target: MediaSessionInfo,
    listOpen: Boolean,
    onCommand: (MediaSessionAction, Float) -> Unit,
    onFullscreen: (Boolean) -> Unit,
    onJump: () -> Unit,
    onToggleList: () -> Unit,
    modifier: Modifier = Modifier,
    lastButton: @Composable () -> Unit,
) {
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.weight(1f).clip(controlShape).background(PanelSurface)
                .testTag("quick_playback").padding(4.dp)) {
                val measure = widths(Control)
                val count = media.jumpRows().size
                val choice = media.hasJumpChoice
                val countWidth = if (choice) maxOf(52.dp, measure("$count") + 32.dp) else 52.dp
                val column = (maxWidth - PLAY_WIDTH - FULLSCREEN_WIDTH - countWidth) / 3
                val wrap = column < 40.dp
                val seek = if (wrap) (maxWidth - PLAY_WIDTH - FULLSCREEN_WIDTH) / 2 else column
                val text = maxOf(measure("−15s"), measure("+15s")) <= seek
                val playback: @Composable () -> Unit = {
                    SeekButton(false, text, seek, target.canSeek) { onCommand(MediaSessionAction.SEEK, -MEDIA_SEEK_STEP_SECONDS) }
                    PlayButton(target) { onCommand(MediaSessionAction.PLAY_PAUSE, 0f) }
                    SeekButton(true, text, seek, target.canSeek) { onCommand(MediaSessionAction.SEEK, MEDIA_SEEK_STEP_SECONDS) }
                    val full = media.videoFullscreen
                    ActionTile(
                        when (full) {
                            true -> "Exit fullscreen"
                            false -> "Enter fullscreen"
                            null -> "Toggle fullscreen"
                        },
                        Modifier.width(FULLSCREEN_WIDTH),
                        if (full == true) Glyphs.FullscreenExit else Glyphs.Fullscreen, flat = true,
                    ) { onFullscreen(full == true) }
                }
                val jump: @Composable (Dp) -> Unit = { width ->
                    if (choice) JumpChoice(width, countWidth, count, listOpen, onJump, onToggleList)
                    else ActionTile("Jump to media", Modifier.width(width), Glyphs.Jump,
                        "Jump".takeIf { measure(it) + 36.dp <= width }, style = Control, padding = 4.dp,
                        fill = ControlSurface, iconTint = StatusNoteBlue, shape = RoundedCornerShape(14.dp), click = onJump)
                }
                if (wrap) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { playback() }
                    jump(this@BoxWithConstraints.maxWidth)
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    playback()
                    jump(column + countWidth)
                }
            }
            lastButton()
        }
    }
}

@Composable
private fun SeekButton(forward: Boolean, text: Boolean, width: Dp, enabled: Boolean, click: () -> Unit) {
    val label = if (forward) "+15s" else "−15s"
    ActionTile(
        if (forward) "Forward 15 seconds" else "Back 15 seconds",
        Modifier.width(width),
        if (text) null else if (forward) Glyphs.Forward15 else Glyphs.Back15,
        label.takeIf { text }, enabled, flat = true, padding = 0.dp, style = Control, click = click,
    )
}

@Composable
private fun PlayButton(target: MediaSessionInfo, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(Modifier.size(PLAY_WIDTH, 48.dp).semantics { contentDescription = if (target.isPlaying) "Pause" else "Play" }
        .clickable(source, null, target.canPlayPause, role = Role.Button, onClick = click), Alignment.Center) {
        Box(Modifier.size(44.dp).background(
            if (!target.canPlayPause) ControlSurface else if (pressed) PressBlue else AccentBlue, CircleShape), Alignment.Center) {
            Icon(if (target.isPlaying) Glyphs.Pause else Glyphs.Play, null, Modifier.size(24.dp),
                if (target.canPlayPause) OnAccent else DisabledInk)
        }
    }
}

@Composable
private fun JumpChoice(width: Dp, countWidth: Dp, count: Int, open: Boolean, onJump: () -> Unit, onToggle: () -> Unit) {
    Row(Modifier.width(width).height(48.dp).clip(RoundedCornerShape(14.dp)).background(ControlDivider)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(ControlSurface)
            .semantics { contentDescription = "Jump to media" }
            .clickable(role = Role.Button, onClick = onJump), Alignment.Center) {
            Icon(Glyphs.Jump, null, Modifier.size(24.dp), StatusNoteBlue)
        }
        Spacer(Modifier.width(1.dp))
        CountButton(count, open, Modifier.width(countWidth - 1.dp).fillMaxHeight()
            .background(if (open) Selected else ControlSurface).testTag("btn_jump_media_selector"), onToggle)
    }
}

/** How many places there are to jump to; opens and closes their list. */
@Composable
internal fun CountButton(
    count: Int, open: Boolean, modifier: Modifier, onToggle: () -> Unit,
    before: @Composable RowScope.() -> Unit = {},
) {
    val ink = if (open) OnSelectedBlue else TextPrimary
    Row(
        modifier.clickable(role = Role.Button, onClick = onToggle).semantics(mergeDescendants = true) {
            contentDescription = if (count == 1) "Choose media, 1 place" else "Choose media, $count places"
            stateDescription = if (open) "Open" else "Closed"
        },
        Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        before()
        Icon(if (open) Glyphs.ChevronDown else Glyphs.ChevronUp, null, Modifier.size(18.dp), ink)
        Text("$count", color = ink, style = Control, maxLines = 1, softWrap = false)
    }
}

internal val LastButton.icon
    get() = when (this) {
        LastButton.DOUBLE_CLICK -> Glyphs.DoubleClick
        LastButton.ZOOM -> Glyphs.Zoom
        LastButton.CONTROLS -> Glyphs.Controls
    }

/** Double click, Zoom 2× or Controls, as chosen in Settings. [outlined] marks it in the preview there. */
@Composable
internal fun LastButtonTile(
    kind: LastButton,
    zoomed: Boolean,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    click: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val zoom = kind == LastButton.ZOOM
    val name = when (kind) {
        LastButton.DOUBLE_CLICK -> "Double click"
        LastButton.ZOOM -> "Zoom 2×"
        LastButton.CONTROLS -> "Controls"
    }
    val lit = pressed || outlined || (zoom && zoomed)
    Box(
        modifier.size(48.dp, 56.dp).clip(controlShape).background(if (lit) Selected else ControlSurface)
            .then(if (outlined) Modifier.border(2.dp, AccentBlue, controlShape) else Modifier)
            .testTag(when (kind) {
                LastButton.DOUBLE_CLICK -> "double_click"
                LastButton.ZOOM -> "zoom_2x"
                LastButton.CONTROLS -> "quick_controls"
            })
            .semantics {
                contentDescription = name
                if (zoom) selected = zoomed
            }
            .clickable(source, null, role = Role.Button, onClick = click),
        Alignment.Center,
    ) {
        Icon(kind.icon, null, Modifier.size(24.dp),
            if (lit) OnSelectedBlue else TextPrimary)
    }
}

/** The row as it looks on the touchpad, for Settings. Nothing in it can be pressed. */
@Composable
internal fun QuickRowPreview(lastButton: LastButton, modifier: Modifier = Modifier) {
    val sample = MediaSessionInfo("preview", "Preview", status = "playing", canPlayPause = true, canSeek = true, canJump = true)
    Box(modifier.focusProperties { canFocus = false }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }.clearAndSetSemantics { testTag = "quick_preview" }) {
        QuickRow(MediaUiState(available = true, loading = false, sessions = listOf(sample), target = sample.id), sample,
            false, { _, _ -> }, {}, {}, {}) { LastButtonTile(lastButton, zoomed = false, outlined = true) {} }
    }
}
