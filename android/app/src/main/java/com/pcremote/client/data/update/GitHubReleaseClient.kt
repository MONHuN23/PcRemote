package com.pcremote.client.data.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed interface ReleaseCheckResult {
    data class Found(val release: ReleaseInfo, val etag: String?) : ReleaseCheckResult
    data object NotModified : ReleaseCheckResult
    data class NoCompatibleRelease(val etag: String?, val reason: String) : ReleaseCheckResult
    data class RateLimited(val resetEpochSec: Long?) : ReleaseCheckResult
    data class Failed(val message: String, val isNetworkError: Boolean) : ReleaseCheckResult
}

sealed interface DownloadResult {
    data class Success(
        val file: File,
        val actualSha256: String,
        val expectedSha256: String,
    ) : DownloadResult
    data class ChecksumMismatch(val expected: String, val actual: String) : DownloadResult
    data class IntegrityMetadataMissing(val message: String) : DownloadResult
    data class Failed(val message: String) : DownloadResult
}

interface UpdateNetworkClient {
    suspend fun fetchLatestRelease(etag: String?, userAgent: String): ReleaseCheckResult
    suspend fun downloadVerifiedApk(
        release: ReleaseInfo,
        destFile: File,
        userAgent: String,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
    ): DownloadResult
}

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val digest: String? = null,
)

