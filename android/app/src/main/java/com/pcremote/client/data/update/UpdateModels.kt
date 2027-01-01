package com.pcremote.client.data.update

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

object UpdateConfig {
    const val REPO_OWNER = "MONHuN23"
    const val REPO_NAME = "PcRemote"
    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_PAGE_URL =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases"
    const val APK_ASSET_NAME = "PcRemote.apk"
    const val SHA256_ASSET_NAME = "PcRemote.apk.sha256"

    /** Minimum interval between automatic GitHub release checks (12 hours). */
    const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    /** Cooldown after a failed automatic check (1 hour) so offline launches never spam requests. */
    const val AUTO_CHECK_ERROR_BACKOFF_MS = 60L * 60L * 1000L

    /** Maximum age of an unused staged APK in cache before startup cleanup removes it (24 hours). */
    const val STAGED_APK_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    const val MAX_API_BODY_BYTES = 512L * 1024L
    const val MAX_CHECKSUM_BODY_BYTES = 4L * 1024L
    const val MAX_APK_BYTES = 100L * 1024L * 1024L
    const val MAX_RELEASE_NOTES_CHARS = 8_000
    const val MAX_REDIRECTS = 5

    val ALLOWED_DOWNLOAD_HOSTS: Set<String> = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "objects-origin.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )
}

/** Semantic version parser supporting stable (`1.5.0`, `v1.5.0`) and prerelease (`1.5.0-rc1`) tags. */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: String? = null,
) : Comparable<SemVer> {

    val isStable: Boolean get() = prerelease == null

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (prerelease == other.prerelease) return 0
        // Stable release has higher precedence than a prerelease of the same core version.
        if (prerelease == null) return 1
        if (other.prerelease == null) return -1
        return comparePrerelease(prerelease, other.prerelease)
    }

    override fun toString(): String =
        if (prerelease == null) "$major.$minor.$patch" else "$major.$minor.$patch-$prerelease"

    companion object {
        private val PATTERN = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?$")

        fun parse(raw: String?): SemVer? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val match = PATTERN.matchEntire(trimmed) ?: return null
            if ((1..3).any { match.groupValues[it].hasLeadingZero() }) return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val pre = match.groupValues[4].takeIf { it.isNotEmpty() }
            if (pre != null && pre.split('.').any { it.isEmpty() || it.hasLeadingZero() }) return null
            return SemVer(major, minor, patch, pre)
        }

        private fun String.hasLeadingZero() = length > 1 && first() == '0' && all { it.isDigit() }

        private fun comparePrerelease(a: String, b: String): Int {
            val partsA = a.split('.')
            val partsB = b.split('.')
            val count = minOf(partsA.size, partsB.size)
            for (i in 0 until count) {
                val pa = partsA[i]
                val pb = partsB[i]
                if (pa == pb) continue
                val numA = pa.toBigIntegerOrNull()
                val numB = pb.toBigIntegerOrNull()
                return when {
                    numA != null && numB != null -> numA.compareTo(numB)
                    numA != null -> -1
                    numB != null -> 1
                    else -> pa.compareTo(pb)
                }
            }
            return partsA.size.compareTo(partsB.size)
        }
    }
}

/** Snapshot of the currently installed Android package, used for update comparison and verification. */
data class InstalledAppInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val signingCertSha256: Set<String>,
    val isDebugBuild: Boolean,
    val sdkInt: Int,
)

/** Verified metadata for an official stable GitHub Release containing `PcRemote.apk`. */
@Serializable
data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAt: String? = null,
    val htmlUrl: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val checksumUrl: String? = null,
    val apiSha256: String? = null,
) {
    val semVer: SemVer? get() = SemVer.parse(tagName)?.takeIf { it == SemVer.parse(versionName) }
}

