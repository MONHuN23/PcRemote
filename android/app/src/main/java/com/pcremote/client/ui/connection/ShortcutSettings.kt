package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.OrderRow
import com.pcremote.client.ui.theme.*

/** The keys above the phone's keyboard. Every edit saves immediately (F-13). */
@Composable
internal fun ShortcutSettings(pinned: List<KeyboardShortcut>, save: (List<KeyboardShortcut>) -> Unit) {
    Column {
        Text("Pinned · ${pinned.size}/${KeyboardShortcut.LIMIT}", Modifier.semantics { heading() }, style = Body)
        Text("PC edit always stays first · Changes apply immediately.", color = TextSecondary, style = Detail)
    }
    if (pinned.isEmpty()) Hint("Only PC edit will appear.", "shortcuts_none")
    Column(verticalArrangement = Arrangement.spacedBy(if (largeText) 4.dp else 9.dp)) {
        pinned.forEachIndexed { index, shortcut ->
            OrderRow(shortcut.label, shortcut.name.lowercase(), index, pinned.lastIndex, spoken = shortcut.spokenLabel,
                move = { to -> save(pinned.toMutableList().apply { add(to, removeAt(index)) }) }) { save(pinned - shortcut) }
        }
    }
    LinkButton("Restore defaults", Modifier.testTag("shortcuts_restore")) { save(KeyboardShortcut.defaults) }
    CategoryLabel("Available")
    val full = pinned.size == KeyboardShortcut.LIMIT
    if (full) Hint("Remove a shortcut to add another.", "shortcuts_full")
    Grid(2, (KeyboardShortcut.entries - pinned.toSet()).map { shortcut ->
        { place ->
            ActionTile("Add ${shortcut.spokenLabel}", place, label = "+ ${shortcut.label}", enabled = !full) { save(pinned + shortcut) }
        }
    })
}
