package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.SavedPc
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.StatusErrorColor

internal val SavedPc.route get() = if (remote) "Tailscale" else "Local"

/** A saved address the card above doesn't show. A tap connects, Forget PC asks first. */
@Composable
internal fun SavedRow(pc: SavedPc, onConnect: () -> Unit, onForget: () -> Unit) {
    val tag = "saved_${pc.host}_${pc.port}"
    val forget: @Composable (Modifier) -> Unit = {
        ForgetButton(pc, it.testTag("btn_forget_${pc.host}_${pc.port}"), outlined = largeText, click = onForget)
    }
    val row: @Composable () -> Unit = {
        Entry(pc.name, "${pc.route} · ${pc.address}", tag, clickLabel = "Connect", icon = { RowIcon(if (pc.remote) Glyphs.Route else Glyphs.Displays) },
            end = { if (!largeText) forget(Modifier) }, click = onConnect)
    }
    if (largeText) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { row(); forget(Modifier.fillMaxWidth()) }
    else row()
}

@Composable
internal fun ForgetButton(pc: SavedPc, modifier: Modifier, outlined: Boolean = true, click: () -> Unit) =
    ActionTile("Forget PC ${pc.name}, ${pc.route}", modifier, label = "Forget PC", flat = true, outlined = outlined,
        ink = StatusErrorColor, padding = if (outlined) 12.dp else 4.dp, click = click)

/** Names the exact address: two PCs can have the same name, and one PC two addresses. */
@Composable
internal fun ForgetDialog(pc: SavedPc, uiState: UiState, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val inUse = pc.isAt(uiState.currentHost, uiState.currentPort) &&
        uiState.connectionState !is ConnectionState.PowerOffline &&
        uiState.connectionState !in listOf(ConnectionState.Disconnected, ConnectionState.Unreachable)
    val text = listOfNotNull(
        "This phone removes the address and its PIN." + if (inUse) " The connection ends." else "",
        (uiState.saved - pc).firstOrNull()?.let { "${it.route} · ${it.address} stays saved." },
        "Its favorite apps on this phone are removed too.".takeIf { pc.takesFavorites },
        "The PC’s own settings and sleep timer don’t change.",
    ).joinToString("\n")
    ConfirmDialog("Forget ${pc.name}?", text, "Forget", "forget", danger = false,
        subject = "${pc.route} · ${pc.address}", onCancel = onCancel, onConfirm = onConfirm)
}
