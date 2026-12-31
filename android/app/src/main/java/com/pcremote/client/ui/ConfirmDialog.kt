package com.pcremote.client.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.ui.theme.*

/** One question with a way out. Its parts are tagged [tag]_dialog, [tag]_cancel and [tag]_confirm. */
@Composable
internal fun ConfirmDialog(
    question: String, text: String, yes: String, tag: String, no: String = "Cancel", danger: Boolean = true,
    onCancel: () -> Unit, onConfirm: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 340.dp).background(CardSurface, shape)
            .border(1.dp, CardEdge, shape).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 20.dp)
            .testTag("${tag}_dialog")) {
            val strong = Action.copy(fontWeight = FontWeight.SemiBold)
            val width = widths(strong)
            val stack = maxOf(width(yes), width(no)) + 24.dp > (maxWidth - 8.dp) / 2
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(question, Modifier.semantics { heading() }, style = Headline)
                Text(text, color = TextSecondary, style = Body)
                val buttons: @Composable (Modifier) -> Unit = { place ->
                    val button = place.heightIn(min = 52.dp)
                    val round = RoundedCornerShape(18.dp)
                    ActionTile(no, button.testTag("${tag}_cancel"), shape = round,
                        style = Action.copy(fontWeight = FontWeight.Medium), click = onCancel)
                    ActionTile(yes, button.testTag("${tag}_confirm"), primary = !danger, fill = StatusErrorColor,
                        ink = OnDanger, shape = round, style = strong, click = onConfirm)
                }
                Spacer(Modifier.height(4.dp))
                if (stack) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
            }
        }
    }
}
