# Android In-App Updates (`docs/frontend/in-app-updates.md`)

> **Modules:** `data/update/UpdateModels.kt`, `data/update/GitHubReleaseClient.kt`, `data/update/ApkVerifier.kt`, `data/update/UpdateCache.kt`, `data/update/ApkInstaller.kt`, `ui/update/AppUpdater.kt`, `ui/connection/UpdateSettings.kt`, `res/xml/update_file_paths.xml`
> **Signing Prerequisite:** [docs/frontend/release-signing.md](release-signing.md)

PcRemote includes a lightweight, user-initiated in-app updater for the Android client that checks the official GitHub Releases API, downloads the official `PcRemote.apk` over HTTPS, verifies artifact integrity, package identity, version compatibility, and signing certificate consistency before installation, and hands the verified APK to Android's native package installer.

---

## 1. Design Principles & Scope

* **No extra servers, background services, or silent installation:** Checks run only in the foreground via OkHttp (`4.12.0`) and `kotlinx.serialization-json` (zero new dependencies). Installation always goes through Android's standard user-confirmed system package installer.
* **Non-intrusive UI:** Never pops up blocking modals or system notifications over the touchpad. When a newer compatible release is available and not dismissed, a small blue dot appears on the top bar's **Controls** icon, a single **Update available** entry appears inside **Controls**, and **Settings → Check for updates** shows the version summary.
* **Preserves app data:** Compatible updates share `applicationId = "com.pcremote.client"` and the persistent release signing certificate from [release-signing.md](release-signing.md), so Android upgrades in-place while preserving DataStore preferences, saved PCs, PINs, Tailscale remote configuration, favorites, keyboard shortcuts, and gesture settings.

---

## 2. GitHub Releases API, Caching & Network Usage

* **Endpoint:** Hardcoded to `https://api.github.com/repos/MONHuN23/PcRemote/releases/latest` (stable releases only; `draft`, `prerelease`, and non-stable SemVer tags are rejected client-side).
* **Conditional requests (`ETag` / `If-None-Match`):** Responses cache the `ETag`, last check timestamp, and sanitized `ReleaseInfo` in private `SharedPreferences` (`pcremote_update_cache`, separate from `pcremote_settings` DataStore). GitHub `304 Not Modified` responses do not count against GitHub's unauthenticated rate limit.
* **Optional automatic checks (`Settings → Check for updates → Automatic update checks`):**
  * Saved in `SettingsStore` (`auto_check_updates`, enabled by default).
  * Runs at most once every **12 hours** (`AUTO_CHECK_INTERVAL_MS`) when the app is in the foreground and Android reports an internet-capable network.
  * Applies a **1-hour backoff** (`AUTO_CHECK_ERROR_BACKOFF_MS`) after failures and respects GitHub `X-RateLimit-Reset` / `Retry-After` headers without showing intrusive errors when offline.
* **Manual check:** **Settings → Check for updates** opens the **App updates** page with installed version, last check time, release notes, and a manual **Check for updates** button that bypasses the 12-hour interval (while still sending `If-None-Match`).

---

## 3. Security & Pre-Install Verification Pipeline

Every download and install must pass all of the following checks (failing closed and deleting the staged file on any failure):

1. **HTTPS-only & host allowlist:** Release metadata, asset URLs, and every HTTP redirect hop (max 5 hops, `followRedirects = false`) must use `https://` on port 443 with no embedded credentials, targeting only `MONHuN23/PcRemote` on `github.com`/`api.github.com` initially and official GitHub asset hosts (`github.com`, `api.github.com`, `objects.githubusercontent.com`, `objects-origin.githubusercontent.com`, `release-assets.githubusercontent.com`, `github-releases.githubusercontent.com`) on redirect.
2. **Response size bounds:** API JSON capped at 512 KiB, `.sha256` file at 4 KiB, APK download at 100 MiB.
3. **SHA-256 artifact integrity:** Requires an authoritative SHA-256 digest from `PcRemote.apk.sha256`, falling back to a valid GitHub API asset `digest` if the sidecar file is absent. When a sidecar is supplied, it must parse cleanly and agree with any usable API digest (disagreements are rejected). Computes SHA-256 while streaming to `<cacheDir>/updates/PcRemote-<version>.apk.part`, checks exact byte length when advertised, and refuses releases missing checksum metadata.
4. **Package identity (`applicationId`):** Inspects the downloaded archive with `PackageManager.getPackageArchiveInfo` and verifies `candidate.packageName == installed.packageName` (`com.pcremote.client`).
5. **Signing certificate consistency:** Extracts SHA-256 certificate digests via `GET_SIGNING_CERTIFICATES` (API 28+) / `GET_SIGNATURES` (API 26–27) for both the installed package and the downloaded APK. Requires matching active signer certificate(s) (or Android V3 `signingCertificateHistory` lineage containing the installed signer). Fails closed if certificates cannot be read.
   * If the installed build is debug-signed (`FLAG_DEBUGGABLE` or `CN=Android Debug`), a signature mismatch clearly explains the one-time debug-to-release migration path and offers a verified link to the official GitHub Release page.
   * If a release-signed build sees a mismatched certificate, the download is deleted and blocked with short SHA-256 fingerprints shown for inspection.
