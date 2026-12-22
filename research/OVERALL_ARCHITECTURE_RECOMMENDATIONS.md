# Overall Architecture Recommendations (`PcRemote`)

> **Scope:** Consolidated architecture synthesis across R2 (Windows Media Controls), R3 (DriveCinema Integration), R4 (TCL 55C6K Google TV Remote), R5 (Wiremote Integration), R6 (Auto-Keyboard Popup), and R7 (Multi-Monitor Display Control).  
> **Mode:** Research-only consolidation. No production code, config, dependencies, or frozen `v1` wire contracts were modified.

---

## 1. Executive Summary & Epistemic Status

PcRemote's `v1` baseline (Phase 2 backend + Phase 3 Android client) is complete and tested in mock/loopback environments, with **Phase 4 real-hardware TV validation** ready to run next (`CONTEXT.md` §10). Across all six research tracks, the overarching architectural finding is:

1. **Preserve the lean `v1` core:** Keep Python runtime dependencies anchored at `websockets >= 14.0`, keep the `60–120 Hz` cursor `move` hot path 100% COM-free (`ctypes` `user32.dll`/`shcore.dll`), keep `ws://` simple without TLS bloat, and preserve TouchpadScreen's ~80–85% thumb-friendly touchpad surface.
2. **Extend via additive `v1`-compatible capabilities, not breaking rewrites or third-party runtimes:**
   * **Multi-monitor display targeting & guarded CCD topology** (`win32_display.py`, pure stdlib `ctypes`) fits PcRemote cleanly with zero new dependencies.
   * **Rich media & master volume** should use Windows **SMTC** (optional `[media]` `winrt-*` extra on an isolated MTA daemon thread, falling back to `VK_MEDIA_*`) + **WASAPI Core Audio** (`ctypes` COM on an isolated COM thread), reusing **MIT-licensed design patterns** from Wiremote while rejecting Wiremote's `.NET 10` runtime and insecure network/auth stack.
   * **Auto-keyboard popup** is *not* present in `v1`; if added, it must use causal + geometric + browser-chrome intent disambiguation (`Smart` / `Manual` / `Disabled`, defaulting to `Disabled` or non-intrusive `Manual` hint) so Brave New Tab works while ChatGPT sidebar toggles are suppressed.
   * **DriveCinema** requires **zero custom integration code**: `v1` already drives DriveCinema `:desktop`, while TV control belongs at the OS input layer.
   * **TCL 55C6K Google TV control** is best kept out of `v1` until Phase 4 completes; if added later inside `:android`, **`BluetoothHidDevice` (API 28+)** is the only approach offering a true 60–120 Hz cursor without violating `AGENTS.md` §5.1 (`no TLS/certs`).

### Confirmed vs. Assumed vs. Unverified Status

| Classification | Consolidated Baseline & Cross-Topic Items |
| :--- | :--- |
| **Confirmed** *(verified in repo files, Wiremote/DriveCinema sources, & official MS/Android/Chrome docs)* | • **PcRemote `v1` state:** `PROTOCOL_VERSION = 1` (`protocol.py:9`, `Messages.kt:9`); `Messages.kt:35` sets `ignoreUnknownKeys = true`; `OkHttpWebSocketTransport.kt:212-216` catches unknown `ServerMessage` discriminators; `server.py:233-235` returns `UNKNOWN_TYPE` without closing sessions; `precision_uia.py` does not exist; `PLAY_PAUSE`/`NEXT_TRACK`/`PREV_TRACK` exist in `protocol.py:22-24` & `Messages.kt:70-77` but are absent from `QuickControlsDock.kt:101-166`.<br>• **Win32/COM constraints:** `win32_input.py` loads only `user32`/`shcore` with Per-Monitor DPI V2 (`-4`) and 40-byte x64 `INPUT`; `SetDisplayConfig`/`QueryDisplayConfig` run as standard interactive user; `winrt-*` calls `_winrt.init_apartment()` (MTA) on import; `IUIAutomation::AddFocusChangedEventHandler` requires an MTA thread and triggers Chromium `AXMode`.<br>• **External references:** Wiremote (`MIT`, `.NET 10`) has `Server.cs` idle auto-auth bypass, zero `Origin` validation, Admin `urlacl`, PID-collision audio bug, and 3-display `DisplayManager` bugs; DriveCinema `:app` has no `MediaSession` and `PlayOnTv` (`TCP 8769`) is foreground-only `"PLAY"`; Android TV Remote v2 (`6466/6467`) uses mTLS + Protobuf + mDNS with **no mouse/pointer message**; `BluetoothHidDevice` (API 28+) supports Mouse + Keyboard + Consumer Control. |
| **Assumptions** | • Target PC runs an interactive Windows 10 (1809+) or 11 desktop session (not Session 0 service) with standard EDID HDMI/DP monitors.<br>• Brave/Chrome on target PC has not disabled `--disable-features=HardwareMediaKeyHandling`.<br>• ChatGPT web drawer toggle shifts focus asynchronously via JS/ARIA to `#prompt-textarea` or a sidebar input outside the clicked hamburger rect. |
| **Unverified / Version-Dependent** | • Real-hardware Phase 4 behavior on user's 3-display PC + TCL 55C6K + Android phone (tracked in detail in `OPEN_QUESTIONS.md`: Windows 11 22H2–24H2+ `DisplaySwitch`/CCD/DRR/HDMI HPD behavior, Brave 138+ `AXMode` CPU impact during 4K playback, Spotify seek reliability, VLC 3.0.x vs 4.0 SMTC, TCL 55C6K Android 12 vs 14 standby wake, phone OEM `bluetooth.profile.hid.device.enabled`, undocumented `IPolicyConfig` ABI stability). |

