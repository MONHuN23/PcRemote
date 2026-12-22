# Implementation Roadmap (`PcRemote`)

> **Scope:** Dependency-ordered, prioritized roadmap synthesizing R2–R7 for PcRemote (`c:\Dev\projects\PcRemote`).  
> **Mode:** Research-only planning document. No source code, dependencies, or protocols modified.

---

## 1. Confirmed vs. Assumed Prerequisites

| Status | Baseline Item | Source Evidence |
| :--- | :--- | :--- |
| **Confirmed** | **Phase 2 Backend (M2.1–M2.7)** implemented & verified (`287 passed, 1 skipped` in `pytest`; M2.8 `precision_uia.py` skipped). | `CONTEXT.md` §10, `IMPLEMENTATION_PLAN.md` lines 24–152 |
| **Confirmed** | **Phase 3 Android Client (M3.1–M3.6)** implemented, unit-tested (`45 passed`), integrated with `--dry-run`, APK installed on test phone. | `CONTEXT.md` §10, `android/app/build.gradle.kts` |
| **Confirmed** | `PLAY_PAUSE`, `NEXT_TRACK`, `PREV_TRACK` already exist in wire protocol (`protocol.py:22-24`, `Messages.kt:70-77`) and `win32_keys.py:26-30`, but lack UI buttons in `QuickControlsDock.kt`. | `QuickControlsDock.kt:101-166` |
| **Assumed / Pending Gate** | **Phase 4 Real-Hardware TV Validation** (`IMPLEMENTATION_PLAN.md:278-298`) has **not** been executed yet on the user's 3-display Windows PC + TCL 55C6K + Android phone. | `CONTEXT.md` §10 line 411 ("READY TO START") |

**Hard Sequencing Rule:** Complete **P0** (especially Phase 4 real-hardware validation and empirical hardware checks in `OPEN_QUESTIONS.md`) *before* implementing P1/P2 protocol extensions, and update `CONTEXT.md` §6 & §10 before coding any new wire messages (`AGENTS.md` §2.5, §6).

---

## 2. Prioritized Roadmap

### P0 — Immediate Quick Wins & Phase 4 Hardware Baseline (~1–1.5 days)

#### P0.1: Phase 4 Real-Hardware Validation & DriveCinema Desktop Smoke Check
* **Scope:** Run `IMPLEMENTATION_PLAN.md` §Phase 4 (5 scenarios: discovery/PIN pairing, 4K TV DPI ballistics, Chrome/Brave couch workflow, mid-drag disconnect `release_all()`, sleep/wake recovery) + verify **DriveCinema `:desktop`** control using existing `v1` (`space`, `f`, `left`, `right`, touchpad click — **0 LOC**). Also collect empirical answers from `OPEN_QUESTIONS.md` §1–§3 (3-display HDMI HPD, Brave `chrome://accessibility`, VLC/Spotify versions, phone `bluetooth.profile.hid.device.enabled`).
* **Files Touched:** None (update `CONTEXT.md` §10 upon completion).
* **Protocol / `AGENTS.md` Impact:** None (100% aligned).
* **Verification:** All 5 Phase 4 scenarios pass with zero stuck inputs, `< 1s` reconnect, and smooth 4K cursor traversal; DriveCinema `:desktop` playback/fullscreen/seek verified via `KeyboardSheet` + `TouchpadScreen`.
* **Effort:** ~0.5 day, 0 LOC.

#### P0.2: Surface Existing `PLAY_PAUSE`, `NEXT_TRACK`, `PREV_TRACK` in Android UI
* **Scope:** Expose the already-implemented media actions (`Messages.kt:70-77`) without crowding `QuickControlsDock.kt` or shrinking `touchpad_surface` (~80–85%). Add a compact collapsible/toggleable 3-button mini media bar (Prev / Play-Pause / Next, plus optional `Ctrl+T` / `Ctrl+L` quick pill or dock toggle) above `QuickControlsDock.kt`.
* **Files Touched (Android only):**
  * `android/app/src/main/java/com/pcremote/client/ui/controls/QuickControlsDock.kt` (optional collapsible media row / toggle trigger)
  * `android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt` (pass toggle state)
  * `android/app/src/test/...` (Compose UI test verifying `MediaMessage` dispatch via `LoopbackMockTransport`)
