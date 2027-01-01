package com.pcremote.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.pcremote.client.data.AppSettings
import com.pcremote.client.data.InMemorySettingsStore
import com.pcremote.client.data.RemoteEndpoint
import com.pcremote.client.data.transport.LoopbackMockTransport
import com.pcremote.client.data.update.*
import com.pcremote.client.ui.RemoteViewModel
import com.pcremote.client.ui.update.UpdateServices
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdaterFlowTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val storesToClear = mutableListOf<ViewModelStore>()

    @After
    fun tearDown() {
        storesToClear.forEach { it.clear() }
        storesToClear.clear()
    }

    private fun runPending() {
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
    }

    private val certRelease = "a".repeat(64)
    private val certOther = "b".repeat(64)
    private val payloadBytes = "verified-apk-content".toByteArray()
    private val payloadSha256 = MessageDigest.getInstance("SHA-256").digest(payloadBytes).toHexLower()

    private val release150 = ReleaseInfo(
        tagName = "v1.5.0",
        versionName = "1.5.0",
        title = "PcRemote v1.5.0",
        releaseNotes = "- Smooth reconnection\n- Persistent release signing\n- In-app updater",
        publishedAt = "2027-01-01T20:00:00Z",
        htmlUrl = "https://github.com/MONHuN23/PcRemote/releases/tag/v1.5.0",
        apkUrl = "https://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk",
        apkSizeBytes = payloadBytes.size.toLong(),
        checksumUrl = "https://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk.sha256",
    )

    private class FakeNetwork(
        var fetchHandler: suspend (etag: String?) -> ReleaseCheckResult,
        var downloadHandler: suspend (ReleaseInfo, File, (Long, Long) -> Unit) -> DownloadResult = { _, _, _ ->
            DownloadResult.Failed("not configured")
        },
    ) : UpdateNetworkClient {
        val fetchedEtags = mutableListOf<String?>()

        override suspend fun fetchLatestRelease(etag: String?, userAgent: String): ReleaseCheckResult {
            fetchedEtags += etag
            return fetchHandler(etag)
        }

        override suspend fun downloadVerifiedApk(
            release: ReleaseInfo,
            destFile: File,
            userAgent: String,
            onProgress: (Long, Long) -> Unit,
        ): DownloadResult = downloadHandler(release, destFile, onProgress)
    }

    private class FakeInspector(
        var installed: InstalledAppInfo,
        var candidateProvider: (File) -> CandidateApkInfo?,
    ) : ApkInspector {
        override fun getInstalledAppInfo(): InstalledAppInfo = installed
        override fun inspectArchive(apkFile: File): CandidateApkInfo? = candidateProvider(apkFile)
    }

    private class FakeInstaller(
        var canInstall: Boolean = true,
        var launchFailure: Throwable? = null,
    ) : AppUpdateInstaller {
        val launchedApks = mutableListOf<File>()
        var permissionSettingsOpened = 0
        val openedUrls = mutableListOf<String>()

        override fun canRequestPackageInstalls(): Boolean = canInstall
        override fun launchInstall(apkFile: File): Result<Unit> {
            launchFailure?.let { return Result.failure(it) }
            launchedApks += apkFile
            return Result.success(Unit)
        }
        override fun openInstallPermissionSettings(): Result<Unit> {
            permissionSettingsOpened += 1
            return Result.success(Unit)
        }
        override fun openReleasePage(url: String): Result<Unit> {
            openedUrls += url
            return Result.success(Unit)
        }
    }

    private fun createVm(
        settings: AppSettings = AppSettings(lastHost = "192.168.1.5", savedPin = "1234"),
        services: UpdateServices,
    ): Pair<RemoteViewModel, InMemorySettingsStore> {
        val settingsStore = InMemorySettingsStore(settings)
        val transport = LoopbackMockTransport(mockAuthRequired = true, mockExpectedPin = "1234")
        val vmStore = ViewModelStore()
        storesToClear += vmStore
        val vm = ViewModelProvider(
            vmStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return RemoteViewModel(transport, settingsStore, services) { emptyList() } as T
                }
            },
        )[RemoteViewModel::class.java]
        return vm to settingsStore
    }

    private fun installed140(debug: Boolean = false) = InstalledAppInfo(
        packageName = "com.pcremote.client",
        versionName = "1.4.0",
        versionCode = 104009L,
        signingCertSha256 = setOf(certRelease),
        isDebugBuild = debug,
        sdkInt = 35,
    )

    private fun candidate150(cert: String = certRelease, code: Long = 105009L, minSdk: Int = 26) = CandidateApkInfo(
        packageName = "com.pcremote.client",
        versionName = "1.5.0",
        versionCode = code,
        minSdkVersion = minSdk,
        signingCertSha256 = setOf(cert),
        signingCertHistorySha256 = setOf(cert),
        hasMultipleSigners = false,
    )

    @Test
    fun backgroundBeforeSettingsDefersUpdateTrafficUntilResume() {
        val network = FakeNetwork({ ReleaseCheckResult.Found(release150, "tag") })
        val (vm, _) = createVm(services = UpdateServices(
            network, FakeInspector(installed140()) { candidate150() }, InMemoryUpdateCache(),
            FakeInstaller(), tempFolder.newFolder(), ioDispatcher = mainDispatcherRule.dispatcher,
        ))
        vm.onAppBackground()
        runPending()
        assertEquals(0, network.fetchedEtags.size)
        vm.onAppForeground()
        runPending()
        assertEquals(1, network.fetchedEtags.size)
    }

    @Test
    fun backgroundDuringCacheLoadDefersAutomaticRequest() {
        val network = FakeNetwork({ ReleaseCheckResult.Found(release150, "tag") })
        val io = StandardTestDispatcher(TestCoroutineScheduler())
        val (vm, _) = createVm(services = UpdateServices(
            network, FakeInspector(installed140()) { candidate150() }, InMemoryUpdateCache(),
            FakeInstaller(), tempFolder.newFolder(), ioDispatcher = io,
        ))
        runPending()
        vm.onAppBackground()
        repeat(4) { io.scheduler.runCurrent(); runPending() }
        assertEquals(0, network.fetchedEtags.size)
        vm.onAppForeground()
        repeat(4) { io.scheduler.runCurrent(); runPending() }
        assertEquals(1, network.fetchedEtags.size)
    }

    @Test
    fun unfinishedCheckPreservesBackoffAcrossRestartAndFreshResumesSkipProbes() {
        var probes = 0
        val cache = InMemoryUpdateCache()
        val reply = CompletableDeferred<ReleaseCheckResult>()
        val network = FakeNetwork({ reply.await() })
        val services = UpdateServices(
            network, FakeInspector(installed140()) { candidate150() }, cache, FakeInstaller(),
            tempFolder.newFolder(), hasInternet = { probes++; true }, ioDispatcher = mainDispatcherRule.dispatcher,
        )
        val (vm, _) = createVm(services = services)
        runPending()
        assertNotNull(cache.read().lastAttemptEpochMs)
        assertNull(cache.read().lastCheckEpochMs)
        createVm(services = services)
        runPending()
        assertEquals(1, network.fetchedEtags.size)
        reply.complete(ReleaseCheckResult.Found(release150, "tag"))
        runPending()
        repeat(5) {
            vm.onAppForeground()
            runPending()
        }
        assertEquals(1, network.fetchedEtags.size)
        assertEquals(1, probes)
        assertEquals(release150, cache.read().cachedRelease)
        assertEquals(cache.read().lastCheckEpochMs, cache.read().lastAttemptEpochMs)
    }

    @Test
    fun failedAutoCheckBacksOffAcrossColdStartThenRetries() {
        var nowMs = 1_800_000_000_000L
        val network = FakeNetwork({ ReleaseCheckResult.Failed("offline", true) })
        val services = UpdateServices(
            network, FakeInspector(installed140()) { candidate150() }, InMemoryUpdateCache(),
            FakeInstaller(), tempFolder.newFolder(), clockEpochMs = { nowMs },
            ioDispatcher = mainDispatcherRule.dispatcher,
        )
        createVm(services = services)
        runPending()
        nowMs += UpdateConfig.AUTO_CHECK_ERROR_BACKOFF_MS - 1
        val (vm, _) = createVm(services = services)
        runPending()
        assertEquals(1, network.fetchedEtags.size)
        nowMs += 1
        vm.onAppForeground()
        runPending()
        assertEquals(2, network.fetchedEtags.size)
        assertEquals(UpdateStatus.Idle, vm.uiState.value.update.status)
    }

    @Test
    fun dismissDuringConditionalRefreshSurvivesItsResponse() {
        val reply = CompletableDeferred<ReleaseCheckResult>()
        val cache = InMemoryUpdateCache(CachedUpdateState(etag = "tag", cachedRelease = release150))
        val network = FakeNetwork({ reply.await() })
        val (vm, _) = createVm(services = UpdateServices(
            network, FakeInspector(installed140()) { candidate150() }, cache,
            FakeInstaller(), tempFolder.newFolder(), ioDispatcher = mainDispatcherRule.dispatcher,
        ))
        runPending()
        assertEquals(listOf("tag"), network.fetchedEtags)
        vm.dismissUpdateNotice()
        runPending()
        assertFalse(vm.uiState.value.update.hasUnseenUpdate)
        reply.complete(ReleaseCheckResult.Found(release150, "new-etag"))
        runPending()
        assertFalse(vm.uiState.value.update.hasUnseenUpdate)
        assertEquals(release150.tagName, cache.read().dismissedTag)
        assertEquals("new-etag", cache.read().etag)
    }

    @Test
    fun cancellingDuringFinalInspectionNeverLaunchesInstaller() {
        val installer = FakeInstaller()
        val inspector = FakeInspector(installed140()) { candidate150() }
        val dir = tempFolder.newFolder()
        val network = FakeNetwork({ ReleaseCheckResult.Found(release150, "tag") }) { _, dest, _ ->
            dest.writeBytes(payloadBytes)
            DownloadResult.Success(dest, payloadSha256, payloadSha256)
        }
        val (vm, _) = createVm(services = UpdateServices(
            network, inspector, InMemoryUpdateCache(), installer, dir,
            ioDispatcher = mainDispatcherRule.dispatcher,
        ))
        runPending()
        vm.downloadUpdate()
        runPending()
        assertTrue(vm.uiState.value.update.status is UpdateStatus.ReadyToInstall)
        inspector.candidateProvider = {
            assertTrue(vm.uiState.value.update.status is UpdateStatus.Verifying)
            vm.cancelUpdateOperation()
            candidate150()
        }
        vm.installUpdate()
        runPending()
        assertEquals(0, installer.launchedApks.size)
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test
    fun automaticCheckCachesEtagRespectsIntervalAndUses304AfterTtl() {
        var nowMs = 1_800_000_000_000L
        val cache = InMemoryUpdateCache()
        val network = FakeNetwork(
            fetchHandler = { etag ->
                if (etag == "\"etag-150\"") ReleaseCheckResult.NotModified
                else ReleaseCheckResult.Found(release150, "\"etag-150\"")
            },
        )
        val services = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140()) { candidate150() },
            cache = cache,
            installer = FakeInstaller(),
            updatesDir = tempFolder.newFolder("updates-auto"),
            clockEpochMs = { nowMs },
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val (vm, _) = createVm(services = services)
        runPending()

        // First launch performs one check and discovers v1.5.0
        assertEquals(listOf<String?>(null), network.fetchedEtags)
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)
        assertTrue(vm.uiState.value.update.hasUnseenUpdate)

        // Foregrounding again within 12 hours makes zero network requests
        nowMs += 60L * 60L * 1000L
        vm.onAppForeground()
        runPending()
        assertEquals(1, network.fetchedEtags.size)

        // After 12 hours, conditional ETag request receives 304 and retains cached v1.5.0
        nowMs += UpdateConfig.AUTO_CHECK_INTERVAL_MS
        vm.onAppForeground()
        runPending()
        assertEquals(listOf<String?>(null, "\"etag-150\""), network.fetchedEtags)
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)

        // Dismissing clears the quiet badge while keeping the release visible in Settings
        vm.dismissUpdateNotice()
        runPending()
        assertFalse(vm.uiState.value.update.hasUnseenUpdate)
        assertEquals(release150, vm.uiState.value.update.availableRelease)
    }

    @Test
    fun disablingAutoCheckStopsAutomaticRequestsWhileManualCheckStillWorks() {
        var nowMs = 1_800_000_000_000L
        val network = FakeNetwork(
            fetchHandler = { ReleaseCheckResult.Found(release150, "\"etag-150\"") },
        )
        val services = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140()) { candidate150() },
            cache = InMemoryUpdateCache(),
            installer = FakeInstaller(),
            updatesDir = tempFolder.newFolder("updates-manual"),
            clockEpochMs = { nowMs },
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val (vm, store) = createVm(
            settings = AppSettings(lastHost = "192.168.1.5", autoCheckUpdates = false),
            services = services,
        )
        runPending()
        assertTrue(network.fetchedEtags.isEmpty())
        assertEquals(UpdateStatus.Idle, vm.uiState.value.update.status)

        // Manual check works immediately and bypasses automatic-check toggle
        vm.checkForUpdates()
        runPending()
        assertEquals(1, network.fetchedEtags.size)
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)

        // Manual check also bypasses the 12-hour TTL
        nowMs += 5_000L
        vm.checkForUpdates()
        runPending()
        assertEquals(2, network.fetchedEtags.size)

        // Toggling automatic checks persists in SettingsStore without touching saved PCs
        vm.setAutoCheckUpdates(true)
        runPending()
        assertTrue(store.current.autoCheckUpdates)
        assertEquals("192.168.1.5", store.current.lastHost)
    }

    @Test
    fun silentOfflineAutoCheckAndRateLimitBackoffDoNotShowErrors() {
        var nowMs = 1_800_000_000_000L
        var online = false
        val network = FakeNetwork(
            fetchHandler = { ReleaseCheckResult.RateLimited((nowMs / 1000L) + 1800L) },
        )
        val services = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140()) { candidate150() },
            cache = InMemoryUpdateCache(),
            installer = FakeInstaller(),
            updatesDir = tempFolder.newFolder("updates-offline"),
            hasInternet = { online },
            clockEpochMs = { nowMs },
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val (vm, _) = createVm(services = services)
        runPending()
        // Offline skips network completely
        assertTrue(network.fetchedEtags.isEmpty())
        assertEquals(UpdateStatus.Idle, vm.uiState.value.update.status)

        // Online automatic check hits rate limit -> silent (no intrusive Error status)
        online = true
        vm.onAppForeground()
        runPending()
        assertEquals(1, network.fetchedEtags.size)
        assertEquals(UpdateStatus.Idle, vm.uiState.value.update.status)

        // Manual check surfaces friendly rate-limit error
        vm.checkForUpdates()
        runPending()
        val status = vm.uiState.value.update.status
        assertTrue(status is UpdateStatus.Error)
        assertTrue((status as UpdateStatus.Error).message.contains("rate limit", ignoreCase = true))
    }

    @Test
    fun downloadVerifyPermissionFlowAndPreInstallReverification() {
        val updatesDir = tempFolder.newFolder("updates-install")
        val installer = FakeInstaller(canInstall = false)
        val network = FakeNetwork(
            fetchHandler = { ReleaseCheckResult.Found(release150, "\"etag-150\"") },
            downloadHandler = { _, dest, onProgress ->
                dest.parentFile?.mkdirs()
                dest.writeBytes(payloadBytes)
                onProgress(payloadBytes.size.toLong(), payloadBytes.size.toLong())
                DownloadResult.Success(dest, payloadSha256, payloadSha256)
            },
        )
        val services = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140()) { candidate150() },
            cache = InMemoryUpdateCache(),
            installer = installer,
            updatesDir = updatesDir,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val savedRemote = RemoteEndpoint("pc.example.ts.net", 9876, "9876", "100.64.0.9", "TV-PC")
        val (vm, store) = createVm(
            settings = AppSettings(lastHost = "192.168.1.5", savedPin = "1234", remote = savedRemote, autoCheckUpdates = false),
            services = services,
        )
        runPending()

        vm.checkForUpdates()
        runPending()
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)

        // Download & verify -> lacks unknown-sources permission -> enters PermissionRequired
        vm.downloadUpdate()
        runPending()
        val permStatus = vm.uiState.value.update.status
        assertTrue(permStatus is UpdateStatus.PermissionRequired)
        assertTrue(installer.launchedApks.isEmpty())

        // User opens Android install permission settings and grants permission
        vm.openInstallPermissionSettings()
        assertEquals(1, installer.permissionSettingsOpened)
        installer.canInstall = true
        vm.onAppForeground()
        runPending()
        assertTrue(vm.uiState.value.update.status is UpdateStatus.ReadyToInstall)

        // User taps Install update -> re-verifies SHA-256 & archive, then launches native installer
        vm.installUpdate()
        runPending()
        assertTrue(vm.uiState.value.update.status is UpdateStatus.InstallerLaunched)
        assertEquals(1, installer.launchedApks.size)

        // All user settings & saved connections remain untouched
        assertEquals("192.168.1.5", store.current.lastHost)
        assertEquals("1234", store.current.savedPin)
        assertEquals(savedRemote, store.current.remote)

        // Defense in depth: if the staged APK is modified on disk before a second install tap, re-verification blocks it!
        val stagedFile = installer.launchedApks.single()
        stagedFile.writeBytes("tampered-bytes".toByteArray())
        vm.installUpdate()
        runPending()
        assertTrue(vm.uiState.value.update.status is UpdateStatus.Error)
        assertEquals(1, installer.launchedApks.size) // NOT launched a second time
        assertFalse(stagedFile.exists()) // Tampered file deleted
    }

    @Test
    fun incompatibleSignatureAndIncompatibleDeviceBlockInstallAndDeleteApk() {
        val updatesDir = tempFolder.newFolder("updates-bad-sig")
        val installer = FakeInstaller(canInstall = true)
        val network = FakeNetwork(
            fetchHandler = { ReleaseCheckResult.Found(release150, "\"etag-150\"") },
            downloadHandler = { _, dest, _ ->
                dest.parentFile?.mkdirs()
                dest.writeBytes(payloadBytes)
                DownloadResult.Success(dest, payloadSha256, payloadSha256)
            },
        )
        val inspector = FakeInspector(installed140(debug = true)) { candidate150(cert = certOther) }
        val services = UpdateServices(
            network = network,
            inspector = inspector,
            cache = InMemoryUpdateCache(),
            installer = installer,
            updatesDir = updatesDir,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val (vm, _) = createVm(
            settings = AppSettings(lastHost = "192.168.1.5", autoCheckUpdates = false),
            services = services,
        )
        runPending()

        vm.checkForUpdates()
        runPending()
        vm.downloadUpdate()
        runPending()

        val sigStatus = vm.uiState.value.update.status
        assertTrue(sigStatus is UpdateStatus.SignatureIncompatible)
        assertTrue((sigStatus as UpdateStatus.SignatureIncompatible).installedIsDebug)
        assertTrue(installer.launchedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        // Opening GitHub Release uses verified release URL
        vm.openUpdateReleasePage()
        assertEquals(listOf(release150.htmlUrl), installer.openedUrls)

        // Device incompatibility (minSdk > device SDK) on an older Android device also deletes APK and blocks install
        val olderDeviceDir = tempFolder.newFolder("updates-old-sdk")
        val olderServices = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140(debug = false).copy(sdkInt = 28)) {
                candidate150(cert = certRelease, minSdk = 33)
            },
            cache = InMemoryUpdateCache(),
            installer = installer,
            updatesDir = olderDeviceDir,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )
        val (olderVm, _) = createVm(
            settings = AppSettings(lastHost = "192.168.1.5", autoCheckUpdates = false),
            services = olderServices,
        )
        runPending()
        olderVm.checkForUpdates()
        runPending()
        olderVm.downloadUpdate()
        runPending()
        assertTrue(olderVm.uiState.value.update.status is UpdateStatus.DeviceIncompatible)
        assertTrue(installer.launchedApks.isEmpty())
        assertTrue(olderDeviceDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellingDownloadReturnsToAvailableAndStartupCleansOldApks() {
        val updatesDir = tempFolder.newFolder("updates-cancel-flow")
        val stalePart = File(updatesDir, "PcRemote-1.4.0.apk.part").apply { writeText("partial") }
        val staleApk = File(updatesDir, "PcRemote-1.4.0.apk").apply { writeText("old-apk") }

        val gate = CompletableDeferred<Unit>()
        val network = FakeNetwork(
            fetchHandler = { ReleaseCheckResult.Found(release150, "\"etag-150\"") },
            downloadHandler = { _, dest, onProgress ->
                dest.parentFile?.mkdirs()
                File(dest.parentFile, "${dest.name}.part").writeText("in-progress")
                onProgress(100L, 1000L)
                try {
                    gate.await()
                } finally {
                    // A read already underway can deliver its final chunk after Cancel.
                    onProgress(1000L, 1000L)
                }
                DownloadResult.Failed("should be cancelled")
            },
        )
        val services = UpdateServices(
            network = network,
            inspector = FakeInspector(installed140()) { candidate150() },
            cache = InMemoryUpdateCache(),
            installer = FakeInstaller(),
            updatesDir = updatesDir,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )

        val (vm, _) = createVm(
            settings = AppSettings(lastHost = "192.168.1.5", autoCheckUpdates = false),
            services = services,
        )
        runPending()

        // Startup cleaned stale .part and old-version .apk
        assertFalse(stalePart.exists())
        assertFalse(staleApk.exists())

        vm.checkForUpdates()
        runPending()
        vm.downloadUpdate()
        runPending()
        assertTrue(vm.uiState.value.update.status is UpdateStatus.Downloading)

        vm.cancelUpdateOperation()
        runPending()
        assertEquals(UpdateStatus.Available(release150), vm.uiState.value.update.status)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }
}
