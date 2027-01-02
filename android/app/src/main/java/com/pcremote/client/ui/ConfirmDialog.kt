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
    /** What it is about, in bold, and what to look out for, in amber. */
    subject: String? = null, caution: String? = null,
    extra: (@Composable () -> Unit)? = null,
    onCancel: () -> Unit, onConfirm: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp).widthIn(max = 352.dp).background(CardSurface, shape)
            .border(1.dp, CardEdge, shape).padding(20.dp)
            .testTag("${tag}_dialog")) {
            val strong = Action.copy(fontWeight = FontWeight.SemiBold)
            val width = widths(strong)
            val stack = maxOf(width(yes), width(no)) + 24.dp > (maxWidth - 8.dp) / 2
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp)) {
                Text(question, Modifier.semantics { heading() }, style = Headline)
                if (subject != null) Text(subject, style = Section)
                Text(text, color = TextSecondary, style = Body.copy(fontWeight = FontWeight.Normal))
                if (caution != null) Caution(caution)
                extra?.invoke()
                val buttons: @Composable (Modifier) -> Unit = { place ->
                    val button = place
                    OnThisPhone { ActionTile(no, button.testTag("${tag}_cancel"), click = onCancel) }
                    ActionTile(yes, button.testTag("${tag}_confirm"), primary = !danger, fill = StatusErrorColor,
                        ink = OnDanger, style = strong, click = onConfirm)
                }
                if (stack) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
            }
        }
    }
}
