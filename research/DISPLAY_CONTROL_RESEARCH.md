# R7: Multi-Monitor Display Control Research (PcRemote)

**Target Scenario:** Three-display Windows 10/11 PC (two desk monitors + one living-room TV) controlled from the PcRemote Android app over home Wi-Fi.  
**Scope:** Research and architecture evaluation only. No production code, dependencies, or frozen v1 wire contracts were modified.

---

## 1. Executive Summary & Evidence Classification

### Recommendation Summary
1. **High-Value, Zero-Disruption Core (Recommended First):** Implement **Display Enumeration + Friendly Names + Remote Target Selection ("Jump Cursor to Display" + optional software cursor confinement)** using stdlib `ctypes` (`QueryDisplayConfig` / `DisplayConfigGetDeviceInfo` + `EnumDisplayMonitors` / `GetMonitorInfoW`). This solves the most common 3-display couch pain point (finding or keeping the cursor on the TV across 2 desk monitors + TV) with **zero screen flicker, zero window rearrangement, zero HDMI audio dropouts, and zero risk of stranding the user**.
2. **Moderate-Risk OS Topology Controls (Recommended Only with Guardrails):** **Set Primary Display** and **Toggle Individual Display / Preset Profiles** (e.g., "TV Only" vs. "Extend All") should use the **CCD API (`SetDisplayConfig`)** rather than `DisplaySwitch.exe` or Wiremote's incomplete `ChangeDisplaySettingsExW` pattern—and **must** enforce a "at least 1 active display remains" invariant plus a **15-second auto-revert confirmation** (matching Windows Display Settings).
3. **Avoid / Defer to Windows Settings:** Do **not** expose manual `(x, y)` display arrangement drag-and-drop, per-monitor resolution/refresh-rate pickers, or arbitrary multi-monitor clone matrix UIs on a phone.

### Confirmed vs. Assumed vs. Unverified
| Classification | Summary of Claims |
| :--- | :--- |
| **Confirmed (Inspected Code & Official MS Learn Docs)** | • PcRemote's `Win32InputController` sets Per-Monitor DPI Awareness V2 (`-4`), maps `absolute_delta` across `SM_XVIRTUALSCREEN..SM_CYVIRTUALSCREEN` (`MOUSEEVENTF_ABSOLUTE \| MOUSEEVENTF_VIRTUALDESK`), and queries per-cursor-monitor DPI via `GetDpiForMonitor`.<br>• Wiremote (`DisplayManager.Windows.cs`) uses `EnumDisplayDevices` + WMI `WmiMonitorID` + `ChangeDisplaySettingsExW` + `DisplaySwitch.exe`, and has **confirmed 3-display bugs** (only shifts 2 monitors in `SetPrimaryDisplay`, checks only primary for overlap in `TryEnableAdapter`, allows disabling the last display, and falls back to arbitrary inactive adapters).<br>• CCD API (`GetDisplayConfigBufferSizes`, `QueryDisplayConfig`, `DisplayConfigGetDeviceInfo`, `SetDisplayConfig`) is native `user32.dll` (Windows 7+), returns EDID `monitorFriendlyDeviceName`, GDI `viewGdiDeviceName`, active/inactive paths (`QDC_ALL_PATHS`), and refresh rates (`DISPLAYCONFIG_RATIONAL`).<br>• Standard (non-elevated) users in an interactive desktop session can call `SetDisplayConfig` / `ChangeDisplaySettingsExW`; Session 0 services fail with `ERROR_ACCESS_DENIED`.<br>• `ClipCursor` is a global shared resource requiring release on focus/Alt+Tab loss. |
| **Assumptions** | • Target PC runs an interactive Windows 10/11 desktop session (consistent with `CONTEXT.md` §4 & `AGENTS.md` §5, not a Windows Service).<br>• GPU driver supports the requested active monitor count (3 simultaneous outputs) and clone timings when Duplicate is requested.<br>• The user's TV/monitors use standard EDID reporting over HDMI/DisplayPort (though non-EDID fallback is handled). |
| **Unverified / Version-Dependent Unknowns** | • Exact behavior of `DisplaySwitch.exe` string flags (`/clone`, `/extend`, `/internal`, `/external`) vs. numeric args (`1`–`4`) across every Windows 11 22H2/23H2/24H2 build (community/MS Q&A reports indicate string flags opening the flyout on some 22H2+ builds; not locally tested across builds).<br>• Exact `SetDisplayConfig` behavior with Windows 11 Dynamic Refresh Rate (DRR) virtual vs. physical refresh rates and HDR/DSC multi-monitor mode switching delays on specific NVIDIA/AMD/Intel drivers.<br>• HDMI-CEC / TV standby hotplug behavior (whether turning a TV off via remote causes Windows to logically disconnect the target path via HPD or keep it active). |

---

## 2. Concrete Source File References

