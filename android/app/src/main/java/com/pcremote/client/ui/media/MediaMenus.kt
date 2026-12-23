package com.pcremote.client.ui.media

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private data class VideoTileSpec(
    val label: String,
    val icon: ImageVector,
    val command: KeyMessage,
    val tag: String,
)

private val fullscreenControls = listOf(
    VideoTileSpec("Toggle fullscreen", Icons.Outlined.Fullscreen, KeyMessage("f"), "video_toggle_fullscreen"),
    VideoTileSpec("Exit fullscreen", Icons.Outlined.FullscreenExit, KeyMessage("escape"), "video_exit_fullscreen"),
)

private val magnifierControls = listOf(
    VideoTileSpec("Zoom out", Icons.Outlined.ZoomOut, KeyMessage("minus", listOf(KeyModifier.WIN)), "video_zoom_out"),
    VideoTileSpec("Zoom in", Icons.Outlined.ZoomIn, KeyMessage("plus", listOf(KeyModifier.WIN)), "video_zoom_in"),
    VideoTileSpec("Zoom off", Icons.Outlined.CropFree, KeyMessage("escape", listOf(KeyModifier.WIN)), "video_zoom_off"),
)

internal fun playerName(s: MediaSessionInfo, sessions: List<MediaSessionInfo>): String {
    val peers = sessions.filter { it.app == s.app }
    return if (peers.size > 1) "${s.app} ${peers.indexOf(s) + 1}" else s.app
}

internal fun autoJumpPreview(sources: List<MediaSessionInfo>): MediaSessionInfo? {
    val pool = sources.filter { it.canJump }.ifEmpty { sources }
    return pool.firstOrNull { it.underCursor && it.isPlaying }
        ?: pool.firstOrNull { it.underCursor }
        ?: pool.firstOrNull { it.isPlaying && it.current }
        ?: pool.firstOrNull { it.isPlaying }
        ?: pool.firstOrNull { it.current }
        ?: pool.firstOrNull()
}

@Composable
internal fun JumpToMedia(
    sessions: List<MediaSessionInfo>,
    label: String? = null,
    panel: Boolean = false,
    onAutoJump: (() -> Unit)? = null,
    onJump: (String) -> Unit,
) {
    val sources = sessions.filter { it.isEligibleForJump }
    if (sources.isEmpty()) return
    val autoTarget = autoJumpPreview(sources) ?: return
    val hasChoice = sources.size >= 2
    val ink = if (panel) AccentBlue else TextPrimary
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionTile(
                "Jump to Media",
                icon = PlaybackJumpIcon,
                label = label,
                flat = true,
                ink = ink,
            ) {
                if (onAutoJump != null) onAutoJump() else onJump(autoTarget.id)
            }
            if (hasChoice) {
                Box(Modifier.width(1.dp).height(24.dp).background(SlateBorder))
                IconButton(
                    onClick = { expanded = true },
                    modifier = Modifier.size(48.dp).testTag("btn_jump_media_selector"),
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = "Choose media session to jump to",
                        modifier = Modifier.size(20.dp),
                        tint = ink,
                    )
                }
            }
        }
        ChoiceMenu(expanded, { expanded = false }) {
            Text("Jump to media session", Modifier.padding(horizontal = 16.dp), style = Section)
            Text(
                "Moves cursor to its display and focuses the window.",
                Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                color = TextSecondary,
                style = Detail,
            )
            for (source in sources) key(source.id) {
                val isAuto = source.id == autoTarget.id
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "${playerName(source, sessions)} · ${statusLabel(source)}",
                                    Modifier.weight(1f),
                                    style = Action,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (source.underCursor || isAuto) {
                                    Text(
                                        text = if (source.underCursor) "Cursor display" else "Current target",
                                        color = StatusNoteBlue,
                                        style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
                                        modifier = Modifier
                                            .background(Selected, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                source.title.ifBlank { source.id },
                                color = TextSecondary,
                                style = Detail,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!source.canJump) {
                                Text("Window not located", color = WarningColor, style = Detail)
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.DesktopWindows,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = TextSecondary,
                                    )
                                    Text(
                                        source.displayName ?: "Location unknown",
                                        color = TextSecondary,
                                        style = Detail,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    },
                    onClick = { expanded = false; onJump(source.id) },
                    modifier = Modifier
                        .heightIn(min = 64.dp)
                        .then(if (isAuto) Modifier.background(Selected.copy(alpha = 0.45f)) else Modifier),
                )
            }
        }
    }
}

