package com.pcremote.client

import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.KeyMessage
import com.pcremote.client.protocol.TextMessage
import com.pcremote.client.ui.keyboard.KeyboardSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live typing through a real InputConnection, the way a keyboard app does it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveKeyboardTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val sent = mutableListOf<ClientMessage>()
    private fun text() = sent.filterIsInstance<TextMessage>().joinToString("") { it.text }

    private fun editor(view: View): View? = when {
        view.onCheckIsTextEditor() -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { editor(view.getChildAt(it)) }
        else -> null
    }

    private fun keyboard(info: EditorInfo = EditorInfo()): InputConnection = rule.runOnIdle {
        checkNotNull(editor(rule.activity.window.decorView)?.onCreateInputConnection(info)) { "no text field has focus" }
    }

    private fun type(action: InputConnection.() -> Unit) {
        val connection = keyboard()
        rule.runOnIdle { connection.action() }
        rule.waitForIdle()
    }

    private fun isPassword(): Boolean {
        val info = EditorInfo()
        keyboard(info)
        return info.inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    @Test
    fun fe16_focusReportKeepsTheUnfinishedWord() {
        val epoch = mutableIntStateOf(0)
        rule.setContent { KeyboardSheet(false, { sent += it; true }, {}, previewEpoch = epoch.intValue) }
        rule.onNodeWithTag("keyboard_mode_toggle").performClick()
        type { setComposingText("wor", 1) }
        assertEquals("", text())
        rule.runOnIdle { epoch.intValue++ }
        type { finishComposingText() }
        assertEquals("wor", text())
    }

    @Test
    fun sec18_hidingUsesAPasswordKeyboardWithoutLosingText() {
        rule.setContent { KeyboardSheet(false, { sent += it; true }, {}) }
        rule.onNodeWithTag("keyboard_mode_toggle").performClick()
        assertTrue(!isPassword())
        type { setComposingText("wor", 1) }
        rule.onNodeWithTag("hide_preview").performClick()
        assertEquals("the unfinished word is sent once", "wor", text())
        assertTrue(isPassword())
        type { commitText("d", 1) }
        type { deleteSurroundingText(1, 0) }
        assertEquals("word", text())
        assertEquals(1, sent.count { it == KeyMessage("backspace") })
        rule.onNodeWithTag("hide_preview").performClick()
        assertTrue(!isPassword())
        type { commitText("s", 1) }
        assertEquals("words", text())
    }

    @Test
    fun fe23_clipboardTimeoutIsReported() {
        val unfocused = object : WindowInfo { override val isWindowFocused = false }
        val transfers = mutableListOf<Boolean>()
        rule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides unfocused) {
                KeyboardSheet(false, { true }, {}, clipboardAvailable = true, onTransfer = { transfers += it })
            }
        }
        rule.onNodeWithTag("pc_edit").performClick()
        rule.onNodeWithText("Phone to PC").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(2500)
        rule.onNodeWithText("Couldn’t reach the clipboard. Try again.").assertExists()
        assertTrue(transfers.isEmpty())
    }
}
