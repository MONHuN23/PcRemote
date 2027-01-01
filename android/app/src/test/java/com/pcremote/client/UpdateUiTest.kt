package com.pcremote.client

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.update.*
import com.pcremote.client.ui.UiState
import com.pcremote.client.ui.connection.SettingsSheetContent
import com.pcremote.client.ui.connection.UpdateActions
import com.pcremote.client.ui.controls.ControlsPage
import com.pcremote.client.ui.controls.ControlsSheet
import com.pcremote.client.ui.theme.PanelSurface
import com.pcremote.client.ui.theme.PcRemoteTheme
import com.pcremote.client.ui.touchpad.TouchpadScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class UpdateUiTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val release150 = ReleaseInfo(
        tagName = "v1.5.0",
        versionName = "1.5.0",
        title = "PcRemote v1.5.0",
        releaseNotes = "- Smooth reconnection animations\n- In-app updater with SHA-256 and signature checks",
        publishedAt = "2027-01-01T20:00:00Z",
        htmlUrl = "https://github.com/MONHuN23/PcRemote/releases/tag/v1.5.0",
        apkUrl = "https://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk",
        apkSizeBytes = 8_400_000L,
        checksumUrl = "https://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk.sha256",
    )

    @Test
    fun settingsUpdatesPageRendersAllStatesAndWiresActions() {
        var updateState by mutableStateOf(
            UpdateUiState(
                installedVersionName = "1.4.0",
                installedVersionCode = 104009L,
                autoCheckEnabled = true,
                status = UpdateStatus.Available(release150),
            ),
        )
        val events = mutableListOf<String>()

        rule.setContent {
            PcRemoteTheme {
                Box(Modifier.fillMaxSize().background(PanelSurface).padding(16.dp)) {
                    SettingsSheetContent(
                        uiState = UiState(update = updateState),
                        onSensitivityChange = {},
                        onScrollSpeedChange = {},
                        onNaturalScrollChange = {},
                        onHapticsEnabledChange = {},
                        onReconnect = {},
                        onSwitchPc = {},
                        updateActions = UpdateActions(
                            onAutoCheckChange = { events += "auto:$it" },
                            onCheckNow = { events += "check" },
                            onDownload = { events += "download" },
                            onCancel = { events += "cancel" },
                            onInstall = { events += "install" },
                            onOpenInstallSettings = { events += "perm_settings" },
                            onOpenReleasePage = { events += "github" },
                            onDismissNotice = { events += "dismiss" },
                            onDeleteDownload = { events += "delete" },
                        ),
                    )
                }
            }
        }

        // Settings main page shows Check for updates entry with badge & live summary
        rule.onNodeWithTag("btn_check_updates").performScrollTo().assertIsDisplayed()
            .assertTextContains("Update available · v1.5.0", substring = true)
        rule.onNodeWithTag("settings_update_badge", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("btn_check_updates").performClick()

        // App updates sub-page displays installed version, available version, release notes, and controls
        rule.onNodeWithTag("update_installed_version").assertTextContains("v1.4.0")
        rule.onNodeWithTag("update_version_summary").assertTextContains("v1.4.0 → v1.5.0")
        rule.onNodeWithTag("update_release_notes").assertTextContains("SHA-256 and signature checks", substring = true)
        rule.runOnIdle { rule.activity.saveScreenshot("update-available") }
        rule.onNodeWithTag("btn_manual_check_updates").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithTag("switch_auto_updates").performScrollTo().performClick()
        rule.onNodeWithTag("btn_update_download").performScrollTo().assertHeightIsAtLeast(48.dp)
            .assertTextContains("Download update").performClick()
        rule.onNodeWithTag("btn_update_dismiss").performScrollTo().performClick()

        // Downloading state shows progress and Cancel
        rule.runOnIdle {
            updateState = updateState.copy(status = UpdateStatus.Downloading(release150, 4_200_000L, 8_400_000L))
        }
        rule.onNodeWithTag("update_download_progress_text").performScrollTo().assertTextContains("50%", substring = true)
        rule.onNodeWithTag("update_download_progress_bar").assertExists()
        rule.runOnIdle { rule.activity.saveScreenshot("update-downloading") }
        rule.onNodeWithTag("btn_update_cancel").performScrollTo().performClick()

        // Verifying state
        rule.runOnIdle { updateState = updateState.copy(status = UpdateStatus.Verifying(release150)) }
        rule.onNodeWithTag("update_verifying_text").performScrollTo().assertIsDisplayed()

        // ReadyToInstall state shows verification confirmation, data preservation hint, and Install button
        rule.runOnIdle {
            updateState = updateState.copy(
                status = UpdateStatus.ReadyToInstall(release150, "/cache/PcRemote-1.5.0.apk", "a".repeat(64)),
            )
        }
        rule.onNodeWithTag("update_verified_label").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("update_preserve_hint").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { rule.activity.saveScreenshot("update-ready") }
        rule.onNodeWithTag("btn_update_install").performScrollTo().assertTextContains("Install update").performClick()
        rule.onNodeWithTag("btn_update_delete").performScrollTo().performClick()

        // PermissionRequired state guides user to Android settings
        rule.runOnIdle {
            updateState = updateState.copy(
                status = UpdateStatus.PermissionRequired(release150, "/cache/PcRemote-1.5.0.apk", "a".repeat(64)),
            )
        }
        rule.onNodeWithTag("update_permission_caution").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("btn_update_permission_settings").performScrollTo().performClick()

        // SignatureIncompatible state (debug migration) blocks install and offers GitHub Release
        rule.runOnIdle {
            updateState = updateState.copy(
                installedIsDebug = true,
                status = UpdateStatus.SignatureIncompatible(release150, true, "AA:BB:CC:DD…", "11:22:33:44…"),
            )
        }
        rule.onNodeWithTag("update_signature_caution").performScrollTo().assertTextContains("debug build", substring = true)
        rule.onNodeWithTag("btn_update_install").assertDoesNotExist()
        rule.onNodeWithTag("btn_update_open_github").performScrollTo().performClick()

        // UpToDate state
        rule.runOnIdle { updateState = updateState.copy(installedIsDebug = false, status = UpdateStatus.UpToDate) }
        rule.onNodeWithTag("update_up_to_date_card").performScrollTo().assertIsDisplayed()

        assertEquals(
            listOf("check", "auto:false", "download", "dismiss", "cancel", "install", "delete", "perm_settings", "github"),
            events,
        )
    }

    @Test
    fun unobtrusiveBadgeAppearsOnlyWhenUnseenUpdateExists() {
        var updateState by mutableStateOf(UpdateUiState(installedVersionName = "1.4.0"))
        var openedUpdates = 0

        rule.setContent {
            PcRemoteTheme {
                TouchpadScreen(
                    uiState = UiState(update = updateState),
                    onOpenConnectionSheet = {},
                    onToggleControls = {},
                    onToggleKeyboard = {},
                    onSendMessage = { true },
                )
            }
        }

        rule.onNodeWithTag("controls_update_badge", useUnmergedTree = true).assertDoesNotExist()

        rule.runOnIdle {
            updateState = updateState.copy(status = UpdateStatus.Available(release150))
        }
        rule.onNodeWithTag("controls_update_badge", useUnmergedTree = true).assertExists()

        // Dismissed tag removes the badge
        rule.runOnIdle {
            updateState = updateState.copy(dismissedTag = release150.tagName)
        }
        rule.onNodeWithTag("controls_update_badge", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, openedUpdates)
    }

    @Test
    fun controlsSheetShowsUpdateEntryOnlyWhenUnseenAndOpensUpdates() {
        var hasUpdate by mutableStateOf(false)
        var opened = 0

        rule.setContent {
            PcRemoteTheme {
                ControlsSheet(
                    page = ControlsPage.HOME,
                    connected = false,
                    status = "Disconnected",
                    displays = com.pcremote.client.ui.DisplayUiState(),
                    power = emptyList(),
                    hapticsEnabled = true,
                    onPage = {},
                    onBack = {},
                    onOpenDisplays = {},
                    onOpenSettings = {},
                    onConnect = {},
                    onPower = {},
                    onKey = { false },
                    onClose = {},
                    hasUpdate = hasUpdate,
                    updateVersion = "1.5.0",
                    onOpenUpdates = { opened += 1 },
                )
            }
        }

        rule.onNodeWithTag("controls_update").assertDoesNotExist()

        rule.runOnIdle { hasUpdate = true }
        rule.onNodeWithTag("controls_update").performScrollTo().assertIsDisplayed()
            .assertTextContains("v1.5.0", substring = true)
            .performClick()
        assertEquals(1, opened)
    }

    @Test
    fun androidInstallerBuildsFileProviderIntentAndEnforcesSecurityBoundaries() {
        val app = rule.activity.applicationContext
        val authority = "${app.packageName}.fileprovider"

        // Verify FileProvider manifest registration and scoped XML path resource
        @Suppress("DEPRECATION")
        val providerInfo = app.packageManager.resolveContentProvider(authority, android.content.pm.PackageManager.GET_META_DATA)
        assertNotNull("Expected FileProvider registered for $authority", providerInfo)
        assertFalse(providerInfo!!.exported)
        assertTrue(providerInfo.grantUriPermissions)
        val xmlResId = providerInfo.metaData.getInt("android.support.FILE_PROVIDER_PATHS")
        assertTrue(xmlResId != 0)
        val parser = app.resources.getXml(xmlResId)
        var foundUpdatesCachePath = false
        while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "cache-path") {
                val name = parser.getAttributeValue(null, "name")
                val path = parser.getAttributeValue(null, "path")
                if (name == "updates" && path == "updates/") foundUpdatesCachePath = true
            }
            parser.next()
        }
        assertTrue("Expected <cache-path name=\"updates\" path=\"updates/\" />", foundUpdatesCachePath)

        // FileProvider.belongsToRoot hardcodes '/' on Linux, so on Windows JVM we inject URI mapping
        // while keeping all real boundary checks and intent assertions active.
        val installer = AndroidAppUpdateInstaller(app) { file ->
            android.net.Uri.parse("content://$authority/updates/${file.name}")
        }
        val updatesDir = File(app.cacheDir, AndroidAppUpdateInstaller.UPDATES_DIR_NAME).apply { mkdirs() }
        val validApk = File(updatesDir, "PcRemote-1.5.0.apk").apply { writeText("apk-bytes") }
        val outsideFile = File(app.cacheDir, "outside.apk").apply { writeText("escape") }

        // Refuses files outside cache/updates/
        assertTrue(installer.launchInstall(outsideFile).isFailure)

        // Launches native installer via FileProvider URI for valid staged APK
        val launch = installer.launchInstall(validApk)
        assertTrue("Expected install launch success, got $launch", launch.isSuccess)
        val started = shadowOf(rule.activity.application).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(AndroidAppUpdateInstaller.APK_MIME_TYPE, started.type)
        assertTrue((started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals("content", started.data?.scheme)
        assertEquals(authority, started.data?.authority)

        // Opens unknown-app-sources settings for this package
        assertTrue(installer.openInstallPermissionSettings().isSuccess)
        val permIntent = shadowOf(rule.activity.application).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, permIntent.action)
        assertEquals("package:${app.packageName}", permIntent.data?.toString())

        // Release URL validation rejects non-GitHub URLs
        assertTrue(installer.openReleasePage("https://evil.example/PcRemote.apk").isFailure)
        assertTrue(installer.openReleasePage(release150.htmlUrl).isSuccess)
        val browserIntent = shadowOf(rule.activity.application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, browserIntent.action)
        assertEquals(release150.htmlUrl, browserIntent.data?.toString())

        // SharedPreferencesUpdateCache round-trip
        val cache = SharedPreferencesUpdateCache(app)
        val saved = CachedUpdateState(
            etag = "\"etag-1\"",
            lastCheckEpochMs = 1_800_000_000_000L,
            lastAttemptEpochMs = 1_800_000_000_500L,
            rateLimitResetEpochSec = null,
            cachedRelease = release150,
            dismissedTag = "v1.4.9",
        )
        cache.write(saved)
        assertEquals(saved, cache.read())

        // DataStoreSettingsStore persists autoCheckUpdates alongside existing PCs and settings
        runBlocking {
            val store = com.pcremote.client.data.DataStoreSettingsStore(app)
            val remote = com.pcremote.client.data.RemoteEndpoint("pc.example.ts.net", 9876, "4321", "100.64.0.10", "TV-PC")
            store.saveLastHost("192.168.1.10", 9876, "1234", "LIVING-PC")
            store.saveRemote(remote)
            store.saveAutoCheckUpdates(false)
            val reloaded = com.pcremote.client.data.DataStoreSettingsStore(app).settings.first()
            assertFalse(reloaded.autoCheckUpdates)
            assertEquals("192.168.1.10", reloaded.lastHost)
            assertEquals("1234", reloaded.savedPin)
            assertEquals(remote, reloaded.remote)
        }
    }
}
