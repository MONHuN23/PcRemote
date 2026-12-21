package com.pcremote.client.ui.keyboard

import com.pcremote.client.data.KeyboardShortcut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.KeyMessage
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun EditMenu(
    available: Boolean,
    busy: Boolean,
    restoreFocus: () -> Unit,
    send: (KeyMessage) -> Unit,
    transfer: (Boolean) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf<Boolean?>(null) }
    val window = LocalWindowInfo.current
    LaunchedEffect(direction) {
        val toPc = direction ?: return@LaunchedEffect
        restoreFocus()
        // The popup owns window focus until its exit transition finishes.
        withTimeoutOrNull(750) {
            snapshotFlow { window.isWindowFocused }.first { it }
            transfer(toPc)
        }
        direction = null
    }
    Box {
        KeyPill("PC edit", "pc_edit") { open = true }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.widthIn(max = 264.dp),
        ) {
            Text("Focused PC app", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge)
            val edits = listOf(KeyboardShortcut.COPY, KeyboardShortcut.PASTE, KeyboardShortcut.CUT,
                KeyboardShortcut.UNDO, KeyboardShortcut.SELECT_ALL)
            for (shortcut in edits) {
                DropdownMenuItem(
                    modifier = Modifier.testTag("menu_${shortcut.name.lowercase()}"),
                    text = { Text(shortcut.spokenLabel) },
                    onClick = {
                        open = false
                        restoreFocus()
                        send(shortcut.message)
                    },
                )
            }
            HorizontalDivider()
            Text(
                if (available) "Replaces destination clipboard. Trusted Wi-Fi only. Avoid sensitive text."
                else "Update PcRemote, enable clipboard transfer on PC and reconnect with a PIN.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            for (toPc in listOf(true, false)) {
                DropdownMenuItem(
                    text = { Text(if (toPc) "Phone → PC" else "PC → phone") },
                    enabled = available && !busy && direction == null,
                    onClick = {
                        open = false
                        direction = toPc
                    },
                )
            }
            HorizontalDivider()
            Text("Keys", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge)
            for (shortcut in KeyboardShortcut.entries - edits.toSet()) {
                DropdownMenuItem(
                    modifier = Modifier.testTag("menu_${shortcut.name.lowercase()}"),
                    text = { Text(shortcut.spokenLabel) },
                    onClick = {
                        open = false
                        restoreFocus()
                        send(shortcut.message)
                    },
                )
            }
        }
    }
}
