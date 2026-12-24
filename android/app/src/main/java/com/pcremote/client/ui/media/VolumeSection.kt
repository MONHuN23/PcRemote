package com.pcremote.client.ui.media

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.MediaVolumeTarget
import com.pcremote.client.protocol.MediaAction
import com.pcremote.client.protocol.MediaSessionInfo
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlin.math.roundToInt

/** The PC's volume, or only the volume of the app that plays. */
@Composable
internal fun VolumeSection(
    target: MediaSessionInfo?,
    media: MediaUiState,
    connected: Boolean,
    choice: MediaVolumeTarget,
    onChoice: (MediaVolumeTarget) -> Unit,
    onVolume: (MediaAction) -> Boolean,
    onAppVolume: (String, Int, Boolean?) -> Unit,
) {
    val appOnly = target != null && choice == MediaVolumeTarget.ACTIVE_MEDIA
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val measure = widths(CardTitle)
        val app = "${target?.app} only"
        val inline = measure("Volume") * 1.2f + measure("Whole PC") + measure(app) + 72.dp <= maxWidth
        val heading: @Composable (Modifier) -> Unit = {
            Text("Volume", it.semantics { heading() }, style = Section.copy(fontSize = Body.fontSize))
        }
        val picker: @Composable (Modifier) -> Unit = { modifier ->
            Row(modifier.clip(RoundedCornerShape(14.dp)).background(SegmentSurface).padding(2.dp).selectableGroup()) {
                val each = if (inline) Modifier else Modifier.weight(1f)
                Segment("Whole PC", !appOnly, each.testTag("volume_target_system")) { onChoice(MediaVolumeTarget.SYSTEM) }
                Segment(app, appOnly, each.testTag("volume_target_active_media")) { onChoice(MediaVolumeTarget.ACTIVE_MEDIA) }
            }
        }
        if (target == null) heading(Modifier.padding(vertical = 10.dp))
        else if (inline) Row(verticalAlignment = Alignment.CenterVertically) {
            heading(Modifier.weight(1f))
            picker(Modifier)
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            heading(Modifier)
            picker(Modifier.fillMaxWidth())
        }
    }
    Spacer(Modifier.height(8.dp))
    if (target == null || !appOnly) {
        VolumeButtons("btn_media", media.systemMuted == true, connected, Modifier.fillMaxWidth(), send = onVolume)
        return
    }
    val level = target.appVolume?.takeIf { it in 0..100 }
    if (level == null) Text("${target.app} has no sound on the PC's output now, so its volume can't be set.",
        Modifier.heightIn(min = 52.dp).testTag("app_volume_message"), TextSecondary, style = Detail)
    else key(target.id) { AppVolume(target, level, onAppVolume) }
}

@Composable
private fun RowScope.Segment(label: String, chosen: Boolean, modifier: Modifier, click: () -> Unit) {
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
            .background(if (chosen) Selected else Color.Transparent)
            .selectable(chosen, role = Role.RadioButton) { if (!chosen) click() }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        Alignment.Center,
    ) {
        Text(label, color = if (chosen) OnSelectedBlue else TextSecondary, style = CardTitle, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AppVolume(target: MediaSessionInfo, level: Int, send: (String, Int, Boolean?) -> Unit) {
    val drag = remember { PercentDrag() }
    val muted = target.appMuted == true && drag.pending == null
    val value = drag.pending ?: level
    val shown = if (muted) "Muted" else "$value%"
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        // An older PC can't mute one app.
        if (target.appMuted != null) ActionTile(
            if (muted) "Unmute ${target.app}" else "Mute ${target.app}",
            Modifier.size(56.dp, 52.dp).testTag("btn_app_mute"), Glyphs.VolumeMute, chosen = muted,
            fill = ControlSurface, shape = controlShape,
        ) { send(target.id, level, !muted) }
        LineSlider("${target.app} volume", value.toFloat(), 0f..100f,
            { drag.change(it.roundToInt(), SystemClock.elapsedRealtime()) { percent -> send(target.id, percent, null) } },
            { drag.finish { percent -> send(target.id, percent, null) } },
            Modifier.weight(1f).testTag("slider_app_volume"), ink = if (muted) TextSecondary else AccentBlue,
            rest = CardEdge, line = 6.dp, handle = 18.dp, says = shown)
        Text(shown, Modifier.widthIn(min = 48.dp).testTag("app_volume_value"), style = Control, textAlign = TextAlign.End)
    }
}
