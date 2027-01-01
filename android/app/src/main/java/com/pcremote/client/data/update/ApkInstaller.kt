package com.pcremote.client.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

interface AppUpdateInstaller {
    fun canRequestPackageInstalls(): Boolean
    fun launchInstall(apkFile: File): Result<Unit>
    fun openInstallPermissionSettings(): Result<Unit>
    fun openReleasePage(url: String): Result<Unit>
}

class AndroidAppUpdateInstaller internal constructor(
    private val context: Context,
    private val uriForFile: (File) -> Uri,
) : AppUpdateInstaller {

    constructor(context: Context) : this(
        context = context,
        uriForFile = { file ->
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        },
    )

    override fun canRequestPackageInstalls(): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    override fun launchInstall(apkFile: File): Result<Unit> = runCatching {
        val updatesRoot = File(context.cacheDir, UPDATES_DIR_NAME).canonicalFile
        val canonicalApk = apkFile.canonicalFile
        require(canonicalApk.isFile) { "Verified APK file is no longer present." }
        require(canonicalApk.parentFile == updatesRoot) { "Refusing to install APK outside updates cache." }

        val contentUri = uriForFile(canonicalApk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    override fun openInstallPermissionSettings(): Result<Unit> = runCatching {
        val pkgUri = "package:${context.packageName}".toUri()
        val primary = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedPrimary = runCatching { context.startActivity(primary) }.isSuccess
        if (!launchedPrimary) {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }
    }

    override fun openReleasePage(url: String): Result<Unit> = runCatching {
        val target = url.trim()
        require(isAllowedGitHubReleaseUrl(target) || target == UpdateConfig.RELEASES_PAGE_URL) {
            "Refusing to open non-official release link."
        }
        val intent = Intent(Intent.ACTION_VIEW, target.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        const val UPDATES_DIR_NAME = "updates"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
