# Open Questions & Verification Checklist (`PcRemote`)

> **Scope:** Hardware, software and product decisions from R2–R7, [R8 device checks](#r8) and [R9 window and TV findings](#r9).
> **Rule:** Items marked unverified were not live-tested during this research-only pass; each entry specifies a concrete, non-guessing verification step on target devices.

---

## 1. Target PC OS, Driver & Display Hardware Unknowns

| ID | Unknown / Version-Dependent Detail | Source Ref | Risk if Unchecked | Concrete Verification Step | Recommendation |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Q1.1** | **Phase 4 Baseline Real-Hardware Behavior** (4K TV 150–300% DPI ballistics, Wi-Fi latency, mid-drag Airplane Mode `release_all()`, PC/phone sleep/wake recovery) | `IMPLEMENTATION_PLAN.md` §Phase 4, `CONTEXT.md` §10 | Uncaught real-world stutter, DPI mismatch, or sleep-resume issues before adding v1.1 features | Launch `python -m pcremote` on target PC connected to TCL 55C6K and run all 5 Phase 4 scenarios from the Android phone | **Execute first (P0 gate)** before any new feature work |
| **Q1.2** | **TV Power-Off HDMI Hot-Plug Detect (HPD) Behavior** on TCL 55C6K + GPU | R7 §1, §8.1, §11.2 | If TV drops HDMI HPD on standby, `QDC_ALL_PATHS` loses the TV path and Windows cannot software-enable it | Turn TCL 55C6K off via RC833A remote; run `QueryDisplayConfig(QDC_ALL_PATHS)` on PC and check if TV `targetAvailable` stays `True` or disappears | Verify empirically; document that deep-standby TVs may require IR/remote wake first |
| **Q1.3** | **CCD `SetDisplayConfig` Re-Enabling Without Cached Mode Entries** (`SDC_USE_SUPPLIED_DISPLAY_CONFIG \| SDC_ALLOW_CHANGES` with `DISPLAYCONFIG_PATH_MODE_IDX_INVALID` vs `QDC_DATABASE_CURRENT`) on target GPU | R7 §4.4, §11.1 | Re-enabling a disabled monitor could fail with `ERROR_INVALID_PARAMETER` on specific NVIDIA/AMD/Intel drivers | Test `SDC_VALIDATE` + `SetDisplayConfig` disable -> re-enable cycle on the target 3-display PC | Required gate before **Display Phase B (P2.1)**; keep `ChangeDisplaySettingsExW(ENUM_REGISTRY_SETTINGS)` fallback if needed |
| **Q1.4** | **Windows 11 22H2–24H2+ `DisplaySwitch.exe` & DRR / HDR / DSC Mode-Switch Delays** | R7 §1, §4.7 | String flags (`/extend`, `/clone`) may pop flyouts; HDR/4K120 DSC handshakes may exceed short revert timers | Measure real TV/AVR re-handshake blanking duration during primary/extend switches; avoid `DisplaySwitch.exe` altogether | Use CCD `SetDisplayConfig` (not `DisplaySwitch.exe`) and verify 15s revert timer leaves ample margin after 1–4s HDMI blanking |
| **Q1.5** | **Display Bounds Cache Invalidation (`WM_DISPLAYCHANGE` HWND vs On-Demand/Periodic Refresh)** | R7 §9, §11.4 | Stale cached `rcMonitor` bounds after desktop resolution change could mis-clamp software cursor lock | Test `get_displays` refresh + cheap `MonitorFromPoint`/`GetMonitorInfoW` check on cursor display change vs hidden message-only HWND | Prefer on-demand (`get_displays` / `focus_display`) + `GetMonitorInfoW` verification before adding a hidden HWND thread |
| **Q1.6** | **Undocumented `IPolicyConfig` COM ABI Stability** (`CLSID 870af99c-...`, `IID f8679f50-...`, slot 11 `SetDefaultEndpoint`) on target Windows 10/11 build | R5 §1, §6.1, §9.2 | Could fail or crash if Microsoft alters undocumented `IPolicyConfig` vtable in 24H2/25H2+ | Test `CoCreateInstance` + `SetDefaultEndpoint` safely on target PC only if audio output switching is prioritized | **Defer (P3)**; do not include in P1 master-volume scope |

---

## 2. Target PC Media, Browser & Desktop App Unknowns

| ID | Unknown / Version-Dependent Detail | Source Ref | Risk if Unchecked | Concrete Verification Step | Recommendation |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Q2.1** | **Brave / Chromium 138+ Native UIA `AXMode` Overhead & Control Tree** (`OmniboxViewViews`, `NewTabButton` locale/structure, 4K video CPU impact) | R6 §1, §7.1, §7.3, §10.1 | Touching Brave with UIA could trigger continuous `AXTreeUpdate` serialization, causing frame drops during 4K playback | Open Brave `chrome://accessibility` + 4K YouTube/streaming video + Task Manager; invoke `Inspect.exe` / `ElementFromPoint` once and observe `AXMode` flags & CPU | Gate **P2.2 (`Smart` keyboard)** behind empirical Brave 4K profiling; keep `Disabled` zero-overhead by default |
| **Q2.2** | **ChatGPT Live Web UI Focus Variations in Brave** (`#prompt-textarea` `Edit` vs `Document` `IsEditable`, drawer focus timing) | R6 §1, §7.4, §10.2 | OpenAI frontend updates or viewport width could change JS `.focus()` timing (>400 ms) or UIA `ControlType` | Open `chatgpt.com` in Brave on target PC; inspect hamburger button and `#prompt-textarea` in `Inspect.exe` / Accessibility Insights | Rely on geometric non-containment (`click(x, y)` inside Web `Document` button != focused rect) rather than brittle DOM IDs |
| **Q2.3** | **Physical Keyboard Co-Existence with `Smart` Auto-Keyboard** | R6 §10.4 | Pressing `Ctrl+T` on a physical desk/couch keyboard could unexpectedly pop the phone keyboard | Test `Ctrl+T` on physical keyboard while phone is connected (requires tracking recent physical keyboard input or accepting only PcRemote-originated shortcuts) | Trigger shortcut rule only on PcRemote-dispatched `KeyMessage`s or suppress if non-PcRemote input occurred recently |
| **Q2.4** | **Spotify Desktop `TryChangePlaybackPositionAsync` Seeking Reliability** | R2 §1, §4.1.3, §9.1 | Some Spotify CEF builds report `IsPlaybackPositionEnabled = True` yet snap back on timeline scrubs | Play a track in installed Spotify Desktop on target PC and test SMTC `TryChangePlaybackPositionAsync` (e.g., via Windows quick test script) | Gate seek slider smoothness on live test; fall back gracefully if position snaps |
| **Q2.5** | **VLC Version on Target PC (3.0.x vs 4.0 Nightly `win_smtc`)** | R2 §1, §4.1.3, §9.2 | VLC 3.0.x lacks native SMTC (no metadata/seek out of the box, falls back to `VK_MEDIA_*`) | Check `vlc --version` and whether `GlobalSystemMediaTransportControlsSessionManager` lists VLC when playing a video | Rely on `VK_MEDIA_*` fallback in P1.2; only consider `vlc-win10smtc` plugin or opt-in VLC HTTP (P3) if VLC 3.x metadata is essential |
| **Q2.6** | **YouTube Music (Brave/Chrome PWA) SMTC Behavior & `HardwareMediaKeyHandling`** | R2 §1, §4.1.3, §9.3 | If user disabled `HardwareMediaKeyHandling` or runs multiple audio tabs, SMTC session or `next`/`prev`/thumbnail may be missing | Play YouTube Music in Brave tab/PWA while checking `GetSessions()` (`source_app_user_model_id`, `thumbnail`, `IsNextEnabled`) | Verify `chrome://flags/#hardware-media-key-handling` is Default/Enabled; prefer `Playing` session in `GetSessions()` |
| **Q2.7** | **DriveCinema `:desktop` Response to `VK_MEDIA_PLAY_PAUSE`** | R3 §1, §6, §9.1 | `PlayerScreen.kt` handles Compose `Space`/`K`, likely ignoring `VK_MEDIA_PLAY_PAUSE` | Launch DriveCinema `:desktop` on Windows and press media play/pause key (or send `media: play_pause`) | Confirmed `Space` (`KeyboardSheet`) + canvas click work; verify `VK_MEDIA_PLAY_PAUSE` during P0.1 smoke test |
| **Q2.8** | **PyWinRT (`winrt-*`) Wheel Size & Transitive Dependencies on Target Python 3.11+** | R2 §1, §4.1.2 | Need exact offline wheel footprint (`winrt-runtime`, `Foundation`, `Media.Control`, optional `Storage.Streams`) | Run `pip install --dry-run winrt-Windows.Media.Control winrt-Windows.Foundation` on target Windows Python 3.11+ | Keep under optional `[project.optional-dependencies] media` |

---

## 3. Target TV & Android Phone Hardware Unknowns

| ID | Unknown / Version-Dependent Detail | Source Ref | Risk if Unchecked | Concrete Verification Step | Recommendation |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Q3.1** | **TCL 55C6K Firmware Version (Android 12 vs T653T01 Android 14) & Standby Wake Behavior** | R4 §1, §6, §9.1 | Deep sleep may drop Wi-Fi (`6466`) and/or Bluetooth HID, preventing remote wake without RC833A IR | Inspect TV `Settings > System > About` (OS/firmware build) and "Quick Start" / "Networked Standby"; test Bluetooth HID & Wi-Fi `6466` reachability 5 min after power-off | Verify on unit before scoping any TV remote wake promises |
| **Q3.2** | **Target Android Phone `BluetoothHidDevice` Profile Support** | R4 §1, §4.3, §9.2 | Some non-Pixel OEMs set `bluetooth.profile.hid.device.enabled = false`, causing `registerApp` to fail | Run `adb shell getprop bluetooth.profile.hid.device.enabled` on the user's phone (and check `getProfileProxy(HID_DEVICE)`) | Must verify `true` before investing in `BluetoothHidDevice` TV Mode (P3) |
| **Q3.3** | **TCL 55C6K Open Local Network Ports & Google TV Remote Service Version** | R4 §1, §6, §9.3, §9.4 | Unverified whether any non-standard local control port exists alongside `6466/6467` and Cast `8009`, or if Play Store updates altered v2 edge behavior | Run port/mDNS scan (`nmap` / `avahi` / `dns-sd`) on TCL 55C6K LAN IP | Confirm only standard Android TV ports (`6466/6467`, `8009`) exist; prefer `BluetoothHidDevice` if TV mode is ever built |

---

## 4. Product & `AGENTS.md` Governance Decisions (User Sign-Off Required)

| ID | Decision Needed | Options & Tradeoffs | Source Ref | Recommendation |
| :--- | :--- | :--- | :--- | :--- |
| **Q4.1** | **`AGENTS.md` §3/§8 Exception Policy for Python Media/Audio Dependencies** | **A:** Optional `[media]` extra (`winrt-Windows.Media.Control`, `winrt-Windows.Foundation`, mirroring `[tray]`) + pure stdlib `ctypes` COM for WASAPI.<br>**B:** Also allow optional `pycaw`/`comtypes`/`psutil` for faster WASAPI/UIA dev. | R2 §7, §9.5; R5 §7, §9.3; R6 §8 | **Option A:** Keeps `websockets>=14.0` sole core dep, uses `[media]` like `[tray]`, and keeps WASAPI/UIA zero-dep via `ctypes` |
| **Q4.2** | **Meaning & Default of Three-Mode Keyboard Setting (`Disabled` / `Manual` / `Smart`)** | **Manual Option A** (explicit-only, identical to `Disabled`) vs **Manual Option B** (non-intrusive badge/pill hint on `btn_keyboard`, never pops IME). Also choose default: `Disabled` vs `Manual` vs `Smart`, and whether to expose `Ctrl+T`/`Ctrl+L` outside `KeyboardSheet`. | R6 §5.2, §9.2, §9.3, §10.3 | Adopt **Manual Option B** (subtle `btn_keyboard` hint so 3 modes are distinct), default to **`Disabled`** (zero `AXMode`), and evaluate promoting `Ctrl+T`/`Ctrl+L` |
| **Q4.3** | **Media Album Artwork Strategy** | **A:** Text-only `now_playing` strip (minimal, zero HTTP/image deps).<br>**B:** Serve SMTC thumbnail via HTTP `GET /media/artwork` on port `9876` (with `Origin` rejection) to stay under `MAX_FRAME_BYTES = 64 KiB`.<br>**C:** Base64 WebP/JPEG downscaled via `Pillow` (adds `Pillow` requirement). | R2 §4.3, §6.4, §9.4; R5 §4.1 | Start with **Option A (text-only)** in P1.2; add **Option B (`GET /media/artwork`)** only if album art on couch screen is desired |
| **Q4.4** | **Per-App Audio Mixer & Output Device Switcher Scope** | Master volume + mute only (P1.2) vs adding per-app session sliders (`ISimpleAudioVolume`) + undocumented `IPolicyConfig` output switcher (P3) | R5 §9.1, R2 §8 | Ship **Master volume/mute first (P1.2)**; defer per-app mixer/device switch to **P3** |
| **Q4.5** | **TV Remote Scope & `AGENTS.md` §5.1 Exception** | **A:** Keep PcRemote strictly Windows-only (use RC833A / Google TV app for TV).<br>**B:** Sign off scope expansion for `BluetoothHidDevice` TV mode (zero TLS/libs).<br>**C:** Explicitly waive `AGENTS.md` §5.1 (`no TLS/certs`) & §8 (`Protobuf`) for Android TV Remote v2 (`6466/6467`). | R4 §7, §8 | Choose **Option A** until Phase 4 finishes; if TV mode is later requested, prefer **Option B (`BluetoothHidDevice`)** |
| **Q4.6** | **Wire Protocol Evolution Convention (`hello.capabilities` in `v1` vs `version = 2`)** | Keep `PROTOCOL_VERSION = 1` with additive `hello.capabilities: list[str]` + new message types (backward-compatible via `ignoreUnknownKeys = true`) vs bumping `version` to `2` | R7 §11.3, R2 §6.6, R6 §5.3 | Keep **`PROTOCOL_VERSION = 1` + `hello.capabilities`**, documented in `CONTEXT.md` §6 & §10 prior to P1 |
| **Q4.7** | **Wiremote MIT License Attribution** | If any concrete constants/structs (e.g., `IPolicyConfig` GUIDs/vtable comments) are adapted from Wiremote, retain the MIT copyright notice (`Copyright (c) 2026 wirekurosastak`) | R5 §9.4 | Include MIT notice in module docstring if `IPolicyConfig` or close ports are ever added |

<a id="r8"></a>

## 5. R8 issues and validation still open

30 December 2026 · [Implementation tasks](../IMPLEMENTATION_PLAN.md#m8) · [Couch controls](CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md) · [Remote access](REMOTE_ACCESS_RESEARCH.md). Source inspection at `3e39d52` only. No device outcomes inferred. These checks extend Q1.2 and Q3.1. Use normal pairing and known settings on owned devices. No port scans or debugging access are needed.

### Findings to reproduce

| ID | Evidence and impact | Verification and owner task |
|---|---|---|
| D1 · Misleading action and missing return path | [DisplaySheet](../android/app/src/main/java/com/pcremote/client/ui/display/DisplaySheet.kt) labels `disable` “Turn off”. The [provider](../backend/src/pcremote/win32_display.py) lists active targets only. Once only one remains the normal [header](../android/app/src/main/java/com/pcremote/client/ui/touchpad/TopStatusBar.kt) shortcut can vanish. Settings still opens Displays. | M8.1 and 7a. Disconnect one of two screens. Check both entry points, the inactive target and how to get it back. This is a verified UI limitation. A failed physical wake has not been reproduced. **M8.7:** displays that are off are listed with **Enable**, tested with a fake of the Windows calls; the real desk is open ([steps](#r8-d-m87)). |
| D2 · Extend is not an all-target guarantee | [apply_change](../backend/src/pcremote/win32_display_switch.py) passes `SDC_APPLY + SDC_TOPOLOGY_EXTEND` directly. Windows requests the [last extended configuration](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig). [The guard](../backend/src/pcremote/display_switch.py) compares before/after signatures, not the available target set. The mock models every target returning. | M8.2 and 7c. Start from two desk monitors extended, TV connected but inactive. Simulate unchanged, partial and full driver results. Capture actual target sets before claiming the cause on hardware. **M8.2:** an unchanged Extend is `no_change`, and the phone says that a connected screen can still be off. Which screens Windows leaves out is still a 7c question. **M8.7:** **All displays** and **Enable** name the exact displays, and anything else is undone. Extend all stays as it was. Hardware open ([steps](#r8-d-m87)). |
| D3 · False success after rollback or save errors | `DisplayChangeGuard._restore` and `_commit` log exceptions without propagating a failed outcome. `confirm` can still return `reverted` or `confirmed`. [Server](../backend/src/pcremote/server.py) timeout and takeover paths can also report a rollback after an error. On failed apply the pre-change listing can be reused. | M8.2. Fail each call or delay it beyond its timeout, then compare the real model state with the reported state for manual undo, auto-revert and takeover. A saved layout, temporary layout and unknown layout need different feedback. **Fixed in M8.2** with fakes; hardware open. |
| D4 · Deadline drift and possible late mutation | The guard arms its timer before the post-apply listing. The server sends a fresh full interval after that listing. [RemoteViewModel](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt) counts from receipt. Cancellation before a native call cannot stop an already running call. | M8.2. Delay the listing and the native operation separately. Verify expired Keep is refused, no stale pending message overtakes rollback, and restoration runs after the final native mutation. Timing risk, no field incident established. **Fixed in M8.2** with fakes; hardware open. |
| N1 · LAN boundary is broader than home Wi-Fi | [net_policy.py](../backend/src/pcremote/net_policy.py) accepts the shared IPv4 range and private peers. [The test](../backend/tests/test_auth_throttle.py) explicitly accepts `100.64.1.1`. No interface or tailnet ownership check exists. An allowed route plus disabled PIN can grant control. | M8.3. Test the address matrix with mocks. Check firewall and actual permissions with a PIN-enabled isolated dry run. Never expose a no-PIN listener to test this. **M8.3:** the shared range is refused until the owner allows one phone on the PC, always with the PIN. Tested with fakes and with real sockets in an isolated network namespace; the real network is open ([steps](#r8-n-m83)). |
| P1 · New action dispatch hazard (fixed in M8.5) | [M7.12 PowerControl.run](https://github.com/MONHuN23/PcRemote/blob/960ee2966623c6f45355f50212b5fdd29a865363/backend/src/pcremote/power.py) uses a final branch calling `end(action == "restart")`. Today the provider limits the action list. Simply adding hibernate or screen sleep to it could trigger shutdown. | Fixed in M8.5: every action has its own branch and an unknown one is refused as `unavailable` (`test_power.py`). |

### Device evidence sheets

For each run record date, build, OS/firmware, relevant client versions, initial state, action, observed result, elapsed time, recovery and pass/fail/untested. Redact network IDs, addresses, MACs, PINs, keys, filenames and private screen content. Keep failed attempts. Unit tests cannot substitute for these observations.

| ID | Setup and procedure | Evidence needed before claiming support |
|---|---|---|
| R8-D · Displays | Local operator and a known working rescue display. Record GPU/driver, connector, scaling and primary. Compare the active set and available targets with TV on PC HDMI, other input, standby, long standby, disconnected and reconnected. Try two desk panels, TV only, all, one removed and reboot. | Actual path identities before/after, visibility, window placement, HDMI audio, 15 s revert, explicit undo, Keep, link loss and physical rescue. Check OS sleep and input wake separately with and without playback. No unattended display changes. |
| R8-P · Power | Disposable unsaved work only. First use the mock. Then check advertised sleep/hibernate states, blocked shutdown, PC cancellation, phone closed, server restart, competing power actions and resume across the deadline. | Separate acceptance from execution, other-user refusal and missing confirmation. No forced close, duplicate or late action. Recheck a real shutdown only in a dedicated operator-approved trial. |
| R8-N · Network | Official clients, isolated PIN dry run. Compare trusted LAN, phone on mobile data and other Wi-Fi, manual IP and full MagicDNS, disabled DNS, unauthorized second test device, VPN loss, relay if observed and app resume. | Effective grants and firewall scope, time to auth and first response, median and p95 ping, drops, release time and route used. No discovery dependency, credentials on unknown routes or unsolicited takeover. |
| R8-W · Wake | Check firmware, NIC, standby power and network segment. With existing tools test short and overnight S3, explicit S4, hybrid shutdown, S5 and Modern Standby only where available. Repeat locally before remote. | For each supported state record sender, wired/Wi-Fi, requests, successful wakes, tailnet reachable, sign-in needed, health and auth times. Report unsupported and untested states separately, including no relay. |
| R8-T · TV | Record TCL model, region, firmware, Remote Service version, setup mode, Ethernet/Wi-Fi, network standby, CEC and speaker/eARC output. Pair, forget and re-pair. Test Home, mute, volume, HDMI from Home and another input, TV timer and standby with PC off. | Repeat each action from both relevant states. Verify picture and sound directly. Test wake after 1 min, 30 min and overnight plus full shutdown. Reject a standby action that can wake the TV. Record partial outcomes of TV-first/PC-last trials separately. |
| R8-S · Codex | Pair the desktop host once. Try sleep and resume with the host running, then try one approved favorite if needed. Record Windows lock and sign-in state. | Switch manually to ChatGPT, close PcRemote and verify a disposable local file edit. No duplicate host or automatic login. |

<a id="r8-d-steps"></a>

### R8-D: what to try for M8.1 (not yet run)

Do this at the PC, with a screen you can always see and the normal mouse in reach. Note pass, fail or not tried for each step.

1. **Before anything else** check that Windows Settings → System → Display (or Win+P → Extend) brings a missing screen back. Write down which one worked.
2. Write down GPU, cables, scaling, main display and which screens are on.
3. With two screens extended, open a throwaway window on the TV. From the phone use **Move window left** and **right**, once on a normal and once on a maximized window. Then **Previous app**.
4. Open Displays, choose the TV, tap **Disconnect from desktop**. Try each of **Revert**, waiting 15 s, and **Keep**.
5. After Keep with one screen left: is the Displays button still in the header, and Displays still in Settings? Does **Extend all** bring the screen back?
6. If a screen stays dark or missing, note which case it is: not listed by Windows (missing target), listed but off the desktop (inactive path), TV on another input (wrong input), or panel asleep (panel sleep). Note what brought it back.
7. If you have them, repeat with two desk screens plus the TV. List the combinations you did not try.

<a id="r8-d-m82"></a>

### R8-D: what to try for M8.2 (not yet run)

Do steps 1 and 2 above first. Before and after each try, note which screens are on, which one is the main display, and which device plays the sound (click the speaker icon in the taskbar).

1. **Keep, Revert, timeout.** TV on, Displays, choose the TV, **Only**. Try **Revert**, waiting for zero, and **Keep**. The phone, the PC window and the screens must agree each time.
2. **Answer on the PC.** Repeat once and press **Revert** in the PcRemote window, then once **Keep**. The question on the phone closes too.
3. **Phone gone.** During the countdown turn off the phone's Wi-Fi. The old layout comes back within about 15 s. Connect again: no question, no yellow note.
4. **Slow HDMI.** Put the TV in standby or on another input, then **Extend all** or **Only** the TV. The countdown starts only when Windows lists the TV. If it takes longer than 20 s, the phone says that the layout is unverified, and the PC goes back by itself.
5. **Pull the plug.** During the countdown unplug the TV's HDMI cable, then tap **Keep**. Nothing may be saved: the phone says that the screens changed. Plug it back in and note what Windows does.
6. **Extend with a screen that stays off.** Two desk screens on and the TV connected but off the desktop: **Extend all**. If Windows changes nothing, the phone must not say that every screen is on.
7. **PcRemote ended.** Start a change and end PcRemote in Task Manager during the countdown. Nobody goes back now. Check that Win+P brings the old layout back.
8. **On the phone:** with the keyboard open, start a change. The question is above the keyboard, turning the phone keeps the countdown, and Back means Revert.

<a id="r8-d-m87"></a>

### R8-D: what to try for M8.7, display profiles (not yet run)

Needs the new PcRemote.exe and the new phone app. No real display was changed in any test so far. Sit at the PC, and check first that Win+P or Windows Settings > System > Display brings a missing screen back. Note pass, fail or not tried for each step.

**The list**

1. Both desk monitors on, TV connected but off the desktop. Open Controls > Displays on the phone. Is the TV under **Connected · outside desktop**? Compare all names with Windows Settings > System > Display.
2. Put the TV in standby, then on another input, then unplug it. Note for each whether it is still listed.

**Save**

3. Set up your desk as you like it: positions, primary, 144 Hz. **Display profiles > Save current layout**, name it Desktop. Nothing may change on the screens.
4. Tap **Enable** on the TV, **Keep**. Then choose the TV, **Only**, **Keep**. Save this as Cinema.

**Try**

5. **Desktop > Try layout.** Try **Revert**, waiting for zero, and **Keep** once each. After Keep: are the positions, the primary display and 144 Hz the same as in step 3?
6. **All displays**, Keep. Is every screen on, with the desk monitors where they were? If the question says that Windows chose other sizes or positions, note them.
7. From Cinema, with no other screen on, go back with **Controls > Desktop**. Write down how long it takes until you see a picture.
8. In Desktop's preview choose the other monitor as primary, try and keep it. Desktop now has it as its default.
9. The same from the PC window: **Settings > Display profiles**, Try, and answer once in the window and once on the phone.

**Around it**

10. HDMI sound: play something, switch to Cinema and back. Which device plays the sound each time?
11. Windows and apps: note where open windows end up after Cinema and after Desktop. Close an app on the TV and start it again after Desktop. Does it open on a screen that is on?
12. Restart the PC. All profiles are still usable and marked right.
13. Plug one monitor into another port. Its profile says that the display is missing or on another port, and nothing else is offered in its place. **Edit > Use the current layout** repairs it. Plug it back.
14. Unplug the TV and open Cinema: it can't be tried, and the phone names the TV.
15. End PcRemote in Task Manager during a countdown for **Desktop**. Nobody goes back now. Note whether Win+P brings the old layout back, and what is on after a restart. Windows may remember a set of displays by itself.

**What must not happen**

16. No screen turns on that the preview didn't list. Nothing stays changed without Keep.
17. Over Tailscale the phone shows no profiles, no Enable and no Desktop shortcut.
18. The old phone app with the new PC, and the new app with the old PC, still show and switch displays as before.

<a id="r8-d-m84"></a>

### R8-D: what to try for M8.4 and Power (not yet run)

Needs the new PcRemote.exe and the new phone app.

1. **Controls.** The sliders button in the header opens it. Displays and Windows, Power and Settings are there. Each one opens, Back returns, Close leaves.
2. **One thumb.** Hold the phone as on the couch. Can you reach every entry? Is the pad still easy to use?
3. **Windows.** With a normal window, then a maximized one: **Move window left** / **right** moves it to the other screen. **Previous app** switches once.
4. **Drag Lock.** Lock a drag, then open Controls. The PC's button is released.
5. **Power.** **Lock** from Controls, then sign in at the PC. **Restart** and **Shut down** ask first: try **Cancel**, and each one for real when nothing is unsaved.
6. **Quick button.** Settings > Quick buttons > **Controls**. It opens the panel and does nothing on the PC.
7. **TalkBack.** Turn it on and walk through Controls. Every entry says what it is.

<a id="r8-p-m85"></a>

### R8-P: what to try for M8.5, the sleep timer (not yet run)

These steps really put the PC to sleep or shut it down. Close everything first and use only a throwaway document. Needs the new PcRemote.exe and the new phone app. Note pass, fail or not tried for each step.

**Prepare**

1. In the PcRemote window keep **Require PIN** on and turn on **Sleep timer**. On the phone open Controls > Power & timer > Sleep timer. Which of Sleep, Shut down and Hibernate are there?
2. Before turning it on, the same page should say how to allow it.

**Phone and PC show the same**

3. Start Sleep in 15 min, then compare the countdown on the phone, in the PC window and in the tray menu. Change it to 30 min on the phone. Cancel it in the PC window: the phone says so.
4. Start 15 min and close the phone app. The PC goes on counting. Open the app again: the same timer is there. If you have a second phone, connect it with the PIN and cancel from there.
5. While a timer runs, try **Sleep** in the Power menu (refused, "Cancel it first"), then **Lock** (works). Cancel the timer while the PC is locked.
6. While a timer runs, try **New PIN**, turning off **Require PIN**, and **Quit** in the window and in the tray. Each one asks first.

**The end of the time**

7. **Sleep** in 2 minutes. In the last minute the phone and the PC warn. Then the PC sleeps. Wake it and tap **Reconnect** on the phone (since M9.7 it stops after three attempts): the window says that the PC went to sleep.
8. The same with a video in fullscreen. Did you see the PC's notification? Windows may hide it.
9. **Shut down** in 1 minute with nothing open. The PC turns off and the phone says "Off".
10. **Shut down** in 1 minute with unsaved text in Notepad. Windows waits. About a minute later the phone gives the remote back and says that an app may be waiting. Nothing is lost.
11. **Hibernate** in 1 minute, if it is offered. All lights off? Turn it on with the power button: are the windows still open, and does the PC say that it hibernated?
12. **Shut down** in 1 minute, then lock the PC. Does it shut down, or is it refused? Both are fine, but the phone and the PC have to say what happened.
13. If someone else is signed in to Windows too: Shut down is refused, and it says why.

**Sleep in between**

14. Start 10 min, put the PC to sleep by hand and wake it after 2 min. The timer goes on and still ends at the first time.
15. Start 5 min, put the PC to sleep by hand and wake it after 7 min. It must **not** act now. It says that the timer was skipped.

**Not part of it**

16. A TV's own sleep timer stays as it is. PcRemote doesn't turn the TV off.

<a id="r8-a-m86"></a>

### R8-A: what to try for M8.6, approved apps (not yet run)

Needs the new PcRemote.exe and the new phone app. No app was started in any test so far. Note pass, fail or not tried for each step.

**Prepare**

1. Before turning anything on, open Controls > Apps on the phone. It should say how to allow it.
2. In the PcRemote window keep **Require PIN** on. Open **Settings > Approved apps** and add your browser, a player, Calculator and Sound settings. Which ones does **Choose an installed app** offer? Turn on **Allow launch** for each and **Allow phone to open apps** at the top. The list appears on the phone without a new connection.

**Open and bring forward**

3. Calculator closed: tap it under Apps. The phone asks first, then it opens once and the phone says so.
4. Minimize it and tap it again. It comes back, and there is no second one.
5. Browser with one window behind another program: it comes forward. If the phone says that Windows didn't allow it, note what was in front.
6. Browser with two windows: nothing changes, and the phone says that several may be open.
7. Tap a closed player twice, quickly. Only one opens.
8. **Sound settings** opens the right page of Windows Settings.
9. A fullscreen video or game in front: note what happens when you open Calculator.

**Favorites**

10. Pin four, change their order, remove one. Close and open the phone app: they are the same.
11. Turn off **Allow launch** for a pinned one on the PC. It leaves the phone at once. Turn it on again: it is back.

**Project**

12. Add VS Code with **Open project folder** and a harmless folder. VS Code opens that folder and still asks whether you trust it. Tap again: the same window comes forward.
13. With another project open in VS Code, tap it. Note whether the first project's window stays as it was.
14. Choose another folder in the editor. **Allow launch** turns itself off until you allow it again.

**What must not happen**

15. Lock the PC. Controls offers no apps.
16. Choose a program that asks for administrator rights. It doesn't start and no Windows question appears.
17. Start an app from the phone, then quit PcRemote. The app stays open.
18. Update an approved app (a browser, for example). It still opens. If the PC says that it changed or isn't there, note which app.
19. Press **Browse** and try to add `cmd.exe` or a file from a network folder. Both are refused.

**Over Tailscale** (only after the steps for M8.3)

20. Connected over Tailscale, Controls has no Apps. Turn on **Tailscale > Approved apps** and **Allow over Tailscale** for Calculator only. Now only Calculator is there, and it opens.
21. Pinned apps that are not allowed there are hidden. Back at home they return in the same order.

<a id="r8-s-m88"></a>

### R8-S: what to try for M8.8, Codex after waking the PC (not yet run)

Nothing new to install: M8.8 added no code. Codex for Windows is now part of the ChatGPT desktop app from the Microsoft Store, and that app is the "host" the phone's ChatGPT connects to. OpenAI's [Remote connections guide](https://learn.chatgpt.com/docs/remote-connections) says the PC must be awake, online, signed in to the same account and the app running; it says nothing about reconnecting after sleep on Windows. Note pass, fail or not tried for each step.

**8a: is anything needed at all?** (do this first)

1. With the PC on and unlocked, open the ChatGPT app on the PC, then check that the phone's ChatGPT lists the PC as connected.
2. Put the PC to sleep for at least 10 minutes. Wake it the usual way and sign in. Don't touch the ChatGPT app on the PC. Within a minute or two, is the PC connected in the phone's ChatGPT again?
3. In ChatGPT on the phone, edit a throwaway text file in a local test folder. Check the file on the PC.
4. Repeat step 2, but leave the PC at the lock screen. Note whether the phone can still reach it.
5. Restart the PC and sign in. Is ChatGPT running by itself (taskbar or tray)? If not, turn it on under Windows **Settings > Apps > Startup**. If it isn't listed there: press Win+R, run `shell:AppsFolder`, right-click ChatGPT > **Create shortcut**, then run `shell:startup` and move the new desktop shortcut into that folder. Restart and check again.

If 2, 3 and 5 pass, M8.8 is done: wake the PC and switch to ChatGPT. Nothing else is needed.

**8b: only if the app is often closed when you need it**

M8.6's **Settings > Approved apps** takes a program file. The ChatGPT app is a Store package: its folder changes with every update, so an approval would turn into `missing`, and users report that Windows refuses to start the file directly ([report](https://community.openai.com/t/running-multiple-isolated-codex-desktop-profiles-on-windows-store-msix/1400772), not tried here). Don't count on a favorite for it. It needs a small addition first: a built-in **ChatGPT** target next to **Sound settings** that opens the app by its Store identity. To build it, run this in PowerShell on the PC and keep the output:

```powershell
Get-StartApps | Where-Object Name -match 'ChatGPT|Codex'
```

**8c: automatic route choice** is not built. It needs the [M8.3 network steps](#r8-n-m83) done on the real phone, and a way to tell that a network is really the home one or the VPN before a saved PIN is sent. An address alone doesn't prove that. Until then the route is chosen by hand in **Connect to PC**.

<a id="r8-m-m89"></a>

### R8-M: what to try for M8.9, the phone as in the prototype (not yet run)

Needs the new PcRemote.exe and the new phone app, at home. Note pass, fail or not tried for each step.

1. **Controls** and **Controls > Apps**: does each approved app show its own logo? Note the ones that don't. They need **Settings > Approved apps** turned on.
2. Open Brave on the PC, then **Controls > Windows**. The card should say Brave and the right display, and follow within 2 seconds when you click another program.
3. **Show desktop**, then again to bring the windows back.
4. **Move active window to** another display, with a normal, a maximized and a fullscreen (F11) window. Does it arrive whole, and does the card name the new display?
5. Leave a window on the TV and tap **Recover window from TV**.
6. Start a program as administrator (Task Manager) and try to move it. The phone should say that it didn't work, and nothing else should happen.
7. Touch the touchpad. An arrow should appear where the cursor is on its display and follow without lag. Move to another display: the arrow should come in from the other side.
8. Open **Displays** and move the finger on the strip of touchpad above it. The arrow on the map should follow, also from one display to the next.
9. Compare Settings, Sleep timer and Displays with the prototype on the phone. Note what still looks different.

<a id="r8-n-m83"></a>

### R8-N: what to try for M8.3 (not yet run)

Nothing here was tried on a real tailnet. Needs the official Tailscale app on the PC and the phone, signed in to the same account, and the M8.3 versions of both PcRemote apps. Keep **Require PIN** on the whole time. Note pass, fail or not tried for each step.

**Prepare**

1. In the Tailscale app write down both addresses: the PC's and the phone's (`100.x.y.z`), and the PC's full name (`….ts.net`). Check whether PcRemote is left out in the phone's Tailscale settings (app split tunneling). It must not be.
2. In the Tailscale admin console look at the access rules. A new account lets every device reach every other one. A narrow rule only helps once that broad one is gone: allow the phone to reach the PC on TCP 9876 and nothing more. Rules add up.
3. On the PC check the Windows Firewall rule for PcRemote. Tailscale's adapter normally counts as a **private** network, so the usual rule covers it. Tighter: allow remote address = the phone's `100.x.y.z` on that adapter. No port forwarding, no Funnel.

**At home, Tailscale off**

4. Open both apps. The phone connects exactly as before. **Local / Tailscale** is not shown, and **Remote access** says "not set up".

**Allow and pair**

5. Turn Tailscale on. Before allowing anything, enter the PC's `100.x.y.z` in **Connect to PC > Remote access**. The phone must say **Refused by the PC**, and the PC window under **Settings > Tailscale** must name the phone's address.
6. On that page enter the phone's address, tap **Approve** and turn on **Allow remote access**. Connect again. The phone asks for the PIN once, although it is saved for home. Then it shows **Connected · Tailscale**.
7. **Forget remote address** (it asks first since M9.6), then pair with the full `….ts.net` name instead. The sheet also shows the `100.x.y.z` it leads to: compare it with step 1.

**Away from home**

8. Phone on mobile data, Wi-Fi off: connect. Move the cursor, type, play and pause. Note how long connecting takes and how the touchpad feels. The Tailscale app shows whether the connection is direct or relayed.
9. Turn Tailscale off on the phone while connected. Within a few seconds the phone says **Tailscale is off**. No mouse button may stay pressed on the PC. Turn it on and go back to PcRemote: it connects by itself.
10. Name does not work: turn off **Use Tailscale DNS** on the phone and connect by name. Expected: **PC name not found**. The `100.x.y.z` address still works.
11. Wrong port, for example 9999: the phone stops after three attempts (since M9.7) and never uses the home address by itself. Go back to the right port.
12. A second device of yours that is not allowed (another phone, or a laptop opening `http://100.x.y.z:9876/health`) gets no answer or `403`.

**Limits and going back**

13. Over Tailscale: no **From PC** / **To PC** buttons, no pencil at the displays, and the display setup says that it works at home only. Turn on **Text transfer** on the PC's Tailscale page (and **Allow text transfer** in Settings): after the phone reconnects, the buttons are there.
14. While connected over Tailscale, turn off **Allow remote access**. The phone is cut off at once and then says **Refused by the PC**.
15. Back home choose **Local**. It connects without asking for the PIN. Turn Tailscale off everywhere and repeat step 4.

**What this can't promise**

- **An address is not proof of who is there.** The PC compares addresses. Who may use the address is up to Tailscale, its access rules and the firewall. The phone does not check the PC's identity either: it only notices when the name, the address or the PC's name changes.
- **`100.64.0.0/10` is not Tailscale's alone.** Mobile providers and some routers use it too. Tailscale on Linux drops such traffic from other networks; [Windows does not](https://tailscale.com/docs/reference/cgnat-interoperability). That is why the firewall rule should name the phone or the Tailscale adapter.
- **A subnet router looks like home.** If a device at home shares the home network through Tailscale, its visitors [arrive with that device's home address](https://tailscale.com/docs/features/subnet-routers), so the PC treats them as Local. Don't use a subnet router or exit node for PcRemote, or turn on Require PIN and limit it in Tailscale.
- **Require PIN off** still means: anyone on the home network has full control. It closes the Tailscale route completely.
- **Tailscale encrypts its own route only.** At home the connection stays unencrypted, and both routes use the PC's one PIN. A PIN overheard at home would also work remotely from the allowed phone's address.
- **Lost phone:** remove it in the Tailscale admin console, clear the approved address on the PC and create a new PIN.

<a id="r9"></a>

## 6. R9 window management and TCL inputs

[Research and trade-offs, in Hungarian](WINDOW_MANAGEMENT_AND_TV_RESEARCH.md) · [M9 tasks](../IMPLEMENTATION_PLAN.md#m9). Baseline `7c7e130`, 30 December 2026. Findings are open. The checks below extend R8-A, R8-M, R8-D, R8-P and R8-T.

<a id="r9-issues"></a>

### Findings to reproduce in regression tests

Five in-memory probes used the repository's existing mocks and synthetic data. They exercised Python behavior only. Android findings come from source review. No live cursor, window, program launch, monitor change, TV or power command was used. These are not reports of incidents on the owner's devices.

**Existing baseline.** On Windows with Python 3.12, `pytest -k "not test_real_" backend/tests/test_window_desk.py backend/tests/test_launcher.py backend/tests/test_sleep_timer.py` passed 174 tests with three live Windows cases deliberately deselected. The probes below are separate. No M9 implementation or release gate was tested.

**Status, 31 December 2026 (M9.1).** All six are fixed scenes in [test_window_findings.py](../backend/tests/test_window_findings.py), written before the change, and W1 and W6 also on the phone in [WindowListTest.kt](../android/app/src/test/java/com/pcremote/client/WindowListTest.kt). **W3 and W5 are repaired.** **W1, W2 and W6 are repaired in M9.2**, and of W4 the maximized move: all are plain tests now, those of the phone in [WindowActionTest.kt](../android/app/src/test/java/com/pcremote/client/WindowActionTest.kt). The display of a minimized window (the first half of W4) belongs to C2. The table describes the state before.

| ID and evidence | Reproduction or risk | Required outcome |
|---|---|---|
| **W1 · Apps destination can move another window.** Mock reproduced the focus race. | [DeskLink.place / onState](../android/app/src/main/java/com/pcremote/client/ui/windows/PcDesk.kt) compares icon key or name. [WindowService](../backend/src/pcremote/window_desk.py) resolves foreground again. With `MockWindows`, read Brave, reverse the fake front order, send the same display-only move to `mock-left`. VLC moved and the result was `ok`. Two Brave windows can also match the same icon. The current [Android test](../android/app/src/test/java/com/pcremote/client/MockupMatchTest.kt) changes the front app before the check. | B1–2. Test a switch **after** the check too. Bind the exact target or skip placement. Expire `bound` on a lost lookup so a later panel refresh cannot trigger a delayed move. Preserve intentional manual foreground moves. |
| **W2 · Late recovery can still ask for focus.** Mock reproduced. | In [`_move`](../backend/src/pcremote/window_desk.py) recover `mock-tv` to `mock-main`. Make the session predicate false inside the fake move. The subsequent `bring_forward` was called once even though the session was gone. Its fake refusal left the internal result `ok`. The server suppresses a reply to the lost session. Under §6, `ok` verifies destination only. | B1. Recheck session, deadline, identity and conflicts before each additional step. Test loss during native work and denied focus while still connected. Distinguish movement from focus. |
| **W3 · A Store frame caption can become the app name.** Mock reproduced, real caption content unknown. | Supply [FakeApi](../backend/tests/test_window_desk.py) a synthetic `ApplicationFrameHost.exe` with a document-like caption. [`_describe_window`](../backend/src/pcremote/win32_windows.py) copies the first 64 characters. They reached `WindowsStateMessage.window.name` without app permissions. The §6 title-free guarantee depends on the caption always being an app label. | A2–3. Test a private synthetic caption, no PIN, optional titles off/on and an unknown frame. Use a verified app label or a generic name. Keep titles out of legacy replies even if the new list allows them. |
| **W4 · Work-area coordinates and move verification.** Source risk, hardware untested. | [Minimized lookup](../backend/src/pcremote/win32_video.py) passes `rcNormalPosition` to [MonitorFromRect](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-monitorfromrect), which expects virtual-screen coordinates. [Maximized moves](../backend/src/pcremote/win32_windows.py) mix [workspace coordinates](https://learn.microsoft.com/en-us/windows/win32/api/winuser/ns-winuser-windowplacement) with screen rectangles and check arrival without confirming re-maximization. | B2, C2. Fake a left/top taskbar, offset work areas, negative origin and failure of the second placement. Verify monitor, show state and later restored position separately. Check media Jump for regressions in the shared monitor helper. |
| **W5 · Evicted icons can stay missing.** Mock reproduced. | Give [IconStore](../backend/src/pcremote/app_icons.py) 65 unique synthetic reader results and constant file stamps. Re-request the first path. The same key was advertised while `get` returned `None`. [PictureLink](../android/app/src/main/java/com/pcremote/client/ui/apps/AppPictures.kt) also marks a key asked before send succeeds. | A4. Rebuild an evicted image on demand or invalidate its mapping. Test failed sends, null images and bounded retries on explicit refresh. Retain fallback art and route checks. |
| **W6 · Running status can be stale.** Mock reproduced the launcher behavior. | [AppsPanel](../android/app/src/main/java/com/pcremote/client/ui/apps/AppsPanel.kt) skips the start question for a running row. In `MockDesk`, report Brave running, clear `open`, then call [AppLauncher.launch](../backend/src/pcremote/launcher.py). The mock recorded start and forward, result `opened`. This is legal for `app_launch`. The destination chooser also checks only display count, while `DeskLink.place` requires `windows`. | B2–4. A switch-only intent must never start an app. Test a just-closed window, an old PC and a remote route with Apps but no window capability. Preserve intentional one-tap favorite launches. |

<a id="r9-w"></a>

### R9-W · Both window paths, pending

1. **Baseline.** Run [R8-M](#r8-m-m89) first. Record build pair, PIN mode, PC and phone OS, font scale, monitor names, order, scale and work areas. Use two disposable windows of one approved program, one unapproved program and a third foreground window. No private titles in records.
2. **Targeting.** Move the second background window to the named TV from Apps. Move it back from Windows. Check the first window, focus, cursor lock and active topology after each. Repeat with identical labels, overlapping screens, a minimized window, maximized then minimized, a save dialog, a hung fake and a denied admin target. Verify ordinary focus, minimize, maximize, restore, cancel close and close with a save prompt. No forced close.
3. **Stale selection.** Close and reopen between listing and action. Change focus, nickname, layout, lock status, PIN, grant or connection. Try different sessions, same-process handle reuse, delayed results, mixed versions and a display trial. Require zero substitute actions. No titles on disallowed routes. Confirm the manual foreground shortcuts remain usable.
4. **Reach.** Compare both paths in portrait at 320/360/412 dp, landscape, 1.5× and 2× text. Check 48 dp targets, TalkBack order, Back, X, rotation, no IME, drag release and Keep / Revert. Record taps, scrolls and mistakes. An ordinary favorite still takes one tap. A single match needs no intermediate picker.
5. **Cost.** On the same build and runner compare a 60/120 Hz mock input trace alone and with repeated list opens, slow icon reads and one blocked worker. Record sample count, p50/p95 input dispatch delay, longest gap, list time to first text, bytes, queue peak and scan count. Check one scan per refresh, no scans in the background, partial indication on overflow and no delayed release or dropped movement. Investigate regressions before enabling periodic list refresh.

<a id="r9-w-a"></a>

**The window list (M9.1), hands-on, open.** Needs the new exe and the new APK. In the PcRemote window **Require PIN** is on. Open two windows of one approved program, one of a program that isn't approved, a Store app (Calculator) and one minimized window. Don't write down private titles.

1. With **Permissions → List individual windows** off, open **Controls → Windows** on the phone. It is the page from before, with no **By display**.
2. Leave the page open and turn the switch on. **Active** and **By display** appear within a second. Compare **By display** with the PC: every window once, under the right display, the two of one program as Window 1 and Window 2, and **In front** at the right one. Calculator is called Calculator, not “Windows app”.
3. No titles yet. Turn **Show short window titles** on: they appear without another tap. Turn it off: they are gone.
4. Move a window to another display, minimize one and close one. Tap **Refresh** after each. The others keep their place and number. The minimized one says **Last display** and the right display.
5. Switch the TV off and on, or use a display profile. The groups follow by themselves. Note windows that Windows moves later than that.
6. Lock the PC with the list open. The list is gone, and there is a new one after signing in. Do the same with the app in the background for a minute.
7. If you can, let a program hang (“Not responding”). It is there once, and the list doesn't wait for it.
8. Move the cursor in circles with one hand and tap **Refresh** again and again with the other. The cursor must not stutter. Note how long the list takes with your usual windows open.
9. Turn on **Two phones** and look at the list on one phone while the other one moves the cursor. Both work.
10. Over Tailscale, and with an old APK or exe on one side, the Windows page is as before.

<a id="r9-w-b"></a>

**Acting on one window (M9.2), hands-on, open.** Needs the new exe and the new APK. **Require PIN** and **List individual windows** are on. Use windows that you can lose nothing in. Open two Brave windows and one other program.

1. With **Manage individual windows** off, a row in **By display** can't be tapped. Turn the switch on: the rows get an arrow.
2. Tap Brave Window 2. **Bring to front** brings exactly that one forward. Move it to the TV: only it moves, and the window in front stays in front. Do the same in the other direction and with a maximized window. It must be maximized on the other display, and come back to a sensible size with Restore.
3. Displays with different scaling, one left of the main one, and a taskbar at another edge: note windows that end up in a wrong place or size.
4. Open the details and wait 30 s, or close the window on the PC, and then tap. Nothing else may move. The phone says so and lets you choose again.
5. Bring a program forward that runs as administrator. Note what the phone says and what happened.
6. A minimized and a fullscreen window offer only **Bring to front**.
7. **Apps**: tap the row of a running app. It comes forward. With two windows the picker opens. The button with the number does the same without switching. Close the app on the PC and tap its row at once: it must not start again.
8. A favorite still opens or starts with one tap.
9. Choose a destination display in Apps, start an app and tap another window on the PC while it loads. Only the app's window may move.
10. Move a window while a display change waits for **Keep**, and while a video becomes fullscreen: “busy”, and nothing moves.
11. With **Two phones** on, only the phone in control can do it. Over Tailscale and with an old APK or exe on one side everything is as before.

<a id="r9-w-c"></a>

**Size and close (M9.3, C4), hands-on, open.** Same setup as above, new exe and APK.

1. Minimize, maximize and restore a window from its details. The phone's state must match the PC.
2. Minimize a window, then **Restore and move to** the other display.
3. **Close window** asks first. With unsaved text the save prompt stays on the PC and nothing is lost.
4. A program that hides to the tray, one that runs as administrator and a fullscreen video: note what the phone says.

<a id="r9-t"></a>

### R9-T · TCL 55C6K, pending

Use the R8-T device details plus physical PC port, TV input label, HDMI chain, Google TV mode, network standby, Quick Start, CEC and eARC. Keep the factory remote available. No changes to existing pairings or network settings are required. Use only a control already available for each test. A missing command on a controller leaves that TV capability untested.

| Trial | Observe and record |
|---|---|
| PC HDMI → Home, Home → PC HDMI, other source → PC HDMI, same port → same port | Compare factory remote and each available paired controller. Try three times per direction with a live PC image. Record source banner, picture, audio, elapsed time, CEC bounce and whether the action selected, opened a menu, cycled, failed or was unavailable. Check again after TV restart. |
| Input selection with no signal | With PC off, distinguish a selected port showing no signal from failure to select it. Check hidden/automatic inputs. Record Home separately. If an existing HA HomeKit Device exposes sources, compare reported and observed input. Do not assume HDMI 1. |
| Windows side effects | Compare active and available displays, nicknames, placement and audio endpoint before and after each switch. Reuse R8-D for standby and hot-plug. Do not apply a profile to make a source test pass. |
| Power independent of PC | Test discrete standby when on and already asleep. Record any accidental wake as a failure. Check wake after 1 min, 30 min, overnight and full shutdown separately. Distinguish an unreachable controller from a verified power state. Recheck after firmware or Remote Service changes. |
| Timer decision | Verify the two local timers separately with the phone closed, including cancel and replacement. Model the combined path with fakes only. Include a lost TV reply, a toggle-only provider, expiry during sleep, deadline overrun, TV success then PC veto and restart after dispatch. No retry or compensating wake. |

For every trial record date, build, controller, starting state, requested action, actual outcome, time and repeat count. Mark each capability **verified**, **manual only**, **failed** or **untested**. A key sent, a mock success and the prototype's status are not device evidence.

<a id="r9-c"></a>

### R9-C · Saved PCs, retries and two phones

**31 December 2026 · [M9.6–M9.8](../IMPLEMENTATION_PLAN.md#m96) · [Proposed interaction](WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#connections).** The owner reported repeated connection attempts with one unavailable PC and confusing control changes during a two-phone trial on 30 December. The builds, PIN mode, traffic and exact order of that trial are unknown. The source establishes replacement on successful login. It does not establish simultaneous injection from two phones or the cause of every switch.

| Finding | Current evidence | Regression or device check |
|---|---|---|
| **N2 · Missing local Forget PC** · fixed in M9.6, [device check](#r9-c-g) open | Before M9.6: [SettingsStore](../android/app/src/main/java/com/pcremote/client/data/SettingsStore.kt) stores one local endpoint and one remote endpoint. Only the latter has a forget operation. Legacy Drag Lock defaults depend on the presence of the saved host. [RemoteViewModel](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt) saves endpoint details asynchronously on login. | G. Forget while offline, dialing and connected. Race a pending save against deletion. Restart with one or both routes, including identical hostnames. Check no forgotten PIN or target is restored, no fallback dial, no changed gestures and no deletion of unrelated favorites. |
| **N3 · Retry delay is capped, attempts are not** · fixed in M9.7, [device check](#r9-c-h) open | Before M9.7: [OkHttpWebSocketTransport](../android/app/src/main/java/com/pcremote/client/data/transport/OkHttpWebSocketTransport.kt) keeps scheduling after reaching 5 s waits. Network callbacks can reset the counter. [ConnectionSheet](../android/app/src/main/java/com/pcremote/client/ui/connection/ConnectionSheet.kt) shows Disconnect only when connected. The no-PIN Cancel is specific to that prompt. Moved-PC lookup currently starts on retry 4. | H. Count actual connection attempts to an offline test target. Confirm three, then zero more across at least 30 s, Wi-Fi callbacks and resume. Cancel during each attempt and wait. Verify one optional LAN scan, no automatic address change, no stale result and immediate manual retry. Check sleep and shutdown notices too. |
| **N4 · Connecting can interrupt another person's drag** · fixed in M9.8 when **Two phones** is on, [device check](#r9-c-i) open | [Server promotion and cleanup](../backend/src/pcremote/server.py) replace the active connection even if it is dragging. [test_clean_session_takeover](../backend/tests/test_server.py) checks exactly this. Android stops on `4002`. This is intended in the single-session contract, which still applies while the switch is off. | I. Keep that test for single mode. Add a separate two-client suite for shared mode. Check that the second login and an observer's disconnect cannot end the owner's drag or trigger cleanup of the wrong connection. |

<a id="r9-c-g"></a>

**Forget PC (M9.6), hands-on, open.** Needs the new APK. The PC program does not change. The PIN of the PC is needed again afterwards.

1. Connect at home, open **Connect to PC**. **Forget PC** is in the card. Tap it, then **Cancel**, then again and Back: nothing changes and the connection stays.
2. **Forget PC > Forget** while connected. The phone disconnects and stays so for at least 30 seconds, also after the screen was off. The PC keeps running, a running sleep timer too.
3. The PC shows up in **Nearby PCs**. Choose it: the phone asks for the PIN, the wrong one is refused, the right one connects.
4. Close PcRemote on the PC. While the phone is trying to reconnect, forget the PC. The attempts stop. Close and open the phone app: it doesn't dial. Start PcRemote again and pair.
5. With Tailscale also saved: forget only **Local**. The Tailscale address and PIN stay, nothing connects by itself, **Reconnect** works over Tailscale. Then the other way around.
6. With Tailscale in use, open **Remote access > Forget remote address**. The same question comes up. The home address connects as before, without asking for the PIN.
7. Before and after: Drag Lock, the gestures and the pinned keys are the same. Favorite apps stay while one address of that PC is saved. When the question says that they go, they are gone.

<a id="r9-c-h"></a>

**Three attempts and Cancel (M9.7), hands-on, open.** Needs the new APK. The PC program does not change.

1. Turn the PC off and open the phone app. The pad counts **Attempt 1, 2, 3 of 3** with **Cancel**, then says **PC unavailable**. Note how long that took. Wait 30 seconds, turn Wi-Fi off and on, lock and unlock the phone: it stays so and dials nothing.
2. **Retry**, then **Cancel** during an attempt and, in a second try, during a wait. It stops at once. **Reconnect** works later without the PIN.
3. Open **Connect to PC** while it tries and close it with X: the attempts go on.
4. Turn the PC on, sign in, tap **Retry**: connected without the PIN. Quit PcRemote on the PC and start it again within a few seconds: the phone comes back by itself.
5. Walk out of Wi-Fi range for a moment, or restart the router. Note whether three attempts are enough. If not, note how long the gap was.
6. **Power > Sleep** and **Shut down** from the phone: **The PC is asleep** / **off** stays after the attempts and after Cancel. **Restart**: sign in to Windows, then **Reconnect**.
7. Give the PC another address in the router, or change its port. After three attempts the pad offers **Connect to new address**. It asks for the PIN. The old address is still saved.
8. The same over Tailscale: with the PC off three attempts, with Tailscale off its own message. Turning Tailscale on goes on by itself.

<a id="r9-c-i"></a>

**Two phones taking turns (M9.8), hands-on, open.** Needs the new exe and the new APK on both phones. In the PcRemote window **Require PIN** and **Two phones** are on. Use an empty document. Note both phones, the time until the other one may act, and every handoff that surprised you.

1. Connect A, then B, on home Wi-Fi. Both stay connected, the PC window says **2 phones connected**. Move the cursor with A: B says **The other phone is in control** and its PC buttons are dimmed. Lift the finger: after about 1.5 seconds B's notice goes away and B can move without connecting again. The same with the roles swapped.
2. Hold a drag with A for more than five seconds, also with Drag Lock. B stays blocked the whole time. Tap, type and scroll on B: nothing happens, also not later.
3. Keep a finger on B's pad while A is in control, and leave it there until the notice is gone. The cursor doesn't move until the finger comes down again. Then touch both pads at the same moment: only one wins.
4. While A is in control, open Controls, Media, the keyboard and **Connect to PC** on B, write a draft, close them again. All of that works. After the notice is gone, **Send** types the draft once.
5. Lock A's screen during a drag, then turn on A's airplane mode during another one. The button is released, B can go on. Note how long it took. Unlock A: it connects again by itself, without the PIN.
6. **Disconnect** on the waiting phone: the other one notices nothing. Rotate the waiting phone, switch to another app and back: the notice is still right.
7. Give the two phones different sensitivities, and lock the cursor to a display on A. B's speed is its own and B is not locked in. When A acts again, its lock is back.
8. Try a display change on A: only A or the PC can keep it. Start the sleep timer on A: B sees it, and it goes on when A leaves. Lock the PC: both say so.
9. A third phone, or one with the old app: it is turned away with a clear message and doesn't try again. Turn **Two phones** off: one phone stays, and the next one that connects takes over as before. **New PIN** ends both.
10. Use it for an evening. Is 1.5 seconds too long to wait, or so short that the other phone takes over by accident? Is the pointer as quick as with one phone?

**Tested without devices, 31 December 2026.** Two and three real loopback clients against mock input, both apps against `--dry-run`, fake power, clipboard, displays and timer. The other phone may act 1.50 s after the last action and 4 ms after the one in control disconnects, both on one machine. No real phone, Wi-Fi or Windows input was involved.
