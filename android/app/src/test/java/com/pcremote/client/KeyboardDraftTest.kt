package com.pcremote.client

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardDraftTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun fe07_draftSurvivesRecreation() {
        val tester = StateRestorationTester(rule)
        tester.setContent { PcRemoteTheme { KeyboardSheet(true, { true }, {}) } }
        rule.onNodeWithTag("keyboard_smart_input").performTextInput("long dictated text")
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("keyboard_smart_input").assertTextContains("long dictated text")
    }
}
