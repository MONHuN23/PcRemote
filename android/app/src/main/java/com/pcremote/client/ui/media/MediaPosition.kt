package com.pcremote.client.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.LineSlider
import com.pcremote.client.ui.mediaPositionNow
import com.pcremote.client.ui.monotonicMs
import com.pcremote.client.ui.theme.*
import java.util.Locale
import kotlinx.coroutines.delay

/** "1:05" / "1:02:03" for a position in seconds. */
fun formatMediaTime(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** The timeline: drag to a place, and the video continues there when the finger lifts. */
@Composable
internal fun MediaPosition(target: MediaSessionInfo, receivedAtMs: Long, liveClock: Boolean, seekTo: (Double) -> Unit) {
    // Owns the clock, so only this part is redrawn twice a second.
    var nowMs by remember { mutableLongStateOf(if (liveClock) monotonicMs() else receivedAtMs) }
    LaunchedEffect(liveClock, target.isPlaying, receivedAtMs) {
        nowMs = if (liveClock) monotonicMs() else receivedAtMs
        while (liveClock && target.isPlaying) {
            delay(500)
            nowMs = monotonicMs()
        }
    }
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = target.duration?.takeIf { it > 0 } ?: return
    val position = mediaPositionNow(target, receivedAtMs, nowMs) ?: return
    val shown = dragged?.toDouble() ?: position
    Column(Modifier.padding(top = 4.dp)) {
        val fraction = (shown / duration).toFloat().coerceIn(0f, 1f)
        if (target.canSeek) {
            val ink = if (target.isPlaying) AccentBlue else TextSecondary
            Box(Modifier.padding(horizontal = 6.dp)) {
                LineSlider("Position", shown.toFloat().coerceIn(0f, duration.toFloat()), 0f..duration.toFloat(),
                    { dragged = it }, { dragged?.let { seekTo(it.toDouble()) }; dragged = null },
                    Modifier.fillMaxWidth().testTag("media_progress"), ink = ink,
                    says = "${formatMediaTime(shown)} of ${formatMediaTime(duration)}")
            }
        } else Box(Modifier.padding(vertical = 21.dp).fillMaxWidth().height(6.dp)
            .progressSemantics(fraction).testTag("media_progress").background(CardEdge, CircleShape)) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(TextSecondary, CircleShape))
        }
        Row(Modifier.fillMaxWidth().offset(y = (-6).dp), Arrangement.SpaceBetween) {
            Text(formatMediaTime(shown), Modifier.testTag("media_position"),
                if (dragged == null) TextSecondary else TextPrimary, style = Detail)
            Text(formatMediaTime(duration), color = TextSecondary, style = Detail)
        }
    }
}
