package com.pcremote.client

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.transport.Turns
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.RemoteViewModel
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.junit.After
import org.junit.Assert.*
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

/** Window details, an app's windows and the Apps page of docs/mockups/pcremote-m9-interactive.html, with its windows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h838dp-xhdpi")
class WindowActionScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVING-ROOM-PC", mockAuthRequired = true, mockPower = PowerAction.entries,
        mockApps = true, mockDesk = true, mockTurns = Turns(), mockWindowList = true, mockWindowActions = true)
    private lateinit var controller: ActivityController<MainActivity>

    private val main = DisplayInfo("main", "Philips 27E1N1800A", 0, 0, 3840, 2160, 1.75, 60.0, true, true, "Main", true, 100)
    private val side = DisplayInfo("side", "Samsung S24F350", 3840, 0, 1920, 1080, 1.0, 60.0, nickname = "Bal", canRename = true)
    private val tv = DisplayInfo("tv", "TCL 55C6K Google TV", 5760, 0, 3840, 2160, 3.0, 30.0, nickname = "TCL TV", canRename = true)
    private val both = listOf("focus", "move", "minimize", "maximize", "close")
    private val large = listOf("focus", "move", "minimize", "restore", "close")
    private val small = listOf("focus", "restore_move", "restore", "close")
    private val w1 = ListedWindow("w1", "Brave", "maximized", 1, "main", true, "a2", "Intervallumbecslések · YouTube", listOf("brave"), large)
    private val w2 = ListedWindow("w2", "Brave", "normal", 2, "main", false, "a2", "Harbour timelapse at dusk", listOf("brave"), both)
    private val w3 = ListedWindow("w3", "File Explorer", "normal", null, "main", false, "a6", "Downloads", emptyList(), both)
    private val w4 = ListedWindow("w4", "Spotify", "minimized", null, "side", false, "a4", "Late Lights", listOf("spotify"), listOf("focus"))
    private val w5 = ListedWindow("w5", "Notepad", "normal", null, "side", title = "Weekend notes.txt", actions = both)
    private val windows = listOf(w1, w2, w3, w4, w5)
    private val apps = listOf(
        AppInfo("yt", "YouTube", "browser", true, false, "a1", canSwitch = true),
        AppInfo("brave", "Brave", "browser", true, true, "a2", canSwitch = true),
        AppInfo("vlc", "VLC", "player", true, false, "a3", canSwitch = true),
        AppInfo("spotify", "Spotify", "sound", true, true, "a4", "side", true),
        AppInfo("sound", "Sound settings", "sound", true),
    )

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234",
                favorites = mapOf("LIVING-ROOM-PC" to listOf("yt", "brave", "vlc", "spotify"))))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        receive(DisplaysMessage(true, listOf(main, side, tv)))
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

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo()
        press(tag)
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot("window-$name") }

    private fun list(rows: List<ListedWindow> = windows, partial: Boolean = false, act: Boolean = true) {
        receive(WindowListMessage(true, rows, sent<WindowListGetMessage>().last().requestId, "ok", partial, act))
        icons()
    }

    private fun result(result: String, window: ListedWindow? = null) =
        receive(WindowResultMessage(sent<WindowActionMessage>().last().requestId, result, window))

    private var drawn = 0

    private fun icons() {
        val looks = mapOf("a1" to ("Y" to 0xFFE02F2F), "a2" to ("B" to 0xFFF26B21), "a3" to ("V" to 0xFFFF8800), "a4" to ("S" to 0xFF1DB954),
            "a6" to ("E" to 0xFF2A9FD4))
        while (drawn < sent<IconGetMessage>().size) {
            val ask = sent<IconGetMessage>()[drawn++]
            val (letter, color) = looks.getValue(ask.key)
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            Canvas(bitmap).apply {
                drawRoundRect(4f, 4f, 92f, 92f, 24f, 24f, paint.apply { this.color = color.toInt() })
                drawText(letter, 48f, 68f, paint.apply { this.color = -1; textSize = 56f; textAlign = Paint.Align.CENTER })
            }
            val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            receive(IconMessage(ask.requestId, ask.key, Base64.getEncoder().encodeToString(png)))
        }
    }

    @Test
    fun favoriteChecksCurrentWindowsBeforeTakingAnyAction() {
        press("btn_controls")
        tap("favorite_spotify")
        shoot("favorite-tap")
        rule.onNodeWithText("Choose a window").assertDoesNotExist()
        assertTrue(sent<AppLaunchMessage>().isEmpty())
        assertEquals("spotify", sent<WindowListGetMessage>().single().appId)
        list(listOf(w4))
        assertEquals("w4", sent<WindowListGetMessage>().last().ref)
        list(listOf(w4))
        rule.onNodeWithText("Window details").assertExists()
        shoot("favorite-single")
        press("controls_back")
        tap("favorite_brave")
        val tvWindow = w2.copy(displayId = "tv")
        list(listOf(w1, tvWindow))
        shoot("favorite-two")
        details(tvWindow)
        assertEquals("w2", sent<WindowListGetMessage>().last().ref)
        rule.onNodeWithText("Window details").assertExists()
        press("controls_back")
        list(listOf(w1, tvWindow))
        rule.onNodeWithTag("window_w1").assertExists()
        press("controls_back")
        assertTrue(sent<WindowActionMessage>().isEmpty())
        assertTrue(sent<AppLaunchMessage>().isEmpty())
        tap("favorite_vlc")
        list(emptyList())
        assertEquals("vlc", sent<AppLaunchMessage>().single().id)
        rule.onNodeWithTag("controls_apps").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun favoriteRespectsRunningBadgeAndIgnoresUnmanageableSiblings() {
        press("btn_controls")
        tap("favorite_spotify")
        list(emptyList())
        assertTrue(sent<AppLaunchMessage>().isEmpty())
        rule.onNodeWithTag("controls_apps").assertExists()
        tap("favorite_brave")
        list(listOf(w1.copy(actions = emptyList()), w2))
        assertEquals("w2", sent<WindowListGetMessage>().last().ref)
        list(listOf(w2))
        rule.onNodeWithText("Window details").assertExists()
        shoot("favorite-tiny")
        press("controls_back")
        rule.onNodeWithTag("favorite_brave").assertExists()
    }

    @Test
    fun deniedLookupReturnsToControlsWithoutAnInvisibleBackStep() {
        press("btn_controls")
        tap("favorite_vlc")
        receive(WindowListMessage(false, requestId = sent<WindowListGetMessage>().last().requestId))
        tap("favorite_vlc")
        assertEquals("vlc", sent<AppLaunchMessage>().single().id)
    }

    @Test
    fun canceledOrIncompleteFavoriteLookupNeverLaunches() {
        press("btn_controls")
        tap("favorite_vlc")
        val request = sent<WindowListGetMessage>().single()
        press("controls_back")
        receive(WindowListMessage(true, emptyList(), request.requestId, "ok", canAct = true))
        tap("favorite_vlc")
        list(emptyList(), partial = true)
        rule.onNodeWithTag("windows_partial").assertExists()
        press("windows_refresh")
        list(emptyList())
        assertTrue(sent<AppLaunchMessage>().isEmpty())
    }

    @Test
    fun browserMoreOwnsTheFullMenuAndReturnsToThePad() {
        receive(MediaStateMessage(true, browserRef = "0123456789abcdef"))
        press("btn_controls")
        shoot("browser-home")
        rule.onNodeWithTag("controls_browser").assertDoesNotExist()
        press("controls_close")
        press("browser_more")
        for (action in com.pcremote.client.data.BrowserAction.entries) {
            rule.onNodeWithTag("panel_" + action.wire).performScrollTo().assertIsEnabled()
        }
        press("controls_back")
        rule.onNodeWithTag("controls_sheet").assertDoesNotExist()
    }

    private fun byDisplay() {
        press("btn_controls")
        tap("controls_windows")
        press("windows_by_display")
        list()
    }

    private fun details(window: ListedWindow, act: Boolean = true) {
        tap("window_${window.ref}")
        list(listOf(window), act = act)
    }

    private fun openApps(rows: List<ListedWindow> = windows) {
        press("btn_controls")
        tap("controls_apps")
        receive(AppsStateMessage(true, apps))
        list(rows)
    }

    private fun target(tag: String) = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    private fun walkThrough(size: String) {
        openApps()
        for (app in apps) target("app_${app.id}")
        target("app_windows_brave")
        rule.onNodeWithTag("apps_display").performScrollTo()
        shoot("apps$size")
        tap("app_windows_brave")
        list(listOf(w1, w2))
        target("window_w1")
        target("window_w2")
        target("windows_refresh")
        shoot("picker$size")
        details(w2)
        target("window_focus")
        target("window_to_side")
        target("window_to_tv")
        rule.onNodeWithTag("window_details").performScrollTo()
        shoot("details$size")
        target("window_minimize")
        target("window_maximize")
        target("window_close")
        shoot("actions$size")
        press("window_close")
        target("window_close_cancel")
        target("window_close_confirm")
        rule.runOnIdle { saveScreenshot(ShadowDialog.getLatestDialog().window!!.decorView, "window-question$size") }
        rule.onNodeWithText("Close Brave · Window 2?").assertExists()
        rule.onNodeWithText("The app may ask you to save changes on the PC.", substring = true).assertExists()
        press("window_close_cancel")
        assertTrue(sent<WindowActionMessage>().isEmpty())
    }

    @Test fun usual() = walkThrough("")

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun small() = walkThrough("-320")

    @Test @Config(qualifiers = "w838dp-h412dp-land-xhdpi")
    fun landscape() = walkThrough("-land")

    @Test @Config(qualifiers = "w412dp-h838dp-xhdpi", fontScale = 2f)
    fun doubleText() = walkThrough("-font2")

    @Test
    fun resizeThenMoveAndConfirmOnlyTheCurrentWindow() {
        byDisplay()
        details(w2)
        rule.onNodeWithTag("window_restore").assertDoesNotExist()
        tap("window_maximize")
        rule.onNodeWithTag("window_close").assertIsNotEnabled()
        result("ok", w2.copy(ref = "large", state = "maximized", actions = large))
        rule.onNodeWithTag("window_maximize").assertDoesNotExist()
        target("window_restore")
        shoot("large")
        tap("window_minimize")
        result("ok", w2.copy(ref = "mini", state = "minimized", actions = small))
        rule.onNodeWithTag("window_minimize").assertDoesNotExist()
        rule.onNodeWithTag("window_maximize").assertDoesNotExist()
        rule.onNodeWithContentDescription("Restore and move to").assertExists()
        target("window_restore")
        shoot("mini")
        tap("window_to_tv")
        result("ok", w2.copy(ref = "there", displayId = "tv", state = "maximized", actions = large))
        tap("window_restore")
        result("ok", w2.copy(ref = "normal", displayId = "tv"))
        tap("window_close")
        rule.onNodeWithText("Close Brave · Window 2?").assertIsDisplayed()
        rule.onNodeWithText("3 · TCL TV · Normal\n\nThe app may ask you to save changes on the PC.").assertIsDisplayed()
        press("window_close_confirm")
        rule.onNodeWithTag("window_close_dialog").assertDoesNotExist()
        result("requested")
        rule.onNodeWithTag("window_details").assertDoesNotExist()
        rule.onNodeWithText("Close requested", substring = true).assertExists()
        assertEquals(listOf("w2" to "maximize", "large" to "minimize", "mini" to "restore_move", "there" to "restore", "normal" to "close"),
            sent<WindowActionMessage>().map { it.ref to it.action })
    }

    @Test
    fun takeoverDismissesTheQuestionAndAnOldPcOffersNoSizeOrClose() {
        byDisplay()
        details(w2)
        tap("window_close")
        link.simulateTurn(true)
        rule.waitForIdle()
        rule.onNodeWithTag("window_close_dialog").assertDoesNotExist()
        rule.onNodeWithTag("window_close").assertIsNotEnabled()
        link.simulateTurn(false)
        rule.waitForIdle()
        rule.onNodeWithTag("window_close_dialog").assertDoesNotExist()
        press("controls_back")
        val old = w2.copy(actions = listOf("focus", "move"))
        list(listOf(old))
        details(old)
        target("window_to_tv")
        rule.onNodeWithTag("window_minimize").assertDoesNotExist()
        rule.onNodeWithTag("window_close").assertDoesNotExist()
        assertTrue(sent<WindowActionMessage>().isEmpty())
    }

    @Test
    fun aWindowIsMovedAndBroughtForwardFromItsPage() {
        byDisplay()
        shoot("list")
        details(w2)
        rule.onNodeWithTag("window_details").assertTextEquals("Brave · Window 2", "Harbour timelapse at dusk", "1 · Main · Normal")
        rule.onNodeWithTag("window_to_main").assertDoesNotExist()
        rule.onNodeWithTag("window_to_tv").assertTextContains("3 · TCL TV")
        press("window_to_tv")
        rule.onNodeWithTag("window_focus").assertIsNotEnabled() // one at a time
        rule.onNodeWithTag("window_to_side").assertIsNotEnabled()
        result("ok", w2.copy(ref = "n1", displayId = "tv"))
        rule.onNodeWithText("Moved to TCL TV · Normal").assertExists()
        rule.onNodeWithTag("window_details").assertTextEquals("Brave · Window 2", "Harbour timelapse at dusk", "3 · TCL TV · Normal")
        rule.onNodeWithTag("window_to_main").assertIsEnabled()
        shoot("moved")
        press("window_focus")
        result("ok", w2.copy(ref = "n2", displayId = "tv", front = true))
        rule.onNodeWithTag("window_details").assertTextContains("In front")
        rule.onNodeWithTag("window_focus").assertIsNotEnabled()
        assertEquals(listOf("w2" to "move", "n1" to "focus"), sent<WindowActionMessage>().map { it.ref to it.action })
        press("controls_back")
        rule.onNodeWithTag("window_n2").assertExists() // the list is there at once
        list(listOf(w1.copy(front = false), w2.copy(ref = "x2", displayId = "tv", front = true), w3))
        rule.onNodeWithTag("windows_group_tv").assertTextEquals("3 · TCL TV", "1")
    }

    @Test
    fun whatCannotBeDoneIsNotOffered() {
        byDisplay()
        details(w4)
        rule.onNodeWithTag("window_details").assertTextContains("Last display · 2 · Bal · Minimized")
        rule.onNodeWithTag("window_minimized").assertExists()
        rule.onNodeWithTag("window_to_main").assertDoesNotExist()
        rule.onNodeWithTag("window_focus").assertIsEnabled()
        shoot("minimized")
        press("controls_back")
        list()
        val full = w1.copy(state = "fullscreen", actions = listOf("focus"))
        details(w1.copy(ref = "w1"))
        press("controls_back")
        list(listOf(full, w2))
        details(full)
        rule.onNodeWithTag("window_full").assertExists()
        rule.onNodeWithTag("window_to_tv").assertDoesNotExist()
        shoot("fullscreen")
        press("controls_back")
        val nowhere = w2.copy(displayId = null, actions = emptyList())
        list(listOf(nowhere, w5.copy(actions = emptyList())))
        details(nowhere)
        rule.onNodeWithTag("window_barrier").assertTextContains("Display unknown", substring = true)
        rule.onNodeWithTag("window_focus").assertDoesNotExist()
        shoot("unknown")
        press("controls_back")
        list(listOf(w5.copy(actions = emptyList())))
        details(w5.copy(actions = emptyList()))
        rule.onNodeWithTag("window_barrier").assertTextContains("does not allow", substring = true)
        shoot("restricted")
        press("controls_back")
        list()
        details(w5.copy(actions = emptyList()), act = false)
        rule.onNodeWithTag("window_barrier").assertTextContains("View only", substring = true)
        shoot("view-only")
        press("controls_back")
        // One display has nowhere to move it to.
        receive(DisplaysMessage(true, listOf(main)))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        list()
        details(w2)
        rule.onNodeWithTag("window_focus").assertIsEnabled()
        rule.onNodeWithTag("window_to_main").assertDoesNotExist()
        target("window_maximize")
        target("window_close")
        shoot("one-display")
        assertTrue(sent<WindowActionMessage>().isEmpty())
    }

    @Test
    fun aRefusedFocusSaysSoOnTheList() {
        openApps()
        tap("app_windows_brave")
        list(listOf(w1, w2))
        details(w2)
        press("window_focus")
        result("denied", w2.copy(ref = "n1"))
        rule.onNodeWithText("Windows denied focus. Choose a window again.").assertExists()
        rule.onNodeWithTag("window_details").assertDoesNotExist()
        rule.onNodeWithTag("window_w1").assertExists()
        shoot("denied")
        assertEquals(1, sent<WindowActionMessage>().size)
    }

    @Test
    fun theAppsRowSwitchesAndItsButtonManages() {
        openApps()
        rule.onNodeWithTag("app_brave").assertTextContains("2 windows · Choose one")
        rule.onNodeWithTag("app_spotify").assertTextContains("Running · Bal")
        rule.onNodeWithTag("app_windows_brave").assertContentDescriptionEquals("Brave, manage 2 windows")
        rule.onNodeWithTag("app_windows_spotify").assertContentDescriptionEquals("Spotify, manage 1 window")
        rule.onNodeWithTag("app_windows_yt").assertDoesNotExist()
        tap("apps_display")
        rule.onNodeWithText("3 · TCL TV").performClick()
        tap("app_spotify") // its only window: switched to and placed, never started
        val launch = sent<AppLaunchMessage>().single()
        assertEquals(AppLaunchMessage(launch.requestId, "spotify", false, "tv"), launch)
        receive(AppResultMessage(launch.requestId, "spotify", "closed"))
        rule.onNodeWithTag("app_problem").assertTextContains("Nothing launched", substring = true)
        receive(AppsStateMessage(true, apps))
        list(windows - w4)
        rule.onNodeWithTag("app_problem").performScrollTo()
        shoot("closed")
        tap("app_brave") // which one?
        list(listOf(w1, w2))
        rule.onNodeWithTag("window_w2").assertTextEquals("Brave · Window 2", "Harbour timelapse at dusk", "1 · Main · Normal")
        press("controls_back")
        list()
        tap("app_windows_spotify")
        list(listOf(w4))
        rule.onNodeWithTag("window_details").assertTextContains("Spotify")
        press("controls_back")
        tap("app_yt") // F-13*: local network launches immediately in one tap (matching Favorites)
        rule.onNodeWithTag("app_launch_dialog").assertDoesNotExist()
        assertEquals(true to "tv", sent<AppLaunchMessage>().last().let { it.start to it.displayId })
        assertEquals(2, sent<AppLaunchMessage>().size)
    }

    @Test
    fun anUncertainMatchIsSaidAndStartsNothing() {
        openApps()
        receive(AppsStateMessage(true, apps.map { if (it.id == "brave") it.copy(running = null) else it }))
        rule.onNodeWithTag("app_brave").assertTextContains("Window match uncertain")
        rule.onNodeWithTag("app_windows_brave").assertContentDescriptionEquals("Refresh Brave windows")
        shoot("uncertain")
        val before = sent<AppsGetMessage>().size
        tap("app_windows_brave")
        assertEquals(before + 1, sent<AppsGetMessage>().size)
        list()
        tap("app_brave")
        assertEquals(false, sent<AppLaunchMessage>().single().start)
        receive(AppResultMessage(sent<AppLaunchMessage>().single().requestId, "brave", "multiple"))
        list(emptyList())
        rule.onNodeWithTag("windows_none").assertExists()
        shoot("none")
    }

    @Test
    fun lookingAtAWindowNeedsNoTurnButActingDoes() {
        byDisplay()
        link.simulateTurn(true)
        rule.waitForIdle()
        details(w2)
        rule.onNodeWithTag("window_focus").assertIsNotEnabled()
        rule.onNodeWithTag("window_to_tv").assertIsNotEnabled()
        press("controls_back")
        rule.onNodeWithTag("windows_group_main").assertExists()
    }

    @Test
    fun backFindsTheListWhereItWas() {
        byDisplay()
        press("windows_refresh")
        val many = List(40) { ListedWindow("m$it", "Program $it", displayId = "main", actions = both) }
        list(many)
        rule.onNodeWithTag("window_m30").performScrollTo()
        val before = rule.onNodeWithTag("window_m30").fetchSemanticsNode().boundsInRoot.top
        details(many[30])
        rule.onNodeWithTag("window_details").assertIsDisplayed() // a new page starts at its top
        press("controls_back")
        assertEquals(before, rule.onNodeWithTag("window_m30").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun rotationKeepsTheSelection() {
        byDisplay()
        details(w2)
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("window_details").assertTextContains("Brave · Window 2")
    }
}
