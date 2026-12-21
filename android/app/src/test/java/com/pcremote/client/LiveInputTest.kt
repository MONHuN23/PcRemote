package com.pcremote.client

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.KeyModifier
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.ui.keyboard.LIVE_SENTINEL
import com.pcremote.client.ui.keyboard.LiveInput
import com.pcremote.client.ui.keyboard.foldPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveInputTest {
    private fun composing(text: String, start: Int = 0) = TextFieldValue(
        LIVE_SENTINEL + text, TextRange(text.length + 1), TextRange(1 + start, text.length + 1),
    )

    @Test
    fun keepsComposingUntilCommitAndNeverResendsPrefix() {
        val first = LiveInput().edit(composing("a"))
        assertTrue(first.messages.isEmpty())
        val second = first.input.edit(composing("ab"))
        assertTrue(second.messages.isEmpty())
        assertEquals("ab", second.input.provisional)
        assertEquals(listOf(TextMessage("ab")), second.input.edit(TextFieldValue("ab")).messages)
        assertTrue(second.input.edit(TextFieldValue("")).messages.isEmpty())
        val prefix = second.input.edit(composing("ab c", 3))
        assertEquals(listOf(TextMessage("ab ")), prefix.messages)
        assertEquals("c", prefix.input.provisional)
        assertTrue(prefix.input.edit(composing("ab cd", 3)).messages.isEmpty())
        assertEquals(listOf(TextMessage("cd")), prefix.input.edit(TextFieldValue("ab cd")).messages)
        val rewrite = prefix.input.edit(TextFieldValue("abc"))
        assertTrue(rewrite.rewrite)
        assertTrue(rewrite.messages.isEmpty())
    }

    @Test
    fun ordinaryTypingSelectionAndDeletion() {
        val a = LiveInput().edit(TextFieldValue("a"))
        assertEquals(listOf(TextMessage("a")), a.messages)
        assertEquals(a.messages, a.input.edit(TextFieldValue("a")).messages)
        assertTrue(a.input.edit(TextFieldValue(LIVE_SENTINEL, TextRange(0))).messages.isEmpty())
        assertEquals(listOf(KeyMessage("backspace")), LiveInput().edit(TextFieldValue("")).messages)
        assertEquals(
            listOf(TextMessage("á"), KeyMessage("enter"), TextMessage("🎬")),
            LiveInput().edit(TextFieldValue("á\r\n🎬")).messages,
        )
    }

    @Test
    fun boundedPreviewRespectsCharactersAndContext() {
        val full = "🎬".repeat(128)
        assertEquals(full, foldPreview("older", TextMessage(full)))
        val back = KeyMessage("backspace")
        assertEquals("x", foldPreview("x🎬", back))
        assertEquals("x", foldPreview("xe\u0301", back))
        assertEquals("", foldPreview("", back))
        assertEquals("x ", foldPreview("x", KeyMessage("space")))
        assertEquals("x", foldPreview("x", KeyMessage("c", listOf(KeyModifier.CTRL))))
        for (key in listOf("left", "escape", "tab", "enter", "x", "z", "v")) {
            assertEquals("", foldPreview("x", KeyMessage(key)))
        }
    }
}
