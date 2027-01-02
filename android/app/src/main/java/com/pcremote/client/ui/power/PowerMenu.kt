package com.pcremote.client.ui.power

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.PowerAction
import com.pcremote.client.ui.*
import com.pcremote.client.ui.connection.IndeterminateProgressBar
import com.pcremote.client.ui.connection.NoticeButton
import com.pcremote.client.ui.connection.PadNotice
import com.pcremote.client.ui.connection.SpinningLoader
import com.pcremote.client.ui.theme.*

private const val WAKE = "Wake it with its keyboard, mouse or power button."

/** What the pad shows while the PC can't be controlled because of a known power state. */
enum class PowerStage(internal val status: String, internal val title: String, internal val text: String) {
    LOCKED("Locked", "The PC is locked", "Sign in at the PC to use the remote again."),
    GOING_TO_SLEEP("Going to sleep", "The PC is going to sleep", WAKE),
    ASLEEP("PC sleeping", "PC sleeping", WAKE),
    HIBERNATING("PC hibernating", "PC hibernating", "Turn it on with its power button."),
    RESTARTING("PC restarting", "PC restarting", "Sign in to Windows, then reconnect."),
    SHUTTING_DOWN("Shutting down", "The PC is shutting down", "If it doesn’t turn off, an app may be waiting for you at the PC."),
    OFF("PC powered off", "PC powered off", "Turn it on with its own power button and sign in, then reconnect."),
    ;

    /** Calm offline states where the PC is known to be off or asleep (no active reconnection). */
    internal val isOffline: Boolean get() = this == OFF || this == ASLEEP || this == HIBERNATING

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
internal fun PowerMenu(
    actions: List<PowerAction>, top: Dp, onPick: (PowerAction) -> Unit, onClose: () -> Unit,
    /** The way to the sleep timer, where the PC has one. */
    timer: (@Composable () -> Unit)? = null,
) {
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
            if (timer != null) {
                Rule()
                timer()
            }
        }
    }
}

/** The offered actions, the two that ask first under a line. Also the Power page of Controls. */
@Composable
internal fun PowerRows(actions: List<PowerAction>, onPick: (PowerAction) -> Unit, gap: Dp = 0.dp) {
    val quick = QUICK.filter { it.action in actions }
    val askFirst = ASK_FIRST.filter { it.action in actions }
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        quick.forEach { ActionRow(it, onPick) }
        if (quick.isNotEmpty() && askFirst.isNotEmpty()) Rule()
        askFirst.forEach { ActionRow(it, onPick) }
    }
}

@Composable
private fun ActionRow(item: PowerItem, onPick: (PowerAction) -> Unit) = Entry(item.label, item.detail, item.icon,
    "power_${item.action.name.lowercase()}", flat = true, end = null) { onPick(item.action) }

/** Restart and Shut down ask first: they can't be undone from the phone. */
@Composable
internal fun PowerDialog(action: PowerAction, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val restart = action == PowerAction.RESTART
    val yes = if (restart) "Restart" else "Shut down"
    ConfirmDialog("$yes the PC?", if (restart) "Unsaved work may be lost. You sign in at the PC afterwards."
        else "Unsaved work may be lost. You can’t turn it back on from the phone.", yes, "power",
        onCancel = onCancel, onConfirm = onConfirm)
}

private enum class PowerNoticeAction { ATTEMPTS, LOCKED_LIVE, TRANSITION_LIVE, RECONNECT }

/** [attempts] takes the button's place while the phone waits or tries to reconnect automatically. */
@Composable
internal fun PowerNotice(
    stage: PowerStage,
    attempts: (@Composable () -> Unit)?,
    onReconnect: () -> Unit,
    connected: Boolean = false,
    onSwitchPc: () -> Unit = {},
) = PadNotice(stage.title, stage.text, "power_notice") {
    val actionKind = when {
        attempts != null -> PowerNoticeAction.ATTEMPTS
        connected && stage == PowerStage.LOCKED -> PowerNoticeAction.LOCKED_LIVE
        connected && (stage == PowerStage.GOING_TO_SLEEP || stage == PowerStage.SHUTTING_DOWN) ->
            PowerNoticeAction.TRANSITION_LIVE
        else -> PowerNoticeAction.RECONNECT
    }
    AnimatedContent(
        targetState = actionKind,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
        label = "power_notice_action",
    ) { kind ->
        when (kind) {
            PowerNoticeAction.ATTEMPTS -> attempts?.invoke()
            PowerNoticeAction.LOCKED_LIVE -> Column(
                Modifier.fillMaxWidth(),
                Arrangement.spacedBy(8.dp),
                Alignment.CenterHorizontally,
            ) {
                OutlineCard(Modifier.testTag("power_locked_status"), gap = 4.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).background(StatusConnectedColor, CircleShape))
                        Text(
                            "Connected · Waiting for Windows sign-in",
                            color = StatusConnectedColor,
                            style = CardTitle,
                        )
                    }
                    Text(
                        "Unlocking the PC clears this automatically.",
                        Modifier.fillMaxWidth(),
                        color = TextSecondary,
                        style = Detail,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                LinkButton("Switch PC", Modifier.testTag("power_switch_pc"), click = onSwitchPc)
            }
            PowerNoticeAction.TRANSITION_LIVE -> OutlineCard(Modifier.testTag("power_transition_status"), gap = 8.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpinningLoader(TextPrimary, size = 20.dp)
                    Text(
                        if (stage == PowerStage.GOING_TO_SLEEP) "Waiting for sleep…" else "Waiting for shutdown…",
                        style = Body,
                    )
                }
                IndeterminateProgressBar()
            }
            PowerNoticeAction.RECONNECT -> NoticeButton("Reconnect", "power_reconnect", onReconnect)
        }
    }
}
