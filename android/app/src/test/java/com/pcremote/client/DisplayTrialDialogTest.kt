package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.ui.DisplayUiState
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.display.DisplayTrialDialog
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** M8.2c: Keep / Revert above everything, and an honest Displays panel afterwards. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class DisplayTrialDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val desk = DisplayInfo("a-1", "Desk", 0, 0, 2560, 1440, 1.0, 144.0, primary = true, cursor = true)
    private val tv = DisplayInfo("a-2", "TCL TV", 2560, 0, 3840, 2160, 2.0, 60.0)
    private val desks = DisplayUiState(available = true, displays = listOf(desk, tv))
    private val trial = desks.copy(pendingRevertSeconds = 12, pendingListed = true)
    private var state by mutableStateOf(trial)
    private val answers = mutableListOf<Boolean>()
    private val switches = mutableListOf<String>()
    private var refreshed = 0

    private fun show(fontScale: Float = 1f, withScreen: Boolean = false) = rule.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize()) {
                    if (withScreen) TouchpadScreen(
                        uiState = UiState(connectionState = ConnectionState.Connected("LIVINGROOM-PC", "s1"),
                            isDisplaySheetOpen = true, displays = state),
                        onOpenConnectionSheet = {}, onOpenSettingsSheet = {}, onToggleKeyboard = {},
                        onSendMessage = { true },
                    )
                    DisplaySheet(state, false, { true }, { _, _ -> true }, { _, _ -> }, {},
                        Modifier.align(Alignment.BottomCenter), onRefresh = { refreshed++ },
                        onSwitch = { action, _ -> switches.add(action) })
                    DisplayTrialDialog(state) { answers.add(it) }
                }
            }
        }
    }

    /** Back goes to the window on top, which has to be the question. */
    private fun pressBack() = rule.runOnIdle {
        (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
    }

    @Test
    fun asksWithTheNewLayoutAndCountsDown() {
        show()
        rule.onNodeWithText("Keep this display setup?").assertIsDisplayed()
        rule.onNodeWithTag("display_trial_map").assertContentDescriptionContains("Desk is the primary display", substring = true)
        rule.onNodeWithTag("display_trial_summary").assertTextEquals("Primary · Desk\n2 active")
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Reverting in 12 s")
        state = trial.copy(pendingRevertSeconds = 11)
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Reverting in 11 s")
        rule.onNodeWithTag("display_keep").performClick()
        rule.onNodeWithTag("display_revert").performClick()
        assertEquals(listOf(true, false), answers)
    }

    @Test
    fun oldLayoutIsNeverShownAsTheNewOne() {
        state = trial.copy(pendingListed = false)
        show()
        rule.onNodeWithTag("display_trial_map").assertDoesNotExist()
        rule.onNodeWithTag("display_trial_summary").assertDoesNotExist()
        rule.onNodeWithTag("display_keep").assertIsEnabled()
    }

    @Test
    fun afterAnAnswerOrAtZeroItWaitsForThePc() {
        state = trial.copy(pendingAnswer = true)
        show()
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Saving…")
        rule.onNodeWithTag("display_keep").assertIsNotEnabled()
        state = trial.copy(pendingAnswer = false)
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Going back…")
        state = trial.copy(pendingRevertSeconds = 0)
        rule.onNodeWithTag("display_revert_countdown").assertTextEquals("Going back…")
        rule.onNodeWithTag("display_revert").assertIsNotEnabled()
        pressBack()
        rule.onNodeWithTag("display_trial").assertExists() // Back can't hide it
        assertTrue(answers.isEmpty())
        state = desks.copy(lastResult = "reverted")
        rule.onNodeWithTag("display_trial").assertDoesNotExist()
        rule.onNodeWithText("Back to the previous display setup.").assertIsDisplayed()
    }

    @Test
    fun backMeansRevert() {
        show()
        rule.onNodeWithTag("display_trial").assertIsDisplayed()
        pressBack()
        assertEquals(listOf(false), answers)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w740dp-h320dp-land-xhdpi")
    fun landscapeWithLargeTextKeepsBothButtonsOnScreen() {
        show(fontScale = 1.6f)
        for (tag in listOf("display_revert_countdown", "display_revert", "display_keep")) {
            rule.onNodeWithTag(tag).assertIsDisplayed()
        }
        rule.onNodeWithTag("display_keep").performClick()
        assertEquals(listOf(true), answers)
    }

    @Test
    fun notesTellWhatIsWrongAndTheWayOut() {
        state = desks.copy(note = "temporary")
        show()
        rule.onNodeWithTag("display_note").assertTextContains("could not save", substring = true)
        rule.onNodeWithTag("display_refresh").assertDoesNotExist()
        rule.onNodeWithTag("display_row_0").assertExists()

        state = desks.copy(note = "not_restored")
        rule.onNodeWithTag("display_note").assertTextContains("Win+P", substring = true)
        rule.onNodeWithTag("display_row_1").assertExists() // the PC knows what is on
        rule.onNodeWithTag("display_refresh").performClick()

        state = desks.copy(note = "unverified")
        rule.onNodeWithTag("display_note").assertTextContains("unverified", substring = true)
        rule.onNodeWithTag("display_row_0").assertDoesNotExist() // nobody knows
        rule.onNodeWithTag("display_refresh").performClick()
        assertEquals(2, refreshed)
        state = desks
        rule.onNodeWithTag("display_note").assertDoesNotExist()
    }

    @Test
    fun setupButtonsWaitWhileThePcIsChanging() {
        state = desks.copy(switching = "only")
        show()
        for (tag in listOf("display_extend_all", "display_only", "display_disable")) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsNotEnabled()
        }
        rule.onNodeWithTag("display_setup").assertTextContains("changing", substring = true)
        state = desks
        rule.onNodeWithTag("display_extend_all").performScrollTo().performClick()
        assertEquals(listOf("extend_all"), switches)
    }

    /** Pictures for the reports: the question over the app, and the panel with each note. */
    @Test
    fun screenshots() {
        show(withScreen = true)
        try {
            rule.waitForIdle()
            val app = rule.activity.window.decorView
            val question = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            val bitmap = Bitmap.createBitmap(app.width, app.height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).run {
                app.draw(this)
                drawColor(0x99000000.toInt())
                translate((app.width - question.width) / 2f, (app.height - question.height) / 2f)
                question.draw(this)
            }
            val out = File("build/reports/tests/screenshots/display-trial.png")
            out.parentFile?.mkdirs()
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            for (note in listOf("temporary", "not_restored", "unverified")) {
                state = desks.copy(note = note)
                rule.waitForIdle()
                rule.activity.saveScreenshot("display-note-$note")
            }
        } catch (e: Throwable) {
            assumeNoException("screenshot rendering not available here", e)
        }
    }
}
