package com.pcremote.client.ui.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private val videoKeys = listOf(
    "Toggle fullscreen" to KeyMessage("f"),
    "Exit fullscreen" to KeyMessage("escape"),
    "Zoom in" to KeyMessage("plus", listOf(KeyModifier.WIN)),
    "Zoom out" to KeyMessage("minus", listOf(KeyModifier.WIN)),
    "Zoom off" to KeyMessage("escape", listOf(KeyModifier.WIN)),
)

internal fun playerName(s: MediaSessionInfo, sessions: List<MediaSessionInfo>): String {
    val peers = sessions.filter { it.app == s.app }
    return if (peers.size > 1) "${s.app} ${peers.indexOf(s) + 1}" else s.app
}

@Composable
internal fun JumpToMedia(sessions: List<MediaSessionInfo>, label: String? = null,
    panel: Boolean = false, onJump: (String) -> Unit) {
    val sources = sessions.filter { it.isPlaying || it.status == "paused" }
    if (sources.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box {
        ActionTile("Jump to Media", icon = if (panel) Icons.Outlined.NearMe else PlaybackJumpIcon,
            label = label, flat = true, ink = if (panel) AccentBlue else TextPrimary) {
            if (sources.size == 1) onJump(sources.single().id) else expanded = true
        }
        ChoiceMenu(expanded, { expanded = false }) {
            Text("Move cursor to player", Modifier.padding(horizontal = 16.dp), style = Section)
            Text("Moves to the center of the player’s display.", Modifier.padding(horizontal = 16.dp),
                color = TextSecondary, style = Detail)
            for (source in sources) key(source.id) {
                DropdownMenuItem({
                    Column {
                        Text("${playerName(source, sessions)} · ${statusLabel(source)}", style = Action)
                        Text(source.title.ifBlank { source.id }, color = TextSecondary, style = Detail)
                        if (!source.canJump) Text("Window not located", color = TextSecondary, style = Detail)
                    }
                }, { expanded = false; onJump(source.id) }, Modifier.heightIn(min = 64.dp))
            }
        }
    }
}

@Composable
internal fun VideoMenu(targeted: Boolean, enabled: Boolean, send: (KeyMessage) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ActionTile("Video", flat = true, enabled = enabled) { open = true }
        ChoiceMenu(open, { open = false }) {
            videoKeys.forEachIndexed { index, (label, command) ->
                if (index == 0 || index == 2) {
                    if (index == 2) HorizontalDivider(color = SlateBorder)
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Text(if (index == 0) "Fullscreen" else "Windows Magnifier", style = Section)
                        Text(when {
                            index == 2 -> "Enlarges the screen around the pointer."
                            targeted -> "Brings the selected video window forward. Keep its tab visible."
                            else -> "F controls the focused player. Click the video once if nothing happens."
                        }, color = TextSecondary, style = Detail)
                    }
                }
                DropdownMenuItem({ Text(label) }, { open = false; send(command) })
            }
        }
    }
}
