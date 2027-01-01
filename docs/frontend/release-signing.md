# Android Release Signing & Upgrade Guide (`docs/frontend/release-signing.md`)

> **Files:** `android/app/build.gradle.kts`, `android/keystore.properties.example`, `.github/workflows/android.yml`, `.gitignore`

Starting with the next combined release, GitHub Release builds of `PcRemote.apk` use a **persistent release signing keystore** instead of an ephemeral per-runner debug keystore, and automatically stamp monotonic `versionName` / `versionCode` values from the Git tag (`vX.Y.Z`). Once installed, future releases upgrade **in-place** on the phone without uninstalling or losing saved settings — including through the Android client's built-in updater ([in-app-updates.md](in-app-updates.md)), which checks signing certificate consistency before launching Android's package installer.

---

## 1. One-Time Migration from Debug-Signed APKs

Earlier releases (`v0.1.0`–`v1.4.0`) shipped `app-debug.apk`, signed by each GitHub Actions runner's ephemeral debug certificate. Android refuses to install an APK signed with a different certificate over an existing installation (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

### Upgrading once from a debug-signed APK to the first release-signed APK

1. **Before uninstalling:** note any phone-side preferences you want to re-apply (Tailscale host/port, custom keyboard shortcuts, gesture presets, pointer/scroll sliders). Settings stored on the PC (PC PIN, approved apps, sleep timer, display nicknames/profiles, Tailscale phone allowlist) are **not** affected.
2. **Uninstall** the existing debug-signed PcRemote app from the phone.
3. **Install** the release-signed `PcRemote.apk` from the GitHub Release (verify `PcRemote.apk.sha256` first).
4. **Re-pair once** with your PC (and Tailscale address, if used).
5. **All subsequent releases** signed with the same persistent keystore install directly over the app without uninstalling, preserving saved PCs, PINs, favorites, shortcuts, and gesture settings.

---

## 2. Creating the Persistent Release Keystore (One-Time Setup)

Never store keystores, passwords, or `keystore.properties` inside the repository. `.gitignore` blocks `*.jks`, `*.keystore`, `*.p12`, `*.pfx`, `*.pem`, `*.key`, `android/keystore.properties`, and `android/signing.properties`.

