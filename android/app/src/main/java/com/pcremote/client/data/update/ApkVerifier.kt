package com.pcremote.client.data.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale

/** Metadata extracted from a downloaded candidate APK archive prior to launching the installer. */
data class CandidateApkInfo(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdkVersion: Int,
    val signingCertSha256: Set<String>,
    val signingCertHistorySha256: Set<String>,
    val hasMultipleSigners: Boolean,
)

sealed interface ApkVerificationResult {
    data class Verified(
        val apkPath: String,
        val versionName: String,
        val versionCode: Long,
        val sha256: String,
    ) : ApkVerificationResult

    data class ChecksumMismatch(val expected: String, val actual: String) : ApkVerificationResult
    data class InvalidArchive(val reason: String) : ApkVerificationResult
    data class PackageNameMismatch(val expected: String, val actual: String?) : ApkVerificationResult
    data class SignatureMismatch(
        val installedFingerprints: Set<String>,
        val candidateFingerprints: Set<String>,
        val installedIsDebug: Boolean,
    ) : ApkVerificationResult

    data class VersionIncompatible(val reason: String) : ApkVerificationResult
}

interface ApkInspector {
    fun getInstalledAppInfo(): InstalledAppInfo
    fun inspectArchive(apkFile: File): CandidateApkInfo?
}

/**
 * Pure, deterministic pre-install security verification:
 * 1. SHA-256 digest consistency
 * 2. Valid APK archive
 * 3. Exact package identity (`applicationId`)
 * 4. Signing certificate consistency (supporting Android V3 lineage rotation, failing closed on missing certs)
 * 5. Device Android API (`minSdkVersion`) compatibility
 * 6. Monotonic `versionCode` (anti-downgrade) and exact `versionName` match to the GitHub Release tag
 */
fun verifyCandidateApk(
    installed: InstalledAppInfo,
    expectedRelease: ReleaseInfo,
    candidate: CandidateApkInfo?,
    actualSha256: String,
    expectedSha256: String,
    apkPath: String,
): ApkVerificationResult {
    val normActual = actualSha256.trim().lowercase(Locale.ROOT)
    val normExpected = expectedSha256.trim().lowercase(Locale.ROOT)
    if (normActual.isEmpty() || normActual != normExpected) {
        return ApkVerificationResult.ChecksumMismatch(normExpected, normActual)
    }

    if (candidate == null) {
        return ApkVerificationResult.InvalidArchive("Downloaded file is not a valid Android package.")
    }

    if (candidate.packageName != installed.packageName) {
        return ApkVerificationResult.PackageNameMismatch(installed.packageName, candidate.packageName)
    }

    if (installed.signingCertSha256.isEmpty() || candidate.signingCertSha256.isEmpty()) {
        return ApkVerificationResult.InvalidArchive("Could not verify APK signing certificate.")
    }

    val signatureCompatible = if (candidate.hasMultipleSigners || installed.signingCertSha256.size > 1) {
        candidate.signingCertSha256 == installed.signingCertSha256
    } else {
        val installedCert = installed.signingCertSha256.single()
        candidate.signingCertSha256 == installed.signingCertSha256 ||
            installedCert in candidate.signingCertHistorySha256
    }
    if (!signatureCompatible) {
        return ApkVerificationResult.SignatureMismatch(
            installedFingerprints = installed.signingCertSha256,
            candidateFingerprints = candidate.signingCertSha256,
            installedIsDebug = installed.isDebugBuild,
        )
    }

    if (candidate.minSdkVersion > 0 && installed.sdkInt < candidate.minSdkVersion) {
        return ApkVerificationResult.VersionIncompatible(
            "This update requires Android API ${candidate.minSdkVersion} or newer.",
        )
    }

    if (candidate.versionCode <= installed.versionCode) {
        return ApkVerificationResult.VersionIncompatible(
            "Downloaded APK version code (${candidate.versionCode}) is not newer than installed (${installed.versionCode}).",
        )
    }

    val expectedSemVer = expectedRelease.semVer
    val candidateSemVer = SemVer.parse(candidate.versionName)
    if (expectedSemVer == null || candidateSemVer == null || candidateSemVer != expectedSemVer) {
        return ApkVerificationResult.VersionIncompatible(
            "Downloaded APK version (${candidate.versionName ?: "unknown"}) does not match release v${expectedRelease.versionName}.",
        )
    }

    return ApkVerificationResult.Verified(
        apkPath = apkPath,
        versionName = candidate.versionName.orEmpty(),
        versionCode = candidate.versionCode,
        sha256 = normActual,
    )
}

