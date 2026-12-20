# IMPLEMENTATION_PLAN.md — Sequential Multi-Agent Execution Plan

> **Execution Rule:** Milestones must be executed in order. **Claude** executes Phase 2 (`backend/`) first. **Gemini** must not start live backend integration in Phase 3 (`android/`) until Claude has completed Milestones **M2.1 through M2.7** and verified the wire contract in `CONTEXT.md` §6.

---

## Phase 1: Research and Architecture (Owned by Gemini) — COMPLETED

* **Objective:** Evaluate competitors, validate the Python/`SendInput`/WebSocket + Kotlin/Compose stack, design the 3-zone adaptive pointer sensitivity model, assess Windows UI Automation (UIA) feasibility, and freeze the v1 Backend/UI contract.
* **Deliverables:**
  * `CONTEXT.md` (Technical reference, competitor synthesis, finalized architecture, and complete JSON wire contract).
  * `AGENTS.md` (Coding standards, dependency rules, agent boundaries, and anti-complexity guardrails).
  * `IMPLEMENTATION_PLAN.md` (This sequential milestone roadmap).
* **Status:** Done.

---

## Phase 2: Windows Backend (Owned by Claude)

All Phase 2 code lives under `backend/` (Python 3.11+). Core runtime dependency: `websockets >= 14.0`. Test dependencies: `pytest`, `pytest-asyncio`.

---

### Milestone M2.1: Backend Structure, Configuration & Protocol Schema — ✅ COMPLETED (105 tests pass)

* **Objective:** Set up the Python package structure, JSON configuration management (including optional 4-digit PIN generation), and strict parser/serializer dataclasses for every wire protocol v1 message defined in `CONTEXT.md` §6.
* **Expected Deliverables:**
  * `backend/pyproject.toml` (`pcremote` package, `src/` layout, `websockets>=14.0`, dev `pytest`, `pytest-asyncio`).
  * `backend/config.example.json` and `backend/src/pcremote/config.py` (loads config from `./config.json` or `%APPDATA%\PcRemote\config.json`; auto-creates default config with a random 4-digit PIN on first run; supports CLI overrides `--port`, `--discovery-port`, `--no-pin`, `--dry-run`).
  * `backend/src/pcremote/protocol.py` (dataclasses and validation functions for client messages `auth`, `move`, `click`, `mouse_button`, `scroll`, `text`, `key`, `media`, `config`, `ping` and server messages `hello`, `auth_ok`, `pong`, `error`).
* **Dependencies:** Phase 1 complete.
* **Acceptance Criteria:**
  * Valid JSON payloads matching `CONTEXT.md` §6 parse into strongly typed dataclasses.
  * Malformed JSON, missing required fields, out-of-range numbers (`NaN`, `Inf`, `sensitivity` outside `[0.25, 4.0]`, `text` > 1024 chars), or unknown keys/buttons raise structured `ProtocolError(code, message)` exceptions rather than unhandled crashes.
  * `dt` in `move` messages is safely clamped to `[1, 100]` ms.
* **Required Tests (`backend/tests/test_protocol.py`):**
  * Round-trip parsing/serialization tests for every message example in `CONTEXT.md` §6.
  * Negative tests for invalid JSON, `UNKNOWN_TYPE`, `INVALID_PAYLOAD` (bad button name, invalid modifier, unsupported key name, `NaN`/`Infinity` floats, oversized text), and config creation/loading.

---

### Milestone M2.2: Input Controller Interface & Win32 Mouse Controls — ✅ COMPLETED (30 win32 mapping tests; 159 backend tests pass)

* **Objective:** Implement the `InputBackend` abstraction, `LoggingMockInputController` (for safe dry-run/CI testing), Per-Monitor DPI Awareness V2 initialization, and `ctypes` Win32 `SendInput` mouse movement, click, and drag operations with guaranteed button-release cleanup.
* **Expected Deliverables:**
  * `backend/src/pcremote/input_backend.py` (`InputBackend` `Protocol` class + `LoggingMockInputController` recording every operation and tracking held-button state).
  * `backend/src/pcremote/win32_input.py` (64-bit safe `ctypes` definitions for `INPUT`, `MOUSEINPUT`, `KEYBDINPUT`, `HARDWAREINPUT`, `POINT`; DPI awareness init; mouse methods `move_cursor_pixels(dx_px: int, dy_px: int)`, `mouse_click(button, count)`, `mouse_button(button, action)`, and `release_all()`).
* **Dependencies:** M2.1.
* **Acceptance Criteria:**
  * `ctypes.sizeof(INPUT)` equals `40` on 64-bit Windows (`28` on 32-bit Windows) and `SendInput` return count is verified.
  * Default `"absolute_delta"` mode reads `GetCursorPos`, adds `(dx_px, dy_px)`, clamps to virtual desktop bounds (`SM_XVIRTUALSCREEN`..`SM_CYVIRTUALSCREEN`), and dispatches `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK` using pixel-center normalization `((x - v_left) * 65536 + 32768) // v_width`, avoiding Windows OS double-acceleration.
  * Fallback `"relative_raw"` mode dispatches relative `MOUSEEVENTF_MOVE` when configured.
  * `Win32InputController` tracks currently held mouse buttons (`down` without `up`) and `release_all()` synthesizes `up` events ONLY for buttons currently held down.
* **Required Tests (`backend/tests/test_win32_mapping.py`):**
  * Struct size and alignment verification (`sizeof(INPUT)`).
  * Unit tests mocking `user32.SendInput` / `GetCursorPos` / `GetSystemMetrics` verifying exact virtual-desktop normalization math (including negative secondary monitor coordinates `v_left = -1920`), left/right/middle click flag sequences, double-click sequence, drag `down`/`up` state tracking, and `release_all()` cleanup idempotency.

---

### Milestone M2.3: Adaptive Pointer Sensitivity & Sub-Pixel Ballistics — ✅ COMPLETED (24 ballistics tests; 129 backend tests pass)

* **Objective:** Implement the 3-zone physical velocity pointer acceleration curve (`mm/s` -> pixel delta) and fractional sub-pixel remainder accumulator so slow movements allow effortless small-target precision while fast thumb flicks traverse a 1080p/4K TV smoothly.
* **Expected Deliverables:**
  * `backend/src/pcremote/ballistics.py` (`PointerBallistics` class accepting `(dx_mm, dy_mm, dt_ms)` + `dpi_scale` + `sensitivity` + optional `damp_factor`, returning integer `(step_x_px, step_y_px)`).
* **Dependencies:** M2.1.
* **Acceptance Criteria:**
  * Computes physical speed $v_{\text{raw}} = \frac{\sqrt{dx^2 + dy^2}}{dt / 1000}$ in `mm/s`.
  * Smooths speed via EMA ($\alpha = 0.5$) and resets EMA + fractional remainders when `dt >= 80` ms or movement direction reverses by $> 90^\circ$ (dot product $< 0$).
  * Evaluates the continuous 3-zone curve (`v_low = 12.0`, `v_high = 140.0`, `g_min = 1.2`, `g_max = 14.0`, `power = 1.15`, all configurable via `config.json`), multiplied by `dpi_scale * sensitivity * damp_factor`.
  * Preserves sub-pixel fractional remainders (`rem_x`, `rem_y`) across consecutive frames so steady micro-movements (e.g., `0.35 px/frame`) smoothly emit `1 px` steps every ~3 frames instead of truncating to `0` forever.
  * Updating `sensitivity` scales output distance without shifting the `12 mm/s` and `140 mm/s` physical velocity zone boundaries.
* **Required Tests (`backend/tests/test_ballistics.py`):**
  * Sub-pixel creep test: 20 frames of `dx = 0.05 mm, dt = 10 ms` (`5 mm/s`, Zone 1) produces non-zero accumulated integer pixel movement matching theoretical total within $\pm 1$ px.
  * Monotonicity & continuity test: gain $G(v)$ has no discontinuous jump at `v = 12 mm/s` or `v = 140 mm/s`, and saturates flat above `140 mm/s`.
  * Direction-reversal reset test: sudden reversal clears stale velocity momentum and opposite-sign remainder.
  * Sensitivity & DPI multiplier linearity test.

---

### Milestone M2.4: Win32 Keyboard Controls (Unicode Text & Atomic Shortcuts) — ✅ COMPLETED (109 win32 mapping tests; 238 backend tests pass)

