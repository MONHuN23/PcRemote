# Backend Release Build (`docs/backend/release.md`)

> **Goal:** a double-clickable `PcRemote.exe` (no Python needed) and a release-signed `PcRemote.apk` published together as a GitHub Release.
> **Files:** `.github/workflows/backend.yml`, `.github/workflows/android.yml`, `backend/packaging/pcremote_exe.py`, `backend/packaging/make_version_info.py`, [Android release signing guide](../frontend/release-signing.md)

---

## 1. What the Workflow Does

| Trigger | Jobs |
| :--- | :--- |
| Push to `main` touching `backend/**` | `test` — `pytest` on Ubuntu (mock input only, never moves a cursor) |
| Pull request, or manual **Run workflow** (Actions tab) | `test` → `build-windows` — exe uploaded as the `PcRemote-windows` artifact (no release) |
| Push of a tag `v*` (e.g. `v0.1.0`) | `test` → `build-windows` → `release` — GitHub Release `PcRemote vX.Y.Z` with `PcRemote.exe` attached |

`build-windows` runs on `windows-latest` with Python 3.12, stamps `__version__` from the tag,
runs all tests on real Windows (plus a best-effort step that pauses/seeks a real Edge/Chrome tab through
Windows media sessions and switches to a background tab), builds with PyInstaller (`--onefile --windowed`, icon from
`packaging/make_icon.py`, Windows PE `VersionInfo` metadata from `packaging/make_version_info.py` via `--version-file`,
`src/pcremote/icon.png`, `customtkinter` data + `pystray`/`Pillow` bundled; the PyWinRT `[media]` packages are
collected by the hook PyWinRT ships), verifies the embedded PE version/product metadata with `FileVersionInfo`, then smoke-tests the exe: window mode `--dry-run` must answer
`GET http://127.0.0.1:9876/health` and log `desktop window ready`, a second launch must hand over to the first and
exit 0, `--no-gui --dry-run` must answer `/health` too, and a real (non-dry-run) start must load the bundled WinRT
media packages (log `media session control active (WinRtMediaProvider)`).

The release jobs also attach `PcRemote.exe.sha256` and `PcRemote.apk.sha256`. To check a download, compare
`Get-FileHash PcRemote.exe` with the file's content. Only tags like `v1.2.3` or `v1.2.3-name` are accepted.

### Pinned packages

Builds use exact versions, so the same commit gives the same exe:

* `backend/requirements-build.txt` holds every Python package with hashes. After changing dependencies in
  `pyproject.toml`, regenerate it in `backend/` with the `uv pip compile ...` command in its first lines
  (add `--upgrade` for newer versions).
* GitHub Actions are pinned to commit SHAs, with the version in a comment. Gradle has a checksum in
  `gradle-wrapper.properties`.
* `.github/dependabot.yml` opens weekly pull requests with updates. Without merging them, security fixes in
  these packages do not reach the exe.

## 2. Cutting a Release

```powershell
git checkout main
git pull
git tag v0.1.0
git push origin v0.1.0
```

Alternatively, without git: on GitHub open **Releases → Draft a new release → Choose a tag → type
`v0.1.0` → Create new tag on publish → Publish release**. The tag triggers the workflow, which sees the
existing release and attaches `PcRemote.exe` to it a few minutes later; `.github/workflows/android.yml` attaches the release-signed phone app as `PcRemote.apk` (with monotonic `versionCode` and persistent keystore signing; see [release-signing.md](../frontend/release-signing.md)) to the same release, and uploads a debug `PcRemote-android` artifact on PRs/branch pushes touching `android/`. Bump the tag (`v0.1.1`, …) for each new build.

## 3. The Exe at Runtime

* Entry point `packaging/pcremote_exe.py` calls `pcremote.__main__.main(sys.argv[1:], default_gui=True)`, so every CLI flag (`--no-gui`, `--minimized`, `--no-pin`, `--dry-run`, `--verbose`, `--config`) works on the exe.
* Default double-click run: the PcRemote window (status, IP + port, PIN, settings) + tray icon, WebSocket `9876` + UDP discovery `9877`. Closing the window keeps it running in the tray; **Quit** stops it. A second launch shows the running window. See [desktop.md](desktop.md).
* `--no-gui`: console server; the windowed exe attaches to the terminal it was started from (or opens a console).
* Config: `%APPDATA%\PcRemote\config.json` (created on first run). A `config.json` in the start folder is ignored; use `--config <path>` for a portable file.
* Quit ends the process even if a worker thread is still waiting for another program (`os._exit` after the normal shutdown).
* If startup fails (port in use, bad config), window mode shows it in a message box / the status line; `--no-gui` waits for Enter in a console it opened itself. Window mode logs to `pcremote.log` next to `config.json`.
* First run: SmartScreen ("More info → Run anyway", exe is unsigned) and a Windows Firewall prompt (allow **Private networks**).

## 4. Windows Defender, SmartScreen & Distribution Integrity

`PcRemote.exe` is currently built as an **unsigned** PyInstaller `--onefile --windowed` executable. Starting with the next release after `v1.4.0`, `backend/packaging/make_version_info.py` embeds Windows PE `VersionInfo` metadata (`CompanyName`, `ProductName`, `FileDescription`, `OriginalFilename`, `InternalName`, `LegalCopyright`, `FileVersion`, `ProductVersion`) via PyInstaller `--version-file`, verified automatically in CI (`FileVersionInfo`).

