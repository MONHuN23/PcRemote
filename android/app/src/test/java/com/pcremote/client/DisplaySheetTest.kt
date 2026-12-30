package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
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
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag("display_row_$index")), useUnmergedTree = true)

    private fun assertOnlySelected(selectedIndex: Int, count: Int = 3) {
        for (index in 0 until count) {
            val mapNode = composeRule.onNodeWithTag("display_map_$index").performScrollTo()
            if (index == selectedIndex) mapNode.assertIsSelected() else mapNode.assertIsNotSelected()
            val rowNode = composeRule.onNodeWithTag("display_row_$index").performScrollTo()
            if (index == selectedIndex) rowNode.assertIsSelected() else rowNode.assertIsNotSelected()
        }
    }

    @Test
    fun brightnessStaysInEachSupportedDisplayCard() {
        show(state.copy(displays = listOf(left.copy(brightness = 40), main, tv.copy(brightness = 75))))
        assertOnlySelected(2)
        composeRule.onNode(
            hasTestTag("slider_brightness_2") and hasAnyAncestor(hasTestTag("display_row_2")),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_brightness_0").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_brightness_1").assertDoesNotExist()

        composeRule.onNodeWithTag("display_row_0").performScrollTo().performClick()
        assertOnlySelected(0)
        composeRule.onNode(
            hasTestTag("slider_brightness_0") and hasAnyAncestor(hasTestTag("display_row_0")),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_brightness_1").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_brightness_2").assertDoesNotExist()
        assertEquals(0, jumps.size)

        composeRule.onNodeWithTag("display_row_1").performScrollTo().performClick()
        assertOnlySelected(1)
        composeRule.onNodeWithTag("slider_brightness_0").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_brightness_1").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_brightness_2").assertDoesNotExist()

        composeRule.onNodeWithTag("display_row_2").performScrollTo().performClick()
        assertOnlySelected(2)
        composeRule.onNode(
            hasTestTag("slider_brightness_2") and hasAnyAncestor(hasTestTag("display_row_2")),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_brightness_0").assertDoesNotExist()
        assertEquals(0, jumps.size)
    }

    @Test
    fun rowsShowNamesAndButtonsSendRequests() {
        show(state)
        composeRule.onNodeWithTag("display_status").assertTextContains("Cursor locked to TCL TV")
        rowText(2, "3 · TCL TV").performScrollTo().assertIsDisplayed()
        rowText(2, "3840 × 2160 · 60 Hz · 200%").performScrollTo().assertIsDisplayed()
        rowText(1, "2560 × 1440 · 144 Hz · 125%").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("display_map").performScrollTo().assertIsDisplayed()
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
        composeRule.onNodeWithTag("display_map_2").assertTextContains("3")
        rowText(2, "3 · TV").performScrollTo().assertIsDisplayed()
        rowText(2, "TCL TV · 3840 × 2160 · 60 Hz · 200%").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("display_rename_2").performScrollTo().performClick()
        val field = composeRule.onNodeWithTag("display_nickname")
        field.assertTextContains("TV")
        field.performTextReplacement("  Living room  ")
        composeRule.onNodeWithText("Save").performClick()
        field.assertDoesNotExist()

        composeRule.onNodeWithTag("display_rename_2").performScrollTo().performClick()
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

    @Test
    fun shortViewportKeepsCloseAndLastDisplayActionsReachable() {
        val count = mutableStateOf(1)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                Box(Modifier.size(if (count.value % 2 == 0) 320.dp else 360.dp, 320.dp)) {
                    val monitors = List(count.value) { i ->
                        tv.copy(id = "screen$i", nickname = "A long identical monitor nickname",
                            x = (i % 2) * tv.width, y = (i / 2) * tv.height, cursor = i == 0, canRename = true)
                    }
                    DisplaySheet(state.copy(displays = monitors), false, { jumps.add(it) },
                        { id, lock -> locks.add(id to lock) }, { _, _ -> }, {})
                }
            }
        }
        for (size in listOf(1, 2, 3, 4, 6)) {
            count.value = size
            val last = size - 1
            composeRule.onNodeWithTag("display_jump_$last").performScrollTo().assertIsDisplayed().performClick()
            composeRule.onNodeWithTag("display_lock_$last").performScrollTo().assertIsDisplayed().performClick()
            composeRule.onNodeWithTag("display_rename_$last").performScrollTo().assertIsDisplayed().performClick()
            composeRule.onNodeWithText("Use monitor name").performClick()
            composeRule.onNodeWithTag("display_close").assertIsDisplayed()
            assertEquals("screen$last", jumps.last())
            assertEquals("screen$last" to true, locks.last())
        }
    }

    @Test
    fun backDropsDragThenDismissesOnlyTheCard() {
        val dragging = mutableStateOf(true)
        val events = mutableListOf<String>()
        composeRule.setContent {
            CardBackHandler(UiState(isDisplaySheetOpen = true), {}, {}, { events.add("close") }, imeVisible = false)
            androidx.activity.compose.BackHandler(dragging.value) { dragging.value = false; events.add("drop") }
        }
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(listOf("drop"), events)
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(listOf("drop", "close"), events)
    }

    /** Renders the card on the main screen to a PNG (CI uploads it with the test reports). */
    @Test
    fun displayCardScreenshot() {
        show(state.copy(locked = null, displays = listOf(
            DisplayInfo("main", "Main", 0, 0, 3840, 2160, 1.75, 60.0,
                primary = true, canRename = true, brightness = 94),
            DisplayInfo("bal", "Bal", 3840, 0, 1920, 1080, 1.0, 60.0, canRename = true),
            tv.copy(x = 5760, scale = 3.5, canRename = true),
        )), withScreen = true)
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

    @Test
    fun invalidLevelHiddenAndCancelDoesNotMoveOrRename() {
        show(state.copy(displays = listOf(tv.copy(canRename = true, brightness = 101))))
        composeRule.onNodeWithTag("display_map").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_brightness_0").assertDoesNotExist()
        composeRule.onNodeWithTag("display_rename_0").performClick()
        composeRule.onNodeWithTag("display_nickname").performTextReplacement("Private")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithTag("display_nickname").assertDoesNotExist()
        assertEquals(emptyList<String>(), jumps)
        assertEquals(emptyList<Pair<String, String?>>(), renames)
    }

    @Test
    fun grabHandleHelperTextAndSelectionSyncBetweenMapAndCards() {
        val displaysState = mutableStateOf(state)
        composeRule.setContent {
            PcRemoteTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    DisplaySheet(
                        state = displaysState.value,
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

        // Top grab handle and visible helper text.
        composeRule.onNodeWithTag("display_grab_handle").assertIsDisplayed()
        composeRule.onNodeWithTag("display_helper_text")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Tap a display to select it. Jump moves the cursor; Lock limits pointer movement.")

        // Initial selection defaults to cursor display (index 2) on both map and card.
        assertOnlySelected(2)
        composeRule.onNodeWithTag("display_row_status_2", useUnmergedTree = true)
            .assertTextEquals("Cursor here · Locked · Selected")
        composeRule.onNodeWithTag("display_row_status_0", useUnmergedTree = true).assertDoesNotExist()

        // Tapping a card selects it on both map and card without jumping the cursor.
        composeRule.onNodeWithTag("display_row_0").performScrollTo().performClick()
        assertOnlySelected(0)
        assertEquals(emptyList<String>(), jumps)
        composeRule.onNodeWithTag("display_row_status_0", useUnmergedTree = true)
            .assertTextEquals("Selected")
        composeRule.onNodeWithTag("display_row_status_2", useUnmergedTree = true)
            .assertTextEquals("Cursor here · Locked")

        // Unrelated server refresh keeps manual selection intact.
        composeRule.runOnIdle {
            displaysState.value = state.copy(locked = main.id)
        }
        assertOnlySelected(0)

        // Tapping a map tile jumps and selects that display on both map and card immediately.
        composeRule.onNodeWithTag("display_map_1").performScrollTo().performClick()
        assertOnlySelected(1)
        assertEquals(listOf("a-2"), jumps)

        // Tapping Jump on a card updates both map and card selection immediately.
        composeRule.onNodeWithTag("display_jump_2").performScrollTo().performClick()
        assertOnlySelected(2)
        assertEquals(listOf("a-2", "a-3"), jumps)

        // External server cursor move reconciles both map and card to the new cursor display.
        composeRule.runOnIdle {
            displaysState.value = state.copy(
                locked = null,
                displays = listOf(left.copy(cursor = true), main, tv.copy(cursor = false)),
            )
        }
        assertOnlySelected(0)
    }

    @Test
    fun twoDisplaysUseMatchingMapAndCardIndices() {
        show(DisplayUiState(available = true, displays = listOf(left, main)))
        composeRule.onNodeWithTag("display_map_0").performScrollTo().assertTextEquals("1")
        composeRule.onNodeWithTag("display_map_1").performScrollTo().assertTextEquals("2")
        rowText(0, "1 · DELL U2719D").performScrollTo().assertIsDisplayed()
        rowText(1, "2 · LG 27GL850").performScrollTo().assertIsDisplayed()
        // No cursor or lock -> defaults to primary display (index 1).
        assertOnlySelected(1, count = 2)
    }

    @Test
    fun selectionDefaultsToLockedWhenNoCursor() {
        show(DisplayUiState(
            available = true,
            displays = listOf(left, main, tv.copy(cursor = false)),
            locked = left.id,
        ))
        assertOnlySelected(0)
    }

    @Test
    fun selectionDefaultsToFirstWhenNoCursorLockOrPrimary() {
        show(DisplayUiState(
            available = true,
            displays = listOf(left, main.copy(primary = false), tv.copy(cursor = false)),
            locked = null,
        ))
        assertOnlySelected(0)
    }

    @Test
    fun removedSelectedDisplayFallsBackWithoutResurrectingWhenReadded() {
        val displaysState = mutableStateOf(
            DisplayUiState(
                available = true,
                displays = listOf(left, main, tv.copy(cursor = false)),
                locked = null,
            ),
        )
        composeRule.setContent {
            PcRemoteTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    DisplaySheet(
                        state = displaysState.value,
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

        // Manually select tv (index 2).
        composeRule.onNodeWithTag("display_row_2").performScrollTo().performClick()
        assertOnlySelected(2)

        // Remove tv -> falls back cleanly to primary (main, index 1).
        composeRule.runOnIdle {
            displaysState.value = displaysState.value.copy(displays = listOf(left, main))
        }
        assertOnlySelected(1, count = 2)

        // Re-add tv with no cursor change -> selection stays on main (does not resurrect stale tv).
        composeRule.runOnIdle {
            displaysState.value = displaysState.value.copy(
                displays = listOf(left, main, tv.copy(cursor = false)),
            )
        }
        assertOnlySelected(1, count = 3)
    }

    @Test
    fun fe22_sameErrorTwiceIsShownTwice() {
        val shown = mutableStateOf(state.copy(lastResult = "failed", resultCount = 1))
        composeRule.setContent {
            PcRemoteTheme { DisplaySheet(shown.value, false, { true }, { _, _ -> true }, { _, _ -> }, {}) }
        }
        composeRule.onNodeWithTag("display_result").assertExists()
        composeRule.mainClock.advanceTimeBy(5000)
        composeRule.onNodeWithTag("display_result").assertDoesNotExist()
        shown.value = shown.value.copy(resultCount = 2)
        composeRule.onNodeWithTag("display_result").assertExists()
    }

    @Test
    fun displaySetupIsHomeOnlyWhenThePcSaysSo() {
        show(state.copy(canSwitch = false, lastResult = "not_allowed"))
        composeRule.onNodeWithTag("display_setup_home_only").performScrollTo().assertIsDisplayed()
        for (button in listOf("extend_all", "only", "set_primary", "disable")) {
            composeRule.onNodeWithTag("display_$button").assertDoesNotExist()
        }
        composeRule.onNodeWithTag("display_result").assertTextContains("over Tailscale", substring = true)
        composeRule.onNodeWithTag("display_jump_0").performScrollTo().performClick() // the cursor may still move
        assertEquals(listOf("a-1"), jumps)
    }
}