* **Protocol / `AGENTS.md` Impact:** **Zero** backend changes, **zero** wire changes, **zero** `AGENTS.md` exceptions.
* **Alternatives / Risks:** Replacing `Back`/`Forward` directly in `QuickControlsDock` risks breaking muscle memory for web browsing; a collapsible strip preserves both workflows. Note: DriveCinema `:desktop` may ignore `VK_MEDIA_PLAY_PAUSE` (`R3`), so keep `Space` in `KeyboardSheet`.
* **Effort:** ~0.5 day (~60–100 LOC Kotlin + tests).

---

### P1 — High-Value, Low-Risk Couch Features (~5–7 days total)

#### P1.1: Multi-Monitor Display Phase A — Enumeration, Cursor Jump & Software Confinement (R7)
* **Dependencies:** P0.1 complete; `CONTEXT.md` §6 & §10 updated with `"display_v1"` capability + additive messages.
* **Scope:**
  * Enumerate active + connected-inactive displays with EDID friendly names (`"LG TV"`), resolution, refresh rate, and DPI scale via CCD (`QueryDisplayConfig` / `DisplayConfigGetDeviceInfo`) + `EnumDisplayMonitors` / `GetDpiForMonitor` in pure stdlib `ctypes` (`user32.dll`, `shcore.dll`).
  * Key display IDs stably via CCD `(adapter_luid, target_id)` or `monitorDevicePath` (not mutable `\\.\DISPLAYx`).
  * Support **"Jump Cursor to Display"** (`SendInput` warp) and **"Lock Cursor to Display"** via software `rcMonitor` clamping inside `Win32InputController.move_cursor_pixels()` (not `ClipCursor`), using cached `RECT`s (0 per-frame `QueryDisplayConfig` calls) and clearing lock in `release_all()`.
  * Surface a `DisplaySheet` (`ModalBottomSheet`) from `SettingsSheet` and/or a compact `TopStatusBar` badge shown only when `displays.size > 1`.
* **Files Touched:**
  * *Backend (new):* `backend/src/pcremote/display_backend.py` (`DisplayBackend` protocol + `MockDisplayController`), `backend/src/pcremote/win32_display.py` (CCD structs + `sizeof` checks).
  * *Backend (modify):* `win32_input.py`, `input_backend.py`, `protocol.py` (`hello.capabilities`, `get_displays`, `focus_display`, `displays`), `server.py`, `__main__.py`, `backend/tests/test_win32_display.py` + `test_server.py`.
  * *Android (new/modify):* `protocol/Messages.kt`, `ui/RemoteViewModel.kt`, `ui/connection/DisplaySheet.kt` (new), `ui/connection/SettingsSheet.kt`, `ui/touchpad/TouchpadScreen.kt`, `MainActivity.kt`, plus unit/Compose tests.
* **`AGENTS.md` Gate:** **Zero exceptions** (pure stdlib `ctypes`, mock seam for `pytest`/`--dry-run`, zero hot-path overhead).
* **Verification:** `ctypes.sizeof` checks on x64 CCD structs; mock 3-display mixed-DPI (`-2560` + `0` + `+2560`) warp/confinement clamping tests; `release_all()` unlocks confinement on disconnect; real 3-display TV jump/lock check.
* **Alternatives / Risks:** Rejected `ClipCursor` (blocks physical desk mouse, leaks on `Alt+Tab`). Risk: 64-bit CCD struct alignment errors (mitigated by `sizeof` unit tests).
* **Effort:** ~2–3 days (~180–220 LOC Python + tests, ~150 LOC Kotlin + tests).

