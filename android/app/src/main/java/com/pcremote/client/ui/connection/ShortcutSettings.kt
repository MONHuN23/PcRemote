package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut

@Composable
internal fun ShortcutSettings(pinned: List<KeyboardShortcut>, onChange: (List<KeyboardShortcut>) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { editing = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Keyboard shortcuts")
    }
    if (!editing) return
    var draft by remember { mutableStateOf(pinned) }
    var adding by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("Keyboard shortcuts") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Pin up to five. Extra keys are always in PC edit.")
                draft.forEachIndexed { index, shortcut ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(shortcut.spokenLabel, Modifier.weight(1f))
                        IconButton(enabled = index > 0, onClick = {
                            draft = draft.toMutableList().apply { add(index - 1, removeAt(index)) }
                        }) {
                            Icon(Icons.Default.ArrowUpward, "Move ${shortcut.spokenLabel} earlier")
                        }
                        IconButton(onClick = { draft = draft - shortcut }) {
                            Icon(Icons.Default.Close, "Remove ${shortcut.spokenLabel}")
                        }
                    }
                }
                Box {
                    TextButton(enabled = draft.size < KeyboardShortcut.LIMIT, onClick = { adding = true }) {
                        Text("Add shortcut")
                    }
                    DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                        (KeyboardShortcut.entries - draft.toSet()).forEach {
                            DropdownMenuItem(text = { Text(it.spokenLabel) }, onClick = {
                                draft = draft + it
                                adding = false
                            })
                        }
                    }
                }
                TextButton(onClick = { draft = KeyboardShortcut.defaults }) { Text("Restore defaults") }
            }
        },
        confirmButton = { TextButton(onClick = { onChange(draft); editing = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
    )
}