/** State machine for the Android in-app update workflow. */
sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val release: ReleaseInfo) : UpdateStatus
    data class Downloading(
        val release: ReleaseInfo,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : UpdateStatus {
        val fraction: Float?
            get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
    }
    data class Verifying(val release: ReleaseInfo) : UpdateStatus
    data class ReadyToInstall(
        val release: ReleaseInfo,
        val verifiedApkPath: String,
        val verifiedSha256: String,
    ) : UpdateStatus
    data class PermissionRequired(
        val release: ReleaseInfo,
        val verifiedApkPath: String,
        val verifiedSha256: String,
    ) : UpdateStatus
    data class InstallerLaunched(
        val release: ReleaseInfo,
        val verifiedApkPath: String,
        val verifiedSha256: String,
    ) : UpdateStatus
    data class SignatureIncompatible(
        val release: ReleaseInfo,
        val installedIsDebug: Boolean,
        val installedFingerprint: String?,
        val candidateFingerprint: String?,
    ) : UpdateStatus
    data class DeviceIncompatible(
        val release: ReleaseInfo,
        val reason: String,
    ) : UpdateStatus
    data class Error(
        val message: String,
        val release: ReleaseInfo? = null,
        val rateLimitResetEpochSec: Long? = null,
    ) : UpdateStatus
}

data class UpdateUiState(
    val installedVersionName: String = "",
    val installedVersionCode: Long = 0L,
    val installedIsDebug: Boolean = false,
    val autoCheckEnabled: Boolean = true,
    val lastCheckedEpochMs: Long? = null,
    val dismissedTag: String? = null,
    val status: UpdateStatus = UpdateStatus.Idle,
) {
    val availableRelease: ReleaseInfo?
        get() = when (val s = status) {
            is UpdateStatus.Available -> s.release
            is UpdateStatus.Downloading -> s.release
            is UpdateStatus.Verifying -> s.release
            is UpdateStatus.ReadyToInstall -> s.release
            is UpdateStatus.PermissionRequired -> s.release
            is UpdateStatus.InstallerLaunched -> s.release
            is UpdateStatus.SignatureIncompatible -> s.release
            is UpdateStatus.DeviceIncompatible -> s.release
            is UpdateStatus.Error -> s.release
            else -> null
        }

    /** True when a newer compatible release should surface a quiet badge on Controls and Settings. */
    val hasUnseenUpdate: Boolean
        get() = when (val s = status) {
            is UpdateStatus.Available -> s.release.tagName != dismissedTag
            is UpdateStatus.ReadyToInstall,
            is UpdateStatus.PermissionRequired,
            -> true
            else -> false
        }

    val isBusy: Boolean
        get() = status is UpdateStatus.Checking ||
            status is UpdateStatus.Downloading ||
            status is UpdateStatus.Verifying
}

private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")

/** Validates that a release web link points over HTTPS to this repository's official GitHub Releases pages. */
fun isAllowedGitHubReleaseUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    if (parsed.scheme != "https" || parsed.port != 443) return false
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
    if (!parsed.host.equals("github.com", ignoreCase = true)) return false
    val path = parsed.encodedPath
    val base = "/${UpdateConfig.REPO_OWNER}/${UpdateConfig.REPO_NAME}/releases"
    return path.equals(base, ignoreCase = true) || path.startsWith("$base/", ignoreCase = true)
}

/** Validates that an initial release asset URL belongs to this repository on official GitHub hosts over HTTPS. */
fun isAllowedAssetInitialUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    if (parsed.scheme != "https" || parsed.port != 443) return false
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
    val host = parsed.host.lowercase(Locale.ROOT)
    val path = parsed.encodedPath
    return when (host) {
        "github.com" -> path.startsWith(
            "/${UpdateConfig.REPO_OWNER}/${UpdateConfig.REPO_NAME}/releases/download/",
            ignoreCase = true,
        )
        "api.github.com" -> path.startsWith(
            "/repos/${UpdateConfig.REPO_OWNER}/${UpdateConfig.REPO_NAME}/releases/assets/",
            ignoreCase = true,
        )
        else -> false
    }
}

