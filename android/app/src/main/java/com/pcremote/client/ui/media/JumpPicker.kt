package com.pcremote.client.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.pcremote.client.protocol.BrowserTab
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** Same rule as the PC: a media title is the page title, or the page title's beginning. */
internal fun isTabOf(tab: BrowserTab, session: MediaSessionInfo): Boolean {
    fun plain(title: String) = title.trim().lowercase().replace(Regex("\\s+"), " ")
    val page = plain(tab.title)
    val media = plain(session.title)
    return tab.app == session.app && media.isNotEmpty() &&
        (page == media || listOf(" - ", " — ", " – ").any { page.startsWith(media + it) })
}

/** Jump, and an arrow that opens the list of places to jump to when there may be several. */
@Composable
internal fun JumpToMedia(
    media: MediaUiState,
    label: String? = null,
    panel: Boolean = false,
    onAutoJump: (() -> Unit)? = null,
    onJump: (String) -> Unit,
    onOpenTabs: () -> Unit = {},
    onJumpTab: (String, Boolean) -> Unit = { _, _ -> },
) {
    val autoTarget = autoJumpPreview(media.jumpSources) ?: return
    val ink = if (panel) AccentBlue else TextPrimary
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionTile("Jump to Media", icon = PlaybackJumpIcon, label = label, flat = true, ink = ink) {
                if (onAutoJump != null) onAutoJump() else onJump(autoTarget.id)
            }
            if (media.hasJumpChoice) {
                Box(Modifier.width(1.dp).height(24.dp).background(SlateBorder))
                IconButton(
                    onClick = { expanded = true; onOpenTabs() },
                    modifier = Modifier.size(48.dp)
                        .background(if (expanded) Selected else Color.Transparent, RoundedCornerShape(12.dp))
                        .testTag("btn_jump_media_selector"),
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, "Choose media to jump to", Modifier.size(20.dp), tint = ink)
                }
            }
        }
        if (expanded && media.hasJumpChoice && !LocalBlocked.current) {
            JumpMenu(onDismiss = { expanded = false }) {
                JumpList(
                    media, autoTarget,
                    onJump = { expanded = false; onJump(it) },
                    onJumpTab = { id, fullscreen -> expanded = false; onJumpTab(id, fullscreen) },
                )
            }
        }
    }
}

/**
 * Sits on top of its button and grows upwards. A DropdownMenu picks its side by its height, so it
 * would hop from below the button to above it when the loading line becomes a list.
 */
private class AbovePosition(private val side: Int, private val top: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ) = IntOffset(
        anchorBounds.left.coerceAtMost(windowSize.width - popupContentSize.width - side).coerceAtLeast(side),
        (anchorBounds.top - popupContentSize.height).coerceAtLeast(top)
            .coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)),
    )
}

@Composable
private fun JumpMenu(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val screen = LocalConfiguration.current
    val position = with(LocalDensity.current) {
        remember(this) { AbovePosition(side = 8.dp.roundToPx(), top = 48.dp.roundToPx()) }
    }
    Popup(position, onDismiss, PopupProperties(focusable = true)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SlateSurfaceVariant,
            contentColor = TextPrimary,
            shadowElevation = 6.dp,
        ) {
            Column(
                Modifier.width(minOf(screen.screenWidthDp.dp - 32.dp, 320.dp))
                    .heightIn(max = minOf(screen.screenHeightDp.dp - 64.dp, 640.dp))
                    .testTag("jump_list")
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun JumpList(
    media: MediaUiState,
    autoTarget: MediaSessionInfo,
    onJump: (String) -> Unit,
    onJumpTab: (String, Boolean) -> Unit,
) {
    val withTabs = media.canListTabs
    val tabs = if (withTabs) media.tabs else emptyList()
    val targetTab = tabs.firstOrNull { isTabOf(it, autoTarget) }
    val players = media.jumpSources.filter { s -> tabs.none { isTabOf(it, s) } }
    Text("Jump to media", Modifier.padding(horizontal = 16.dp).semantics { heading() }, TextPrimary,
        style = Section.copy(lineHeight = 20.sp))
    Text(
        if (withTabs) "Tap a row to jump there. The frame button also makes it fullscreen." else "Tap a row to jump there.",
        Modifier.padding(start = 16.dp, top = 2.dp, end = 16.dp, bottom = if (withTabs) 0.dp else 6.dp),
        TextSecondary, style = SmallLine,
    )
    if (withTabs) {
        SectionLabel("BROWSER TABS WITH SOUND")
        when {
            media.tabsLoading -> StatusRow("Looking for playing tabs…", busy = true)
            tabs.isEmpty() && media.tabsComplete -> StatusRow("No browser tab is playing sound.")
        }
        for (tab in tabs) key(tab.id) { TabRow(tab, tab === targetTab, onJumpTab) }
        if (!media.tabsLoading && !media.tabsComplete) {
            Text("Some tabs could not be checked.",
                Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 4.dp), WarningColor, style = SmallLine)
        }
        if (players.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp), color = SlateBorder)
            SectionLabel("OTHER PLAYERS")
        }
    }
    for (player in players) key(player.id) {
        PlayerRow(player, media.sessions, isTarget = player.id == autoTarget.id, showCursor = !withTabs) { onJump(player.id) }
    }
}

