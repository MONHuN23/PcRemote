package com.pcremote.client.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

/** A place to jump to: a browser tab with sound, or a player that has no such tab. */
internal data class JumpRow(
    val id: String,
    val isTab: Boolean,
    val title: String,
    val about: String,
    /** The one that the playback buttons control. */
    val current: Boolean,
    val canFullscreen: Boolean,
    val lost: Boolean = false,
) {
    val tag: String get() = if (isTab) "tab" else "player"
}

/** The player the buttons control, if a jump can go there; else the one a jump would pick. */
internal val MediaUiState.jumpTarget: MediaSessionInfo?
    get() = jumpSources.firstOrNull { it.id == target } ?: autoJumpPreview(jumpSources)

internal fun MediaUiState.jumpRows(): List<JumpRow> {
    val sources = jumpSources
    val target = jumpTarget
    val listed = if (canListTabs) tabs else emptyList()
    val targetTab = target?.let { t -> listed.firstOrNull { isTabOf(it, t) } }
    fun title(text: String, fallback: String) = text.removeSuffix(" - YouTube").ifBlank { fallback }
    return listed.map { tab ->
        JumpRow(tab.id, true, title(tab.title, "Untitled"),
            listOfNotNull(tab.app, tab.displayName, "Muted".takeIf { tab.state == "muted" }).joinToString(" · "),
            current = tab === targetTab, canFullscreen = true)
    } + sources.filter { s -> listed.none { isTabOf(it, s) } }.map { s ->
        val place = if (s.canJump) s.displayName ?: "Location unknown" else "Window not located"
        JumpRow(s.id, false, title(s.title, s.id),
            listOfNotNull(s.app, place, "Paused".takeIf { !s.isPlaying }).joinToString(" · "),
            current = s.id == target?.id, canFullscreen = s.canJump && canTargetFullscreen, lost = !s.canJump)
    }
}

/** The list of places to jump to. It lies over the lower part of the touchpad. */
@Composable
internal fun JumpList(
    media: MediaUiState,
    onPick: (JumpRow, Boolean) -> Unit,
    onAuto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = media.jumpRows()
    PadCard("Jump to media", modifier.testTag("jump_list"), action = {
        if (media.pinnedSession != null) OnThisPhone {
            ActionTile("Auto", Modifier.testTag("jump_auto"), flat = true, ink = StatusNoteBlue, style = Control, padding = 12.dp,
                click = onAuto)
        }
    }) {
        Column(Modifier.heightIn(max = 286.dp).verticalScroll(rememberScrollState()),
            Arrangement.spacedBy(4.dp)) {
            for (row in rows) key(row.tag, row.id) { Place(row) { onPick(row, it) } }
            if (media.tabsLoading && media.tabs.isEmpty() && media.canListTabs) Line("Looking for playing tabs…", busy = true)
            else if (!media.tabsLoading && !media.tabsComplete) {
                Line(if (media.videoFullscreen == true) "Exit fullscreen to check hidden tabs."
                    else "Some tabs could not be checked.")
            }
        }
    }
}

@Composable
private fun Line(text: String, busy: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(text, color = if (busy) TextSecondary else WarningColor, style = Detail)
    }
}

@Composable
private fun Place(row: JumpRow, jump: (Boolean) -> Unit) {
    val usable = canAct()
    Row(
        Modifier.fillMaxWidth().alpha(if (usable) 1f else DISABLED_ALPHA).height(IntrinsicSize.Min).clip(RoundedCornerShape(14.dp))
            .background(if (row.current) Selected else ControlSurface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f).fillMaxHeight().heightIn(min = 60.dp)
                .clickable(usable, role = Role.Button) { jump(false) }
                .semantics { selected = row.current }
                .testTag("jump_${row.tag}_${row.id}")
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Text(row.title, style = Control, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(row.about, color = when {
                row.lost -> WarningColor
                row.current -> OnSelectedBlue
                else -> TextSecondary
            }, style = Detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (row.canFullscreen) Box(
            Modifier.width(52.dp).fillMaxHeight()
                .clickable(usable, role = Role.Button) { jump(true) }
                .testTag("jump_${row.tag}_fullscreen_${row.id}"),
            Alignment.Center,
        ) {
            Icon(Glyphs.Fullscreen, "Jump and fullscreen", Modifier.size(22.dp), tint = TextPrimary)
        }
    }
}
