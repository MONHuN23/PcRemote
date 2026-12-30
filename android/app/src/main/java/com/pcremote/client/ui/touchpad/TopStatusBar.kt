package com.pcremote.client.ui.touchpad

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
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
    status: String = connectionState.status,
) {
    val connected = connectionState is ConnectionState.Connected
    Row(Modifier.height(height).fillMaxWidth().padding(start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PcStatus(connectionState, status, currentHost, onOpenConnectionSheet, Modifier.weight(1f))
        // Also with one screen: after "Disconnect from desktop" this is the way back.
        if (connected && (displays.hasList || displays.locked != null)) {
            DisplaysButton(displays, isDisplaysOpen, onToggleDisplays)
        }
        val ink = if (isMediaOpen) OnSelectedBlue else TextPrimary
        Row(
            Modifier.height(48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                .clickable(role = Role.Button, onClick = onToggleMedia).testTag("btn_media")
                .semantics { selected = isMediaOpen }.padding(vertical = 2.dp)
                .background(if (isMediaOpen) Selected else Color.Transparent, RoundedCornerShape(22.dp))
                .padding(horizontal = 12.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            Icon(Glyphs.Media, null, Modifier.size(22.dp), ink)
            Text("Media", color = ink, style = Control, maxLines = 1, softWrap = false)
        }
        ActionTile("Settings", Modifier.testTag("btn_settings"), Icons.Outlined.Settings,
            flat = true, click = onOpenSettingsSheet)
    }
}

@Composable
private fun PcStatus(state: ConnectionState, status: String, host: String?, onClick: () -> Unit, modifier: Modifier) {
    val measure = widths(Detail)
    BoxWithConstraints(modifier.fillMaxHeight().testTag("connection_status_badge")
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = listOfNotNull(status, host).joinToString(", ") }
        .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        val showHost = host != null && LocalDensity.current.fontScale <= 1.3f
        if (showHost || measure(status) + 12.dp <= maxWidth) Column {
            if (showHost) Text(host.orEmpty(), style = Action.copy(lineHeight = Control.lineHeight, fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            ConnectionStatus(state, status, singleLine = true)
        } else Icon(when (state) {
            is ConnectionState.Connected -> Icons.Default.CheckCircle
            is ConnectionState.PinRequired -> Icons.Default.Lock
            is ConnectionState.NoPinConfirmation -> Icons.Default.LockOpen
            ConnectionState.ReplacedElsewhere -> Icons.Default.DevicesOther
            ConnectionState.Disconnected, is ConnectionState.RouteFailed -> Icons.Default.LinkOff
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
            Modifier.size(if (lock != null) 20.dp else 22.dp), ink)
        if (name != null) Text(name, Modifier.testTag("displays_chip_label"), ink, style = Compact, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        else if (lock == null && count > 0) Text("$count", Modifier.testTag("displays_count"), ink, style = Control,
            maxLines = 1, softWrap = false)
    }
}
