package com.pcremote.client.ui.connection

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** Smoothly rotating loader icon: rotation runs in the graphics layer with zero per-frame recompositions. */
@Composable
internal fun SpinningLoader(tint: Color = TextPrimary, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "connect_spinner")
    val angle = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spinner_angle",
    )
    Icon(
        Glyphs.Loader,
        contentDescription = null,
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = angle.value }
            .testTag("connecting_spinner"),
        tint = tint,
    )
}

/** Continuous indeterminate progress track drawn in the draw phase (zero per-frame recompositions). */
@Composable
internal fun IndeterminateProgressBar(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "connect_progress")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "progress_phase",
    )
    Canvas(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .height(8.dp)
            .clip(CircleShape)
            .background(ControlSurface)
            .border(1.dp, FieldLine, CircleShape)
            .testTag("connecting_progress")
            .clearAndSetSemantics {},
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        fun drawWave(t: Float) {
            val head = FastOutSlowInEasing.transform((t / 0.58f).coerceIn(0f, 1f))
            val tail = FastOutSlowInEasing.transform(((t - 0.16f) / 0.58f).coerceIn(0f, 1f))
            val left = tail * size.width
            val right = head * size.width
            if (right - left > 1f) {
                drawRoundRect(
                    color = StatusNoteBlue,
                    topLeft = Offset(left, 0f),
                    size = Size(right - left, size.height),
                    cornerRadius = radius,
                )
            }
        }
        val p = phase.value
        // Two symmetric waves shifted by 0.5, starting mid-sweep at p = 0 so the track is never empty on frame 0.
        drawWave((p + 0.28f) % 1f)
        drawWave((p + 0.78f) % 1f)
    }
}

/** On the way to a PC by itself: active progress with continuous animation and immediate Cancel. */
@Composable
internal fun AttemptCard(state: ConnectionState, remote: Boolean, onCancel: () -> Unit) {
    if (!state.isTrying) return
    val doing = when (state) {
        ConnectionState.RestartWaiting -> "Waiting for PC"
        is ConnectionState.Reconnecting -> "Reconnecting"
        is ConnectionState.Authenticating -> "Authenticating"
        else -> "Connecting"
    }
    val detail = state.attempt?.let { "Attempt $it of ${state.maxAttempts}" }
        ?: "Reconnecting automatically soon"
    OutlineCard(Modifier.testTag("attempt_card").animateContentSize(tween(150)), gap = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SpinningLoader(TextPrimary)
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(if (remote) "$doing via Tailscale" else doing, style = Body)
                Text(detail, color = TextSecondary, style = Detail)
            }
        }
        IndeterminateProgressBar()
        OutlineButton("Cancel", Modifier.fillMaxWidth().testTag("btn_cancel_connect"), click = onCancel)
    }
}

private enum class NoticeKind {
    TRYING, UNREACHABLE, REPLACED, TWO_PHONES, NO_HOST, DISCONNECTED
}

