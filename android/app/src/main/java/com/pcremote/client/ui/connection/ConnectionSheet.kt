package com.pcremote.client.ui.connection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.BuildConfig
import com.pcremote.client.data.SavedPc
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlinx.coroutines.launch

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
    onForget: (SavedPc) -> Unit,
) {
    ModalPanel(onDismiss) {
        ConnectionSheetContent(uiState, onRescan, onConnectToHost, onSubmitPin, onDisconnect,
            onReconnect = onReconnect, onAcceptNoPin = onAcceptNoPin, close = onDismiss,
            onSelectRoute = onSelectRoute, onForget = onForget)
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
    onSelectRoute: (remote: Boolean) -> Unit = {}, onForget: (SavedPc) -> Unit = {},
) {
    var remotePage by rememberSaveable { mutableStateOf(false) }
    // By its address: it closes by itself when that isn't saved any more.
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    val state = uiState.connectionState
    val busy = state.isTrying
    val others = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    if (remotePage) BackHandler { remotePage = false }
    Column(modifier.testTag("connection_sheet")) {
        PanelHeader {
            if (remotePage) ActionTile("Back", Modifier.testTag("connection_back"), Glyphs.ArrowLeft, flat = true) { remotePage = false }
            Text(if (remotePage) "Remote access" else "Connect to PC", Modifier.weight(1f).semantics { heading() }, style = Title)
            Close("close_connection", close)
        }
        key(remotePage) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                uiState.forgetError?.let { Hint(it, "forget_error", StatusErrorColor) }
                if (remotePage) RemoteAccessPage(uiState, busy, { h, p -> remotePage = false; onConnectToHost(h, p, null) }) {
                    asking = uiState.saved.find { it.remote }?.address
                } else {
                    val firstLaunch = uiState.currentHost == null && uiState.saved.isEmpty()
                    if (firstLaunch) {
                        uiState.errorMessage?.let {
                            Text(it, Modifier.testTag("connection_error"), StatusErrorColor, style = Detail)
                        }
                        NearbyPcs(uiState, busy, onRescan) { h, p -> onConnectToHost(h, p, null) }
                        Rule()
                        Entry("Remote access", uiState.remote?.let { "Tailscale · ${it.host}" } ?: "Tailscale · not set up",
                            Glyphs.Route, "remote_access") { remotePage = true }
                    } else {
                        CurrentPc(uiState, busy, onConnectToHost, onSubmitPin, onDisconnect, onReconnect, onAcceptNoPin,
                            onSelectRoute, { onRescan(); scope.launch { others.bringIntoView() } }) { asking = it.address }
                        Entry("Remote access", uiState.remote?.let { "Tailscale · ${it.host}" } ?: "Tailscale · not set up",
                            Glyphs.Route, "remote_access") { remotePage = true }
                        val activeIsPaired = uiState.remote != null && uiState.localHost != null && (
                            (uiState.currentHost == uiState.localHost && uiState.currentPort == uiState.localPort) ||
                                (uiState.currentHost == uiState.remote.host && uiState.currentPort == uiState.remote.port)
                            )
                        val otherPcs = uiState.saved.filterNot { pc ->
                            pc.isAt(uiState.currentHost, uiState.currentPort) ||
                                (activeIsPaired && (
                                    pc.isAt(uiState.localHost, uiState.localPort) ||
                                        pc.isAt(uiState.remote?.host, uiState.remote?.port ?: -1)
                                    ))
                        }
                        Column(Modifier.bringIntoViewRequester(others), Arrangement.spacedBy(8.dp)) {
                            if (otherPcs.isNotEmpty()) {
                                Text("Saved PCs", Modifier.padding(top = 8.dp).semantics { heading() }, style = Body)
                                for (pc in otherPcs) key(pc.address) {
                                    SavedRow(pc, { onConnectToHost(pc.host, pc.port, null) }) { asking = pc.address }
                                }
                            }
                            NearbyPcs(uiState, busy, onRescan) { h, p -> onConnectToHost(h, p, null) }
                        }
                    }
                    ManualConnection(uiState, busy) { h, p -> onConnectToHost(h, p, null) }
                    Troubleshooting()
                }
            }
        }
    }
    uiState.saved.find { it.address == asking }?.let { pc ->
        ForgetDialog(pc, uiState, { asking = null }) { asking = null; onForget(pc) }
    }
}

