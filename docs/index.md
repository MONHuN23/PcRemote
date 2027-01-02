# Documentation Index (`docs/index.md`)

> Master navigation guide for **Claude** (Phase 2 backend) and **Gemini** (Phase 1 architecture & Phase 3 Android frontend).
> Check the current implementation and CONTEXT.md §6 when older design notes differ. The roadmap separates shipped work, open physical checks and research candidates.

---

## 1. Root Documents (Start Here)

| File | Purpose | Primary Reader |
| :--- | :--- | :--- |
| [CLAUDE.md](../CLAUDE.md) | Concise Claude Code rules, scope, forbidden packages, and commands | Claude (Backend) |
| [AGENTS.md](../AGENTS.md) | Shared multi-agent rules, tech choices, coding conventions, anti-complexity constraints | Both |
| [CONTEXT.md](../CONTEXT.md) | Technical rationale, competitor findings, architecture diagram, and **authoritative wire contract (§6)** | Both |
| [IMPLEMENTATION_PLAN.md](../IMPLEMENTATION_PLAN.md) | Current roadmap, completed improvements and release checks | Both |
| [Performance and reliability audit](performance.md) | Before and after measurements, regression tests, reproduction steps and pending device checks | Both |
| [Established feature refinement](feature-refinement.md) | Pointer timing, rejected gain changes, Jump routing, mixed-DPI windows and validation | Both |
| [Post-audit feature validation](post-audit-validation.md) | Browser, installed apps, reconnect, power, Android updater, regression evidence and handoff | Both |
| [Post-UX validation](post-ux-validation.md) · [Progress](post-ux-progress.md) | Favorites, display map and brightness, Browser shortcuts, Brave fullscreen, swipe dismissal and the isolated preview upgrade | Both |
| [PcRemote v1.5.3 release notes](releases/v1.5.3.md) | Production-mode lock fix for `PcRemote.exe`, env-leak fix, and CI release guards | Both |
| [PcRemote v1.5.2 release notes](releases/v1.5.2.md) | Production changes, upgrade instructions and known limits | Both |
| [UX refinement & feature consolidation audit](ux-refinement-audit.md) · [Interactive mockup](mockups/pcremote-ux-refinement-interactive.html) | End-user UX/UI & consolidation audit (Android + Windows companion), annotated screenshots, Current/Proposed interactive prototype, and approval checklist | Both |
| [M9 interactive prototype](mockups/pcremote-m9-interactive.html) · [Hungarian task prompts](m9-prompts.md) | [UI workflow](../IMPLEMENTATION_PLAN.md#m9) and one prompt per bundle. Open the HTML in a browser to exercise the prototype. | Both |
| [R8 · Convenience and UX](../research/CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md) | Windows favorites, displays, sleep timer, optional TV actions and navigation alternatives (Hungarian) | Both |
| [R8 · Remote access](../research/REMOTE_ACCESS_RESEARCH.md) | Tailscale, local and remote wake, sign-in limits and development sessions (Hungarian) | Both |
| [R8 · Open issues and validation](../research/OPEN_QUESTIONS.md#r8) | Source findings and device checks for the [M8 candidates](../IMPLEMENTATION_PLAN.md#m8) | Both |
| [R9 · Window management and TCL inputs](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md) | [Shared window actions](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#windows), [HDMI and Home](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#tv), power and timer feasibility (Hungarian). [M9 tasks](../IMPLEMENTATION_PLAN.md#m9) and [open findings and checks](../research/OPEN_QUESTIONS.md#r9) | Both |
| [R9 · Connection controls](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#connections) | Forget PC (built in M9.6), three attempts with Cancel (M9.7) and [two phones taking turns](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#turns) (Hungarian). [M9.6–M9.8](../IMPLEMENTATION_PLAN.md#m96) and [R9-C checks](../research/OPEN_QUESTIONS.md#r9-c) | Both |

---

## 2. Backend Docs (`docs/backend/` — Owned by Claude)

| File | Planned Code Modules | What It Documents |
| :--- | :--- | :--- |
| [backend/overview.md](backend/overview.md) | `backend/pyproject.toml`, `__main__.py` | Architecture, module dependency graph, CLI flags, runtime dependencies, startup/shutdown flow |
| [backend/protocol.md](backend/protocol.md) | `config.py`, `protocol.py` | Config file (`config.json`, **no database**), PIN generation, message dataclasses, validation rules, error codes |
| [backend/input.md](backend/input.md) | `input_backend.py`, `win32_input.py`, `win32_keys.py`, `ballistics.py` | `InputBackend` protocol, `LoggingMockInputController`, Win32 `SendInput` structs, DPI & `absolute_delta`, Unicode/surrogates, atomic shortcuts, 3-zone velocity curve |
| [backend/networking.md](backend/networking.md) | `server.py`, `auth_throttle.py`, `net_policy.py`, `discovery.py`, optional `tray.py` | WebSocket server (`TCP_NODELAY`, `/health`, `Origin` reject, PIN auth, takeover `4002`, `release_all()`), UDP `9877` discovery, optional `--tray` |
| [backend/two-phones.md](backend/two-phones.md) | `turns.py`, `sessions.py`, `gui_phones.py` | M9.8 two phones connected, one in control at a time: who may stay, when a turn ends, late frames (`share_id`, `turns`, `control`, `turn_ack`, `4003`) |
| [backend/desktop.md](backend/desktop.md) | `gui.py`, `gui_window.py`, `gui_page.py`, `gui_remote.py`, `gui_timer.py`, `gui_apps.py`, `gui_permissions.py`, `gui_profiles.py`, `gui_profile_view.py`, `desktop.py`, `single_instance.py`, `autostart.py`, `app_icon.py`, `tray.py` | Desktop window (status, IP, PIN, settings switches), hide-to-tray, single instance, Start with Windows |
| [backend/focus.md](backend/focus.md) | `focus_rules.py`, `focus.py`, `win32_focus.py` | Text-field focus detection (UI Automation + caret) and the M5.1 smart rules (click inside the field / address-bar shortcut = `"open"`, script focus = `"hint"`; Off / Manual / Smart modes) behind the `focus` message |
| [backend/media.md](backend/media.md) | `media.py`, `win32_media.py`, `browser_tabs.py`, `win32_tab_list.py`, `fullscreen_button.py`, `fullscreen_flow.py`, `win32_page.py` | Browser/app video control (play/pause, ±15 s, next/previous) through Windows media sessions (`media_session` / `media_state`); Jump to a browser tab with sound (`media_tabs`) |
| [backend/display.md](backend/display.md) | `display_backend.py`, `win32_display.py`, `display_switch.py`, `display_trial.py`, `win32_display_switch.py` | M5.3 / M8.2 guarded display switching; M5.2 multi-monitor: display list by name (CCD + `GetMonitorInfoW`), cursor jump to a display, cursor lock (software clamp) behind `get_displays` / `focus_display` / `displays` |
| [backend/power.md](backend/power.md) | `power.py`, `win32_power.py` | M7.12 lock, sleep, restart and shut down, and whether the PC is locked (`power` / `power_result` / `lock_state`) |
| [backend/sleep-timer.md](backend/sleep-timer.md) | `sleep_timer.py`, `sleep_clock.py`, `timer_text.py`, `gui_timer.py` | M8.5 the PC's sleep timer: sleep, shut down or hibernate later (`timer_get` / `timer_set` / `timer_cancel` / `timer_state`) |
| [backend/display-profiles.md](backend/display-profiles.md) | `display_profiles.py`, `display_geometry.py`, `display_setup.py`, `win32_display_targets.py` | M8.7 display profiles and displays that are off: Desktop, Cinema, All displays, Enable (`display_setup_get` / `display_profile_save` / `display_profile_delete` / `display_setup`) |
| [backend/apps.md](backend/apps.md) | `apps.py`, `launcher.py`, `win32_launcher.py`, `win32_files.py`, `app_service.py`, `gui_apps.py` | M8.6 approved apps: the owner's list, permissions, and opening one from the phone (`apps_get` / `app_launch` / `apps_state` / `app_result`) |
| [backend/windows-and-icons.md](backend/windows-and-icons.md) | `window_desk.py`, `win32_windows.py`, `app_icons.py`, `win32_icons.py`, `cursor_watch.py` | M8.9 the front window and moving it, app icons, and where the cursor is (`windows_get` / `window_move` / `icon_get` / `cursor_watch`) |
| [backend/window-list.md](backend/window-list.md) | `window_list.py`, `win32_window_scan.py`, `app_match.py`, `gui_permissions.py` | M9.1 the read-only list of open windows: who may see it, titles, references, limits, measurements (`window_list_get` / `window_list`) |
| [backend/window-actions.md](backend/window-actions.md) | `window_actions.py`, `win32_window_scan.py` (`look`) | M9.2 bring one listed window forward or move it: who may, one use per reference, the lock, checks before each step (`window_action` / `window_result`) |
| [backend/testing.md](backend/testing.md) | `backend/tests/test_*.py` | Mock-first test strategy, required test files and coverage checklist per milestone |
| [backend/release.md](backend/release.md) | `.github/workflows/backend.yml`, `backend/packaging/pcremote_exe.py`, `backend/packaging/make_icon.py`, `backend/packaging/make_version_info.py` | CI tests, PyInstaller `PcRemote.exe` build with PE version metadata, Authenticode signing options, and how to cut a GitHub Release (`v*` tag) |

---

## 3. Frontend Docs (`docs/frontend/` — Owned by Gemini)

| File | Planned Code Modules | What It Documents |
| :--- | :--- | :--- |
| [frontend/overview.md](frontend/overview.md) | `android/build.gradle.kts`, `MainActivity.kt` | Android architecture, unidirectional data flow, manual DI, dependencies, DataStore note (**no database**) |
| [frontend/networking.md](frontend/networking.md) | `Messages.kt`, `SettingsStore.kt`, `UdpDiscoveryClient.kt`, `transport/*.kt` | Wire serialization, `RemoteTransport` seam, OkHttp WebSocket reconnect/close-code handling, `LoopbackMockTransport`, UDP broadcast client |
| [frontend/touchpad.md](frontend/touchpad.md) | `GestureProcessor.kt`, `TouchpadScreen.kt`, `QuickControlsDock.kt` | `px -> mm` normalization, `historical` sampling, gesture state machine, drag cleanup, `systemGestureExclusion`, quick controls auto-repeat |
| [frontend/keyboard-and-ui.md](frontend/keyboard-and-ui.md) | `KeyboardSheet.kt`, `ConnectionSheet.kt`, `RemoteViewModel.kt`, `Theme.kt` | Compose (Smart) vs Live typing modes, Enter-after-send switch, hold-repeat keys, shortcut strip, discovery/PIN sheet, status badges, minimal settings, dark TV-room theme |
| [frontend/testing.md](frontend/testing.md) | `android/app/src/test/...` | JVM unit tests, Compose UI tests via `LoopbackMockTransport`, and link to Phase 4 TV validation |
| [frontend/release-signing.md](frontend/release-signing.md) | `android/app/build.gradle.kts`, `android/keystore.properties.example`, `.github/workflows/android.yml` | Persistent Android release signing keystore, one-time migration from debug APKs, GitHub Actions secrets, local/CI parity, backup and recovery |
| [frontend/in-app-updates.md](frontend/in-app-updates.md) | `data/update/*.kt`, `ui/update/AppUpdater.kt`, `ui/connection/UpdateSettings.kt`, `res/xml/update_file_paths.xml` | Lightweight GitHub Releases in-app updater: ETag caching, SHA-256 + package/version/certificate verification, scoped `FileProvider`, native Android installer flow |

---

## 4. Why Is There No `database/` Folder or `database.md`?

PcRemote is intentionally a **stateless, single-user home utility with no database** (no SQLite, Room, PostgreSQL, or SQLAlchemy).
* **Backend state:** One small JSON file (`config.json` — port, optional 4-digit PIN, mouse mode, ballistics tuning). Documented in [backend/protocol.md](backend/protocol.md).
* **Android state:** Key-value preferences (`DataStore` or `SharedPreferences` — last host IP/port, cached PIN, sensitivity, scroll speed, natural scroll, haptics). Documented in [frontend/networking.md](frontend/networking.md).

---

## 5. Quick Lookup: "I Need To..."

| Task | Read This First |
| :--- | :--- |
| Check exact JSON fields, signs, or close codes | [CONTEXT.md](../CONTEXT.md) §6 |
| Implement or change backend config / PIN / JSON parsing | [backend/protocol.md](backend/protocol.md) |
| Implement Win32 `SendInput`, scroll, Unicode, or shortcuts | [backend/input.md](backend/input.md) |
| Tune the 3-zone adaptive pointer curve | [backend/input.md](backend/input.md) |
| Implement WebSocket lifecycle, auth, takeover, or UDP discovery | [backend/networking.md](backend/networking.md) |
| Change who may be connected or in control, or add a message a phone can send | [backend/two-phones.md](backend/two-phones.md) |
| List open windows, or act on one of them | [backend/window-list.md](backend/window-list.md), [backend/window-actions.md](backend/window-actions.md) |
| Change who may connect over Tailscale, or what they may do there | [backend/networking.md](backend/networking.md#remote-route-m83), [frontend/networking.md](frontend/networking.md#remote-route-m83) |
| Build `PcRemote.exe` or publish a release | [backend/release.md](backend/release.md) |
| Set up Android release signing, secrets, or keystore backup | [frontend/release-signing.md](frontend/release-signing.md) |
| Understand or test Android in-app updates | [frontend/in-app-updates.md](frontend/in-app-updates.md) |
| Build Android WebSocket client or mock transport | [frontend/networking.md](frontend/networking.md) |
| Build touchpad gestures (`px -> mm`, tap, scroll, drag) | [frontend/touchpad.md](frontend/touchpad.md) |
| Build Android IME keyboard overlay & shortcuts | [frontend/keyboard-and-ui.md](frontend/keyboard-and-ui.md) |
| Check which milestone comes next | [IMPLEMENTATION_PLAN.md](../IMPLEMENTATION_PLAN.md) |
