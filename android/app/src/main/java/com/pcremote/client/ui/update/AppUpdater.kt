package com.pcremote.client.ui.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.pcremote.client.data.update.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dependencies for the in-app updater, injected from [MainActivity] or faked in unit tests. */
data class UpdateServices(
    val network: UpdateNetworkClient,
    val inspector: ApkInspector,
    val cache: UpdateCache,
    val installer: AppUpdateInstaller,
    val updatesDir: File,
    val hasInternet: () -> Boolean = { true },
    val clockEpochMs: () -> Long = System::currentTimeMillis,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
)

fun androidUpdateServices(context: Context): UpdateServices {
    val appContext = context.applicationContext
    return UpdateServices(
        network = GitHubUpdateClient(),
        inspector = AndroidApkInspector(appContext),
        cache = SharedPreferencesUpdateCache(appContext),
        installer = AndroidAppUpdateInstaller(appContext),
        updatesDir = File(appContext.cacheDir, AndroidAppUpdateInstaller.UPDATES_DIR_NAME),
        hasInternet = {
            runCatching {
                val cm = appContext.getSystemService(ConnectivityManager::class.java)
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }.getOrDefault(true)
        },
    )
}

/**
 * Coordinates GitHub Releases checks, caching, verified APK download, pre-install security
 * checks, and handoff to Android's native package installer.
 */