### PcRemote (`c:\Dev\projects\PcRemote`)
* `AGENTS.md` — Constraints: pure stdlib `ctypes` in `win32_input.py` behind `InputBackend` (`input_backend.py`); no `pyautogui`/`pynput`/heavy deps; standard user process (not Session 0 service); frozen `CONTEXT.md` §6 contract; minimal UI.
* `CONTEXT.md` — §5.1 (`absolute_delta` virtual-desktop normalization & Per-Monitor DPI V2), §5.2 (3-zone `mm/s` ballistics multiplied by `dpi_scale * session_sensitivity`), §6 (v1 wire protocol), §8 (UIPI limitation).
* `backend/src/pcremote/win32_input.py` — Confirmed:
  * Lines 52–57, 138–171: Loads `user32` + `shcore`; calls `SetProcessDpiAwarenessContext(-4)`.
  * Lines 110–118, 221–251: `_virtual_desktop()` queries `SM_XVIRTUALSCREEN..SM_CYVIRTUALSCREEN`; `move_cursor_pixels()` reads `GetCursorPos`, adds integer `(dx_px, dy_px)`, clamps to virtual desktop bounds, and sends `SendInput` with `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK`.
  * Lines 279–290: `get_dpi_scale()` calls `MonitorFromPoint(pt, MONITOR_DEFAULTTONEAREST)` + `GetDpiForMonitor(..., MDT_EFFECTIVE_DPI, ...)`.
* `backend/src/pcremote/server.py` — Line 248–250: Calls `inp.get_dpi_scale()` on every `MoveMessage` and passes it into `self.ballistics.process(...)`.
* `backend/src/pcremote/ballistics.py` — Pure math (`dx_mm, dy_mm, dt_ms, dpi_scale, sensitivity -> (step_x, step_y)`), decoupled from Win32.
* `backend/src/pcremote/protocol.py` & `android/.../protocol/Messages.kt` — Strict v1 JSON schema with `type` discriminator and `snake_case` fields.
* `backend/src/pcremote/input_backend.py` — `InputBackend` protocol + `LoggingMockInputController` seam for `--dry-run` and `pytest`.
* `android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt` — `TopStatusBar` (host status pill + Settings gear icon), full-screen `touchpad_surface`, `QuickControlsDock` at bottom.
* `android/app/src/main/java/com/pcremote/client/ui/controls/QuickControlsDock.kt` — Two 4-button rows (`Back`, `Forward`, `Scroll Up`, `Scroll Down` / `Vol -`, `Mute`, `Vol +`, `Keyboard`).
* `android/app/src/main/java/com/pcremote/client/ui/connection/SettingsSheet.kt` — `ModalBottomSheet` with sliders (`Pointer Sensitivity`, `Scroll Speed`), toggles (`Natural Scrolling`, `Haptic Feedback`), and `Reconnect` / `Switch PC` buttons.
* `android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt` — `UiState` `StateFlow` and `RemoteTransport.send(...)` / `incomingMessages` collection.

### Wiremote Reference (`...\Wiremote\DisplayManager.Windows.cs` & `Interop.Windows.cs`)
Inspected implementation details and **confirmed bugs/limitations**:
1. **Enumeration (`GetDisplays`, lines 102–274):** Uses `EnumDisplayDevices` + `EnumDisplaySettings(ENUM_CURRENT_SETTINGS)` + WMI `SELECT InstanceName, UserFriendlyName FROM WmiMonitorID` (`System.Management`).
   * *Limitations:* Requires WMI/COM (no stdlib Python equivalent without WMI/WinRT dependencies); omits resolution, refresh rate, and DPI scale; derives disabled monitors via cache-diff (`"DISABLED_" + hwId`), which can misclassify cloned/stale WMI entries.
2. **Enabling Disabled Displays (`GetInactiveAdaptersForHwId` / `TryEnableAdapter`, lines 276–365):**
   * *Bug 1 (Wrong Adapter Fallback, line 318):* If `hwId` fails to match an inactive `\\.\DISPLAYx` output, returns `fallbackList` containing **all** inactive adapters and enables the first one arbitrarily.
   * *Bug 2 (3-Display Overlap, lines 348–360):* Only checks collision against `primaryMode.dmPosition`, ignoring the 2nd monitor's bounding box—so enabling a 3rd display can overlap an existing secondary monitor.
3. **Disabling Displays (`TryDisableAdapter`, lines 367–379):** Sets `dmPelsWidth = 0, dmPelsHeight = 0` with `CDS_UPDATEREGISTRY | CDS_NORESET`.
   * *Bug 3 (No Last-Display Guard):* Never verifies `activeCount > 1`; calling `set_display` with `active=false` on the sole active display risks leaving zero displays enabled.
4. **Switching Primary (`SetPrimaryDisplay`, lines 409–439):**
   * *Bug 4 (3-Display Coordinate Corruption):* Moves the target to `(0, 0)` and shifts **only `currentPrimary.Id`** by `(-offsetX, -offsetY)`. On a 3-display system, the 3rd display keeps stale `(x, y)` coordinates, causing overlaps or gaps at `(0, 0)`!
5. **Duplicate/Extend (`RegisterCommands`, line 486):** Spawns `DisplaySwitch.exe /clone` or `/extend`. Cannot target 2 of 3 displays and is vulnerable to Windows 11 22H2+ CLI flag regressions.
6. **ANSI P/Invoke (`CharSet.Ansi`, lines 32, 63–70):** Uses ANSI `DEVMODE` / `ChangeDisplaySettingsEx` instead of Unicode (`W`).
7. **Missing Rollback:** Immediately persists changes (`CDS_UPDATEREGISTRY`) without a confirmation/revert timer.

---

## 3. Windows Display APIs & Verified Microsoft Documentation

All recommended APIs live in standard Windows DLLs (`user32.dll`, `shcore.dll`) already loaded by `backend/src/pcremote/win32_input.py`:

