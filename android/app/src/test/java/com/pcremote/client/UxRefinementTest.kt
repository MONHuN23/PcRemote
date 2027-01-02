package com.pcremote.client

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.*
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.update.*
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.*
import com.pcremote.client.ui.apps.AppsPanel
import com.pcremote.client.ui.apps.AppsUiState
import com.pcremote.client.ui.connection.ConnectionSheetContent
import com.pcremote.client.ui.connection.SettingsSheetContent
import com.pcremote.client.ui.connection.UpdateActions
import com.pcremote.client.ui.connection.UpdateSettingsContent
import com.pcremote.client.ui.connection.updateEntryDetail
import com.pcremote.client.ui.controls.ControlsPage
import com.pcremote.client.ui.controls.QuickControlsDock
import com.pcremote.client.ui.display.DisplayPage
import com.pcremote.client.ui.display.DisplaySheet
import com.pcremote.client.ui.keyboard.KeyboardSheet
import com.pcremote.client.ui.keyboard.PcEditPanel
import com.pcremote.client.ui.media.VideoCard
import com.pcremote.client.ui.media.icon
import com.pcremote.client.ui.theme.*
import com.pcremote.client.ui.touchpad.TouchpadScreen
import com.pcremote.client.ui.windows.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class UxRefinementTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun f06_splitDockAnchorsScrollAndFixesGlobalBackForwardFallback() {
        val sent = mutableListOf<ClientMessage>()
        var browser: BrowserSettings? by mutableStateOf(null)
        var browserRef by mutableStateOf("")

        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(393.dp, 200.dp)) {
                        QuickControlsDock(
                            hapticsEnabled = false,
                            isKeyboardOpen = false,
                            onSendMessage = { sent += it; true },
                            onToggleKeyboard = {},
                            connected = true,
                            browser = browser,
                            browserRef = browserRef,
                            onBrowser = {},
                        )
                    }
                }
            }
        }

        val scrollUpBase = rule.onNodeWithTag("btn_scroll_up").fetchSemanticsNode().boundsInRoot
        val scrollDownBase = rule.onNodeWithTag("btn_scroll_down").fetchSemanticsNode().boundsInRoot

        // Switch into active browser focus: scroll group must stay anchored at the exact same X coordinates.
        rule.runOnIdle {
            browser = BrowserSettings(enabled = true, placement = BrowserPlacement.DOCK, automatic = true)
            browserRef = "0123456789abcdef"
        }
        rule.waitForIdle()
        val scrollUpBrowser = rule.onNodeWithTag("btn_scroll_up").fetchSemanticsNode().boundsInRoot
        val scrollDownBrowser = rule.onNodeWithTag("btn_scroll_down").fetchSemanticsNode().boundsInRoot
        assertEquals(scrollUpBase.left, scrollUpBrowser.left, 0.5f)
        assertEquals(scrollUpBase.right, scrollUpBrowser.right, 0.5f)
        assertEquals(scrollDownBase.left, scrollDownBrowser.left, 0.5f)
        assertEquals(scrollDownBase.right, scrollDownBrowser.right, 0.5f)

        // F-06 bug fix: Show automatically = Off outside browser keeps global Back/Forward active!
        rule.runOnIdle {
            browser = BrowserSettings(
                enabled = true,
                placement = BrowserPlacement.DOCK,
                automatic = false,
                quick = listOf(BrowserAction.BACK, BrowserAction.FORWARD, BrowserAction.CLOSE_TAB),
            )
            browserRef = ""
        }
        rule.waitForIdle()
        rule.onNodeWithTag("browser_back").assertIsEnabled().performClick()
        rule.onNodeWithTag("browser_forward").assertIsEnabled().performClick()
        rule.onNodeWithTag("browser_close_tab").assertIsNotEnabled()
        assertEquals(listOf(KeyMessage("browser_back"), KeyMessage("browser_forward")), sent)
    }

    @Test
    fun f02_browserOverlayAndZoomBadgeDoNotCollide() {
        val state = UiState(
            connectionState = ConnectionState.Connected("StudioPC", "s1"),
            browser = BrowserSettings(enabled = true, placement = BrowserPlacement.OVERLAY, automatic = false),
            browserRef = "0123456789abcdef",
            lastButton = LastButton.ZOOM,
            zoomed = true,
        )
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(393.dp, 852.dp)) {
                        TouchpadScreen(state, {}, {}, {}, { true })
                    }
                }
            }
        }
        val overlayBtn = rule.onNodeWithTag("browser_more").fetchSemanticsNode().boundsInRoot
        val zoomBadge = rule.onNodeWithTag("zoom_note").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Zoom badge (${zoomBadge.top}) must sit cleanly below browser overlay (${overlayBtn.bottom})",
            zoomBadge.top >= overlayBtn.bottom,
        )
    }

    @Test
    fun captureVisualComparisonStates() {
        val main = DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0, primary = true, cursor = true)
        val tv = DisplayInfo("d2", "TV", 1920, 0, 3840, 2160, 2.0, 60.0)
        val playing = MediaSessionInfo(
            id = "brave", app = "Brave", title = "Nature 4K HDR", artist = "YouTube",
            status = "playing", position = 120.0, duration = 600.0,
            canPlayPause = true, canSeek = true, canJump = true, displayId = "d1", displayName = "Main",
        )
        val base = UiState(
            connectionState = ConnectionState.Connected("DESKTOP-EJ70I1V", "s1", power = PowerAction.entries),
            currentHost = "192.168.1.108",
            currentPort = 9878,
            displays = DisplayUiState(available = true, displays = listOf(main, tv)),
            media = MediaUiState(available = true, loading = false, sessions = listOf(playing), target = "brave", videoFullscreen = false),
            browser = BrowserSettings(enabled = true, placement = BrowserPlacement.DOCK, automatic = true),
            browserRef = "0123456789abcdef",
            lastButton = LastButton.ZOOM,
            zoomed = false,
        )
        var scene by mutableStateOf("f06_browser_dock")
        rule.setContent {
            PcRemoteTheme {
                when (scene) {
                    "f06_browser_dock" -> TouchpadScreen(base, {}, {}, {}, { true })
                    "f02_overlay_zoom" -> TouchpadScreen(
                        base.copy(
                            browser = BrowserSettings(enabled = true, placement = BrowserPlacement.OVERLAY, automatic = false),
                            zoomed = true,
                        ),
                        {}, {}, {}, { true },
                    )
                    "preview_updates" -> Box(Modifier.size(393.dp, 852.dp)) {
                        UpdateSettingsContent(UpdateUiState(), UpdateActions(), isPreview = true)
                    }
                }
            }
        }
        val rootView = {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val instance = global.getMethod("getInstance").invoke(null)
            @Suppress("UNCHECKED_CAST")
            (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).last()
        }
        for (name in listOf("f06_browser_dock", "f02_overlay_zoom", "preview_updates")) {
            scene = name
            rule.waitForIdle()
            rule.runOnIdle { saveScreenshot(rootView(), "ux-$name") }
        }
    }

    @Test
    fun f03_firstLaunchAndWrongPinGuidance() {
        var state by mutableStateOf(
            UiState(
                discoveredHosts = listOf(DiscoveredHost("192.168.1.50", 9876, "LivingRoomPC", true)),
            ),
        )
        rule.setContent {
            PcRemoteTheme {
                ConnectionSheetContent(state, {}, { _, _, _ -> }, {}, {})
            }
        }
        // First launch: Nearby PCs promoted without empty "No saved PC" card.
        rule.onNodeWithText("No saved PC").assertDoesNotExist()
        rule.onNodeWithTag("discovered_host_192.168.1.50_9876").assertIsDisplayed()

        // F-16 item 7: Helpful Wrong PIN guidance.
        state = state.copy(
            currentHost = "192.168.1.50",
            connectionState = ConnectionState.PinRequired("LivingRoomPC", "Invalid PIN"),
        )
        rule.onNodeWithTag("pin_error_text")
            .assertTextContains("PcRemote window or system tray", substring = true)
    }

    @Test
    fun f04_crossLinkDisplaysAndWindowsReturnToOrigin() {
        val link = LoopbackMockTransport(mockHostname = "PC", mockPower = PowerAction.entries)
        val vm = RemoteViewModel(link, InMemorySettingsStore(AppSettings(lastHost = "10.0.0.2"))) { emptyList() }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        // Displays -> Window controls -> Back returns to Displays.
        vm.setDisplaySheetOpen(true)
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        vm.openWindows()
        assertTrue(vm.uiState.value.isControlsSheetOpen)
        assertEquals(ControlsPage.WINDOWS, vm.uiState.value.controlsPage)
        vm.controlsBack()
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        assertFalse(vm.uiState.value.isControlsSheetOpen)

        // Controls -> Windows -> Manage displays -> Back returns to Controls -> Windows.
        vm.openControls()
        vm.showControlsPage(ControlsPage.WINDOWS)
        vm.openDisplaysFromControls()
        assertTrue(vm.uiState.value.isDisplaySheetOpen)
        assertEquals(ControlsPage.WINDOWS, vm.uiState.value.displaysReturnPage)
        vm.displaysBack()
        assertTrue(vm.uiState.value.isControlsSheetOpen)
        assertEquals(ControlsPage.WINDOWS, vm.uiState.value.controlsPage)
    }

    @Test
    fun f08_settingsReorganizationAndSubtitles() {
        var openedConnection = 0
        val state = UiState(
            connectionState = ConnectionState.Disconnected,
            currentHost = "192.168.1.10",
            displays = DisplayUiState(available = true, displays = listOf(DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0))),
        )
        rule.setContent {
            PcRemoteTheme {
                SettingsSheetContent(state, {}, {}, {}, {}, onReconnect = {}, onSwitchPc = { openedConnection++ })
            }
        }
        rule.onNodeWithTag("btn_open_displays").assertDoesNotExist()
        rule.onNodeWithTag("btn_switch_pc").assertDoesNotExist()
        rule.onNodeWithText("MEDIA & VIDEO").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Press Enter on PC after sending Smart text.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Show recently typed text inside the Live bar.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("btn_connect").performScrollTo().performClick()
        assertEquals(1, openedConnection)
    }

    @Test
    fun f09_and_f16_windowsActiveCardOpensDetailsAndFullscreenHasExitFallback() {
        val main = DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0, primary = true)
        val tv = DisplayInfo("d2", "TV", 1920, 0, 3840, 2160, 2.0, 60.0)
        val listed = ListedWindow(
            ref = "w1",
            name = "Brave",
            state = "fullscreen",
            displayId = "d1",
            front = true,
            title = "Video",
            actions = listOf("focus", "move"),
            iconKey = "a1",
        )
        var opened: ListedWindow? = null
        var exitedFullscreen = 0
        var showDetails by mutableStateOf(false)

        rule.setContent {
            PcRemoteTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (!showDetails) {
                        WindowsPanel(
                            desk = DeskUiState(true, DeskWindow("Brave", "d1", "a1"), loaded = true),
                            displays = DisplayUiState(available = true, displays = listOf(main, tv)),
                            hapticsEnabled = false,
                            onKey = { true },
                            onMove = { _, _ -> },
                            onOpenDisplays = {},
                            list = WindowListUiState(allowed = true, canAct = true, loaded = true, windows = listOf(listed)),
                            onWindow = { opened = it },
                        )
                    } else {
                        WindowDetails(
                            picked = PickedWindow(listed, checking = false),
                            canAct = true,
                            displays = DisplayUiState(available = true, displays = listOf(main, tv)),
                            hapticsEnabled = false,
                            onFront = {},
                            onMove = {},
                            onManage = { _, _ -> },
                            onExitFullscreen = { exitedFullscreen++ },
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("controls_move_window_left").assertDoesNotExist()
        rule.onNodeWithTag("windows_front").performClick()
        assertEquals(listed, opened)

        showDetails = true
        rule.onNodeWithTag("window_full").assertTextContains("Exit fullscreen first", substring = true)
        rule.onNodeWithTag("window_exit_fullscreen").performScrollTo().performClick()
        assertEquals(1, exitedFullscreen)
    }

    @Test
    fun f12_mapToggleAtTopAndO03RejectedTapDoesNotJump() {
        val main = DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0, primary = true, cursor = true)
        val tv = DisplayInfo("d2", "TV", 1920, 0, 3840, 2160, 2.0, 60.0)
        val jumped = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(393.dp, 852.dp)) {
                        DisplaySheet(
                            state = DisplayUiState(available = true, displays = listOf(main, tv)),
                            hapticsEnabled = false,
                            onJump = { jumped += it; true },
                            onLock = { _, _ -> true },
                            onRename = { _, _ -> },
                            onClose = {},
                        )
                    }
                }
            }
        }
        val toggleBounds = rule.onNodeWithTag("display_layout_toggle").fetchSemanticsNode().boundsInRoot
        val mapBounds = rule.onNodeWithTag("display_map").fetchSemanticsNode().boundsInRoot
        assertTrue("Map toggle should be above the display map", toggleBounds.bottom <= mapBounds.top + 4f)

        // O-03 explicitly rejected: tapping row 2 selects it without jumping the cursor.
        rule.onNodeWithTag("display_row_1").performScrollTo().performClick()
        assertTrue(jumped.isEmpty())
    }

    @Test
    fun singleDisplayKeepsMapAndVisibilityChoiceAcrossTopologyChanges() {
        val laptop = DisplayInfo("internal", "Laptop", 0, 0, 1920, 1080, primary = true, cursor = true)
        var screens by mutableStateOf(listOf(laptop))
        rule.setContent {
            PcRemoteTheme {
                DisplaySheet(DisplayUiState(available = true, displays = screens), false,
                    { true }, { _, _ -> true }, { _, _ -> }, {})
            }
        }
        val map = rule.onNodeWithTag("display_map")
        val toggle = rule.onNodeWithTag("display_layout_toggle")
        map.assertIsDisplayed()
        toggle.performClick()
        map.assertDoesNotExist()
        rule.runOnIdle { screens = listOf(laptop, laptop.copy(id = "tv", x = 1920, primary = false)) }
        map.assertDoesNotExist()
        toggle.performClick()
        map.assertIsDisplayed()
        rule.runOnIdle { screens = listOf(laptop) }
        map.assertIsDisplayed()
    }

    @Test
    fun f14_workPanelHeaderSwipeDismisses() {
        var closed = 0
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(393.dp, 852.dp)) {
                        WorkPanel(Modifier, onClose = { closed++ }, header = {
                            Close("test_close") { closed++ }
                        }) {
                            Hint("Body content", "test_body")
                        }
                    }
                }
            }
        }
        // Small downward drag (< 56 dp) snaps back and does not close.
        rule.onNodeWithTag("panel_drag_header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 20f))
            up()
        }
        assertEquals(0, closed)

        // Reversing past the starting point before release must cancel dismissal.
        rule.onNodeWithTag("panel_drag_header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 105f))
            moveBy(Offset(0f, -110f))
            up()
        }
        rule.waitForIdle()
        assertEquals(0, closed)

        // Clear downward swipe (> 56 dp) dismisses the panel.
        rule.onNodeWithTag("panel_drag_header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 90f))
            up()
        }
        assertEquals(1, closed)
    }

    @Test
    fun f15_f16_o01_o02_o04_contrastIconsCopyDestinationAndVideoFullscreen() {
        // F-15 interactive contrast tokens preserved alongside calm structural borders.
        assertEquals(Color(0xFF596882), OutlineEdge)
        assertEquals(Color(0xFF596882), FieldLine)
        assertEquals(Color(0xFF596882), SwitchOff)
        assertEquals(Color(0xFF323B4E), CardEdge)
        assertEquals(Color(0xFF2B3344), ControlDivider)

        // O-01: Controls uses the 4-square grid icon.
        assertEquals(Glyphs.Apps, LastButton.CONTROLS.icon)

        // O-02: Destination display sits below Favorites in AppsPanel.
        val main = DisplayInfo("d1", "Main", 0, 0, 1920, 1080, 1.0, 60.0, primary = true)
        val tv = DisplayInfo("d2", "TV", 1920, 0, 3840, 2160, 2.0, 60.0)
        var scene by mutableStateOf("apps")
        var fsState by mutableStateOf<Boolean?>(null)
        val videoKeys = mutableListOf<KeyMessage>()

        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                PcRemoteTheme {
                    Box(Modifier.size(393.dp, 852.dp)) {
                        when (scene) {
                            "apps" -> Column {
                                AppsPanel(
                                    state = AppsUiState(allowed = true, loaded = true, apps = listOf(AppInfo("vlc", "VLC", "player", true, false))),
                                    displays = DisplayUiState(available = true, displays = listOf(main, tv)),
                                    onOpen = { _, _, _ -> },
                                    onFavorites = {},
                                    onRefresh = {},
                                    windows = WindowListUiState(allowed = true, canAct = true),
                                )
                            }
                            "video" -> VideoCard(true, true, {}, fullscreen = fsState) { videoKeys += it }
                            "keyboard" -> KeyboardSheet(false, { true }, {})
                            "pcedit" -> PcEditPanel(true, false, false, 400.dp, {}, { _, _ -> true }, {})
                        }
                    }
                }
            }
        }
        val favBounds = rule.onNodeWithTag("apps_favorites").fetchSemanticsNode().boundsInRoot
        val destBounds = rule.onNodeWithTag("apps_display").fetchSemanticsNode().boundsInRoot
        assertTrue("Destination display should be below Favorites (O-02)", destBounds.top > favBounds.bottom)

        // O-04: VideoCard state-aware fullscreen + explicit Esc fallback.
        scene = "video"
        rule.waitForIdle()
        rule.onNodeWithTag("video_toggle_fullscreen").assertTextContains("Toggle fullscreen").performClick()
        rule.onNodeWithTag("video_exit_fullscreen").assertIsDisplayed().performClick()
        assertEquals(listOf(KeyMessage("f"), KeyMessage("escape")), videoKeys)

        fsState = false
        rule.waitForIdle()
        rule.onNodeWithTag("video_toggle_fullscreen").assertTextContains("Enter fullscreen")
        rule.onNodeWithTag("video_exit_fullscreen").assertIsDisplayed()

        fsState = true
        rule.waitForIdle()
        videoKeys.clear()
        rule.onNodeWithTag("video_toggle_fullscreen").assertTextContains("Exit fullscreen").performClick()
        rule.onNodeWithTag("video_exit_fullscreen").assertDoesNotExist()
        assertEquals(listOf(KeyMessage("escape")), videoKeys)

        // F-16 items 1 & 2: Live preview toggle wording & "PC edit" casing.
        scene = "keyboard"
        rule.waitForIdle()
        rule.onNodeWithTag("keyboard_mode_toggle").performClick()
        rule.onNodeWithTag("hide_preview").assertTextContains("Hide preview").performClick()
        rule.onNodeWithTag("hide_preview").assertTextContains("Show preview")

        scene = "pcedit"
        rule.waitForIdle()
        rule.onNodeWithText("PC edit").assertIsDisplayed()
    }

    @Test
    fun previewBuildDisablesUpdaterAndRefusesProductionPackageId() {
        assertEquals("Disabled in preview build", updateEntryDetail(UpdateUiState(), isPreview = true))
        rule.setContent {
            PcRemoteTheme {
                UpdateSettingsContent(UpdateUiState(), UpdateActions(), isPreview = true)
            }
        }
        rule.onNodeWithTag("update_preview_disabled_card").assertIsDisplayed()
        rule.onNodeWithTag("btn_manual_check_updates").assertDoesNotExist()
        rule.onNodeWithTag("switch_auto_updates").assertDoesNotExist()

        // Defense-in-depth: verifier refuses production APK when installed app is preview package.
        val installedPreview = InstalledAppInfo(
            packageName = "com.pcremote.client.preview",
            versionName = "1.5.2-preview",
            versionCode = 105020,
            signingCertSha256 = setOf("aa"),
            isDebugBuild = true,
            sdkInt = 35,
        )
        val prodRelease = ReleaseInfo(
            tagName = "v1.6.0",
            versionName = "1.6.0",
            title = "v1.6.0",
            releaseNotes = "",
            publishedAt = "",
            htmlUrl = "https://github.com/Janix/PcRemote/releases/tag/v1.6.0",
            apkUrl = "https://github.com/Janix/PcRemote/releases/download/v1.6.0/PcRemote.apk",
            apkSizeBytes = 100L,
            checksumUrl = null,
            apiSha256 = "deadbeef",
        )
        val prodApk = CandidateApkInfo(
            packageName = "com.pcremote.client",
            versionName = "1.6.0",
            versionCode = 106009,
            minSdkVersion = 26,
            signingCertSha256 = setOf("aa"),
            signingCertHistorySha256 = emptySet(),
            hasMultipleSigners = false,
        )
        val result = verifyCandidateApk(installedPreview, prodRelease, prodApk, "deadbeef", "deadbeef", "/tmp/PcRemote.apk")
        assertTrue(result is ApkVerificationResult.PackageNameMismatch)
    }
}