6. **Version & OS compatibility:** Verifies `Build.VERSION.SDK_INT >= candidate.minSdkVersion`, monotonic `candidate.versionCode > installed.versionCode` (anti-downgrade), and `SemVer(candidate.versionName) == SemVer(release.tagName)`.
7. **Pre-install re-verification & scoped `FileProvider`:** Immediately before launching `Intent.ACTION_VIEW` (`application/vnd.android.package-archive`, `FLAG_GRANT_READ_URI_PERMISSION`), the updater re-hashes and re-verifies the staged file on disk, verifies its canonical path stays strictly inside `<cacheDir>/updates/`, and shares it only via `androidx.core.content.FileProvider` (`${applicationId}.fileprovider`, `<cache-path name="updates" path="updates/" />`).
8. **Install permission handling:** Checks `PackageManager.canRequestPackageInstalls()`. When not yet granted, keeps the verified APK staged, guides the user to `ACTION_MANAGE_UNKNOWN_APP_SOURCES` for PcRemote, and automatically transitions to **Ready to install** when returning to the app with permission enabled.
9. **Cleanup:** Cancelling aborts the OkHttp call immediately and deletes partial files. App startup cleans `.part` files and stale APKs after an upgrade completes or after 24 hours.

---

## 4. Verification Status

### Verified in Automated Tests (`testDebugUnitTest` + `lintDebug`)
* `UpdateCoreTest` (8 tests): SemVer parsing/precedence, strict HTTPS & GitHub host allowlists, `sha256sum` & API digest parsing, release notes sanitization, all pre-install verification checks (valid match, V3 rotation lineage, checksum mismatch, corrupt archive, wrong package ID, empty certs, signature mismatch for release and debug builds, `minSdk`, non-increasing `versionCode`, mismatched `versionName`), and real loopback HTTP integration tests (`200`, `304 Not Modified`, `403`/`429` rate limit, prerelease filtering, valid vs blocked redirects, verified SHA-256 download, corrupt download cleanup, missing/conflicting checksums, and mid-download socket cancellation cleanup).
* `AppUpdaterFlowTest` (6 tests): 12-hour auto-check caching, ETag `304` reuse, offline/rate-limit silent backoff, manual check bypassing TTL, `autoCheckUpdates` toggle, full download → verify → `PermissionRequired` → foreground grant → pre-install re-verification → installer launch flow, post-download cache tampering detection, signature/device incompatibility deletion, cancel cleanup, and startup stale-file pruning.
* `UpdateUiTest` (4 tests): Compose UI states in `Settings → Check for updates → App updates`, ≥ 48 dp targets, unobtrusive Controls badge visibility & dismissal, `FileProvider` manifest registration & scoped `update_file_paths.xml` resource verification, installer intent construction & path-traversal rejection, `SharedPreferencesUpdateCache` round-trip, and `DataStoreSettingsStore` persistence alongside saved PCs/PINs/Tailscale endpoints.
* `lintDebug`: 0 errors, 0 warnings introduced in updater files; visually inspected rendered screenshots (`update-available.png`, `update-downloading.png`, `update-ready.png`).

### Requires Production Signing Credentials & Physical-Device Testing
* Real end-to-end download from live `api.github.com` → `release-assets.githubusercontent.com` / `objects.githubusercontent.com` against a published release-signed tag (`v1.5.0+`).
* Real Android `PackageManager.getPackageArchiveInfo(..., GET_SIGNING_CERTIFICATES)` inspection of V2/V3 release-signed APKs on physical Android hardware (API 26–35).
* Real Linux-path `FileProvider.getUriForFile(...)` handoff into the OEM/AOSP Package Installer UI and **"Install unknown apps"** system permission toggle round-trip.
* Real in-place upgrade from a persistently release-signed `vX.Y.Z` APK to `vX.Y.(Z+1)` confirming zero data loss (saved PCs, PINs, Tailscale endpoint, shortcuts, gestures, favorites) and verifying one-time migration messaging on an older debug-signed install.