* **Objective:** Extend `Win32InputController` and `LoggingMockInputController` to inject arbitrary Unicode strings (including accented characters and UTF-16 surrogate-pair emojis) and atomic special keys / modifier shortcuts without risking stuck modifier keys.
* **Expected Deliverables:**
  * Keyboard injection methods in `win32_input.py` and `input_backend.py`: `send_text(text: str)` and `send_key(key: str, modifiers: list[str])`.
* **Dependencies:** M2.2.
* **Acceptance Criteria:**
  * `send_text` encodes Python strings into UTF-16LE 16-bit code units and emits `KEYBDINPUT` down/up pairs with `wVk = 0`, `wScan = code_unit`, `dwFlags = KEYEVENTF_UNICODE` (and `KEYEVENTF_UNICODE | KEYEVENTF_KEYUP`), batched in a single `SendInput` array call. Surrogate pairs (e.g., `😀`) emit both high and low UTF-16 code units accurately.
  * `send_key` maps every canonical key and modifier in `CONTEXT.md` §6.4 (`enter`, `escape`, `backspace`, `tab`, arrows, `browser_back`, `browser_forward`, `f1`..`f12`, `a`..`z`, `0`..`9`, `ctrl`, `shift`, `alt`, `win`) to exact Win32 Virtual-Key codes (`VK_*`), sets `KEYEVENTF_EXTENDEDKEY` where required by Win32 (arrow keys, nav cluster, `VK_LWIN`), and dispatches the full `[mods_down..., key_down, key_up, reversed_mods_up...]` sequence in **one atomic `SendInput` call** (or `try/finally` guaranteed release) so modifiers can never stick.
* **Required Tests (`backend/tests/test_win32_mapping.py`):**
  * ASCII, accented Latin (`"café Łódź"`), CJK, and emoji (`"🎬🍿"`) UTF-16 `KEYEVENTF_UNICODE` packet generation tests.
  * Atomic shortcut sequence tests (`Ctrl+T`, `Ctrl+Shift+T`, `Alt+Left` / `browser_back`, `Enter`, `Backspace`) verifying exact press order, reverse modifier release order, and `KEYEVENTF_EXTENDEDKEY` flags on navigation keys.

---

### Milestone M2.5: Scrolling & Volume/Media Controls — ✅ COMPLETED (24 new tests; 263 backend tests pass)

* **Objective:** Implement smooth high-resolution vertical/horizontal scrolling and hardware volume/media key actions.
* **Expected Deliverables:**
  * `scroll(dx: float, dy: float)` and `media_action(action: str)` in `win32_input.py` and `input_backend.py`.
* **Dependencies:** M2.2, M2.4.
* **Acceptance Criteria:**
  * `scroll` converts fractional wheel units into Win32 `WHEEL_DELTA` increments (`1.0 -> 120`, e.g. `dy = -0.25 -> -30`) with sub-unit remainder accumulation so gentle 2-finger drags scroll smoothly pixel-by-pixel in modern browsers rather than jumping in coarse 3-line steps.
  * Respects `CONTEXT.md` §6.4 wire sign convention: `dy > 0` emits positive `MOUSEEVENTF_WHEEL` (scroll up); `dy < 0` emits negative `MOUSEEVENTF_WHEEL` (scroll down); `dx > 0` emits positive `MOUSEEVENTF_HWHEEL` (scroll right); `dx < 0` emits negative `MOUSEEVENTF_HWHEEL` (scroll left).
  * `media_action` injects `VK_VOLUME_UP` (`0xAF`), `VK_VOLUME_DOWN` (`0xAE`), `VK_VOLUME_MUTE` (`0xAD`), `VK_MEDIA_PLAY_PAUSE` (`0xB3`), `VK_MEDIA_NEXT_TRACK` (`0xB0`), and `VK_MEDIA_PREV_TRACK` (`0xB1`).
