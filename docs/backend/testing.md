# Backend Testing Strategy (`docs/backend/testing.md`)

> **Framework:** `pytest` + `pytest-asyncio` | **Location:** `backend/tests/`
> **Golden Rule:** Automated tests must **never** move the real Windows cursor or inject live OS keystrokes. Always use `LoggingMockInputController` or mocked `ctypes`.

---

## 1. Planned Test Files

| Test File | Milestone | Required Coverage |
| :--- | :--- | :--- |
| `test_protocol.py` | `M2.1` | Round-trip parsing/serialization for every `CONTEXT.md` §6 example; invalid JSON; `UNKNOWN_TYPE`; `INVALID_PAYLOAD` (bad button/modifier/key, `NaN`/`Inf`, oversized text); `move.dt` clamping; `config.json` auto-creation & PIN loading |
| `test_win32_mapping.py` | `M2.2`, `M2.4`, `M2.5` | `ctypes.sizeof(INPUT) == 40` on x64; mocked `SendInput`/`GetCursorPos`/`GetSystemMetrics`; `absolute_delta` normalization (incl. negative secondary monitor coords `v_left=-1920`); left/right/middle click & double-click; drag tracking + `release_all()` idempotency; UTF-16LE Unicode & emoji surrogate pairs; atomic shortcut press/reverse-release order + `KEYEVENTF_EXTENDEDKEY`; scroll sign convention & unsigned `DWORD` packing + fractional accumulation; all 6 media `VK_*` codes |
| `test_ballistics.py` | `M2.3` | Sub-pixel creep (`20 x 0.05 mm @ 10 ms`); continuity & monotonicity at `12 mm/s` and `140 mm/s`; flat cap above `140 mm/s`; direction-reversal EMA & remainder reset; `dt >= 80 ms` reset; linear `dpi_scale` & `sensitivity` scaling |
| `test_server.py` | `M2.6` ✅ | Real `websockets` client against `PcRemoteServer(input_backend=LoggingMockInputController())`; `GET /health`; `Origin` header `403` reject; `TCP_NODELAY == 1`; valid PIN, `--no-pin`, wrong PIN `4001`, unauthenticated `move` reject; Clean Session Takeover (`4002` + mid-drag `release_all()`); abrupt disconnect cleanup; full message dispatch |
| `test_focus.py`, `test_focus_rules.py`, `test_win32_focus.py` | auto keyboard | `is_text_input` table (Edit/Document/ComboBox/read-only/caret); M5.1 `popup_intent` table (click inside/outside the rectangle, slop edge, ChatGPT-style script focus, shortcut -> address bar, native vs browser `Edit`, manual mode), shortcuts, `effective_popup_mode`; `FocusWatcher` scheduling, re-assert on click/shortcut, hint -> open upgrade, no flicker on a single `false`, reset per session, `detailed` only for smart clicks; `Win32FocusProbe` against an in-process fake UI Automation vtable (slots, `VARIANT`, BSTR, SAFEARRAY rectangle, `Release`). `test_server.py` covers `focus` delivery end to end, `config.keyboard_popup_mode`, the PC setting as ceiling, and zero probe calls in `disabled` mode (counting fake probe) |
| `test_media.py` | media control | `media_session` parsing/limits, `media_state` JSON, app names, target choice, position extrapolation, seek clamping, `DemoMediaProvider`, `MediaController` (timeouts, query coalescing, provider restart/retry), server round trip, slow app never blocks input, `WinRtMediaProvider` against fake `winrt` modules |
| `test_media_robustness.py` | media control | merged seek taps, slow apps and timeouts, volume slider bursts, hung windows, focus fallbacks for fullscreen, window scan counts, Edge captions with a tab count, tab searches cut short |
| `test_browser_tabs.py` | Jump list (M7.9) | tab names in English, Hungarian and German, finding a listed tab again, the tab behind a media session |
| `test_win32_tab_list.py` | Jump list (M7.9) | the tab search against in-process fake UI Automation vtables: vertical tabs, limits, several windows, minimized and fullscreen windows, runtime ids, page focus, no leaked COM references |
| `test_jump_tabs.py` | Jump list (M7.9) | `list_tabs` / `jump_tab` over a real WebSocket: payload limits, order of the steps, failures, takeover while a jump runs, fullscreen, demo tabs |
| `test_fullscreen_button.py` | fullscreen (M7.10) | button names and classes, lookalikes that must not be pressed, two players, the player's area and frame |
| `test_win32_page.py` | fullscreen (M7.10) | the page search against fake UI Automation vtables: stays in the page, Invoke / Toggle / default action, empty page, no leaked COM references |
| `test_fullscreen_flow.py` | fullscreen (M7.10) | the steps over a real WebSocket: each one wins once, ad window, text field, time limit, late worker, takeover, pointer put back |
| `test_local_robustness.py` | config, input, display, autostart, exe | settings file location and encoding, refused key releases, brightness reads and overlapping calls, Task Manager's autostart switch, System32-only DLLs, exit with a blocked worker |
| `test_display.py` | multi-monitor (M5.2) | `get_displays` / `focus_display` parsing, `displays` JSON, geometry helpers, mock + fake-Win32 jump on a mixed-DPI 3-display desk, lock clamp (both mouse modes), `release_all()` unlock, server round trips (jump, lock, flick, disconnect/takeover/disappeared display unlock, no/failing provider), CCD/`MONITORINFOEXW` `sizeof` + offsets, `build_displays` join/fallbacks |
| `test_display_switch.py` | display switching (M5.3) | parsing, `check_change`, `plan_config` and the CCD flags against a fake `user32`, Keep / Revert / timeout, disconnect, takeover and stop over a real WebSocket |
| `test_display_outcomes.py` | display switching (M8.2) | what the phone is told against what the fake displays show: refused restore or save, late Keep, hot-plug, slow listing, late Windows call, unchanged Extend, lasting notes; never two Windows calls at once, pointer keeps moving meanwhile |
| `test_display_targets.py` | inactive displays (M8.7) | the list and the whole change against `fake_ccd.py`, a strict copy of Windows' display rules: duplicate paths, two adapters, clones, virtual modes, identical names, small buffers, hot-plug, no free output, stale ids, refused layouts, failed undo |
| `test_display_profiles.py` | display profiles (M8.7) | saving, reading damaged entries, finding the monitors again after a restart, on another port or as twins, missing TV, gaps, negative positions, All displays |
| `test_display_setup.py` | display profiles (M8.7) | the whole way over a real WebSocket: list, save, edit, delete, stale requests, enable, trial, new default, takeover, a slow PC, the PC window's own trial |
| `test_win32_display_live.py` | Windows only | real CCD + monitor listing (read-only; runs on the Windows CI job) |
| `test_win32_media_live.py` | media control | Windows only (CI): real WinRT session list (read-only); with `PCREMOTE_LIVE_BROWSER=1` starts Edge/Chrome on a page playing a tone and pauses/seeks it through Windows, opens two tabs and switches to the hidden one, and lists four tabs with sound in two windows and jumps to the hidden ones (best-effort CI step) |
| `test_win32_focus_live.py` | auto keyboard | Windows only (CI `build-windows` job): real `CUIAutomation` against an own-process `EDIT` control; read-only, never moves the cursor |
| `test_desktop.py`, `test_gui_window.py` | desktop app | `ServerThread` (health, connected client, port in use, restart), settings saving without CLI overrides, `main()` window/console routing, single-instance hand-off, Run-key fake (+ real registry on Windows CI), IPs, icon; the window itself only with customtkinter + a display (`xvfb-run` in CI) |
| `test_remote_route.py` | remote route (M8.3) | the address table (mapped IPv4, CGNAT outside the allowlist, tailnet IPv6, tunnels, wrong PC address), `/health` and `/ws` alike, `Origin`, PIN off, wrong-PIN limits, permission withdrawn before, during and after login, refused actions and message types, config validation. Addresses are faked; no network change |
| `test_power.py` | power (M7.12) | wire format, each action and its failures over a real WebSocket, one at a time, lock state changes, the Win32 calls against fake DLLs (never the real PC) |
| `test_sleep_timer.py` | sleep timer (M8.5) | fake clock: sleep before and across the end, late, clock changes; failed saves, crash on either side of the action, competing edits, duplicate and stale requests, permission withdrawn, takeover, PIN off, display trial, Power conflict, wire limits over a real WebSocket. `test_gui_window.py`, `test_tray_ui.py` and `test_desktop.py` cover the PC side |
| `test_apps.py` | approved apps (M8.6) | what can be approved: interpreters, network paths, links, non-ASCII and spaces, fixed start options, replaced programs, new IDs after a change, damaged config entries; the owner's actions; on Windows CI the file questions against real Windows files (read-only) |
| `test_launcher.py` | approved apps (M8.6) | one window, none, several, unclear, minimized, denied focus, store apps, another program with the same name; time limit, repeated and stale requests, permission or session lost midway, locked, administrator rights; home and remote route over a real WebSocket; no path in replies or logs. Never starts an app |
| `test_window_desk.py` | front window, icons, cursor (M8.9) | the new messages over a real WebSocket, refusal over the remote route, moving with a fake `user32` (maximized, fullscreen, hung), PNG and mask conversion, one read per file, cursor changes only |
| `test_window_findings.py` | windows (M9.1) | W1 to W6 of [R9](../../research/OPEN_QUESTIONS.md#r9-issues) as fixed scenes, written before the change. All pass since M9.2; the display of a minimized window (W4) is left for M9.3 |
| `test_window_list.py` | window list (M9.1) | over a real WebSocket: both switches, no PIN, wrong route, locked before, during and after; 0, 1, 64, 65 and 80 windows, the byte limit with long Unicode titles; filters, equal windows, stable numbers, expired and foreign references; mirrored and unknown displays; one pass at a time, a stuck one, a slow reader, two phones; no title in logs. The pass itself against fake DLLs |
| `test_window_actions.py` | windows (M9.2) | over a real WebSocket: focus and move, each result, rights and turn, one use per `ref`, repeated and changed requests, reused handles, everything that can change between two steps, the lock against launches, display trials and fullscreen |
| `test_window_list_load.py` | window list (M9.1) | 120 Hz mock input alone, beside constant lists and icons, and beside a stuck pass; `-s` prints the [measurements](window-list.md#measured) |
| `test_turns.py` | two phones (M9.8) | fake clock: first action, idle limit, spam, late and unacknowledged frames, A → B → A, held button, one timer for 120 Hz input; what is an action; who may stay |
| `test_two_phones.py` | two phones (M9.8) | two and three clients over a real WebSocket: old apps, no PIN, wrong PIN, remote route, coming back, both at once, drag beyond the limit, loss during a drag, own sensitivity and cursor lock, private answers, display trial, timer, lock, new PIN, the switch, stop |
| `test_auth_throttle.py` | pairing | PIN attempt limits, local-network check |
| `test_discovery.py` | `M2.7` | UDP `discover` probe -> unicast `announce` reply (`< 50 ms`); resilience to non-UTF8, malformed JSON, and wrong `"app"` packets |

---

## 2. Running Tests

```powershell
pytest backend/tests
```

A backend milestone is complete only when all tests for that milestone pass with zero errors.
