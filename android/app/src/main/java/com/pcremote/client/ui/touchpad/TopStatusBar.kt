package com.pcremote.client.ui.touchpad

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.power.PowerStage
import com.pcremote.client.ui.theme.*

/** 64 dp, or 48 dp where the window is short. */
internal fun topBarHeight(windowHeight: Dp) = if (windowHeight < 480.dp) 48.dp else 64.dp

@Composable
internal fun TopStatusBar(
    height: Dp,
    connectionState: ConnectionState,
    currentHost: String?,
    onOpenConnectionSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
    isMediaOpen: Boolean,
    onToggleMedia: () -> Unit,
    displays: DisplayUiState,
    isDisplaysOpen: Boolean,
    onToggleDisplays: () -> Unit,
    powerStage: PowerStage?,
    isPowerOpen: Boolean,
    onTogglePower: () -> Unit,
) {
    val connected = connectionState is ConnectionState.Connected && powerStage == null
    Row(Modifier.height(height).fillMaxWidth().padding(start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PcStatus(connectionState, powerStage, currentHost, onOpenConnectionSheet, Modifier.weight(1f))
        if (connected && (displays.hasChoice || displays.locked != null)) {
            DisplaysButton(displays, isDisplaysOpen, onToggleDisplays)
        }
        HeaderButton("Media", Glyphs.Media, isMediaOpen, Modifier.testTag("btn_media"), onToggleMedia)
        ActionTile("Settings", Modifier.testTag("btn_settings"), Icons.Outlined.Settings,
            flat = true, click = onOpenSettingsSheet)
        if (connected && connectionState.power.isNotEmpty()) {
            HeaderButton("Power", Glyphs.Power, isPowerOpen, Modifier.testTag("btn_power"), onTogglePower)
        }
    }
}

/** Opens and closes a panel. Icons only, so that the PC's name fits. */
@Composable
private fun HeaderButton(name: String, icon: ImageVector, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).background(if (open) Selected else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name; selected = open },
        Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), if (open) OnSelectedBlue else TextPrimary)
    }
}

@Composable
private fun PcStatus(state: ConnectionState, power: PowerStage?, host: String?, onClick: () -> Unit, modifier: Modifier) {
    val measure = widths(Detail)
    val status = power?.status ?: state.status
    BoxWithConstraints(modifier.fillMaxHeight().testTag("connection_status_badge")
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = listOfNotNull(status, host).joinToString(", ") }
        .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        val showHost = host != null && LocalDensity.current.fontScale <= 1.3f
        if (showHost || measure(status) + 12.dp <= maxWidth) Column {
            if (showHost) Text(host.orEmpty(), style = Action.copy(lineHeight = Control.lineHeight, fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            ConnectionStatus(state, status, singleLine = true, color = if (power != null) StatusConnectingColor else null)
        } else Icon(if (power != null) Glyphs.Power else when (state) {
            is ConnectionState.Connected -> Icons.Default.CheckCircle
            is ConnectionState.PinRequired -> Icons.Default.Lock
            is ConnectionState.NoPinConfirmation -> Icons.Default.LockOpen
            ConnectionState.ReplacedElsewhere -> Icons.Default.DevicesOther
            ConnectionState.Disconnected -> Icons.Default.LinkOff
            else -> Icons.Default.Sync
        }, null, Modifier.size(20.dp), tint = TextPrimary)
    }
}

@Composable
private fun DisplaysButton(displays: DisplayUiState, open: Boolean, onClick: () -> Unit) {
    val lock = displays.lockedDisplay
    val count = displays.displays.size
    // Large text leaves no room for the display's name.
    val name = lock?.label?.takeIf { LocalDensity.current.fontScale <= 1.3f }
    val ink = if (lock != null) AccentBlue else if (open) OnSelectedBlue else TextPrimary
    Row(
        Modifier.height(48.dp).widthIn(min = 48.dp, max = 104.dp).clip(RoundedCornerShape(16.dp))
            .background(if (open) Selected else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick).testTag("btn_displays")
            .semantics {
                selected = open
                contentDescription = when {
                    lock != null -> "Cursor locked to ${lock.label}"
                    count > 0 -> "$count displays"
                    else -> "Displays"
                }
            }.padding(horizontal = if (lock != null) 6.dp else 9.dp),
        Arrangement.spacedBy(if (lock != null) 4.dp else 7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Icon(if (lock != null) Icons.Default.Lock else Glyphs.Displays, null,
            Modifier.size(if (lock != null) 20.dp else 22.dp), ink)
        if (name != null) Text(name, Modifier.testTag("displays_chip_label"), ink, style = Compact, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        else if (lock == null && count > 0) Text("$count", Modifier.testTag("displays_count"), ink, style = Control,
            maxLines = 1, softWrap = false)
    }
}
