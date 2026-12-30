package com.pcremote.client.ui.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.remoteHostOrNull
import com.pcremote.client.ui.ActionTile
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.theme.*

/** Home network or Tailscale. Shown once both are saved; nothing switches by itself. */
@Composable
internal fun RouteChoice(remote: Boolean, onSelect: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("route_choice").background(SegmentSurface, RoundedCornerShape(12.dp))
        .padding(4.dp).selectableGroup()) {
        for ((label, value) in listOf("Local" to false, "Tailscale" to true)) {
            val chosen = remote == value
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(9.dp))
                .background(if (chosen) Selected else SegmentSurface)
                .selectable(chosen, role = Role.RadioButton) { onSelect(value) }
                .testTag("route_${label.lowercase()}"), Alignment.Center) {
                Text(label, color = if (chosen) OnSelectedBlue else TextPrimary, style = Control)
            }
        }
    }
}

/** Pairing with a PC over Tailscale: its own address and its own PIN entry. */
@Composable
internal fun RemoteAccessSection(uiState: UiState, busy: Boolean, onConnect: (String, Int) -> Unit, onForget: () -> Unit) {
    val shown = uiState.remote?.host ?: uiState.currentHost?.takeIf { uiState.onRemote }
    val shownPort = if (uiState.remote != null) uiState.remote.port else if (uiState.onRemote) uiState.currentPort else 9876
    var open by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable(shown) { mutableStateOf(shown.orEmpty()) }
    var port by rememberSaveable(shownPort) { mutableStateOf(shownPort.toString()) }
    // The PC window shows "ip:port": accept that as well.
    val pasted = addressWithPort.matchEntire(address.trim())
    val host = remoteHostOrNull(pasted?.groupValues?.get(1) ?: address)
    val number = (pasted?.groupValues?.get(2) ?: port).toIntOrNull()?.takeIf { it in 1..65535 }
    val ready = host != null && number != null &&
        !(busy && host == uiState.currentHost && number == uiState.currentPort)
    fun connect() {
        if (ready) onConnect(host!!, number!!)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("remote_access")
            .clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Remote access", style = Section)
                Text(uiState.remote?.let { "Tailscale · ${it.host}" } ?: "Tailscale · not set up",
                    color = TextSecondary, style = Detail)
            }
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(20.dp), TextSecondary)
        }
        if (!open) return@Column
        Text("Use the official Tailscale apps on this phone and the PC, then allow this phone in PcRemote on the PC " +
            "(Settings > Tailscale). It shows the address to enter here.", color = TextSecondary, style = Detail)
        Text("PC's Tailscale address", style = Detail)
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth().testTag("remote_host_input"),
            singleLine = true, isError = address.isNotBlank() && host == null,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        if (address.isNotBlank() && host == null) Text("Enter a 100.x.y.z address or a full name ending in .ts.net",
            Modifier.testTag("remote_host_error"), StatusErrorColor, style = Detail)
        if (pasted == null) {
            Text("Port", style = Detail)
            OutlinedTextField(port, { port = it }, Modifier.fillMaxWidth().testTag("remote_port_input"),
                singleLine = true, isError = number == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { connect() }))
        }
        ActionTile("Connect via Tailscale", Modifier.fillMaxWidth().testTag("btn_remote_connect"),
            enabled = ready, primary = true, click = ::connect)
        if (uiState.remote != null) ActionTile("Forget remote address", Modifier.fillMaxWidth().testTag("btn_forget_remote"),
            flat = true, outlined = true, click = onForget)
        Text("Keyboard and mouse work as at home, so this phone has full control of the PC. Clipboard transfer " +
            "and display names need a permission on the PC. Changing the display setup only works at home.", color = TextSecondary, style = Detail)
        Text("Can't connect? Check that Tailscale is on here and on the PC, that the PC allows this phone, and that " +
            "Windows Firewall lets PcRemote through. If only the name fails, use the 100.x.y.z address.",
            color = TextSecondary, style = Detail)
    }
}
