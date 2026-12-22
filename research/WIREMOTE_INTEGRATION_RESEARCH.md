# R5: Wiremote Integration Research (`PcRemote`)

> **Scope:** Research-only inspection of `Wiremote` (`local Wiremote checkout`) to determine whether its Windows audio, media, or other functionality can/should be reused in `PcRemote`.  
> **Repo Constraint Baseline:** Checked against `c:\Dev\projects\PcRemote\AGENTS.md`, `CONTEXT.md`, and `backend/` + `android/` codebases.

---

## 1. Executive Summary & Confirmed vs. Assumed Status

**Wiremote** is a cross-platform (Windows/Linux) **.NET 10 / C#** self-contained web-UI remote control server (MIT License) bundling an embedded vanilla-JS web app (`HttpListener` on port `8765`) and a `Fleck` WebSocket server (port `8766`).

**Bottom-Line Conclusion:**
* **Do NOT directly run, wrap, or embed Wiremote's runtime/binaries inside PcRemote** (Option 1) and **do NOT embed a C#/.NET helper** (Option 2 runtime). Doing so introduces a ~60–100+ MB .NET 10 runtime footprint (or SDK build dependency), port/HTTP `urlacl` Admin friction, a second protocol, and **severe security regressions** (including an authentication bypass in `Server.cs` when no client is connected and zero WebSocket `Origin` validation).
* **DO selectively reuse Wiremote's proven Win32/COM/SMTC design patterns** (Option 2 logic-level / Option 3 native Python reimplementation) if PcRemote expands into audio/media feedback—specifically its `MMDeviceEnumerator` + `AudioEndpointVolume` + `AudioSessionManager` flow, `IPolicyConfig` COM GUIDs/vtable layout, and SMTC + `SendInput` fallback strategy—while **fixing bugs discovered in Wiremote's implementation** (e.g., PID-keyed session collisions and missing `Origin`/`TCP_NODELAY`/constant-time auth checks).
* If full PC dashboard controls (display switching, WMI brightness, power timers, browser UI without an Android app) are desired alongside PcRemote's couch touchpad, **keeping the projects separate** (Option 4) is clean and zero-cost, though running Wiremote untrusted on a LAN has critical security caveats noted below.

### Epistemic Classification

| Category | Items |
| :--- | :--- |
| **Confirmed Findings** *(inspected source & verified docs)* | Wiremote `LICENSE` (MIT, 2026); `Wiremote.csproj` (`net10.0-windows10.0.19041.0`, `PublishSingleFile`, `SelfContained`, `Fleck 1.2.0`, `NAudio 3.0.1`, `NAudio.Wasapi 3.0.1`, `System.Management 9.0.0`); `Audio.Windows.cs` (NAudio Core Audio wrappers + reflection `CreateNotificationClient` + undocumented `IPolicyConfig` COM); `Interop.Windows.cs` (`CPolicyConfigClient` CLSID + `IPolicyConfig` vtable); `Media.Windows.cs` (WinRT GSMTC + `SendInput` fallback); `Input.Windows.cs` (relative `SendInput`, non-atomic delays, no `release_all`); `Server.cs` (auto-auth bypass when `authenticatedSockets.IsEmpty`, no `Origin` check, non-constant-time token compare); `HttpServer.cs` (`HttpListener` + unauthenticated `/thumbnail`); `Program.cs` (Admin `netsh http add urlacl` + firewall setup). NuGet package licenses for `Fleck` and `NAudio` confirmed MIT. |
| **Assumptions** | Single-file self-contained .NET 10 Windows x64 executable size (~60–100+ MB range typical for `SelfContained=true` .NET 10 builds; not compiled locally during this research-only pass). |
| **Unverified / Version-Dependent Unknowns** | Whether Wiremote's undocumented `IPolicyConfig` COM slot layout (`CLSID 870af99c-171d-4f9e-af0d-e63df40c2bc9`, `IID f8679f50-850a-41cf-9c72-430f290290c8`) remains invariant across future Windows 11 24H2/25H2+ builds. Whether `Audio.Windows.cs`'s private `MMDeviceEnumerator.CreateNotificationClient` reflection call breaks in future `NAudio` major versions. |