class GitHubUpdateClient internal constructor(
    private val client: OkHttpClient,
    private val apiUrl: String,
    private val releaseUrlValidator: (String) -> Boolean,
    private val assetInitialUrlValidator: (String) -> Boolean,
    private val redirectUrlValidator: (String) -> Boolean,
    private val clockEpochSec: () -> Long,
) : UpdateNetworkClient {

    constructor(
        client: OkHttpClient = defaultOkHttpClient(),
    ) : this(
        client = client,
        apiUrl = UpdateConfig.LATEST_RELEASE_API_URL,
        releaseUrlValidator = ::isAllowedGitHubReleaseUrl,
        assetInitialUrlValidator = ::isAllowedAssetInitialUrl,
        redirectUrlValidator = ::isAllowedDownloadRedirectUrl,
        clockEpochSec = { System.currentTimeMillis() / 1000L },
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchLatestRelease(etag: String?, userAgent: String): ReleaseCheckResult {
        val headers = buildMap {
            put("Accept", "application/vnd.github+json")
            put("X-GitHub-Api-Version", "2022-11-28")
            put("User-Agent", userAgent)
            if (!etag.isNullOrBlank()) put("If-None-Match", etag)
        }
        return try {
            withGetRedirects(
                initialUrl = apiUrl,
                headers = headers,
                validateInitial = { true },
                validateRedirect = redirectUrlValidator,
                forwardConditionalHeaders = false,
            ) { response ->
                when (response.code) {
                    304 -> ReleaseCheckResult.NotModified
                    404 -> ReleaseCheckResult.NoCompatibleRelease(null, "No stable releases are published yet.")
                    403, 429 -> {
                        val remaining = response.header("X-RateLimit-Remaining")?.trim()
                        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                        val resetHeader = response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()
                        if (response.code == 429 || remaining == "0" || retryAfter != null) {
                            val resetSec = resetHeader ?: retryAfter?.let { clockEpochSec() + it }
                            ReleaseCheckResult.RateLimited(resetSec)
                        } else {
                            ReleaseCheckResult.Failed("GitHub refused the update check (HTTP ${response.code}).", false)
                        }
                    }
                    in 200..299 -> parseReleaseResponse(response)
                    else -> ReleaseCheckResult.Failed("GitHub returned HTTP ${response.code}.", false)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            ReleaseCheckResult.Failed(e.message ?: "Blocked an unsafe redirect during update check.", false)
        } catch (e: IOException) {
            ReleaseCheckResult.Failed("Could not reach GitHub. Check your internet connection.", true)
        } catch (e: Exception) {
            ReleaseCheckResult.Failed("Could not check for updates.", false)
        }
    }

    private fun parseReleaseResponse(response: Response): ReleaseCheckResult {
        val body = response.body ?: return ReleaseCheckResult.Failed("Empty response from GitHub.", false)
        val rawText = readBoundedUtf8(body.source(), UpdateConfig.MAX_API_BODY_BYTES)
            ?: return ReleaseCheckResult.Failed("GitHub release metadata was too large.", false)
        val dto = try {
            json.decodeFromString<GitHubReleaseDto>(rawText)
        } catch (_: Exception) {
            return ReleaseCheckResult.Failed("Could not parse GitHub release metadata.", false)
        }

        val etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
        if (dto.draft || dto.prerelease) {
            return ReleaseCheckResult.NoCompatibleRelease(etag, "Latest release is not a stable release.")
        }

        val semVer = SemVer.parse(dto.tagName)
        if (semVer == null || !semVer.isStable) {
            return ReleaseCheckResult.NoCompatibleRelease(etag, "Latest release tag is not a stable version.")
        }

        val htmlUrl = dto.htmlUrl.trim()
        if (!releaseUrlValidator(htmlUrl)) {
            return ReleaseCheckResult.Failed("Release link did not match the official GitHub repository.", false)
        }

        val apkAsset = dto.assets.firstOrNull { it.name == UpdateConfig.APK_ASSET_NAME }
            ?: return ReleaseCheckResult.NoCompatibleRelease(
                etag,
                "The latest release does not include ${UpdateConfig.APK_ASSET_NAME}.",
            )

        val apkUrl = apkAsset.browserDownloadUrl.trim()
        if (!assetInitialUrlValidator(apkUrl)) {
            return ReleaseCheckResult.Failed("APK download link did not match the official GitHub repository.", false)
        }
        if (apkAsset.size < 0L || apkAsset.size > UpdateConfig.MAX_APK_BYTES) {
            return ReleaseCheckResult.Failed("Release APK size is outside the allowed limit.", false)
        }

        val shaAsset = dto.assets.firstOrNull { it.name == UpdateConfig.SHA256_ASSET_NAME }
        val checksumUrl = shaAsset?.browserDownloadUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (checksumUrl != null && !assetInitialUrlValidator(checksumUrl)) {
            return ReleaseCheckResult.Failed("Checksum download link did not match the official GitHub repository.", false)
        }

        val release = ReleaseInfo(
            tagName = dto.tagName.trim(),
            versionName = semVer.toString(),
            title = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: "PcRemote v$semVer",
            releaseNotes = sanitizeReleaseNotes(dto.body),
            publishedAt = dto.publishedAt?.trim()?.takeIf { it.isNotEmpty() },
            htmlUrl = htmlUrl,
            apkUrl = apkUrl,
            apkSizeBytes = apkAsset.size,
            checksumUrl = checksumUrl,
            apiSha256 = parseApiDigest(apkAsset.digest),
        )
        return ReleaseCheckResult.Found(release, etag)
    }

    override suspend fun downloadVerifiedApk(
        release: ReleaseInfo,
        destFile: File,
        userAgent: String,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
    ): DownloadResult {
        if (!assetInitialUrlValidator(release.apkUrl)) {
            return DownloadResult.Failed("Refused to download APK from an untrusted URL.")
        }

        // Step 1: Resolve authoritative SHA-256 digest before downloading the APK.
        val fileChecksum = if (release.checksumUrl != null) {
            if (!assetInitialUrlValidator(release.checksumUrl)) {
                return DownloadResult.Failed("Refused to download checksum from an untrusted URL.")
            }
            when (val fetched = fetchSha256File(release.checksumUrl, userAgent)) {
                is ChecksumFetch.Ok -> fetched.sha256
                is ChecksumFetch.Error -> return DownloadResult.Failed(fetched.message)
            }
        } else {
            null
        }

        val apiChecksum = release.apiSha256
        if (fileChecksum != null && apiChecksum != null && fileChecksum != apiChecksum) {
            return DownloadResult.ChecksumMismatch(expected = fileChecksum, actual = apiChecksum)
        }
        val expectedSha256 = fileChecksum ?: apiChecksum
            ?: return DownloadResult.IntegrityMetadataMissing(
                "This release does not provide a SHA-256 checksum. Download it manually from GitHub Releases.",
            )

        // Step 2: Stream APK to temporary staging file while computing SHA-256.
        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        var succeeded = false
        try {
            partFile.delete()
            return withGetRedirects(
                initialUrl = release.apkUrl,
                headers = mapOf("User-Agent" to userAgent, "Accept" to "application/octet-stream"),
                validateInitial = assetInitialUrlValidator,
                validateRedirect = redirectUrlValidator,
                forwardConditionalHeaders = false,
            ) { response ->
                if (!response.isSuccessful) {
                    return@withGetRedirects DownloadResult.Failed("APK download failed (HTTP ${response.code}).")
                }
                val body = response.body ?: return@withGetRedirects DownloadResult.Failed("Empty APK response.")
                val contentLength = body.contentLength()
                if (contentLength > UpdateConfig.MAX_APK_BYTES) {
                    return@withGetRedirects DownloadResult.Failed("Downloaded APK exceeds the maximum allowed size.")
                }
                val expectedTotal = when {
                    contentLength > 0L -> contentLength
                    release.apkSizeBytes > 0L -> release.apkSizeBytes
                    else -> -1L
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(16 * 1024)
                var totalRead = 0L
                val source = body.source()
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read == -1) break
                        totalRead += read
                        if (totalRead > UpdateConfig.MAX_APK_BYTES) {
                            return@withGetRedirects DownloadResult.Failed("Downloaded APK exceeds the maximum allowed size.")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        onProgress(totalRead, expectedTotal)
                    }
                    output.flush()
                }

                if (totalRead == 0L) {
                    return@withGetRedirects DownloadResult.Failed("Downloaded APK was empty.")
                }
                if (release.apkSizeBytes > 0L && totalRead != release.apkSizeBytes) {
                    return@withGetRedirects DownloadResult.Failed("Downloaded APK size did not match the release metadata.")
                }

                val actualSha256 = digest.digest().toHexLower()
                if (actualSha256 != expectedSha256) {
                    return@withGetRedirects DownloadResult.ChecksumMismatch(expected = expectedSha256, actual = actualSha256)
                }

                if (destFile.exists()) destFile.delete()
                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
                succeeded = true
                DownloadResult.Success(destFile, actualSha256, expectedSha256)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            return DownloadResult.Failed(e.message ?: "Blocked an unsafe redirect during APK download.")
        } catch (_: IOException) {
            return DownloadResult.Failed("Download failed. Check your connection and try again.")
        } catch (_: Exception) {
            return DownloadResult.Failed("Download failed unexpectedly.")
        } finally {
            if (!succeeded) {
                partFile.delete()
                destFile.delete()
            }
        }
    }

    private sealed interface ChecksumFetch {
        data class Ok(val sha256: String) : ChecksumFetch
        data class Error(val message: String) : ChecksumFetch
    }

    private suspend fun fetchSha256File(url: String, userAgent: String): ChecksumFetch {
        return try {
            withGetRedirects(
                initialUrl = url,
                headers = mapOf("User-Agent" to userAgent, "Accept" to "text/plain, application/octet-stream"),
                validateInitial = assetInitialUrlValidator,
                validateRedirect = redirectUrlValidator,
                forwardConditionalHeaders = false,
            ) { response ->
                if (!response.isSuccessful) {
                    return@withGetRedirects ChecksumFetch.Error("Could not download release checksum (HTTP ${response.code}).")
                }
                val body = response.body ?: return@withGetRedirects ChecksumFetch.Error("Release checksum file was empty.")
                val text = readBoundedUtf8(body.source(), UpdateConfig.MAX_CHECKSUM_BODY_BYTES)
                    ?: return@withGetRedirects ChecksumFetch.Error("Release checksum file was unexpectedly large.")
                val parsed = parseSha256ChecksumFile(text, UpdateConfig.APK_ASSET_NAME)
                    ?: return@withGetRedirects ChecksumFetch.Error("Release checksum file could not be verified.")
                ChecksumFetch.Ok(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            ChecksumFetch.Error(e.message ?: "Blocked an unsafe redirect while fetching checksum.")
        } catch (_: IOException) {
            ChecksumFetch.Error("Could not download release checksum. Check your connection.")
        }
    }

    private suspend fun <T> withGetRedirects(
        initialUrl: String,
        headers: Map<String, String>,
        validateInitial: (String) -> Boolean,
        validateRedirect: (String) -> Boolean,
        forwardConditionalHeaders: Boolean,
        block: suspend (Response) -> T,
    ): T {
        if (!validateInitial(initialUrl)) {
            throw SecurityException("Refused request to untrusted URL.")
        }
        var currentUrl = initialUrl
        var currentHeaders = headers
        for (hop in 0..UpdateConfig.MAX_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            val reqBuilder = Request.Builder().url(currentUrl).get()
            for ((name, value) in currentHeaders) {
                reqBuilder.header(name, value)
            }
            val call = client.newCall(reqBuilder.build())
            // The parent cannot complete while execute() or a body read is blocked.
            // An empty child completes on cancellation and interrupts the socket immediately.
            val guard = Job(currentCoroutineContext().job)
            guard.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
            try {
                val response = call.execute()
                if (response.code !in REDIRECT_CODES) {
                    return response.use { block(it) }
                }
                val location = response.header("Location")
                val resolved = location?.let { response.request.url.resolve(it)?.toString() }
                response.close()
                if (resolved == null) {
                    throw IOException("Invalid redirect target.")
                }
                if (!validateRedirect(resolved)) {
                    throw SecurityException("Blocked redirect to untrusted host.")
                }
                if (hop == UpdateConfig.MAX_REDIRECTS) {
                    throw IOException("Too many redirects.")
                }
                currentUrl = resolved
                if (!forwardConditionalHeaders) {
                    currentHeaders = currentHeaders.filterKeys { !it.equals("If-None-Match", ignoreCase = true) }
                }
            } finally {
                guard.complete()
            }
        }
        throw IOException("Too many redirects.")
    }

    private fun readBoundedUtf8(source: BufferedSource, maxBytes: Long): String? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = source.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

internal fun ByteArray.toHexLower(): String {
    val chars = CharArray(size * 2)
    val hex = "0123456789abcdef"
    for (i in indices) {
        val b = this[i].toInt() and 0xFF
        chars[i * 2] = hex[b ushr 4]
        chars[i * 2 + 1] = hex[b and 0x0F]
    }
    return String(chars)
}
