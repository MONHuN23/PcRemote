package com.pcremote.client.ui.touchpad

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.unit.sp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.connection.SpinningLoader
import com.pcremote.client.ui.connection.UpdateBadgeDot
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
    isControlsOpen: Boolean,
    onToggleControls: () -> Unit,
    isMediaOpen: Boolean,
    onToggleMedia: () -> Unit,
    displays: DisplayUiState,
    isDisplaysOpen: Boolean,
    onToggleDisplays: () -> Unit,
    status: String = connectionState.status,
    powerStage: PowerStage?,
    isPowerOpen: Boolean,
    onTogglePower: () -> Unit,
    hasUpdate: Boolean = false,
) {
    val connected = connectionState is ConnectionState.Connected && powerStage == null
    Row(Modifier.height(height).fillMaxWidth().padding(start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PcStatus(connectionState, status, powerStage, currentHost, onOpenConnectionSheet, Modifier.weight(1f))
        // Also with one screen: after "Disconnect from desktop" this is the way back.
        if (connected && (displays.hasList || displays.locked != null)) {
            DisplaysButton(displays, isDisplaysOpen, onToggleDisplays)
        }
        HeaderButton("Media", Glyphs.Media, isMediaOpen, Modifier.testTag("btn_media"), onClick = onToggleMedia)
        HeaderButton("Controls", Glyphs.Controls, isControlsOpen, Modifier.testTag("btn_controls"), badge = hasUpdate, onClick = onToggleControls)
        if (connected && connectionState.power.isNotEmpty()) {
            HeaderButton("Power", Glyphs.Power, isPowerOpen, Modifier.testTag("btn_power"), onClick = onTogglePower)
        }
    }
}

/** Opens and closes a panel. Icons only, so that the PC's name fits. */
@Composable
private fun HeaderButton(name: String, icon: ImageVector, open: Boolean, modifier: Modifier, badge: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).background(if (open) Selected else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name; selected = open },
        Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp), if (open) OnSelectedBlue else TextPrimary)
        if (badge) {
            UpdateBadgeDot(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 10.dp, end = 10.dp)
                    .testTag("controls_update_badge"),
            )
        }
    }
}

@Composable
private fun PcStatus(
    state: ConnectionState, routeStatus: String, power: PowerStage?, host: String?, onClick: () -> Unit, modifier: Modifier,
) {
    val measure = widths(Detail)
    val status = power?.status ?: routeStatus
    val statusColor = when {
        power == null -> null
        power.isOffline && !state.isTrying -> TextSecondary
        else -> StatusConnectingColor
    }
    BoxWithConstraints(modifier.fillMaxHeight().testTag("connection_status_badge")
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = listOfNotNull(status, host).joinToString(", ") }
        .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        val nameSize = if (maxWidth < 130.dp) 14.sp else 16.sp
        val showHost = host != null && LocalDensity.current.fontScale <= 1.3f
        if (showHost || measure(status) + 12.dp <= maxWidth) Column {
            if (showHost) Text(host.orEmpty(), style = Action.copy(fontSize = nameSize,
                lineHeight = Control.lineHeight, fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            ConnectionStatus(state, status, singleLine = true, color = statusColor)
        } else if (state.isTrying) {
            SpinningLoader(TextPrimary, size = 20.dp)
        } else Icon(if (power != null) Glyphs.Power else when (state) {
            is ConnectionState.Connected -> Icons.Default.CheckCircle
            is ConnectionState.PinRequired -> Icons.Default.Lock
            is ConnectionState.NoPinConfirmation -> Icons.Default.LockOpen
            ConnectionState.ReplacedElsewhere, ConnectionState.TwoPhones -> Icons.Default.DevicesOther
            ConnectionState.Disconnected, ConnectionState.Unreachable, is ConnectionState.PowerOffline,
            is ConnectionState.RouteFailed -> Icons.Default.LinkOff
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
                    count > 0 -> if (count == 1) "1 display" else "$count displays"
                    else -> "Displays"
                }
            }.padding(horizontal = if (lock != null) 6.dp else 9.dp),
        Arrangement.spacedBy(if (lock != null) 4.dp else 7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Icon(if (lock != null) Icons.Default.Lock else Glyphs.Displays, null,
            Modifier.size(if (lock != null) 20.dp else 24.dp), ink)
        if (name != null) Text(name, Modifier.testTag("displays_chip_label"), ink, style = Compact, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        else if (lock == null && count > 0) Text("$count", Modifier.testTag("displays_count"), ink, style = Control,
            maxLines = 1, softWrap = false)
    }
}