---

## 2. Concrete Source File References

### Wiremote (`local Wiremote checkout\`)
* `Wiremote/LICENSE` (lines 1–21): MIT License (`Copyright (c) 2026 wirekurosastak`).
* `Wiremote/Wiremote.csproj`:
  * Lines 5–6: `net10.0` (non-Windows) / `net10.0-windows10.0.19041.0` (Windows; provides built-in WinRT SDK projections for `Windows.Media.Control`).
  * Lines 12–13: `<PublishSingleFile>true</PublishSingleFile>`, `<SelfContained>true</SelfContained>`.
  * Lines 17–24: NuGet dependencies `Fleck` `1.2.0`, `NAudio` `3.0.1`, `NAudio.Wasapi` `3.0.1`, `System.Management` `9.0.0`.
  * Line 35: `<EmbeddedResource Include="wwwroot\**" />`.
* `Wiremote/Program.cs`:
  * Lines 18–30, 108–135: Checks `IsAdministrator()`; if elevated, executes `netsh http add urlacl url=http://*:8765/ ...` and adds `advfirewall` TCP rules for ports `8765`/`8766`. Otherwise prints a warning (non-elevated `HttpListener` on `+`/`*` fails with `Access Denied` unless URLACL was pre-registered).
  * Lines 47–53, 63–72: Initializes `Server.InitAuthToken()`, `AudioService`, `BrightnessService`, `PowerService`, `InputService`, `DisplayManager`, `MediaService`, `HttpServer`, and `Server.StartWebSocketServer()`.
* `Wiremote/Server.cs`:
  * Lines 9–10: Hardcoded `HTTP_PORT = 8765`, `WS_PORT = 8766`.
  * Lines 22–45: `InitAuthToken()` generates 16-hex-char token (`Guid.NewGuid().ToString("N")[..16]`) saved to `wiremote.token`.
  * Lines 73–100: `WebSocketServer("ws://0.0.0.0:8766")` via `Fleck`; **no HTTP `Origin` check** on `OnOpen`; no `TCP_NODELAY` configuration.
  * Lines 125–151: `auth` command checks `tokenMatches || isFirstDevice` (`authenticatedSockets.IsEmpty`), using non-constant-time `==`. **Any client connecting first bypasses token verification.**
  * Lines 161–176: Unauthenticated commands also hit `if (authenticatedSockets.IsEmpty)` and **auto-authenticate** (`auto-authenticated`), bypassing auth completely whenever Wiremote is idle.
* `Wiremote/HttpServer.cs`:
  * Lines 9–20: `HttpListener` prefix `http://*:8765/`.
  * Lines 35–49: `GET /thumbnail` serves `MediaService.GetCurrentThumbnail()` with **no authentication check**.
  * Lines 51–66: Serves embedded `wwwroot` static assets via `WebUI.cs`.
* `Wiremote/Audio.Windows.cs` (530 lines):
  * Lines 12–15, 54–95: Uses `NAudio.CoreAudioApi.MMDeviceEnumerator` (`GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia)`), `AudioEndpointVolume.OnVolumeNotification`, and reflection (`typeof(MMDeviceEnumerator).GetMethod("CreateNotificationClient", ...)`) for hotplug / default-device change events.
  * Lines 24, 126–156: `_sessionCache` is `Dictionary<uint, SessionInfo>` keyed by `pid` (`s.GetProcessID`). Skips registering additional sessions sharing the same PID; filters out `rtkuwp`, `searchhost`, `startmenuexperiencehost`, `shellexperiencehost` (line 343).
  * Lines 238–306: Master volume get/set/delta/mute (`MasterVolumeLevelScalar`, `Mute`).
  * Lines 349–419: Per-app session mixer (`s.SimpleAudioVolume.Volume`, `s.SimpleAudioVolume.Mute`). Note: `set_session_volume` handler (line 524) does not call `BroadcastSessions()`.
  * Lines 421–485: Device enumeration (`EnumerateAudioEndPoints`) and switching via `Interop.IPolicyConfig`.