private val SmallLine = Detail.copy(lineHeight = 16.sp)

@Composable
private fun SectionLabel(text: String) = Text(text,
    Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp).semantics { heading() },
    TextSecondary, style = Category.copy(lineHeight = 14.sp))

@Composable
private fun StatusRow(text: String, busy: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(text, style = SmallLine)
    }
}

private fun Modifier.targetRow(isTarget: Boolean) =
    if (isTarget) background(Selected.copy(alpha = 0.45f)) else this

@Composable
private fun TabRow(tab: BrowserTab, isTarget: Boolean, onJump: (String, Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).targetRow(isTarget),
        verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).fillMaxHeight().heightIn(min = 64.dp)
                .clickable(role = Role.Button) { onJump(tab.id, false) }
                .testTag("jump_tab_${tab.id}")
                .padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Text(tab.title.removeSuffix(" - YouTube").ifBlank { "Untitled" }, style = Action, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            DetailLine(listOfNotNull(tab.app, tab.displayName).joinToString(" · ")) {
                if (tab.state == "muted") {
                    Icon(Icons.AutoMirrored.Filled.VolumeOff, "Muted in the browser",
                        Modifier.padding(start = 4.dp).size(16.dp), tint = WarningColor)
                }
                if (!tab.selected) Badge("Background tab") else if (tab.underCursor) Badge("Cursor display")
            }
        }
        Box(Modifier.width(1.dp).height(24.dp).background(SlateBorder))
        Box(
            Modifier.width(56.dp).fillMaxHeight()
                .clickable(role = Role.Button) { onJump(tab.id, true) }
                .testTag("jump_tab_fullscreen_${tab.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(EnterFullscreenIcon, "Jump and fullscreen", Modifier.size(20.dp), tint = TextPrimary)
        }
    }
}

@Composable
private fun PlayerRow(
    player: MediaSessionInfo, sessions: List<MediaSessionInfo>, isTarget: Boolean, showCursor: Boolean,
    onClick: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().targetRow(isTarget).heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("jump_player_${player.id}")
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(player.title.removeSuffix(" - YouTube").ifBlank { player.id }, style = Action, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        val about = "${playerName(player, sessions)} · ${statusLabel(player)}"
        if (player.canJump) {
            DetailLine("$about · ${player.displayName ?: "Location unknown"}") {
                if (showCursor && player.underCursor) Badge("Cursor display")
            }
        } else DetailLine("$about · Window not located", WarningColor)
    }
}

@Composable
private fun DetailLine(text: String, ink: Color = DisplayDetailText, end: @Composable RowScope.() -> Unit = {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.DesktopWindows, null, Modifier.size(14.dp), tint = ink)
        Text(text, Modifier.weight(1f, fill = false), ink, style = SmallLine, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        end()
    }
}

@Composable
private fun Badge(text: String) = Text(
    text,
    Modifier.padding(start = 4.dp).background(Selected, RoundedCornerShape(6.dp))
        .padding(horizontal = 6.dp, vertical = 2.dp),
    StatusNoteBlue,
    style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
    maxLines = 1,
)
