package com.pcremote.client.ui.connection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

@Composable
internal fun ShortcutSettings(pinned: List<KeyboardShortcut>, save: (List<KeyboardShortcut>) -> Unit, cancel: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf(pinned) }
    BackHandler(onBack = cancel)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val short = maxHeight < 240.dp
        val narrow = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.3f
        val footer: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), Arrangement.spacedBy(8.dp, Alignment.End),
                Alignment.CenterVertically) {
                ActionTile("Cancel", flat = true, click = cancel)
                ActionTile("Save", primary = true) { save(draft) }
            }
        }
        Column {
            PanelHeader {
                ActionTile("Back", icon = Icons.Default.ArrowBack, flat = true, click = cancel)
                Text("Keyboard shortcuts", Modifier.weight(1f), style = Title)
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Text("Pinned · ${draft.size}/5", style = Section)
                Text("PC edit always stays first. Narrow screens show only the keys that fit.", style = Detail)
                if (draft.isEmpty()) Text("Only PC edit will appear.")
                draft.forEachIndexed { index, shortcut ->
                    val label = shortcut.spokenLabel
                    val buttons: @Composable () -> Unit = {
                        ActionTile("Move $label earlier", icon = Icons.Default.ArrowUpward,
                            enabled = index > 0, flat = true) {
                            draft = draft.toMutableList().apply { add(index - 1, removeAt(index)) }
                        }
                        ActionTile("Move $label later", icon = Icons.Default.ArrowDownward,
                            enabled = index < draft.lastIndex, flat = true) {
                            draft = draft.toMutableList().apply { add(index + 1, removeAt(index)) }
                        }
                        ActionTile("Remove $label", icon = Icons.Default.RemoveCircleOutline, flat = true) {
                            draft = draft - shortcut
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1} · $label", Modifier.weight(1f))
                        if (!narrow) buttons()
                    }
                    if (narrow) Row(Modifier.fillMaxWidth(), Arrangement.End) { buttons() }
                }
                ActionTile("Restore defaults", flat = true) { draft = KeyboardShortcut.defaults }
                Text("Available", style = Section)
                if (draft.size == 5) Text("Remove a shortcut to add another.", style = Detail)
                for (shortcut in KeyboardShortcut.entries - draft.toSet()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(shortcut.spokenLabel, Modifier.weight(1f))
                        ActionTile("Add ${shortcut.spokenLabel}", icon = Icons.Default.Add, flat = true,
                            enabled = draft.size < 5) { draft = draft + shortcut }
                    }
                }
                if (short) footer()
            }
            if (!short) footer()
        }
    }
}
