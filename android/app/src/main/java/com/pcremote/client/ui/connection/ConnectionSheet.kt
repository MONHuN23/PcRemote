package com.pcremote.client.ui.connection

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

@Composable
fun ConnectionSheet(
    uiState: UiState,
    onRescan: () -> Unit,
    onConnectToHost: (host: String, port: Int, pin: String?) -> Unit,
    onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onAcceptNoPin: () -> Unit,
    onDismiss: () -> Unit,
    onSelectRoute: (remote: Boolean) -> Unit,
    onForgetRemote: () -> Unit,
) {
    ModalPanel(onDismiss) {
        ConnectionSheetContent(uiState, onRescan, onConnectToHost, onSubmitPin, onDisconnect,
            onReconnect = onReconnect, onAcceptNoPin = onAcceptNoPin, close = onDismiss,
            onSelectRoute = onSelectRoute, onForgetRemote = onForgetRemote)
    }
}

internal val addressWithPort = Regex("""([^:/\s]+):(\d{1,5})""")

@Composable
fun ConnectionSheetContent(
    uiState: UiState,
    onRescan: () -> Unit,
    onConnectToHost: (host: String, port: Int, pin: String?) -> Unit,
    onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    onReconnect: () -> Unit = {}, onAcceptNoPin: () -> Unit = {}, close: () -> Unit = {},
    onSelectRoute: (remote: Boolean) -> Unit = {}, onForgetRemote: () -> Unit = {},
) {
    // Remote addresses have their own fields below.
    val manualHost = if (uiState.onRemote) uiState.localHost else uiState.currentHost
    val manualPort = if (uiState.onRemote) uiState.localPort else uiState.currentPort
    var host by remember(manualHost) { mutableStateOf(manualHost.orEmpty()) }
    var port by remember(manualPort) { mutableStateOf(manualPort.toString()) }
    var manualOpen by rememberSaveable { mutableStateOf(false) }
    val state = uiState.connectionState
    val busy = state is ConnectionState.Authenticating || state == ConnectionState.Connecting
    fun current(h: String, p: Int?) = h == uiState.currentHost && p == uiState.currentPort
    val number = if (port.isEmpty()) 9876 else port.takeIf { it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1..65535 }
    // The PC window shows "ip:port": accept that pasted into the address field as is.
    val pasted = addressWithPort.matchEntire(host.trim())
    val targetHost = pasted?.groupValues?.get(1) ?: host.trim()
    val targetPort = if (pasted != null) pasted.groupValues[2].toInt().takeIf { it in 1..65535 } else number
    val valid = targetHost.isNotEmpty() && targetPort != null && !(busy && current(targetHost, targetPort))
    fun connect() {
        if (valid) onConnectToHost(targetHost, targetPort, null)
    }
    Column(modifier.testTag("connection_sheet")) {
        PanelHeader {
            Text("Connect to PC", Modifier.weight(1f), style = Title)
            Close("close_connection", close)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().background(SlateSurfaceVariant, RoundedCornerShape(12.dp))
                .padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.DesktopWindows, null, tint = AccentBlue)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        uiState.hostname?.let { Text(it, style = Section) }
                        ConnectionStatus(state, uiState.status)
                        uiState.currentHost?.let {
                            Text("$it:${uiState.currentPort}", color = TextSecondary, style = Detail)
                            if (uiState.remoteIp != null && uiState.remoteIp != it) {
                                Text("Address ${uiState.remoteIp}", Modifier.testTag("remote_ip"), TextSecondary, style = Detail)
                            }
                        }
                    }
                }
                if (state !is ConnectionState.PinRequired && state != ConnectionState.ReplacedElsewhere) {
                    uiState.errorMessage?.let {
                        Text(it, Modifier.testTag("connection_error"), StatusErrorColor, style = Detail)
                    }
                }
                if (state is ConnectionState.Reconnecting) Text("Attempt ${state.attempt}", style = Detail)
                if (state == ConnectionState.ReplacedElsewhere) {
                    Text("Reconnect to take control.", color = TextSecondary, style = Detail)
                }
                if (state is ConnectionState.NoPinConfirmation) Column(Modifier.testTag("no_pin_section"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This PC no longer asks for a PIN. Connect only if you turned it off yourself.", style = Detail)
                    ActionTile("Connect without PIN", Modifier.fillMaxWidth().testTag("btn_accept_no_pin"),
                        primary = true, click = onAcceptNoPin)
                    ActionTile("Cancel", Modifier.fillMaxWidth().testTag("btn_cancel_no_pin"), flat = true,
                        outlined = true, click = onDisconnect)
                }
                if (uiState.remote != null && uiState.localHost != null) {
                    RouteChoice(uiState.onRemote, onSelectRoute)
                }
                uiState.movedHost?.let { pc ->
                    Text("Found ${pc.hostname} at a new address: ${pc.host}:${pc.port}",
                        Modifier.testTag("moved_host"), style = Detail)
                    ActionTile("Connect to new address", Modifier.fillMaxWidth().testTag("btn_moved_host"),
                        primary = true) { onConnectToHost(pc.host, pc.port, null) }
                }
                if (state !is ConnectionState.NoPinConfirmation && uiState.currentHost != null || state is ConnectionState.Connected) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (uiState.currentHost != null) ActionTile("Reconnect",
                            Modifier.weight(1f).testTag("btn_reconnect"), enabled = !busy, padding = 4.dp,
                            click = onReconnect)
                        if (state is ConnectionState.Connected) ActionTile("Disconnect",
                            Modifier.weight(1f).testTag("btn_disconnect"), flat = true, outlined = true,
                            ink = StatusErrorColor, padding = 4.dp, click = onDisconnect)
                    }
                }
            }
            key(uiState.currentHost, uiState.currentPort) {
                var value by remember { mutableStateOf(TextFieldValue()) }
                if (state is ConnectionState.PinRequired || (busy && value.text.isNotEmpty())) {
                    val focus = remember { FocusRequester() }
                    var submitted by remember(state) { mutableStateOf(false) }
                    val verify = {
                        if (state is ConnectionState.PinRequired && !submitted && value.text.length == 4) {
                            submitted = true
                            onSubmitPin(value.text)
                        }
                    }
                    Column(Modifier.testTag("pin_prompt_section")) {
                        Text("PIN for ${uiState.hostname.orEmpty()}", style = Section)
                        Text("4-digit PIN", style = Detail)
                        OutlinedTextField(value, { next ->
                            value = next.copy(text = next.text.filter { it in '0'..'9' }.take(4))
                        }, Modifier.fillMaxWidth().focusRequester(focus).testTag("pin_input"),
                            singleLine = true, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { verify() }))
                        (state as? ConnectionState.PinRequired)?.errorMessage?.let {
                            Text(it.ifBlank { "Check the PC PIN and try again." }, Modifier.testTag("pin_error_text"),
                                StatusErrorColor, style = Detail)
                        }
                        ActionTile("Verify PIN", Modifier.fillMaxWidth().testTag("btn_submit_pin"),
                            enabled = value.text.length == 4 && !submitted && !busy, primary = true, click = verify)
                    }
                    LaunchedEffect(state) {
                        if (!busy) {
                            value = value.copy(selection = TextRange(0, value.text.length))
                            focus.requestFocus()
                        }
                    }
                } else LaunchedEffect(state) { value = TextFieldValue() }
            }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Nearby PCs", Modifier.weight(1f), style = Section)
                    if (uiState.isScanning) CircularProgressIndicator(Modifier.size(16.dp))
                    ActionTile(if (uiState.isScanning) "Scanning" else "Rescan", Modifier.testTag("btn_rescan"),
                        if (uiState.isScanning) null else Icons.Default.Refresh,
                        if (uiState.isScanning) "Scanning" else "Rescan", enabled = !uiState.isScanning,
                        flat = true, ink = AccentBlue, padding = 8.dp, click = onRescan)
                }
                if (uiState.scanFailed) Text("Scan failed. Try again or enter an address.", color = StatusErrorColor)
                else if (uiState.discoveredHosts.isEmpty()) Text(if (uiState.isScanning) "Searching Wi-Fi…"
                    else "No PCs found. Check the same Wi-Fi or enter an address below.")
                for (pc in uiState.discoveredHosts.distinctBy { it.host to it.port }) key(pc.host, pc.port) {
                    val same = current(pc.host, pc.port)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 4.dp)
                        .testTag("discovered_host_${pc.host}_${pc.port}").semantics { selected = same }
                        .clickable(!(same && busy), role = Role.Button) { onConnectToHost(pc.host, pc.port, null) },
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Icon(Icons.Outlined.DesktopWindows, null, Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pc.hostname, style = Section)
                            Text("${pc.host}:${pc.port}", color = TextSecondary, style = Detail)
                        }
                        val pinStatus = if (pc.authRequired) "PIN required" else "No PIN"
                        if (same && state is ConnectionState.Connected) {
                            Icon(Icons.Default.CheckCircleOutline, "Connected, $pinStatus", Modifier.size(20.dp),
                                tint = StatusConnectedColor)
                        } else Icon(if (pc.authRequired) Icons.Default.Lock else Icons.Default.LockOpen,
                            pinStatus, Modifier.size(20.dp), tint = TextSecondary)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 4.dp), color = SlateBorder)
            RemoteAccessSection(uiState, busy, { h, p -> onConnectToHost(h, p, null) }, onForgetRemote)
            HorizontalDivider(color = SlateBorder)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("manual_connection")
                .clickable(role = Role.Button) { manualOpen = !manualOpen }
                .semantics { stateDescription = if (manualOpen) "Expanded" else "Collapsed" },
                verticalAlignment = Alignment.CenterVertically) {
                Text("Manual connection", Modifier.weight(1f), style = Section)
                Icon(if (manualOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
                    Modifier.size(20.dp), tint = TextSecondary)
            }
            if (manualOpen) {
                val portFocus = remember { FocusRequester() }
                val hostField: @Composable (Modifier) -> Unit = { mod ->
                    Column(mod) {
                        Text("PC address", style = Detail)
                        OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth().testTag("manual_host_input"),
                            singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { portFocus.requestFocus() }))
                    }
                }
                val portField: @Composable (Modifier) -> Unit = { mod ->
                    Column(mod) {
                        Text("Port", style = Detail)
                        OutlinedTextField(port, { port = it }, Modifier.fillMaxWidth().focusRequester(portFocus)
                            .onFocusChanged { if (!it.hasFocus && port.isEmpty()) port = "9876" }
                            .testTag("manual_port_input"), singleLine = true, isError = number == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { connect() }))
                        if (number == null) Text("Enter 1–65535", color = StatusErrorColor, style = Detail)
                    }
                }
                BoxWithConstraints {
                    if (maxWidth < 320.dp || LocalDensity.current.fontScale > 1.3f)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { hostField(Modifier); portField(Modifier) }
                    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        hostField(Modifier.weight(1f))
                        portField(Modifier.width(88.dp))
                    }
                }
                Text("Default port 9876", color = TextSecondary, style = Detail)
                ActionTile("Connect", Modifier.fillMaxWidth().testTag("btn_manual_connect"),
                    enabled = valid, primary = true, click = ::connect)
            }
        }
    }
}