---

## 2. Concrete Source File References & Key APIs

### Inspected Codebases
* **PcRemote (`c:\Dev\projects\PcRemote`):**
  * Contracts & guides: `AGENTS.md`, `CONTEXT.md` (§1, §4, §5, §6, §8, §10), `IMPLEMENTATION_PLAN.md`.
  * Backend (`backend/`): `pyproject.toml`, `src/pcremote/__main__.py`, `config.py`, `protocol.py`, `server.py`, `input_backend.py`, `win32_input.py`, `win32_keys.py`, `ballistics.py`, `discovery.py`, `tray.py`.
  * Android (`android/app/src/main/java/com/pcremote/client/`): `MainActivity.kt`, `protocol/Messages.kt`, `data/SettingsStore.kt`, `data/UdpDiscoveryClient.kt`, `data/transport/RemoteTransport.kt`, `data/transport/OkHttpWebSocketTransport.kt`, `ui/RemoteViewModel.kt`, `ui/touchpad/TouchpadScreen.kt`, `ui/touchpad/GestureProcessor.kt`, `ui/controls/QuickControlsDock.kt`, `ui/keyboard/KeyboardSheet.kt`, `ui/connection/SettingsSheet.kt`, `ui/connection/ConnectionSheet.kt`, `app/build.gradle.kts`.
