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

/** The Windows page of docs/mockups/pcremote-m9-interactive.html with the windows that the prototype shows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h838dp-xhdpi")
class WindowListScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val link = LoopbackMockTransport(mockHostname = "LIVING-ROOM-PC", mockAuthRequired = true, mockPower = PowerAction.entries,
        mockDesk = true, mockTurns = Turns(), mockWindowList = true)
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var model: RemoteViewModel

    private val main = DisplayInfo("main", "Philips 27E1N1800A", 0, 0, 3840, 2160, 1.75, 60.0, true, true, "Main", true, 100)
    private val side = DisplayInfo("side", "Samsung S24F350", 3840, 0, 1920, 1080, 1.0, 60.0, nickname = "Bal", canRename = true)
    private val tv = DisplayInfo("tv", "TCL 55C6K Google TV", 5760, 0, 3840, 2160, 3.0, 30.0, nickname = "TCL TV", canRename = true)
    private val windows = listOf(
        ListedWindow("w1", "Brave", "maximized", 1, "main", true, "a2", "Intervallumbecslések · YouTube"),
        ListedWindow("w2", "Brave", "normal", 2, "main", iconKey = "a2", title = "Harbour timelapse at dusk"),
        ListedWindow("w3", "File Explorer", "normal", displayId = "main", iconKey = "a6", title = "Downloads"),
        ListedWindow("w4", "Spotify", "minimized", displayId = "side", iconKey = "a4", title = "Late Lights"),
        ListedWindow("w5", "Notepad", "normal", displayId = "side", title = "Weekend notes.txt"),
    )

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2", savedPin = "1234"))) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        model = ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        receive(DisplaysMessage(true, listOf(main, side, tv)))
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

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot("windows-$name") }

    private fun open(number: Int? = 1) {
        press("btn_controls")
        rule.onNodeWithTag("controls_windows").performScrollTo()
        press("controls_windows")
        receive(WindowsStateMessage(sent<WindowsGetMessage>().last().requestId, DeskWindow("Brave", "main", "a2", number)))
    }

    private fun answer(list: List<ListedWindow> = windows, partial: Boolean = false) {
        receive(WindowListMessage(true, list, sent<WindowListGetMessage>().last().requestId, "ok", partial))
        val looks = mapOf("a2" to ("B" to 0xFFF26B21), "a4" to ("S" to 0xFF1DB954), "a6" to ("E" to 0xFF2A9FD4))
        var done = 0
        while (done < sent<IconGetMessage>().size) {
            val ask = sent<IconGetMessage>()[done++]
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

    private fun byDisplay(list: List<ListedWindow> = windows, partial: Boolean = false) {
        press("windows_by_display")
        answer(list, partial)
    }

    private fun refresh() {
        rule.onNodeWithTag("windows_refresh").performScrollTo()
        press("windows_refresh")
    }

    private fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun bothViewsAsInThePrototype() {
        open()
        answer()
        rule.onNodeWithTag("windows_active").assertIsSelected()
        rule.onNodeWithTag("windows_front").assertTextContains("Brave · Window 1").assertTextContains("1 · Main")
        rule.onNodeWithTag("windows_refresh").assertDoesNotExist()
        rule.onNodeWithTag("windows_to_side").assertTextContains("2 · Bal")
        shoot("active")

        byDisplay()
        rule.onNodeWithTag("windows_group_main").assertTextEquals("1 · Main", "3")
        rule.onNodeWithTag("windows_group_tv").assertTextEquals("3 · TCL TV", "0")
        rule.onNodeWithTag("windows_group_unknown").assertDoesNotExist()
        rule.onNodeWithTag("window_w1").assertTextEquals("Brave · Window 1", "Intervallumbecslések · YouTube", "Maximized", "In front")
        rule.onNodeWithTag("window_w4").assertTextEquals("Spotify", "Late Lights", "Last display · Minimized")
        assertTrue(top("windows_group_main") < top("window_w1") && top("window_w3") < top("windows_group_side"))
        shoot("titles-0")
        rule.onNodeWithTag("windows_displays").performScrollTo()
        shoot("titles-1")

        refresh()
        answer(windows.map { it.copy(title = null) })
        rule.onNodeWithTag("window_w1").assertTextEquals("Brave · Window 1", "Maximized", "In front")
        shoot("plain")
        assertTrue(sent<WindowMoveMessage>().isEmpty() && sent<KeyMessage>().isEmpty())
    }

    @Test
    fun whatIsMissingOrUnknownIsSaid() {
        open(null)
        rule.onNodeWithTag("windows_front").assertTextContains("Brave")
        press("windows_by_display")
        rule.onNodeWithTag("windows_list_loading").assertExists()
        answer(windows.filter { it.displayId != "side" }.map { it.copy(title = null) }, partial = true)
        rule.onNodeWithTag("windows_partial").assertExists()
        rule.onNodeWithTag("windows_group_side").assertTextEquals("2 · Bal", "Incomplete")
        rule.onNodeWithTag("windows_group_side_empty").assertTextEquals("Could not read this display.")
        shoot("partial")

        refresh()
        answer(windows.map { it.copy(title = null, displayId = it.displayId.takeIf { _ -> it.ref != "w2" }) })
        rule.onNodeWithTag("windows_partial").assertDoesNotExist()
        rule.onNodeWithTag("windows_group_main").assertTextEquals("1 · Main", "2")
        rule.onNodeWithTag("windows_group_unknown").assertTextEquals("Unknown display", "1")
        rule.onNodeWithTag("windows_group_tv_empty").assertTextEquals("No open windows.")
        assertTrue(top("window_w2") > top("windows_group_unknown"))
        rule.onNodeWithTag("windows_displays").performScrollTo()
        shoot("unknown")

        refresh()
        receive(WindowListMessage(true, requestId = sent<WindowListGetMessage>().last().requestId, result = "failed"))
        rule.onNodeWithTag("windows_list_problem").assertExists()
        rule.onNodeWithTag("window_w1").assertDoesNotExist()
        rule.onNodeWithTag("windows_group_main").assertDoesNotExist() // it doesn't claim that nothing is open
    }

    @Test
    fun withoutPermissionThereIsOnlyThePageAsBefore() {
        open()
        byDisplay()
        receive(WindowListMessage(false))
        rule.onNodeWithTag("windows_views").assertDoesNotExist()
        rule.onNodeWithTag("window_w1").assertDoesNotExist()
        rule.onNodeWithTag("windows_front").assertTextContains("Brave")
        shoot("off")
        receive(WindowListMessage(true)) // the chosen view comes back with a new list
        answer(emptyList())
        rule.onNodeWithTag("windows_group_main").assertTextEquals("1 · Main", "0")
    }

    @Test
    fun lookingWorksWhileTheOtherPhoneIsInControl() {
        open()
        link.simulateTurn(true)
        rule.waitForIdle()
        rule.onNodeWithTag("windows_to_side").assertIsNotEnabled()
        press("windows_by_display")
        answer()
        rule.onNodeWithTag("windows_refresh").assertIsEnabled()
        refresh()
        answer()
        rule.onNodeWithTag("window_w5").assertExists()
        rule.onNodeWithTag("windows_displays").assertIsEnabled()
    }

    @Test
    fun aLongListScrollsAndSurvivesRotation() {
        open()
        val many = List(64) { ListedWindow("m$it", "A program with quite a long name $it", if (it % 3 == 0) "minimized" else "normal", it + 1,
            if (it < 40) "main" else "tv", it == 7, title = "A title that is much longer than the row is wide, and so it has to end somewhere") }
        byDisplay(many)
        rule.onNodeWithTag("window_m63").performScrollTo().assertIsDisplayed()
        shoot("long")
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("windows_by_display").assertIsSelected()
        rule.onNodeWithTag("window_m0").assertExists()
        rule.onNodeWithTag("windows_refresh").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun small() {
        open()
        byDisplay()
        shoot("320")
        rule.onNodeWithTag("windows_displays").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w838dp-h412dp-land-xhdpi")
    fun landscape() {
        open()
        byDisplay()
        shoot("land")
        rule.onNodeWithTag("windows_displays").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h838dp-xhdpi", fontScale = 2f)
    fun doubleText() {
        open()
        byDisplay()
        shoot("font2")
        rule.onNodeWithTag("windows_displays").performScrollTo().assertIsDisplayed()
        shoot("font2-1")
    }
}