/** The PC in use or used last: where it is, how it goes, and what can be done about it. */
@Composable
private fun CurrentPc(
    uiState: UiState, busy: Boolean, onConnectToHost: (String, Int, String?) -> Unit, onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit, onReconnect: () -> Unit, onAcceptNoPin: () -> Unit, onSelectRoute: (Boolean) -> Unit,
    onSwitch: () -> Unit, onForget: (SavedPc) -> Unit,
) = OutlineCard(Modifier.testTag("current_pc"), gap = 8.dp) {
    val state = uiState.connectionState
    val connected = state is ConnectionState.Connected
    val lost = state == ConnectionState.Unreachable
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RowIcon(Glyphs.Displays, TextPrimary)
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(uiState.hostname ?: "No saved PC", style = Body)
            Text(uiState.currentHost?.let { "$it:${uiState.currentPort}" } ?: "Choose one below", color = TextSecondary, style = Detail)
        }
    }
    if (uiState.remoteIp != null && uiState.remoteIp != uiState.currentHost) Hint("Address ${uiState.remoteIp}", "remote_ip")
    val activeSession = connected && uiState.power.stage == null
    Text(uiState.status + if (activeSession && !uiState.onRemote) " · Local" else "",
        Modifier.testTag("connection_state").semantics { liveRegion = LiveRegionMode.Polite },
        if (activeSession) StatusConnectedColor else StatusNoteBlue, style = Detail)
    if (state == ConnectionState.ReplacedElsewhere || state == ConnectionState.TwoPhones) {
        Text(if (state == ConnectionState.TwoPhones) TWO_PHONES else TAKEN_OVER, color = StatusErrorColor, style = Detail)
    } else if (state !is ConnectionState.PinRequired) uiState.errorMessage?.let {
        Text(it, Modifier.testTag("connection_error"), StatusErrorColor, style = Detail)
    }
    val target = uiState.currentHost to uiState.currentPort
    var pin by remember(target) { mutableStateOf(TextFieldValue()) }
    val asksPin = state is ConnectionState.PinRequired ||
        busy && state !is ConnectionState.Reconnecting && state != ConnectionState.RestartWaiting && pin.text.isNotEmpty()
    if (asksPin) PinEntry(state, pin, { pin = it }, onDisconnect, onSubmitPin)
    else LaunchedEffect(state, target) { pin = TextFieldValue() }
    if (state is ConnectionState.NoPinConfirmation) Column(Modifier.testTag("no_pin_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("This PC no longer asks for a PIN. Connect only if you turned it off yourself.", style = Detail)
        ActionTile("Connect without PIN", Modifier.fillMaxWidth().testTag("btn_accept_no_pin"),
            primary = true, click = onAcceptNoPin)
        ActionTile("Cancel", Modifier.fillMaxWidth().testTag("btn_cancel_no_pin"), click = onDisconnect)
    } else if (busy && !asksPin) AttemptCard(state, uiState.onRemote, onDisconnect)
    else if (!asksPin) {
        if (uiState.remote != null && uiState.localHost != null) Segments(listOf("Local" to false, "Tailscale" to true),
            uiState.onRemote, "route_choice", { if (it) "route_tailscale" else "route_local" }, onSelectRoute)
        uiState.movedHost?.let { pc ->
            Text("Found ${pc.hostname} at a new address: ${pc.host}:${pc.port}", Modifier.testTag("moved_host"), style = Detail)
            ActionTile("Connect to new address", Modifier.fillMaxWidth().testTag("btn_moved_host"),
                primary = true) { onConnectToHost(pc.host, pc.port, null) }
        }
        val reconnect: (@Composable (Modifier) -> Unit)? = if (uiState.currentHost == null || activeSession) null else ({
            ActionTile(if (lost) "Retry" else "Reconnect", it.testTag("btn_reconnect"), fill = Selected, ink = OnSelectedBlue,
                padding = 4.dp, click = onReconnect)
        })
        val switch: (@Composable (Modifier) -> Unit)? = if (!lost) null else ({
            ActionTile("Switch PC", it.testTag("btn_switch"), padding = 4.dp, click = onSwitch)
        })
        val disconnect: (@Composable (Modifier) -> Unit)? = if (!connected) null else ({
            ActionTile("Disconnect", it.testTag("btn_disconnect"), padding = 4.dp, click = onDisconnect)
        })
        SideBySide(listOfNotNull(disconnect, switch, reconnect))
    }
    uiState.saved.find { it.isAt(uiState.currentHost, uiState.currentPort) }?.let { pc ->
        ForgetButton(pc, Modifier.fillMaxWidth().testTag("btn_forget")) { onForget(pc) }
    }
}

/** Two buttons in a row, or below each other where large text needs the room. */
@Composable
internal fun SideBySide(buttons: List<@Composable (Modifier) -> Unit>) {
    if (buttons.isNotEmpty()) Grid(buttons.size, buttons)
}