* `Wiremote/Interop.Windows.cs`:
  * Lines 16–35: Undocumented COM `CPolicyConfigClient` (`870af99c-171d-4f9e-af0d-e63df40c2bc9`) and `IPolicyConfig` (`f8679f50-850a-41cf-9c72-430f290290c8`) with slots 1–10 stubbed to align slot 11 `SetDefaultEndpoint`.
* `Wiremote/Media.Windows.cs`:
  * Lines 32–171: `GlobalSystemMediaTransportControlsSessionManager.RequestAsync()`, `CurrentSessionChanged`, `MediaPropertiesChanged`, `PlaybackInfoChanged`, `TryGetMediaPropertiesAsync()`, thumbnail stream read (`<= 2_000_000` bytes; minor bug on line 135 writes `_currentThumbnailBytes = null` outside `_thumbLock`).
  * Lines 175–264: `TryTogglePlayPauseAsync`, `TrySkipNextAsync`, `TrySkipPreviousAsync`, and `MediaSeek` (`TryChangePlaybackPositionAsync` with 400 ms rate limit + elapsed-time extrapolation), with `InputService.MediaKey` / `3× VK_LEFT`/`VK_RIGHT` fallback.
* `Wiremote/Input.Windows.cs`:
  * Lines 63–145: Plain relative `MOUSEEVENTF_MOVE` (triggers Windows acceleration), `Task.Delay(50)`/`30` between key/mouse down and up, `extended = false` on `KeyboardKey(VK_LEFT/VK_RIGHT)`, no UTF-16 surrogate handling, and `RemoveSession` (line 104) only clears `_mouseAcc` without releasing held mouse buttons.
* `Wiremote/wwwroot/app.js` (lines 1–1539) & `Wiremote/wwwroot/index.html` (lines 1–363): Browser SPA client using `ws://${location.hostname}:8766` and `localStorage`.

### PcRemote (`c:\Dev\projects\PcRemote\`)
* `AGENTS.md` (§2, §3, §5, §8): Sole required Python dep `websockets >= 14.0`, forbidden Python libs, no TLS bloat, user-mode process, `Origin` rejection, zero stuck inputs.
* `backend/pyproject.toml` (lines 1–23): `websockets>=14.0` sole core dep; `pystray`/`Pillow` optional `--tray`.
* `backend/src/pcremote/server.py` (lines 136–285): `Origin` `403` rejection, constant-time `secrets.compare_digest` PIN auth, `TCP_NODELAY = 1`, `4001`/`4002` lifecycle, `finally:` `release_all()`.
* `backend/src/pcremote/input_backend.py` (lines 61–142) & `win32_input.py` (lines 1–363): Pure `ctypes` Win32 `SendInput`, 40-byte x64 `INPUT` struct, Per-Monitor DPI V2, `absolute_delta`, `LoggingMockInputController`.

---

## 3. APIs, Protocols & Documentation Links

* **Wiremote Repository & License:** `Wiremote/LICENSE` (MIT), `Wiremote/README.md` (`https://github.com/wirekurosastak/Wiremote`).
* **Wiremote Dependencies (all MIT):**
  * `NAudio` / `NAudio.Wasapi`: <https://github.com/naudio/NAudio>
  * `Fleck`: <https://github.com/statianzo/Fleck>
* **Windows Core Audio / WASAPI COM APIs:**
  * `IMMDeviceEnumerator` / `IAudioEndpointVolume`: <https://learn.microsoft.com/en-us/windows/win32/api/endpointvolume/nn-endpointvolume-iaudioendpointvolume>
  * `IAudioSessionManager2`: <https://learn.microsoft.com/en-us/windows/win32/api/audiopolicy/nn-audiopolicy-iaudiosessionmanager2>
  * `ISimpleAudioVolume`: <https://learn.microsoft.com/en-us/windows/win32/api/audioclient/nn-audioclient-isimpleaudiovolume>
