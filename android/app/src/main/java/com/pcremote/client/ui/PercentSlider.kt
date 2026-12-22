package com.pcremote.client.ui

import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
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
internal fun PercentSlider(id: String, label: String, percent: Int, tag: String,
    inlineValue: Boolean = false, send: (Int) -> Unit) {
    key(id) {
        val drag = remember { PercentDrag() }
        val value = drag.pending ?: percent
        Level(label, "$value%", value.toFloat(), 0f..100f, tag,
            { drag.change(it.roundToInt(), SystemClock.elapsedRealtime(), send) },
            { drag.finish(send) }, inlineValue = inlineValue)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Level(label: String, display: String, value: Float, range: ClosedFloatingPointRange<Float>,
    tag: String, change: (Float) -> Unit, finish: () -> Unit = {}, inlineValue: Boolean = false) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        Slider(value, change, modifier.height(48.dp)
            .semantics { contentDescription = label }.testTag(tag),
            valueRange = range, onValueChangeFinished = finish, interactionSource = source,
            thumb = { Box(Modifier.size(14.dp).background(AccentBlue, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(4.dp).background(SlateBorder, CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((value - range.start) /
                        (range.endInclusive - range.start)).background(AccentBlue, CircleShape))
                }
            })
    }
    if (inlineValue) Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.BrightnessLow, null, Modifier.size(20.dp), tint = TextSecondary)
        slider(Modifier.weight(1f))
        Text(display, color = TextPrimary, style = Action)
    } else Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), style = Body)
            Text(display, color = AccentBlue, style = Body)
        }
        slider(Modifier.fillMaxWidth())
    }
}