@Composable
private fun PinEntry(state: ConnectionState, value: TextFieldValue, change: (TextFieldValue) -> Unit,
    onCancel: () -> Unit, onSubmit: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    var submitted by remember(state) { mutableStateOf(false) }
    val asks = state is ConnectionState.PinRequired
    val verify = {
        if (asks && !submitted && value.text.length == 4) {
            submitted = true
            onSubmit(value.text)
        }
    }
    Column(Modifier.testTag("pin_prompt_section"), Arrangement.spacedBy(8.dp)) {
        Column {
            FieldLabel("4-digit PIN")
            OutlinedTextField(value, { next -> change(next.copy(text = next.text.filter { it in '0'..'9' }.take(4))) },
                Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "4-digit PIN" }.testTag("pin_input"),
                singleLine = true, enabled = asks, visualTransformation = PasswordVisualTransformation(), textStyle = Field,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { verify() }), shape = fieldShape, colors = fieldColors())
        }
        (state as? ConnectionState.PinRequired)?.errorMessage?.let { raw ->
            val msg = when {
                raw.isBlank() ||
                    raw.equals("Invalid PIN", ignoreCase = true) ||
                    raw.equals("Wrong PIN", ignoreCase = true) ||
                    raw.equals("Authentication failed", ignoreCase = true) ->
                    "Wrong PIN — check the PcRemote window or system tray on the PC."
                else -> raw
            }
            Text(msg, Modifier.testTag("pin_error_text"), StatusErrorColor, style = Detail)
        }
        SideBySide(listOf(
            { ActionTile("Cancel", it.testTag("btn_cancel_pin"), click = onCancel) },
            { ActionTile("Verify PIN", it.testTag("btn_submit_pin"), enabled = value.text.length == 4 && !submitted && asks,
                primary = true, click = verify) },
        ))
    }
    LaunchedEffect(state) {
        if (asks) {
            change(value.copy(selection = TextRange(0, value.text.length)))
            focus.requestFocus()
        }
    }
}

@Composable
private fun NearbyPcs(uiState: UiState, busy: Boolean, onRescan: () -> Unit, onConnect: (String, Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Nearby PCs", Modifier.weight(1f).semantics { heading() }, style = Body)
        LinkButton(if (uiState.isScanning) "Scanning" else "Rescan", Modifier.testTag("btn_rescan"),
            enabled = !uiState.isScanning, click = onRescan)
    }
    if (uiState.scanFailed) Hint("Scan failed. Try again or enter an address.", "scan_failed", StatusErrorColor)
    else if (uiState.discoveredHosts.isEmpty()) Hint(if (uiState.isScanning) "Searching Wi-Fi…"
        else "No PCs found. Check the same Wi-Fi or enter an address below.", "scan_empty")
    val activeSession = uiState.connectionState is ConnectionState.Connected && uiState.power.stage == null
    for (pc in uiState.discoveredHosts.distinctBy { it.host to it.port }) key(pc.host, pc.port) {
        val same = pc.host == uiState.currentHost && pc.port == uiState.currentPort
        val connectedHere = same && activeSession && !uiState.onRemote
        if (connectedHere) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .background(ControlSurface, buttonShape)
                    .border(1.dp, FrontEdge, buttonShape)
                    .semantics(mergeDescendants = true) { selected = true }
                    .testTag("discovered_host_${pc.host}_${pc.port}")
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                Arrangement.spacedBy(13.dp), Alignment.CenterVertically,
            ) {
                RowIcon(Glyphs.Displays)
                Column(Modifier.weight(1f)) {
                    Text(pc.hostname, style = Body.copy(lineHeight = 19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${pc.host}:${pc.port}" + if (pc.authRequired) "" else " · No PIN",
                        Modifier.padding(top = 2.dp), TextSecondary, style = Detail)
                }
                Text(
                    "Connected",
                    Modifier.background(Selected, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                        .testTag("discovered_host_connected_badge"),
                    StatusConnectedColor,
                    style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp),
                    maxLines = 1,
                )
            }
        } else {
            Entry(pc.hostname, "${pc.host}:${pc.port}" + if (pc.authRequired) "" else " · No PIN",
                "discovered_host_${pc.host}_${pc.port}", Modifier.semantics { selected = same }, enabled = !(same && busy),
                icon = { RowIcon(Glyphs.Displays) }, end = { Chevron(Glyphs.ChevronRight) }) { onConnect(pc.host, pc.port) }
        }
    }
}