* **Windows SMTC (`Windows.Media.Control`):**
  * <https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager>
* **Python Core Audio Options (for Option 3):**
  * `pycaw` (depends on `comtypes` + `psutil`): <https://pypi.org/project/pycaw/>
  * PyWinRT (`winrt-Windows.Media.Control`): <https://pypi.org/project/winrt-Windows.Media.Control/>

---

## 4. Technical Analysis

### 4.1 What Wiremote Actually Implements Under the Hood

1. **Audio (`Audio.Windows.cs` + `Interop.Windows.cs`):**
   * Wiremote does **not** write low-level WASAPI COM wrappers from scratch in `Interop.Windows.cs`—it delegates `IMMDeviceEnumerator`, `IAudioEndpointVolume`, `IAudioSessionManager2`, `IAudioSessionControl`, and `ISimpleAudioVolume` entirely to **NuGet `NAudio` 3.0.1 + `NAudio.Wasapi` 3.0.1**.
   * The only manual COM definition in `Interop.Windows.cs` is the **undocumented** `IPolicyConfig` (`CLSID 870af99c-171d-4f9e-af0d-e63df40c2bc9`, `IID f8679f50-850a-41cf-9c72-430f290290c8`) used solely for switching the Windows default audio output device (`SetDefaultDevice`).
   * Worthwhile patterns to note: filtering out Windows shell noise processes (`rtkuwp`, `searchhost`, `startmenuexperiencehost`, `shellexperiencehost`), `DataFlow.Render + Role.Multimedia` targeting, and pushing updates on `OnVolumeNotification` / `IAudioSessionEventsHandler` rather than polling.
   * **Confirmed Wiremote Bugs Not to Port:** Keying `_sessionCache` strictly by `pid` drops distinct sessions in multi-session/multi-tab apps; `set_session_volume` forgets to broadcast updated session state.
2. **Media (`Media.Windows.cs`):**
   * Uses .NET 10 Windows SDK target (`net10.0-windows10.0.19041.0`) for WinRT `Windows.Media.Control` SMTC.
   * Clean dual-path design: tries SMTC (`TryTogglePlayPauseAsync`, `TrySkipNextAsync`, `TrySkipPreviousAsync`, `TryChangePlaybackPositionAsync`) and falls back to Win32 `SendInput` (`VK_MEDIA_*` or `VK_LEFT`/`VK_RIGHT`) when no SMTC session handles the action.
   * Serves artwork via HTTP `/thumbnail?ts=...` instead of embedding binary blobs inside WebSocket JSON frames.
3. **Input (`Input.Windows.cs`) & Networking (`Server.cs` / `HttpServer.cs`):**
   * Strictly inferior to PcRemote's existing implementation: lacks DPI awareness, lacks `absolute_delta` double-acceleration bypass, lacks `TCP_NODELAY`, lacks `KEYEVENTF_EXTENDEDKEY` on arrow keys, lacks UTF-16 surrogate pairs, lacks disconnect `release_all()`, and lacks UDP LAN discovery.

### 4.2 Security Posture Comparison (Wiremote vs. PcRemote)

