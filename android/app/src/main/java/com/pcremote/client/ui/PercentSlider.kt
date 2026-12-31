package com.pcremote.client.ui

import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlin.math.roundToInt

internal class PercentDrag {
    var pending by mutableStateOf<Int?>(null)
        private set
    private var lastSent = 0L

    fun change(value: Int, now: Long, send: (Int) -> Unit) {
        val first = pending == null
        pending = value
        if (first || now - lastSent >= 100) {
            lastSent = now
            send(value)
        }
    }

    fun finish(send: (Int) -> Unit) {
        pending?.let(send)
        pending = null
    }
}

@Composable
internal fun PercentSlider(
    id: String,
    label: String,
    percent: Int,
    tag: String,
    inlineValue: Boolean = false,
    enabled: Boolean = true,
    valueOverride: String? = null,
    send: (Int) -> Unit,
) {
    key(id, LocalTurns.current.lost) { // a drag ends with the turn
        val drag = remember { PercentDrag() }
        val value = drag.pending ?: percent
        val display = valueOverride ?: "$value%"
        Level(
            label, display, value.toFloat().coerceIn(0f, 100f), 0f..100f, tag,
            { if (enabled) drag.change(it.roundToInt(), SystemClock.elapsedRealtime(), send) },
            { if (enabled) drag.finish(send) },
            inlineValue = inlineValue,
            enabled = enabled,
        )
    }
}

/** A slider with a thin line and a round handle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LineSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit,
    finish: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    ink: Color = AccentBlue,
    rest: Color = CardEdge,
    line: Dp = 6.dp,
    handle: Dp = 20.dp,
    says: String? = null,
) {
    val usable = canAct(enabled)
    val source = remember { MutableInteractionSource() }
    val color = if (usable) ink else DisabledInk
    Slider(
        value, change,
        modifier.height(48.dp).semantics {
            contentDescription = label
            if (says != null) stateDescription = says
        },
        enabled = usable,
        valueRange = range, onValueChangeFinished = finish, interactionSource = source,
        thumb = { Box(Modifier.size(handle).background(color, CircleShape)) },
        track = {
            val fraction = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            // The handle's centre stops half a handle before the ends; the line goes on to them.
            Box(Modifier.fillMaxWidth().height(line).drawBehind {
                val over = handle.toPx() / 2
                val round = CornerRadius(size.height / 2)
                drawRoundRect(rest, Offset(-over, 0f), Size(size.width + 2 * over, size.height), round)
                if (usable && fraction > 0f) drawRoundRect(color, Offset(-over, 0f), Size(over + size.width * fraction, size.height), round)
            })
        },
    )
}

@Composable
internal fun Level(
    label: String,
    display: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    tag: String,
    change: (Float) -> Unit,
    finish: () -> Unit = {},
    inlineValue: Boolean = false,
    enabled: Boolean = true,
) {
    val labelColor = if (enabled) TextPrimary else DisabledInk
    val valueColor = if (enabled) StatusNoteBlue else DisabledInk
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        LineSlider(label, value, range, change, finish, modifier.testTag(tag), enabled)
    }
    if (inlineValue) Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Glyphs.Sun, null, Modifier.size(24.dp), if (enabled) OnSelectedBlue else DisabledInk)
        slider(Modifier.weight(1f))
        Text(display, color = labelColor, style = Action)
    } else Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), color = labelColor, style = Body)
            Text(display, color = valueColor, style = Body)
        }
        slider(Modifier.fillMaxWidth())
    }
}