@Composable
private fun ManualConnection(uiState: UiState, busy: Boolean, onConnect: (String, Int) -> Unit) {
    // Remote addresses have a page of their own.
    val savedHost = if (uiState.onRemote) uiState.localHost else uiState.currentHost
    val savedPort = if (uiState.onRemote) uiState.localPort else uiState.currentPort
    var host by remember(savedHost) { mutableStateOf(savedHost.orEmpty()) }
    var port by remember(savedPort) { mutableStateOf(savedPort.toString()) }
    val defaultPort = BuildConfig.DEFAULT_WS_PORT
    val number = if (port.isEmpty()) defaultPort else port.takeIf { it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1..65535 }
    // The PC window shows "ip:port": accept that pasted into the address field as is.
    val pasted = addressWithPort.matchEntire(host.trim())
    val targetHost = pasted?.groupValues?.get(1) ?: host.trim()
    val targetPort = if (pasted != null) pasted.groupValues[2].toInt().takeIf { it in 1..65535 } else number
    val valid = targetHost.isNotEmpty() && targetPort != null &&
        !(busy && targetHost == uiState.currentHost && targetPort == uiState.currentPort)
    fun connect() {
        if (valid) onConnect(targetHost, targetPort!!)
    }
    if (!foldout("Manual connection", Glyphs.Keyboard, "manual_connection")) return
    val portFocus = remember { FocusRequester() }
    val hostField: @Composable (Modifier) -> Unit = { mod ->
        LabeledField("PC address", host, { host = it }, "manual_host_input", mod,
            keyboard = KeyboardOptions(imeAction = ImeAction.Next), actions = KeyboardActions(onNext = { portFocus.requestFocus() }))
    }
    val portField: @Composable (Modifier) -> Unit = { mod ->
        Column(mod) {
            LabeledField("Port", port, { port = it }, "manual_port_input", isError = number == null,
                field = Modifier.focusRequester(portFocus).onFocusChanged { if (!it.hasFocus && port.isEmpty()) port = defaultPort.toString() },
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                actions = KeyboardActions(onDone = { connect() }))
            if (number == null) Text("Enter 1–65535", color = StatusErrorColor, style = Detail)
        }
    }
    BoxWithConstraints {
        if (maxWidth < 280.dp || LocalDensity.current.fontScale > 1.3f)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { hostField(Modifier); portField(Modifier) }
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            hostField(Modifier.weight(2f))
            portField(Modifier.weight(1f))
        }
    }
    ActionTile("Connect", Modifier.fillMaxWidth().testTag("btn_manual_connect"), enabled = valid, primary = true, click = ::connect)
}

@Composable
private fun Troubleshooting() {
    if (foldout("Troubleshooting", Glyphs.Help, "troubleshooting")) Hint(
        "Check Windows sign-in, PcRemote startup and port ${BuildConfig.DEFAULT_WS_PORT}. For Tailscale check the approved phone, firewall, VPN and " +
            "DNS. Try the paired IP if DNS is unavailable.", "troubleshooting_text")
}

/** A row that opens what comes after it. */
@Composable
private fun foldout(name: String, icon: ImageVector, tag: String): Boolean {
    var open by rememberSaveable { mutableStateOf(false) }
    Entry(name, "", tag, Modifier.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }, flat = true,
        icon = { RowIcon(icon) }, end = { Chevron(if (open) Glyphs.ChevronUp else Glyphs.ChevronDown) }) { open = !open }
    return open
}

@Composable
internal fun RowIcon(icon: ImageVector, tint: Color = ItemIcon) = Icon(icon, null, Modifier.size(24.dp), tint)

@Composable
private fun Chevron(icon: ImageVector) = Icon(icon, null, Modifier.size(19.dp), TextSecondary)

@Composable
private fun FieldLabel(text: String) = Text(text, Modifier.padding(bottom = 5.dp).clearAndSetSemantics {}, TextSecondary, style = Detail)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(focusedContainerColor = FieldSurface,
    unfocusedContainerColor = FieldSurface, disabledContainerColor = FieldSurface, errorContainerColor = FieldSurface,
    unfocusedBorderColor = FieldLine)

@Composable
internal fun LabeledField(
    label: String, value: String, change: (String) -> Unit, tag: String, modifier: Modifier = Modifier, field: Modifier = Modifier,
    isError: Boolean = false, keyboard: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default,
) = Column(modifier) {
    FieldLabel(label)
    OutlinedTextField(value, change, field.fillMaxWidth().semantics { contentDescription = label }.testTag(tag), singleLine = true,
        isError = isError, textStyle = Field, keyboardOptions = keyboard, keyboardActions = actions, shape = fieldShape,
        colors = fieldColors())
}