@Composable
internal fun VideoMenuButton(
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(
        when {
            !enabled -> SlateSurface
            expanded || pressed -> Selected
            else -> Color.Transparent
        },
        tween(100),
    )
    val fg = when {
        !enabled -> DisabledInk
        expanded || pressed -> OnSelectedBlue
        else -> TextPrimary
    }
    Row(
        modifier = Modifier
            .testTag("btn_video_controls")
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .semantics { selected = expanded }
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.OndemandVideo, contentDescription = null, modifier = Modifier.size(18.dp), tint = fg)
        Text(
            text = "Video",
            color = fg,
            style = Compact.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = if (expanded) FontWeight.SemiBold else FontWeight.Medium),
            maxLines = 1,
        )
    }
}

@Composable
internal fun VideoControlsPanel(
    targeted: Boolean,
    enabled: Boolean,
    onClose: () -> Unit,
    send: (KeyMessage) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val maxPanelHeight = maxHeight.coerceAtMost(480.dp)
        val scroll = rememberScrollState()
        Surface(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .heightIn(max = maxPanelHeight)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                }
                .testTag("video_controls_panel"),
            shape = RoundedCornerShape(16.dp),
            color = PanelSurface,
            border = BorderStroke(1.dp, SlateBorder),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OndemandVideo,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = AccentBlue,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Video controls",
                            color = TextPrimary,
                            style = Title.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = "Fullscreen and screen magnification",
                            color = TextSecondary,
                            style = Detail.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        )
                    }
                    ActionTile(
                        name = "Close",
                        modifier = Modifier.testTag("btn_close_video_controls"),
                        icon = Icons.Default.Close,
                        flat = true,
                        ink = TextSecondary,
                        click = onClose,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(
                            text = "FULLSCREEN",
                            color = TextSecondary,
                            style = Category.copy(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (spec in fullscreenControls) {
                                VideoControlTile(
                                    spec = spec,
                                    enabled = enabled,
                                    modifier = Modifier.weight(1f),
                                    onClick = { send(spec.command) },
                                )
                            }
                        }
                        Text(
                            text = if (targeted) {
                                "Brings the selected video window forward. Keep its tab visible."
                            } else {
                                "If fullscreen doesn't respond, click the video once and retry."
                            },
                            color = TextSecondary,
                            style = Detail.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        )
                    }
                    HorizontalDivider(color = SlateBorder)
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(
                            text = "WINDOWS MAGNIFIER",
                            color = TextSecondary,
                            style = Category.copy(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (spec in magnifierControls) {
                                VideoControlTile(
                                    spec = spec,
                                    enabled = enabled,
                                    modifier = Modifier.weight(1f),
                                    onClick = { send(spec.command) },
                                )
                            }
                        }
                        Text(
                            text = "Magnifies the screen around your cursor.",
                            color = TextSecondary,
                            style = Detail.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoControlTile(
    spec: VideoTileSpec,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(
        when {
            !enabled -> SlateSurface
            pressed -> Selected
            else -> ControlSurface
        },
        tween(100),
    )
    val fg = when {
        !enabled -> DisabledInk
        pressed -> OnSelectedBlue
        else -> TextPrimary
    }
    Column(
        modifier = modifier
            .testTag(spec.tag)
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(spec.icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = fg)
        Text(
            text = spec.label,
            color = fg,
            style = Compact.copy(fontSize = 12.sp, lineHeight = 15.sp),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
