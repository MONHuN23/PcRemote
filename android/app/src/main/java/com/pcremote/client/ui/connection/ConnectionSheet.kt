package com.pcremote.client.ui.connection

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.DiscoveredHost
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.ProtocolConstants
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.theme.StatusConnectedColor
import com.pcremote.client.ui.theme.StatusConnectingColor
import com.pcremote.client.ui.theme.StatusDisconnectedColor
import com.pcremote.client.ui.theme.StatusErrorColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionSheet(
    uiState: UiState,
    onRescan: () -> Unit,
    onConnectToHost: (host: String, port: Int, pin: String?) -> Unit,
    onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        ConnectionSheetContent(
            uiState = uiState,
            onRescan = onRescan,
            onConnectToHost = onConnectToHost,
            onSubmitPin = onSubmitPin,
            onDisconnect = onDisconnect,
        )
    }
}

@Composable
fun ConnectionSheetContent(
    uiState: UiState,
    onRescan: () -> Unit,
    onConnectToHost: (host: String, port: Int, pin: String?) -> Unit,
    onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var manualHost by remember(uiState.currentHost) { mutableStateOf(uiState.currentHost ?: "") }
    var manualPort by remember(uiState.currentPort) { mutableStateOf(uiState.currentPort.toString()) }
    var pinInput by remember { mutableStateOf("") }
    var pendingAuthHost by remember { mutableStateOf<DiscoveredHost?>(null) }

    LaunchedEffect(uiState.connectionState) {
        if (uiState.connectionState is ConnectionState.Connected) {
            pendingAuthHost = null
            pinInput = ""
        }
    }

    val showPinPrompt = uiState.connectionState is ConnectionState.PinRequired || pendingAuthHost != null
    val pinTargetHostname = (uiState.connectionState as? ConnectionState.PinRequired)?.hostname
        ?: pendingAuthHost?.hostname
        ?: uiState.currentHost
    val pinErrorMessage = (uiState.connectionState as? ConnectionState.PinRequired)?.errorMessage
        ?: if (showPinPrompt) uiState.errorMessage else null

    fun submitPinAction() {
        val clean = pinInput.filter(Char::isDigit).take(4)
        if (clean.length != 4) return
        val targetPending = pendingAuthHost
        if (uiState.connectionState is ConnectionState.PinRequired || targetPending == null) {
            onSubmitPin(clean)
        } else {
            pendingAuthHost = null
            onConnectToHost(targetPending.host, targetPending.port, clean)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
            .testTag("connection_sheet"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header + Status pill + Rescan
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Connect to PC",
                    style = MaterialTheme.typography.titleLarge,
                )
                StatusPill(connectionState = uiState.connectionState)
            }

            OutlinedButton(
                onClick = onRescan,
                enabled = !uiState.isScanning,
                modifier = Modifier.testTag("btn_rescan"),
            ) {
                if (uiState.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Scanning")
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Rescan")
                }
            }
        }

        // Conditional 4-digit PIN section
        if (showPinPrompt) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pin_prompt_section"),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (!pinTargetHostname.isNullOrBlank()) {
                            "PIN Required for $pinTargetHostname"
                        } else {
                            "PIN Required"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { raw ->
                            pinInput = raw.filter(Char::isDigit).take(4)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pin_input"),
                        label = { Text("4-digit PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submitPinAction() },
                        ),
                    )
                    if (!pinErrorMessage.isNullOrBlank()) {
                        Text(
                            text = pinErrorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("pin_error_text"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            onClick = { submitPinAction() },
                            enabled = pinInput.length == 4,
                            modifier = Modifier.testTag("btn_submit_pin"),
                        ) {
                            Text("Verify PIN")
                        }
                    }
                }
            }
        } else if (!uiState.errorMessage.isNullOrBlank()) {
            Text(
                text = uiState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("connection_error_text"),
            )
        }

        // Discovered PCs
        Text(
            text = "Discovered PCs",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (uiState.discoveredHosts.isEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("discovered_empty_state"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            ) {
                Text(
                    text = if (uiState.isScanning) {
                        "Searching your Wi-Fi network..."
                    } else {
                        "No PCs found on LAN. Tap Rescan or enter host IP below."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("discovered_hosts_list"),
            ) {
                for (host in uiState.discoveredHosts) {
                    DiscoveredHostRow(
                        host = host,
                        onClick = {
                            if (host.authRequired) {
                                pendingAuthHost = host
                                onConnectToHost(host.host, host.port, null)
                            } else {
                                pendingAuthHost = null
                                onConnectToHost(host.host, host.port, null)
                            }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Manual IP + Port fallback
        Text(
            text = "Manual Connection",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = manualHost,
                onValueChange = { manualHost = it },
                modifier = Modifier
                    .weight(1f)
                    .testTag("manual_host_input"),
                label = { Text("Host / IP") },
                placeholder = { Text("192.168.1.100") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
            )
            OutlinedTextField(
                value = manualPort,
                onValueChange = { raw ->
                    manualPort = raw.filter(Char::isDigit).take(5)
                },
                modifier = Modifier
                    .width(104.dp)
                    .testTag("manual_port_input"),
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uiState.connectionState is ConnectionState.Connected) {
                TextButton(
                    onClick = onDisconnect,
                    modifier = Modifier.testTag("btn_disconnect"),
                ) {
                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Button(
                onClick = {
                    val port = manualPort.toIntOrNull()
                        ?.takeIf { it in 1..65535 }
                        ?: ProtocolConstants.DEFAULT_WS_PORT
                    pendingAuthHost = null
                    onConnectToHost(manualHost.trim(), port, null)
                },
                enabled = manualHost.isNotBlank(),
                modifier = Modifier.testTag("btn_manual_connect"),
            ) {
                Text("Connect")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun DiscoveredHostRow(
    host: DiscoveredHost,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("discovered_host_${host.host}_${host.port}"),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Default.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = host.hostname,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${host.host}:${host.port}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Icon(
                imageVector = if (host.authRequired) Icons.Default.Lock else Icons.Default.LockOpen,
                contentDescription = if (host.authRequired) "PIN required" else "No PIN required",
                tint = if (host.authRequired) {
                    StatusConnectingColor
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun StatusPill(connectionState: ConnectionState) {
    val (color, label) = when (connectionState) {
        is ConnectionState.Connected -> StatusConnectedColor to "Connected"
        is ConnectionState.Connecting -> StatusConnectingColor to "Connecting..."
        is ConnectionState.Authenticating -> StatusConnectingColor to "Authenticating..."
        is ConnectionState.Reconnecting -> StatusConnectingColor to "Reconnecting..."
        is ConnectionState.PinRequired -> StatusConnectingColor to "PIN Required"
        is ConnectionState.ReplacedElsewhere -> StatusErrorColor to "Replaced Elsewhere"
        is ConnectionState.Disconnected -> StatusDisconnectedColor to "Disconnected"
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.testTag("connection_sheet_status_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
