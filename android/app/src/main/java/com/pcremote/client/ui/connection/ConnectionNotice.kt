package com.pcremote.client.ui.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.MAX_ATTEMPTS
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** On the way to a PC by itself: which attempt it is, and the way out. In the sheet and on the pad. */
@Composable
internal fun AttemptCard(state: ConnectionState, remote: Boolean, onCancel: () -> Unit) {
    val attempt = state.attempt ?: return
    val doing = when (state) {
        is ConnectionState.Reconnecting -> "Reconnecting"
        is ConnectionState.Authenticating -> "Authenticating"
        else -> "Connecting"
    }
    OutlineCard(Modifier.testTag("attempt_card"), gap = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RowIcon(Glyphs.Loader, TextPrimary)
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(if (remote) "$doing via Tailscale" else doing, style = Body)
                Text("Attempt $attempt of $MAX_ATTEMPTS", color = TextSecondary, style = Detail)
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(8.dp).clip(CircleShape).background(ControlSurface)
            .border(1.dp, FieldLine, CircleShape).clearAndSetSemantics {}) {
            Box(Modifier.fillMaxWidth(attempt / MAX_ATTEMPTS.toFloat()).fillMaxHeight().background(StatusNoteBlue))
        }
        OutlineButton("Cancel", Modifier.fillMaxWidth().testTag("btn_cancel_connect"), click = onCancel)
    }
}

/** What the pad says while no PC is connected, in the states that have a [hasNotice]. */
@Composable
internal fun ConnectionNotice(
    uiState: UiState, onReconnect: () -> Unit, onCancel: () -> Unit, onSwitch: () -> Unit,
    onConnect: (String, Int) -> Unit,
) {
    val state = uiState.connectionState
    when {
        state.attempt != null -> PadCover("connection_notice") { AttemptCard(state, uiState.onRemote, onCancel) }

        state == ConnectionState.Unreachable -> PadNotice(state.status, RemoteViewModel.UNREACHABLE, "connection_notice") {
            uiState.movedHost?.let { pc ->
                Text("Found ${pc.hostname} at a new address: ${pc.host}:${pc.port}", Modifier.testTag("pad_moved_host")
                    .semantics { liveRegion = LiveRegionMode.Polite }, StatusNoteBlue, textAlign = TextAlign.Center, style = Detail)
                ActionTile("Connect to new address", Modifier.fillMaxWidth().testTag("pad_connect_moved"),
                    primary = true) { onConnect(pc.host, pc.port) }
            }
            NoticeButton("Retry", "pad_retry", onReconnect)
            NoticeButton("Switch PC", "pad_switch", onSwitch)
        }

        uiState.currentHost == null -> PadNotice("Not connected", "Open Connect to PC to choose one.", "connection_notice") {
            NoticeButton("Connect to PC", "pad_switch", onSwitch)
        }

        else -> PadNotice("Not connected", "Open Connect to PC to choose another one.", "connection_notice") {
            NoticeButton("Reconnect", "pad_retry", onReconnect)
            NoticeButton("Switch PC", "pad_switch", onSwitch)
        }
    }
}

/** The states that [ConnectionNotice] explains. The others open the sheet or say it in a word. */
internal val ConnectionState.hasNotice get() =
    attempt != null || this == ConnectionState.Unreachable || this == ConnectionState.Disconnected

/** A few centered words over the pad, with the buttons under them. */
@Composable
internal fun PadNotice(title: String, text: String, tag: String, buttons: @Composable ColumnScope.() -> Unit) = PadCover(tag) {
    Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(title, style = Headline, textAlign = TextAlign.Center)
        Text(text, color = TextSecondary, textAlign = TextAlign.Center, style = Detail.copy(lineBreak = LineBreak.Heading))
    }
    buttons()
}

@Composable
internal fun NoticeButton(label: String, tag: String, click: () -> Unit) =
    ActionTile(label, Modifier.fillMaxWidth().testTag(tag), click = click)

/** Covers the pad, so touches don't reach a PC that can't use them. */
@Composable
private fun PadCover(tag: String, content: @Composable ColumnScope.() -> Unit) =
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .testTag(tag), Alignment.Center) {
        Column(Modifier.widthIn(max = 324.dp).verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally, content)
    }