* **Wiremote (`...\Wiremote\`, MIT License):** `LICENSE`, `Wiremote.csproj`, `Program.cs`, `Server.cs`, `HttpServer.cs`, `Media.Windows.cs`, `Audio.Windows.cs`, `Interop.Windows.cs`, `DisplayManager.Windows.cs`, `Input.Windows.cs`.
* **DriveCinema (`MONHuN23/DriveCinema`):** `settings.gradle.kts`, `context.md`, `DESKTOP.md`, `TV_COMPATIBILITY.md`, `app/src/main/.../PlayOnTvReceiver.kt`, `RemoteKeyMapper.kt`, `PlayerActivity.kt`, `TvPairingServer.kt`, `shared/.../PlayOnTv.kt`, `PlayOnTvSession.kt`, `desktop/.../PlayerScreen.kt`, `DesktopKeys.kt`, `VlcPlayer.kt`, `MediaHostServer.kt`.

### Preserved Key APIs & Documentation Links
* **Windows Display (CCD & GDI, `user32.dll` / `shcore.dll`):**
  * `QueryDisplayConfig` / `GetDisplayConfigBufferSizes` / `DisplayConfigGetDeviceInfo` / `SetDisplayConfig`: <https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-querydisplayconfig>, <https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig>
  * `EnumDisplayMonitors` / `GetDpiForMonitor` / `ClipCursor`: <https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-enumdisplaymonitors>, <https://learn.microsoft.com/en-us/windows/win32/api/shellscalingapi/nf-shellscalingapi-getdpiformonitor>
* **Windows Media & Audio:**
  * SMTC (`GlobalSystemMediaTransportControlsSessionManager`): <https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager>
  * PyWinRT (`winrt-Windows.Media.Control`): <https://pypi.org/project/winrt-Windows.Media.Control/>
  * WASAPI COM (`IAudioEndpointVolume`, `IAudioSessionManager2`, `ISimpleAudioVolume`): <https://learn.microsoft.com/en-us/windows/win32/api/endpointvolume/nn-endpointvolume-iaudioendpointvolume>, <https://learn.microsoft.com/en-us/windows/win32/api/audiopolicy/nn-audiopolicy-iaudiosessionmanager2>
  * VLC HTTP Lua (`status.json`): <https://wiki.videolan.org/Documentation:Modules/http_intf> | Chromium Media Session: <https://web.dev/articles/media-session>
* **Windows UI Automation & Focus:**
  * `IUIAutomation::AddFocusChangedEventHandler` & UIA Threading: <https://learn.microsoft.com/en-us/windows/win32/api/uiautomationclient/nf-uiautomationclient-iuiautomation-addfocuschangedeventhandler>, <https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-threading>
  * `SetWinEventHook` / `GetGUIThreadInfo` / Chromium UIA (`AXMode`): <https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setwineventhook>, <https://developer.chrome.com/blog/windows-ui-automation>
* **Android / Google TV:**
  * `BluetoothHidDevice` (API 28+): <https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice> | USB HID Usage Tables: <https://usb.org/hid>
  * `tronikos/androidtvremote2` (`remotemessage.proto`): <https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/remotemessage.proto>

---

## 3. Cross-Cutting Reconciliation (The 4 Architectural Seams)

### Seam 1: Unified Protocol Evolution Strategy
* **Decision:** Keep `PROTOCOL_VERSION = 1` (`protocol.py:9`, `Messages.kt:9`) and evolve **additively and backward-compatibly** via an optional capability list on `hello` plus additive `type` messages, rather than bumping `version` to `2` and breaking v1 handshake pairing.
* **Verified Safety Mechanisms in Existing Code:**
  1. **Android JSON decoding:** `ProtocolJson` sets `ignoreUnknownKeys = true` (`Messages.kt:35`), so new fields on `HelloMessage` (e.g., `capabilities: List<String> = emptyList()`) parse cleanly on older clients.
  2. **Unknown server messages:** `OkHttpWebSocketTransport.kt:212-216` wraps `ProtocolJson.decodeFromString(ServerMessage.serializer(), text)` in `try/catch` and safely ignores unknown `ServerMessage` discriminators without disconnecting.
  3. **Unknown client messages:** `protocol.py:287-289` + `server.py:233-235` respond with `ErrorMessage("UNKNOWN_TYPE", ...)` without dropping an authenticated session, and `config.py:75` ignores unknown config keys.
* **Required Pre-Implementation Gate:** Per `AGENTS.md` §2.5 & §6, all new `hello.capabilities` flags (e.g., `"display_v1"`, `"media_v1"`, `"audio_v1"`, `"keyboard_hint_v1"`) and additive message types (`get_displays`, `focus_display`, `now_playing`, `volume_state`, `keyboard_hint`, etc.) **must be specified in `CONTEXT.md` §6 and logged in §10** before implementation begins. Android UI must hide gated controls unless the server advertises the matching capability in `hello`.

### Seam 2: Unified Thread & COM Apartment Topology
To protect the `60–120 Hz` `move` hot path (`~0.15 ms` budget) and prevent Windows COM apartment collisions (`RPC_E_CHANGED_MODE = 0x80010106`), PcRemote's Windows process must obey a strict thread-boundary topology:

```text
[Main asyncio Event-Loop Thread]  <-- 100% COM-FREE!
  ├─ websockets server (move/click/scroll/key/text/ping)
  ├─ PointerBallistics + Win32InputController (user32/shcore ctypes only)
  ├─ Win32DisplayController (QueryDisplayConfig / SetDisplayConfig ctypes + cached RECTs)
  └─ Display auto-revert asyncio timer (15s snapshot rollback)
         ▲
         │ loop.call_soon_threadsafe(...) + atomic snapshots / bounded queues
         ├──────────────────────────────────────────────────────────┐
[Daemon Thread 1: tray.py]       [Daemon Thread 2: WinRT SMTC (MTA)] [Daemon Thread 3: UIA Focus (MTA)] [Daemon Thread 4: WASAPI (Isolated COM)]
  pystray icon.run_detached()      import winrt.* (_winrt.init_apt)    CoInitializeEx(MULTITHREADED)      CoInitializeEx + IMMNotificationClient
  (Win32 tray msg loop)            private asyncio loop for IAsyncOp   IUIAutomation focus + rect check   IAudioEndpointVolume / Session callbacks
```

* **Key Invariants:**
  1. Never import `winrt.*`, `comtypes`, or call `CoInitialize*` on the main `asyncio` thread.
  2. Keep `Win32InputController` (`win32_input.py`) and `Win32DisplayController` (`win32_display.py`) 100% pure `ctypes` (`user32.dll` / `shcore.dll`). Cache active display `RECT` bounds in memory so `move_cursor_pixels()` never calls `QueryDisplayConfig` per frame (`AGENTS.md` §2.2).
  3. Keep WinRT SMTC (MTA) and any optional STA UIA worker (if M2.8 is ever enabled) on **separate** daemon threads. `focus_intent.py` (`AddFocusChangedEventHandler`) uses an MTA daemon thread per MS UIA Threading docs.
  4. Every worker thread pushes debounced snapshots (`now_playing`, `volume_state`, `keyboard_hint`) back to the main loop via `loop.call_soon_threadsafe(...)` and exits cleanly on server shutdown.

### Seam 3: Unified Android UI Surface Budget
`TouchpadScreen.kt` currently devotes ~80–85% of screen height to `touchpad_surface` (`TouchpadScreen.kt:120-133`, `CONTEXT.md` §1) above the two 4-button rows in `QuickControlsDock.kt` (`QuickControlsDock.kt:101-166`). Future additions must preserve that ratio:

| Feature Area | Surface Placement | Preserves 80–85% Touchpad? |
| :--- | :--- | :--- |
| **Display Control (R7)** | `"Displays"` entry in `SettingsSheet.kt` + optional compact `TopStatusBar` chip (`TouchpadScreen.kt:245-351`) shown **only** when `displays.size > 1`; opens `DisplaySheet` (`ModalBottomSheet`) with 15s Keep/Revert banner. | **Yes** (0 extra persistent rows) |
| **Media Playback & Volume (R2)** | Surface `PLAY_PAUSE`/`NEXT_TRACK`/`PREV_TRACK` via a **collapsible/contextual mini media strip** (or toggleable dock mode) shown only when expanded or when SMTC reports active media; leave `QuickControlsDock` 2×4 grid uncluttered by default. | **Yes** (collapsed/compact pill) |
| **Auto-Keyboard Hint (R6)** | `Disabled`: unchanged v1. `Manual` (recommended Option B): non-intrusive badge/pulse on `btn_keyboard` (`QuickControlsDock.kt:154-165`) or tiny dismissible chip—never forces IME open. `Smart`: auto-opens `KeyboardSheet` only on verified click-in-rect or Omnibox intent, with 1.5s manual-close cooldown. | **Yes** (only opens IME on explicit tap or `Smart` intent) |
| **TV Remote Mode (R4, future)** | Isolated behind a **Target/Transport Switcher** (e.g., inside `ConnectionSheet.kt` or `TopStatusBar` target selector using `RemoteTransport` interface) that switches to a dedicated TV remote view only when targeting the TCL TV. | **Yes** (Windows touchpad stays primary) |

### Seam 4: `AGENTS.md` Constraint Alignment Matrix & Exception Summary

| Feature / Proposal | `AGENTS.md` / `CONTEXT.md` Alignment | Governance Gate |
| :--- | :--- | :--- |
| **Phase 4 Hardware Validation & DriveCinema Coexistence (R3)** | 100% aligned (0 new deps, 0 wire changes, 0 custom app remotes). | **None** |
| **UI Wiring for Existing `PLAY_PAUSE`/`NEXT_TRACK`/`PREV_TRACK` (R2 Quick Win)** | 100% aligned (already in `protocol.py` & `Messages.kt`). | **None** |
| **Display Enumeration, Jump/Lock & Guarded CCD Switching (R7)** | 100% aligned: pure stdlib `ctypes` (`user32`/`shcore`), `DisplayBackend` mock seam, no `ClipCursor`, no screen streaming. | **None** (update `CONTEXT.md` §6/§10) |
| **WASAPI Master / Per-App Volume via pure `ctypes` COM (R2/R5)** | Aligned with §3/§8 zero-dep rule (uses stdlib `ctypes` COM on isolated thread, borrowing MIT Wiremote patterns without `pycaw`/`comtypes`/`psutil`). | **None** (`CONTEXT.md` §6/§10 update; MIT notice if constants/structs adapted) |
| **Focus Intent Disambiguation (`focus_intent.py`, R6)** | Aligned with §2.2/§5.3/§8 **if** written in stdlib `ctypes` COM on isolated MTA thread and off-by-default (`Disabled`). | **None** if stdlib `ctypes`; **Optional-extra sign-off** if `comtypes` used |
| **Windows SMTC Metadata/Seek via PyWinRT (`winrt-*`, R2)** | `AGENTS.md` §3/§8 specifies `websockets>=14.0` as sole *required* runtime dep. Placing `winrt-Windows.Media.Control` + `winrt-Windows.Foundation` (+ optional `Storage.Streams`) under `[project.optional-dependencies] media = [...]` mirrors `tray = ["pystray", "Pillow"]` with `VK_MEDIA_*` fallback. | **Optional-Extra Sign-Off** (`[media]` mirroring `[tray]`) |
| **VLC HTTP Adapter (`status.json`, R2)** | Uses stdlib HTTP, **but** borderline against `CONTEXT.md` §1 ("no specialized app remotes"). | **Scope Sign-Off** (recommend deferring) |
| **TCL TV Mode via `BluetoothHidDevice` (R4)** | Uses official Android SDK (API 28+), zero TLS/mDNS/Protobuf/forbidden libs, **but** expands beyond Windows-only `CONTEXT.md` §1. | **Scope Sign-Off** (beyond Windows-only MVP) |
| **TCL TV Mode via Android TV Remote v2 (`6466/6467`, R4)** | **Directly violates `AGENTS.md` §5.1** (explicitly forbids TLS/X.509 cert generation), **§8** (Protobuf dep), and `CONTEXT.md` §1/§4 (no TLS, mDNS avoided). | **Explicit `AGENTS.md` Exception Required** (Deferred/Rejected by default) |
| **Wiremote Runtime/Sidecar (R5), `PlayOnTv` (R3), Spotify Web API (R2), ADB `5555` (R4)** | Violates `AGENTS.md` §2.1, §5.1, §5.2, §8 and/or introduces severe auth/security regressions (`Server.cs` auto-auth, no `Origin`, Admin `urlacl`). | **Explicitly Rejected** |

---

## 4. Alternatives, Limitations, Risks, Complexity & Recommendations

* **Wiremote Reuse Verdict (R5):** Reject running `Wiremote.exe` or embedding a `.NET 10` helper. Adopt only its MIT-licensed Windows API patterns (SMTC-first + `SendInput` fallback, `DataFlow.Render + Role.Multimedia` WASAPI session flow + shell-process filter, `IPolicyConfig` GUIDs if ever needed) natively in Python—while fixing Wiremote's confirmed bugs (PID-keyed session collisions, missing `Origin`/`TCP_NODELAY`/constant-time auth, 2-monitor primary coordinate shift, unguarded display disable).
* **DriveCinema Verdict (R3):** Zero custom integration needed. Existing PcRemote `v1` drives DriveCinema `:desktop` (`space`/`f`/`left`/`right`/touchpad); DriveCinema on TCL 55C6K is best controlled via generic TV OS input (R4) + DriveCinema's own phone launcher.
* **Key Cross-Cutting Risks:**
  1. **Real-hardware unverified state:** Phase 4 validation has not yet run; Chromium `AXMode` CPU impact on Brave 138+, 3-display CCD mode re-enable quirks, HDMI HPD on TV standby, and phone `BluetoothHidDevice` OEM support must be verified empirically before committing to P2/P3 work.
  2. **64-bit `ctypes` ABI & COM lifecycle bugs:** Any new `ctypes` CCD structs (`win32_display.py`) or COM vtables (`win32_audio.py`/`focus_intent.py`) require strict `ctypes.sizeof(...)` tests on x64 and Linux-safe mocking (`InputBackend`/`DisplayBackend` protocol seams).
  3. **Feature creep eroding couch UX:** Adding per-app volume sliders, arrangement canvases, or TV remotes onto the main touchpad would degrade PcRemote's core ~80–85% thumb-ergonomic design.
* **Consolidated Effort Overview:**
  * **P0 (Phase 4 hardware validation + `PLAY_PAUSE`/`NEXT`/`PREV` UI wiring):** ~1–1.5 days.
  * **P1 (Display Phase A + SMTC/WASAPI Master Media & Volume):** ~5–7 days total.
  * **P2 (Display Phase B CCD Guarded Switching + `focus_intent.py` 3-mode keyboard):** ~5–7 days total.
  * **P3 (Per-app mixer / VLC HTTP / `BluetoothHidDevice` TV mode):** ~6–10+ days total (optional, gated).
