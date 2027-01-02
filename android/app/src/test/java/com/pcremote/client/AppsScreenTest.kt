package com.pcremote.client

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

/** M8.6 in the real activity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h880dp-xhdpi")
class AppsScreenTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val link = LoopbackMockTransport(mockHostname = "DESKTOP-EJ70I1V", mockPower = PowerAction.entries,
        mockTimer = TimerAction.entries, mockApps = true)
    private lateinit var controller: ActivityController<MainActivity>
    private val saved = InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2",
        favorites = mapOf("DESKTOP-EJ70I1V" to listOf("brave", "code", "calc"))))
    private val five = listOf(
        AppInfo("brave", "Brave", "browser", true, true),
        AppInfo("vlc", "VLC media player", "player", true, false),
        AppInfo("calc", "Calculator", "calculator", true, false),
        AppInfo("code", "PcRemote project in Visual Studio Code", "editor", true, null),
        AppInfo("sound", "Sound settings", "sound", false, null),
    )

    @Suppress("UNCHECKED_CAST")
    private val factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RemoteViewModel(link, saved) { emptyList() } as T
    }

    @Before
    fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).create()
        ViewModelProvider(controller.get(), factory)[RemoteViewModel::class.java]
        controller.start().resume().visible()
        list()
        link.clearSentMessages()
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

    private fun list(apps: List<AppInfo> = five, allowed: Boolean = true) = receive(AppsStateMessage(allowed, apps))

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun press(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun shoot(name: String) = rule.runOnIdle { controller.get().saveScreenshot(name) }

    private fun target(tag: String) = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

    private val launches get() = link.getSentMessages().filterIsInstance<AppLaunchMessage>()

    private fun answer(result: String) = launches.last().let { receive(AppResultMessage(it.requestId, it.id, result)) }

    private fun walkThrough(size: String) {
        press("btn_controls")
        for (id in listOf("brave", "code", "calc")) target("favorite_$id")
        target("controls_apps")
        rule.onNodeWithTag("favorite_brave").performScrollTo()
        shoot("apps-home$size")
        tap("controls_apps")
        for (app in five) target("app_${app.id}")
        rule.onNodeWithTag("apps_favorites").performScrollTo()
        shoot("apps-list$size")
        tap("apps_favorites")
        for (id in listOf("brave", "code", "calc")) for (what in listOf("up", "down", "remove")) target("pin_${what}_$id")
        target("pin_add_vlc")
        rule.onNodeWithTag("pin_brave").performScrollTo()
        shoot("apps-favorites$size")
        press("controls_back")
        press("controls_back")
        rule.onNodeWithTag("controls_apps").assertExists()
        assertTrue(launches.isEmpty())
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
    fun aFavoriteOpensOnTheFirstTapAndOnlyOnce() {
        press("btn_controls")
        tap("favorite_brave")
        tap("favorite_brave")
        rule.onNodeWithTag("favorite_code").assertIsNotEnabled()
        rule.onNodeWithText("Opening…", useUnmergedTree = true).assertExists()
        shoot("apps-opening")
        assertEquals("brave", launches.single().id)
        answer("focused")
        rule.onNodeWithText("Brave is in front on the PC").assertIsDisplayed()
        shoot("apps-opened")
        rule.onNodeWithTag("favorite_code").assertIsEnabled()
        tap("favorite_calc")
        answer("missing")
        rule.onNodeWithTag("app_problem").assertIsDisplayed()
        shoot("apps-problem")
        assertEquals(2, launches.size)
    }

    private fun connectRemote() {
        rule.runOnIdle {
            link.mockSessionId = "remote-session"
            ViewModelProvider(controller.get())[RemoteViewModel::class.java].connectToHost("100.84.0.10", 9876, null)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        rule.waitForIdle()
        list()
        link.clearSentMessages()
    }

    @Test
    fun aStartIsConfirmedAndARunningAppIsNot() {
        // F-13*: Local network launches on 1 tap without a confirmation modal (consistent with Favorites).
        press("btn_controls")
        tap("controls_apps")
        tap("app_vlc")
        rule.onNodeWithTag("app_launch_dialog").assertDoesNotExist()
        assertEquals("vlc", launches.single().id)
        answer("opened")
        tap("app_brave")
        rule.onNodeWithTag("app_launch_dialog").assertDoesNotExist()
        assertEquals("brave", launches.last().id)

        // Tailscale preserves explicit launch confirmation.
        connectRemote()
        press("btn_controls")
        tap("controls_apps")
        tap("app_vlc")
        rule.onNodeWithText("Launch VLC media player?").assertIsDisplayed()
        rule.runOnIdle { saveScreenshot(ShadowDialog.getLatestDialog().window!!.decorView, "apps-confirm") }
        press("app_launch_cancel")
        assertTrue(launches.isEmpty())
        tap("app_vlc")
        list(five.filter { it.id != "vlc" }) // removed on the PC meanwhile
        rule.onNodeWithTag("app_launch_dialog").assertDoesNotExist()
        list()
        rule.onNodeWithTag("app_launch_dialog").assertIsDisplayed()
        press("app_launch_confirm")
        assertEquals("vlc", launches.single().id)
        answer("opened")
        tap("app_brave")
        rule.onNodeWithTag("app_launch_dialog").assertDoesNotExist()
        assertEquals("brave", launches.last().id)
    }

    @Test
    fun favoritesAreAddedMovedAndRemoved() {
        fun pins() = rule.onAllNodes(hasTestTagThat { it.matches(Regex("favorite_.*")) }).fetchSemanticsNodes()
            .map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag].removePrefix("favorite_") }
        press("btn_controls")
        assertEquals(listOf("brave", "code", "calc"), pins())
        tap("controls_apps")
        tap("apps_favorites")
        rule.onNodeWithTag("pin_add_sound").assertDoesNotExist() // the PC doesn't allow that one
        rule.onNodeWithTag("pin_up_brave").assertIsNotEnabled()
        rule.onNodeWithTag("pin_down_calc").assertIsNotEnabled()
        tap("pin_up_calc")
        tap("pin_add_vlc")
        rule.onNodeWithContentDescription("Pinned · 4/4").assertExists()
        tap("pin_remove_code")
        press("controls_back")
        press("controls_back")
        assertEquals(listOf("brave", "calc", "vlc"), pins())
        assertTrue(launches.isEmpty())
    }

    @Test
    fun aFullRowTakesNoFifth() {
        list(five.map { it.copy(pin = true) })
        press("btn_controls")
        tap("controls_apps")
        tap("apps_favorites")
        tap("pin_add_vlc")
        rule.onNodeWithTag("favorites_full").assertExists()
        rule.onNodeWithTag("pin_add_sound").performScrollTo().assertIsNotEnabled()
        shoot("apps-full")
    }

    @Test
    fun aPcThatDoesNotAllowItSaysHow() {
        press("btn_controls")
        tap("controls_apps")
        tap("apps_favorites")
        list(emptyList(), allowed = false) // turned off while the page is open
        rule.onNodeWithTag("controls_apps").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("favorite_brave").assertDoesNotExist()
        tap("controls_apps")
        rule.onNodeWithTag("apps_off").assertIsDisplayed()
        shoot("apps-off")
        link.clearSentMessages()
        tap("apps_refresh")
        assertEquals(1, link.getSentMessages().filterIsInstance<AppsGetMessage>().size)
        list(emptyList())
        rule.onNodeWithTag("apps_empty").assertIsDisplayed()
        shoot("apps-empty")
    }

    @Test
    fun anOlderPcAndALockedOneShowNone() {
        receive(LockStateMessage(true))
        press("btn_controls")
        rule.onNodeWithTag("controls_apps").assertDoesNotExist()
        rule.onNodeWithTag("favorite_brave").assertDoesNotExist()
        press("controls_close")
        rule.runOnIdle {
            link.mockApps = null
            link.mockSessionId = "older"
            link.connect("10.0.0.2", 9876, null)
        }
        rule.waitForIdle()
        press("btn_controls")
        rule.onNodeWithTag("controls_windows").assertExists()
        rule.onNodeWithTag("controls_apps").assertDoesNotExist()
        rule.onNodeWithTag("favorite_brave").assertDoesNotExist()
    }

    @Test
    fun rotationKeepsTheQuestion() {
        // F-13*: Confirmation modal is preserved on Tailscale connections and survives rotation.
        connectRemote()
        press("btn_controls")
        tap("controls_apps")
        tap("app_vlc")
        controller.recreate()
        rule.waitForIdle()
        rule.onNodeWithTag("app_launch_dialog").assertIsDisplayed()
        assertTrue(launches.isEmpty())
    }

    private fun hasTestTagThat(matches: (String) -> Boolean) = SemanticsMatcher("test tag") {
        it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.let(matches) == true
    }
}
