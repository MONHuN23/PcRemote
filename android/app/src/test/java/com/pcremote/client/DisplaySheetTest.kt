package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class DisplaySheetTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val left = DisplayInfo("a-1", "DELL U2719D", -2560, 0, 2560, 1440, 1.0, 60.0)
    private val main = DisplayInfo("a-2", "LG 27GL850", 0, 0, 2560, 1440, 1.25, 144.0, primary = true)
    private val tv = DisplayInfo("a-3", "TCL TV", 2560, 0, 3840, 2160, 2.0, 60.0, cursor = true)
    private val state = DisplayUiState(available = true, displays = listOf(left, main, tv), locked = "a-3")

    private val jumps = mutableListOf<String>()
    private val locks = mutableListOf<Pair<String, Boolean>>()
    private val renames = mutableListOf<Pair<String, String?>>()
    private var closed = 0

    private fun show(displays: DisplayUiState, withScreen: Boolean = false) {
        composeRule.setContent {
            PcRemoteTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (withScreen) {
                        TouchpadScreen(
                            uiState = UiState(
                                connectionState = ConnectionState.Connected("LIVINGROOM-PC", "s1"),
                                isDisplaySheetOpen = true,
                                displays = displays,
                            ),
                            onOpenConnectionSheet = {},
                            onOpenSettingsSheet = {},
                            onToggleKeyboard = {},
                            onSendMessage = { true },
                        )
                    }
                    DisplaySheet(
                        state = displays,
                        hapticsEnabled = false,
                        onJump = { jumps += it; true },
                        onLock = { id, lock -> locks += id to lock; true },
                        onRename = { id, nickname -> renames += id to nickname },
                        onClose = { closed += 1 },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
    }

    private fun rowText(index: Int, text: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag("display_row_$index")))

    @Test
    fun rowsShowNamesAndButtonsSendRequests() {
        show(state)
        composeRule.onNodeWithTag("display_status").assertTextContains("Cursor locked to TCL TV")
        rowText(2, "TCL TV").assertIsDisplayed()
        rowText(2, "3840×2160 · 60 Hz · 200 % · cursor here").assertIsDisplayed()
        rowText(1, "2560×1440 · 144 Hz · 125 % · main display").assertIsDisplayed()
        composeRule.onNodeWithTag("display_map").assertIsDisplayed()
        composeRule.onNodeWithTag("display_lock_2").assertIsOn()
        composeRule.onNodeWithTag("display_lock_0").assertIsOff()
        composeRule.onNodeWithTag("display_rename_0").assertDoesNotExist()

        composeRule.onNodeWithTag("display_jump_0").performClick()
        composeRule.onNodeWithTag("display_lock_0").performClick()
        composeRule.onNodeWithTag("display_lock_2").performClick()
        composeRule.onNodeWithTag("display_close").performClick()
        assertEquals(listOf("a-1"), jumps)
        assertEquals(listOf("a-1" to true, "a-3" to false), locks)
        assertEquals(1, closed)
    }

    @Test
    fun olderPcShowsUpdateHint() {
        show(DisplayUiState(supported = false))
        composeRule.onNodeWithTag("display_message").assertTextContains("Update PcRemote", substring = true)
    }

    @Test
    fun topBarChipShowsTheLockedDisplay() {
        show(state, withScreen = true)
        composeRule.onNodeWithTag("btn_displays").assertIsDisplayed()
        composeRule.onNodeWithTag("displays_chip_label", useUnmergedTree = true).assertTextContains("TCL TV")
    }

    @Test
    fun nicknameAppearsAcrossTheUiAndPencilSavesOrResetsIt() {
        show(state.copy(displays = listOf(left, main, tv.copy(nickname = "TV", canRename = true))), withScreen = true)

        composeRule.onNodeWithTag("display_status").assertTextContains("Cursor locked to TV")
        composeRule.onNodeWithTag("displays_chip_label", useUnmergedTree = true).assertTextContains("TV")
        composeRule.onNodeWithTag("display_map_2").assertTextContains("TV")
        rowText(2, "TV").assertIsDisplayed()
        rowText(2, "(TCL TV) · 3840×2160 · 60 Hz · 200 % · cursor here").assertIsDisplayed()

        composeRule.onNodeWithTag("display_rename_2").performClick()
        val field = composeRule.onNodeWithTag("display_nickname")
        field.assertTextContains("TV")
        field.performTextReplacement("  Living room  ")
        composeRule.onNodeWithText("Save").performClick()
        field.assertDoesNotExist()

        composeRule.onNodeWithTag("display_rename_2").performClick()
        composeRule.onNodeWithText("Use monitor name").performClick()
        field.assertDoesNotExist()
        assertEquals(listOf(tv.id to "Living room", tv.id to null), renames)
    }

    @Test
    fun longPressOpensRenameAndImeDoneSavesAtMost32Characters() {
        show(state.copy(displays = listOf(left, main, tv.copy(canRename = true))))

        composeRule.onNodeWithTag("display_map_2").performTouchInput { longClick() }
        val field = composeRule.onNodeWithTag("display_nickname")
        field.performClick()
        field.performTextReplacement("😀".repeat(33))
        field.performImeAction()
        field.assertDoesNotExist()
        assertEquals(listOf(tv.id to "😀".repeat(32)), renames)
        assertEquals(emptyList<String>(), jumps)
    }

    /** Renders the card on the main screen to a PNG (CI uploads it with the test reports). */
    @Test
    fun displayCardScreenshot() {
        show(state, withScreen = true)
        try {
            composeRule.waitForIdle()
            val view = composeRule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val out = File("build/reports/tests/screenshots/display-card.png")
            out.parentFile?.mkdirs()
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("wrote ${out.absolutePath}")
        } catch (e: Throwable) {
            assumeNoException("screenshot rendering not available here", e)
        }
    }
}