/** Validates every redirect hop during asset download (strict HTTPS + official GitHub asset CDN hosts). */
fun isAllowedDownloadRedirectUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    if (parsed.scheme != "https" || parsed.port != 443) return false
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
    return parsed.host.lowercase(Locale.ROOT) in UpdateConfig.ALLOWED_DOWNLOAD_HOSTS
}

/**
 * Parses a standard `sha256sum` file (e.g. `<64-hex>  PcRemote.apk` or `<64-hex> *PcRemote.apk`)
 * or a single bare 64-character hex digest. Rejects mismatched filenames or malformed input.
 */
fun parseSha256ChecksumFile(
    text: String,
    expectedFileName: String = UpdateConfig.APK_ASSET_NAME,
): String? {
    val lines = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .take(32)
        .toList()
    if (lines.isEmpty()) return null

    val matches = mutableSetOf<String>()
    for (line in lines) {
        val parts = line.split(Regex("\\s+"), limit = 2)
        val candidateHash = parts[0]
        if (!HEX_64.matches(candidateHash)) continue
        if (parts.size == 1) {
            if (lines.size == 1) matches += candidateHash.lowercase(Locale.ROOT)
        } else {
            val rawName = parts[1].trimStart('*').trim()
            val baseName = rawName.substringAfterLast('/').substringAfterLast('\\')
            if (baseName == expectedFileName) {
                matches += candidateHash.lowercase(Locale.ROOT)
            }
        }
    }
    return matches.singleOrNull()
}

/** Parses GitHub's optional asset `digest` field (`"sha256:<64-hex>"`). */
fun parseApiDigest(digest: String?): String? {
    val trimmed = digest?.trim() ?: return null
    if (!trimmed.startsWith("sha256:", ignoreCase = true)) return null
    val hex = trimmed.substring(7).trim()
    return if (HEX_64.matches(hex)) hex.lowercase(Locale.ROOT) else null
}

/** Cleans GitHub release notes for safe, compact plain-text display in Compose. */
fun sanitizeReleaseNotes(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    val withoutHtmlComments = stripHtmlComments(normalized)
    val sb = StringBuilder(minOf(withoutHtmlComments.length, UpdateConfig.MAX_RELEASE_NOTES_CHARS + 16))
    for (ch in withoutHtmlComments) {
        val keep = when {
            ch == '\n' || ch == '\t' -> true
            ch < ' ' -> false
            Character.getType(ch).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() } -> false
            else -> true
        }
        if (keep) sb.append(ch)
        if (sb.length >= UpdateConfig.MAX_RELEASE_NOTES_CHARS + 1) break
    }
    val collapsed = sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    return if (collapsed.length > UpdateConfig.MAX_RELEASE_NOTES_CHARS) {
        collapsed.take(UpdateConfig.MAX_RELEASE_NOTES_CHARS).trimEnd() + "\n…"
    } else {
        collapsed
    }
}

private fun stripHtmlComments(input: String): String {
    val out = StringBuilder(input.length)
    var index = 0
    while (index < input.length) {
        val start = input.indexOf("<!--", index)
        if (start < 0) {
            out.append(input, index, input.length)
            break
        }
        out.append(input, index, start)
        val end = input.indexOf("-->", start + 4)
        if (end < 0) break
        index = end + 3
    }
    return out.toString()
}

fun formatByteSize(bytes: Long): String {
    if (bytes < 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "%.1f KB".format(Locale.ROOT, bytes / 1024.0)
        else -> "%.1f MB".format(Locale.ROOT, bytes / (1024.0 * 1024.0))
    }
}

fun shortCertFingerprint(sha256Hex: String): String {
    val clean = sha256Hex.trim().uppercase(Locale.ROOT)
    if (clean.length < 16) return clean
    return clean.take(16).chunked(2).joinToString(":") + "…"
}

/** Validates that [candidate] is a newer stable release than [installedVersionName]. */
fun isNewerStableRelease(release: ReleaseInfo, installedVersionName: String): Boolean {
    val available = release.semVer ?: return false
    if (!available.isStable) return false
    val installed = SemVer.parse(installedVersionName) ?: return false
    return available > installed
}