fun computeFileSha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(16 * 1024)
    FileInputStream(file).use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHexLower()
}

class AndroidApkInspector(
    private val context: Context,
) : ApkInspector {

    override fun getInstalledAppInfo(): InstalledAppInfo {
        val pm = context.packageManager
        val pkgInfo = getInstalledPackageInfo(pm, context.packageName)
        val signers = extractSigningMetadata(pkgInfo)
        val appFlags = pkgInfo?.applicationInfo?.flags ?: context.applicationInfo.flags
        val debuggableFlag = (appFlags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val debugCert = hasDebugCertificate(signers.rawCurrent)
        return InstalledAppInfo(
            packageName = context.packageName,
            versionName = pkgInfo?.versionName.orEmpty(),
            versionCode = pkgInfo?.let(PackageInfoCompat::getLongVersionCode) ?: 0L,
            signingCertSha256 = signers.currentSha256,
            isDebugBuild = debuggableFlag || debugCert,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    override fun inspectArchive(apkFile: File): CandidateApkInfo? {
        if (!apkFile.isFile) return null
        val pm = context.packageManager
        val pkgInfo = getArchivePackageInfo(pm, apkFile.absolutePath) ?: return null
        val pkgName = pkgInfo.packageName?.takeIf { it.isNotBlank() } ?: return null
        val signers = extractSigningMetadata(pkgInfo)
        val minSdk = pkgInfo.applicationInfo?.minSdkVersion ?: 0
        return CandidateApkInfo(
            packageName = pkgName,
            versionName = pkgInfo.versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
            minSdkVersion = minSdk,
            signingCertSha256 = signers.currentSha256,
            signingCertHistorySha256 = signers.historySha256,
            hasMultipleSigners = signers.hasMultipleSigners,
        )
    }

    private data class ExtractedSigners(
        val currentSha256: Set<String>,
        val historySha256: Set<String>,
        val hasMultipleSigners: Boolean,
        val rawCurrent: List<Signature>,
    )

    private fun extractSigningMetadata(pkgInfo: PackageInfo?): ExtractedSigners {
        if (pkgInfo == null) {
            return ExtractedSigners(emptySet(), emptySet(), false, emptyList())
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            if (signingInfo == null) {
                ExtractedSigners(emptySet(), emptySet(), false, emptyList())
            } else {
                val multi = signingInfo.hasMultipleSigners()
                val current = signingInfo.apkContentsSigners?.toList().orEmpty()
                val history = if (multi) current else signingInfo.signingCertificateHistory?.toList().orEmpty()
                ExtractedSigners(
                    currentSha256 = current.map(::signatureSha256).toSet(),
                    historySha256 = history.map(::signatureSha256).toSet(),
                    hasMultipleSigners = multi,
                    rawCurrent = current,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            val sigs = pkgInfo.signatures?.toList().orEmpty()
            val hashes = sigs.map(::signatureSha256).toSet()
            ExtractedSigners(
                currentSha256 = hashes,
                historySha256 = hashes,
                hasMultipleSigners = hashes.size > 1,
                rawCurrent = sigs,
            )
        }
    }

    private fun getInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? =
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    pm.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                    )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                else ->
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()

    private fun getArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? =
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    pm.getPackageArchiveInfo(
                        apkPath,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                    )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
                else ->
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()

    private fun signatureSha256(sig: Signature): String =
        MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).toHexLower()

    private fun hasDebugCertificate(signatures: List<Signature>): Boolean {
        val factory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull() ?: return false
        return signatures.any { sig ->
            runCatching {
                val cert = factory.generateCertificate(ByteArrayInputStream(sig.toByteArray())) as? X509Certificate
                cert?.subjectX500Principal?.name?.contains("CN=Android Debug", ignoreCase = true) == true
            }.getOrDefault(false)
        }
    }
}
