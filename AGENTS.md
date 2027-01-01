# AGENTS.md — Multi-Agent Engineering Guide & Constraints

## 1. Project Overview

**PcRemote** is a small, fast, personal Android-to-Windows remote touchpad and keyboard application built for couch-based control of a Windows PC connected to a television over home Wi-Fi.

The consolidated roadmap is `IMPLEMENTATION_PLAN.md`. Original development was divided across two AI agents in sequential phases:
1. **Gemini (Architect & Android Engineer):** Owns Phase 1 (Research, Architecture, Wire Contract) and Phase 3 (Android Jetpack Compose Client), plus Phase 4 validation design.
2. **Claude (Windows Systems & Backend Engineer):** Owns Phase 2 (Windows Python Backend).

Read `CONTEXT.md` for the authoritative wire protocol and technical rationale, and follow `IMPLEMENTATION_PLAN.md` sequentially milestone by milestone.

---

## 2. Architectural Principles

1. **Simplicity First:** This is a single-user home utility, not an enterprise SaaS product. Favor small, direct modules (~100–250 lines) with obvious control flow.
2. **Low-Latency Input Path:** Mouse movement frames execute at 60–120 Hz. Keep the `move` hot path free of blocking I/O, heavy allocations, synchronous COM calls, or Nagle packet buffering (`TCP_NODELAY = 1` is mandatory).
3. **Zero Stuck Input State:** Packet drops or abrupt Wi-Fi disconnects must **never** leave Windows with a mouse button or modifier key (`Ctrl`, `Alt`, `Shift`, `Win`) stuck down. Shortcut keys are atomic wire messages, and session teardown always releases held mouse buttons.
4. **Deterministic Cursor Feel:** Avoid double-accelerating pointer deltas. Android normalizes raw touch pixels into physical millimeters (`mm`) with hardware timestamps (`dt` in `ms`); Windows evaluates the 3-zone velocity curve, scales for display DPI, accumulates fractional pixel remainders, and injects pixel-accurate `SendInput` movements.
5. **Contract Stability:** `CONTEXT.md` Section 6 is the single source of truth between `backend/` and `android/`. Neither agent may silently rename JSON fields, alter sign conventions, or add undocumented handshake steps.

---

## 3. Technology Choices

### Windows Backend (`backend/` — Owned by Claude)
* **Runtime:** Python 3.11+ on Windows 10/11.
* **WebSocket Server:** `websockets >= 14.0` using the modern `websockets.asyncio.server.serve` API (note: handler signature is `async def handler(connection)` and `process_request(connection, request)` — do **not** use deprecated legacy `websockets` v10 `(websocket, path)` signatures).
* **OS Input Injection:** Python standard library `ctypes` calling Win32 `user32.dll` (`SendInput`, `GetCursorPos`, `GetSystemMetrics`, `MapVirtualKeyW`, `SetProcessDpiAwarenessContext`).
* **LAN Discovery:** Python standard library `asyncio.DatagramProtocol` on UDP port `9877` (unicast reply to client subnet broadcast probes).
* **Optional Extras:** `pystray` + `Pillow` (only if `--tray` is enabled); `customtkinter` + `pystray` + `Pillow` for the desktop window (`[gui]` extra, bundled in `PcRemote.exe`, imported lazily so console mode and core tests need only `websockets`); PyWinRT (`winrt-runtime` + `winrt-Windows.Media.Control` & co., `[media]` extra, Windows only, bundled in `PcRemote.exe`, imported lazily on the media worker thread) for browser video control; `comtypes` (only if optional Milestone M2.8 UIA gain dampening is explicitly requested by the user).
* **Testing:** `pytest` and `pytest-asyncio`.

### Android Client (`android/` — Owned by Gemini)
* **Language & UI:** Kotlin 2.0+, Jetpack Compose (Material 3), `minSdk = 26`, `targetSdk = 35`.
* **Networking:** OkHttp `4.12+` (`OkHttpClient` WebSocket) + `java.net.DatagramSocket` on `Dispatchers.IO` for UDP port `9877` discovery.
* **JSON Serialization:** `kotlinx.serialization-json`.
* **Local Persistence:** Jetpack DataStore Preferences (or `SharedPreferences`) for last host IP/port, cached 4-digit PIN, sensitivity, scroll speed, natural scrolling, and haptics toggle.
* **Testing:** JUnit 4/5, `kotlinx-coroutines-test`, and Compose UI testing with `LoopbackMockTransport`.

---

## 4. Coding Conventions