| Security Property | Wiremote (`Server.cs` / `HttpServer.cs` / `Program.cs`) | PcRemote (`server.py` / `config.py`) |
| :--- | :--- | :--- |
| **Authentication Enforcement** | **Broken when idle:** `isFirstDevice = authenticatedSockets.IsEmpty` (`Server.cs` line 126) and auto-auth fallback (line 164) grant full control (including **Power shutdown/BIOS reboot**) to **any** LAN client or browser tab whenever no controller is connected. | **Strict:** When `auth_enabled = true`, every client must send matching 4-digit PIN within 10s (`server.py` lines 182–206); max 3 attempts -> `4001`. |
| **Token / PIN Comparison** | `clientToken == AuthToken` (non-constant-time). | `secrets.compare_digest` (`server.py` line 192). |
| **Browser CSWSH (`Origin`) Protection** | **None.** `Fleck` accepts WebSockets with any `Origin` header -> vulnerable to malicious webpage hijacking `ws://127.0.0.1:8766` when idle. | **Enforced (`403 Forbidden`)** on both `/ws` and `/health` (`server.py` lines 137–139). |
| **HTTP Asset / Artwork Auth** | `/thumbnail` on `http://*:8765/thumbnail` has **no auth** (`HttpServer.cs` lines 35–49). | Only `/health` (non-sensitive hostname/version) exposed over HTTP. |
| **Privilege Level** | Prompts for **Administrator** on first run for `netsh http add urlacl` (`HttpListener` requirement) and firewall rules (`Program.cs` lines 20–30, 108–135). | **Standard user process** (`CONTEXT.md` §8.1); no `http.sys` URLACL needed. |

---

## 5. Alternatives Evaluated (The 4 Integration Options)

### Option 1: Direct Integration (Running Wiremote Alongside or Wrapping It as a Subprocess)
* **Mechanism:** Ship `Wiremote.exe` alongside PcRemote or proxy commands from Python -> Wiremote WS (`8766`) / stdio.
* **Pros:** Instant access to NAudio Core Audio, `IPolicyConfig`, SMTC, brightness, display, and power without writing Python COM/WinRT code.
* **Cons:**
  * Introduces a huge **.NET 10 self-contained binary** (~60–100+ MB) or forces users to install .NET 10 Desktop Runtime.
  * Running Wiremote's `Server.cs` / `HttpServer.cs` directly exposes **critical security vulnerabilities** (auto-auth when idle, missing `Origin` check, PowerService RCE/shutdown risk) and triggers `HttpListener` Admin `urlacl` errors.
  * Even wrapping Wiremote over localhost WebSocket duplicates WebSocket stacks, complicates lifecycle/teardown/tray UX, and breaks `--dry-run` / Linux CI testing.
* **Verdict:** **Reject.**

### Option 2: Selective Code Reuse (Porting C# vs. Embedding Stripped Helper vs. Porting Patterns)
* **Sub-option 2A — Embedding a stripped C# Audio/Media sidecar (`Audio.Windows.cs` + `Media.Windows.cs` over stdin/stdout JSON):**
  * Eliminates `Server.cs`/`HttpServer.cs`/`PowerService` security flaws, **but** still requires maintaining a C#/.NET 10 build pipeline + `NAudio` NuGet packages + multi-process IPC + ~60+ MB self-contained EXE alongside Python. Overkill for PcRemote.
* **Sub-option 2B — Porting C# source directly:**
  * Cannot compile C# in Python without `pythonnet`/CLR hosting (heavier than pure Python).