Create the keystore **outside** the repository (for example in `%USERPROFILE%\.pcremote-signing\`) using JDK's `keytool`. Use interactive password entry so passwords never appear in shell history or logs:

```powershell
$dir = Join-Path $env:USERPROFILE ".pcremote-signing"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$ks = Join-Path $dir "pcremote-release.jks"

keytool -genkeypair -v `
  -storetype PKCS12 `
  -keystore $ks `
  -alias pcremote-release `
  -keyalg RSA `
  -keysize 4096 `
  -sigalg SHA256withRSA `
  -validity 10000 `
  -dname "CN=PcRemote, O=PcRemote"
```

*(With PKCS12, use the same strong, randomly generated passphrase for both store and key password when prompted.)*

Record the public **SHA-256 certificate fingerprint** (not secret) so you can verify CI and local APKs match:

```powershell
keytool -list -v -keystore $ks -alias pcremote-release | Select-String "SHA256:"
```

Restrict NTFS permissions on the keystore folder to your Windows user account if the PC is shared.

---

## 3. Configuring GitHub Actions Secrets

Add four **Repository secrets** under **GitHub → Repository Settings → Secrets and variables → Actions**:

| Secret name | Value |
| :--- | :--- |
| `ANDROID_KEYSTORE_BASE64` | Single-line Base64 encoding of `pcremote-release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias (e.g. `pcremote-release`) |
| `ANDROID_KEY_PASSWORD` | Key password (same as keystore password for PKCS12) |

To encode the keystore cleanly to the clipboard on Windows without writing a plaintext file inside the repo:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.pcremote-signing\pcremote-release.jks")) | Set-Clipboard
```

Or upload directly using the GitHub CLI (`gh auth status` first):

```powershell
$ks = "$env:USERPROFILE\.pcremote-signing\pcremote-release.jks"
[Convert]::ToBase64String([IO.File]::ReadAllBytes($ks)) | gh secret set ANDROID_KEYSTORE_BASE64
gh secret set ANDROID_KEY_ALIAS --body "pcremote-release"
gh secret set ANDROID_KEYSTORE_PASSWORD   # prompts interactively (hidden)
gh secret set ANDROID_KEY_PASSWORD        # prompts interactively (hidden)
```

### How `.github/workflows/android.yml` uses these secrets

* **PRs and branch pushes:** run unit/live tests and `assembleDebug` — no signing secrets are accessed, so fork PRs work safely.
* **Release tags (`vX.Y.Z`) and manual `workflow_dispatch` with `release_signing: true`:**
  1. **Fail-fast check:** aborts immediately if any of the 4 secrets is missing; never falls back silently to debug signing.
  2. Decodes `ANDROID_KEYSTORE_BASE64` into `$RUNNER_TEMP/pcremote-release.jks` (`chmod 600`, outside the git workspace).
  3. Computes `versionName` (`X.Y.Z` / `X.Y.Z-pre`) and monotonic `versionCode` (`MAJOR * 100000 + MINOR * 1000 + PATCH * 10 + suffix`, with `9` for stable releases and `1..8` for prereleases) from the tag.
  4. Runs `./gradlew assembleRelease -Ppcremote.requireReleaseSigning=true` with credentials passed strictly via `PCREMOTE_KEYSTORE_*` environment variables (never CLI arguments).
  5. Verifies the output APK with `apksigner verify --verbose --print-certs`, printing the public SHA-256 certificate digest and rejecting any `CN=Android Debug` certificate.
  6. Deletes `$RUNNER_TEMP/pcremote-release.jks` in an `if: always()` cleanup step.

---

## 4. Local & CI Signing Consistency

To produce a local release APK signed with the **exact same certificate** as CI (so local and GitHub Release APKs upgrade seamlessly over each other):

1. Copy `android/keystore.properties.example` to `android/keystore.properties` (gitignored; UTF-8 files with or without a Windows PowerShell BOM are both supported) and point `storeFile` to your keystore outside the repo — **or** export `PCREMOTE_KEYSTORE_PATH`, `PCREMOTE_KEYSTORE_PASSWORD`, `PCREMOTE_KEY_ALIAS`, and `PCREMOTE_KEY_PASSWORD` in your shell session (env vars take precedence over `keystore.properties`).
2. Build with (quote `-P` flags with dots in PowerShell):
   ```powershell
   .\gradlew.bat assembleRelease "-Ppcremote.requireReleaseSigning=true" "-Ppcremote.versionName=1.5.0" "-Ppcremote.versionCode=105009"
   ```
3. Verify the APK certificate matches your recorded SHA-256 fingerprint and CI's `Verify release APK signature` log:
   ```powershell
   apksigner verify --print-certs android\app\build\outputs\apk\release\app-release.apk
   ```

Release signing uses V2 + V3 APK Signature Schemes (`enableV1Signing = false`, `enableV2Signing = true`, `enableV3Signing = true`, supported natively on `minSdk = 26`). R8 minification remains disabled (`isMinifyEnabled = false`) to preserve identical serialization and runtime behavior with debug builds.

---

## 5. Secure Storage, Backup & Recovery

* **Back up before the first release:** store an encrypted copy of `pcremote-release.jks`, both passwords, the alias, and the SHA-256 certificate fingerprint in a password manager (e.g. Bitwarden, 1Password, KeePassXC) **and** at least one offline backup medium.
* **Never commit secrets:** verify `git status` shows no `.jks`, `.keystore`, `.p12`, or `keystore.properties` files before committing or pushing.
* **Recovery if the keystore is lost:** the private key cannot be reconstructed from GitHub Secrets (GitHub masks and never allows downloading secret values) or from existing APKs. Without a backup, you must generate a new keystore, replace all four GitHub Actions secrets, note the new certificate fingerprint in release notes, and perform a one-time uninstall/reinstall on phones.
* **Recovery if the keystore or password is compromised:** immediately generate a new keystore, overwrite all four GitHub Actions secrets, publish a replacement release with the new SHA-256 fingerprint, and uninstall/reinstall on all devices so the compromised key is no longer trusted.