#### P1.2: Generic Media Playback Metadata, Seeking & Master Volume (SMTC + `ctypes` WASAPI, R2 + R5)
* **Dependencies:** P0.1 complete; user sign-off on `[project.optional-dependencies] media = [...]` (`winrt-*`); `CONTEXT.md` §6 & §10 updated (`"media_v1"` / `"audio_v1"`).
* **Scope:**
  * Reusing MIT-licensed patterns from Wiremote `Media.Windows.cs` and `Audio.Windows.cs`:
    * **SMTC (`winrt-Windows.Media.Control` + `winrt-Windows.Foundation`)** behind lazy import on an isolated **MTA daemon thread** (private `asyncio` loop), preferring `Playing` session when multiple exist, exposing `now_playing` (`title`, `artist`, `status`, `can_seek`, `duration_ms`, `position_ms`, `last_updated_ms`, `app_id`), `TryTogglePlayPauseAsync`, `TrySkipNextAsync`, `TrySkipPreviousAsync`, `TryChangePlaybackPositionAsync` (rate-limited, with `VK_MEDIA_*` / `VK_LEFT`/`VK_RIGHT` fallback when no SMTC session handles the action—covering VLC 3.x automatically).
    * **WASAPI Master Volume (`IMMDeviceEnumerator` + `IAudioEndpointVolume`)** implemented in **pure stdlib `ctypes` COM** on an isolated COM daemon thread (`volume_state`: `level 0..100`, `muted`; commands: `set_volume`, `set_mute`).
    * Push updates back to main `asyncio` loop strictly via `loop.call_soon_threadsafe(...)`.
  * Android: Compact contextual Now-Playing bar + master volume readout/slider inside media/quick controls when `media_v1` is advertised. (Defer album artwork or serve via HTTP `GET /media/artwork` on `9876` with `Origin` rejection rather than exceeding `MAX_FRAME_BYTES = 64 KiB`.)
* **Files Touched:**
  * *Backend (new):* `backend/src/pcremote/media_backend.py` (`MediaBackend` protocol + `MockMediaController`), `backend/src/pcremote/win32_media.py` (optional WinRT SMTC worker), `backend/src/pcremote/win32_audio.py` (`ctypes` WASAPI master endpoint).
  * *Backend (modify):* `backend/pyproject.toml` (optional `media` extra), `protocol.py`, `server.py`, `__main__.py`, `backend/tests/test_media.py`.
  * *Android (modify):* `Messages.kt`, `RemoteViewModel.kt`, `QuickControlsDock.kt` / `MediaBar.kt`, tests.
* **`AGENTS.md` Gate:** **Optional-extra sign-off** for `winrt-Windows.Media.Control` + `winrt-Windows.Foundation` under `[project.optional-dependencies] media` (mirroring `tray`, graceful fallback to `VK_MEDIA_*` if absent). Pure `ctypes` WASAPI avoids `pycaw`/`comtypes`/`psutil`.
* **Verification:** Mocked `MediaBackend` protocol & server push tests in `pytest`; live Spotify Desktop + Brave YouTube Music PWA + VLC 3.x fallback check on Windows; `move` hot-path latency stays COM-free.
* **Alternatives / Risks:** Rejected Spotify Web API (cloud/OAuth/Premium); deferred `pycaw` (`comtypes`+`psutil`). Risks: WinRT/COM apartment collision (`RPC_E_CHANGED_MODE`, mitigated by dedicated MTA thread), Spotify seek desync, Brave `--disable-features=HardwareMediaKeyHandling`.
* **Effort:** ~3–4 days (~300–450 LOC Python + tests, ~200–250 LOC Kotlin + tests).

---

### P2 — Medium-Risk Guarded Features (~5–7 days total)