* **Required Tests (`backend/tests/test_win32_mapping.py`):**
  * Sign-convention tests for vertical and horizontal wheel `mouseData` (note unsigned `DWORD` two's-complement packing of negative `WHEEL_DELTA` values in `ctypes` `MOUSEINPUT.mouseData`!).
  * Fractional scroll remainder accumulation test (`10 x 0.05` wheel notches).
  * All 6 media action `VK_*` keycode tests.

---

### Milestone M2.6: WebSocket Server, Auth & Connection Lifecycle — ✅ COMPLETED (22 server tests; 285 backend tests pass)

* **Objective:** Wire protocol parsing, pointer ballistics, and the input controller into an `asyncio` WebSocket server supporting `TCP_NODELAY`, `/health` HTTP check, browser `Origin` rejection, simple PIN auth, clean session takeover, and guaranteed disconnect cleanup.
* **Expected Deliverables:**
  * `backend/src/pcremote/server.py` (`PcRemoteServer` built on `websockets.asyncio.server.serve`).
  * `backend/src/pcremote/__main__.py` (CLI entry point `python -m pcremote` supporting `--host`, `--port`, `--no-pin`, `--dry-run`, `--verbose`).
* **Dependencies:** M2.1, M2.2, M2.3, M2.4, M2.5.
* **Acceptance Criteria:**
  * Sets `socket.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)` on every connected client socket.
  * `process_request(connection, request)` serves `GET /health` (`200 OK` JSON) and rejects requests containing an `Origin` header (`403 Forbidden`), passing `ws://<ip>:9876/ws` through.
  * Enforces the authentication state machine (`hello` -> `auth` within 10s -> `auth_ok`, or immediate `hello` + `auth_ok` when `--no-pin` / `auth_required: false`); rejects unauthenticated input commands and closes with code `4001` after invalid auth/timeout.
  * Implements **Clean Session Takeover**: when a new client authenticates while a prior session is open, calls `input_backend.release_all()`, closes the old WebSocket with code `4002`, and promotes the new client immediately.
  * Calls `input_backend.release_all()` and `ballistics.reset()` in a `finally:` block whenever the active client disconnects for any reason.
  * Non-auth malformed payloads return `{"type": "error", ...}` without disconnecting an authenticated client.
* **Required Tests (`backend/tests/test_server.py`):**
  * End-to-end `pytest-asyncio` tests connecting real `websockets` clients against `PcRemoteServer(input_backend=LoggingMockInputController())`:
    * `GET /health` HTTP check and `Origin` header `403` rejection.
    * Valid PIN auth flow, `--no-pin` flow, wrong PIN `4001` close, and unauthenticated `move` rejection.
    * `TCP_NODELAY == 1` verification on the server transport socket.
    * Clean Session Takeover test (Client B connects & authenticates while Client A is dragging -> Client A receives `4002`, held drag button is released, Client B controls cursor).
    * Abrupt disconnect mid-drag test verifying `release_all()` fires automatically.
    * Full dispatch verification for `move`, `click`, `mouse_button`, `scroll`, `text`, `key`, `media`, `config`, and `ping`/`pong`.

---

### Milestone M2.7: UDP Local Network Discovery & Optional System Tray — ✅ COMPLETED (288 backend tests pass)

* **Objective:** Enable zero-configuration LAN server discovery via UDP port `9877` alongside the WebSocket server, plus an optional lightweight system tray runner (`--tray`) for headless living-room startup.
* **Expected Deliverables:**
  * `backend/src/pcremote/discovery.py` (`asyncio.DatagramProtocol` listening on `0.0.0.0:9877`, replying unicast `announce` JSON to valid `discover` probes).
  * `backend/src/pcremote/tray.py` (optional `--tray` flag lazily importing `pystray` + `Pillow` if installed—showing connection status, current 4-digit PIN, and Quit; gracefully falling back to console mode with a clear message if `pystray` is not installed).
* **Dependencies:** M2.6.
* **Acceptance Criteria:**
  * Sending `{"type": "discover", "app": "pcremote", "version": 1}` via UDP to `127.0.0.1:9877` or LAN broadcast receives a unicast `announce` JSON within `< 50 ms` containing `hostname`, `ws_port`, `version`, and `auth_required`.
  * Invalid/garbage UDP packets on port `9877` are silently ignored without crashing the listener.
  * `python -m pcremote --dry-run` starts both WebSocket (`9876`) and UDP discovery (`9877`) cleanly and shuts both down gracefully on `Ctrl+C`.
* **Required Tests (`backend/tests/test_discovery.py`):**
  * Asyncio UDP probe -> unicast `announce` response verification.
  * Garbage UDP datagram resilience test (non-UTF8 bytes, invalid JSON, wrong `"app"` name).

---

### Milestone M2.8: Optional Precision Assistance — UIA Gain Dampening *(Optional / Off-by-Default)*

> **Note:** Execute this milestone **only** if explicitly requested by the user. By default, skip M2.8 for the MVP so Chromium browsers never incur UIA accessibility tree overhead; Zone 1 (`< 12 mm/s`) of M2.3 already provides reliable micro-precision.

* **Objective:** Provide an experimental, off-by-default (`"precision_assist_enabled": false`) background STA worker that gently dampens pointer gain (`0.55x` "sticky target" friction—**never** cursor snapping or visual HWND overlays) when creeping slowly over small clickable controls.
* **Expected Deliverables:**
  * `backend/src/pcremote/precision_uia.py` (`PrecisionAssistWorker` running on a dedicated daemon STA thread with `CoInitialize`, queried lock-free by `PointerBallistics` via an expiring float multiplier).
* **Dependencies:** M2.3, M2.6.
* **Acceptance Criteria:**
  * Zero COM / UIA calls occur when `"precision_assist_enabled"` is `false` (default) or when pointer speed $v \ge 25\text{ mm/s}$.
  * Queries `IUIAutomation::ElementFromPoint` with a single `IUIAutomationCacheRequest` (`ControlType`, `BoundingRectangle`) at max `10 Hz`; never blocks the `asyncio` WebSocket thread even if a target window hangs.
  * Applies `0.55x` gain dampening only when cursor is inside a `Button` or `Hyperlink` element whose width and height are both $\le 40$ logical pixels (explicitly ignoring `Edit`, `Document`, `Pane`, `Window`, and `List`).
* **Required Tests:**
  * Classifier unit tests with fake UIA bounding boxes/control types, timeout/hang isolation test proving `PointerBallistics` continues in `< 0.1 ms` if the background worker stalls, and disabled-by-default verification.

---

## Phase 3: Android UI (Owned by Gemini)

> **Phase Gate:** Gemini starts Phase 3 integration only after Claude completes **M2.1–M2.7**, all backend `pytest` suites pass, and `CONTEXT.md` §6 is confirmed stable.

All Phase 3 code lives under `android/` (Kotlin + Jetpack Compose).

---

### Milestone M3.1: Android Project Setup, Protocol Models & Transport Layer

* **Objective:** Scaffold the Gradle Kotlin/Compose project, implement `kotlinx.serialization` protocol models matching `CONTEXT.md` §6 byte-for-byte, and build `RemoteTransport` with both `OkHttpWebSocketTransport` and `LoopbackMockTransport`.
* **Expected Deliverables:**
  * Gradle project under `android/` (`minSdk = 26`, Compose Material 3, OkHttp, `kotlinx.serialization-json`, DataStore Preferences).
  * `protocol/Messages.kt`, `data/SettingsStore.kt`, `data/transport/RemoteTransport.kt`, `OkHttpWebSocketTransport.kt`, and `LoopbackMockTransport.kt`.
* **Dependencies:** Phase 2 M2.1–M2.7 complete.
* **Acceptance Criteria:**
  * Every JSON example in `CONTEXT.md` §6 serializes and deserializes identically.
  * `OkHttpWebSocketTransport` configures `15s` WebSocket ping keepalive, handles `hello` -> `auth` -> `auth_ok` automatically using the saved PIN, distinguishes close codes `4001` (bad PIN -> halt retry, prompt user) and `4002` (session replaced -> halt retry), and uses capped exponential backoff (`0.5s -> 1s -> 2s -> 5s`) on network drops while the app is in foreground.
* **Required Tests:**
  * `ProtocolTest.kt` verifying exact JSON compatibility against `CONTEXT.md` payloads.
  * Transport state-machine unit tests covering auth handshake, `4001`/`4002` close codes, and auto-reconnect backoff.

---

### Milestone M3.2: Discovery & Connection Management UI

* **Objective:** Build automatic UDP subnet broadcast discovery, saved-PC instant reconnect on app launch, manual IP/PIN fallback sheet, and top status bar indicator.
* **Expected Deliverables:**
  * `data/UdpDiscoveryClient.kt` (sends `discover` broadcast on UDP `9877` to subnet broadcast + `255.255.255.255`, collects `announce` replies over a 1.5s scan window).
  * `ui/RemoteViewModel.kt` and `ui/connection/ConnectionSheet.kt` (modal bottom sheet / initial setup card showing discovered PCs, manual IP:Port field, conditional 4-digit PIN prompt only when `auth_required == true`, and clear status badge: `Connected`, `Reconnecting...`, `PIN Required`, `Disconnected`).
* **Dependencies:** M3.1.
* **Acceptance Criteria:**
  * Discovers a local PC on home Wi-Fi in `< 1s` with one tap to connect.
  * Remembers the last connected host and PIN; subsequent app launches open directly into the full-screen touchpad and auto-connect in the background with zero extra taps.
  * Manual IP entry works reliably even if UDP broadcast is blocked by router settings.
* **Required Tests:**
  * `RemoteViewModelTest.kt` testing discovery list deduplication, saved-server auto-connect on startup, wrong-PIN prompt trigger, and manual IP fallback.

---

### Milestone M3.3: Full-Screen Touchpad Interface & Gesture Engine

* **Objective:** Implement the core edge-to-edge touchpad surface (~80–85% of screen height) and high-precision multi-touch gesture processor.
* **Expected Deliverables:**
  * `ui/touchpad/GestureProcessor.kt` (pure Kotlin multi-touch state machine + `DisplayMetrics.xdpi`/`ydpi` `px -> mm` converter).
  * `ui/touchpad/TouchpadScreen.kt` (Compose canvas/surface consuming `awaitPointerEventScope` with `PointerInputChange.historical`, `Modifier.systemGestureExclusion()`, subtle touch ripple/feedback, and crisp haptics).
* **Dependencies:** M3.1, M3.2.
* **Acceptance Criteria:**
  * Extracts `change.historical` + `change.position` samples per display frame, converts pixel movement to physical millimeters (`dx`, `dy`) and hardware `dt` (`ms`), and sends at most 1 coalesced `move` message per frame (60–120 Hz).
  * **1-finger tap** (`< 180 ms`, movement `< 3.5 mm`): sends `click(left)` + light haptic tick.
  * **2-finger tap** (`< 220 ms`, movement `< 4.5 mm`): sends `click(right)` + medium haptic tick.
  * **Long-press & drag** (`> 320 ms` stationary hold -> haptic confirmation -> move) **and** **double-tap & drag**: sends `mouse_button(left, down)`, streams `move` deltas, and guarantees `mouse_button(left, up)` on finger release or gesture cancel (`try/finally`).
  * **2-finger drag**: streams smooth fractional `scroll(dx, dy)` messages respecting the user's Natural Scrolling preference.
  * *(Post-v0.1.5 note: double-tap & drag as shipped sends the first tap's `click` immediately, so Windows sees a double-click before the drag; fixed and extended with drag lock in **M7.1**.)*
  * Touching near left/right screen edges inside the touchpad exclusion zone moves the cursor smoothly instead of triggering Android's system Back navigation.
* **Required Tests:**
  * `GestureProcessorTest.kt` verifying `px -> mm` conversion across 320 dpi and 520 dpi displays, single tap vs move slop, 2-finger tap vs 2-finger scroll disambiguation, long-press drag & cancel `up` guarantee, and historical sample coalescing.

---

### Milestone M3.4: Quick Controls Dock

* **Objective:** Add large, thumb-friendly couch quick controls directly beneath the touchpad without cluttering the screen or requiring screen switches.
* **Expected Deliverables:**
  * `ui/controls/QuickControlsDock.kt` integrated into `TouchpadScreen.kt`.
* **Dependencies:** M3.3.
* **Acceptance Criteria:**
  * Provides comfortable thumb-sized buttons ($\ge 52\times 48\text{ dp}$ tap targets) organized cleanly in two compact rows at the bottom dock:
    * Utility row: `Browser Back` (`key: "browser_back"`), `Browser Forward` (`key: "browser_forward"`), `Scroll Up` (`scroll: dy = +1.0`), `Scroll Down` (`scroll: dy = -1.0`).
    * Primary row: `Volume Down` (`media: "volume_down"`), `Mute` (`media: "volume_mute"`), `Volume Up` (`media: "volume_up"`), and `Keyboard` toggle button.
  * Holding `Volume Up`, `Volume Down`, `Scroll Up`, or `Scroll Down` triggers smooth auto-repeat (initial 300 ms delay, then 80 ms interval) with subtle haptic ticks.
* **Required Tests:**
  * Compose UI test verifying tap dispatch and press-and-hold auto-repeat emission via `LoopbackMockTransport`.

---

### Milestone M3.5: Native Keyboard Overlay & Shortcut Strip

* **Objective:** Integrate the native Android soft keyboard for effortless TV search typing, special keys, and common browser shortcuts without building a custom keyboard layout.
* **Expected Deliverables:**
  * `ui/keyboard/KeyboardSheet.kt` (compact overlay docked directly above the Android soft IME so the touchpad remains partially visible and accessible above it).
* **Dependencies:** M3.3, M3.4.
* **Acceptance Criteria:**
  * **Default Smart Input Bar:** Auto-focuses native Android IME (`ImeAction.Send`); supports full Gboard swipe typing, autocorrect, emojis, and Gboard voice-dictation mic; tapping Send/Enter dispatches `text` (and optional `Enter` toggle) cleanly without corrupting browser URL autocomplete.
  * **Live Keystrokes Toggle:** Optional toggle switching to immediate character-by-character `text` + `backspace` dispatch (`autoCorrectEnabled = false`) for instant hotkeys or terminal/live typing.
  * **Special Keys & TV Browser Shortcut Row:** Horizontal pill strip above the text bar providing `Esc`, `Tab`, `Backspace` (hold-repeat), `Enter`, Arrow keys (`←`, `↑`, `↓`, `→`), `Space` (play/pause), `F` (fullscreen), `Ctrl+L` (focus URL/search), `Ctrl+T` (new tab), and `Ctrl+W` (close tab).
* **Required Tests:**
  * Unit and Compose UI tests verifying Smart Input batch send, Live Keystroke sentinel diffing (character append + backspace detection on empty buffer), and shortcut pill `key`+`modifiers` payloads.

---

### Milestone M3.6: Live Backend Integration, Error Handling & Couch UI Polish

* **Objective:** Connect the Android client to Claude's running Windows backend, polish dark-room couch ergonomics, add a minimal settings sheet, and verify full automated test suites.
* **Expected Deliverables:**
  * Minimal Settings Bottom Sheet (Pointer Sensitivity slider `0.5x..2.5x` sending `config`, Scroll Speed slider `0.5x..2.5x`, Natural Scrolling switch, Haptic Feedback switch, Reconnect/Switch PC button).
  * Lifecycle-aware connection management (cleanly suspends socket or pauses reconnect drain when phone screen turns off; auto-reconnects within `< 1s` when phone unlocks on the couch).
  * Low-glare OLED/dark-slate living-room color theme (`ui/theme/Theme.kt`).
* **Dependencies:** M3.1–M3.5 and Claude's M2.1–M2.7 backend.
* **Acceptance Criteria:**
  * Zero crashes or ANRs across Wi-Fi toggle off/on, server restart, wrong PIN entry, screen lock/unlock, and rapid orientation or window resize.
  * Sensitivity slider immediately updates cursor responsiveness via `{"type": "config", "sensitivity": ...}`.
  * All Android unit tests (`./gradlew testDebugUnitTest`) and backend tests (`pytest`) pass.
* **Required Tests:**
  * End-to-end mocked & live smoke checklist covering reconnect on server bounce, phone lock/unlock resume, and settings persistence across app restarts.

---

## Phase 4: Integration and Real-Hardware TV Validation (Joint Validation Plan)

Once Phases 2 and 3 pass all automated tests, execute the following validation scenarios on a physical **Windows 10/11 PC connected to a TV** and a **real Android phone** over home Wi-Fi:

1. **First-Time Discovery & Pairing Flow:**
   * Launch `python -m pcremote` on the TV-connected PC.
   * Open PcRemote on the Android phone -> verify automatic UDP discovery lists the PC hostname within `< 1s` -> enter 4-digit PIN once -> verify immediate `Connected` status.
   * Force-close and reopen the Android app -> verify zero-tap automatic reconnection.
2. **TV High-DPI & Multi-Resolution Cursor Feel (1080p & 4K @ 150%–300% Scaling):**
   * From a 2.5–3.5 meter couch viewing distance:
     * **Fast Swipe Test:** Verify a single comfortable thumb flick moves the cursor smoothly across 60–100% of a 4K TV width with zero stutter (`TCP_NODELAY` active) and no OS threshold jumps.
     * **Micro-Precision Test:** Slowly creep the cursor onto tiny browser targets (tab close `×` button, YouTube timeline chapter scrubber, video gear menu, small scroll arrows) -> verify smooth sub-pixel glide without overshooting or staircase stepping.
3. **Couch Web & Media Browsing Workflow:**
   * Open Chrome/Edge on the TV -> tap `Ctrl+T` -> focus YouTube search -> swipe-type `"4k nature hdr"` on Gboard and hit Send -> click a video -> test `Volume Up` / `Volume Down` (hold-to-repeat) / `Mute` -> tap `F` for fullscreen -> two-finger scroll down through comments -> tap `Browser Back`.
4. **Drag & Stuck-Input Resilience Stress Test:**
   * Long-press drag to select a paragraph of text and drag a browser window across the desktop.
   * **Mid-Drag Disconnect Test:** Begin a long-press drag on the phone and immediately toggle Airplane Mode ON -> verify on Windows that the left mouse button is **automatically released** (cursor does not stay stuck dragging).
   * Rapidly tap `Ctrl+T`, `Ctrl+W`, `Ctrl+L` 20 times -> type normal letters afterward -> verify `Ctrl` is never stuck down.
5. **Sleep / Wake & Idle Recovery:**
   * Lock the Android phone for 5 minutes while watching a video -> unlock phone -> touch the trackpad -> verify reconnection completes within `< 1 second` and cursor responds smoothly.
   * Put Windows PC to Sleep and wake it -> verify the server resumes listening and the phone reconnects automatically without manual app restarts.

---

## Phase 5: Post-v0.1.5 Feature Roadmap (Decided 2026-12-19)

> **Source:** Gemini research-only pass (R2–R7) in the user's local `research/` folder (`IMPLEMENTATION_ROADMAP.md`, `OPEN_QUESTIONS.md`, `AUTO_KEYBOARD_POPUP_RESEARCH.md`, `DISPLAY_CONTROL_RESEARCH.md`, ...). That pass inspected the initial commit (`c90bc5d`), so it lists auto keyboard and media control as missing; both shipped in v0.1.5 (`focus`, `media_session`/`media_state`). This phase only adds what is still missing.
>
> **User decisions (Boss, 2026-12-19):**
> 1. Next big feature: **smart auto-keyboard** (M5.1).
> 2. Keyboard popup: **three-mode setting `disabled` / `manual` / `smart`, default `smart`**.
> 3. Multi-monitor: cursor jump/lock (M5.2) **and** guarded display switching from the phone as a second phase (M5.3).
> 4. **TV control (revised the same evening):** add a **TCL Google TV remote mode over Wi-Fi** (Android TV Remote protocol v2) as a late phase (Phase 6), starting with D-pad + volume. The Bluetooth mouse/keyboard variant stays optional/later.
> 5. **Display nicknames (2026-12-20):** rename the monitors from the phone (e.g. "Left", "Desk", "TV") so the Displays card shows your names (**M5.4**).
>
> **Rules (unchanged):** additive wire changes only (`PROTOCOL_VERSION` stays `1`; old clients drop unknown types), update `CONTEXT.md` §6 + §10 and the matching `docs/` file before/with the code, pure stdlib `ctypes` (no `comtypes`/`pycaw`), mocks in all `pytest` runs, the `move` hot path stays COM-free. Run the Phase 4 real-hardware checklist on the TV setup alongside (it is the release gate for each milestone).

---

### Milestone M5.1: Smart Auto-Keyboard (Intent Disambiguation + Three-Mode Setting)

* **Problem:** v0.1.5 opens the phone keyboard whenever focus lands in an editable control after a click/key. Page scripts also move focus (e.g. clicking the ChatGPT sidebar hamburger in Brave focuses `#prompt-textarea` or a sidebar search box), so the keyboard pops up although the user only clicked a button.
* **Modes** (Android setting, persisted in `SettingsStore`, sent to the server so it can skip work):
  * `disabled`: no `focus` hints; the backend runs no UI Automation queries at all (zero Chromium accessibility overhead).
  * `manual`: never opens the IME; when a text field is focused the keyboard button in the dock shows a subtle badge/glow.
  * `smart` (**default**): opens `KeyboardSheet` only on a causal hint (below); otherwise behaves like `manual`.
* **Smart rules (backend, `focus.py`):** report `text_input: true` with `intent: "open"` only when
  1. the trigger was a click and the click point lies inside the focused element's `BoundingRectangle` (UIA property 30001), or
  2. the trigger was a PcRemote-sent browser-chrome shortcut (`Ctrl+T`, `Ctrl+L`, `Alt+D`, `F6`) and focus landed in an editable control (address bar), or
  3. the user clicked into a native (non-browser) `Edit` control.
  Any other editable focus change (script `.focus()`, `autofocus`, focus restored after a menu closes) is reported as `intent: "hint"` (badge only). Physical keyboard input on the PC never triggers anything (only PcRemote-dispatched messages call `trigger`).
* **Android:** 1.5 s cooldown after the user closes the keyboard manually (no immediate re-open); `false` still closes only a sheet that was opened by a hint.
* **Expected Deliverables:**
  * Backend: `focus.py` (intent evaluator, trigger carries click point / shortcut), `win32_focus.py` (read `BoundingRectangle`), `server.py`, `protocol.py`, `config.py` (`keyboard_popup_mode`, replaces/maps `focus_detection_enabled: false` -> `disabled`; `--no-focus-detect` keeps working).
  * Wire (additive): `focus` gains optional `intent: "open" | "hint"` (missing = `"open"` for old servers); client -> server `config` gains optional `keyboard_popup_mode`.
  * Desktop window (`gui_window.py`): the existing "Auto keyboard" switch becomes the same 3-way choice (or maps off -> `disabled`).
  * Android: `SettingsStore.kt`, `SettingsSheet.kt` (3-way selector), `Messages.kt`, `RemoteViewModel.kt`, `QuickControlsDock.kt` (badge), `KeyboardSheet.kt`.
  * Docs: `CONTEXT.md` §6/§10, `docs/backend/focus.md`, `docs/frontend/keyboard-and-ui.md`.
* **Dependencies:** v0.1.5 (`focus` message). Open question to verify on the real PC: Brave + 4K video CPU impact of UIA queries (research `OPEN_QUESTIONS.md` Q2.1); if noticeable, `smart` must keep queries to the existing 3-sample schedule.
* **Acceptance Criteria:**
  * Clicking into Google/YouTube search, Notepad, or a web `<input>` opens the keyboard; `Ctrl+T` / `Ctrl+L` from the phone opens it for the address bar.
  * Clicking the ChatGPT sidebar hamburger (open and close) in Brave does **not** open it (badge at most).
  * `disabled` performs zero UIA calls (asserted with a counting fake probe); old Android clients keep working against the new server and vice versa.
* **Required Tests:** fake probe + fake rect unit tests (click inside/outside rect, shortcut -> omnibox, script focus after button click, autofocus on page load, mode switching), server test for `config.keyboard_popup_mode`, Android ViewModel tests for the three modes and the cooldown.
* **Target-PC check:** The written Windows focus tests passed, including a focused native Edit control. Phone acceptance is pending. In Brave, verify the ChatGPT sidebar opens and closes with a badge at most. Check that direct clicks into Google/YouTube search, a web input, and Notepad, plus phone `Ctrl+T` and `Ctrl+L`, open the IME. Check Manual and Off and observe Brave during 4K playback.
* **Status:** **Implemented (2026-12-20)**, awaiting the real-PC acceptance run (Brave + ChatGPT, Google/YouTube search, Notepad, `Ctrl+T`/`Ctrl+L`). Choices beyond the spec: the new pure module `focus_rules.py` holds the rules (`focus.py` re-exports the old names); a click within 12 physical px of the field still counts as "inside" (search boxes have padding/icons); "native" = UIA `FrameworkId` not `Chrome`/`Gecko`; rectangle + framework are read only for clicks in `smart` mode (key triggers and `manual` cost no extra UIA calls); the effective mode is the stricter of the PC setting and the phone's; the desktop window keeps an on/off switch (on = `smart`, off = `disabled`) and the 3-way choice lives on the phone; `KeyboardSheet.kt` needed no change.

---

### Milestone M5.2: Multi-Monitor Phase A — Display List, Cursor Jump & Cursor Lock

* **Objective:** On the 3-display PC (2 desk monitors + TV) let the phone find and keep the cursor on the TV without changing the Windows display setup.
* **Scope:**
  * Enumerate active displays with EDID friendly names (`"TCL TV"`), resolution, refresh rate, DPI scale and position via CCD (`GetDisplayConfigBufferSizes` / `QueryDisplayConfig` / `DisplayConfigGetDeviceInfo`) + `EnumDisplayMonitors` / `GetMonitorInfoW` / `GetDpiForMonitor`, pure `ctypes`. Stable id = `(adapter LUID, target id)`, not `\\.\DISPLAYn`.
  * **Jump cursor to display:** warp to the display centre with the existing absolute `SendInput` path.
  * **Lock cursor to display:** software clamp of the target `rcMonitor` inside `Win32InputController` (not `ClipCursor`, which also locks the desk mouse and leaks on Alt+Tab); cached rects, no per-frame queries; lock cleared in `release_all()` and on disconnect.
  * Android: `DisplaySheet` (list + Jump + Lock toggle) reachable from settings and a small top-bar badge shown only when more than one display exists.
* **Expected Deliverables:** `display_backend.py` (protocol + `MockDisplayController` for tests and `--dry-run`), `win32_display.py` (CCD structs with `sizeof` asserts), changes in `win32_input.py`, `input_backend.py`, `protocol.py`, `server.py`, `__main__.py`; wire (additive) `get_displays` / `focus_display {id, lock}` -> `displays`; Android `Messages.kt`, `RemoteViewModel.kt`, `DisplaySheet.kt`, `SettingsSheet.kt`, `TouchpadScreen.kt`; new `docs/backend/display.md`.
* **Dependencies:** none beyond v0.1.5 (can start after or in parallel with M5.1; both touch `protocol.py`/`server.py`, so merge sequentially).
* **Acceptance Criteria:** the TV shows by name; Jump lands on the TV centre on mixed-DPI layouts (e.g. `-2560 / 0 / +2560`); with Lock on, flicks never leave the TV; disconnect always unlocks; zero added cost in the `move` path when unlocked.
* **Required Tests:** `ctypes.sizeof` checks for all CCD structs on x64, mock 3-display mixed-DPI jump/clamp tests, `release_all()` unlock test, server round-trip tests, Android ViewModel/sheet tests.
* **Target-PC check:** The written Windows display test passed with the two active desk monitors. Phone acceptance is pending with all three screens active. Confirm the TV's name, centre jump, edge clamp during flicks, free movement of the desk mouse, and lock release on disconnect.
* **Status:** **Implemented (2026-12-20)**, awaiting the real-PC acceptance run (TV listed by name, Jump onto the TV centre, flicks with Lock on stay on the TV, closing the app unlocks). Choices beyond the spec: `focus_display` has an optional `jump` (default `true`) so Lock can be toggled without moving the cursor (locking from another display still jumps first); `id: null` + `lock: false` = unlock; locked moves always go out as absolute moves (also in `relative_raw` mode) so the edge is exact, and a cursor the desk mouse moved away comes back on the next phone move; a lock whose display disappears is dropped; the id is `"<LUID hex>-<target id hex>"`, stable until reboot (the phone never stores it); names fall back to `"Display n"`, duplicates get `" 2"`; display requests are serialized and never applied to a session that was replaced meanwhile; no config key/CLI flag (no provider outside Windows/`--dry-run` = `available: false`); the top-bar chip shows the locked display's name; jumping to another display releases the lock. `TouchpadScreen.kt` got the chip; the sheet lives in `ui/display/DisplaySheet.kt`.

---

### Milestone M5.3: Multi-Monitor Phase B — Guarded Display Switching from the Phone

* **Objective:** Switch the Windows display setup from the couch: presets **"TV only"** and **"Extend all"**, **Set primary display**, enable/disable a single display.
* **Scope:**
  * Atomic CCD `SetDisplayConfig` (validated first with `SDC_VALIDATE`); set-primary shifts **all** active source positions so the target is at `(0,0)` (Wiremote's 2-monitor bug avoided); invariant: at least one display stays active.
  * **15-second auto-revert:** the backend snapshots the current config, applies the change, and restores the snapshot unless the phone sends `confirm_display_change` within 15 s or if the WebSocket drops. Android shows a "Keep / Revert (15)" countdown.
  * No `DisplaySwitch.exe`, no resolution/refresh pickers, no drag-arrangement UI (those stay in Windows Settings).
* **Expected Deliverables:** `win32_display.py` / `display_backend.py` (apply + snapshot/revert), `protocol.py` (`set_display_config {preset|primary|enable}`, `confirm_display_change`, `display_change_pending {seconds}`), `server.py`, Android `DisplaySheet.kt` guarded section + countdown, `docs/backend/display.md`.
* **Dependencies:** M5.2 complete, plus a manual check on the real PC first (research Q1.2/Q1.3): does the TV path stay available when the TV is in standby (HDMI hot-plug), and does disable -> re-enable work on this GPU driver. Expect 1–4 s HDMI blanking and Windows switching the audio output to/from the TV.
* **Acceptance Criteria:** "TV only" and "Extend all" round-trip on the real 3-display PC; not confirming (or closing the app) restores the previous layout within ~15 s; requests that would leave zero active displays are rejected with an error.
* **Required Tests:** mocked `SetDisplayConfig` tests: zero-active rejection, 3-monitor primary coordinate shift, `SDC_VALIDATE` failure path, revert on timeout and on disconnect, confirm cancels revert.
* **Status:** **Blocked on target hardware acceptance.** Windows enumerated the two AMD Radeon desk monitors. The TCL “Beyond TV” was disconnected, with all routes for RTX 3070 HDMI target `d762-1100` reporting `targetAvailable=false`. The current state alone cannot establish standby behavior. `SDC_VALIDATE` returned `ERROR_ACCESS_DENIED` even for the current layout from the sandboxed process. From the interactive Windows session, wake the TV on its PC HDMI input, compare CCD paths while on, in standby, and after wake, then verify disable and re-enable of the TV display path with the desk displays available for recovery. No topology was applied. Implementation is pending those checks.

---

### Milestone M5.4: Display Nicknames (Rename Monitors from the Phone)

> **Status:** **Implemented.** Phone and TV acceptance is pending. M5.3 can reuse these names when display switching is implemented.

* **Objective:** Give each display your own name ("Left", "Desk", "TV") instead of the EDID name ("DELL U2720Q", "DELL U2720Q 2"), shown everywhere the display appears (Displays card, top-bar chip, map tooltip, later the M5.3 switching UI). Two identical desk monitors become easy to tell apart.
* **Where the name lives: on the PC, in `config.json`** (not on the phone): it belongs to the monitor, so every phone and the desktop window see the same names, and it survives reinstalling the app. Still no database: one flat key in the existing JSON file.
* **Stable key (important):** the M5.2 `id` (`<adapter LUID>-<target id>`) can change after a reboot, so it can't be the key. Use the monitor's **device interface path** from CCD `DISPLAYCONFIG_TARGET_DEVICE_NAME.monitorDevicePath` (e.g. `\\?\DISPLAY#TCL0101#5&2a7c...&UID4352#{e6f07b5f-...}`), which already is in the struct `win32_display.py` reads. It stays the same across reboots and identifies the monitor *on that port*. Fallback when it is empty: `EDID manufacturer id + product code + connectorInstance` (`edidManufactureId`, `edidProductCodeId`, `connectorInstance`, also in the same struct). Monitors listed without CCD (GDI-name fallback) can't be renamed (`rename` answers `"unsupported"`).
  * Consequence to accept: moving a monitor to another cable/port (or a different GPU) gives it a new key, so its nickname must be set again; the EDID name is shown meanwhile. Two identical monitors still get two keys (different ports).
* **Config:** new key `display_names: {"<stable key>": "TV", ...}` (default `{}`), loaded/saved by `config.py` like the other keys (validated on load: string -> string, names trimmed, 1..32 chars; bad entries dropped with a warning). Write through the existing `save_config` (the same file the desktop window writes); no extra file. Stale keys (monitor never seen again) are kept, they are tiny; at most 64 entries.
* **Wire (additive, `PROTOCOL_VERSION` stays 1; update `CONTEXT.md` §6 + §10 first):**
  * `displays[]` gains `nickname` (string or `null`) and `can_rename` (bool). `name` stays the EDID / "Display n" name, so old phones keep working unchanged. Clients show `nickname ?: name`.
  * New client -> server `rename_display {id, name}`: `name` = new nickname (trimmed, 1..32 chars), `null` or `""` = remove it (back to the monitor's own name). The server answers with `displays` and `result: "ok" | "not_found" | "unsupported" | "failed"` (failed = config file could not be written).
  * Older servers answer `UNKNOWN_TYPE`: the app hides the pencil.
* **Backend:** `win32_display.py` puts the stable key on `PathRecord` (read `monitorDevicePath` + EDID ids; not sent on the wire, the phone only sees `id`); `DisplayInfo` gets `nickname` / `can_rename` filled from `config.display_names`; `server.py` handles `rename_display` (look up the display by `id` in a fresh list, map to its stable key, update the config, save, reply). `MockDisplayController` gets fixed fake keys so `--dry-run` can rename too. Dedupe rule from M5.2 (`" 2"` suffix) applies to EDID names only; two equal nicknames are allowed (the user's choice).
* **Android:**
  * `DisplaySheet`: pencil icon on each row (`display_rename_$index`, only when `can_rename`) -> small dialog with a text field prefilled with the current nickname, **Save**, **Use monitor name** (clears it) and Cancel; 32-char limit, IME action Done = Save. Row title = nickname, subtitle shows the EDID name in brackets when a nickname is set ("TV · TCL TV · 3840×2160 · 60 Hz").
  * Long-press on a map rectangle opens the same dialog.
  * Top-bar chip and "Cursor locked to ..." use the nickname. `Messages.kt` (`RenameDisplayMessage`, `DisplayInfo.nickname/canRename`), `RemoteViewModel.renameDisplay(id, name)` with optimistic update (PC reply wins).
* **Desktop window (optional):** Rename is available from the phone. The nickname shares the existing PC config with the desktop settings.
* **Docs:** `CONTEXT.md` §6.4 (new `rename_display`), §6.5 item 6 (`nickname`, `can_rename`), §10; `docs/backend/display.md` (stable key section); `docs/backend/protocol.md` (config key `display_names`); `docs/frontend/keyboard-and-ui.md` (rename dialog).
* **Acceptance Criteria:** rename the TV to "TV" and the desk monitors to "Left" / "Right" from the phone; the names show in the card, chip and lock status; they survive a PC reboot and an app reinstall; "Use monitor name" brings back "TCL TV"; an old phone still sees `name` and works; an old server hides the pencil.
* **Required Tests:** config load/save of `display_names` (validation, trimming, limits, unknown/garbage entries), stable-key choice (device path, EDID fallback, no-CCD = `can_rename: false`), `rename_display` parsing (length, `null`/`""` clears), server round trip (rename -> next `get_displays` has the nickname, survives a new session, save failure -> `"failed"`), `MockDisplayController` rename in `--dry-run`, Android ViewModel (optimistic update, old-server hide) and sheet tests (pencil, dialog Save / Use monitor name).
* **Hands-on acceptance:** Rename the TCL and both desk monitors from the phone. Check the card, map, locked status and top-bar chip. Restart the PC and reinstall the phone app to confirm persistence. Check **Use monitor name**, an older phone with the new PC build, and the new phone build with an older PC server.
* **Backend verification:** 560 written tests passed and 6 skipped under their built-in conditions. Five loopback tests passed on an approved rerun outside the sandbox. The existing `test_winreg_run_key_roundtrip` remains blocked by sandbox access to the Windows HKCU Run key. PyInstaller built `backend/dist/PcRemote.exe` with the GUI and media dependencies.
* **Android and integration verification:** All 93 Android unit and Robolectric tests passed. The opt-in `LiveBackendIntegrationTest` passed separately against a loopback Windows `--dry-run` backend with a temporary config. It verified UDP discovery, WebSocket controls, and rename/reset while preserving the original monitor name. `assembleDebug` built `android/app/build/outputs/apk/debug/app-debug.apk`.

---

### Backlog (not scheduled; take only on request)

* **Master volume level + slider** (research P1.2 remainder): exact system volume % and mute state on the phone via WASAPI `IAudioEndpointVolume` in pure `ctypes` COM on its own thread (`MediaSheet` currently has only volume up/down/mute). Small; good candidate after M5.3.
* **Per-app volume mixer / output device switch** (`IAudioSessionManager2`; undocumented `IPolicyConfig`, may break across Windows builds; keep Wiremote's MIT notice if its constants are reused).
* **Album artwork** in `MediaSheet` (text-only today; would need `GET /media/artwork` on 9876 with `Origin` rejection).
* **VLC 3.x metadata/seek** (VLC 3.x has no Windows media session; only media keys work). Opt-in VLC HTTP adapter is borderline scope; prefer the `vlc-win10smtc` plugin or VLC 4.

### Out of Scope (decided)

* **Bluetooth HID TV mode** (phone as Bluetooth mouse/keyboard for the TV) and **ADB over TCP**: not planned; Bluetooth HID may be reconsidered after Phase 6 if a real TV cursor is wanted.
* **Embedding or running Wiremote** (.NET runtime, auth bypass, no `Origin` check): reuse ideas only.
* **DriveCinema-specific integration:** not needed; PcRemote already controls DriveCinema desktop through touchpad + keyboard (`Space`, `F`, arrows).

---

## Phase 6: TV Remote Mode — TCL Google TV over Wi-Fi (Decided 2026-12-19, late phase)

> **Source:** research `TCL_GOOGLE_TV_REMOTE_RESEARCH.md` (R4). **Target:** TCL 55C6K Google TV. **Owner:** Android only (`android/**`); the Windows backend is not involved, the phone talks to the TV directly.
>
> **Scope exception (user-approved):** the Android TV Remote protocol v2 needs mutual TLS with a client certificate, PIN pairing and Protobuf framing, which `AGENTS.md` §5.1 and `CONTEXT.md` §1/§4 forbid for the PC link. Boss approved this for the TV link only. **Step 0 of M6.1:** record the exception in `AGENTS.md` §5.1 (TV link only; the PC link stays plain `ws://`) and in `CONTEXT.md` §1 + §10. Keep it contained in one package, e.g. `com.pcremote.client.tv`.
>
> Start after Phase 5 (or earlier on explicit request). Order: M6.1 -> M6.2.

### Milestone M6.1: Pairing + D-pad / Volume Remote

* **Protocol facts (R4 §4.2):** discovery via mDNS `_androidtvremote2._tcp` (Android `NsdManager`, no library); pairing on TCP **6467**: the client generates and stores an RSA-2048 self-signed certificate (Android Keystore), the TV shows a 6-character code, the client sends a SHA-256 secret over both certificates' modulus/exponent + the code; afterwards control on TCP **6466** over mTLS without a code. Frames are varint-length-delimited Protobuf `RemoteMessage`; keys = `RemoteKeyInject { key_code, direction: SHORT | START_LONG | END_LONG }`; ping/pong keep-alive.
* **Scope:**
  * Target switch in the app: **PC** (current touchpad) / **TV**. TV screen: D-pad (up/down/left/right), OK, Back, Home, Volume up/down, Mute, Play/Pause; hold-to-repeat on D-pad and volume via `START_LONG`/`END_LONG`; optional swipe-on-pad -> D-pad steps.
  * Pairing flow: pick TV from mDNS list (manual IP fallback) -> enter the code shown on the TV -> certificate pinned; reconnect automatically next time.
  * Protobuf: prefer a small hand-written encoder/decoder for the handful of messages used (varint + length-delimited fields); `protobuf-javalite` only if that grows too big (would need an `AGENTS.md` §8 note).
  * Seam: a `TvRemoteTransport` interface with a fake for tests (same idea as `RemoteTransport`).
* **Dependencies:** step 0 (docs exception). Before coding, check on the real TV (R4 open questions): firmware version, and whether ports 6466/6467 answer after the TV has been in standby for 5 minutes ("Networked standby" / "Quick Start" settings). Cold wake from deep standby may still need the IR remote.
* **Acceptance Criteria:** first pairing with the TV code succeeds; later app starts reconnect without a code; every button works on the TCL 55C6K, holding a D-pad arrow repeats and stops instantly on release; losing Wi-Fi never leaves a key "held" (send `END_LONG` / close cleanly); PC mode is unchanged.
* **Required Tests:** unit tests for the Protobuf encoder/decoder against known byte vectors, pairing-secret hash against a fixed test vector, key hold/release state machine (release on disconnect), ViewModel tests with the fake transport. Real-TV checklist run by the user.
* **Risk:** the protocol is reverse-engineered (from `androidtvremote2`); a Google TV Remote Service update could change it. Keep the TV mode isolated so a break can't affect PC mode.

### Milestone M6.2: TV Text Input (IME)

* **Scope:** when a TV search field is focused (`RemoteImeShowRequest` / `RemoteTextFieldStatus`), open the phone keyboard and send text with `RemoteImeBatchEdit` (full Unicode, works with swipe/voice typing), plus Enter/Search.
* **Dependencies:** M6.1.
* **Acceptance Criteria:** typing in YouTube / Google TV search from the phone works, including accents (á, ő, ű).
* **Required Tests:** IME message encode/decode tests, ViewModel test for auto-open on `RemoteImeShowRequest`.

> **Not in Phase 6:** a mouse cursor on the TV (the Wi-Fi protocol has no pointer messages). If a real cursor is wanted later, the Bluetooth HID variant (`BluetoothHidDevice`, API 28+, check `bluetooth.profile.hid.device.enabled` on the phone) is the separate option.

---

## Phase 7: Touchpad Gestures & Video Shortcuts (Requested 2026-12-20)

> **Source:** Boss's feature ideas of 2026-12-20 (video fullscreen + zoom, double-tap-and-drag / drag lock, gesture settings screen, Android vs. Windows split), with a short code investigation of `GestureProcessor.kt` (v0.1.5, `main` @ `019a056`).
>
> **Where the work lives (decision rule):** the phone decides *what the user meant* (gesture recognition, timing, mapping a gesture to an action, settings UI); the PC only *executes* existing wire commands (`click`, `mouse_button`, `move`, `scroll`, `key`, `media`, `media_session`). Everything below fits the v1 wire contract, so **Phase 7 needs no backend change and no wire change** except the optional M7.2 step B.
>
> | Area | Android (`android/**`) | Windows backend (`backend/**`) |
> |---|---|---|
> | Double-tap-and-drag fix, drag lock (M7.1) | all logic in `GestureProcessor.kt` + `TouchpadScreen.kt`, settings in `SettingsStore`/`SettingsSheet` | none (already releases held buttons in `release_all()` on disconnect / `4002`) |
> | Fullscreen + zoom (M7.2) | buttons in `MediaSheet`, sent as existing `key` messages | step A: none; step B (optional): new `video` command that focuses the player window first |
> | Gesture settings (M7.3) | new `GestureSettingsScreen`, mapping table in `SettingsStore`, dispatcher in `RemoteViewModel` | none (actions reuse existing messages) |
>
> **Order:** M7.1 is a bug fix in Android code only and touches nothing Phase 5 touches, so it can run **before or in parallel with M5.1**. M7.2 step A is small and independent. M7.3 builds on M7.1 (same state machine) and should come after it. Run the Phase 4 real-hardware checklist on the TV setup for each milestone.

### Investigation: why double-tap-and-drag misbehaves today

`GestureProcessor.kt` (v0.1.5) does recognise *tap, then touch again within 280 ms and move ≥ 1.5 mm* and sends `mouse_button(left, down)`. It still feels broken because:

1. **The first tap is sent as a click immediately.** The sequence Windows receives is `click(left)` → `mouse_button(left, down)` at the same spot within the double-click time (500 ms). Windows treats that as a **double-click followed by a drag**: on a window title bar the double-click maximizes/restores the window (so the drag "jumps" or snaps instead of moving the window), on desktop icons and in Explorer it **opens the item**, in text it selects whole words. Real Windows precision touchpads avoid this by **holding back the first tap's click** until it is clear no second touch follows.
2. **Very tight timing.** A tap counts only if it is shorter than 180 ms; the second touch must start within 280 ms of the lift and within 3.5 mm of the first tap. A relaxed couch tap (~200 ms) or a second touch slightly off-spot silently falls back to plain cursor movement.
3. **No drag lock.** Lifting the finger always sends `mouse_button(left, up)`, so a long drag across a 4K TV must be done in one continuous swipe.

### Milestone M7.1: Reliable Tap-and-Drag + Drag Lock (Android only)

* **Objective:** Make double-tap-and-drag behave like a laptop touchpad and add an optional **drag lock**: the button stays pressed after lifting the finger until the next tap, so windows and sliders can be dragged across the TV in several strokes.
* **Scope:**
  * **Deferred tap click:** after a 1-finger tap, wait up to the double-tap window before sending `click(left)`. If no second touch arrives, send the click (via a tick job, like the existing long-press job). If a second touch arrives and moves, send only `mouse_button(left, down)` (no click first). If the second touch is a quick tap, send `click(left, count=2)` (the wire already allows `count: 2`). Cost: ~250 ms extra latency on single clicks; only paid while tap-and-drag is enabled (setting off = today's instant click, no tap-drag).
  * **Relaxed, tunable thresholds:** tap max 180 → ~220 ms, double-tap window 280 → ~300 ms measured from lift, second-touch radius 3.5 → ~8 mm. Expose "Tap speed" and "Double-tap window" in settings (M7.3 can move them to the gesture screen).
  * **Drag lock (setting, default off):** in a tap-drag (and optionally long-press drag) lifting the finger does **not** release; the touchpad shows a "Dragging - tap to drop" banner and the drag haptic. A 1-finger move continues the drag; a **tap** sends `mouse_button(left, up)`; a 2-finger tap also drops (never right-clicks while locked).
  * **Safety (zero stuck input):** release on `onCancel()` (pointer-input restart, app to background, sheet opened over the touchpad), on disconnect (backend `release_all()` already covers the PC side), and after an inactivity timeout (default 5 s without touch, setting 2-30 s) with a haptic + banner fade.
* **Expected Deliverables:** `ui/touchpad/GestureProcessor.kt` (new states `TAP_PENDING`, `DRAG_LOCKED`; pending-click and lock-timeout ticks), `ui/touchpad/TouchpadScreen.kt` (tick jobs, banner), `data/SettingsStore.kt` (`tap_drag_enabled` default `true`, `drag_lock_enabled` default `false`, `drag_lock_timeout_s`, timing keys), `ui/connection/SettingsSheet.kt` (toggles), `docs/frontend/touchpad.md`.
* **Dependencies:** none (v0.1.5).
* **Acceptance Criteria:**
  * Double-tap-and-drag on a window title bar moves the window without maximizing it; on a desktop icon it moves the icon without opening it.
  * With drag lock on, a window can be dragged from one TV edge to the other in 3 strokes and dropped by a tap; leaving the app or 5 s idle always releases the button.
  * Single tap still clicks, double tap still double-clicks (e.g. opens a file); with tap-and-drag off, clicks are instant as in v0.1.5.
* **Required Tests:** `GestureProcessorTest.kt`: deferred click fires after the window, no `click` before a tap-drag `down`, quick double tap -> `click(count=2)`, drag lock continue / tap-to-drop / 2-finger-tap-drop / timeout / `onCancel` release, relaxed thresholds; update the existing double-tap-drag tests that expect an immediate click.

### Milestone M7.2: Video Fullscreen & Zoom from the Phone

* **Objective:** Fullscreen on/off and video zoom in/out from the phone, without aiming the cursor at the player's buttons.
* **Investigation:** Windows media sessions (`media_session`, SMTC) only offer play/pause/seek/next; there is **no fullscreen or zoom** in that API. The reliable way is the player's own keyboard shortcuts, which PcRemote can already send with `key`:
  * Fullscreen toggle: `F` (YouTube, Netflix, Prime Video, Twitch, Vimeo, DriveCinema, VLC and mpv), exit: `Esc` (all browsers and players). `F11` is the *browser* fullscreen, not the video's, so it is not used.
  * Zoom: there is no common "video zoom" key in web players. **Decided by Boss 2026-12-20: Windows Magnifier** `Win` + `plus` / `Win` + `minus` / `Win` + `Esc` (zooms the real picture around the cursor, also in fullscreen video). Browser page zoom (`Ctrl` + `plus` / `minus` / `0`) was rejected as default because it does nothing in fullscreen video; it stays available through the configurable key mapping.
  * Limit: keys go to the **foreground** window and its **active tab**; the browser media session can follow a background tab. This is fine for the couch case (the video is on screen), and the sheet shows a hint "Click the video once if nothing happens".
* **Step A (Android only, no wire change):** a "Video" row in `MediaSheet` (and as dock long-press shortcuts): **Fullscreen**, **Exit**, **Zoom -**, **Zoom +**, **Zoom off** (Magnifier), sending `key` messages. Keys are editable in settings (per-action key + modifiers, from the existing `KEYS` set), so players with other shortcuts (e.g. VLC aspect/crop `A`/`C`, a player's own `+`/`-`) can be mapped.
* **Step B (optional, backend):** new client -> server `video {action: "fullscreen" | "exit_fullscreen" | "zoom_in" | "zoom_out" | "zoom_reset", session?}` that first brings the window of the media session's app (`media_state` id -> process -> top-level window) to the foreground, then sends the configured keys. Only if step A misses too often because the video window is not focused. Needs `CONTEXT.md` §6 + §10 (additive), `docs/backend/media.md`, a config key for key profiles, and Windows foreground-lock handling (`AllowSetForegroundWindow` / the existing injected-input path); mocked in `pytest`.
* **Dependencies:** none for step A; step B after M5.1 merges (both touch `protocol.py`/`server.py`).
* **Acceptance Criteria:** YouTube and DriveCinema in Brave on the TV enter and exit fullscreen from the phone; Magnifier zoom +/-/off works over a fullscreen video; remapped keys are persisted.
* **Required Tests:** Android ViewModel tests (button -> expected `KeyMessage`, custom mapping persisted); step B: protocol parse/serialize tests, mocked window-focus + key sequence tests, old clients unaffected.

### Milestone M7.3: Gesture Settings Screen (Android only)

* **Objective:** A dedicated **Gesture settings** screen where the user picks the action for each gesture and tunes timing.
* **Recommended depth: predefined gestures, freely assignable actions.** The app keeps a fixed list of gestures it can recognise reliably; the user chooses what each one does. Free-form "draw your own gesture" recognition is **not recommended**: on a touchpad every touch is also cursor movement, so a shape recognizer adds delay to every swipe and causes accidental triggers, and it needs a recording/training UI plus a much larger test matrix. **Decided by Boss 2026-12-20: fixed gestures, any action** (no custom drawn gestures).
* **Gestures (fixed list):** 1-finger tap, 1-finger double tap, 1-finger long press, 2-finger tap, 2-finger double tap, 3-finger tap, 3-finger swipe up/down/left/right, 2-finger pinch in/out, edge swipe from left/right. Cursor move, 2-finger scroll and tap-and-drag stay fixed (they are the touchpad itself); 3-finger and pinch recognition are new in `GestureProcessor` and must not delay 1-/2-finger gestures.
* **Actions (pick list):** None, Left/Right/Middle click, Double click, Toggle drag lock, Open keyboard, Media (play/pause, next, previous, -15 s/+15 s via `media_session`, volume up/down/mute), Video fullscreen / exit / zoom +/- (M7.2), Windows shortcuts (Alt+Tab, Win+Tab task view, Win+D show desktop, Alt+F4, browser back/forward, new tab, close tab), and **Custom shortcut**: any key from `KEYS` + modifiers, recorded in a small picker. Defaults reproduce today's behaviour (tap = left click, 2-finger tap = right click, the rest None or sensible presets such as 3-finger swipe left/right = browser back/forward, 3-finger swipe down = Win+D).
* **Expected Deliverables:** `ui/gestures/GestureSettingsScreen.kt` (list of gestures, action picker, timing sliders from M7.1, "Reset to defaults"), `data/GestureBindings.kt` (enum `Gesture`, sealed `GestureAction`, JSON in one `SettingsStore` string key with a version field; unknown entries fall back to defaults), `GestureProcessor.kt` (emits abstract `GestureEvent.Recognized(gesture)` for mappable gestures instead of hard-wired clicks), `RemoteViewModel.kt` (maps gesture -> action -> existing `ClientMessage`s; shortcuts sent atomically as one `key` message), `SettingsSheet.kt` (entry "Gestures..."), `docs/frontend/touchpad.md` + `docs/frontend/keyboard-and-ui.md`.
* **Dependencies:** M7.1 (shared state machine); M7.2 step A for the video actions.
* **Acceptance Criteria:** remapping 2-finger tap to middle click and 3-finger swipe down to Win+D works live without reconnecting; settings survive app restart and upgrades; defaults behave exactly like M7.1; an unrecognised 3-finger touch never moves the cursor or leaves a button held.
* **Required Tests:** `GestureProcessorTest.kt` for 3-finger tap/swipe and pinch vs 2-finger scroll disambiguation, binding JSON round-trip + corrupt/old-version fallback, ViewModel tests (each action type -> expected messages), Compose UI test for picking an action.
