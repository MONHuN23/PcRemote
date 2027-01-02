package com.pcremote.client

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** M8.7 in the real activity: displays that are off, and profiles. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class ProfilesScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val desk = listOf(DisplayDesk.left, DisplayDesk.main)
    private val link = LoopbackMockTransport(mockHostname = "DESKTOP-EJ70I1V", mockPower = PowerAction.entries,
        mockDisplaySetup = true)
    private lateinit var controller: ActivityController<MainActivity>

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        receive(DisplayDesk.displays(desk))
    }

    @After
    fun end() {
        controller.pause().stop().destroy()
    }

    private fun receive(message: ServerMessage) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        link.simulateServerMessage(message)
        rule.waitForIdle()
    }

    private inline fun <reified T> sent() = link.getSentMessages().filterIsInstance<T>()

    /** Answers the last question about the setup. */
    private fun looked(on: List<DisplayInfo> = desk, screens: List<DisplayInfo> = DisplayDesk.screens,
        state: String = "available", profiles: List<DisplayProfile> = listOf(DisplayDesk.desktop, DisplayDesk.cinema, DisplayDesk.all)) {
        receive(DisplayDesk.setup(sent<DisplaySetupGetMessage>().last().requestId, on, screens, state, profiles))
        link.clearSentMessages()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnIdle { controller.get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot(name) }
    private fun shootDialog(name: String) =
        rule.runOnIdle { saveScreenshot(ShadowDialog.getLatestDialog().window!!.decorView, name) }

    private fun target(tag: String) = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    private fun says(tag: String, text: String) =
        rule.onNode(hasText(text, substring = true) and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))), useUnmergedTree = true)
            .assertExists()

    private fun openDisplays() {
        press("btn_controls")
        tap("controls_displays")
        looked()
    }

    private fun walkThrough(size: String) {
        openDisplays()
        target("display_profiles")
        says("display_profiles", "Desktop")
        shoot("profiles-displays$size")
        target("display_enable_tv")
        says("display_off_tv", "TCL TV · 3840 × 2160 · Off")
        shoot("profiles-off$size")
        tap("display_profiles")
        for (id in listOf("desktop", "cinema", "all")) {
            target("profile_$id")
            target("profile_edit_$id")
        }
        target("profile_remove_cinema")
        rule.onNodeWithTag("profile_remove_all").assertDoesNotExist()
        target("profile_new")
        target("profiles_primary")
        shoot("profiles-list$size")
        tap("profile_all")
        rule.onNodeWithTag("profile_preview").assertIsDisplayed()
        target("profile_preview_primary")
        for (button in listOf("cancel", "confirm")) rule.onNodeWithTag("profile_preview_$button").assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        shootDialog("profiles-preview$size")
        press("profile_preview_cancel")
        tap("profile_edit_desktop")
        target("profile_name")
        target("profile_capture")
        rule.onNodeWithTag("profile_name").performScrollTo()
        shootDialog("profiles-edit$size")
        press("profile_editor_cancel")
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty() && sent<DisplayProfileSaveMessage>().isEmpty())
        back()
        rule.onNodeWithTag("display_sheet").assertIsDisplayed()
        back()
        rule.onNodeWithTag("controls_sheet").assertIsDisplayed()
    }

    @Test fun usual() = walkThrough("")

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun tinyPhone() = walkThrough("-tiny")

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.5f)
    fun largerText() = walkThrough("-large")

    @Test @Config(qualifiers = "w360dp-h780dp-xhdpi", fontScale = 2f)
    fun largestText() = walkThrough("-largest")

    @Test @Config(qualifiers = "w880dp-h388dp-land-xhdpi")
    fun onItsSide() = walkThrough("-side")

    @Test
    fun aTapOnlyShowsTheProfileAndTryStartsTheTrial() {
        openDisplays()
        tap("display_profiles")
        tap("profile_cinema")
        for ((name, what) in listOf("Living room" to "Primary", "DELL U2719D" to "Off", "LG 27GL850" to "Off")) {
            rule.onNode(hasText(name) and hasText(what)).assertExists()
        }
        rule.onNodeWithTag("profile_preview_map").assertContentDescriptionContains("Living room is the primary display", true)
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        press("profile_preview_confirm")
        assertEquals(listOf(SetDisplayConfigMessage("profile", "cinema", "r1")), sent<SetDisplayConfigMessage>())
        rule.onNodeWithTag("profile_preview").assertDoesNotExist()
        rule.onNodeWithTag("profile_desktop").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("profile_new").assertIsNotEnabled()

        val onlyTv = listOf(DisplayDesk.tv.copy(x = 0, primary = true))
        receive(DisplayChangePendingMessage(15, 15_000))
        receive(DisplayDesk.displays(onlyTv, "pending").copy(changeDetail = "adjusted"))
        says("display_trial_summary", "Windows chose other sizes or positions")
        shootDialog("profiles-trial")
        press("display_keep")
        receive(DisplayDesk.displays(onlyTv, "confirmed"))
        looked(onlyTv)
        rule.onNodeWithTag("profiles_sheet").assertIsDisplayed()
        rule.onNodeWithTag("profile_cinema").assertIsSelected()
        says("profiles_primary", "Only active display")
        shoot("profiles-kept")
    }

    @Test
    fun anotherPrimaryIsPartOfWhatIsTried() {
        openDisplays()
        tap("display_profiles")
        tap("profile_desktop")
        rule.onNodeWithTag("profile_preview_confirm").assertIsNotEnabled() // it is on now
        tap("profile_preview_primary")
        rule.onNodeWithText("1 · DELL U2719D").performClick()
        rule.waitForIdle()
        press("profile_preview_confirm")
        assertEquals(listOf(SetDisplayConfigMessage("profile", "desktop", "r1", "left")), sent<SetDisplayConfigMessage>())
        receive(DisplayChangePendingMessage(15, 15_000))
        receive(DisplayDesk.displays(desk, "pending"))
        says("display_trial_summary", "Keep also makes it the primary display of Desktop.")
        press("display_revert")
        receive(DisplayDesk.displays(desk, "reverted"))
        looked()

        // F-12: Selecting a new primary stages confirmation before sending SetDisplayConfigMessage.
        link.clearSentMessages()
        tap("profiles_primary")
        rule.onNodeWithText("1 · DELL U2719D").performClick()
        rule.waitForIdle()
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        tap("profiles_primary_cancel")
        rule.onNodeWithTag("profiles_primary_apply").assertDoesNotExist()
        tap("profiles_primary")
        rule.onNodeWithText("1 · DELL U2719D").performClick()
        rule.waitForIdle()
        tap("profiles_primary_apply")
        assertEquals(listOf(SetDisplayConfigMessage("profile", "desktop", "r1", "left")), sent<SetDisplayConfigMessage>())
        receive(DisplayDesk.displays(desk, "rejected"))
        looked(profiles = listOf(DisplayDesk.all))
        tap("profiles_primary")
        rule.onNodeWithText("1 · DELL U2719D").performClick()
        rule.waitForIdle()
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        tap("profiles_primary_apply")
        assertEquals(listOf(SetDisplayConfigMessage("set_primary", "left")), sent<SetDisplayConfigMessage>())
    }

    @Test
    fun displaysThatWereMovedCanBePutBack() {
        press("btn_controls")
        tap("controls_displays")
        val moved = DisplayDesk.left.copy(x = 2560) // to the right, in Windows' settings
        looked(on = listOf(DisplayDesk.main, moved), screens = listOf(DisplayDesk.main, moved, DisplayDesk.tv))
        tap("display_profiles")
        tap("profile_desktop")
        says("profile_preview_hint", "Try for 15 seconds.")
        press("profile_preview_confirm")
        assertEquals(listOf(SetDisplayConfigMessage("profile", "desktop", "r1")), sent<SetDisplayConfigMessage>())
    }

    @Test
    fun profilesAreSavedEditedAndDeleted() {
        openDisplays()
        tap("display_profiles")
        tap("profile_new")
        rule.onNodeWithTag("profile_name").assertTextContains("") // Desktop and Cinema are taken
        rule.onNodeWithTag("profile_editor_confirm").assertIsNotEnabled()
        rule.onNodeWithTag("profile_capture").assertDoesNotExist()
        rule.onNodeWithTag("profile_name").performTextReplacement("DESKTOP")
        says("profile_editor", "Choose a unique profile name.")
        rule.onNodeWithTag("profile_editor_confirm").assertIsNotEnabled()
        rule.onNodeWithTag("profile_name").performTextReplacement("  " + "Két monitor 🎬 ".repeat(5))
        press("profile_editor_confirm")
        val save = sent<DisplayProfileSaveMessage>().single()
        assertTrue(save.name, save.name.startsWith("Két monitor 🎬") && save.name.codePointCount(0, save.name.length) <= 30)
        assertEquals(DisplayProfileSaveMessage(save.requestId, "r1", save.name, capture = true), save)
        rule.onNodeWithTag("profiles_busy").assertExists()
        receive(DisplayDesk.setup(save.requestId, desk, result = "ok"))
        rule.onNodeWithText("Profile saved.").assertIsDisplayed()

        link.clearSentMessages()
        tap("profile_edit_cinema")
        rule.onNodeWithTag("profile_editor_map").assertContentDescriptionContains("Living room is the primary display", true)
        tap("profile_capture")
        rule.onNodeWithTag("profile_editor_map").assertContentDescriptionContains("LG 27GL850 is the primary display", true)
        tap("profile_editor_primary")
        rule.onNodeWithText("1 · DELL U2719D").performClick()
        rule.waitForIdle()
        press("profile_editor_confirm")
        val edit = sent<DisplayProfileSaveMessage>().single()
        assertEquals(DisplayProfileSaveMessage(edit.requestId, "r1", "Cinema", "cinema", "left", true), edit)
        receive(DisplayDesk.setup(edit.requestId, desk, result = "ok"))

        tap("profile_remove_cinema")
        rule.onNodeWithText("The active layout stays as it is.").assertIsDisplayed()
        press("profile_delete_cancel")
        assertTrue(sent<DisplayProfileDeleteMessage>().isEmpty())
        tap("profile_remove_cinema")
        press("profile_delete_confirm")
        assertEquals("cinema", sent<DisplayProfileDeleteMessage>().single().id)
    }

    @Test
    fun aLostAndARenamedDisplay() {
        openDisplays()
        tap("display_profiles")
        tap("profile_cinema")
        // The TV is unplugged while its profile is looked at: the preview goes, and nothing else is offered instead.
        val lost = DisplayDesk.cinema.copy(state = "missing", displays = emptyList(), primary = null, missing = listOf("Living room"))
        rule.runOnIdle { ViewModelProvider(controller.get())[RemoteViewModel::class.java].refreshDisplaySetup() }
        rule.waitForIdle()
        looked(screens = desk, profiles = listOf(DisplayDesk.desktop, lost, DisplayDesk.all.copy(
            displays = DisplayDesk.desktop.displays, missing = emptyList())))
        rule.onNodeWithTag("profile_preview").assertDoesNotExist()
        rule.onNodeWithTag("profile_cinema").performScrollTo().assertIsNotEnabled()
        says("profile_cinema", "Not connected, or on another port now: Living room")
        shoot("profiles-missing")
        tap("profile_edit_cinema") // it can still be renamed, replaced or deleted
        rule.onNodeWithTag("profile_editor_problem").assertExists()
        rule.onNodeWithTag("profile_editor_map").assertDoesNotExist()
        press("profile_editor_cancel")
        press("profiles_back")
        rule.onNodeWithTag("display_off").assertDoesNotExist()

        receive(DisplayDesk.displays(listOf(DisplayDesk.left.copy(nickname = "Side"), DisplayDesk.main), "ok"))
        tap("display_profiles")
        tap("profile_all")
        rule.onNode(hasText("Side") and hasText("On")).assertExists() // the new name, without asking the PC again
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty())
    }

    @Test
    fun aDisplayThatIsOffIsTurnedOnAlone() {
        openDisplays()
        tap("display_enable_tv")
        assertEquals(listOf(SetDisplayConfigMessage("enable", "tv", "r1")), sent<SetDisplayConfigMessage>())
        rule.onNodeWithTag("display_enable_tv").assertIsNotEnabled()
        receive(DisplayDesk.displays(desk, "rejected"))
        rule.onNodeWithTag("display_enable_tv").assertIsNotEnabled() // until the new list is here
        looked(state = "busy")
        rule.onNodeWithTag("display_enable_tv").assertDoesNotExist()
        says("display_off_tv", "The graphics card has no free output for it")
        press("display_close")
        press("btn_controls")
        tap("controls_displays")
        looked(state = "ambiguous")
        says("display_off_tv", "The PC can’t tell it apart from another display")
        rule.onNodeWithTag("display_enable_tv").assertDoesNotExist()
    }

    /** One, two, three and six displays, each with something that is off. */
    @Test
    fun anyNumberOfDisplaysFits() {
        val six = List(6) { DisplayInfo("d$it", if (it % 2 == 0) "LG 27GL850" else "A very long monitor name $it",
            it * 1920, if (it == 5) -1080 else 0, 1920, 1080, if (it == 2) 1.5 else 1.0, 60.0, primary = it == 0, cursor = it == 0) }
        openDisplays()
        for (count in listOf(1, 2, 3, 6)) {
            val on = six.take(count)
            val all = DisplayDesk.all.copy(primary = "d0", displays = six.map(DisplayDesk::place))
            val part = DisplayDesk.desktop.copy(id = "part", name = "W".repeat(30), primary = "d0", displays = on.map(DisplayDesk::place))
            receive(DisplayDesk.displays(on))
            rule.runOnIdle { ViewModelProvider(controller.get())[RemoteViewModel::class.java].refreshDisplaySetup() }
            rule.waitForIdle()
            looked(on, six, profiles = listOf(part, all))
            for (off in six.drop(count)) target("display_enable_${off.id}")
            if (count == 6) rule.onNodeWithTag("display_off").assertDoesNotExist()
            tap("display_profiles")
            target("profile_part")
            shoot("profiles-$count")
            tap("profile_all")
            for (display in six) rule.onNodeWithTag("profile_preview").assert(hasAnyDescendant(hasText(display.name)))
            shootDialog("profiles-preview-$count")
            press("profile_preview_cancel")
            press("profiles_back")
        }
    }

    @Test
    fun theDesktopShortcutOpensThePreviewOrSaysWhatIsMissing() {
        press("btn_controls")
        target("controls_desktop")
        shoot("profiles-controls")
        tap("controls_desktop")
        rule.onNodeWithTag("profiles_loading").assertExists()
        rule.onNodeWithTag("profile_preview").assertDoesNotExist()
        looked(listOf(DisplayDesk.tv.copy(x = 0, primary = true)))
        rule.onNodeWithTag("profile_preview").assertIsDisplayed()
        assertTrue(sent<SetDisplayConfigMessage>().isEmpty())
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("profile_preview").assertIsDisplayed()
        // F-04: Cancelling a Controls -> Presets preview returns straight to Controls!
        press("profile_preview_cancel")
        rule.onNodeWithTag("controls_sheet").assertIsDisplayed()
        tap("controls_desktop")
        looked(profiles = listOf(DisplayDesk.all))
        rule.onNodeWithTag("profile_preview").assertDoesNotExist()
        rule.onNodeWithTag("profiles_no_desktop").assertExists()
        shoot("profiles-no-desktop")
        tap("profile_new")
        assertEquals("Desktop", rule.onNodeWithTag("profile_name").fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun aPcThatCannotTellOrDoesNotKnowProfiles() {
        press("btn_controls")
        tap("controls_displays")
        says("display_profiles", "Asking the PC…")
        val asked = sent<DisplaySetupGetMessage>().last().requestId
        receive(DisplaySetupMessage(asked, false))
        says("display_profiles", "The PC can’t read its displays now")
        rule.onNodeWithTag("display_off").assertDoesNotExist()
        tap("display_profiles")
        rule.onNodeWithTag("profiles_loading").assertExists() // opening it asks again
        receive(DisplaySetupMessage(sent<DisplaySetupGetMessage>().last().requestId, false))
        rule.onNodeWithTag("profile_new").assertDoesNotExist()
        shoot("profiles-unavailable")
        tap("profiles_refresh")
        looked()
        target("profile_new")
        press("profiles_close")

        rule.runOnIdle {
            link.mockDisplaySetup = false
            link.mockSessionId = "older"
            link.connect("10.0.0.2", 9876, null)
        }
        rule.waitForIdle()
        receive(DisplayDesk.displays(desk))
        link.clearSentMessages()
        press("btn_controls")
        rule.onNodeWithTag("controls_desktop").assertDoesNotExist()
        tap("controls_displays")
        rule.onNodeWithTag("display_profiles").assertDoesNotExist()
        rule.onNodeWithTag("display_off").assertDoesNotExist()
        rule.onNodeWithTag("display_extend_all").performScrollTo().assertIsEnabled()
        assertTrue(sent<DisplaySetupGetMessage>().isEmpty())
    }
}
