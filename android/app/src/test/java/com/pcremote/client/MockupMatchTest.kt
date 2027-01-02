package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import java.io.ByteArrayOutputStream
import java.util.Base64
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

/** The screens of docs/mockups/pcremote-m8-interactive.html, with what the PC tells for them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h838dp-xhdpi")
class MockupMatchTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val pc = "DESKTOP-EJ70I1V"
    private val link = LoopbackMockTransport(mockHostname = pc, mockPower = PowerAction.entries, mockTimer = TimerAction.entries,
        mockApps = true, mockDisplaySetup = true, mockDesk = true)
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var model: RemoteViewModel

    private val main = DisplayInfo("main", "Philips 27E1N1800A", 0, 0, 3840, 2160, 1.75, 60.0, true, true, "Main", true, 100)
    private val side = DisplayInfo("side", "Samsung S24F350", 3840, 0, 1920, 1080, 1.0, 60.0, nickname = "Bal", canRename = true)
    private val tv = DisplayInfo("tv", "TCL 55C6K Google TV", 5760, 0, 3840, 2160, 3.0, 30.0, nickname = "TCL TV", canRename = true)
    private val apps = listOf(
        AppInfo("yt", "YouTube", "browser", true, false, "a1"),
        AppInfo("brave", "Brave", "browser", true, true, "a2", "main"),
        AppInfo("vlc", "VLC", "player", true, false, "a3"),
        AppInfo("spotify", "Spotify", "sound", true, false, "a4"),
        AppInfo("code", "VS Code", "editor", true, true, "a5", "side"),
        AppInfo("calc", "Calculator", "calculator", true, null),
    )

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RemoteViewModel(link,
            InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", favorites = mapOf(pc to listOf("yt", "brave", "vlc", "spotify"))))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        model = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        receive(DisplaysMessage(true, listOf(main, side, tv)))
        receive(TimerStateMessage(actions = listOf("sleep", "shutdown", "hibernate")))
        receive(AppsStateMessage(true, apps))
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

    private inline fun <reified T : ClientMessage> sent() = link.getSentMessages().filterIsInstance<T>()

    private fun picture(letter: String, color: Long): String {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(bitmap).apply {
            drawRoundRect(4f, 4f, 92f, 92f, 24f, 24f, paint.apply { this.color = color.toInt() })
            drawText(letter, 48f, 68f, paint.apply { this.color = -1; textSize = 56f; textAlign = Paint.Align.CENTER })
        }
        return Base64.getEncoder().encodeToString(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    private fun sendIcons() {
        val looks = mapOf("a1" to ("Y" to 0xFFE02F2F), "a2" to ("B" to 0xFFF26B21), "a3" to ("V" to 0xFFFF8800),
            "a4" to ("S" to 0xFF1DB954), "a5" to ("C" to 0xFF2A7FD4))
        var done = 0
        while (done < sent<IconGetMessage>().size) { // each answer lets it ask for the next one
            val ask = sent<IconGetMessage>()[done++]
            val (letter, color) = looks.getValue(ask.key)
            receive(IconMessage(ask.requestId, ask.key, picture(letter, color)))
        }
    }

    private fun answerSetup(on: List<DisplayInfo> = listOf(main, side, tv)) {
        val ask = sent<DisplaySetupGetMessage>().last()
        fun profile(id: String, name: String, primary: DisplayInfo, vararg shown: DisplayInfo) = DisplayProfile(id, name, "ready",
            on.map { it.id } == shown.map { it.id }, primary.id, shown.map { ProfilePlace(it.id, it.x, it.y, it.width, it.height) })
        receive(DisplaySetupMessage(ask.requestId, true, null, "r1", listOf(main, side, tv).map {
            val active = on.any { display -> display.id == it.id }
            DisplayTarget(it.id, it.name, it.nickname, if (active) "active" else "available", it.primary, it.x, it.y, it.width, it.height)
        }, listOf(profile("desktop", "Desktop", main, main, side), profile("cinema", "Cinema", tv, tv),
            profile("all", "All displays", main, main, side, tv))))
    }

    private fun answerWindow(window: DeskWindow? = DeskWindow("Brave", "main", "a2")) =
        receive(WindowsStateMessage(sent<WindowsGetMessage>().last().requestId, window))

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo()
        press(tag)
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot("match-$name") }

    private fun shootDialog(name: String) = rule.runOnIdle { saveScreenshot(ShadowDialog.getLatestDialog().window!!.decorView, "match-$name") }

    /** The top of a page, then its end. */
    private fun shootPage(name: String, last: String) {
        shoot("$name-0")
        rule.onNodeWithTag(last).performScrollTo()
        shoot("$name-1")
    }

    @Test
    fun appsShowTheirOwnIcons() {
        // Each picture is asked for once, however often the list comes, and two at a time.
        receive(AppsStateMessage(true, apps))
        assertEquals(listOf("a1", "a2"), sent<IconGetMessage>().map { it.key })
        press("btn_controls")
        rule.onAllNodesWithTag("picture_a2", useUnmergedTree = true).assertCountEquals(0)
        sendIcons()
        assertEquals(listOf("a1", "a2", "a3", "a4", "a5"), sent<IconGetMessage>().map { it.key })
        rule.onAllNodesWithTag("picture_a2", useUnmergedTree = true).assertCountEquals(1)
        shoot("controls-0")
        rule.onNodeWithTag("controls_settings").performScrollTo()
        shoot("controls-1")
        tap("controls_apps")
        rule.onNodeWithTag("app_brave").assertTextContains("Running · Main")
        rule.onNodeWithTag("app_vlc").assertTextContains("Launch")
        shootPage("apps", "apps_hint")
        tap("apps_favorites")
        shootPage("favorites", "favorites_full")
        // Broken data leaves the simple icon in place.
        receive(IconMessage("x", "a2", "no picture"))
        rule.onAllNodesWithTag("picture_a2", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun connectToPcForgetsAfterAskingAndSurvivesRotation() {
        press("connection_status_badge")
        shootDialog("connect")
        tap("remote_access")
        shootDialog("remote")
        rule.runOnIdle { (ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithTag("btn_forget").performScrollTo() // Back leaves the page, not the panel
        press("btn_forget")
        shootDialog("forget")
        controller.recreate()
        rule.waitForIdle()
        assertTrue(model.uiState.value.connectionState is com.pcremote.client.data.transport.ConnectionState.Connected)
        press("forget_confirm")
        rule.onNodeWithTag("btn_forget").assertDoesNotExist()
        // F-03: With no saved PC remaining, Connect to PC promotes Nearby PCs to the top cleanly.
        rule.onNodeWithTag("btn_rescan").assertExists()
        press("close_connection")
        rule.onNodeWithTag("connection_status_badge").assertExists()
        assertTrue(model.uiState.value.saved.isEmpty())
    }

    /** Only a PC that knows which window it is can place one. Then the phone never moves what is in front instead. */
    @Test
    fun aPcWithoutWindowActionsOffersNoDestination() {
        press("btn_controls")
        tap("controls_apps")
        rule.onNodeWithTag("apps_display").assertDoesNotExist()
        tap("app_brave")
        assertEquals(AppLaunchMessage(sent<AppLaunchMessage>().last().requestId, "brave"), sent<AppLaunchMessage>().single())
        receive(AppResultMessage(sent<AppLaunchMessage>().last().requestId, "brave", "focused"))
        assertTrue(sent<WindowMoveMessage>().isEmpty())
    }

    @Test
    fun windowsPageFollowsTheWindowInFront() {
        sendIcons()
        press("btn_controls")
        assertTrue(sent<WindowsGetMessage>().isEmpty())
        tap("controls_windows")
        rule.onNodeWithTag("windows_front").assertTextContains("Asking the PC…")
        answerWindow()
        rule.onNodeWithTag("windows_front").assertTextContains("Brave").assertTextContains("1 · Main")
        shootPage("windows", "windows_displays")

        // It asks again while the page is open, and never moves by itself.
        val asked = sent<WindowsGetMessage>().size
        rule.mainClock.advanceTimeBy(5_000)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertTrue(sent<WindowsGetMessage>().size > asked)
        assertTrue(sent<WindowMoveMessage>().isEmpty())

        tap("windows_to_tv")
        val move = sent<WindowMoveMessage>().single()
        assertEquals("tv" to null, move.displayId to move.fromDisplayId)
        rule.onNodeWithTag("windows_to_side").assertIsNotEnabled()
        receive(WindowsStateMessage(move.requestId, DeskWindow("Brave", "tv", "a2"), "ok"))
        rule.onNodeWithTag("windows_to_tv").assertIsNotEnabled()
        tap("windows_recover")
        val back = sent<WindowMoveMessage>().last()
        assertEquals("main" to "tv", back.displayId to back.fromDisplayId)
        receive(WindowsStateMessage(back.requestId, null, "no_window"))
        rule.onNodeWithTag("windows_problem").assertTextContains("No window to move", substring = true)
        // Another answer to nobody's question changes nothing.
        receive(WindowsStateMessage("other", DeskWindow("Other")))
        rule.onNodeWithTag("windows_front").assertTextContains("Desktop")

        press("controls_back")
        val quiet = sent<WindowsGetMessage>().size
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertEquals(quiet, sent<WindowsGetMessage>().size)
    }

    @Test
    fun theCursorIsShownWhereThePcSaysItIs() {
        receive(CursorMessage(10, 10)) // nobody asked
        assertEquals(null, model.cursor.value)
        assertTrue(sent<CursorWatchMessage>().isEmpty())
        rule.onNodeWithTag("touchpad_surface").performTouchInput { down(center) }
        rule.waitForIdle()
        assertEquals(listOf(true), sent<CursorWatchMessage>().map { it.on })
        receive(CursorMessage(1900, 500))
        shoot("pointer")
        rule.onNodeWithTag("touchpad_surface").performTouchInput { up() }
        rule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertEquals(listOf(true, false), sent<CursorWatchMessage>().map { it.on })
        assertEquals(null, model.cursor.value)

        press("btn_displays")
        assertEquals(true, sent<CursorWatchMessage>().last().on)
        receive(CursorMessage(1200, 900))
        answerSetup()
        shootPage("displays", "display_layout_toggle")
        // The live cursor says it is on another display before the list does.
        receive(CursorMessage(6000, 100))
        rule.onNodeWithTag("display_row_2").assertIsSelected()
        rule.onNodeWithTag("display_row_status_2", useUnmergedTree = true).assertTextEquals("Cursor here")
        press("display_close")
        assertEquals(false, sent<CursorWatchMessage>().last().on)
    }

    @Test
    fun singleDisplayWithNoBrightnessProvider() {
        val laptop = main.copy(name = "Laptop", nickname = null, brightness = null)
        receive(DisplaysMessage(true, listOf(laptop)))
        press("btn_displays")
        receive(DisplaysMessage(true, listOf(laptop)))
        answerSetup(listOf(laptop))
        rule.onNodeWithTag("display_map").assertIsDisplayed()
        rule.onNodeWithTag("slider_brightness_0").assertDoesNotExist()
        shoot("single-display")
    }

    @Test
    fun displaysThatAreOff() {
        receive(DisplaysMessage(true, listOf(main, side)))
        press("btn_displays")
        receive(DisplaysMessage(true, listOf(main, side)))
        answerSetup(listOf(main, side))
        shoot("displays2-0")
        rule.onNodeWithTag("display_layout_toggle").performScrollTo()
        shoot("displays2-1")
        tap("display_profiles")
        shoot("profiles-0")
        rule.onNodeWithTag("profile_desktop").performScrollTo().assertIsSelected()
        tap("profile_cinema")
        shootDialog("profile-ask")
    }

    @Test
    fun sleepTimer() {
        press("btn_controls")
        // F-07*: Sleep timer is directly on Controls HOME (no redundant Power & timer sub-page).
        tap("controls_timer")
        shoot("timer-0")
        rule.onNodeWithTag("timer_preset_30_min").assertIsSelected()
        tap("timer_review")
        shootDialog("timer-ask")
        press("timer_start_confirm")
        val set = sent<TimerSetMessage>().single()
        assertEquals(1800, set.seconds)
        receive(TimerStateMessage(actions = listOf("sleep", "shutdown", "hibernate"), requestId = set.requestId, result = "ok",
            timer = TimerInfo("t", 1, "running", "sleep", 1800, 1_799_500)))
        shoot("timer-running-0")
        press("controls_back")
        shoot("controls-timer-0")
        press("controls_close")
        press("btn_power")
        shoot("power-menu")
    }

    @Test
    fun goodNightConfirmsDirectlyWithCustomizeEscapeHatch() {
        press("btn_controls")
        tap("controls_good_night")
        // F-07: Good Night jumps directly to confirmation dialog with a customize escape hatch.
        rule.onNodeWithTag("good_night_dialog").assertIsDisplayed()
        assertTrue(sent<TimerSetMessage>().isEmpty())
        press("good_night_customize")
        rule.onNodeWithTag("timer_action").assertContentDescriptionEquals("Action, Sleep")
        rule.onNodeWithTag("timer_preset_30_min").assertIsSelected()
        assertTrue(sent<TimerSetMessage>().isEmpty())
    }

    @Test
    fun settings() {
        press("btn_controls")
        tap("controls_settings")
        shootDialogOrActivity("settings-0")
        rule.onNodeWithTag("popup_mode_picker").performScrollTo()
        shootDialogOrActivity("settings-1")
        rule.onNodeWithTag("btn_connect").performScrollTo()
        shootDialogOrActivity("settings-2")
        tap("switch_auto_enter")
        assertEquals(false, model.uiState.value.autoEnter)
        tap("switch_live_preview")
        assertEquals(false, model.uiState.value.livePreview)
        tap("btn_quick_buttons")
        shootDialogOrActivity("quick-0")
        tap("last_button_zoom")
        press("settings_back")
        tap("btn_shortcuts")
        shootDialogOrActivity("shortcuts-0")
        press("settings_back")
        rule.onNodeWithTag("btn_quick_buttons").performScrollTo().assertTextContains("Zoom 2×")
    }

    @Test
    fun mediaAndKeyboard() {
        receive(MediaStateMessage(true, listOf(MediaSessionInfo("m", "Brave", "Matematikai statisztika gyakorlat - Intervallumbecslések (1. rész)",
            "Tibor Tómács", "playing", 769.0, 1258.0, true, true, true, true, true, 80, false, true, true, "main", "Main")), "m"))
        shoot("home")
        press("btn_media")
        shoot("media-0")
        val pad = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithContentDescription("Close").performClick()
        press("btn_keyboard")
        shoot("keyboard")
        val lifted = rule.onNodeWithTag("touchpad_surface").fetchSemanticsNode().boundsInRoot
        val panel = rule.onNodeWithTag("keyboard_sheet").fetchSemanticsNode().boundsInRoot
        assertTrue("$lifted ends above $panel", lifted.bottom < panel.top && pad.top == lifted.top)
    }

    private fun shootDialogOrActivity(name: String) {
        rule.waitForIdle()
        rule.runOnIdle { saveScreenshot(topRoot(), "match-$name") }
    }

    /** The bottom sheet has a window of its own. */
    private fun topRoot(): android.view.View {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST")
        return (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).last()
    }
}
