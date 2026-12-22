package com.pcremote.client.ui.keyboard

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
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
        ChoiceMenu(open, { open = false }) {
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
            Text("Clipboard transfer", Modifier.padding(horizontal = 16.dp), style = Action)
            Text(
                if (available) "Replaces the destination clipboard once. Unencrypted Wi-Fi. Avoid sensitive text."
                else "Update PcRemote, enable Allow text transfer on PC and reconnect with a PIN.",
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