### Python (`backend/`)
* Follow PEP 8 with full type annotations (`from __future__ import annotations`) on all public functions, dataclasses, and methods.
* Use `dataclasses` for parsed protocol messages and configuration objects (no Pydantic/ORM overhead needed unless already standard, keep runtime dependencies minimal).
* Use standard `logging` (`pcremote.*` loggers). Never log every `move` or `scroll` packet at `INFO` level (use `DEBUG` or sampled metrics so console I/O never stalls the event loop).
* Isolate Win32 `ctypes` calls inside `win32_input.py` behind the `InputBackend` protocol (`input_backend.py`) so all protocol, ballistics, and WebSocket server tests run cleanly using `LoggingMockInputController` without moving the host cursor.

### Kotlin (`android/`)
* Follow official Kotlin coding conventions and unidirectional data flow (`RemoteViewModel` exposing immutable `UiState` via `StateFlow`).
* Keep touch gesture math (`GestureProcessor.kt`) pure and decoupled from Compose UI widgets so pointer normalization (`px -> mm`), tap slop, two-finger scroll, and drag state transitions can be unit-tested deterministically on the JVM.
* Always iterate `PointerInputChange.historical` samples in chronological order before `change.position` and call `change.consume()`.

### Wire Protocol JSON
* UTF-8 JSON text frames only.
* `snake_case` field names everywhere.
* Every message must include `"type"` as a lowercase `snake_case` string matching `CONTEXT.md` Section 6.

---

## 5. Important Constraints

1. **Keep Security Simple (Personal Home Wi-Fi Scope):**
   * Use plain `ws://` over the local network. **Do not** add self-signed TLS (`wss://`), X.509 certificate generators, custom Android `TrustManager` certificate pinning, OAuth, or HMAC challenge-response handshakes.
   * Use the simple optional 4-digit PIN (`auth` message) defined in `CONTEXT.md`, with `--no-pin` / `"auth_enabled": false` supported for zero-prompt home usage.
   * Always reject incoming HTTP/WebSocket handshakes that carry an `Origin` header (`403 Forbidden`) to prevent browser websites from connecting locally.
2. **Explicit Scope Exclusions:**
   * No screen mirroring, remote desktop streaming, audio streaming, file transfer, automatic clipboard sync, background clipboard reads, clipboard history, rich clipboard transfers, IR/NFC, voice recognition backend, Wake-on-LAN, plugin systems, Lua/script execution, multi-OS backends, cloud relays, or SQLite/Room databases.
   * Allow only explicit, one-shot plain-text clipboard transfers with PC opt-in and actual PIN authentication.
3. **Windows Platform Realities:**
   * Set Per-Monitor DPI Awareness V2 (`SetProcessDpiAwarenessContext(-4)`) once at process startup before querying screen metrics or cursor coordinates.
   * Run as a normal user process (not a Windows Service and not requiring Administrator elevation). Document clearly that Windows UIPI blocks synthetic input into elevated Administrator windows (e.g., Task Manager) unless the user launches the backend elevated.
   * Never call synchronous COM / Windows UI Automation APIs on the `asyncio` WebSocket event-loop thread.

---

## 6. Agent Responsibilities & Boundaries

| Area | Owner | Rules |
| :--- | :--- | :--- |
| `AGENTS.md`, `CONTEXT.md`, `IMPLEMENTATION_PLAN.md` | Shared (Authored by Gemini in Phase 1) | Both agents must read all three files before starting work and update `CONTEXT.md` Section 10 as milestones finish. |
| `backend/**` | **Claude** (Phase 2) | Claude implements, tests, and verifies all Python backend modules. Gemini must not edit `backend/` during Phase 3 unless fixing a documented integration defect approved by the user. |
| `android/**` | **Gemini** (Phase 3) | Gemini implements, tests, and polishes the Android client **after** Claude completes core Phase 2 milestones (M2.1–M2.7). Claude must not create or modify `android/`. |
| Wire Contract (`CONTEXT.md` §6) | Frozen Baseline | If Claude discovers an unavoidable OS constraint requiring a contract adjustment during Phase 2, Claude must update `CONTEXT.md` §6 explicitly and note the change in §10 before Phase 3 begins. |

---

## 7. Testing Expectations

* **No Cursor Hijacking in Automated Tests:** Automated test runs (`pytest`) must default to `LoggingMockInputController` (or mock `ctypes` structures). Only dedicated opt-in manual smoke scripts or `--live-input` tests should move the real Windows cursor.
* **Milestone Gate Rule:** A milestone is not complete until all unit and integration tests specified for that milestone in `IMPLEMENTATION_PLAN.md` pass with zero errors.
* **Required Backend Coverage Areas:** JSON schema validation & malformed input resilience, 3-zone ballistics math & sub-pixel remainder carry-over, `SendInput` `ctypes` struct packing (64-bit `INPUT` union size = 40 bytes on x64 Windows!), Unicode BMP + emoji surrogate pair splitting, `TCP_NODELAY` socket configuration, PIN auth + `4001` rejection, clean session takeover (`4002`), disconnect button-release cleanup, and UDP discovery probe/announce.
* **Required Android Coverage Areas:** JSON serialization round-trips against exact `CONTEXT.md` examples, `px -> mm` touch delta conversion and gesture state machine (tap, right-click, 2-finger scroll, drag), ViewModel connection/reconnection state transitions, and offline UI testing via `LoopbackMockTransport`.

