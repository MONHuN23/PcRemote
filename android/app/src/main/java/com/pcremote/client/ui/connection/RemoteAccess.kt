package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pcremote.client.BuildConfig
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.remoteHostOrNull
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** Pairing with a PC over Tailscale: its own address and its own PIN entry. A page of the connection sheet. */
@Composable
internal fun RemoteAccessPage(uiState: UiState, busy: Boolean, onConnect: (String, Int) -> Unit, onForget: () -> Unit) {
    val paired = uiState.remote
    val shown = paired?.host ?: uiState.currentHost?.takeIf { uiState.onRemote }
    val shownPort = paired?.port ?: if (uiState.onRemote) uiState.currentPort else BuildConfig.DEFAULT_WS_PORT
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
    Hint("Use the official Tailscale apps on this phone and the PC, then allow this phone in PcRemote on the PC " +
        "(Settings > Tailscale). It shows the address to enter here.", "remote_intro")
    val named = paired != null && paired.host != paired.ip
    if (paired != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Tailscale address", style = Body)
                Text(paired.ip, color = TextSecondary, style = Detail)
            }
            RowIcon(Glyphs.Route, TextPrimary)
        }
        if (named) Hint("MagicDNS · ${paired.host}", "remote_name")
    }
    LabeledField(if (paired != null) "Saved remote address" else "PC's Tailscale address", address, { address = it },
        "remote_host_input", isError = address.isNotBlank() && host == null,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
    if (address.isNotBlank() && host == null) Text("Enter a 100.x.y.z address or a full name ending in .ts.net",
        Modifier.testTag("remote_host_error"), StatusErrorColor, style = Detail)
    if (paired != null && named) SideBySide(listOf(
        { ActionTile("Use IP", it.testTag("btn_remote_ip")) { address = paired.ip } },
        { ActionTile("Use MagicDNS", it.testTag("btn_remote_name")) { address = paired.host } },
    ))
    if (pasted == null) LabeledField("Port", port, { port = it }, "remote_port_input", isError = number == null,
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        actions = KeyboardActions(onDone = { connect() }))
    (uiState.connectionState as? ConnectionState.RouteFailed)?.let { Hint(it.problem.help, "remote_problem", WarningColor) }
    ActionTile("Connect via Tailscale", Modifier.fillMaxWidth().testTag("btn_remote_connect"),
        enabled = ready, primary = true, click = ::connect)
    if (paired != null) OutlineButton("Forget remote address", Modifier.fillMaxWidth().testTag("btn_forget_remote"), click = onForget)
    Hint("Keyboard and mouse work as at home, so this phone has full control of the PC. Clipboard transfer " +
        "and display names need a permission on the PC. Changing the display setup only works at home.", "remote_scope")
}
