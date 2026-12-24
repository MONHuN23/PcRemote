package com.pcremote.client.ui.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcremote.client.ui.theme.*

enum class PadCardKind { JUMP, VIDEO }

/** Which card lies over the touchpad. The quick row and the Media panel open the same ones. */
@Stable
class PadCards {
    var open by mutableStateOf<PadCardKind?>(null)
        private set

    fun toggle(card: PadCardKind) {
        open = card.takeIf { it != open }
    }

    fun close() {
        open = null
    }
}

@Composable
internal fun PadCard(
    title: String,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier.fillMaxWidth().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        RoundedCornerShape(20.dp), CardSurface, TextPrimary, shadowElevation = 8.dp,
        border = BorderStroke(1.dp, CardEdge),
    ) {
        Column(Modifier.padding(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = CardTitle)
                action()
            }
            content()
        }
    }
}
