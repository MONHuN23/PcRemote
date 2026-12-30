package com.pcremote.client.ui.power

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private const val WAKE = "Wake it with its keyboard, mouse or power button."

/** What the pad shows while the PC can't be controlled because of a power command. */
enum class PowerStage(internal val status: String, internal val title: String, internal val text: String) {
    LOCKED("Locked", "The PC is locked", "Sign in at the PC to use the remote again."),
    GOING_TO_SLEEP("Going to sleep", "The PC is going to sleep", WAKE),
    ASLEEP("Asleep", "The PC is asleep", WAKE),
    RESTARTING("Restarting", "The PC is restarting", "PcRemote connects again after you sign in to Windows."),
    SHUTTING_DOWN("Shutting down", "The PC is shutting down", "If it doesn’t turn off, an app may be waiting for you at the PC."),
    OFF("Off", "The PC is off", "Turn it on with its own power button. PcRemote connects again after you sign in."),
    ;

    /** The connection ended: the PC did what it was asked to. A locked PC only lost the network. */
    internal fun afterConnectionLost(): PowerStage? = when (this) {
        LOCKED -> null
        GOING_TO_SLEEP -> ASLEEP
        SHUTTING_DOWN -> OFF
        else -> this
    }
}

private class PowerItem(val action: PowerAction, val label: String, val detail: String, val icon: ImageVector)

private val QUICK = listOf(
    PowerItem(PowerAction.LOCK, "Lock", "Unlock it at the PC", Glyphs.Lock),
    PowerItem(PowerAction.SLEEP, "Sleep", "Wake it at the PC", Glyphs.Sleep),
)
private val ASK_FIRST = listOf(
    PowerItem(PowerAction.RESTART, "Restart", "Asks first", Glyphs.Restart),
    PowerItem(PowerAction.SHUTDOWN, "Shut down", "Asks first", Glyphs.Power),
)

/** The menu under the Power button at [top]. Anywhere else closes it, and doesn't reach the PC. */
@Composable
internal fun PowerMenu(actions: List<PowerAction>, top: Dp, onPick: (PowerAction) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().padding(top = top)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .48f))
            .pointerInput(Unit) { detectTapGestures { onClose() } }
            .semantics { contentDescription = "Close power menu"; onClick { onClose(); true } }
            .testTag("power_scrim"))
        val shape = RoundedCornerShape(20.dp)
        Column(
            Modifier.align(Alignment.TopEnd).padding(horizontal = 12.dp, vertical = 8.dp).width(256.dp)
                .clip(shape).background(CardSurface).border(1.dp, CardEdge, shape)
                .verticalScroll(rememberScrollState()).padding(6.dp).testTag("power_menu"),
        ) {
            PowerRows(actions, onPick)
        }
    }
}

/** The offered actions, the two that ask first under a line. Also the Power page of Controls. */
@Composable
internal fun PowerRows(actions: List<PowerAction>, onPick: (PowerAction) -> Unit) {
    val quick = QUICK.filter { it.action in actions }
    val askFirst = ASK_FIRST.filter { it.action in actions }
    Column {
        quick.forEach { MenuRow(it, onPick) }
        if (quick.isNotEmpty() && askFirst.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(CardEdge))
        }
        askFirst.forEach { MenuRow(it, onPick) }
    }
}

@Composable
private fun MenuRow(item: PowerItem, onPick: (PowerAction) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .background(if (pressed) Selected else Color.Transparent, shape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, shape) else Modifier)
            .clickable(source, indication = null, role = Role.Button) { onPick(item.action) }
            .testTag("power_${item.action.name.lowercase()}")
            .padding(horizontal = 14.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(item.icon, null, Modifier.size(22.dp), TextPrimary)
        Column {
            Text(item.label, style = Action.copy(fontWeight = FontWeight.Medium))
            Text(item.detail, color = TextSecondary, style = Detail)
        }
    }
}

/** Restart and Shut down ask first: they can't be undone from the phone. */
@Composable
internal fun PowerDialog(action: PowerAction, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val restart = action == PowerAction.RESTART
    val yes = if (restart) "Restart" else "Shut down"
    val shape = RoundedCornerShape(20.dp)
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 340.dp).background(CardSurface, shape)
            .border(1.dp, CardEdge, shape).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 20.dp)
            .testTag("power_dialog")) {
            val strong = Action.copy(fontWeight = FontWeight.SemiBold)
            val stack = widths(strong)(yes) + 24.dp > (maxWidth - 8.dp) / 2
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text("$yes the PC?", Modifier.semantics { heading() }, style = Headline)
                Text(if (restart) "Unsaved work may be lost. You sign in at the PC afterwards."
                    else "Unsaved work may be lost. You can’t turn it back on from the phone.",
                    color = TextSecondary, style = Body)
                val buttons: @Composable (Modifier) -> Unit = { place ->
                    val button = place.heightIn(min = 52.dp)
                    val round = RoundedCornerShape(18.dp)
                    ActionTile("Cancel", button.testTag("power_cancel"), shape = round,
                        style = Action.copy(fontWeight = FontWeight.Medium), click = onCancel)
                    ActionTile(yes, button.testTag("power_confirm"), fill = StatusErrorColor, ink = OnDanger,
                        shape = round, style = strong, click = onConfirm)
                }
                Spacer(Modifier.height(4.dp))
                if (stack) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
            }
        }
    }
}

/** Covers the pad, so touches don't reach a PC that can't use them. */
@Composable
internal fun PowerNotice(stage: PowerStage, onReconnect: () -> Unit) {
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .testTag("power_notice"), Alignment.Center) {
        Column(
            Modifier.widthIn(max = 322.dp).verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
        ) {
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Text(stage.title, style = Headline, textAlign = TextAlign.Center)
                Text(stage.text, color = TextSecondary, textAlign = TextAlign.Center,
                    style = Body.copy(lineBreak = LineBreak.Heading))
            }
            ActionTile("Reconnect", Modifier.padding(top = 12.dp).testTag("power_reconnect"), fill = ControlSurface,
                shape = RoundedCornerShape(24.dp), padding = 22.dp,
                style = Action.copy(fontWeight = FontWeight.Medium), click = onReconnect)
        }
    }
}
