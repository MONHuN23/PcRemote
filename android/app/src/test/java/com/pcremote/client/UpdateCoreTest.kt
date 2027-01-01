package com.pcremote.client

import com.pcremote.client.data.update.*
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UpdateCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -- SemVer & comparison -------------------------------------------------------------

    @Test
    fun semVerParsesAndComparesCorrectly() {
        val v140 = SemVer.parse("v1.4.0")!!
        val v150Rc1 = SemVer.parse("1.5.0-rc.1")!!
        val v150Rc2 = SemVer.parse("v1.5.0-rc.2")!!
        val v150 = SemVer.parse("v1.5.0")!!
        val v200 = SemVer.parse("2.0.0")!!

        assertTrue(v140.isStable)
        assertFalse(v150Rc1.isStable)
        assertTrue(v140 < v150Rc1)
        assertTrue(v150Rc1 < v150Rc2)
        assertTrue(v150Rc2 < v150)
        assertTrue(v150 < v200)
        assertEquals(SemVer(1, 5, 0), v150)

        assertNull(SemVer.parse(null))
        assertNull(SemVer.parse(""))
        assertNull(SemVer.parse("1.5"))
        assertNull(SemVer.parse("v1.5.0.1"))
        assertNull(SemVer.parse("1.5.0-"))
        assertNull(SemVer.parse("1.5.0-rc..1"))
        assertNull(SemVer.parse("latest"))
    }

    @Test
    fun rejectsAmbiguousNumericVersions() {
        assertNull(SemVer.parse("v01.5.0"))
        assertNull(SemVer.parse("1.5.0-rc.01"))
        assertNotNull(SemVer.parse("1.5.0-rc.0"))
    }

    @Test
    fun inconsistentCachedTagCannotAdvertiseAnUpgrade() {
        assertFalse(isNewerStableRelease(sampleRelease("v1.3.0", "1.5.0"), "1.4.0"))
    }

    @Test
    fun isNewerStableReleaseRejectsPrereleaseAndEqualVersions() {
        val stable150 = sampleRelease("v1.5.0", "1.5.0")
        val pre160 = sampleRelease("v1.6.0-rc1", "1.6.0-rc1")

        assertTrue(isNewerStableRelease(stable150, "1.4.0"))
        assertTrue(isNewerStableRelease(stable150, "1.5.0-rc1"))
        assertFalse(isNewerStableRelease(stable150, "1.5.0"))
        assertFalse(isNewerStableRelease(stable150, "1.6.0"))
        assertFalse(isNewerStableRelease(pre160, "1.4.0"))
        assertFalse(isNewerStableRelease(stable150, "not-a-version"))
    }

    // -- URL allowlists & checksum parsing -----------------------------------------------

    @Test
    fun urlValidatorsEnforceStrictHttpsAndOfficialGitHubHosts() {
        assertTrue(isAllowedGitHubReleaseUrl("https://github.com/MONHuN23/PcRemote/releases/tag/v1.5.0"))
        assertTrue(isAllowedGitHubReleaseUrl("https://github.com/MONHuN23/PcRemote/releases"))
        assertFalse(isAllowedGitHubReleaseUrl("http://github.com/MONHuN23/PcRemote/releases/tag/v1.5.0"))
        assertFalse(isAllowedGitHubReleaseUrl("https://github.com/OtherUser/PcRemote/releases/tag/v1.5.0"))
        assertFalse(isAllowedGitHubReleaseUrl("https://github.com.evil.example/MONHuN23/PcRemote/releases"))
        assertFalse(isAllowedGitHubReleaseUrl("https://user:pass@github.com/MONHuN23/PcRemote/releases"))

        assertTrue(isAllowedAssetInitialUrl("https://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk"))
        assertTrue(isAllowedAssetInitialUrl("https://api.github.com/repos/MONHuN23/PcRemote/releases/assets/12345"))
        assertFalse(isAllowedAssetInitialUrl("http://github.com/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk"))
        assertFalse(isAllowedAssetInitialUrl("https://objects.githubusercontent.com/direct-unlisted"))
        assertFalse(isAllowedAssetInitialUrl("https://evil.example/MONHuN23/PcRemote/releases/download/v1.5.0/PcRemote.apk"))

        assertTrue(isAllowedDownloadRedirectUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(isAllowedDownloadRedirectUrl("https://release-assets.githubusercontent.com/asset/123"))
        assertFalse(isAllowedDownloadRedirectUrl("http://objects.githubusercontent.com/asset/123"))
        assertFalse(isAllowedDownloadRedirectUrl("https://objects.githubusercontent.com:8443/asset/123"))
        assertFalse(isAllowedDownloadRedirectUrl("https://attacker.example/PcRemote.apk"))
    }

    @Test
    fun sha256ChecksumParsingHandlesStandardFormatsAndRejectsBadInput() {
        val hashA = "a".repeat(64)
        val hashB = "B".repeat(64)

        assertEquals(hashA, parseSha256ChecksumFile("$hashA  PcRemote.apk\n"))
        assertEquals(hashB.lowercase(), parseSha256ChecksumFile("$hashB *PcRemote.apk"))
        assertEquals(hashA, parseSha256ChecksumFile("$hashA  ./dist/PcRemote.apk"))
        assertEquals(hashA, parseSha256ChecksumFile(hashA))
        assertEquals(
            hashA,
            parseSha256ChecksumFile("$hashB  PcRemote.exe\n$hashA  PcRemote.apk\n"),
        )

        assertNull(parseSha256ChecksumFile("$hashA  OtherApp.apk"))
        assertNull(parseSha256ChecksumFile("not-a-hash  PcRemote.apk"))
        assertNull(parseSha256ChecksumFile("$hashA  PcRemote.apk\n$hashB  PcRemote.apk"))
        assertNull(parseSha256ChecksumFile(""))

        assertEquals(hashA, parseApiDigest("sha256:$hashA"))
        assertEquals(hashB.lowercase(), parseApiDigest("SHA256:$hashB"))
        assertNull(parseApiDigest("sha1:$hashA"))
        assertNull(parseApiDigest("sha256:short"))
        assertNull(parseApiDigest(null))
    }

    @Test
    fun sanitizeReleaseNotesStripsControlCharsHtmlCommentsAndCapsLength() {
        val raw = "<!-- hidden -->Hello\r\n\u202Eworld\u0007\n\n\n\nNext line"
        assertEquals("Hello\nworld\n\nNext line", sanitizeReleaseNotes(raw))
        val huge = "x".repeat(UpdateConfig.MAX_RELEASE_NOTES_CHARS + 500)
        val cleaned = sanitizeReleaseNotes(huge)
        assertTrue(cleaned.endsWith("\n…"))
        assertTrue(cleaned.length <= UpdateConfig.MAX_RELEASE_NOTES_CHARS + 2)
    }

    // -- Pre-install APK verification ----------------------------------------------------

    @Test
    fun verifyCandidateApkEnforcesAllSecurityAndCompatibilityChecks() {
        val certA = "1".repeat(64)
        val certB = "2".repeat(64)
        val certOld = "0".repeat(64)
        val apkSha = "a".repeat(64)
        val installed = InstalledAppInfo(
            packageName = "com.pcremote.client",
            versionName = "1.4.0",
            versionCode = 104009L,
            signingCertSha256 = setOf(certA),
            isDebugBuild = false,
            sdkInt = 35,
        )
        val release = sampleRelease("v1.5.0", "1.5.0")
        val validCandidate = CandidateApkInfo(
            packageName = "com.pcremote.client",
            versionName = "1.5.0",
            versionCode = 105009L,
            minSdkVersion = 26,
            signingCertSha256 = setOf(certA),
            signingCertHistorySha256 = setOf(certA),
            hasMultipleSigners = false,
        )

        // 1. Valid compatible upgrade
        val ok = verifyCandidateApk(installed, release, validCandidate, apkSha, apkSha, "/cache/PcRemote-1.5.0.apk")
        assertTrue(ok is ApkVerificationResult.Verified)
        assertEquals(105009L, (ok as ApkVerificationResult.Verified).versionCode)
        val stale = release.copy(tagName = "v1.3.0")
        assertTrue(verifyCandidateApk(installed, stale, validCandidate, apkSha, apkSha, "/cache/a.apk")
            is ApkVerificationResult.VersionIncompatible)

        // 2. Valid Android V3 rotated certificate whose lineage includes installed cert
        val rotated = validCandidate.copy(
            signingCertSha256 = setOf(certB),
            signingCertHistorySha256 = setOf(certOld, certA, certB),
        )
        assertTrue(verifyCandidateApk(installed, release, rotated, apkSha, apkSha, "/cache/a.apk") is ApkVerificationResult.Verified)

        // 3. Checksum mismatch
        assertTrue(
            verifyCandidateApk(installed, release, validCandidate, "b".repeat(64), apkSha, "/cache/a.apk")
                is ApkVerificationResult.ChecksumMismatch,
        )

        // 4. Null / corrupt archive
        assertTrue(
            verifyCandidateApk(installed, release, null, apkSha, apkSha, "/cache/a.apk")
                is ApkVerificationResult.InvalidArchive,
        )

        // 5. Package name mismatch
        assertTrue(
            verifyCandidateApk(installed, release, validCandidate.copy(packageName = "com.evil.remote"), apkSha, apkSha, "/cache/a.apk")
                is ApkVerificationResult.PackageNameMismatch,
        )

        // 6. Missing signing certificate (fail closed)
        assertTrue(
            verifyCandidateApk(
                installed, release,
                validCandidate.copy(signingCertSha256 = emptySet(), signingCertHistorySha256 = emptySet()),
                apkSha, apkSha, "/cache/a.apk",
            ) is ApkVerificationResult.InvalidArchive,
        )

        // 7. Incompatible signing certificate (release & debug migration)
        val sigFail = verifyCandidateApk(
            installed, release,
            validCandidate.copy(signingCertSha256 = setOf(certB), signingCertHistorySha256 = setOf(certB)),
            apkSha, apkSha, "/cache/a.apk",
        )
        assertTrue(sigFail is ApkVerificationResult.SignatureMismatch)
        assertFalse((sigFail as ApkVerificationResult.SignatureMismatch).installedIsDebug)

        val debugSigFail = verifyCandidateApk(
            installed.copy(isDebugBuild = true), release,
            validCandidate.copy(signingCertSha256 = setOf(certB), signingCertHistorySha256 = setOf(certB)),
            apkSha, apkSha, "/cache/a.apk",
        )
        assertTrue(debugSigFail is ApkVerificationResult.SignatureMismatch)
        assertTrue((debugSigFail as ApkVerificationResult.SignatureMismatch).installedIsDebug)

        // 8. Device minSdk too high
        val minSdkFail = verifyCandidateApk(
            installed.copy(sdkInt = 28), release,
            validCandidate.copy(minSdkVersion = 31),
            apkSha, apkSha, "/cache/a.apk",
        )
        assertTrue(minSdkFail is ApkVerificationResult.VersionIncompatible)
        assertTrue((minSdkFail as ApkVerificationResult.VersionIncompatible).reason.contains("31"))

        // 9. VersionCode downgrade or equal
        assertTrue(
            verifyCandidateApk(installed, release, validCandidate.copy(versionCode = 104009L), apkSha, apkSha, "/cache/a.apk")
                is ApkVerificationResult.VersionIncompatible,
        )
        assertTrue(
            verifyCandidateApk(installed, release, validCandidate.copy(versionCode = 103009L), apkSha, apkSha, "/cache/a.apk")
                is ApkVerificationResult.VersionIncompatible,
        )

        // 10. APK versionName does not match GitHub release tag
        assertTrue(
            verifyCandidateApk(installed, release, validCandidate.copy(versionName = "1.4.9"), apkSha, apkSha, "/cache/a.apk")
                is ApkVerificationResult.VersionIncompatible,
        )
    }

    // -- Loopback HTTP integration tests for GitHubUpdateClient --------------------------

    @Test
    fun gitHubClientFetchesReleaseHandles304RateLimitRedirectsAndVerifiedDownload() = runBlocking {
        val apkBytes = "fake-apk-payload-for-sha256-verification-test".toByteArray()
        val apkSha256 = MessageDigest.getInstance("SHA-256").digest(apkBytes).toHexLower()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val base = "http://127.0.0.1:$port"

        var releaseJson = """
            {
              "tag_name": "v1.5.0",
              "name": "PcRemote v1.5.0",
              "body": "### Highlights\r\n- Smooth reconnection\r\n- In-app updater",
              "draft": false,
              "prerelease": false,
              "published_at": "2027-01-01T20:00:00Z",
              "html_url": "$base/MONHuN23/PcRemote/releases/tag/v1.5.0",
              "assets": [
                {
                  "name": "PcRemote.apk",
                  "size": ${apkBytes.size},
                  "browser_download_url": "$base/download/PcRemote.apk",
                  "digest": "sha256:$apkSha256"
                },
                {
                  "name": "PcRemote.apk.sha256",
                  "size": 78,
                  "browser_download_url": "$base/download/PcRemote.apk.sha256"
                }
              ]
            }
        """.trimIndent()
        var returnRateLimit = false
        var corruptApk = false
        var badRedirect = false

        server.createContext("/repos/MONHuN23/PcRemote/releases/latest") { ex ->
            if (returnRateLimit) {
                ex.responseHeaders.add("X-RateLimit-Remaining", "0")
                ex.responseHeaders.add("X-RateLimit-Reset", "1800000000")
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            val ifNoneMatch = ex.requestHeaders.getFirst("If-None-Match")
            if (ifNoneMatch == "\"etag-150\"") {
                ex.sendResponseHeaders(304, -1)
                ex.close()
                return@createContext
            }
            val bytes = releaseJson.toByteArray()
            ex.responseHeaders.add("ETag", "\"etag-150\"")
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/download/PcRemote.apk.sha256") { ex ->
            val text = "$apkSha256  PcRemote.apk\n".toByteArray()
            ex.sendResponseHeaders(200, text.size.toLong())
            ex.responseBody.use { it.write(text) }
        }
        server.createContext("/download/PcRemote.apk") { ex ->
            val target = if (badRedirect) "https://evil.example/PcRemote.apk" else "$base/cdn/PcRemote.apk"
            ex.responseHeaders.add("Location", target)
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/cdn/PcRemote.apk") { ex ->
            val out = if (corruptApk) apkBytes.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() } else apkBytes
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()

        try {
            val client = GitHubUpdateClient(
                client = GitHubUpdateClient.defaultOkHttpClient(),
                apiUrl = "$base/repos/MONHuN23/PcRemote/releases/latest",
                releaseUrlValidator = { it.startsWith("$base/MONHuN23/PcRemote/releases") },
                assetInitialUrlValidator = { it.startsWith("$base/download/") },
                redirectUrlValidator = { it.startsWith("$base/cdn/") },
                clockEpochSec = { 1_799_999_000L },
            )

            // 1. Initial fetch succeeds with ETag & sanitized notes
            val found = client.fetchLatestRelease(null, "PcRemote-Android/1.4.0")
            assertTrue(found is ReleaseCheckResult.Found)
            val release = (found as ReleaseCheckResult.Found).release
            assertEquals("\"etag-150\"", found.etag)
            assertEquals("1.5.0", release.versionName)
            assertTrue(release.releaseNotes.contains("In-app updater"))
            assertEquals(apkSha256, release.apiSha256)

            // 2. Conditional ETag returns 304 NotModified
            assertEquals(
                ReleaseCheckResult.NotModified,
                client.fetchLatestRelease("\"etag-150\"", "PcRemote-Android/1.4.0"),
            )

            // 3. Valid redirect + verified SHA-256 download succeeds
            val dest = File(tempFolder.newFolder("updates"), "PcRemote-1.5.0.apk")
            var lastBytes = 0L
            val dlOk = client.downloadVerifiedApk(release, dest, "PcRemote-Android/1.4.0") { read, _ ->
                lastBytes = read
            }
            assertTrue(dlOk is DownloadResult.Success)
            assertEquals(apkBytes.size.toLong(), lastBytes)
            assertTrue(dest.isFile)
            assertEquals(apkSha256, computeFileSha256(dest))
            assertFalse(File(dest.parentFile, "${dest.name}.part").exists())

            // 4. Corrupted download fails checksum and deletes staging/output files
            corruptApk = true
            val destCorrupt = File(tempFolder.newFolder("updates-corrupt"), "PcRemote-1.5.0.apk")
            val dlCorrupt = client.downloadVerifiedApk(release, destCorrupt, "PcRemote-Android/1.4.0") { _, _ -> }
            assertTrue(dlCorrupt is DownloadResult.ChecksumMismatch)
            assertFalse(destCorrupt.exists())
            assertFalse(File(destCorrupt.parentFile, "${destCorrupt.name}.part").exists())
            corruptApk = false

            // 5. Untrusted redirect is blocked
            badRedirect = true
            val destBadRedirect = File(tempFolder.newFolder("updates-redirect"), "PcRemote-1.5.0.apk")
            val dlRedirectFail = client.downloadVerifiedApk(release, destBadRedirect, "PcRemote-Android/1.4.0") { _, _ -> }
            assertTrue(dlRedirectFail is DownloadResult.Failed)
            assertFalse(destBadRedirect.exists())
            badRedirect = false

            // 6. Missing checksum metadata refuses download
            val releaseWithoutChecksum = release.copy(checksumUrl = null, apiSha256 = null)
            val dlNoHash = client.downloadVerifiedApk(releaseWithoutChecksum, dest, "PcRemote-Android/1.4.0") { _, _ -> }
            assertTrue(dlNoHash is DownloadResult.IntegrityMetadataMissing)

            // 7. Disagreement between API digest and .sha256 file fails closed
            val releaseConflict = release.copy(apiSha256 = "f".repeat(64))
            val dlConflict = client.downloadVerifiedApk(releaseConflict, dest, "PcRemote-Android/1.4.0") { _, _ -> }
            assertTrue(dlConflict is DownloadResult.ChecksumMismatch)

            // 8. Rate-limited response parses reset epoch
            returnRateLimit = true
            val limited = client.fetchLatestRelease(null, "PcRemote-Android/1.4.0")
            assertEquals(ReleaseCheckResult.RateLimited(1_800_000_000L), limited)
            returnRateLimit = false

            // 9. Prerelease response is rejected as non-stable
            releaseJson = releaseJson.replace("\"prerelease\": false", "\"prerelease\": true")
            val pre = client.fetchLatestRelease(null, "PcRemote-Android/1.4.0")
            assertTrue(pre is ReleaseCheckResult.NoCompatibleRelease)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cancellingMidDownloadAbortsSocketAndDeletesPartialFile() = runBlocking {
        val started = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val base = "http://127.0.0.1:$port"
        val dummyHash = "a".repeat(64)

        server.createContext("/download/PcRemote.apk.sha256") { ex ->
            val text = "$dummyHash  PcRemote.apk\n".toByteArray()
            ex.sendResponseHeaders(200, text.size.toLong())
            ex.responseBody.use { it.write(text) }
        }
        server.createContext("/download/PcRemote.apk") { ex ->
            ex.sendResponseHeaders(200, 1024 * 1024)
            ex.responseBody.write(ByteArray(4096) { 1 })
            ex.responseBody.flush()
            started.countDown()
            try {
                Thread.sleep(10_000)
            } catch (_: InterruptedException) {
            }
            ex.close()
        }
        server.start()

        try {
            val client = GitHubUpdateClient(
                client = GitHubUpdateClient.defaultOkHttpClient(),
                apiUrl = "$base/latest",
                releaseUrlValidator = { true },
                assetInitialUrlValidator = { it.startsWith("$base/download/") },
                redirectUrlValidator = { true },
                clockEpochSec = { 0L },
            )
            val release = sampleRelease(
                tag = "v1.5.0",
                version = "1.5.0",
                apkUrl = "$base/download/PcRemote.apk",
                checksumUrl = "$base/download/PcRemote.apk.sha256",
                size = 1024 * 1024L,
            )
            val dir = tempFolder.newFolder("updates-cancel")
            val dest = File(dir, "PcRemote-1.5.0.apk")

            val job = async(kotlinx.coroutines.Dispatchers.IO) {
                client.downloadVerifiedApk(release, dest, "PcRemote-Android/1.4.0") { _, _ -> }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            delay(50)
            val cancelStart = System.nanoTime()
            job.cancel()
            var cancelled = false
            try {
                job.await()
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart)
            println("Stalled APK cancellation to job completion: $elapsedMs ms")
            assertTrue("Cancellation waited $elapsedMs ms for a stalled body", elapsedMs < 2_000)
            assertFalse(dest.exists())
            assertFalse(File(dir, "${dest.name}.part").exists())
        } finally {
            server.stop(0)
        }
    }

    private fun sampleRelease(
        tag: String,
        version: String,
        apkUrl: String = "https://github.com/MONHuN23/PcRemote/releases/download/$tag/PcRemote.apk",
        checksumUrl: String? = "https://github.com/MONHuN23/PcRemote/releases/download/$tag/PcRemote.apk.sha256",
        size: Long = 1024L,
    ) = ReleaseInfo(
        tagName = tag,
        versionName = version,
        title = "PcRemote $tag",
        releaseNotes = "Bug fixes",
        publishedAt = "2027-01-01T20:00:00Z",
        htmlUrl = "https://github.com/MONHuN23/PcRemote/releases/tag/$tag",
        apkUrl = apkUrl,
        apkSizeBytes = size,
        checksumUrl = checksumUrl,
    )
}