| API / Structure | DLL | Role | Official Microsoft Learn Reference |
| :--- | :--- | :--- | :--- |
| `GetDisplayConfigBufferSizes` | `user32.dll` | Size buffers for `QueryDisplayConfig` | [nf-winuser-getdisplayconfigbuffersizes](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getdisplayconfigbuffersizes) |
| `QueryDisplayConfig` | `user32.dll` | Enumerate active (`QDC_ONLY_ACTIVE_PATHS`) or all (`QDC_ALL_PATHS`) paths & modes | [nf-winuser-querydisplayconfig](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-querydisplayconfig) |
| `DisplayConfigGetDeviceInfo` | `user32.dll` | Query friendly EDID name (`DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME`) & GDI name (`...GET_SOURCE_NAME`) | [nf-winuser-displayconfiggetdeviceinfo](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-displayconfiggetdeviceinfo) |
| `DISPLAYCONFIG_TARGET_DEVICE_NAME` | `wingdi.h` | Holds `monitorFriendlyDeviceName[64]`, `monitorDevicePath`, `flags.friendlyNameFromEdid` | [ns-wingdi-displayconfig_target_device_name](https://learn.microsoft.com/en-us/windows/win32/api/wingdi/ns-wingdi-displayconfig_target_device_name) |
| `DISPLAYCONFIG_SOURCE_DEVICE_NAME` | `wingdi.h` | Holds `viewGdiDeviceName` (`\\.\DISPLAY1`) linking CCD paths to GDI monitors | [ns-wingdi-displayconfig_source_device_name](https://learn.microsoft.com/en-us/windows/win32/api/wingdi/ns-wingdi-displayconfig_source_device_name) |
| `DISPLAYCONFIG_PATH_TARGET_INFO` | `wingdi.h` | Holds `refreshRate` (`DISPLAYCONFIG_RATIONAL` num/den) & `targetAvailable` | [ns-wingdi-displayconfig_path_target_info](https://learn.microsoft.com/en-us/windows/win32/api/wingdi/ns-wingdi-displayconfig_path_target_info) |
| `SetDisplayConfig` | `user32.dll` | Atomic topology/mode/enable/disable changes (`SDC_APPLY`, `SDC_TOPOLOGY_*`, `SDC_USE_SUPPLIED_DISPLAY_CONFIG`, `SDC_SAVE_TO_DATABASE`) | [nf-winuser-setdisplayconfig](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig) |
| `EnumDisplayMonitors` / `GetMonitorInfoW` / `MONITORINFOEXW` | `user32.dll` | Fast GDI active monitor bounds (`rcMonitor`, `rcWork`), `MONITORINFOF_PRIMARY`, and `szDevice` | [nf-winuser-enumdisplaymonitors](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-enumdisplaymonitors) / [ns-winuser-monitorinfoexw](https://learn.microsoft.com/en-us/windows/win32/api/winuser/ns-winuser-monitorinfoexw) |
| `EnumDisplayDevicesW` | `user32.dll` | GDI adapter/monitor device strings (`\\.\DISPLAYx`) | [nf-winuser-enumdisplaydevicesw](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-enumdisplaydevicesw) |
| `ChangeDisplaySettingsExW` | `user32.dll` | Legacy per-adapter primary (`CDS_SET_PRIMARY`), position, or detach (`dmPelsWidth=0`) with `CDS_NORESET` | [nf-winuser-changedisplaysettingsexw](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-changedisplaysettingsexw) |
| `GetDpiForMonitor` | `shcore.dll` | Effective DPI per `HMONITOR` (`MDT_EFFECTIVE_DPI = 0`) | [nf-shellscalingapi-getdpiformonitor](https://learn.microsoft.com/en-us/windows/win32/api/shellscalingapi/nf-shellscalingapi-getdpiformonitor) |
| `SetCursorPos` / `ClipCursor` | `user32.dll` | Cursor warp / OS-level clipping (with shared-resource caveats) | [nf-winuser-setcursorpos](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setcursorpos) / [nf-winuser-clipcursor](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-clipcursor) |
| `MOUSEINPUT` (`SendInput`) | `user32.dll` | `MOUSEEVENTF_ABSOLUTE \| MOUSEEVENTF_VIRTUALDESK` virtual desktop mapping | [ns-winuser-mouseinput](https://learn.microsoft.com/en-us/windows/win32/api/winuser/ns-winuser-mouseinput) |

---

## 4. Detailed Capability Analysis (3-Display Setup: 2 Monitors + 1 TV)

### 4.1 Detecting Connected Displays & Friendly Names
**Comparison of Approaches:**
1. **`EnumDisplayMonitors` + `GetMonitorInfoW` (`MONITORINFOEXW`) + `EnumDisplayDevicesW`:**
   * *Pros:* Very simple (~40 lines of `ctypes`); directly gives active `HMONITOR`, physical `rcMonitor` bounds (under Per-Monitor DPI V2), `MONITORINFOF_PRIMARY` flag, and `szDevice` (`\\.\DISPLAY1`).
   * *Cons:* Only sees **active** desktop monitors (`EnumDisplayMonitors`), and `EnumDisplayDevicesW` often returns `"Generic PnP Monitor"` in `DeviceString` instead of `"LG TV SSCR2"` or `"DELL U2723QE"`. Getting friendly names without CCD requires WMI (`WmiMonitorID`), adding external COM/WMI dependencies and stale-cache headaches (as seen in Wiremote).
2. **CCD API (`GetDisplayConfigBufferSizes` + `QueryDisplayConfig` + `DisplayConfigGetDeviceInfo`):**
   * *Pros:* Native `user32.dll` (zero external packages); **the authoritative API used by Windows Display Settings**; `QDC_ONLY_ACTIVE_PATHS` lists active paths while `QDC_ALL_PATHS` lists connected-but-disabled outputs (`path.targetInfo.targetAvailable == True`, `!(path.flags & DISPLAYCONFIG_PATH_ACTIVE)`). `DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME` yields `monitorFriendlyDeviceName` (from EDID when `friendlyNameFromEdid` is set) and `monitorDevicePath` (unique per hardware port/instance—solving identical dual-monitor collisions!). `DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME` yields `viewGdiDeviceName` (`\\.\DISPLAY1`) to join seamlessly with `EnumDisplayMonitors` + `GetDpiForMonitor`.
   * *Cons:* More `ctypes` boilerplate (~100–140 lines for CCD structs) and `QDC_ALL_PATHS` returns **all** possible `(sourceId, targetId)` routing combinations per adapter—you must deduplicate by `(targetInfo.adapterId, targetInfo.id)` and prefer active paths first, then `targetAvailable` paths.

**How PcRemote's Current `absolute_delta` Behaves Across 3 Mixed-DPI Displays (Confirmed):**
* In `win32_input.py`, `_virtual_desktop()` queries `SM_XVIRTUALSCREEN..SM_CYVIRTUALSCREEN` under `DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2`. Physical pixel bounds are accurate even with negative coordinates (e.g., Monitor 2 at `x = -2560`, Monitor 1 primary at `(0,0)`, 4K TV at `x = +2560`).
* On every `move` frame (`server.py` line 248–250), `get_dpi_scale()` checks the monitor **under the current cursor** (`MonitorFromPoint` + `GetDpiForMonitor`), so moving from a 100% desk monitor (`1.0x`) onto a 200% or 300% scaled 4K TV automatically scales pointer speed appropriately.
* **Gap:** `normalize_absolute` clamps to the outer virtual desktop bounding box, not individual monitor polygons. In a 3-display layout of mismatched heights (e.g., `2560x1440` monitors next to `3840x2160` TV), the bounding box has empty corner dead zones, and unconstrained sweeping lets the cursor wander off the TV onto a dark/distant desk monitor.

### 4.2 Selecting the Active Display for Remote Interaction (Without Changing Windows Primary)
**Concept:** Let the user pick which active display they are currently looking at (e.g., `"LG TV"` vs `"Monitor 1"` vs `"Monitor 2"`) inside PcRemote, **without** calling `SetDisplayConfig` or altering Windows' primary monitor.
* **Action 1 — "Jump Cursor to Display":** Compute `(cx, cy)` of the target display's `rcMonitor` and warp the cursor via `SendInput` (`MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK` using `normalize_absolute(cx, cy, ...)`).
  * *Latency & Disruption:* **< 1 ms**, zero DWM reset, zero flicker, zero audio/window changes, works for standard users, and fully reversible by moving the mouse.
* **Action 2 — Optional "Lock Cursor to Display" (Software Confinement vs. `ClipCursor`):**
  * *Why NOT Win32 `ClipCursor`:* Microsoft Learn explicitly warns `ClipCursor` is a global shared system resource; `Alt+Tab`, UAC prompts, or background focus shifts break or leak confinement, and it also blocks the physical desk mouse.
  * *Recommended PcRemote Mechanism:* Store `confined_display_id: str | None` on `Win32InputController` (cleared on session teardown in `release_all()`). Inside `move_cursor_pixels()`, clamp `pt.x + dx_px, pt.y + dy_px` to the target monitor's `rcMonitor` before calling `normalize_absolute(...)`! (Also keep `normalize_absolute` clamped to virtual desktop as outer bound). If the target display disconnects or disappears, auto-clear confinement gracefully.
  * *Result:* Physical desk mouse still crosses all 3 screens unimpeded; phone touchpad stays locked to the TV cleanly, with zero OS side effects and pure unit-testability via `InputBackend`.

### 4.3 Switching the Primary Display
* **Windows Rule (Confirmed):** Windows requires the primary display's top-left source coordinate to be `(0, 0)`. All other active displays must shift by `(-old_target_x, -old_target_y)` so relative geometry is preserved without overlaps or unintended gaps.
* **`ChangeDisplaySettingsExW` vs. `SetDisplayConfig`:**
  * `ChangeDisplaySettingsExW` (`CDS_SET_PRIMARY | CDS_UPDATEREGISTRY | CDS_NORESET`) **must** iterate **every** active `\\.\DISPLAYx`—not just the old and new primary as Wiremote erroneously does—subtracting `(offsetX, offsetY)` from all active displays, then committing with `ChangeDisplaySettingsExW(NULL, NULL, NULL, 0, NULL)`.
  * `SetDisplayConfig` (`QDC_ONLY_ACTIVE_PATHS` -> shift all `sourceModeInfo.position` by `(-target_x, -target_y)` -> `SetDisplayConfig(..., SDC_APPLY | SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_ALLOW_CHANGES | SDC_SAVE_TO_DATABASE)`) performs the entire topology update **atomically in one call** and is Microsoft's modern API for Windows 7+.
* **Couch Impact:** Changing primary moves the Windows taskbar (unless set to show on all monitors), system tray, fullscreen DirectX/borderless games that target "Primary Display", and desktop icons. Usually triggers a brief 0.5–2 s DWM/shell layout shift.

### 4.4 Enabling / Disabling Individual Displays
* **3-Display Nuance:** This is the #1 real-world reason a 2-monitor + 1-TV user wants display control from the couch: turning off bright desk monitors when watching a movie on the TV, or waking the TV from disabled state without walking to the desk.
* **Why `DisplaySwitch.exe` Fails Here (Confirmed):** `DisplaySwitch.exe` (`/internal`, `/external`, `/clone`, `/extend` or `1`–`4`) is strictly a 2-role (`PC` vs `External`) `Win+P` wrapper. On 3 displays:
  * You **cannot** selectively disable Monitor 2 while keeping Monitor 1 + TV extended, nor specify *which* external display `/external` targets.
  * On Windows 11 22H2+, string arguments (`/extend`, `/clone`) have reported regressions that pop up the `Win+P` sidebar instead of switching silently.
* **`SetDisplayConfig` (Recommended) vs. `ChangeDisplaySettingsExW`:**
  * With `QueryDisplayConfig(QDC_ALL_PATHS, ...)`, each connected monitor corresponds to a target `(adapterId, targetId)`.
  * **Disable a display:** Clear `DISPLAYCONFIG_PATH_ACTIVE` on its path (or omit the path from the supplied active path array—note CCD disables paths omitted when `SDC_USE_SUPPLIED_DISPLAY_CONFIG` is passed), recompute `(0,0)` primary origin if the disabled display was primary, and call `SetDisplayConfig(..., SDC_APPLY | SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_ALLOW_CHANGES | SDC_SAVE_TO_DATABASE)`.
  * **Enable a display:** Find a valid inactive path for that `targetId` with an unused `sourceId` on its adapter, set `DISPLAYCONFIG_PATH_ACTIVE`, clear `modeInfoIdx` fields (or set `DISPLAYCONFIG_PATH_MODE_IDX_INVALID = 0xFFFFFFFF`) and pass `SDC_ALLOW_CHANGES` so Windows picks the saved/preferred mode from the topology database (`SDC_TOPOLOGY_SUPPLIED` / `SDC_USE_DATABASE_CURRENT` / `SDC_USE_SUPPLIED_DISPLAY_CONFIG`—note flag rules below!).
  * **Important `SetDisplayConfig` Flag Rule (Confirmed):** `SDC_USE_SUPPLIED_DISPLAY_CONFIG` cannot be combined with `SDC_TOPOLOGY_*`. If enabling a monitor without constructing full `DISPLAYCONFIG_MODE_INFO` structs manually, Windows requires either valid source/target mode entries in `modeInfoArray` (with `SDC_ALLOW_CHANGES`) or `ChangeDisplaySettingsExW(ENUM_REGISTRY_SETTINGS)` fallback if no cached mode exists. (Also note: `SetDisplayConfig` with `SDC_VALIDATE` can dry-validate a candidate topology before `SDC_APPLY`!)
  * **Mandatory Guardrail:** **Never allow disabling the last active display.** Backend must reject (`INVALID_PAYLOAD` / `DISPLAY_ERROR`) any request that would leave `active_count < 1`.

### 4.5 Switching Between Duplicate (Clone) and Extend Modes
* **`SetDisplayConfig(0, NULL, 0, NULL, SDC_APPLY | SDC_TOPOLOGY_EXTEND)`** and **`SDC_TOPOLOGY_CLONE`**: Windows looks up the most recent Extend or Clone configuration in its CCD database for the connected monitor set. (Optionally combine with `SDC_PATH_PERSIST_IF_REQUIRED`—Wait: let's stick strictly to verified flags: `SDC_APPLY | SDC_TOPOLOGY_EXTEND` / `SDC_TOPOLOGY_CLONE`; note MS docs state `SDC_SAVE_TO_DATABASE` can generally only be combined with `SDC_USE_SUPPLIED_DISPLAY_CONFIG`).
* **3-Display Mixed-Resolution Clone Caveats:**
  * Cloning a 1440p monitor + 1080p/4K TV forces a common resolution/refresh rate (often downscaling the 4K TV or letterboxing the 16:9/21:9 monitor).
  * Some GPUs/drivers (especially multi-GPU or older Intel/laptop display pipelines) cap cloning at 2 displays or clone 2 displays while disabling or extending the 3rd.
  * When switching back to Extend, Windows may restore prior positions, or require explicit `SetDisplayConfig` if a custom 2-of-3 profile is desired.

### 4.6 Display Arrangement & Positioning
* **Technical Reality:** Both `SetDisplayConfig` (`DISPLAYCONFIG_SOURCE_MODE.position`) and `ChangeDisplaySettingsExW` (`DEVMODE.dmPosition`) allow arbitrary `(x, y)` positioning, provided rectangles do not overlap and primary is `(0, 0)`.
* **Why Full Drag-and-Drop Arrangement on Mobile Is Poor UX:**
  * A 3-display layout with mixed physical sizes vs. pixel resolutions (a 55" 4K TV looks huge physically, or 3840x2160 looks huge in pixels vs 1920x1080) is finicky to align cleanly on a 6-inch phone screen without accidental gaps (trapping cursors at edges) or invalid overlaps.
  * Arrangement is a rare one-time desk setup task, **not** a recurring couch action.
  * **Recommendation:** Defer manual `(x, y)` arrangement to Windows Settings (`ms-settings:display`).

### 4.7 Resolution, Refresh Rate & DPI Metadata
* **Read-Only Query (Safe & Useful for Labels):**
  * `QueryDisplayConfig` provides active resolution via `DISPLAYCONFIG_SOURCE_MODE` (`width`, `height`), refresh rate via `DISPLAYCONFIG_PATH_TARGET_INFO.refreshRate` (`Numerator / Denominator`, e.g., `60000/1001 = 59.94 Hz`, or `vSyncFreq` in `DISPLAYCONFIG_VIDEO_SIGNAL_INFO`—noting Win11 DRR keeps physical vs virtual rates separate), and DPI scale via `GetDpiForMonitor` (`dpi / 96 * 100` -> `100%`, `150%`, `200%`).
  * Showing `"LG TV (3840×2160 @ 120 Hz • 200%)"` helps users distinguish identically named monitors or verify TV mode.
* **Changing Resolution / Refresh Rate Remotely (Avoid in MVP):** High risk of `"No Signal / Mode Not Supported"` on TVs/AVRs (especially 4K120 / HDMI 2.1 / HDR handshakes), unnecessary for couch remote usage.

---

## 5. Safety, Privileges & Disruptive Reset Analysis

### Privilege Requirements (Confirmed via MS Docs)
* **Standard User Sufficiency:** `SetDisplayConfig`, `ChangeDisplaySettingsExW`, `EnumDisplayMonitors`, `QueryDisplayConfig`, and `SetCursorPos` **do not require Administrator elevation** when called from an **interactive user desktop session** (Session ≥ 1).
* **Session 0 Failure:** Calling `SetDisplayConfig` or `ChangeDisplaySettingsExW` from a Windows Service (Session 0, even as `SYSTEM`) fails with `ERROR_ACCESS_DENIED` because Session 0 has no interactive window station (`WinSta0`). PcRemote already runs as a standard user console/tray process (`AGENTS.md` §5), so privileges align natively.
* **Lock Screen / UAC Desktop:** If the workstation is locked (`Win+L`) or a UAC secure desktop is active, `GetCursorPos` / `SendInput` / display config calls fail until unlocked.

### Disruptive Side Effects of Display Topology Changes
Every OS topology change (`SetDisplayConfig` enable/disable, primary switch, clone/extend switch) triggers **real side effects** on Windows:
1. **1–4 Second Black Screen / HDMI Re-Handshake:** TVs and AV receivers drop sync and re-negotiate HDCP/HDMI/HDR, causing momentary blanking.
2. **Window & Fullscreen App Migration:** Disabling a display migrates all open windows onto surviving monitors (often scrambling window sizes across DPI boundaries); fullscreen/exclusive DirectX games may minimize or crash.
3. **HDMI Audio Endpoint Switching:** Disabling the TV or switching to "PC Monitors Only" disconnects the TV's HDMI audio device, causing Windows to auto-switch audio to desktop speakers/headphones (or mute playback until re-selected).
4. **Stranding Risk:** If the user disables the TV while sitting on the couch (or enables a broken HDMI output as sole display), they cannot see any UI to undo it!

### Safety Classification Matrix

| Capability | Risk Level | Classification | Required Guardrails |
| :--- | :--- | :--- | :--- |
| **List displays + friendly names + res/DPI** | None | **Safe & Practical** | Read-only; filter duplicate CCD paths; gracefully fallback if `friendlyNameFromEdid` is false. |
| **Jump cursor to display** | None | **Safe & Practical** | Instant `SendInput` warp to `rcMonitor` center; zero topology change. |
| **Lock touchpad cursor to display** | Very Low | **Safe & Practical** | Pure software clamp in `Win32InputController` (not `ClipCursor`); auto-clear on disconnect or monitor removal. |
| **Set Primary Display** | Medium | **Expose with Guardrails** | Atomic `SetDisplayConfig` shifting **all** active monitors so target = `(0,0)`; warn user briefly in UI. |
| **Enable / Disable Display (or "TV Only" / "Extend All" Presets)** | High | **Expose with Guardrails** | 1) Validate via `SDC_VALIDATE` first.<br>2) **Hard block** disabling the last active display.<br>3) **15-second auto-revert confirmation** on Android (and backend timer!), reverting to previous CCD snapshot if user doesn't tap "Keep". |
| **Duplicate / Extend Mode Toggle** | Medium-High | **Expose with Guardrails** | Same **15-second auto-revert** timer; show clear error if GPU driver rejects 3-way clone. |
| **Manual `(x,y)` Arrangement / Res / Refresh Picker** | High / Cluttered | **Avoid / Defer to Windows** | Leave to `Win+P` / Windows Settings (`ms-settings:display`). |

---

## 6. Minimal Mobile UI & Protocol Extension Sketch

### Mobile UI Placement (Fitting Existing PcRemote Design)
PcRemote's main screen (`TouchpadScreen.kt`) intentionally dedicates ~80–85% to the touchpad above `QuickControlsDock.kt` (two compact 4-button rows). Adding display controls directly onto `QuickControlsDock` would crowd thumb controls.

**Recommended Minimal Couch UI:**
1. **Entry Point (Zero Clutter on Main Touchpad):**
   * **Primary entry:** Add a **"Displays"** row/card inside `SettingsSheet.kt` (tapped from the top-right gear icon) — or a compact display chip (`"TV • Lock"`) next to the gear icon in `TopStatusBar` *only* when `displays.size > 1`.
   * Tapping opens a clean `DisplaySheet` (`ModalBottomSheet`, matching `SettingsSheet` styling):
     * **Active Target Segmented / Radio List (Zero-Risk Zone):** Each active display shows friendly name (`"LG TV"`, `"DELL U2723QE"`), resolution/DPI subtitle (`"3840×2160 • 200%"`), `Primary` badge, **"Jump Here"** tap action, and a **"Lock Cursor Here"** switch (toggling software confinement for the selected display).
     * **Quick Topology Section (Guarded Zone, collapsible or below divider):**
       * Per-display **Power/Active switch** (disabled/locked if it is the sole active display).
       * **"Make Primary"** button on inactive-primary active displays.
       * 2 simple preset chips: **"Extend All"** and **"TV / Selected Only"** (instead of confusing 3-way clone/arrangement controls).
     * **15-Second Revert Banner/Dialog:** After any topology change, show an inline countdown (`"Keep display changes? Reverting in 12s"` with **`Keep`** and **`Revert Now`**). **Crucial:** The 15s rollback timer must run on the **Windows backend** too, so if Wi-Fi drops or the user loses sight of the TV, Windows restores the prior snapshot automatically!

### Wire Protocol Extension Sketch (v1-Compatible Additive Messages)
Following `CONTEXT.md` §6 (`snake_case`, top-level `"type"`, non-breaking additive extension or protocol `version: 2` capability flag in `hello`):
* **Client -> Server:**
  * `{"type": "get_displays"}` -> asks backend to query and reply with `displays`.
  * `{"type": "focus_display", "id": "<stable_id>", "warp": true, "lock": true}` -> zero-disruption cursor warp and/or software cursor confinement (`"id": null` unlocks confinement).
  * `{"type": "set_primary_display", "id": "<stable_id>", "confirm_timeout_s": 15}` -> atomic CCD primary switch with rollback timer.
  * `{"type": "set_display_active", "id": "<stable_id>", "active": false, "confirm_timeout_s": 15}` -> enable/disable single output with `active_count >= 1` guard and rollback timer.
  * `{"type": "set_display_mode", "mode": "extend" | "clone", "confirm_timeout_s": 15}` -> `SDC_TOPOLOGY_EXTEND` / `SDC_TOPOLOGY_CLONE` with rollback timer.
  * `{"type": "confirm_display_change"}` / `{"type": "revert_display_change"}` -> cancels or immediately executes the backend rollback snapshot.
* **Server -> Client:**
  * `{"type": "displays", "locked_id": "<stable_id_or_null>", "pending_revert_s": 0, "displays": [{"id": "...", "name": "LG TV", "gdi_name": "\\\\.\\DISPLAY3", "active": true, "primary": false, "x": 2560, "y": 0, "width": 3840, "height": 2160, "refresh_hz": 120.0, "dpi_scale": 2.0}]}`
  * **Important `id` Stability:** Key `"id"` by CCD `(adapter_luid_or_path_hash, target_id)` or `monitorDevicePath` (not Wiremote's `\\.\DISPLAYx`, which can renumber when displays are disabled/re-enabled!).

---

## 7. Alternatives Evaluated

| Option | Pros | Cons | Verdict |
| :--- | :--- | :--- | :--- |
| **A. Cursor Targeting + Software Confinement (`EnumDisplayMonitors` + `QueryDisplayConfig` + `Win32InputController` clamp)** | Instant (<1 ms), zero flicker, zero audio/window disruption, zero stranding risk, works alongside desk mouse | Does not physically turn off monitor backlights | **Best Phase-1 / Core UX** |
| **B. CCD API (`QueryDisplayConfig` + `SetDisplayConfig`)** | Official Win32 API in `user32.dll`, friendly EDID names, handles 3+ displays atomically, supports `SDC_VALIDATE` + snapshot rollback | ~150–250 lines of careful `ctypes` struct definitions; requires 3-display hardware testing | **Best Backend Engine** for both enumeration and guarded topology actions |
| **C. `ChangeDisplaySettingsExW` + `EnumDisplayDevicesW`** | Smaller `ctypes` struct surface (`DEVMODEW` + `DISPLAY_DEVICEW`) | No EDID friendly names without WMI; non-atomic multi-monitor batching; error-prone coordinate shifting (as seen in Wiremote) | **Rejected** for topology switching; avoid WMI |
| **D. `DisplaySwitch.exe` CLI (`/internal`, `/external`, `/clone`, `/extend`)** | 1-line subprocess call | Designed for 2 displays (`Win+P`); cannot disable 1 of 3 monitors; Win11 22H2+ string-flag quirks; no friendly names or status readback | **Rejected** |
| **E. Win32 `ClipCursor` for active-display lock** | Kernel-enforced rectangle clamp | Shared global resource; breaks on `Alt+Tab` / UAC / focus change; blocks physical desk mouse | **Rejected** in favor of in-controller clamping |

---

## 8. Limitations & Risks

1. **HDMI Hot-Plug Detect (HPD) Behavior:** Some TVs (especially LG/Samsung OLEDs or AVRs) drop HDMI HPD when powered off with the TV remote, causing Windows to remove the monitor from `QDC_ONLY_ACTIVE_PATHS` (and sometimes even `targetAvailable`) until turned back on—meaning Windows cannot software-enable a TV that is completely asleep without HDMI-CEC or Wake.
2. **Audio Output Hijacking:** Disabling the TV or switching displays causes Windows to change the default audio playback endpoint, which PcRemote does not manage (audio endpoint switching is out of scope unless separately added).
3. **64-Bit `ctypes` Struct Packing Risk:** CCD structs (`LUID`, `DISPLAYCONFIG_PATH_INFO`, `DISPLAYCONFIG_MODE_INFO` union, `DISPLAYCONFIG_TARGET_DEVICE_NAME`) have strict alignment and fixed sizes. Every struct must have explicit `ctypes.sizeof(...)` unit tests (matching `AGENTS.md` §9.2 for `INPUT`).
4. **Disconnected / Headless Session:** If Windows is locked or disconnected via RDP, `QueryDisplayConfig` / `SetDisplayConfig` / `GetCursorPos` can fail; backend must catch errors cleanly without dropping the WebSocket session (matching `server.py` line 239).
5. **Dual-Agent / Version Compatibility:** Old Android clients ignore unknown server messages (`ignoreUnknownKeys = true` in `Messages.kt`), and old servers reject unknown types with `UNKNOWN_TYPE` without closing the session (`server.py` line 233). Still, capability negotiation (e.g., `"capabilities": ["displays_v1"]` in `hello` or protocol `version = 2`) prevents old UIs from showing unsupported buttons.

---

## 9. `AGENTS.md` Constraint Alignment

* **Zero Forbidden Dependencies (`AGENTS.md` §8):** Pure Python stdlib `ctypes` against `user32.dll` / `shcore.dll` — **zero** new Python packages (`no pywin32, no WMI, no comtypes`) and **zero** new Android libraries.
* **Module Size & Clean Seam (`AGENTS.md` §2, §4):** Display enumeration/control belongs in a focused backend module (`win32_display.py`, ~150–250 lines) behind an optional/clean protocol seam (extending `InputBackend` or a dedicated `DisplayBackend` with a `MockDisplayController` for `--dry-run` and `pytest`), so automated tests never touch real monitors.
* **Hot Path Protection (`AGENTS.md` §2.2):** `move` at 60–120 Hz must **never** call `QueryDisplayConfig` per frame! Cache the active display `RECT` bounds in memory and refresh only on explicit `get_displays`, topology calls, or `WM_DISPLAYCHANGE` / periodic invalidation (or inexpensive `MonitorFromPoint` + `GetMonitorInfoW` on cache miss).
* **No Stuck State (`AGENTS.md` §2.3):** Software cursor confinement must clear automatically on session disconnect/takeover (`_end_session` / `release_all`), and any pending topology change must auto-revert if the session drops before confirmation!
* **Scope Discipline (`AGENTS.md` §5.2):** Keep UI minimal (bottom sheet off `Settings` / status bar); no remote screen thumbnails/streaming (explicitly out of scope).

---

## 10. Estimated Complexity & Phased Recommendations

### Phased Rollout Recommendation
* **Phase A (Low Risk, High Couch Value — Recommended First):**
  * **Backend:** `win32_display.py` read-only CCD + `EnumDisplayMonitors` enumeration + software cursor warp (`focus_display` with `warp`) + optional software cursor lock (`lock`) inside `Win32InputController`.
  * **Android:** Compact Display Target selector in `SettingsSheet` (or status bar badge) with "Jump Cursor" & "Lock to Display".
  * **Estimated Effort:** ~180 lines Python + unit tests (fake `user32` / `MockDisplayController`); ~150 lines Kotlin + Compose/ViewModel tests. **Risk: Very Low.**
* **Phase B (Moderate Risk, Guarded Power-User Controls — Optional Follow-up):**
  * **Backend:** `SetDisplayConfig` primary switching, per-display enable/disable (`>= 1 active` invariant), `"TV Only"` / `"Extend All"` presets, and **backend-enforced 15s snapshot auto-revert** (`SDC_VALIDATE` pre-check + `asyncio` timer).
  * **Android:** Toggle switches + "Make Primary" + 15s "Keep / Revert" confirmation banner.
  * **Estimated Effort:** ~200 lines Python (CCD mode manipulation + rollback state machine + thorough mock tests) + real 3-display manual validation; ~150 lines Kotlin. **Risk: Medium** (driver/HDMI quirks require real 3-display hardware verification).

---

## 11. Open Questions / Unverified Version-Dependent Details

1. **CCD Re-Enabling Without Cached Mode Entries:** When re-enabling a disabled display via `SetDisplayConfig` using `QDC_ALL_PATHS`, exact driver behavior when passing `SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_ALLOW_CHANGES` with `modeInfoIdx = DISPLAYCONFIG_PATH_MODE_IDX_INVALID` vs. `QDC_DATABASE_CURRENT` should be empirically verified on Windows 10/11 across NVIDIA/AMD/Intel drivers (specifically on a 3-display GPU).
2. **TV Power-Off HPD Behavior:** Does the target living-room TV drop HDMI Hot-Plug Detect when turned off with its IR remote, or remain visible as a connected inactive/active path in `QDC_ALL_PATHS`? (Hardware-specific.)
3. **Wire Compatibility Strategy:** Should display capabilities be gated via a `"capabilities": ["display_control"]` field in `hello` (keeping `PROTOCOL_VERSION = 1` backwards-compatible) or bumped to `version = 2`? (Requires Phase 4/feature design decision if implemented.)
4. **Tray / CLI Integration:** Whether `WM_DISPLAYCHANGE` cache invalidation requires a hidden message-only HWND or whether refreshing cached monitor rects on `get_displays` + lightweight `GetMonitorInfoW` check on cursor display change is simpler and avoids extra threads.