### Observed behavior (v1.1.1 – v1.4.0)

* Because unsigned PyInstaller `--onefile` executables append a high-entropy compressed archive overlay, extract to `%TEMP%\_MEI*` at runtime, inject input (`SendInput`), listen on network sockets, and optionally register `HKCU\...\Run`, they sit close to Microsoft Defender's cloud machine-learning (`!ml`) threshold.
* Across `v1.1.1`, `v1.2.0`, `v1.3.0`, and `v1.4.0`, CI dependencies (`requirements-build.txt`), packaging scripts, the workflow (`.github/workflows/backend.yml`), runner image (`windows-2025-vs2026`), and Python version (`3.12.10`) did not change; only `backend/src/pcremote/` changed.
* Under Defender signature `1.469.72.0` (engine `1.1.26110.12`), `v1.1.1`, `v1.2.0`, and `v1.4.0` (both CI and local builds) scan clean (`0` threats), whereas `v1.3.0` (`sha256: c5331a8f...`) triggers a cloud ML / FastPath false positive (`Trojan:Win32/Wacatac.B!ml`, ThreatID `2147735505`). Because `v1.4.0` retains all `v1.3.0` Win32 functionality and still scans clean, the trigger is statistical ML sensitivity to the unsigned `--onefile` binary rather than a specific malicious API.
* **Deploying from automation/shells:** starting `PcRemote.exe` with `Start-Process` inside a command runner attached to a Windows Job Object (`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`) terminates both the bootloader and child process when the command exits, leaving an orphaned `_MEI*` folder in `%TEMP%` with no crash or Defender event. Launch the installed exe directly from Explorer, the Start/Run entry, or detached via `Win32_Process.Create`.
* **Local vs. CI parity:** local builds can differ in hash and size from the GitHub Release artifact if built with a different Python patch version (e.g., `3.12.16` vs. CI's `3.12.10`). Verify downloads against the release's `PcRemote.exe.sha256`.

### Windows Authenticode & Code Signing Options (Research — No Service Integrated Yet)

Do **not** disable Windows Defender/SmartScreen or rely on antivirus exclusions for end users. Since June 2023 CA/B Forum rules, Authenticode private keys must reside on FIPS 140-2 Level 2 / CC EAL 4+ hardware (physical USB token or Cloud HSM — downloadable `.pfx` certs are no longer issued). Always apply an RFC 3161 timestamp when signing so signatures stay valid after certificate expiration.

| Option | Approx. Cost | Eligibility & Prerequisites | SmartScreen Impact | GitHub Actions CI Integration |
| :--- | :--- | :--- | :--- | :--- |
| **SignPath Foundation** (free OSS tier) | **Free** | Public repo, **OSI-approved `LICENSE` file** (currently missing from PcRemote), no commercial dual-licensing or proprietary code, active releases, published code-signing policy, 2FA for maintainers, manual application approval. | High — signed under *SignPath Foundation* certificate (established reputation). | Official GitHub App + `signpath/github-action-submit-signing-request` (HSM-backed, optional manual approval in SignPath dashboard). |
| **Microsoft Artifact Signing** (Azure Trusted Signing) | **$9.99/mo** Basic (5,000 sigs/mo; billed on creation) | **Individual developers: US & Canada residents only** (Entra Verified ID). **EU/UK:** requires a registered business/organization entity. | Builds reputation over time (not instant SmartScreen bypass). | Native OIDC + official `Azure/trusted-signing-action` (zero local token/HSM setup). |
| **Certum Open Source Code Signing** (SimplySign Cloud HSM) | **~€49/yr** (cloud HSM; physical card ~€69 + ~€25/yr renewal unsuitable for CI) | Individual open-source developers worldwide (incl. EU); identity verification ("Open Source Developer" subject); non-commercial OSS only. | Builds reputation over time (OV-equivalent). | No official GitHub Action; requires SimplySign API/community wrapper + stored TOTP/account secrets to drive `signtool.exe`. |
| **Commercial OV / EV Cloud HSM** (SSL.com eSigner, Sectigo, DigiCert KeyLocker) | **~$180–$350+/yr** (SSL.com eSigner) to **~$996/yr** (DigiCert KeyLocker) | Individual (OV where offered) or registered organization (EV/OV); identity/organization vetting. | EV improves initial SmartScreen trust faster than OV; Microsoft also weights download reputation. | Vendor CLI/actions (`eSignerCodeSign`, DigiCert `smctl`) with Cloud HSM secrets in GitHub Actions. |

**Recommendation & remaining decision:**
1. **Best free CI-native path (if PcRemote stays public open source):** Add an OSI-approved `LICENSE` file (e.g. MIT) and a brief public code-signing policy, then apply to **SignPath Foundation**.
2. **Lowest-cost paid option for an EU individual developer (if SignPath is not chosen):** **Certum Open Source SimplySign (~€49/yr)**, noting the extra CI wrapper maintenance vs. SignPath/Azure. (Microsoft Artifact Signing is unavailable to individual developers outside the US/Canada without a registered company.)
3. **Zero-cost operational hygiene (already available today):** Embed PE `VersionInfo` metadata (now configured in `backend/packaging/make_version_info.py`), submit any false-positive release hash to Microsoft Security Intelligence (`https://www.microsoft.com/en-us/wdsi/filesubmission`) as a **Software developer**, and optionally consider a `--onedir` zip/installer format in a future release to avoid `%TEMP%\_MEI*` self-extraction.