---

## 8. Rules Against Unnecessary Complexity

* **FORBIDDEN Python packages:** `pyautogui`, `pynput`, `fastapi`, `flask`, `django`, `sqlalchemy`, `zeroconf`, `pydantic` (keep `pyproject.toml` lean: `websockets` as the sole required runtime dependency!).
* **FORBIDDEN Android libraries:** Retrofit, Room, Dagger/Hilt (a 6-screen-or-less utility with 3 singletons needs manual constructor injection in ~20 lines, not annotation-processor DI!).
* **FORBIDDEN abstractions:** Plugin registries, event buses, multi-OS factory hierarchies, custom binary framing protocols, or custom soft-keyboard layouts replacing Android's native IME.
* **Rule of Thumb:** If a helper class exists only to wrap another class 1-to-1 without adding testability (`InputBackend` / `RemoteTransport` are the two justified seams) or real logic, delete the wrapper.

---

## 9. Maintaining Architectural Consistency

1. **Before Starting Any Milestone:** Re-read `CONTEXT.md` §5–§6 and the specific milestone specification in `IMPLEMENTATION_PLAN.md`.
2. **Verify x64 Win32 Struct Alignment:** On 64-bit Python for Windows, `INPUT` contains a union of `MOUSEINPUT` (largest member, 32 bytes on x64 due to `ULONG_PTR dwExtraInfo` alignment) + `DWORD type` + 4-byte padding = **40 bytes** (`ctypes.sizeof(INPUT) == 40`). Verify `SendInput` return values (`== nInputs`) in tests.
3. **Update Status Checkpoints:** At the end of each completed milestone, update its checkbox/status in `IMPLEMENTATION_PLAN.md` and `CONTEXT.md` §10 so the next session or agent has exact visibility into project state.
4. **For every M9 UI change and UI task prompt**, use the [interactive M9 mockup](docs/mockups/pcremote-m9-interactive.html) as the visual and interaction reference. Run `git fetch origin`, read the file from `origin/codex/m9-interactive-mockup` (reference commit `f784060`) and exercise it in a browser before editing. Follow the [M9 comparison steps](IMPLEMENTATION_PLAN.md#m9) and report the states checked. For missing states, reuse the existing patterns and follow the task's acceptance criteria.

---

## 10. Permanent Build, Signing & Release Rules

These rules govern all future builds and releases. Do not redesign the release pipeline, replace signing keys, or bypass CI checks. Reference guides: [docs/frontend/release-signing.md](docs/frontend/release-signing.md), [docs/backend/release.md](docs/backend/release.md), and [docs/frontend/in-app-updates.md](docs/frontend/in-app-updates.md).

### Ordinary Debug Builds vs. Distributable Release Builds
* **Ordinary development / PR / branch builds:**
  * Android runs `./gradlew testDebugUnitTest assembleDebug` (no release signing secrets required; uses non-tag default `versionName = "0.2.0"`, `versionCode = 2`). Never distribute a debug APK as a GitHub Release asset.
  * Backend runs `pytest` on Linux (`xvfb-run`) and Windows; local `--dry-run` / non-tag builds keep the default `0.2.0` package version.
* **Distributable release builds (GitHub Releases via `v*` tag):**
  * Triggered by pushing a single SemVer tag `vMAJOR.MINOR.PATCH` (or `vMAJOR.MINOR.PATCH-pre` for prereleases, no leading zeros in numeric identifiers) on `main`.
  * Both `.github/workflows/android.yml` and `.github/workflows/backend.yml` run from that same tag and attach all release artifacts to one combined GitHub Release.

### Android Release Signing, Upgrade Continuity & Data Preservation
* **Persistent signing certificate:** Release APKs MUST be built with `assembleRelease -Ppcremote.requireReleaseSigning=true` using the persistent repository keystore (V2 + V3 signing enabled, V1 disabled). Never fall back to debug signing, never publish an APK signed with `CN=Android Debug`, and never rotate or replace the signing keystore unless explicitly requested by the user.
* **Certificate verification:** CI verifies every release APK with `apksigner verify --verbose --print-certs` and rejects `CN=Android Debug`. Before declaring a release complete, confirm the published APK's signer SHA-256 certificate digest matches the previous release.
* **In-place upgrade & data preservation:** Keep `applicationId = "com.pcremote.client"`, `isMinifyEnabled = false`, and the persistent signing certificate unchanged so Android upgrades in-place without uninstalling or losing DataStore preferences, saved PCs, PINs, Tailscale configuration, favorites, shortcuts, or gesture settings.

### Versioning & Cross-Platform Consistency
* **Single version source:** Both Android and Windows release artifacts MUST carry the exact same version derived from the Git tag (`vX.Y.Z` → `X.Y.Z`).
* **Monotonic Android `versionCode`:** Computed by `.github/workflows/android.yml` as `MAJOR * 100000 + MINOR * 1000 + PATCH * 10 + suffix` (`suffix = 9` for stable releases, `1..8` for prereleases; `MINOR < 100` and `PATCH < 100`). Every new release MUST strictly increase `versionCode` over the prior release.
* **Strict SemVer tags:** Tags must match `^v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[0-9A-Za-z.-]+)?$` without ambiguous leading zeros (e.g. never `v01.5.0` or `rc.01`), matching `UpdateModels.kt` validation.

### Windows Executable Metadata & Packaging
* **PE VersionInfo metadata:** Every distributable `PcRemote.exe` MUST be built with PyInstaller `--version-file` generated by `backend/packaging/make_version_info.py` after stamping `backend/src/pcremote/__init__.py` (`__version__`) from the tag.
* **Required PE fields:** `CompanyName = "PcRemote"`, `ProductName = "PcRemote"`, `FileDescription = "PcRemote Windows Remote Server"`, `OriginalFilename = "PcRemote.exe"`, plus non-empty `FileVersion` and `ProductVersion` matching the release tag, verified via `[System.Diagnostics.FileVersionInfo]::GetVersionInfo(...)`.
* **Pinned build dependencies:** Keep `backend/requirements-build.txt` hash-pinned (`pip install --require-hashes`) whenever `pyproject.toml` dependencies change.

### Artifact Naming, Checksums & In-App Updater Compatibility
* **Required GitHub Release assets (exact names):**
  * `PcRemote.apk` and `PcRemote.apk.sha256`
  * `PcRemote.exe` and `PcRemote.exe.sha256`
* **In-app updater contract:** Do not rename `PcRemote.apk` or `PcRemote.apk.sha256`, do not publish stable releases as prerelease/draft if they should be auto-discovered, and ensure `PcRemote.apk.sha256` agrees with the GitHub Release asset API `digest`. The Android updater (`GitHubReleaseClient.kt` / `ApkVerifier.kt`) strictly checks HTTPS GitHub origins, exact `PcRemote.apk` name, SHA-256 integrity, `com.pcremote.client` package ID, `minSdk`, strictly increasing `versionCode`, `SemVer(versionName) == SemVer(tagName)`, and signing certificate continuity.

### GitHub Actions & Linux Runner Compatibility
* **Cross-platform import safety:** `.github/workflows/backend.yml` (`test` job) and `.github/workflows/android.yml` (live `--dry-run` backend job) execute `backend/src/pcremote/` on `ubuntu-latest`. Any Windows-only API (`ctypes.WINFUNCTYPE`, `ctypes.windll`, `winreg`, `winrt.*`, `comtypes`) MUST be guarded by `sys.platform == "win32"` or lazy/conditional attribute lookup so all modules import and pass non-Windows tests cleanly on Linux.

### Secure Signing Credential Handling
* **Never commit secrets:** Never commit `.jks`, `.keystore`, `.p12`, `.pfx`, `.pem`, `.key`, `android/keystore.properties`, or `android/signing.properties`. Verify `git status` before staging/committing.
* **CI secret hygiene:** CI reads `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` from GitHub Actions secrets, decodes the keystore only into `$RUNNER_TEMP` with `chmod 600`, passes credentials via `PCREMOTE_KEYSTORE_*` environment variables (never CLI arguments or logs), and deletes the temporary keystore in an `if: always()` step.

### Required Pre-Release Validation & Release Gate
* Follow `IMPLEMENTATION_PLAN.md` §E before tagging a release: backend test suite (fake input/clipboard), Android unit tests + `lintDebug` + build, loopback integration checks when wire/auth/transport/updater behavior changed, and `git diff --check`.
* Never bypass failing CI checks or publish incomplete, unsigned, or debug-signed release artifacts. After pushing a `v*` tag, verify both `Android` and `Backend` GitHub Actions workflows succeed, all four release assets and checksums are attached and match, `PcRemote.apk` preserves the persistent signing certificate, and the release metadata satisfies the in-app updater.