internal class AppUpdater(
    private val scope: CoroutineScope,
    private val services: UpdateServices,
    private val isForeground: () -> Boolean,
    private val currentState: () -> UpdateUiState,
    private val updateState: (UpdateUiState) -> Unit,
) {
    private var installed: InstalledAppInfo? = null
    private var cached: CachedUpdateState = CachedUpdateState()
    private val cacheWrites = Mutex()
    private var initialized = false
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var installJob: Job? = null
    private var cleanupJob: Job? = null

    fun initialize(autoCheckEnabled: Boolean) {
        if (initialized) {
            onSettingsChanged(autoCheckEnabled)
            return
        }
        initialized = true
        scope.launch {
            val (info, loadedCache) = withContext(services.ioDispatcher) {
                val appInfo = services.inspector.getInstalledAppInfo()
                val loaded = services.cache.read()
                cleanupStaleFiles(appInfo, loaded.cachedRelease)
                appInfo to loaded
            }
            installed = info
            cached = loadedCache
            val cachedRelease = loadedCache.cachedRelease?.takeIf { isNewerStableRelease(it, info.versionName) }
            val initialStatus = if (cachedRelease != null) {
                UpdateStatus.Available(cachedRelease)
            } else {
                UpdateStatus.Idle
            }
            updateState(
                currentState().copy(
                    installedVersionName = info.versionName,
                    installedVersionCode = info.versionCode,
                    installedIsDebug = info.isDebugBuild,
                    lastCheckedEpochMs = loadedCache.lastCheckEpochMs,
                    dismissedTag = loadedCache.dismissedTag,
                    status = if (currentState().status == UpdateStatus.Idle) initialStatus else currentState().status,
                ),
            )
            maybeAutoCheck()
        }
    }

    fun onSettingsChanged(autoCheckEnabled: Boolean) {
        val state = currentState()
        if (state.autoCheckEnabled != autoCheckEnabled) {
            updateState(state.copy(autoCheckEnabled = autoCheckEnabled))
        }
        if (autoCheckEnabled && initialized) {
            maybeAutoCheck()
        }
    }

    fun onForeground() {
        val current = currentState()
        val status = current.status
        if (status is UpdateStatus.PermissionRequired) {
            val canInstall = services.installer.canRequestPackageInstalls()
            val fileExists = File(status.verifiedApkPath).isFile
            when {
                !fileExists -> updateState(current.copy(status = UpdateStatus.Available(status.release)))
                canInstall -> updateState(
                    current.copy(
                        status = UpdateStatus.ReadyToInstall(
                            status.release,
                            status.verifiedApkPath,
                            status.verifiedSha256,
                        ),
                    ),
                )
            }
        } else if (status is UpdateStatus.InstallerLaunched) {
            if (!File(status.verifiedApkPath).isFile) {
                updateState(current.copy(status = UpdateStatus.Available(status.release)))
            }
        }
        if (initialized) {
            maybeAutoCheck()
        }
    }

    private fun maybeAutoCheck() {
        val state = currentState()
        if (installed == null || !isForeground() || !state.autoCheckEnabled || state.isBusy ||
            checkJob?.isActive == true) return
        if (state.status is UpdateStatus.ReadyToInstall ||
            state.status is UpdateStatus.PermissionRequired ||
            state.status is UpdateStatus.InstallerLaunched ||
            state.status is UpdateStatus.SignatureIncompatible ||
            state.status is UpdateStatus.DeviceIncompatible
        ) {
            return
        }
        val nowMs = services.clockEpochMs()
        val resetSec = cached.rateLimitResetEpochSec
        if (resetSec != null && (nowMs / 1000L) < resetSec) return
        val lastCheck = cached.lastCheckEpochMs
        if (lastCheck != null && (nowMs - lastCheck) < UpdateConfig.AUTO_CHECK_INTERVAL_MS) return
        val lastAttempt = cached.lastAttemptEpochMs
        if (lastAttempt != null && (nowMs - lastAttempt) < UpdateConfig.AUTO_CHECK_ERROR_BACKOFF_MS) return
        if (!services.hasInternet()) return
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        val state = currentState()
        if (state.status is UpdateStatus.Downloading || state.status is UpdateStatus.Verifying) return
        if (manual && checkJob?.isActive == true) return
        val priorStatus = state.status
        val priorRelease = state.availableRelease

        checkJob?.cancel()
        if (manual) {
            updateState(state.copy(status = UpdateStatus.Checking))
        }
        checkJob = scope.launch {
            val info = ensureInstalledInfo()
            val nowMs = services.clockEpochMs()
            val currentCache = cached.copy(lastAttemptEpochMs = nowMs)
            persistCache(currentCache)
            if (!manual && (!isForeground() || !currentState().autoCheckEnabled)) return@launch

            val userAgent = "PcRemote-Android/${info.versionName.ifBlank { "unknown" }}"
            val result = withContext(services.ioDispatcher) {
                services.network.fetchLatestRelease(currentCache.etag, userAgent)
            }

            when (result) {
                is ReleaseCheckResult.Found -> {
                    val newer = isNewerStableRelease(result.release, info.versionName)
                    // A badge may have been dismissed while this request was in flight.
                    val nextDismissed = cached.dismissedTag?.takeIf { newer && it == result.release.tagName }
                    val nextCache = cached.copy(
                        etag = result.etag,
                        lastCheckEpochMs = nowMs,
                        lastAttemptEpochMs = nowMs,
                        rateLimitResetEpochSec = null,
                        cachedRelease = result.release,
                        dismissedTag = nextDismissed,
                    )
                    persistCache(nextCache)
                    updateState(
                        currentState().copy(
                            installedVersionName = info.versionName,
                            installedVersionCode = info.versionCode,
                            installedIsDebug = info.isDebugBuild,
                            lastCheckedEpochMs = nowMs,
                            dismissedTag = cached.dismissedTag,
                            status = if (newer) UpdateStatus.Available(result.release) else UpdateStatus.UpToDate,
                        ),
                    )
                }

                ReleaseCheckResult.NotModified -> {
                    val nextCache = cached.copy(
                        lastCheckEpochMs = nowMs,
                        lastAttemptEpochMs = nowMs,
                        rateLimitResetEpochSec = null,
                    )
                    persistCache(nextCache)
                    val cachedRelease = nextCache.cachedRelease
                    val nextStatus = if (cachedRelease != null && isNewerStableRelease(cachedRelease, info.versionName)) {
                        UpdateStatus.Available(cachedRelease)
                    } else {
                        UpdateStatus.UpToDate
                    }
                    updateState(
                        currentState().copy(
                            lastCheckedEpochMs = nowMs,
                            status = nextStatus,
                        ),
                    )
                }

                is ReleaseCheckResult.NoCompatibleRelease -> {
                    val nextCache = cached.copy(
                        etag = result.etag,
                        lastCheckEpochMs = nowMs,
                        lastAttemptEpochMs = nowMs,
                        rateLimitResetEpochSec = null,
                        cachedRelease = null,
                    )
                    persistCache(nextCache)
                    updateState(
                        currentState().copy(
                            lastCheckedEpochMs = nowMs,
                            status = if (manual) UpdateStatus.UpToDate else UpdateStatus.Idle,
                        ),
                    )
                }

                is ReleaseCheckResult.RateLimited -> {
                    val nextCache = cached.copy(
                        lastAttemptEpochMs = nowMs,
                        rateLimitResetEpochSec = result.resetEpochSec,
                    )
                    persistCache(nextCache)
                    if (manual) {
                        updateState(
                            currentState().copy(
                                status = UpdateStatus.Error(
                                    message = formatRateLimitMessage(result.resetEpochSec),
                                    release = priorRelease,
                                    rateLimitResetEpochSec = result.resetEpochSec,
                                ),
                            ),
                        )
                    }
                }

                is ReleaseCheckResult.Failed -> {
                    if (manual) {
                        updateState(
                            currentState().copy(
                                status = UpdateStatus.Error(
                                    message = result.message,
                                    release = priorRelease,
                                ),
                            ),
                        )
                    } else if (currentState().status is UpdateStatus.Checking) {
                        updateState(currentState().copy(status = priorStatus))
                    }
                }
            }
        }
    }

    fun downloadUpdate() {
        val state = currentState()
        if (state.status is UpdateStatus.Downloading || state.status is UpdateStatus.Verifying) return
        val release = state.availableRelease ?: return

        checkJob?.cancel()
        downloadJob?.cancel()
        installJob?.cancel()

        updateState(state.copy(status = UpdateStatus.Downloading(release, 0L, release.apkSizeBytes)))

        val cleanup = cleanupJob
        downloadJob = scope.launch {
            cleanup?.join()
            val download = this
            val info = ensureInstalledInfo()
            val safeVersion = release.versionName.replace(Regex("[^0-9A-Za-z._-]"), "_")
            val destFile = File(services.updatesDir, "PcRemote-$safeVersion.apk")
            var lastProgressEmitMs = 0L

            try {
                val downloadResult = withContext(services.ioDispatcher) {
                    clearUpdatesDir()
                    val userAgent = "PcRemote-Android/${info.versionName.ifBlank { "unknown" }}"
                    services.network.downloadVerifiedApk(release, destFile, userAgent) { downloaded, total ->
                        val now = services.clockEpochMs()
                        if (now - lastProgressEmitMs >= PROGRESS_THROTTLE_MS || (total > 0L && downloaded >= total)) {
                            lastProgressEmitMs = now
                            download.launch {
                                val latest = currentState()
                                if (latest.status is UpdateStatus.Downloading) {
                                    updateState(latest.copy(status = UpdateStatus.Downloading(release, downloaded, total)))
                                }
                            }
                        }
                    }
                }

                when (downloadResult) {
                    is DownloadResult.Success -> {
                        updateState(currentState().copy(status = UpdateStatus.Verifying(release)))
                        val verification = withContext(services.ioDispatcher) {
                            val candidate = services.inspector.inspectArchive(downloadResult.file)
                            verifyCandidateApk(
                                installed = info,
                                expectedRelease = release,
                                candidate = candidate,
                                actualSha256 = downloadResult.actualSha256,
                                expectedSha256 = downloadResult.expectedSha256,
                                apkPath = downloadResult.file.absolutePath,
                            )
                        }
                        handleVerificationResult(release, downloadResult.file, verification)
                    }

                    is DownloadResult.ChecksumMismatch -> {
                        updateState(
                            currentState().copy(
                                status = UpdateStatus.Error(
                                    message = "Download integrity check failed (SHA-256 mismatch). The file was deleted.",
                                    release = release,
                                ),
                            ),
                        )
                    }

                    is DownloadResult.IntegrityMetadataMissing -> {
                        updateState(
                            currentState().copy(
                                status = UpdateStatus.Error(
                                    message = downloadResult.message,
                                    release = release,
                                ),
                            ),
                        )
                    }

                    is DownloadResult.Failed -> {
                        updateState(
                            currentState().copy(
                                status = UpdateStatus.Error(
                                    message = downloadResult.message,
                                    release = release,
                                ),
                            ),
                        )
                    }
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + services.ioDispatcher) {
                    destFile.delete()
                    File(destFile.parentFile, "${destFile.name}.part").delete()
                }
                throw ce
            }
        }
    }

    fun cancelOperation() {
        val state = currentState()
        when (val status = state.status) {
            is UpdateStatus.Downloading, is UpdateStatus.Verifying -> {
                deleteDownloadedUpdate()
            }
            is UpdateStatus.Checking -> {
                checkJob?.cancel()
                checkJob = null
                val cachedRelease = cached.cachedRelease?.takeIf {
                    installed?.let { info -> isNewerStableRelease(it, info.versionName) } == true
                }
                updateState(
                    state.copy(
                        status = if (cachedRelease != null) UpdateStatus.Available(cachedRelease) else UpdateStatus.Idle,
                    ),
                )
            }
            else -> Unit
        }
    }

    fun installVerifiedUpdate() {
        val state = currentState()
        val (release, apkPath, verifiedSha256) = when (val s = state.status) {
            is UpdateStatus.ReadyToInstall -> Triple(s.release, s.verifiedApkPath, s.verifiedSha256)
            is UpdateStatus.PermissionRequired -> Triple(s.release, s.verifiedApkPath, s.verifiedSha256)
            is UpdateStatus.InstallerLaunched -> Triple(s.release, s.verifiedApkPath, s.verifiedSha256)
            else -> return
        }

        if (!services.installer.canRequestPackageInstalls()) {
            updateState(
                state.copy(
                    status = UpdateStatus.PermissionRequired(release, apkPath, verifiedSha256),
                ),
            )
            return
        }

        installJob?.cancel()
        installJob = scope.launch {
            val info = ensureInstalledInfo()
            val apkFile = File(apkPath)
            updateState(currentState().copy(status = UpdateStatus.Verifying(release)))
            val verification = withContext(services.ioDispatcher) {
                if (!apkFile.isFile) {
                    null
                } else {
                    val actualSha256 = runCatching { computeFileSha256(apkFile) }.getOrDefault("")
                    val candidate = services.inspector.inspectArchive(apkFile)
                    verifyCandidateApk(
                        installed = info,
                        expectedRelease = release,
                        candidate = candidate,
                        actualSha256 = actualSha256,
                        expectedSha256 = verifiedSha256,
                        apkPath = apkFile.absolutePath,
                    )
                }
            }
            if (verification == null) {
                updateState(
                    currentState().copy(
                        status = UpdateStatus.Error(
                            message = "The downloaded update was cleared from cache. Download it again.",
                            release = release,
                        ),
                    ),
                )
                return@launch
            }
            if (verification !is ApkVerificationResult.Verified) {
                handleVerificationResult(release, apkFile, verification)
                return@launch
            }

            ensureActive()
            val launchResult = services.installer.launchInstall(apkFile)
            if (launchResult.isSuccess) {
                updateState(
                    currentState().copy(
                        status = UpdateStatus.InstallerLaunched(release, apkPath, verifiedSha256),
                    ),
                )
            } else {
                updateState(
                    currentState().copy(
                        status = UpdateStatus.Error(
                            message = "Could not open Android's package installer.",
                            release = release,
                        ),
                    ),
                )
            }
        }
    }

    fun openInstallPermissionSettings() {
        val result = services.installer.openInstallPermissionSettings()
        if (result.isFailure) {
            val state = currentState()
            updateState(
                state.copy(
                    status = UpdateStatus.Error(
                        message = "Could not open Android install permission settings.",
                        release = state.availableRelease,
                    ),
                ),
            )
        }
    }

    fun openReleasePage(url: String? = null) {
        val target = url ?: currentState().availableRelease?.htmlUrl ?: UpdateConfig.RELEASES_PAGE_URL
        services.installer.openReleasePage(target)
    }

    fun dismissUpdateNotice() {
        val release = currentState().availableRelease ?: return
        cached = cached.copy(dismissedTag = release.tagName)
        scope.launch { persistCache(cached) }
        updateState(currentState().copy(dismissedTag = release.tagName))
    }

    fun deleteDownloadedUpdate() {
        val state = currentState()
        val release = state.availableRelease
        // A retry uses the same filenames. Finish the previous writers and cleanup first.
        val previous = listOfNotNull(cleanupJob, downloadJob, installJob)
        downloadJob?.cancel()
        installJob?.cancel()
        cleanupJob = scope.launch(services.ioDispatcher) {
            previous.forEach { it.join() }
            clearUpdatesDir()
        }
        updateState(
            state.copy(
                status = if (release != null) UpdateStatus.Available(release) else UpdateStatus.Idle,
            ),
        )
    }

    fun clear() {
        checkJob?.cancel()
        downloadJob?.cancel()
        installJob?.cancel()
    }

    private suspend fun handleVerificationResult(
        release: ReleaseInfo,
        apkFile: File,
        result: ApkVerificationResult,
    ) {
        when (result) {
            is ApkVerificationResult.Verified -> {
                val nextStatus = if (services.installer.canRequestPackageInstalls()) {
                    UpdateStatus.ReadyToInstall(release, result.apkPath, result.sha256)
                } else {
                    UpdateStatus.PermissionRequired(release, result.apkPath, result.sha256)
                }
                updateState(currentState().copy(status = nextStatus))
            }

            is ApkVerificationResult.SignatureMismatch -> {
                withContext(services.ioDispatcher) { apkFile.delete() }
                updateState(
                    currentState().copy(
                        status = UpdateStatus.SignatureIncompatible(
                            release = release,
                            installedIsDebug = result.installedIsDebug,
                            installedFingerprint = result.installedFingerprints.firstOrNull()?.let(::shortCertFingerprint),
                            candidateFingerprint = result.candidateFingerprints.firstOrNull()?.let(::shortCertFingerprint),
                        ),
                    ),
                )
            }

            is ApkVerificationResult.VersionIncompatible -> {
                withContext(services.ioDispatcher) { apkFile.delete() }
                updateState(
                    currentState().copy(
                        status = UpdateStatus.DeviceIncompatible(release, result.reason),
                    ),
                )
            }

            is ApkVerificationResult.PackageNameMismatch -> {
                withContext(services.ioDispatcher) { apkFile.delete() }
                updateState(
                    currentState().copy(
                        status = UpdateStatus.Error(
                            message = "Update blocked: package ID (${result.actual ?: "unknown"}) does not match PcRemote.",
                            release = release,
                        ),
                    ),
                )
            }

            is ApkVerificationResult.InvalidArchive -> {
                withContext(services.ioDispatcher) { apkFile.delete() }
                updateState(
                    currentState().copy(
                        status = UpdateStatus.Error(
                            message = "Update blocked: ${result.reason}",
                            release = release,
                        ),
                    ),
                )
            }

            is ApkVerificationResult.ChecksumMismatch -> {
                withContext(services.ioDispatcher) { apkFile.delete() }
                updateState(
                    currentState().copy(
                        status = UpdateStatus.Error(
                            message = "Update blocked: APK SHA-256 verification failed.",
                            release = release,
                        ),
                    ),
                )
            }
        }
    }

    private suspend fun ensureInstalledInfo(): InstalledAppInfo {
        installed?.let { return it }
        return withContext(services.ioDispatcher) {
            services.inspector.getInstalledAppInfo()
        }.also { installed = it }
    }

    private suspend fun persistCache(next: CachedUpdateState) {
        cached = next
        cacheWrites.withLock {
            withContext(services.ioDispatcher) { services.cache.write(next) }
        }
    }

    private fun clearUpdatesDir() {
        services.updatesDir.listFiles()?.forEach { it.delete() }
    }

    private fun cleanupStaleFiles(info: InstalledAppInfo, cachedRelease: ReleaseInfo?) {
        val dir = services.updatesDir
        if (!dir.isDirectory) return
        val nowMs = services.clockEpochMs()
        val keepName = cachedRelease
            ?.takeIf { isNewerStableRelease(it, info.versionName) }
            ?.let { "PcRemote-${it.versionName.replace(Regex("[^0-9A-Za-z._-]"), "_")}.apk" }
        dir.listFiles()?.forEach { file ->
            val expired = (nowMs - file.lastModified()) > UpdateConfig.STAGED_APK_MAX_AGE_MS
            val isPart = file.name.endsWith(".part")
            if (isPart || expired || (keepName == null || file.name != keepName)) {
                file.delete()
            }
        }
    }

    private fun formatRateLimitMessage(resetEpochSec: Long?): String {
        if (resetEpochSec == null) return "GitHub API rate limit reached. Try again later."
        val formatted = runCatching {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(resetEpochSec * 1000L))
        }.getOrNull()
        return if (formatted != null) {
            "GitHub API rate limit reached. Try again after $formatted."
        } else {
            "GitHub API rate limit reached. Try again later."
        }
    }

    companion object {
        private const val PROGRESS_THROTTLE_MS = 80L
    }
}
