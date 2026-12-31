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
    fun orderedDraftRejectsSixthAndSavesEmpty() {
        val saved = mutableListOf<List<KeyboardShortcut>>()
        var cancelled = false
        rule.setContent {
            PcRemoteTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ShortcutSettings(KeyboardShortcut.defaults, { saved += it }, { cancelled = true })
                }
            }
        }
        fun button(label: String) = rule.onNodeWithContentDescription(label).performScrollTo()
        button("Move Left arrow up").assertIsNotEnabled()
        button("Move Esc down").assertIsNotEnabled()
        button("Add Up arrow").assertIsNotEnabled()
        button("Move Right arrow up").performClick()
        button("Remove Copy").performClick()
        button("Add Copy").performClick()
        button("Move Copy down").assertIsNotEnabled()
        rule.onNodeWithText("Restore defaults").performScrollTo().performClick()
        for (shortcut in KeyboardShortcut.defaults) button("Remove ${shortcut.spokenLabel}").performClick()
        rule.onNodeWithText("Only PC edit will appear.").assertExists()
        assertTrue(saved.isEmpty())
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf(emptyList<KeyboardShortcut>()), saved)
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(cancelled)
        assertEquals(1, saved.size)
    }
}
