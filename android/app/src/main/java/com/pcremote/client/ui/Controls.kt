package com.pcremote.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.PowerTransition
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

@Composable
internal fun widths(style: TextStyle = Action): (String) -> Dp {
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(measure, density, style) {
        val known = HashMap<String, Dp>()
        val width: (String) -> Dp = { text ->
            known.getOrPut(text) { with(density) { measure.measure(text, style, maxLines = 1).size.width.toDp() } }
        }
        width
    }
}

@Composable
internal fun ActionTile(
    name: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    label: String? = if (icon == null) name else null, enabled: Boolean = true,
    chosen: Boolean? = null, primary: Boolean = false, flat: Boolean = false,
    ink: Color = TextPrimary, padding: Dp = 12.dp, style: TextStyle = Action,
    fill: Color = ControlSurface, outlined: Boolean = false, shape: Shape = buttonShape,
    iconTint: Color? = null, iconSize: Dp = 24.dp,
    click: () -> Unit,
) {
    val usable = canAct(enabled)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val color by animateColorAsState(when {
        primary -> if (pressed) PressBlue else AccentBlue
        chosen == true || pressed -> Selected
        flat -> Color.Transparent
        else -> fill
    }, tween(100))
    val foreground = when {
        primary -> OnAccent
        chosen == true -> OnSelectedBlue
        else -> ink
    }
    Row(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).alpha(if (usable) 1f else DISABLED_ALPHA)
        .background(color, shape)
        .then(if (outlined) Modifier.border(1.dp, OutlineEdge, shape) else Modifier)
        .then(if (focused) Modifier.border(2.dp, if (primary) OnAccent else AccentBlue, shape) else Modifier)
        .semantics {
            if (name != label) contentDescription = name
            if (chosen != null) selected = chosen
        }.clickable(source, indication = null, enabled = usable, role = Role.Button, onClick = click)
        .padding(horizontal = if (label == null) 0.dp else padding),
        Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(iconSize),
            iconTint ?: foreground)
        if (label != null) Text(label, color = foreground, style = if (primary) style.copy(fontWeight = FontWeight.SemiBold) else style,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun Close(tag: String, onClose: () -> Unit) =
    ActionTile("Close", Modifier.testTag(tag), Glyphs.Close, flat = true, click = onClose)

@Composable
internal fun ChoiceMenu(open: Boolean, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val width = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - 32.dp
    DropdownMenu(open && !LocalBlocked.current, dismiss, Modifier.width(minOf(width, 320.dp)),
        shape = RoundedCornerShape(17.dp), containerColor = CardSurface, border = BorderStroke(1.dp, CardEdge), tonalElevation = 0.dp,
        content = content)
}

@Composable
internal fun ChoiceRow(name: String, checked: Boolean, modifier: Modifier = Modifier, click: () -> Unit) {
    DropdownMenuItem({ Text(name, color = if (checked) OnSelectedBlue else TextPrimary, style = Body) }, click, modifier.semantics { selected = checked },
        trailingIcon = { if (checked) Icon(Glyphs.Check, null, Modifier.size(19.dp), OnSelectedBlue) })
}

internal val ConnectionState.status get() = when (this) {
    is ConnectionState.Connected -> "Connected"
    is ConnectionState.Connecting -> "Connecting · $attempt/$maxAttempts"
    is ConnectionState.Authenticating -> "Authenticating · $attempt/$maxAttempts"
    is ConnectionState.Reconnecting -> "Reconnecting · $attempt/$maxAttempts"
    ConnectionState.RestartWaiting -> "PC restarting"
    is ConnectionState.PowerOffline -> when (transition) {
        PowerTransition.SHUTDOWN -> "PC powered off"
        PowerTransition.SLEEP -> "PC sleeping"
        PowerTransition.HIBERNATE -> "PC hibernating"
        PowerTransition.RESTART -> "PC restarting"
    }
    ConnectionState.Unreachable -> "PC unavailable"
    is ConnectionState.PinRequired -> "PIN required"
    is ConnectionState.NoPinConfirmation -> "PIN is off"
    ConnectionState.ReplacedElsewhere -> "Connected elsewhere"
    ConnectionState.TwoPhones -> "Two phones connected"
    is ConnectionState.RouteFailed -> problem.title
    ConnectionState.Disconnected -> "Disconnected"
}

/** With the route, unless it is the home network. */
internal val UiState.status get() = when {
    power.stage != null && !connectionState.isTrying -> power.stage.status
    connectionState is ConnectionState.Connected || connectionState is ConnectionState.Authenticating ||
        connectionState is ConnectionState.Reconnecting || connectionState is ConnectionState.Connecting ||
        connectionState == ConnectionState.RestartWaiting ->
        connectionState.status + if (onRemote) " · Tailscale" else ""
    else -> connectionState.status
}

internal val UiState.hostname get() = when (val c = connectionState) {
    is ConnectionState.Connected -> c.hostname
    is ConnectionState.Authenticating -> c.hostname
    is ConnectionState.PinRequired -> c.hostname
    is ConnectionState.NoPinConfirmation -> c.hostname
    else -> null
} ?: saved.find { it.isAt(currentHost, currentPort) }?.hostname ?: power.hostname ?: currentHost

@Composable
internal fun ConnectionStatus(state: ConnectionState, label: String = state.status, singleLine: Boolean = false,
    color: Color? = null) {
    val ink = color ?: when (state) {
        is ConnectionState.Connected -> StatusConnectedColor
        ConnectionState.ReplacedElsewhere, ConnectionState.TwoPhones, is ConnectionState.RouteFailed -> StatusErrorColor
        ConnectionState.Disconnected, ConnectionState.Unreachable, is ConnectionState.PowerOffline -> TextSecondary
        else -> StatusConnectingColor
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(ink, androidx.compose.foundation.shape.CircleShape))
        Text(label, Modifier.padding(start = 4.dp), color = ink, style = Detail,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