* **Sub-option 2C — Selective Design & API Pattern Reuse (Recommended form of reuse):**
  * Under Wiremote's permissive **MIT License**, PcRemote can directly port the **exact Win32/COM/SMTC patterns** from `Audio.Windows.cs`, `Interop.Windows.cs`, and `Media.Windows.cs` into Python (`pcremote/`), notably:
    1. `Media.Windows.cs` SMTC-first + `SendInput` fallback + timeline extrapolation formula.
    2. `Audio.Windows.cs` `DataFlow.Render + Role.Multimedia` endpoint monitoring, shell-process blacklist, and `IAudioSessionManager2`/`ISimpleAudioVolume` mixer structure (fixing Wiremote's `pid`-collision bug by keying on session instance ID / `(pid, session_identifier)`).
    3. `Interop.Windows.cs` `IPolicyConfig` CLSID/IID/vtable layout if audio output device switching is ever added.
* **Verdict:** **Reject C# binary/sidecar embedding; ADOPT MIT-licensed API/logic patterns in Python.**

### Option 3: Native Python Reimplementation (`ctypes` COM / `pycaw` + `winrt-*`)
* **Mechanism:** Implement `MediaBackend` / `AudioBackend` protocols in `backend/src/pcremote/` (with in-memory mocks for `--dry-run` and `pytest`, matching `input_backend.py`) on isolated background thread(s):
  * **3A (Pure `ctypes` COM for WASAPI + optional `winrt-Windows.Media.Control` for SMTC):**
    * WASAPI (`IMMDeviceEnumerator`, `IAudioEndpointVolume`, `IAudioSessionManager2`, `ISimpleAudioVolume`, `IPolicyConfig`) uses only stdlib `ctypes` (~250–350 lines of COM vtable definitions), keeping **zero extra runtime dependencies** for volume/mixer/device switching.
    * SMTC uses optional `winrt-Windows.Media.Control` (+ `winrt-Windows.Foundation`) behind lazy import with `VK_MEDIA_*` fallback (just like `tray.py`).
  * **3B (`pycaw` + `comtypes` + `psutil` + `winrt-*`):**
    * Faster to write for WASAPI (~80–120 lines), at the cost of adding `pycaw`, `comtypes`, and `psutil` as optional dependencies.
* **Pros:** Single Python runtime, zero Admin/`urlacl` prompts, preserves PcRemote's strict `Origin` + PIN security and `TCP_NODELAY` hot path, fully mockable in `pytest` on any OS.
* **Cons:** Requires careful COM apartment isolation (MTA for WinRT SMTC, dedicated thread for Core Audio callbacks) and ~200–400 lines of new Python code + protocol extension.
* **Verdict:** **Best technical path if PcRemote adds rich media/audio controls.**

### Option 4: Keeping the Projects Separate
* **Mechanism:** PcRemote stays a focused, zero-bloat Android couch touchpad/keyboard/media-key remote; Wiremote remains an independent C# browser-based PC dashboard.
* **Pros:** Zero maintenance burden, zero new Python dependencies, zero protocol churn, preserves PcRemote's simplicity (`CONTEXT.md` §1).
* **Cons:** PcRemote Android users do not get Now-Playing metadata, seeking, per-app volume mixer, or output-device switching inside the native Android app.
* **Verdict:** **Best default until/unless rich media/mixer features are explicitly prioritized for PcRemote v2.**

---

## 6. Limitations & Risks

1. **Undocumented `IPolicyConfig` Risk:** Both Wiremote (`Interop.Windows.cs`) and any Python port of audio device switching rely on Microsoft's undocumented `IPolicyConfig` COM interface (`{870af99c-...}` / `{f8679f50-...}`). Microsoft does not guarantee ABI stability across major Windows releases.
2. **Wiremote Session-Keying Bug:** Replicating `Audio.Windows.cs` naively (`Dictionary<uint, SessionInfo>` keyed by `pid`) breaks multi-session apps (e.g., Chrome/Brave tabs or multiple audio streams under one PID). Any PcRemote implementation must key by session instance identifier.
3. **NAudio Reflection Coupling:** `Audio.Windows.cs` line 72 invokes a non-public `CreateNotificationClient` method via reflection on `NAudio.CoreAudioApi.MMDeviceEnumerator`; in Python (`ctypes` or `comtypes`), device notifications should cleanly implement `IMMNotificationClient` directly.
4. **Scope Creep Risk:** Wiremote also includes display switching (`DisplayManager`), WMI monitor brightness (`Brightness`), and PC shutdown timers (`Power`). Pulling those into PcRemote directly contradicts `CONTEXT.md` §1 ("single focused touchpad UI") and expands security blast radius.

---

## 7. `AGENTS.md` Constraint Alignment

| Rule (`AGENTS.md`) | Option 1 (Direct/Wrap) | Option 2 (C# Sidecar) | Option 3 (Python Reimpl.) | Option 4 (Separate) |
| :--- | :--- | :--- | :--- | :--- |
| **§3 / §8 Sole Runtime Dep (`websockets >= 14.0`)** | **Violates** (.NET 10 + Fleck + NAudio) | **Violates** (.NET 10 + NAudio) | **Aligned** if `ctypes` COM + optional `[media]` `winrt-*` (like `--tray`) | **Aligned** |
| **§2.1 Simplicity First (~100–250 line modules)** | **Violates** (dual servers/runtimes) | **Violates** (multi-language IPC) | **Aligned** (1–2 small modules behind `Protocol` seam) | **Aligned** |
| **§5.1 Security (PIN auth + `Origin` 403)** | **Severely Violates** (`Server.cs` auto-auth + no `Origin` check) | **Neutral** (if Python owns WS server) | **Aligned** (uses PcRemote's `server.py`) | **Aligned** |
| **§5.3 User-mode process (no Admin)** | **Violates** (`HttpListener` needs Admin `urlacl`) | **Aligned** (no `HttpListener`) | **Aligned** | **Aligned** |
| **§7 OS-isolated `pytest` (`--dry-run`)** | **Violates** | **Hard** (needs Windows `.exe`) | **Aligned** (via `MediaBackend` mock) | **Aligned** |

---

## 8. Estimated Complexity & Recommendations

1. **Recommended Decision:** **Option 4 (Keep Projects Separate) for PcRemote v1**, combined with **Option 2C + Option 3A (Selective Pattern Reuse -> Native Python Reimplementation)** if and when PcRemote v1.1/v2 adds rich media/audio controls.
2. **Concrete Scope to Borrow from Wiremote (MIT-licensed patterns only):**
   * **Keep:** SMTC session management + `TryChangePlaybackPositionAsync` extrapolation + `VK_MEDIA_*` fallback (`Media.Windows.cs`), WASAPI master/session volume flow + shell-process filter (`Audio.Windows.cs`), and `IPolicyConfig` CLSID/IID (`Interop.Windows.cs`) if device switching is ever requested.
   * **Leave Behind:** `Fleck`, `HttpListener`/`urlacl`, `Server.cs` auth model, `Input.Windows.cs`, `PowerService`, `DisplayManager`, `BrightnessService`, and the .NET 10 runtime.
3. **Estimated Effort (if Option 3A is executed in PcRemote):**
   * **Media Metadata + SMTC Playback + Master Volume (`ctypes` WASAPI + optional `winrt-Windows.Media.Control`):** ~2–4 days (including `MediaBackend` mock, `pytest` tests, additive protocol messages, and Android compact Now-Playing strip).
   * **Per-App Mixer + Default Output Device Switcher (`ISimpleAudioVolume` + `IPolicyConfig`):** +2–3 days (plus Android UI sheet).

---

## 9. Open Questions / Unverified Version-Dependent Details

1. **Product Scope Decision:** Does PcRemote actually want per-app volume mixer and audio-output-device switching (desktop/tray-style controls) on the Android touchpad screen, or only Now-Playing metadata + play/pause/skip + master volume?
2. **`IPolicyConfig` Compatibility:** If output-device switching is ever ported, verify `IPolicyConfig` (`{870af99c-171d-4f9e-af0d-e63df40c2bc9}`) slot 11 (`SetDefaultEndpoint`) on the target Windows 10/11 build, as Windows 11 audio policy internals are undocumented.
3. **Dependency Exception Policy:** Confirm whether optional `[project.optional-dependencies] media = ["winrt-Windows.Media.Control", "winrt-Windows.Foundation"]` (matching `--tray`) is preferred, or whether even optional `pycaw`/`comtypes` is acceptable vs. pure stdlib `ctypes` COM for WASAPI.
4. **Wiremote Upstream Attribution:** If any concrete constants/structs (such as `IPolicyConfig` signature comments or logic ported closely from Wiremote) are adapted, include the MIT copyright notice (`Copyright (c) 2026 wirekurosastak`) per `Wiremote/LICENSE` lines 12–13.