#### P2.1: Multi-Monitor Display Phase B — Guarded CCD Topology Switching (R7)
* **Dependencies:** P1.1 complete + real 3-display hardware validation of `SetDisplayConfig` mode-enable behavior and TV HDMI HPD (`OPEN_QUESTIONS.md` §1).
* **Scope:**
  * Atomic `SetDisplayConfig` operations: **Set Primary Display** (shifts *all* active `sourceModeInfo.position` entries so target = `(0,0)`—avoiding Wiremote's 2-monitor bug), **Enable/Disable Display** (`active_count >= 1` hard invariant), and **"Extend All" / "TV Only"** presets (`SDC_VALIDATE` pre-check).
  * **Backend-enforced 15-second snapshot auto-revert** (`asyncio` timer reverting to prior CCD `query` snapshot if `confirm_display_change` is not received or WebSocket drops).
  * Android `DisplaySheet` guarded section + 15s `"Keep / Revert"` countdown banner.
* **Files Touched:** `win32_display.py`, `display_backend.py`, `protocol.py`, `server.py`, `Messages.kt`, `RemoteViewModel.kt`, `DisplaySheet.kt`, plus backend/Android tests.
* **`AGENTS.md` Gate:** **Zero exceptions** (pure `ctypes` CCD, disconnect auto-revert).
* **Verification:** Unit tests mocking `SetDisplayConfig` verifying `active_count < 1` rejection, 3-monitor primary coordinate shift, `SDC_VALIDATE` failure handling, and 15s/disconnect auto-revert; live 3-display test with 15s timeout recovery.
* **Alternatives / Risks:** Rejected `DisplaySwitch.exe` (2-display only, Win11 22H2+ flyout regressions) and Wiremote's `ChangeDisplaySettingsExW`. Risks: 1–4s HDMI/HDCP blanking, audio endpoint switching when TV disables, HDMI HPD drop preventing software wake of powered-off TV.
* **Effort:** ~2–3 days (~200 LOC Python + tests, ~150 LOC Kotlin + tests).

#### P2.2: Auto-Keyboard Intent Disambiguation & Three-Mode Setting (`Disabled` / `Manual` / `Smart`, R6)
* **Dependencies:** P0.1 complete + empirical Brave `chrome://accessibility` / `Inspect.exe` verification (`OPEN_QUESTIONS.md` §2) + product decision on `Manual` (hint pill vs explicit-only) & default mode.
* **Scope:**
  * New isolated MTA daemon thread module `focus_intent.py` (`IUIAutomation` via stdlib `ctypes` COM `UIAutomationCore` + optional `SetWinEventHook`), **completely off when mode is `Disabled`** (zero `AXMode` overhead).
  * Causal + geometric + browser-chrome intent evaluator: triggers `keyboard_hint` **only** on (1) `click(x, y)` inside newly focused editable `BoundingRectangle`, or (2) `Ctrl+T`/`Ctrl+L`/`Alt+D` or browser-chrome `+` transitioning to non-web-content `OmniboxViewViews`; suppresses JS `.focus()` side effects when clicking web `<button>` controls (ChatGPT hamburger open/close).
  * Android: Three-mode selector (`Disabled` / `Manual` / `Smart`) in `SettingsStore.kt` & `SettingsSheet.kt`, synced via `ConfigMessage`; `Manual` shows non-intrusive badge/pill on `btn_keyboard`; `Smart` auto-opens `KeyboardSheet` with 1.5s manual-close cooldown.
* **Files Touched:** `config.py`, `protocol.py`, `server.py`, `focus_intent.py` (new), `backend/tests/test_focus_intent.py`; Android `SettingsStore.kt`, `SettingsSheet.kt`, `Messages.kt`, `RemoteViewModel.kt`, `QuickControlsDock.kt`, `KeyboardSheet.kt`.
* **`AGENTS.md` Gate:** Zero exceptions if implemented in stdlib `ctypes` COM; optional-extra sign-off if `comtypes` is preferred.
* **Verification:** Fake focus/rect unit tests covering Brave `Ctrl+T` / `+` -> Omnibox (trigger), ChatGPT hamburger -> `#prompt-textarea` (suppress), page `autofocus` (suppress), and 1.5s close cooldown; live Brave 4K video CPU/AXMode check.
* **Alternatives / Risks:** Rejected naive `AddFocusChangedEventHandler` and `GetGUIThreadInfo` (`hwndCaret` blind to Blink web inputs). Risks: Chromium `AXMode` overhead once triggered, Brave locale/UI tree changes, raw `ctypes` COM complexity.
* **Effort:** ~3–4 days (~220–320 LOC Python + tests, ~120–160 LOC Kotlin + tests).

---

### P3 — Optional / Exception-Gated / Deferred

1. **Per-App Audio Session Mixer & Output Device Switcher (R2 / R5):**
   * *Scope:* `IAudioSessionManager2` + `ISimpleAudioVolume` keyed by session instance ID (fixing Wiremote's PID collision bug) + optional `IPolicyConfig` output switching in `win32_audio.py`; Android audio mixer modal sheet.
   * *Gate / Risk:* Pure `ctypes` COM avoids `pycaw`/`comtypes`/`psutil`, **but** `IPolicyConfig` is undocumented and may break across Windows 11 builds (`OPEN_QUESTIONS.md` §1). *Effort:* ~2–3 days (~200–300 LOC Py, ~180 LOC Kt).
2. **VLC 3.x HTTP Web Adapter (`localhost:8080/requests/status.json`, R2):**
   * *Scope:* Opt-in stdlib `http.client` adapter when user enables VLC Lua HTTP + password, only if VLC 3.0.x users need metadata/seek without installing `vlc-win10smtc`.
   * *Gate / Risk:* Borderline against `CONTEXT.md` §1 ("no specialized app remotes"). Recommend deferring. *Effort:* ~1 day (~120 LOC Py).
3. **TCL 55C6K Google TV Remote Mode — `BluetoothHidDevice` Preferred (R4):**
   * *Scope:* Modular TV mode in `:android` behind `RemoteTransport` target switcher using `android.bluetooth.BluetoothHidDevice` (`@RequiresApi(28)` or bumping `minSdk` `26 -> 28`), composite Mouse+Keyboard+Consumer HID descriptors, reusing `GestureProcessor.kt` for 60–120 Hz TV cursor + D-pad/Back/Home/Media/ASCII keys. No backend changes.
   * *Gate / Risk:* Requires **scope sign-off** (beyond Windows-only `CONTEXT.md` §1) and confirming `bluetooth.profile.hid.device.enabled` on user phone; HID keycodes only (no arbitrary Unicode IME). *Effort:* ~3–5 days (~350–500 LOC Kt).
   * *Deferred Alternative:* **Android TV Remote v2 (`6466/6467`)** gives full Unicode IME + Wi-Fi range **but zero mouse cursor**, reverse-engineered Protobuf, and **requires explicit `AGENTS.md` §5.1 & §8 exceptions** (mTLS RSA-2048 X.509 certs, mDNS, Protobuf). *Effort:* ~5–8 days.

---

## 3. Explicitly Rejected Approaches

| Approach | Source | Reason Rejected |
| :--- | :--- | :--- |
| **Run/embed Wiremote `.exe` or C# sidecar** | R5 | ~60–100+ MB .NET 10 runtime, `Server.cs` idle auto-auth bypass, missing `Origin` check, Admin `urlacl`, duplicated stacks. |
| **DriveCinema `PlayOnTv` (`TCP 8769`) or custom `:desktop` endpoint** | R3 | `PlayOnTv` is foreground-only `"PLAY"` launcher; DriveCinema `:desktop` already works via PcRemote `v1`. |
| **Spotify Web API** | R2 | Requires OAuth2, developer app, Premium account, cloud internet (`AGENTS.md` §5.2). |
| **`DisplaySwitch.exe` / Wiremote `ChangeDisplaySettingsExW` / `ClipCursor` / phone `(x,y)` arrangement** | R7 | 2-display assumptions, 3-monitor coordinate corruption, global mouse lock leaks, high-risk mobile UX. |
| **ADB over TCP (`5555`) / HDMI-CEC / legacy TCL `4123` / Roku `8060`** | R4 | Developer Options + RSA prompts + slow shell input (`5555`), or incompatible hardware/protocols. |

---

## 4. Key API & Source References

* **Repo contracts:** `AGENTS.md`, `CONTEXT.md`, `IMPLEMENTATION_PLAN.md`
* **Backend seams:** `backend/src/pcremote/{protocol.py,server.py,config.py,input_backend.py,win32_input.py,win32_keys.py,tray.py,__main__.py}`
* **Android seams:** `android/app/src/main/java/com/pcremote/client/{MainActivity.kt,protocol/Messages.kt,data/SettingsStore.kt,data/transport/RemoteTransport.kt,ui/RemoteViewModel.kt,ui/touchpad/TouchpadScreen.kt,ui/touchpad/GestureProcessor.kt,ui/controls/QuickControlsDock.kt,ui/keyboard/KeyboardSheet.kt,ui/connection/SettingsSheet.kt}`
* **Docs:** [CCD `QueryDisplayConfig`](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-querydisplayconfig), [`SetDisplayConfig`](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig), [SMTC `GlobalSystemMediaTransportControlsSessionManager`](https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager), [PyWinRT `winrt-Windows.Media.Control`](https://pypi.org/project/winrt-Windows.Media.Control/), [WASAPI `IAudioEndpointVolume`](https://learn.microsoft.com/en-us/windows/win32/api/endpointvolume/nn-endpointvolume-iaudioendpointvolume), [UIA Threading](https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-threading), [Chromium UIA](https://developer.chrome.com/blog/windows-ui-automation), [`BluetoothHidDevice`](https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice).
