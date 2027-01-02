package com.pcremote.client

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.pcremote.client.data.KeyboardShortcut
import com.pcremote.client.ui.connection.ShortcutSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutSettingsTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun orderedShortcutsRejectSixthAndSaveImmediately() {
        val saved = mutableListOf<List<KeyboardShortcut>>()
        rule.setContent {
            var current by remember { mutableStateOf(KeyboardShortcut.defaults) }
            PcRemoteTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ShortcutSettings(current) { next ->
                        current = next
                        saved += next
                    }
                }
            }
        }
        fun button(label: String) = rule.onNodeWithContentDescription(label).performScrollTo()
        rule.onNodeWithTag("shortcuts_save").assertDoesNotExist()
        rule.onNodeWithTag("shortcuts_cancel").assertDoesNotExist()
        button("Move Left arrow up").assertIsNotEnabled()
        button("Move Esc down").assertIsNotEnabled()
        button("Add Up arrow").assertIsNotEnabled()
        button("Move Right arrow up").performClick()
        assertEquals(1, saved.size)
        assertEquals(KeyboardShortcut.RIGHT, saved.last().first())
        button("Remove Copy").performClick()
        assertFalse(KeyboardShortcut.COPY in saved.last())
        button("Add Copy").performClick()
        assertEquals(KeyboardShortcut.COPY, saved.last().last())
        button("Move Copy down").assertIsNotEnabled()
        rule.onNodeWithText("Restore defaults").performScrollTo().performClick()
        assertEquals(KeyboardShortcut.defaults, saved.last())
        for (shortcut in KeyboardShortcut.defaults) button("Remove ${shortcut.spokenLabel}").performClick()
        rule.onNodeWithText("Only PC edit will appear.").assertExists()
        assertEquals(emptyList<KeyboardShortcut>(), saved.last())
    }
}
