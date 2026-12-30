package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.OrderRow
import com.pcremote.client.ui.theme.*

/** The keys above the phone's keyboard. Nothing is kept before Save. */
@Composable
internal fun ShortcutSettings(pinned: List<KeyboardShortcut>, save: (List<KeyboardShortcut>) -> Unit, cancel: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf(pinned) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Pinned · ${draft.size}/${KeyboardShortcut.LIMIT}", Modifier.semantics { heading() }, style = Body)
            Text("PC edit always stays first.", color = TextSecondary, style = Detail)
        }
        ActionTile("Save", Modifier.testTag("shortcuts_save"), primary = true) { save(draft) }
    }
    if (draft.isEmpty()) Hint("Only PC edit will appear.", "shortcuts_none")
    Column(verticalArrangement = Arrangement.spacedBy(if (largeText) 4.dp else 9.dp)) {
        draft.forEachIndexed { index, shortcut ->
            OrderRow(shortcut.label, shortcut.name.lowercase(), index, draft.lastIndex, spoken = shortcut.spokenLabel,
                move = { to -> draft = draft.toMutableList().apply { add(to, removeAt(index)) } }) { draft = draft - shortcut }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        LinkButton("Restore defaults") { draft = KeyboardShortcut.defaults }
        ActionTile("Cancel", Modifier.testTag("shortcuts_cancel"), flat = true, click = cancel)
    }
    CategoryLabel("Available")
    val full = draft.size == KeyboardShortcut.LIMIT
    if (full) Hint("Remove a shortcut to add another.", "shortcuts_full")
    Grid(2, (KeyboardShortcut.entries - draft.toSet()).map { shortcut ->
        { place ->
            ActionTile("Add ${shortcut.spokenLabel}", place, label = "+ ${shortcut.label}", enabled = !full) { draft = draft + shortcut }
        }
    })
}