/** What the pad says while no PC is connected, in the states that have a [hasNotice]. */
@Composable
internal fun ConnectionNotice(
    uiState: UiState, onReconnect: () -> Unit, onCancel: () -> Unit, onSwitch: () -> Unit,
    onConnect: (String, Int) -> Unit,
) {
    val state = uiState.connectionState
    val kind = when {
        state.isTrying -> NoticeKind.TRYING
        state == ConnectionState.Unreachable -> NoticeKind.UNREACHABLE
        state == ConnectionState.ReplacedElsewhere -> NoticeKind.REPLACED
        state == ConnectionState.TwoPhones -> NoticeKind.TWO_PHONES
        uiState.currentHost == null -> NoticeKind.NO_HOST
        else -> NoticeKind.DISCONNECTED
    }
    PadCover("connection_notice") {
        // Keyed on NoticeKind (not on attempt number) so AttemptCard stays mounted across attempts without resetting animation.
        AnimatedContent(
            targetState = kind,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
            label = "connection_notice_transition",
        ) { shown ->
            Column(
                Modifier.fillMaxWidth(),
                Arrangement.spacedBy(8.dp),
                Alignment.CenterHorizontally,
            ) {
                when (shown) {
                    NoticeKind.TRYING -> AttemptCard(state, uiState.onRemote, onCancel)

                    NoticeKind.UNREACHABLE -> {
                        NoticeTitle(state.status, RemoteViewModel.UNREACHABLE)
                        uiState.movedHost?.let { pc ->
                            Text("Found ${pc.hostname} at a new address: ${pc.host}:${pc.port}", Modifier.testTag("pad_moved_host")
                                .semantics { liveRegion = LiveRegionMode.Polite }, StatusNoteBlue, textAlign = TextAlign.Center, style = Detail)
                            ActionTile("Connect to new address", Modifier.fillMaxWidth().testTag("pad_connect_moved"),
                                primary = true) { onConnect(pc.host, pc.port) }
                        }
                        NoticeButton("Retry", "pad_retry", onReconnect)
                        NoticeButton("Switch PC", "pad_switch", onSwitch)
                    }

                    NoticeKind.REPLACED -> {
                        NoticeTitle("Not connected", TAKEN_OVER)
                        NoticeButton("Reconnect", "pad_retry", onReconnect)
                    }

                    NoticeKind.TWO_PHONES -> {
                        NoticeTitle(state.status, TWO_PHONES)
                        NoticeButton("Reconnect", "pad_retry", onReconnect)
                        NoticeButton("Switch PC", "pad_switch", onSwitch)
                    }

                    NoticeKind.NO_HOST -> {
                        NoticeTitle("Not connected", "Open Connect to PC to choose one.")
                        NoticeButton("Connect to PC", "pad_switch", onSwitch)
                    }

                    NoticeKind.DISCONNECTED -> {
                        NoticeTitle("Not connected", "Open Connect to PC to choose another one.")
                        NoticeButton("Reconnect", "pad_retry", onReconnect)
                        NoticeButton("Switch PC", "pad_switch", onSwitch)
                    }
                }
            }
        }
    }
}

/** The states that [ConnectionNotice] explains. The others open the sheet or say it in a word. */
internal val ConnectionState.hasNotice get() = isTrying || this == ConnectionState.Unreachable ||
    this == ConnectionState.Disconnected || this == ConnectionState.ReplacedElsewhere ||
    this == ConnectionState.TwoPhones || this is ConnectionState.PowerOffline

internal const val TAKEN_OVER = "Another phone took control. Reconnect to take control."
internal const val TWO_PHONES = "Two other phones share this PC now. Disconnect one of them, then reconnect."

/** Still connected, and it goes away by itself. [brief]: an open panel leaves the pad room for a line, [atTop] or all of it. */
@Composable
internal fun BusyNotice(brief: Boolean, atTop: Boolean) =
    if (brief) Box(Modifier.covering("busy_notice").padding(horizontal = 16.dp, vertical = if (atTop) 16.dp else 4.dp),
        if (atTop) Alignment.TopCenter else Alignment.Center) {
        // On a small phone with large text the pad is hardly higher than this.
        BasicText(OTHER_PHONE, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            Section.copy(color = TextSecondary, textAlign = TextAlign.Center, lineHeight = TextUnit.Unspecified),
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = Section.fontSize))
    } else PadNotice(OTHER_PHONE, "You can use the PC again after a short pause.", "busy_notice") {}

@Composable
private fun NoticeTitle(title: String, text: String) =
    Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(title, style = Headline, textAlign = TextAlign.Center)
        Text(text, color = TextSecondary, textAlign = TextAlign.Center, style = Detail.copy(lineBreak = LineBreak.Heading))
    }

/** A few centered words over the pad, with the buttons under them. */
@Composable
internal fun PadNotice(title: String, text: String, tag: String, buttons: @Composable ColumnScope.() -> Unit) = PadCover(tag) {
    NoticeTitle(title, text)
    buttons()
}

@Composable
internal fun NoticeButton(label: String, tag: String, click: () -> Unit) =
    ActionTile(label, Modifier.fillMaxWidth().testTag(tag), click = click)

/** Covers the pad, so touches don't reach a PC that can't use them. */
private fun Modifier.covering(tag: String) =
    fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }.testTag(tag)

@Composable
private fun PadCover(tag: String, content: @Composable ColumnScope.() -> Unit) =
    Box(Modifier.covering(tag), Alignment.Center) {
        Column(Modifier.widthIn(max = 324.dp).verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally, content)
    }
