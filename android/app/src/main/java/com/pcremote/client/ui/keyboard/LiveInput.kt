package com.pcremote.client.ui.keyboard

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.TextMessage
import java.text.BreakIterator

internal fun previewTail(text: String): String {
    val count = text.codePointCount(0, text.length)
    return if (count <= 128) text else text.substring(text.offsetByCodePoints(0, count - 128))
}

internal fun foldPreview(previous: String, message: ClientMessage): String = when (message) {
    is TextMessage -> previewTail(previous + message.text)
    is KeyMessage -> when {
        message == KeyMessage("c", listOf(KeyModifier.CTRL)) -> previous
        message.key == "space" -> previewTail(previous + " ")
        message.key == "backspace" && previous.isNotEmpty() -> {
            val breaks = BreakIterator.getCharacterInstance()
            breaks.setText(previous)
            previous.substring(0, breaks.preceding(previous.length))
        }
        else -> ""
    }
    else -> ""
}

// Only the suffix is provisional. The prefix may already have reached the PC.
internal data class LiveInput(
    val field: TextFieldValue = TextFieldValue(LIVE_SENTINEL, TextRange(1)),
    val emitted: String = "",
) {
    val provisional: String
        get() = this.field.text.replace(LIVE_SENTINEL, "").removePrefix(emitted)

    fun edit(next: TextFieldValue): LiveEdit {
        if (next.text == field.text && next.composition == field.composition) {
            return LiveEdit(copy(field = next))
        }
        if (next.text.isEmpty() && field.composition == null) {
            return LiveEdit(messages = listOf(KeyMessage("backspace")))
        }
        val span = next.composition
        val committed = next.text.take(span?.min ?: next.text.length).replace(LIVE_SENTINEL, "")
        if (!committed.startsWith(emitted) || (span != null && span.max != next.text.length)) {
            return LiveEdit(rewrite = true)
        }
        return LiveEdit(
            input = if (span == null) LiveInput() else LiveInput(next, committed),
            messages = textToClientMessages(committed.drop(emitted.length)),
        )
    }
}

internal data class LiveEdit(
    val input: LiveInput = LiveInput(),
    val messages: List<ClientMessage> = emptyList(),
    val rewrite: Boolean = false,
)
