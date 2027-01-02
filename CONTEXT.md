# CONTEXT.md — Technical Reference & Communication Contract

## 1. Project Goals & Scope

**PcRemote** is a lightweight, personal Android-to-Windows wireless touchpad and keyboard designed specifically for controlling a Windows PC connected to a living-room television from a couch over home Wi-Fi.

### Core Priorities
1. **Simplicity:** Minimal dependencies, single-user home LAN focus, zero cloud/account/database bloat.
2. **Responsiveness:** Smooth 60–120 Hz cursor tracking with `TCP_NODELAY` WebSocket transport and sub-pixel movement precision.
3. **Adaptive Pointer Feel:** Velocity-based 3-zone pointer ballistics enabling both effortless cross-TV cursor sweeps and micro-precision targeting of small browser UI controls.
4. **Couch Ergonomics:** Full-screen dark-themed touchpad (~80–85% of screen), thumb-friendly quick controls (volume, mute, scroll, browser back/forward), and frictionless native Android keyboard input.
5. **Clean Agent Handoff:** Strict wire contract between the Windows Python backend (implemented first by **Claude**) and the Android Jetpack Compose client (implemented second by **Gemini**).

### Explicit Non-Goals (Out of Scope)
Screen mirroring, remote desktop streaming, IR/NFC controls, voice commands, cloud servers, user accounts, multi-OS backend support, plugin/Lua engines, specialized app remotes, TLS certificate infrastructure, and complex configuration screens.

---

## 2. Competitor Research Summary & Design Takeaways

Research into public documentation, source repositories, CVE advisories, and user forums yielded the following evidence-based lessons:

| Solution | Architecture | Confirmed Issues / CVEs | Reported User Complaints | UX Limitations & Bloat | How PcRemote Improves |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Unified Remote** | C++ Windows server, embedded Lua scripting engine, TCP/UDP `9512`, UDP discovery `9511`, HTTP web UI `9510`, optional custom input driver. | **CVE-2023-52252**: Wildcard CORS on port `9510` + Lua upload enabled unauthenticated RCE via browser visits. | Idle disconnects after PC sleep; cursor stutter/conflicts from the custom Windows input driver; firewall dropouts. | 90+ Lua remotes, cloud accounts, IR/NFC/WoL, cluttered menus, paywalled controls. | No scripting engine, no custom kernel/input driver (pure Win32 `SendInput`), reject browser `Origin` headers, single focused touchpad UI. |
| **KDE Connect** | Qt/C++ daemon on Windows (`windowsremoteinput.cpp` -> `SendInput`), Kotlin Android app, JSON packets over TLS TCP (`1714–1764`), UDP `1716`. | Stuck modifier keys (`Ctrl`/`Alt`/`Shift`) when state packets drop (`kdeconnect.mousepad.request`); DPI scaling cursor jumps on Windows. | Heavy ~150–300 MB Qt dependency footprint on Windows; wide 50-port firewall range; background sleep drops. | Multi-purpose sync suite (SMS, clipboard, file share, notifications) burying the touchpad 3 taps deep. | Single TCP port (`9876`) + 1 UDP port (`9877`); atomic `key`+`modifiers` packets + mandatory disconnect state release; opens directly into touchpad. |
| **Remote Mouse** | Proprietary Windows service + mobile client over TCP/UDP. | **CVE-2021-27573** ("Mouse Trap" unauthenticated UDP RCE/keystroke injection); **CVE-2021-35448** & **CVE-2021-47792** (Windows service LPE). | Aggressive paywalls/subscriptions gating landscape mode, media keys, and function keys; pop-up ads. | Runs as an elevated `SYSTEM` service unnecessarily, widening attack/privilege impact. | Runs as standard user process (no `SYSTEM` service), simple optional 4-digit home PIN, zero ads/paywalls. |
| **Unrud / remote-touchpad** | Go server (`SendInput`) + mobile web browser PWA over single WebSocket (`m dx,dy` stream). | None major; clean lightweight reference showing single-WebSocket viability. | Linear `MoveSpeed` multiplier feels either sluggish on long 4K sweeps or twitchy on tiny buttons. | Mobile browsers hijack edge swipes (Android Back / pull-to-refresh) and lack crisp native haptics. | Native Jetpack Compose app with `systemGestureExclusion`, native haptics, and 3-zone physical `mm/s` adaptive ballistics. |

---

## 3. Finalized Architecture

```mermaid
flowchart LR
    subgraph Android["Android Client (Kotlin + Jetpack Compose)"]
        Touch["Touchpad Gesture Tracker<br/>(Historical samples, px -> mm)"]
        Controls["Quick Controls &<br/>Native IME Keyboard"]
        WSClient["OkHttp WebSocket Client<br/>+ UDP Broadcast Discovery"]
        Touch --> WSClient
        Controls --> WSClient
    end

    subgraph Network["Local Home Wi-Fi LAN"]
        UDP["UDP Port 9877<br/>(Subnet Broadcast -> Unicast Reply)"]
        WS["WebSocket ws://IP:9876/ws<br/>(JSON frames, TCP_NODELAY=1)"]
    end

    subgraph Windows["Windows Backend (Python 3.11+)"]
        Disc["Asyncio UDP Discovery Responder"]
        WSServer["websockets Asyncio Server<br/>(PIN Auth, Clean Takeover, Health)"]
        Ballistics["3-Zone Pointer Ballistics<br/>(mm/s velocity + sub-pixel accumulator)"]
        Input["Win32 ctypes SendInput<br/>(Per-Monitor DPI V2, Unicode, Wheel)"]
        Disc <--> UDP
        WS <--> WSServer
        WSServer --> Ballistics
        Ballistics --> Input
        WSServer --> Input
    end

    WSClient <--> UDP
    WSClient <--> WS
```

---

## 4. Technology Decisions & Rationale

### Windows Backend (Claude — Phase 2)
* **Python 3.11+ with `websockets >= 14.0` (`websockets.asyncio.server`)**: Single required third-party networking package. At 60–120 Hz, JSON parsing + `ctypes` dispatch takes ~0.15 ms per frame (< 2% of a 60 Hz frame budget).
* **Direct `ctypes` Win32 `SendInput` (`user32.dll`)**: Zero external input libraries. **Do not use `pyautogui` or `pynput`** (`pyautogui` injects a default 100 ms sleep per call and lacks clean high-resolution wheel and surrogate-pair Unicode control).
* **`TCP_NODELAY = 1` on every WebSocket client socket**: Mandatory. Prevents Nagle's algorithm + Windows TCP Delayed ACK from adding 40–200 ms stutter spikes to small 45-byte movement frames.
* **UDP Subnet Broadcast + Unicast Reply (Port `9877`, Python `asyncio.DatagramProtocol`)**: Chosen over mDNS (`zeroconf` + Android `NsdManager`). Requires **zero** external packages, avoids Android `MulticastLock` / OEM `NsdManager` resolution bugs, and inherently solves multi-NIC routing on Windows hosts running WSL, Hyper-V, Docker, or VPN virtual adapters (Android reads the routable LAN IP directly from the incoming unicast UDP reply packet).
* **Lightweight Home Authentication**: Plain `ws://` (no self-signed TLS/certificate pinning overhead on a private home WPA2/WPA3 network) with an optional 4-digit PIN (generated once into `config.json`, entered once on the phone and cached thereafter, disableable via `"auth_enabled": false` or `--no-pin`) plus HTTP `Origin` header rejection to block browser tab Cross-Site WebSocket Hijacking.
* **Optional System Tray (`pystray` + `Pillow`)**: Kept strictly optional behind `--tray` so core server tests and console execution require only `websockets`.
* **Desktop window (`customtkinter`, `[gui]` extra)**: Default for `PcRemote.exe`; closing the window hides it to the tray while the server keeps running. Lazily imported; `python -m pcremote` stays console-only unless `--gui`.

### Android Client (Gemini — Phase 3)
* **Kotlin + Jetpack Compose (Material 3)**: Declarative UI, dark OLED/TV-room palette by default, `Modifier.pointerInput` with `PointerInputChange.historical` sub-frame touch access, and `Modifier.systemGestureExclusion()` on touchpad edges.
* **OkHttp (`4.12+`) WebSocket + `kotlinx.serialization-json`**: Lightweight, battle-tested WebSocket client with native `pingInterval` keepalive and fast reflection-free JSON serialization.
* **Jetpack DataStore (or `SharedPreferences`)**: Stores last connected host IP/port, saved 4-digit PIN, pointer sensitivity, scroll speed, natural-scroll preference, and haptics toggle. No SQLite/Room database needed.

---

## 5. Important Implementation Decisions

### 5.1 Solving Win32 `SendInput` Double-Acceleration (`absolute_delta` Mode)
Per Microsoft `MOUSEINPUT` documentation, calling `SendInput` with relative `MOUSEEVENTF_MOVE` passes deltas through Windows' OS pointer ballistics (*"Enhance pointer precision"*, enabled by default on Windows 10/11), multiplying deltas above 6 or 10 units by 2x or 4x. Combining OS threshold jumps with our own adaptive curve causes erratic cursor leaps.

**Solution:**
1. Call `SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)` (`-4`) at backend startup.
2. Compute accelerated movement `(dx_px, dy_px)` in floating-point physical pixels and accumulate fractional remainders (`rem_x`, `rem_y`) so slow `< 1 px/frame` movements glide smoothly without integer truncation loss.
3. Read current physical cursor coordinates via `GetCursorPos(&pt)` (allowing seamless simultaneous use of a physical desktop mouse), add integer `(step_x, step_y)`, clamp to the virtual desktop (`SM_XVIRTUALSCREEN`, `SM_YVIRTUALSCREEN`, `SM_CXVIRTUALSCREEN`, `SM_CYVIRTUALSCREEN`), and inject `SendInput` with `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK` using pixel-center normalization:
   ```python
   norm_x = ((target_x - v_left) * 65536 + 32768) // v_width
   norm_y = ((target_y - v_top) * 65536 + 32768) // v_height
   ```
4. Expose `"mouse_mode": "absolute_delta"` (default) and `"relative_raw"` (optional fallback using plain `MOUSEEVENTF_MOVE`) in `config.json`.

### 5.2 Hybrid Split for Adaptive Pointer Sensitivity (3-Zone Ballistics)
* **Android measures physical distance & hardware time:** Android converts raw touch pixels into physical **millimeters** (`dx_mm = dx_px / xdpi * 25.4`, `dy_mm = dy_px / ydpi * 25.4`) and computes `dt_ms` from hardware touch timestamps (`PointerInputChange.uptimeMillis`, not wall-clock arrival time), batching samples once per display frame (~8–16 ms, 60–120 Hz). This eliminates phone PPI differences and Wi-Fi packet-burst velocity distortion.
* **Windows computes velocity gain and DPI scaling.** Windows computes instantaneous physical speed $v_{\text{raw}} = \frac{\sqrt{dx^2 + dy^2}}{dt / 1000}$ in **mm/s**, smooths it with an exponential moving average ($\alpha = 0.5$, reset when $dt \ge 80\text{ ms}$ or direction changes by $> 90^\circ$), and evaluates a continuous three-zone gain curve. The base gains below are in logical px/mm before applying display scale and session sensitivity.
  1. **Zone 1 — Micro-Precision ($v < 12\text{ mm/s}$):** Flat low gain $G_{\text{min}} = 1.2\text{ px/mm}$ for effortless sub-pixel targeting of tiny buttons.
  2. **Zone 2 — Smooth Browsing Ramp ($12 \le v < 140\text{ mm/s}$):**
     $$G(v) = G_{\text{min}} + (G_{\text{max}} - G_{\text{min}}) \cdot \left(\frac{v - 12}{140 - 12}\right)^{1.15}$$
  3. **Zone 3 — Fast traversal ceiling ($v \ge 140\text{ mm/s}$).** Capped at $G_{\text{max}} = 14.0\text{ px/mm}$. A 40 mm flick entirely at the ceiling gives 560 logical pixels at default sensitivity.

### 5.3 Critical Evaluation of UI Automation (UIA) Precision Assistance
* **Shipped behavior.** M2.8 was skipped. `precision_assist_enabled` is reserved and has no effect. `PointerBallistics` uses finger speed only, with the low-gain zone for fine aiming. See the [precision measurements](docs/feature-refinement.md).
* **Finding:** Calling `IUIAutomation::ElementFromPoint` against Chromium browsers (Chrome, Edge) triggers Chromium's Full Accessibility Mode (`AXMode`), forcing continuous DOM tree serialization and IPC flushing on dynamic pages like YouTube, while completely missing `<canvas>` and custom video player controls. Furthermore, cursor coordinate *snapping* creates frustrating gravity wells around adjacent links, tabs, and search fields, and topmost transparent HWND overlays flicker over fullscreen video.
* **Decision:** **Do not implement cursor snapping or visual highlight overlays.** Zone 1 of the adaptive ballistics curve provides universal, zero-latency precision across all apps. If Phase 2 Milestone M2.8 (Optional Precision Assistance) is included, it must be **disabled by default (`"precision_assist_enabled": false`)**, execute strictly asynchronously on an isolated STA background thread at $\le 10\text{ Hz}$ only when $v < 25\text{ mm/s}$, and apply subtle **gain dampening** (`0.55x` sticky-target friction over small $\le 40\times 40\text{ logical px}$ buttons/links, excluding text inputs) rather than cursor warping.

### 5.4 Android Native Soft Keyboard Strategy (Dual-Mode Input)
Android soft keyboards (Gboard, Samsung Keyboard) use `InputConnection` composing spans rather than raw `KeyEvent`s, and predictive backspace sequences break browser address-bar inline autocomplete. The Keyboard Overlay therefore provides:
1. **Default Smart Text Bar (Swipe / Voice / Autocorrect friendly):** Focused native `OutlinedTextField` where the user types or voice-dictates full queries on the phone and taps Gboard's `Send`/`Enter` action -> dispatches one atomic `text` message (+ optional `key: "enter"`).
2. **Live Keystroke Toggle:** Switches to an auto-correct-disabled sentinel buffer that immediately streams single typed characters (`text`) and `Backspace` (`key: "backspace"`) as pressed.
3. **Shortcut & Special Keys Strip:** Direct one-tap pills above the IME for `Esc`, `Tab`, `Backspace` (hold-repeat), `Enter`, Arrows, `Space`, `F` (fullscreen), `Ctrl+T`, `Ctrl+W`, and `Ctrl+L`.

### 5.5 Clean Session Takeover, Two Phones & Mandatory Disconnect Cleanup
* **Clean Takeover:** Because a phone waking from sleep or switching 2.4/5 GHz Wi-Fi bands often reconnects before the prior TCP socket times out, a newly authenticated WebSocket connection **replaces** any existing active session (closing the old socket with WebSocket close code `4002` `"REPLACED_BY_NEW_SESSION"`).
* **Mandatory Input Reset:** Whenever a session ends or is replaced (`finally:` block), the backend **must** release any currently depressed mouse buttons (`left`, `right`, `middle`) and reset ballistics state so Windows never suffers a stuck drag or stuck key.
* **Two phones, one at a time** *(M9.8, off by default)*: with `two_phones_enabled` and the PIN on, two phones on the home network that both know how to take turns stay connected together. Only one of them controls the PC at any moment (§6.4 item 22). Everything else keeps the takeover above.

---

## 6. Wire Protocol & Backend/UI Contract (v1)

All messages are UTF-8 JSON objects containing a top-level `"type"` string (`snake_case` keys throughout).

### 6.1 Discovery Protocol (UDP Port `9877`)
* **Client Broadcast Probe** (sent to active Wi-Fi subnet broadcast address, e.g. `192.168.1.255:9877`, and `255.255.255.255:9877`):
  ```json
  {
    "type": "discover",
    "app": "pcremote",
    "version": 1
  }
  ```
* **Server Unicast Reply** (sent directly to sender `(ip, port)`):
  ```json
  {
    "type": "announce",
    "app": "pcremote",
    "version": 1,
    "hostname": "LIVINGROOM-PC",
    "ws_port": 9876,
    "auth_required": true
  }
  ```

### 6.2 HTTP Health Endpoint & WebSocket Endpoint (TCP Port `9876`)
* **Health Check:** `GET http://<ip>:9876/health` -> `200 OK` (`application/json`):
  ```json
  {
    "status": "ok",
    "app": "pcremote",
    "version": 1,
    "hostname": "LIVINGROOM-PC"
  }
  ```
* **WebSocket Endpoint:** `ws://<ip>:9876/ws`
  * Clients outside the local network get `403 Forbidden`, on `/health` as well.
  * **Remote route** *(M8.3)*: a connection is remote when the client's or the PC's own address is in `100.64.0.0/10` (Tailscale's range, also as IPv4-in-IPv6). It gets `403` unless the PC's owner allowed remote access, the PIN is on, the client is exactly the approved address and the PC was reached at exactly the approved address. Tailscale's IPv6 range (`fd7a:115c:a1e0::/48`), Teredo, 6to4 and local NAT64 addresses always get `403`. The server decides from the socket. A client cannot say which route it uses. A client must not retry a `403` on this route by itself. UDP discovery never answers on it.
  * Requests containing an HTTP `Origin` header are rejected during handshake with `403 Forbidden`.
  * Server sets `TCP_NODELAY = 1` on the accepted TCP socket.
  * Protocol-level WebSocket Ping/Pong keepalive runs every `15s` (`10s` timeout).

### 6.3 Connection & Authentication Lifecycle

Optional `clipboard_text: true` on `auth_ok` advertises one-shot transfer only for an actually PIN-authenticated session with PC opt-in (`clipboard_enabled`, default false) and an available provider. Missing means unavailable. Recheck permission per action. Over the remote route it also needs `remote_clipboard_enabled`. No probes, retries, automatic sync or paste. Trusted Wi-Fi only. The PIN does not encrypt traffic. OS history can retain replaced text.


1. **`hello` (Server -> Client, sent immediately on connect):**
   ```json
   {
     "type": "hello",
     "version": 1,
     "hostname": "LIVINGROOM-PC",
     "auth_required": true
   }
   ```
   *(If `auth_required` is `false`, the server immediately follows `hello` with `auth_ok` and accepts input commands right away.)*

2. **`auth` (Client -> Server, required within 10s when `auth_required` is `true`):**
   ```json
   {
     "type": "auth",
     "pin": "4829",
     "client_name": "Pixel 9"
   }
   ```
   Optional `share_id` *(M9.8)*, `[A-Za-z0-9-]{8,64}`: the phone knows how to take turns with another one (§6.4 item 22). It is random, made new with every start of the app and never saved. It only says which connections belong to the same running app. It is not a login: the PIN is still checked first. Older PCs ignore it. A malformed one is `INVALID_PAYLOAD`.

3. **`auth_ok` (Server -> Client):**
   ```json
   {
     "type": "auth_ok",
     "session_id": "f47ac10b"
   }
   ```
   Optional `power` *(M7.12)*: the power actions this PC offers, e.g. `["lock","sleep","restart","shutdown"]` (§6.4 item 17). Missing on older PCs and when the PC offers none; clients then show no Power button. Ignore unknown names.
   Optional `timer` *(M8.5)*: the actions the PC's sleep timer offers this connection, e.g. `["sleep","shutdown","hibernate"]` (§6.4 item 18). `[]` means that the PC has the timer but doesn't allow it now. Missing on older PCs and over the remote route; clients then show no timer. Ignore unknown names.
   Optional `apps` *(M8.6, boolean)*: `true`: this phone may open the apps that the owner approved (§6.4 item 19). `false`: the PC can do it, but doesn't allow it now. Missing on older PCs, and over the remote route unless it is allowed there; clients then show no apps.
   Optional `display_setup` *(M8.7, only `true`)*: the PC lists connected displays that are off and keeps display profiles (§6.4 item 20). Missing on older PCs, over the remote route and when the PC can't do it; clients then show neither.
   Optional `windows` *(M8.9, only `true`)*: the PC says which window is in front and can move it to a display (§6.4 item 21). Optional `cursor` *(M8.9, only `true`)*: it can say where the cursor is. Both are missing on older PCs and over the remote route; clients then show neither.
   Optional `window_list` *(M9.1, boolean)*: `true`: this phone may read the list of open windows (§6.4 item 23). `false`: the PC can do it, but doesn't allow it now. Missing on older PCs, over the remote route and when the PC can't do it; clients then show only what `windows` offers. It is a permission to look and nothing else: acting on a listed window has a field of its own, and no client may conclude it from this one.
   Optional `window_actions` *(M9.2, boolean)*: `true` permits the listed actions (§6.4 item 24), including size and close from M9.3 when offered. `false` means the PC supports actions but doesn't allow them now. Missing on older PCs, over the remote route and when the PC can't do it. `window_list.can_act` reports later changes.
   Optional `turns` *(M9.8)*, e.g. `{"state":"free","turn":7}`: this connection takes turns with another phone. Same fields as `control` (§6.5 item 13). Missing whenever the old takeover applies: older PCs, the switch or the PIN off, the remote route, no `share_id`.
   *(On wrong PIN: server delays 500 ms, sends `error` with `"code": "AUTH_FAILED"`, and closes with WebSocket code `4001` after 3 failed attempts or auth timeout. Wrong PINs are also counted across connections: an address that must wait gets the same code, a `message` with the remaining seconds, and `4001`, even for the right PIN.)*

### 6.4 Client -> Server Input & Control Messages

**Clipboard requests.** Use explicit actions only. Use a fresh `request_id` matching `[A-Za-z0-9-]{1,64}`. Normalize CRLF/CR to LF and preserve other whitespace. Accept 1–4096 Unicode scalar values, excluding NUL and unpaired surrogates. Never truncate.

```json
{"type":"clipboard_set","request_id":"r1","text":"árvíz 🎬"}
{"type":"clipboard_get","request_id":"r2"}
```


1. **Relative Pointer Move (`move`)**
   * `dx`, `dy`: `float`, finger movement in **millimeters** (`+dx` = right, `+dy` = down).
   * `dt`: `int`, elapsed hardware touch duration in **milliseconds** (clamped by server to `[1, 100]`). Once moving, include elapsed time from suppressed stationary frames on the same contact. A fresh contact starts its own clock.
   ```json
   {
     "type": "move",
     "dx": 1.85,
     "dy": -0.62,
     "dt": 8
   }
   ```

2. **Mouse Click (`click`)**
   * `button`: `"left" | "right" | "middle"`
   * `count`: `1 | 2` (optional, default `1`)
   ```json
   {
     "type": "click",
     "button": "left",
     "count": 1
   }
   ```

3. **Mouse Button Press/Release for Dragging (`mouse_button`)**
   * `button`: `"left" | "right" | "middle"`
   * `action`: `"down" | "up"`
   ```json
   {
     "type": "mouse_button",
     "button": "left",
     "action": "down"
   }
   ```

4. **Two-Finger & Button Scroll (`scroll`)**
   * `dx`, `dy`: `float`, wheel notch units where `1.0` = `120` Win32 `WHEEL_DELTA` (fractional values like `0.25` -> `30` supported for smooth high-resolution scrolling).
   * **Wire Sign Convention:**
     * `dy > 0`: Scroll **UP** (toward top of document; positive `MOUSEEVENTF_WHEEL`).
     * `dy < 0`: Scroll **DOWN** (toward bottom of document; negative `MOUSEEVENTF_WHEEL`).
     * `dx > 0`: Scroll **RIGHT** (positive `MOUSEEVENTF_HWHEEL`).
     * `dx < 0`: Scroll **LEFT** (negative `MOUSEEVENTF_HWHEEL`).
   ```json
   {
     "type": "scroll",
     "dx": 0.0,
     "dy": -0.35
   }
   ```

5. **Unicode Text Injection (`text`)**
   * `text`: UTF-8 string (`1..1024` chars), injected on Windows via `KEYEVENTF_UNICODE` (including UTF-16 surrogate pairs for emojis/symbols).
   ```json
   {
     "type": "text",
     "text": "sci-fi movies 4k"
   }
   ```

6. **Special Key & Keyboard Shortcut (`key`)**
   * Atomic tap: presses `modifiers` down in order, taps `key` down/up, releases `modifiers` in reverse order.
   * `key` allowed values:
     * Editing/Nav: `"enter"`, `"escape"`, `"backspace"`, `"delete"`, `"tab"`, `"space"`, `"up"`, `"down"`, `"left"`, `"right"`, `"home"`, `"end"`, `"page_up"`, `"page_down"`
     * System/Browser: `"browser_back"`, `"browser_forward"`, `"win"`, `"f1"`..`"f12"`
     * Alphanumeric/Symbol (for shortcuts): `"a"`..`"z"`, `"0"`..`"9"`, `"plus"`, `"minus"`
   * `modifiers`: array of `"ctrl" | "shift" | "alt" | "win"` (optional, default `[]`).
   ```json
   {
     "type": "key",
     "key": "t",
     "modifiers": ["ctrl"]
   }
   ```

7. **Volume & Media Control (`media`)**
   * `action`: `"volume_up" | "volume_down" | "volume_mute" | "play_pause" | "next_track" | "prev_track"`
   ```json
   {
     "type": "media",
     "action": "volume_up"
   }
   ```

8. **Session Configuration (`config`)**
   * `sensitivity`: `float` in `[0.25, 4.0]` (default `1.0`), scales the output gain of the pointer ballistics curve without distorting input `mm/s` zone thresholds.
   * `keyboard_popup_mode` *(M5.1, optional)*: `"disabled" | "manual" | "smart"`, the phone's Auto Keyboard setting (see §6.5 item 4). The session uses the stricter of this and the PC's `keyboard_popup_mode` config key; unset = the PC's value. Resets with the session. Servers before M5.1 ignore the field.
   * Each field is optional, but at least one must be present (`null` counts as absent); a missing field keeps its current value. The Android app always sends both.
   ```json
   {
     "type": "config",
     "sensitivity": 1.25,
     "keyboard_popup_mode": "smart"
   }
   ```

9. **Application Latency Ping (`ping`)**
   ```json
   {
     "type": "ping",
     "ts": 1734601234567
   }
   ```

10. **Media Session Control (`media_session`)** *(added after v0.1.2; optional, backward compatible)*

   Automatic media routing prefers playing or paused sessions on the cursor monitor, then uses the existing playback/current-session order. Explicit selection wins. On `media_session` and `set_app_volume`, optional boolean `follow_cursor` (default false) asks Windows to recompute the target at command time. The supplied session remains the fallback for older servers. With multiple sources and targeted fullscreen support, Media uses targeted fullscreen automatically.

   A playing or paused session may advertise `"can_jump":true` when Windows can identify its monitor. Send `{"type":"media_session","action":"jump","session":"chrome.exe"}` (optionally with `"follow_cursor": true` from the primary Jump button). The ID is required. With `follow_cursor: false` (default), Windows resolves that exact ID again and jumps to that display’s center, retaining a lock only on the destination. With `follow_cursor: true`, Windows picks the best eligible locatable session (preferring the cursor's display) and falls back to `session` only if none is under the cursor. Windows also restores minimized windows, attempts foreground activation, and on explicit jump may activate a unique matching background browser tab. Success returns `displays` with optional `jump_detail`. A stale or unresolved choice returns `media_state` with `result: "jump_failed"` without selecting a substitute.

   * Controls an app's media session through Windows' System Media Transport Controls (the same list the Windows media flyout shows): the app itself plays/pauses/seeks, so a browser video stays in its tab, needs no fullscreen, no window focus and no keystrokes. A browser is **one** session that follows its most recently playing tab.
   * `action`: `"query" | "jump" | "play_pause" | "play" | "pause" | "next" | "previous" | "seek"`. When the server advertises `can_target_fullscreen: true`, `"toggle_fullscreen"` and `"exit_fullscreen"` are also available. They require an explicit session ID and use that exact player unless `follow_cursor` is true. Windows matches the selected media title and browser to a unique visible window, brings it forward on its current display and acts only while that same window is foreground. `exit_fullscreen` sends Esc. `toggle_fullscreen` sends Esc if the window is already fullscreen. Otherwise, in a Chromium browser, it presses the player’s own fullscreen button through UI Automation, or sends F if there is none, and checks the result (at most 6 s). In other browsers it sends F. The pointer may move onto the player for a moment to bring up its controls, then goes back. A background tab, ambiguous title or denied activation can prevent the action.
   * `session`: optional string (`1..256` chars), an `id` from the last `media_state`. A missing or null ID uses automatic routing as described above. If an explicit playback ID disappears with `follow_cursor: false`, return `no_session`. The updated list may show another player without operating it.
   * `offset`: `float` seconds, required for `seek` (relative jump, non-zero, `|offset| <= 86400`, was 3600 before M7.11; `-15` = back 15 s), ignored otherwise.
   * Except for successful jumps, the server answers with `media_state` (§6.5 item 5), after a command ~0.35 s later so the new state is visible. A `query` arriving while another is still running is dropped. Android polls `query` (~1.5 s) while connected in the foreground to keep touchpad playback controls and the Media card current.
   ```json
   {
     "type": "media_session",
     "action": "seek",
     "session": "chrome.exe",
     "offset": -15
   }
   ```

   **Browser tabs with sound** *(M7.9; optional, only when `media_state` carries `can_list_tabs: true`; an older server rejects both actions with `INVALID_PAYLOAD`)*

   ```json
   {"type": "media_session", "action": "list_tabs"}
   {"type": "media_session", "action": "jump_tab", "tab": "3-1", "fullscreen": true}
   ```
   * `list_tabs` looks through the windows of Brave, Chrome, Edge, Vivaldi and Opera and answers with `media_tabs` (§6.5 item 5a). It takes up to ~2 s, so clients never send it with every poll. Android asks when the user opens the list and when the players or their titles change, at least 10 s apart. A second one arriving while the first is running is dropped.
   * `jump_tab` needs `tab` (`1..64` characters, an `id` from the last `media_tabs`; missing or bad: `INVALID_PAYLOAD`). Windows looks the tab up again, selects it, moves the cursor to the centre of its display (lock rules as for `jump`), brings the window forward and focuses the page. Success returns `displays` with `jump_detail` `"tab_activated"`, `"focused"` (it was already its window's visible tab) or `"focus_denied"`. A tab that is gone or can't be told apart returns `media_state` with `result: "jump_failed"`.
   * `fullscreen` (optional boolean, default `false`; on `jump_tab`, and since M7.11 on `jump`, which older servers perform without it): after a successful jump, also make the video fullscreen, as `toggle_fullscreen` does. A second reply follows: `media_state` with a `fullscreen_*` result. Nothing is pressed if the window did not come forward or is already fullscreen (`fullscreen_ok`), and F is never sent while a text field has the focus. The pointer may stay on the player.
   * The browser's media session moves to a playing tab when its page gets the focus, so playback commands act on that video after the jump.

11. **List Displays (`get_displays`)** *(M5.2; optional, backward compatible)*
   * No fields. The server answers with `displays` (§6.5 item 6). The Android app sends it once per connection and when its Displays card opens.
   ```json
   {
     "type": "get_displays"
   }
   ```

12. **Cursor to Display (`focus_display`)** *(M5.2; optional, backward compatible)*
   * `id`: string (`1..128` chars) from the last `displays`, or `null` (only with `lock: false`: just unlock).
   * `jump`: `bool` (optional, default `true`; forced `false` when `id` is `null`): warp the cursor to the display's centre (absolute `SendInput`, physical pixels).
   * `lock`: `bool` (optional, default `false`): `true` keeps every phone `move` inside that display's rectangle (software clamp in the input layer; the PC's own mouse stays free; the cursor jumps there first if it is on another display). `false` releases any lock. The lock always ends with the session (disconnect, `4002`, server stop) and when the locked display disappears. If that display changes size or position the lock follows it. In both cases the server sends an unrequested `displays` message with `result: null`.
   * The server answers with `displays` carrying `result`. A missing destination or refused jump preserves a still-valid lock. Cursor jump/lock never changes display settings (switching is `set_display_config`, item 16).
   ```json
   {
     "type": "focus_display",
     "id": "1a2b3-1102",
     "lock": true,
     "jump": true
   }
   ```

13. **Rename Display (`rename_display`)** *(M5.4; optional, backward compatible)*
   * `id`: string (`1..128` chars) from the last `displays`. The PC looks up the current display and stores its nickname under a stable monitor key.
   * `name`: nickname, trimmed to `1..32` characters, or `null` / empty to clear it.
   * The server replies with `displays` and a rename result. Older servers return `UNKNOWN_TYPE`, so the client hides the rename controls.
   ```json
   {
     "type": "rename_display",
     "id": "1a2b3-1102",
     "name": "TV"
   }
   ```

14. **Display brightness (`set_brightness`)** — optional v1 extension

   `{"type":"set_brightness","id":"1a2b3-1102","brightness":65}`

   Use a display ID (1–128 characters) from the last `displays` with a numeric `brightness`. A write returns a refreshed `displays` snapshot. An unsupported or failed panel omits the field. Missing targets are never redirected.

15. **App volume (`set_app_volume`)** — optional v1 extension

   `{"type":"set_app_volume","session":"chrome.exe","app_volume":35}`

   Send the exact target session ID (1–256 characters) from `media_state` only when it advertises `app_volume`. This changes all matching active audio sessions on the default multimedia output. Without `follow_cursor`, a stale ID is ignored. The next normal media poll reports the level. There is no separate acknowledgement.

   Optional boolean `muted` *(M7.11)* also mutes or unmutes that app and leaves its level alone. Missing or `null` changes only the level. Older servers ignore it, so clients send it only when the session carries `app_muted`.

   Both levels are integer percentages from 0 to 100 inclusive. Invalid commands return `INVALID_PAYLOAD`. Intermediate writes may be coalesced by control and target. Missing or null levels hide the corresponding control on older or unsupported systems.

16. **Switch Display Setup (`set_display_config`, `confirm_display_change`)** *(M5.3; optional, backward compatible)*
   * `set_display_config`: `action` = `"only"` (just `id` stays on, at 0,0), `"extend_all"` (every connected display on, extended desktop; no `id`), `"set_primary"` (`id` becomes primary at 0,0; every other display shifts with it) or `"disable"` (switch `id` off). `id` (`1..128` chars, from the last `displays`) is required except for `extend_all`. A single *inactive* display and a whole profile have actions of their own (`"enable"`, `"profile"`, item 20). Without `auth_ok.display_setup` only `extend_all` brings displays back.
   * The PC snapshots the layout, validates the change (`SDC_VALIDATE`), applies it and reads the displays back. Only when they show the requested change does it send `display_change_pending`, followed by `displays` with `result: "pending"` (left out when the change has ended by then). Unless `confirm_display_change` arrives within 15 s, **or** the phone disconnects, **or** another phone takes over (`4002`), the PC restores the snapshot. One change at a time: `"busy"` also covers an earlier Windows call that has not returned yet. A change drops any cursor lock.
   * `confirm_display_change`: `keep` (`bool`, default `true`): `true` keeps the layout (`result: "confirmed"`), `false` undoes it now (`"reverted"`); nothing pending answers `"no_change"`. A Keep that arrives after the deadline, or after the displays changed by themselves, is not saved: the PC goes back and answers `"reverted"`.
   * **A result says what the PC saw afterwards** *(M8.2)*: `"reverted"` only when the displays really match the snapshot, `"confirmed"` only when the kept layout is on. The `displays` list next to it is read after the change, never before it. The optional `change_detail` (§6.5 item 6) carries what the result alone can't say.
   * Rejections answer `displays` with `result`: `"last_display"` (would leave zero active displays), `"no_change"` (also for `extend_all` when Windows changed nothing; that does **not** mean every connected display is on, because Windows recalls its last extended setup), `"not_found"`, `"rejected"` (Windows refused the validation), `"failed"` (without `change_detail`: the displays are as before), `"unavailable"` (provider without switching).
   ```json
   {
     "type": "set_display_config",
     "action": "only",
     "id": "1a2b3-1102"
   }
   ```

17. **Power (`power`)** *(M7.12; optional, backward compatible)*

   `{"type":"power","action":"shutdown"}`

   * `action` = `"lock"`, `"sleep"`, `"restart"` or `"shutdown"`. Send only what `auth_ok` offered in `power`. Clients ask the user before `restart` and `shutdown`; the PC does not ask again.
   * The PC never closes apps by force, so an app with unsaved work can stop a restart or shutdown.
   * The PC answers with `power_result` (§6.5 item 7). One command runs at a time.
   * It needs no more than a logged-in session, like all input. With the PIN turned off, any device on the home network can send it.
   * *(M8.3)* Home network only: a remote connection gets no `power` in `auth_ok` and no `lock_state`, and a `power` it sends anyway is answered with `UNAUTHORIZED`.
   * *(M8.5)* While the sleep timer runs, `sleep`, `restart` and `shutdown` are answered with `timer_active` and nothing happens. Cancel the timer first. `lock` stays possible.

18. **Sleep timer (`timer_get`, `timer_set`, `timer_cancel`)** *(M8.5; optional, backward compatible)*

   ```json
   {"type":"timer_get","request_id":"t1"}
   {"type":"timer_set","request_id":"t2","action":"sleep","seconds":1800}
   {"type":"timer_set","request_id":"t3","action":"shutdown","seconds":2700,"id":"9f2c61ab","revision":7}
   {"type":"timer_cancel","request_id":"t4","id":"9f2c61ab","revision":8}
   ```

   * The PC owns the one timer. It keeps running when the phone disconnects, closes or is replaced (`4002`). The next phone that logs in with the PIN can manage it.
   * `action` = `"sleep"`, `"shutdown"` or `"hibernate"`; send only what `auth_ok.timer` or `timer_state.actions` offers. `seconds` is a whole number from 1 to 86400, counted from the moment the PC accepts it. There is no unit field.
   * `timer_set` without `id` and `revision` starts a timer, and is `stale` if one is already active. With both it replaces exactly that revision. `timer_cancel` needs both. `revision` never goes down, not even across timers.
   * `request_id` as for the clipboard. The same request again within a session gets the first answer's result and is not carried out twice. The same id with other content is `INVALID_PAYLOAD`, and so is any unknown field.
   * Clients ask the user before `timer_set`. After a lost answer they send `timer_get` only, never the command again.
   * It needs the owner's opt-in on the PC (`timer_enabled`, default false), the PIN turned on, and a session that logged in with it. The PC checks this again right before the action. A new PIN, turning off the PIN or the opt-in ends a running timer.
   * Home network only, like Power: over the remote route all three are answered with `UNAUTHORIZED`.
   * Each is answered with `timer_state` (§6.5 item 9).

19. **Approved apps (`apps_get`, `app_launch`)** *(M8.6; optional, backward compatible)*

   ```json
   {"type":"apps_get","request_id":"a1"}
   {"type":"app_launch","request_id":"a2","id":"5b0c9e1f7a2d4c68"}
   ```

   * The owner picks and approves up to 12 programs in the PC window. The phone can only name one of them by its `id`. A path, a parameter or any other field is `INVALID_PAYLOAD`.
   * `app_launch` brings the program's one window forward, or starts the program once if it has none. It never picks among several windows and never starts a second copy because something was unclear.
   * It needs the opt-in on the PC (`launcher_enabled`, default false), the PIN turned on, a session that logged in with it, the entry's own **Allow launch**, and an unlocked PC whose own screen this user is signed in to. The PC checks this again right before it acts.
   * Over the remote route it also needs `remote_launcher_enabled` and the entry's own **Allow over Tailscale**, both off by default. Entries without it are not listed there and are `stale`.
   * Changing what an entry starts gives it a new `id`. Old ones are never used again.
   * `request_id` as for the timer. The same request again gets the first answer and is not carried out twice, also after a reconnect. The same id with other content is `INVALID_PAYLOAD`.
   * *(M9.2, only after `auth_ok.window_actions`)* `"start": false`: only bring its window forward. If it has none the result is `closed` and nothing is started. `"display_id"`: afterwards move exactly that window to this display; needs `auth_ok.window_actions: true`. Both are optional and left out otherwise.
   * After a lost answer clients send `apps_get` only, never the launch again. Nothing starts by itself after a reconnect or wake-up.
   * Answers: `apps_state` and `app_result` (§6.5 item 10).

20. **Display profiles (`display_setup_get`, `display_profile_save`, `display_profile_delete`, and `set_display_config` with `"enable"` or `"profile"`)** *(M8.7; optional, backward compatible)*

   ```json
   {"type":"display_setup_get","request_id":"d1"}
   {"type":"display_profile_save","request_id":"d2","revision":"9c41f0de22ab7350","name":"Desktop","primary":"1a2b3-1100","capture":true}
   {"type":"display_profile_save","request_id":"d3","revision":"9c41f0de22ab7350","id":"desktop","name":"Desk"}
   {"type":"display_profile_delete","request_id":"d4","id":"desktop"}
   {"type":"set_display_config","action":"enable","id":"1a2b3-1102","revision":"9c41f0de22ab7350"}
   {"type":"set_display_config","action":"profile","id":"desktop","revision":"9c41f0de22ab7350","primary":"1a2b3-1100"}
   ```

   * Send these only after `auth_ok.display_setup`. `displays` stays what it was: active displays only. The list of displays that are off is expensive for Windows, so ask for it when the user opens the display setup, never on a timer.
   * The first three are answered with `display_setup` (§6.5 item 11). `request_id` as for the clipboard: a repeated one is `INVALID_PAYLOAD`, and so is any unknown field.
   * **`revision`** comes from the last `display_setup` and stands for exactly what the user was shown. If a display, the layout or a profile has changed since, nothing happens and the result is `"stale"`: load the setup again and let the user look.
   * `display_profile_save` with `capture: true` saves the layout that is on now: which displays, their relative positions and the primary one. Without `id` it makes a new profile (`capture` must then be `true`), with `id` it changes that one: `name`, `primary`, and the layout only with `capture`. `name` is 1 to 30 characters after trimming and unique without regard to case. `primary` is one of the profile's displays; left out, it stays as it is (with `capture`: the display that is primary now). At most 12 profiles.
   * The PC gives out profile ids. A new profile named “Desktop” or “Cinema” gets the id `desktop` or `cinema`, if that is free. `all` (All displays) always exists: it is worked out from what is connected, can be renamed and changed, but not deleted.
   * `"enable"` turns on one display from `targets` whose `state` is `"available"`, and no other. `"profile"` turns on exactly the profile's displays, with `primary` or the profile's own as primary at 0,0. Everything else goes off. A display that is missing is never replaced by another one.
   * Both go through the trial of item 16: validated first, read back, 15 s, `confirm_display_change`. Another set of displays or another primary than asked for is undone and `"failed"`. Keeping a profile with another `primary` also saves that as the profile's default. If the layout is on already, the answer is `"no_change"`, or `"ok"` when only the profile's default primary changed.
   * Home network only: over the remote route the first three are answered with `UNAUTHORIZED` and the actions with `"not_allowed"`. They need no more than a logged-in session there, like every other display change.
   * *(M8.7)* The PC's own window can start a trial, too. The phone is told as usual (`display_change_pending`) and may answer it, but its disconnect does not undo it. A phone on the remote route only gets the list afterwards.

21. **Front window, icons and cursor (`windows_get`, `window_move`, `icon_get`, `cursor_watch`)** *(M8.9; optional, backward compatible)*

   ```json
   {"type":"windows_get","request_id":"w1"}
   {"type":"window_move","request_id":"w2","display_id":"1a2b3-1102"}
   {"type":"window_move","request_id":"w3","display_id":"1a2b3-1100","from_display_id":"1a2b3-1102"}
   {"type":"icon_get","request_id":"w4","key":"5b0c9e1f7a2d4c68"}
   {"type":"cursor_watch","on":true}
   ```

   * Send the first two only after `auth_ok.windows`, `cursor_watch` only after `auth_ok.cursor`. Over the remote route they are `UNAUTHORIZED`. `icon_get` works on every route that lists apps.
   * `window_move` moves the window in front to the display and keeps its logical size within the destination work area. With `from_display_id` it moves the topmost window of that display instead and brings it to the front. The phone names displays only, never a window.
   * `key` comes from `apps_state`, `windows_state` or `window_list`: 1 to 64 lower-case hex digits. The same key always means the same picture, so ask once and keep it. *(M9.1)* A phone only gets pictures whose key it was told on this connection; every other key is answered with `null`.
   * While `cursor_watch` is on, the PC sends `cursor`. Turn it off when nothing shows it. It ends with the session.
   * `request_id` is only echoed. After a lost answer send `windows_get`, never the move again.
   * Answers: `windows_state`, `icon` and `cursor` (§6.5 item 12).

22. **Taking turns (`turn_ack`)** *(M9.8; optional, backward compatible)*

   `{"type":"turn_ack","turn":7}`

   **Who may stay.** Two connections stay open together only if the PC has `two_phones_enabled` (default false) and the PIN on, and both are on the home network, logged in with the PIN and sent a `share_id`. Every other combination keeps the takeover with `4002`:

   | Connected | Arrives (right PIN) | What happens |
   | :--- | :--- | :--- |
   | nobody | anyone | It gets in. |
   | one phone that takes turns | a second one that takes turns | Both stay. |
   | one phone that takes turns | an older app, or the remote route | Takeover: the first one gets `4002`. |
   | an older app, or the remote route | anyone | Takeover: the first one gets `4002`. |
   | two phones | the same `share_id` as one of them, on the home network | It replaces only its own old connection (`4002`). |
   | two phones | anyone else, or one of the two over the remote route | The newcomer is refused: `4003` with a `share_id`, else `4002`. Both phones stay. |

   A wrong PIN never gets this far, so it can't disturb anyone. A phone that vanished without a goodbye keeps its place until the keepalive notices it (at most 25 s). Turning the switch or the PIN off leaves only the phone that had the last turn; the other one gets `4002`. A new PIN ends both with `4001`. Turning the switch on ends an older connection of a phone that could take turns with `1001` (`SETTINGS_CHANGED`), and it reconnects.

   **Whose turn it is.** Being connected is not controlling. While the turn is free, the first action takes it and is carried out once. The other phone's actions are then dropped: not queued, not answered, no error.
   * *Actions*: every message that does something at the PC or reads its clipboard. *Not actions*: `ping`, `turn_ack`, `config`, `cursor_watch`, `get_displays`, `display_setup_get`, `timer_get`, `apps_get`, `windows_get`, `window_list_get`, `icon_get`, `media_session` with `query` or `list_tabs`, a `move` or `scroll` by zero, and the `up` of a button that this phone does not hold. These work for both phones at any time, and never take or prolong a turn.
   * The turn ends 1.5 s after the last action, by the PC's clock. It lasts longer while the phone holds a mouse button, while the PC still works on one of its actions, and while its display change waits for an answer. A phone that holds a button and stops answering loses it after 3 s, as before.
   * If the phone disconnects, the PC first releases what it held and forgets its cursor lock, then the turn is free. The other phone leaving changes nothing.
   * Every new turn has a higher number. **`turn_ack`** is the phone's echo of each `control`, sent before anything else. An action counts only if the phone has acknowledged the last turn (or had it itself). So a message that was on its way while the other phone had the turn is dropped, also when the turn is free again.
   * `confirm_display_change` needs no turn. Only the phone that made the change may answer it (or the PC); one made in the PC's own window can be answered by both.
   * Sensitivity, keyboard mode, cursor lock, text fields (`focus`), answers and `request_id`s belong to one phone. `display_change_pending` and its result go to the phone that asked; the other one gets the new list. The sleep timer and its news belong to the PC and go to both.
   * The PC's own mouse and keyboard are never locked.

23. **List of open windows (`window_list_get`)** *(M9.1; optional, backward compatible)*

   ```json
   {"type":"window_list_get","request_id":"l1"}
   {"type":"window_list_get","request_id":"l2","display_id":"1a2b3-1102"}
   {"type":"window_list_get","request_id":"l3","app_id":"k3f9a1"}
   ```

   * Send it only after `auth_ok.window_list`, `true` or `false`. It is read-only: it never brings a window forward, moves, starts or closes anything, and it needs no turn (item 22).
   * **Who may.** The PC's switch `window_list_enabled` (default false) and the PIN are on, the phone logged in with the PIN over the home network, and this user is at the PC's own unlocked screen. All of it is checked for every request, and again after Windows was asked. Over the remote route the answer is `UNAUTHORIZED`. The list is not limited to the approved apps, and it gives no right to start one.
   * **Titles** need a second switch, `window_titles_enabled` (default false). Turning the list off turns this one off, too.
   * Without a filter: every window. With `display_id` (from `displays`): those on that display. With `app_id` (from `apps_state`): those of that approved app; an app that this phone may not open is `not_found`. At most one of the filters; any other field is `INVALID_PAYLOAD`. The PC filters before it cuts a list that is too long.
   * *(M9.2)* With `ref`, only after `auth_ok.window_actions`: look at one listed window again. The answer has that window with a new `ref`, no window if it is gone, or `not_found` for a `ref` that the PC no longer knows. A `ref` that was used for an action, or that belongs to the list before the last one, still serves for this and for nothing else.
   * `request_id` is only echoed. The same id may come again: nothing happens twice, because nothing happens. While one list for this phone is still being made or sent, another request is answered with `busy`.
   * Ask when the user opens or refreshes the list and when displays change, **never on a timer**: every request makes Windows go through all its windows. Forget the list when the connection ends, the app goes to the background, the PC is locked, or the PC says that it is no longer allowed. Never save it, or a title, anywhere.
   * A phone that sent this message once on a connection also hears of later changes of the two switches. So one that was told `false` sends it once, to hear when it is allowed.
   * Answer: `window_list` (§6.5 item 14).

24. **Act on one listed window (`window_action`)** *(M9.2; optional, backward compatible)*

   ```json
   {"type":"window_action","request_id":"x1","ref":"q7Zk2v0d","action":"focus"}
   {"type":"window_action","request_id":"x2","ref":"q7Zk2v0d","action":"move","display_id":"1a2b3-1102"}
   {"type":"window_action","request_id":"x3","ref":"r3","action":"minimize"}
   {"type":"window_action","request_id":"x4","ref":"r4","action":"restore_move","display_id":"1a2b3-1102"}
   {"type":"window_action","request_id":"x5","ref":"r5","action":"close"}
   ```

   * Send it only after `auth_ok.window_actions` and only what the window's `actions` offer. `focus` restores a minimized window and brings it to the front. `move` preserves normal or maximized state without asking for focus. Only `move` and `restore_move` take a `display_id`, required for both. Any other field is `INVALID_PAYLOAD`.
   * *(M9.3)* `minimize` works from normal or maximized, `maximize` from normal, `restore` from minimized or maximized. A minimized window can return maximized. `restore_move` explicitly restores a minimized window before moving it. Restore and maximize may activate the window. Never move or resize fullscreen windows.
   * *(M9.3)* `close` requires a separate confirmation naming this exact window. Discard the question if the selection changes. Post one WM_CLOSE. The app handles saving or vetoing the request.
   * **Who may.** As for the list (item 23), plus the PC's switch `window_actions_enabled` (default false). It is an action (item 22), so it needs the turn. Over the remote route the answer is `UNAUTHORIZED`.
   * `ref` comes from the last `window_list`. It is good for one action, for 30 s and until the next list. The PC compares the window again before each step and never takes another one instead.
   * One change of windows at a time for the whole PC, `app_launch` and `window_move` included. Meanwhile, during a display trial and while a video becomes fullscreen the result is `busy`.
   * The same request again gets the first answer and is carried out once. The same `request_id` with other content is `INVALID_PAYLOAD`. After a lost answer send `window_list_get` with the `ref`, never the action again.
   * Answer: `window_result` (§6.5 item 15).

**Contextual browser shortcuts (v1.4, optional, LAN only).** A phone can add `"browser":true` to an existing `media_session` query. The matching `media_state` may include `browser_ref` (empty means no supported foreground browser, absent on old servers and unrelated replies). This opaque 16-hex reference is local to the authenticated connection and expires after 8 s without refresh. No titles, handles, paths or URLs. A phone sends e.g. `{"type":"browser_action","browser_ref":"0123456789abcdef","action":"back"}`. Actions are `back`, `forward`, `close_tab`, `new_tab`, `reopen`, `previous_tab`, `next_tab`, `refresh`, `address`, `find`, `downloads`, `history`, `menu`. Each needs the turn and the same foreground window at dispatch. No activation or retry. Close additionally requires a verified second tab. Success is silent like a key. Refusal returns `error` with code `BROWSER_UNAVAILABLE`.

### 6.5 Server -> Client Status & Error Messages

**Clipboard results.** Only a successful get includes text. Other results are disabled, empty, not_text, too_large, busy or failed with no payload. Use generic validation errors for malformed frames. UNKNOWN_TYPE disables transfers for this session. Ignore unmatched or late replies. Timeout cannot establish whether a write happened.

```json
{"type":"clipboard_result","request_id":"r1","result":"ok"}
{"type":"clipboard_result","request_id":"r2","result":"ok","text":"árvíz 🎬"}
```


1. **Latency Pong (`pong`)**
   ```json
   {
     "type": "pong",
     "ts": 1734601234567
   }
   ```

2. **Error Notification (`error`)**
   * Over the remote route the PC accepts pointer, keyboard, text, media, volume, brightness, `get_displays` and `focus_display`. Clipboard, `rename_display` and the approved apps *(M8.6)* need their own permission on the PC. Every message type that is not on the server's list, including future ones, returns `UNAUTHORIZED` ("Not allowed over the remote route") without closing the session *(M8.3)*.
   * `code`: `"AUTH_FAILED" | "UNAUTHORIZED" | "INVALID_JSON" | "UNKNOWN_TYPE" | "INVALID_PAYLOAD"`
   * Non-auth errors (`INVALID_JSON`, `UNKNOWN_TYPE`, `INVALID_PAYLOAD`) return `error` **without** closing an authenticated WebSocket session.
   ```json
   {
     "type": "error",
     "code": "INVALID_PAYLOAD",
     "message": "Unsupported key identifier: 'capslock'"
   }
   ```

3. **Custom WebSocket Close Codes**
   * `4001`: Authentication failed, timed out or must wait, or the PIN was changed on the PC (Android client must **not** auto-retry blindly; prompt user to check PIN).
   * `4002`: Session replaced by a newer authenticated connection (Android client stops auto-reconnecting and shows `"Connected elsewhere / Disconnected"`).
   * `4003` with reason `TWO_PHONES` *(M9.8)*: two phones are already taking turns on this PC (§6.4 item 22). Nobody was replaced. Sent only to clients with a `share_id`, right after the PIN. The client says so and does **not** retry by itself.
   * `1001` with reason `REMOTE_ACCESS_OFF` *(M8.3)*: the owner withdrew the remote permission or turned the PIN off. The next attempt gets `403`.
   * `1001` with a PC power-transition reason (`PC_SHUTTING_DOWN`, `PC_SLEEPING`, `PC_HIBERNATING`, `PC_RESTARTING`): sent when Windows broadcasts a system shutdown/sleep event (`WM_ENDSESSION` without `ENDSESSION_LOGOFF`, or `WM_POWERBROADCAST` `PBT_APMSUSPEND`) and refined by any recent PcRemote power/timer action. Clients suppress automatic reconnection for `PC_SHUTTING_DOWN`, `PC_SLEEPING` and `PC_HIBERNATING`, and enter a bounded restart waiting/reconnection state for `PC_RESTARTING`. Older clients treat `1001` as a normal drop (backward compatible).
   * Other standard `1001` reasons (server closing, `SETTINGS_CHANGED`, `PIN_REQUIRED`) and `1013` (too many connections that have not logged in) are normal drops: the client may reconnect.

4. **Text-Field Focus Hint (`focus`)** *(added after v0.1.0; optional, backward compatible)*
   * Sent to the authenticated session when keyboard focus on the PC moves into (`text_input: true`) or out of (`false`) an editable text control (search box, address bar, `<input>`/`<textarea>`, Notepad, ...).
   * Detected on Windows with UI Automation (plus a system-caret fallback), sampled only shortly after the client sends `click`, `mouse_button` `up`, or `key`. A right or middle click, or the end of a drag, never gives `"open"`. `true` is re-sent after every left `click` that lands in a text field (so the phone can reopen a keyboard the user closed); `false` only when it changes.
   * `intent` *(M5.1, only with `text_input: true`)*: `"open"` = the user meant to type (the click landed inside the focused element's UI Automation `BoundingRectangle`, the phone sent `Ctrl+T` / `Ctrl+L` / `Alt+D` / `F6`, or a click put focus into a native non-browser `Edit`); `"hint"` = focus moved there by itself (page script such as the ChatGPT sidebar button, `autofocus`, `Tab`/`Enter`). In `manual` mode every `true` is a `"hint"`. Servers before M5.1 omit it; clients read a missing `intent` as `"open"`.
   * Advisory only: the client may ignore it (clients that don't know the type drop the frame). The effective `keyboard_popup_mode` (stricter of the PC's `config.json` key and the phone's `config` field) `"disabled"` sends nothing and runs no UI Automation query at all; the legacy `"focus_detection_enabled": false` and `--no-focus-detect` map to `"disabled"`.
   * Android: in `smart` mode `intent: "open"` opens the keyboard sheet + IME (unless another sheet is open, or the user closed the sheet less than 1.5 s ago); every other `true` only shows a dot on the dock's Keyboard button. `false` clears the dot and closes the sheet only if it was opened by a `focus` message.
   ```json
   {
     "type": "focus",
     "text_input": true,
     "intent": "open"
   }
   ```

5. **Media Session State (`media_state`)** *(added after v0.1.2; reply to `media_session`)*
   * `available`: `false` when the PC can't offer media control (not Windows, `"media_control_enabled": false` / `--no-media-control`, or WinRT failed to load); `sessions` is then empty.
   * `sessions`: every media session: `id` (the app's AppUserModelID, e.g. `chrome.exe`; `#2`, `#3`... appended for duplicates), `app` (friendly name), `title`, `artist`, `status` (`playing | paused | stopped | changing | opened | closed | unknown`), `position`/`duration` (seconds, rounded to 0.1, extrapolated to "now" while playing; `null` when the app reports no timeline), `can_play_pause`, `can_seek`, `can_next`, `can_previous`, `current` (Windows' current session).
   * `target`: the session id commands without `session` go to (`null` when there is none).
   * `result`: `null` for `query`; for playback commands `"ok" | "failed" | "no_session" | "unsupported" | "unavailable"`. Targeted fullscreen replies use `"fullscreen_ok" | "fullscreen_no_session" | "fullscreen_window_not_found" | "fullscreen_focus_denied" | "fullscreen_failed" | "fullscreen_busy" | "fullscreen_unavailable"` and contain no session snapshot. `fullscreen_ok` means the window was seen fullscreen. For Esc, and for browsers other than the Chromium ones, it only means the key was sent.
   * Optional `can_target_fullscreen: true` on snapshots advertises targeted fullscreen. An absent field means unavailable.
   * Optional `video_fullscreen` describes the snapshot's `target`. It is `true` for a matched borderless browser window covering its monitor and `false` for a matched window in normal view. Omitted means Windows could not determine the state or the server does not report it. Reading the state does not request focus.
   * The target session may include `app_volume` (0–100), the highest matching active mixer level. Zero is a valid level. Since M7.11 the level is also reported while the app is muted.
   * Optional `app_muted` on the target session *(M7.11)*: `true` when all its active mixer entries are muted, `false` otherwise, omitted when unknown.
   * Optional `system_muted` on snapshots *(M7.11)*: the mute state of the default multimedia output, omitted when unknown.
   * Optional session location fields (omitted when absent/`false`): `under_cursor` (`true` when the session's window is on the display currently holding the cursor), `display_id` (matching `displays[].id`), and `display_name` (nickname if configured, otherwise EDID friendly name). `can_activate_tab` is intentionally not advertised on poll.
   * Optional `can_list_tabs: true` on snapshots *(M7.9)*: the PC can list browser tabs with sound (§6.4 item 10) and a supported browser has a media session now.
   * Older servers answer `media_session` with `error` `UNKNOWN_TYPE`; clients should treat that as "media control not supported" (the Android app shows an update hint instead of an error banner).
   ```json
   {
     "type": "media_state",
     "available": true,
     "target": "chrome.exe",
     "result": null,
     "sessions": [
       {"id": "chrome.exe", "app": "Chrome", "title": "Lofi beats", "artist": "Lofi Girl",
        "status": "playing", "position": 65.2, "duration": 3600.0, "can_play_pause": true,
        "can_seek": true, "can_next": false, "can_previous": true, "current": true}
     ]
   }
   ```

   **5a. Browser tabs with sound (`media_tabs`)** *(M7.9; reply to `media_session` `list_tabs`)*
   * `available` is `false` when the PC can't list tabs. `complete` is `false` when a time or size limit was reached, a playing browser has no matching visible tab, or a fullscreen window exposes no tab strip even if the visible title matches. Only currently discoverable tabs are returned.
   * `tabs`: only tabs with sound, sorted by display, window and tab order: `id` (valid until the next list), `app`, `title`, `state` (`"playing"`, or `"muted"` = muted in the browser), `selected` (it is the visible tab of its window). `under_cursor: true` (omitted when `false`) = its window is on the display that holds the cursor. `display_id` and `display_name` are omitted when unknown. Paused videos and videos muted inside their own player make no sound, so they are not listed. The PC never sends or logs the names of silent tabs.
   ```json
   {
     "type": "media_tabs",
     "available": true,
     "complete": true,
     "tabs": [
       {"id": "3-1", "app": "Brave", "title": "Video Alpha - YouTube", "state": "playing",
        "selected": false, "display_id": "1a2b3-1102", "display_name": "TCL TV"}
     ]
   }
   ```

6. **Displays (`displays`)** *(reply to `get_displays`, `focus_display`, `rename_display`, or media `jump`)*
   * `available`: `false` when the PC can't list displays (not Windows outside `--dry-run`, or the query failed); `displays` is then empty.
   * `displays`: active displays sorted left to right, then top to bottom: `id` (adapter LUID + target id, e.g. `"1a2b3-1102"`; stable while Windows runs, may change after a reboot; the GDI name `\\.\DISPLAYn` only when the display configuration API failed), `name` (EDID friendly name, e.g. `"TCL TV"`; `"Display n"` when the monitor reports none; duplicates get `" 2"`), `x`, `y`, `width`, `height` (physical pixels on the virtual desktop), `scale` (Windows scale, `1.5` = 150 %), `refresh_hz` (`null` if unknown), `primary`, `cursor` (the cursor is on it now).
   * `locked`: id of the display the cursor is locked to, or `null`.
   * `result`: `null` for `get_displays`; for `focus_display` `"ok" | "not_found" | "failed" | "unavailable"`; for `set_display_config` / `confirm_display_change` also `"pending" | "confirmed" | "reverted" | "last_display" | "no_change" | "busy" | "rejected"` (item 16), and `"stale"` for `enable` and `profile` (§6.4 item 20).
   * Optional `jump_detail` (only on `media_session` `jump` / `jump_tab` replies when `result == "ok"`, omitted otherwise): `"tab_activated" | "focused" | "window_only" | "focus_denied" | "cursor_only"`.
   * `display_change_pending` (`{"type":"display_change_pending","seconds":15,"remaining_ms":14980}`) precedes the `pending` reply: the countdown the phone shows as Keep / Revert. Optional `remaining_ms` *(M8.2, integer, `0..60000`)* is the time left until the PC goes back, measured when the message was sent; without it clients count from `seconds`. The PC alone decides when time is up: at zero a client waits for the result.
   * Optional `change_detail` *(M8.2; only for display setup changes, omitted otherwise)*. Clients that don't know a value ignore it; older clients see only `result`.
     * With `"reverted"`, once: `"expired"` (Keep came after the deadline), `"screens_changed"` (the displays changed during the countdown, so nothing was saved).
     * With `"pending"`, once *(M8.7, only for `enable` and `profile`)*: `"adjusted"` (the right displays are on, but Windows chose other sizes or positions than the profile has).
     * `"temporary"` (first with `"confirmed"`): the layout is on, but Windows could not save it. It can be gone after a restart or a replug.
     * `"not_restored"` (first with `"failed"`): going back did not work; `displays` shows what is on now.
     * `"unverified"` (first with `"failed"`): the PC can't tell what is on, or a Windows call is still running. When that call ends, the PC sends one more `displays` with the real outcome.
     * `temporary`, `not_restored` and `unverified` describe the PC, so every later `displays` repeats them, also to a newly connected phone and with any `result`, until the displays change, another change succeeds or `get_displays` finds the PC in order again.
   * Optional `can_switch` *(M8.3, boolean, omitted when `true`)*: `false` means that this connection may not change the display setup (remote route). `set_display_config` and `confirm_display_change` then return `result: "not_allowed"`. `rename_display` does the same without its permission, and `can_rename` is `false`.
   * Each display may include `brightness` (0–100) when its physical monitor supports hardware brightness.
   * M5.4 adds optional per-display `nickname` (string or `null`) and `can_rename` (boolean, defaults to `false`). Clients show `nickname ?: name`. The monitor's own `name` stays in the reply for older clients.
   * For `rename_display`, `result` is `"ok" | "not_found" | "unsupported" | "failed"`. `unsupported` means the PC lacks a stable key for the display or cannot offer rename. `failed` includes config save failures.
   * Older servers answer `get_displays` / `focus_display` with `error` `UNKNOWN_TYPE`; clients treat that as "not supported" (no error banner).
   ```json
   {
     "type": "displays",
     "available": true,
     "locked": "1a2b3-1102",
     "result": "ok",
     "displays": [
       {"id": "1a2b3-1100", "name": "LG 27GL850", "x": 0, "y": 0, "width": 2560, "height": 1440,
        "scale": 1.25, "refresh_hz": 144.0, "primary": true, "cursor": false},
       {"id": "1a2b3-1102", "name": "TCL TV", "x": 2560, "y": 0, "width": 3840, "height": 2160,
        "scale": 2.0, "refresh_hz": 60.0, "primary": false, "cursor": true}
     ]
   }
   ```

7. **Power result (`power_result`)** *(M7.12; reply to `power`)*

   `{"type":"power_result","action":"shutdown","result":"ok"}`

   * `result`: `"ok" | "failed" | "other_users" | "busy" | "unavailable" | "timer_active"`. `other_users`: someone else is signed in too, so Windows refused. `timer_active` *(M8.5)*: the sleep timer is running (§6.4 item 17). Treat an unknown result as `failed`.
   * `ok` for `restart` and `shutdown` means that Windows accepted it. The PC is only off once the connection ends. If it stays, an app is holding it up.
   * `ok` for `lock` comes after the PC is really locked. `ok` for `sleep` comes just before the PC goes to sleep, and `failed` may follow.

8. **Lock state (`lock_state`)** *(M7.12)*

   `{"type":"lock_state","locked":true}`

   Sent when the PC gets locked or unlocked, from the phone or at the PC, and right after `auth_ok` if it is already locked. Windows takes no input from PcRemote while it is locked.

9. **Sleep timer (`timer_state`)** *(M8.5; reply to `timer_*`, and sent on every change)*

   ```json
   {
     "type": "timer_state",
     "request_id": "t2",
     "result": "ok",
     "actions": ["sleep", "shutdown"],
     "timer": {"id": "9f2c61ab", "revision": 7, "state": "running", "action": "sleep", "seconds": 1800, "remaining_ms": 1799990},
     "last": {"action": "shutdown", "result": "canceled", "at": 1798603200000}
   }
   ```

   * `request_id` and `result` are missing when the PC reports a change by itself. It does that only for a session that has sent a `timer_*` message, so older phones never see this message. `result` is also missing in the answer to `timer_get`.
   * `result`: `ok`; `disabled` (the PC doesn't allow it now); `stale` (another timer or revision is active, or none); `too_late` (the action has begun); `unavailable` (the PC doesn't offer this action); `failed` (it could not be saved, nothing changed).
   * `actions`: what the timer offers now. `[]`: not allowed; `timer` and `last` are then `null`.
   * `timer`: the active timer or `null`. `state` is `running` or `executing`; an executing one can't be changed or canceled. Count down from `remaining_ms` with a clock of your own, never with the time of day.
   * `last`: how the previous timer ended, or `null`. `at` is the PC's time in ms since 1970, for display only. Its `result`:

     | `result` | Meaning |
     |---|---|
     | `done` | The PC slept or hibernated and is awake again. |
     | `accepted` | Windows took the shutdown. It is off only once the connection ends. |
     | `blocked` | Windows took the shutdown, but the PC is still on a minute later. |
     | `unverified` | It may have happened: Windows said yes without a trace of it, or PcRemote ended in the middle. |
     | `failed`, `other_users`, `locked` | Windows refused; as in `power_result`. `locked`: because the PC is locked. |
     | `canceled` | Canceled from a phone or at the PC. |
     | `interrupted` | PcRemote was closed or restarted while the timer ran. |
     | `missed` | The PC slept through the end, or was more than 5 s late. |
     | `revoked` | The permission ended: opt-in, PIN on, or a new PIN. |
     | `display_trial`, `busy` | Skipped: a display change waited for an answer, or another power command ran. |
     | `not_saved`, `unavailable` | Skipped: the start of the action could not be saved, or the PC no longer offers it. |

     Treat an unknown one as "did not run". Nothing on this list is ever made up for later.

10. **Approved apps (`apps_state`, `app_result`)** *(M8.6)*

   ```json
   {
     "type": "apps_state",
     "request_id": "a1",
     "allowed": true,
     "apps": [{"id": "5b0c9e1f7a2d4c68", "name": "Brave", "icon": "browser", "pin": true, "running": true}]
   }
   {"type": "app_result", "request_id": "a2", "id": "5b0c9e1f7a2d4c68", "result": "focused"}
   ```

   * `apps_state` answers `apps_get`. Without `request_id` the PC reports a change of the list or the permission, only to a session that has sent `apps_get` or `app_launch`. `allowed: false` comes with an empty list.
   * `apps`: what this phone may open on this route, in the owner's order. Paths, parameters and window titles are never sent. `icon`: `browser`, `player`, `calculator`, `sound`, `editor` or `app`; treat an unknown one as `app`. `pin`: the owner allows it among the phone's favorites. `running`: it has a window now; missing when the PC didn't look or can't tell. *(M9.2)* `can_switch: true`: `start: false` works for it.
   * `app_result.result`:

     | `result` | Meaning |
     |---|---|
     | `focused` | Its open window is in front now. |
     | `opened` | It was started, and its window is in front. |
     | `started` | Windows accepted the start. No window in front was seen yet. |
     | `focus_denied` | It is open, but Windows didn't let its window come forward. |
     | `multiple` | Several windows fit, or the PC can't tell. Nothing was done. |
     | `missing` | The program or its folder isn't there. |
     | `changed` | Something else is at that place now. The owner has to approve it again. |
     | `stale` | No such approved app (any more). |
     | `disabled` | The PC doesn't allow it now. |
     | `locked` | The PC is locked, or another user or a remote desktop has the screen. |
     | `admin` | It asks for administrator rights, or PcRemote itself has them. Neither is passed on. |
     | `busy` | Another launch, a display change or a fullscreen switch is under way. |
     | `failed` | Windows refused. |
     | `unverified` | No answer from Windows in time. It may still open. |

     *(M9.2)* `closed`: it has no window any more, and `start: false` was sent. Nothing was started. `placed`, only after a `display_id`: how the move ended, with the results of item 15.

     The answer can take up to 12 s. Treat an unknown result as `failed`.

11. **Display setup (`display_setup`)** *(M8.7; reply to `display_setup_get`, `display_profile_save`, `display_profile_delete`)*

   ```json
   {
     "type": "display_setup",
     "request_id": "d1",
     "available": true,
     "result": null,
     "revision": "9c41f0de22ab7350",
     "targets": [
       {"id": "1a2b3-1100", "name": "LG 27GL850", "nickname": null, "state": "active", "primary": true,
        "x": 0, "y": 0, "width": 2560, "height": 1440},
       {"id": "1a2b3-1102", "name": "TCL TV", "nickname": "TV", "state": "available", "primary": false,
        "x": null, "y": null, "width": 3840, "height": 2160}
     ],
     "profiles": [
       {"id": "desktop", "name": "Desktop", "state": "ready", "active": true, "primary": "1a2b3-1100",
        "displays": [{"id": "1a2b3-1100", "x": 0, "y": 0, "width": 2560, "height": 1440}], "missing": []},
       {"id": "cinema", "name": "Cinema", "state": "missing", "active": false, "primary": null,
        "displays": [], "missing": ["TV"]},
       {"id": "all", "name": "All displays", "state": "ready", "active": false, "primary": "1a2b3-1100",
        "displays": [{"id": "1a2b3-1100", "x": 0, "y": 0, "width": 2560, "height": 1440},
                     {"id": "1a2b3-1102", "x": 2560, "y": 0, "width": 3840, "height": 2160}], "missing": []}
     ]
   }
   ```

   * `available: false` comes with empty lists and an empty `revision`: the PC couldn't read its displays.
   * `targets`: at most 16 connected displays, the active ones first. `state`: `"active"`; `"available"` (off, can be enabled); `"busy"` (connected, but the graphics card has no free output for one more); `"ambiguous"` (the PC can't tell it from another one, so it doesn't offer it). `x` and `y` are `null` while it is off. `width` and `height` are its preferred size then, or `null`. A display that is in standby or unplugged may not be listed at all.
   * `profiles`: saved ones in the order they were saved, `all` last. `state`: `"ready"`; `"missing"` (a saved display isn't connected, or is on another port now); `"ambiguous"`; `"busy"`. Only a ready one can be applied. `active`: exactly its displays are on with its default primary; they can still be in other places, and applying the profile moves them back. `displays`: what applying it would turn on, with the primary at 0,0; sizes and positions of displays that are off are the PC's best guess. `missing`: names of displays it can't use; `all` can be ready and still leave some out. Treat an unknown `state` like `"busy"`.
   * `result`: `null` for `display_setup_get`, else `"ok"`, `"stale"`, `"not_found"` (no such profile), `"name_taken"`, `"limit"` (12 profiles), `"ambiguous"` (a display in this layout is mirrored or can't be told apart, so it can't be saved), `"busy"` (a display change is under way), `"failed"` (the settings couldn't be written) or `"unavailable"`. Treat an unknown one as `failed`.
   * Keys, ports and paths of monitors stay on the PC.

12. **`windows_state`, `icon`, `cursor`** *(M8.9; optional, answers to §6.4 item 21)*:

   ```json
   {"type":"windows_state","request_id":"w2","window":{"name":"Brave","display_id":"1a2b3-1102","icon_key":"5b0c9e1f7a2d4c68"},"result":"ok"}
   {"type":"icon","request_id":"w4","key":"5b0c9e1f7a2d4c68","png":"iVBORw0KGgo…"}
   {"type":"cursor","x":1204,"y":655}
   ```

   * `window` is `null` when the desktop is in front or the PC can't tell. `name` is the program's, never the window's title. `display_id` and `icon_key` can be missing. A Windows Store app has its registered name or “Windows app”: its caption isn't used, because it can be a document. *(M9.1)* `number`, only for a phone that may see the window list: as in item 14.
   * `result` only answers `window_move`: `"ok"` (read back: the window is there), `"no_window"`, `"not_found"` (no such display), `"busy"` or `"failed"`. Treat an unknown one as `failed`. `window` is what is in front afterwards.
   * `png` is base64, at most 48 KB decoded, or `null` when the PC has no such picture.
   * `cursor` is in the same virtual desktop pixels as `displays`. At most 30 a second, only when it changed, the first one at once.
   * `apps_state` entries can have `icon_key` and, for a running app, `display_id`: the display of its window.

13. **`control`** *(M9.8; optional, only after `auth_ok.turns`)*:

   `{"type":"control","state":"busy","turn":8}`

   * Sent to both phones whenever a turn starts or ends, never per input message. `state`: `"yours"`, `"busy"` (the other phone controls the PC) or `"free"`. Treat an unknown one as `free`.
   * Answer each one with `turn_ack` at once. From `busy` on, send no actions, and give up everything that still waits for an answer: it was not carried out. After it, only a new touch or tap counts, never the rest of an old one.
   * If `turn` went up and the state isn't `yours`, the other phone was in control in between, even if this one never saw `busy`.
   * `busy` is a connected state. It is no reason to reconnect.

14. **`window_list`** *(M9.1; optional, answers §6.4 item 23)*:

   ```json
   {
     "type": "window_list", "request_id": "l1", "allowed": true, "result": "ok", "partial": false,
     "windows": [
       {"ref": "q7Zr0c9KpXw2", "name": "Brave", "number": 1, "display_id": "1a2b3-1100", "state": "maximized", "front": true,
        "icon_key": "5b0c9e1f7a2d4c68", "title": "Harbour timelapse", "app_ids": ["k3f9a1"]},
       {"ref": "Vb31mTq8sLd0", "name": "Spotify", "display_id": "1a2b3-1102", "state": "minimized"}
     ]
   }
   ```

   * `result`: `"ok"`; `"disabled"` (not allowed for this phone, and `allowed` is `false`); `"locked"` (nobody is at the PC's own unlocked screen); `"not_found"` (no such active display, or no such app for this phone); `"busy"`; `"failed"`. Treat an unknown one as `failed`. `windows` is empty unless it is `ok`. An empty list with `ok` and `partial: false` really means that there is no such window.
   * `partial: true`: something may be missing or could not be checked. More windows than fit, the time was up, a program didn't say who it is, or Windows didn't say where the displays are. Say so instead of claiming that nothing is open.
   * `ref` stands for exactly this window in exactly this answer: random, for this connection only, valid for 30 s and only until the next `window_list`. It says nothing about the window. It is good for one `window_action`.
   * `name` is the program's, or the owner's own name for it if one approved app fits; never the caption. A Windows Store app is called by its registered name, or “Windows app”. At most 64 characters. `number` tells windows with the same `name` apart. It stays with its window as long as that is open, so there can be gaps; missing when there is nothing to tell apart.
   * `display_id`: the active display that shows the window. Missing when that isn't certain, for example for a mirrored screen: show it as unknown, never as the main one. For a minimized window it is the display it was on.
   * `state`: `"normal"`, `"maximized"`, `"minimized"` or `"fullscreen"` (borderless and as large as its display: a good guess). Treat an unknown one as `normal`. `front: true` on at most one.
   * `title`: only with the PC's consent, at most 96 characters, without control and text direction characters. Missing also when there is none.
   * `app_ids`: the approved apps that this phone may open and that this window belongs to. Missing when none does.
   * *(M9.2)* `can_act: true` permits listed actions now. Each window's optional `actions` contains only the operations offered for this ref. M9.2 knows `focus` and `move`. M9.3 adds `minimize`, `maximize`, `restore`, `restore_move` and `close`. Ignore unknown values. Never infer support from the PC version or the switch alone.
   * `icon_key`: like in `apps_state`. The list never waits for a picture.
   * At most 64 windows and 48 KiB (UTF-8) in one answer. The window in front is never the one that is left out. The order is stable: a window keeps its place among the others, wherever it is moved.
   * **Without `request_id`** the PC reports a change of its switches: `result` is `null` and `windows` empty. Forget the list. `allowed` says whether a new one may be asked for.
   * Left out on purpose: dialogs (they belong to their window), tool windows, windows of the desktop and the taskbar, hidden ones and those on another virtual desktop, and PcRemote's own.

15. **`window_result`** *(M9.2; answers §6.4 item 24)*:

   ```json
   {"type":"window_result","request_id":"x2","result":"ok","window":{"ref":"m3Xw81hs","name":"Brave","number":2,"display_id":"1a2b3-1102","state":"normal","actions":["focus","move"]}}
   ```

   * `window` is the window as it is afterwards, like in item 14, with a new `ref`. Missing when the PC can't or may not say.
   * `result` may be `ok` (read back), `denied` (Windows refused the operation), `failed`, `gone` (target gone), `expired` (choose again), `unavailable` (not offered now), `not_found` (no such display), `busy`, `locked`, `disabled` or `unverified` (uncertain, may still happen). Treat an unknown one as `failed`.
   * *(M9.3)* Only for `close`, `requested` means Windows queued the request and the window still exists, even if hidden. `gone` means the target disappeared. Neither implies the process exited or changes were saved. `unverified` means check the PC. A missing reply never authorizes a resend.

### 6.6 Mock Backend & Independent Testing Strategy
* **Backend `--dry-run` Mode:** `python -m pcremote --dry-run` runs the full UDP discovery + WebSocket server using `LoggingMockInputController` instead of `Win32InputController`, allowing automated integration tests and Android emulator testing on the developer's PC without hijacking the physical cursor.
* **Android `LoopbackMockTransport`:** Implements the `RemoteTransport` Kotlin interface entirely in-memory so Compose UI tests and offline UI development can exercise discovery, PIN pairing, gesture dispatch, and reconnection flows before connecting to a live Windows host.

---

## 7. Proposed Repository Structure

```text
PcRemote/
├── AGENTS.md
├── CONTEXT.md
├── IMPLEMENTATION_PLAN.md
├── backend/                      # Phase 2 — Owned by Claude (Python 3.11+)
│   ├── pyproject.toml
│   ├── config.example.json
│   ├── src/
│   │   └── pcremote/
│   │       ├── __init__.py
│   │       ├── __main__.py       # CLI entry (--host, --port, --no-pin, --dry-run, --tray)
│   │       ├── config.py         # Config load/save & initial 4-digit PIN generation
│   │       ├── protocol.py       # JSON parsing, schema validation & message dataclasses
│   │       ├── ballistics.py     # 3-zone velocity curve (mm/s) & sub-pixel accumulator
│   │       ├── input_backend.py  # InputBackend protocol + LoggingMockInputController
│   │       ├── win32_input.py    # ctypes SendInput (mouse, wheel, unicode, vk, DPI)
│   │       ├── win32_keys.py     # canonical key name -> VK_* tables, extended-key set
│   │       ├── precision_uia.py  # Optional off-by-default STA UIA gain dampener
│   │       ├── discovery.py      # Asyncio UDP port 9877 discovery responder
│   │       ├── server.py         # WebSocket server (TCP_NODELAY, auth, takeover, cleanup)
│   │       └── tray.py           # Optional system tray wrapper (pystray)
│   └── tests/
│       ├── test_protocol.py
│       ├── test_ballistics.py
│       ├── test_win32_mapping.py
│       ├── test_discovery.py
│       └── test_server.py
└── android/                      # Phase 3 — Owned by Gemini (Kotlin + Compose)
    ├── build.gradle.kts
    ├── settings.gradle.kts
    └── app/
        ├── build.gradle.kts
        └── src/
            ├── main/java/com/pcremote/client/
            │   ├── MainActivity.kt
            │   ├── protocol/Messages.kt
            │   ├── data/
            │   │   ├── SettingsStore.kt
            │   │   ├── UdpDiscoveryClient.kt
            │   │   └── transport/
            │   │       ├── RemoteTransport.kt
            │   │       ├── OkHttpWebSocketTransport.kt
            │   │       └── LoopbackMockTransport.kt
            │   └── ui/
            │       ├── RemoteViewModel.kt
            │       ├── touchpad/TouchpadScreen.kt
            │       ├── touchpad/GestureProcessor.kt
            │       ├── controls/QuickControlsDock.kt
            │       ├── keyboard/KeyboardSheet.kt
            │       ├── connection/ConnectionSheet.kt
            │       └── theme/Theme.kt
            └── test/java/com/pcremote/client/
                ├── ProtocolTest.kt
                ├── GestureProcessorTest.kt
                └── RemoteViewModelTest.kt
```

---

## 8. Known Limitations

1. **Windows UIPI (User Interface Privilege Isolation):** Because the Python backend runs as a standard (non-elevated) user process for safety and zero-UAC startup friction, Windows blocks `SendInput` when an elevated Administrator window (e.g., Task Manager, Registry Editor, or a UAC prompt) is in the foreground. Users who specifically want to control elevated windows can optionally launch the backend as Administrator.
2. **Router AP / Client Isolation:** Guest Wi-Fi networks or routers with "AP Isolation" enabled block peer-to-peer LAN traffic (both UDP discovery and WebSocket TCP connections). Both PC and phone must be on the same standard home LAN/VLAN.
3. **3D Games Using Raw Relative Mouse Input (`WM_INPUT`):** The default `absolute_delta` mode targets desktop/TV web browsing with zero OS double-acceleration; 3D first-person games that ignore cursor coordinates require switching `"mouse_mode"` to `"relative_raw"` in `config.json`.

---

## 9. Open Decisions for User Approval

1. **Optional UIA Precision Assistance (Milestone M2.8):** Recommend **skipping M2.8 for the initial MVP** (or keeping it strictly optional and disabled by default), relying on Zone 1 (`< 12 mm/s`) of the adaptive acceleration curve so Chrome/Edge never incur UIA accessibility serialization overhead during TV video streaming.
2. **Default Home PIN Behavior:** Default to generating a simple 4-digit PIN once on first server launch (entered once on Android and remembered forever, with `--no-pin` available), **or** default to `auth_required: false` out of the box for instant zero-PIN connection on home Wi-Fi.
3. **System Tray Wrapper:** Whether a minimal system tray icon (`pystray` + `Pillow` via `--tray`) is desired in Phase 2 M2.7, or if a simple console/shortcut script is preferred.

---

## 10. Current Project Status

**[PcRemote v1.5.3 release notes](docs/releases/v1.5.3.md) (2 January 2027 — urgent production fix).** Audited published `v1.5.2` assets against `v1.5.1`. Verified `v1.5.2` `PcRemote.apk` was a clean production release (`com.pcremote.client`, `105029`, `IS_PREVIEW=false`, persistent RSA-4096 cert `a9bbbc84...`) and `v1.5.2` `PcRemote.exe` packaged `pcremote_exe.py` with production PE metadata, but `app_profile.is_preview()` dynamically trusted `os.environ["PCREMOTE_PREVIEW"]` even inside frozen `PcRemote.exe` while `win32_launcher.clean_environment()` failed to strip `PCREMOTE_PREVIEW` from child apps launched by `PcRemote-Preview.exe`. Locked production mode in frozen binaries and `pcremote_exe.py`, stripped `PCREMOTE_PREVIEW` in `clean_environment()`, preserved explicit `pcremote_preview_exe.py` isolation, and added backend/Windows/Android CI release guards. Tag `v1.5.3` supplies `1.5.3` and Android version code `105039`.

**[PcRemote v1.5.2 release notes](docs/releases/v1.5.2.md).** The production release combines the Antigravity UX baseline and Astra validation changes, including the experimental split browser dock. The tag supplies `1.5.2` to both production builds and Android version code `105029`.

**2 January 2027 — [Post-UX validation](docs/post-ux-validation.md).** Preserved Antigravity's preview in `4ef01f0`. Changes on `codex/post-ux-validation` at `1e876dc` reuse v1 for contextual Favorites, the single-screen map, WMI fallback, browser access through More, Jump refresh on fullscreen transitions and reversible header swipes. The [checkpoint](docs/post-ux-progress.md) covers the preview upgrade and hardware limits.

**2 January 2027 — [Post-audit feature validation](docs/post-audit-validation.md).** Browser probe failures refuse the shortcut. Picker icon reads run off Tk. Windows cancellation overrides late power results and Android preserves reboot waits. The updater guards foreground checks, dismissal, version consistency and cancellation through installer handoff. No v1 change. Local automated checks passed with conditional skips. See the [checkpoint](IMPLEMENTATION_PLAN.md#post-audit-feature-validation) for device checks and the separate release handoff.

**Established feature refinement.** [Measurements and validation](docs/feature-refinement.md) and [checkpoint](IMPLEMENTATION_PLAN.md#established-feature-refinement). Preserved the three-zone pointer curve and v1 wire format. Fixed elapsed time within a touch, two-phone pointer isolation, rejected display jumps, media selection and late focus, and logical window sizing across monitors. Local automated checks and v1.3.0 interoperability passed. Phone, PC and TV acceptance remains open.

**In-app Android update mechanism (1 January 2027).** Implemented a lightweight, verified in-app updater for the Android client reusing the existing OkHttp + `kotlinx.serialization-json` stack (zero new dependencies, no background services, no extra servers, no protocol v1 changes; [docs/frontend/in-app-updates.md](docs/frontend/in-app-updates.md)):
* **GitHub Releases API & caching (`data/update/UpdateModels.kt`, `data/update/GitHubReleaseClient.kt`, `data/update/UpdateCache.kt`, `ui/update/AppUpdater.kt`):** Queries `https://api.github.com/repos/MONHuN23/PcRemote/releases/latest` (rejecting drafts, prereleases, and non-stable SemVer tags) with `ETag` / `If-None-Match` (`304 Not Modified`), private `SharedPreferences` cache (`pcremote_update_cache`), 12-hour optional foreground auto-check (`SettingsStore.autoCheckUpdates`, default on), 1-hour error backoff, and GitHub rate-limit awareness. Enforces strict HTTPS + official GitHub host allowlists across initial URLs and explicit redirect hops (`followRedirects = false`, max 5 hops) with bounded response sizes.
* **Integrity, compatibility & signing verification (`data/update/ApkVerifier.kt`, `data/update/ApkInstaller.kt`, `AndroidManifest.xml`, `res/xml/update_file_paths.xml`):** Streams `PcRemote.apk` while verifying SHA-256 against `PcRemote.apk.sha256` (and cross-checking GitHub API `digest` if present, refusing missing/conflicting hashes), inspects the archive via `PackageManager.getPackageArchiveInfo` to enforce package identity (`com.pcremote.client`), signing certificate consistency (supporting V3 rotation lineage, failing closed on missing certs, distinguishing debug-to-release migration from unexpected mismatches), `minSdkVersion`, monotonic `versionCode`, and exact tag/`versionName` match, then re-verifies SHA-256 + archive right before handing a `<cacheDir>/updates/`-scoped `FileProvider` URI to Android's native package installer (with graceful `canRequestPackageInstalls()` permission guidance, cancel/cleanup, and zero silent installation). Also fixed `android/app/build.gradle.kts` to strip UTF-8 BOMs from Windows-edited `android/keystore.properties`.
* **Consistent non-intrusive UI (`ui/connection/UpdateSettings.kt`, `SettingsSheet.kt`, `ControlsSheet.kt`, `TopStatusBar.kt`, `RemoteViewModel.kt`, `MainActivity.kt`):** Added **Settings → Check for updates → App updates** showing installed version, available version, release notes, manual check, automatic-check toggle, progress/cancel, verification status, permission guidance, and error/mismatch handling, plus a quiet dot on the **Controls** header icon and a dismissible **Update available** entry in **Controls** when an unseen compatible release is ready.
* **Validation & remaining device checks:** Targeted Android validation passed **114/114 tests** (18 new tests in `UpdateCoreTest`, `AppUpdaterFlowTest`, `UpdateUiTest` + 96 existing regression tests including `MockupMatchTest`, `ConnectionSheetTest`, `ControlsTest`, `ForgetPcTest`, `RemoteViewModelTest`, `AdversarialRegressionTest`, `ConnectionNoticeTest`) and `lintDebug` (0 errors, 0 new warnings in updater files), with rendered screens (`update-available.png`, `update-downloading.png`, `update-ready.png`) visually verified. End-to-end live GitHub download, real Android `PackageManager` V2/V3 archive cert parsing, native package installer / unknown-sources settings UI, and real in-place upgrade preservation remain pending production signing credentials and physical-device testing.

**Pre-release distribution, signing & metadata prep (1 January 2027).** Prepared Android release signing, Windows executable metadata, Authenticode research, and native Windows test verification ahead of the next combined release (no release published, no external signing service purchased or integrated, no application source code modified):
* **Android persistent release signing (`android/app/build.gradle.kts`, `android/keystore.properties.example`, `.github/workflows/android.yml`, `.gitignore`, [docs/frontend/release-signing.md](docs/frontend/release-signing.md)):** Configured V2/V3 release signing driven by `PCREMOTE_KEYSTORE_*` environment variables (CI priority) or gitignored `android/keystore.properties`, with fail-fast checks on partial configuration, missing keystores, or `-Ppcremote.requireReleaseSigning=true` (never silently falling back to debug signing). PRs and branch pushes continue building `assembleDebug` without secrets; `v*` tags (and manual `workflow_dispatch` with `release_signing=true`) decode the keystore from `ANDROID_KEYSTORE_BASE64` into `$RUNNER_TEMP` with `0600` permissions, compute monotonic `versionCode` / `versionName` from the tag, verify the release APK via `apksigner` (rejecting `CN=Android Debug`), and clean up the temporary keystore in `if: always()`. Verified with Gradle `--dry-run` across fail-fast missing-config, partial-config, and disposable temporary PKCS12 keystore cases.
* **Windows PE version & product metadata (`backend/packaging/make_version_info.py`, `.github/workflows/backend.yml`, `backend/tests/test_packaging.py`):** Added deterministic PyInstaller `VSVersionInfo` generation from `pyproject.toml` / `--version` (numeric 4-tuple + full semver display string + `CompanyName`, `FileDescription`, `InternalName`, `LegalCopyright`, `OriginalFilename`, `ProductName`) wired into Windows CI via `--version-file version_info.txt` with post-build `FileVersionInfo` verification. Verified with `test_packaging.py` (12/12 passed, including loading through PyInstaller's `load_version_info_from_text_file` and `.toRaw()`).
* **Authenticode / SignPath investigation ([docs/backend/release.md](docs/backend/release.md) §4):** Documented eligibility, cost, and CI integration trade-offs for SignPath Foundation (free OSS tier; repo currently lacks an OSI-approved `LICENSE` file and published signing policy), Microsoft Artifact Signing / Trusted Signing (individual Entra Verified ID enrollment restricted to US/Canada residents; EU developers require a registered organization at $9.99/mo Basic), Certum Open Source SimplySign Cloud HSM (~€49/yr, open to individual EU OSS developers, no official GitHub Action), and commercial OV/EV Cloud HSM options.
* **Native Windows verification of previously sandbox-blocked tests:** Re-ran the 3 targeted tests natively outside the sandbox — `test_apps.py::test_real_windows_files`, `test_desktop.py::test_winreg_run_key_roundtrip`, and `test_window_desk.py::test_real_icons_and_names` all **passed (3/3 in 0.48 s)**, confirming the earlier failures were strictly sandbox permission boundaries.
* **Remaining user prerequisites before cutting the combined release:** Generate the persistent Android release keystore locally outside the repo, back it up securely, add the 4 `ANDROID_KEYSTORE_*` GitHub repository secrets, optionally test via `workflow_dispatch` (`release_signing=true`), decide on a Windows Authenticode path (e.g. adding an OSI `LICENSE` file for SignPath Foundation), and run the final combined build/validation + tag when ready.

**Reconnection behavior & UI polish (1 January 2027).** Investigated and resolved reconnection UI animation issues and intentional-vs-unexpected disconnect handling across Windows and Android (`PROTOCOL_VERSION` stays `1`; additive WebSocket close `1001` reasons `PC_SHUTTING_DOWN`, `PC_RESTARTING`, `PC_SLEEPING`, `PC_HIBERNATING` in §6.5 item 3):
* **Reconnection UI (`ConnectionNotice.kt`, `PowerMenu.kt`, `TopStatusBar.kt`, `ConnectionSheet.kt`):** Replaced the stationary `Glyphs.Loader` icon and jumping `attempt / 3` bar with `SpinningLoader` (graphics-layer rotation) and `IndeterminateProgressBar` (draw-phase dual-wave sweep on `Canvas`, visible from frame 0). Both run with **0 extra recompositions** across 120 animation frames (`ConnectionNoticeTest.spinnerAndIndeterminateBarAnimateWithoutExtraRecompositions`) and remain mounted across attempts without resetting. Added smooth state transitions (`AnimatedContent` keyed on discrete notice mode) and harmonized connection-state labels (`PC powered off`, `PC sleeping`, `PC hibernating`, `PC restarting`) across header, pad, and Connect to PC.
* **Intentional vs. unexpected disconnect (`win32_power_events.py`, `power.py`, `server.py`, `OkHttpWebSocketTransport.kt`, `RemoteViewModel.kt`):** Added a zero-polling Win32 hidden top-level window (`Win32PowerEventWatcher` + `RegisterSuspendResumeNotification`, disabled in `--dry-run`) that watches `WM_ENDSESSION` (ignoring `ENDSESSION_LOGOFF`, allowing `WM_QUERYENDSESSION`, notifying phones on `WM_ENDSESSION(FALSE)` cancellations) and `PBT_APMSUSPEND`, flushing explicit `1001` close reasons (bounded 0.4 s) and releasing held buttons while keeping the server listening across sleep. Android tracks acknowledged `power_result` / `timer_state` transitions and peer close reasons (in both `onClosing` and `onClosed`) under the transport lock: acknowledged or OS-broadcast shutdown/sleep/hibernate transitions to `PowerOffline` with zero reconnect attempts or UDP scans; restart enters `RestartWaiting` (15 s initial grace wait) followed by 6 bounded gentle attempts (`10–20 s` spacing, immediately cancellable, pauses cleanly in background); unacknowledged/failed/cancelled/expired power transitions and unexpected network/server failures retain normal 3-attempt auto-reconnection without falsely claiming powered off.
* **Validation:** Backend `test_power.py` 61/61 passed plus full non-Tk suite 1,687 passed / 18 skipped (only 3 unrelated sandboxed Win32 OS checks failed: `mklink`, HKCU Run-key, `GetGuiResources`) and real x64 `Win32PowerEventWatcher` `WNDPROC` lifecycle smoke passed. Android 565 tests (560 passed, 5 opt-in live skipped, 0 failed), `assembleDebug`, and `lintDebug` (0 errors, 15 warnings, 1 hint) passed; visually verified generated renders (`pad-trying.png`, `power-trying.png`, `power-off.png`, `power-asleep.png`). Real-device validation on physical phone + Windows PC remains pending (manual Windows Start-Menu shutdown/sleep/cancel, Modern Standby sleep/wake, real PC reboot timing, and 60–120 Hz visual smoothness).

**Windows startup & Defender investigation (v1.4.0, 1 January 2027).** Investigated why deployed `C:\PcRemote app\PcRemote.exe` (`577b983d...`, local Python 3.12.16 build) was not running after passing its initial health check, and why Defender quarantined `v1.3.0`. Concrete evidence showed two separate causes: (1) `v1.4.0` was **not** blocked or killed by Defender (zero 1116/1117 detections, zero crashes/WER events, intact file, both local `577b983d...` and CI `4066924d...` scan clean with `MpCmdRun -DisableRemediation`); its post-deploy process was terminated abruptly on command-shell/Job-Object exit, leaving `%TEMP%\_MEI000007d82` orphaned with no `quitting` log. (2) Defender's `Trojan:Win32/Wacatac.B!ml` (ThreatID `2147735505`, FastPath cloud ML) specifically hit `v1.3.0` (`c5331a8f...`); empirical scans under Defender `1.469.72.0` confirmed `v1.1.1`, `v1.2.0`, and `v1.4.0` clean while `v1.3.0` is flagged, with zero dependency, packaging, or CI runner changes across `v1.1.1`–`v1.4.0`. Root vulnerability is unsigned PyInstaller `--onefile` packaging with blank PE `VersionInfo`. Verified detached startup (`Win32_Process.Create`), sustained operation, and `/health` HTTP 200 with Defender real-time/behavior/IOAV enabled. Documented findings and permanent options (code signing, WDSI submission, PE metadata / `--onedir` installer) in [docs/backend/release.md](docs/backend/release.md); no source or build changes made.

**Browser controls and installed apps (v1.4.0, 1 January 2027).** Built on top of the performance and reliability audit (`codex/performance-reliability`, base `47d59cd`). Adds LAN-only contextual browser shortcuts for foreground Chrome, Edge and Brave windows (optional `media_session.browser`, 8 s connection-local `media_state.browser_ref`, `browser_action`, `BROWSER_UNAVAILABLE`; `PROTOCOL_VERSION` stays 1) with last-tab protection verified non-destructively against real Chrome (`TabContainer`), Brave (`BraveTabContainer`) and Edge (`EdgeTabContainerImpl`) (1 tab refused, 2 tabs accepted). Adds on-demand local installed-app discovery in the PC picker (`installed_apps.py`, `gui_picker.py`) with multi-select, revalidation before saving and launch permissions off by default. Combined v1.4.0 automated gate: Windows 1,713 passed, 18 skipped (39/39 `test_gui_window.py` passed on isolated rerun → 1,714 effective passes, 17 skips; HKCU passed), Android 552 passed, 3 skipped, 0 failed (lint 0 errors, 21 warnings, 1 hint), PIN (2/2), two-phone turns (2/2) and both v1.3.0 client/server loopback pairs (2/2 each) passed. Real phone/TV hands-on checks remain pending.

**Performance and reliability audit (1 January 2027).** Code, benchmarks and automated checks complete on `codex/performance-reliability` based on `47d59cd`. Android redraws finger motion without a screen composition change, asks for the foreground window on opening, defers late startup while backgrounded and cancels unfinished sockets. Windows reads mixer fields together, shares display label lookups and drops stale playback and volume work across handover. Protocol v1 unchanged. Both v1.3.0 client/server pairings passed loopback checks. [Measurements and reproduction](docs/performance.md) cover automated results and outstanding §E hardware checks. Real Wi-Fi latency, power and sustained resource use remain unmeasured.

**M9.3 — Minimize, maximize, restore and close one window (31 December 2026).** Code and automated tests are done. A minimized window can be restored and moved; close is asked once on the phone and posted once, and a save prompt stays on the PC. Not tried with real programs, PC or phone (C4).

**M9.2 — Select, switch to and move one window (31 December 2026).** With the new switch **Manage individual windows** on (off by default; needs the list and the PIN), a row in **Windows** opens the window's details: bring it to the front, or move it to a display without bringing it forward. In **Apps** a running app has two targets: the row switches to it and never starts it again, the button with the number of windows opens the details or a picker. An app's destination display now moves exactly the window that the PC brought forward (W1). Also repaired: a late step after the session is gone (W2), a maximized window that wasn't maximized again after a move (W4 in part), and a closed app that a tap on its running row started again (W6). One change of windows at a time, checked before every step, read back, never repeated. Minimized and fullscreen windows can only be brought forward; moving them, size and close are M9.3. Additive wire changes: `auth_ok.window_actions`, `window_action`, `window_result`, `window_list_get.ref`, `window_list.can_act`, `actions`, and `start`, `display_id`, `closed`, `placed`, `can_switch` for apps; `PROTOCOL_VERSION` stays 1. Needs the new exe and the new APK. Details: [window-actions.md](docs/backend/window-actions.md). Automated tests, rendered screens and a live dry run only; the [hands-on steps](research/OPEN_QUESTIONS.md#r9-w-b) are open.

**M9.1 — A shared, read-only window list (31 December 2026).** With **List individual windows** on in the PC window's new **Permissions** page (off by default; needs the PIN), the phone's **Windows** page gets **Active** and **By display**: every open window under the display it is on, with a number for windows of the same program, its state and which one is in front. **Show short window titles** is a second switch, also off. What is missing or not certain is said, never guessed. It only reads: choosing, switching to and moving a listed window comes with M9.2. Additive wire changes: `auth_ok.window_list`, `window_list_get`, `window_list` and `windows_state.window.number` (§6.4 item 23, §6.5 item 14); `PROTOCOL_VERSION` stays 1. Not over Tailscale, not while the PC is locked. Also repaired: a Store app's caption no longer becomes its name (W3), an icon that fell out of the PC's memory is read again (W5), and a phone only gets icons it was told of. Needs the new exe and the new APK; with an older one the page is as before. Details: [window-list.md](docs/backend/window-list.md). Automated tests, rendered screens and a live dry run only; the [hands-on steps](research/OPEN_QUESTIONS.md#r9-w-a) are open.

**M9.8 — Two phones taking turns (31 December 2026).** With **Two phones** on in the PC window (off by default; needs the PIN), two phones on the home network stay connected and the first action takes control. The other phone shows "The other phone is in control", keeps its own panels and **Disconnect**, and may act 1.5 s after the last action, with a fresh touch. A held button, a request still under way or a display trial keeps the turn. Late frames are dropped, a third phone is turned away, and each phone has its own sensitivity, cursor lock and answers. Additive wire changes: `auth.share_id`, `auth_ok.turns`, `control`, `turn_ack`, close code `4003` (§5.5, §6.4 item 22, §6.5 item 13); `PROTOCOL_VERSION` stays 1. With the switch off, an older app or the remote route everything works as before, with `4002`. Needs the new exe and the new APK. Details: [two-phones.md](docs/backend/two-phones.md). Automated tests, rendered screens and a live dry run with two clients only; the [hands-on steps](research/OPEN_QUESTIONS.md#r9-c-i) are open and 1.5 s is a trial value.

**M9.7 — Three attempts and Cancel (31 December 2026).** The phone no longer dials an unavailable PC forever. A cycle has three attempts of at most 8 s, shown as "Attempt n of 3" with **Cancel** on the pad and in **Connect to PC**, then **PC unavailable** with **Retry** and **Switch PC**. Wi-Fi, VPN, rotation and coming back to the app give no extra attempts. After the third the phone looks once for a PC with the same name at a new home address and only offers it. After a restart of the PC, **Reconnect** has to be tapped. `4001`, `4002` and the remote stops are unchanged. Android only: no wire, config or PC change. Automated tests, rendered screens and a live dry run only; the [hands-on steps](research/OPEN_QUESTIONS.md#r9-c-h) are open.

**M9.6 — Forget PC (31 December 2026).** Every address the phone has saved can be forgotten in **Connect to PC**, also offline, after a question that names the PC, route and address. A connection or a dial to it ends first and nothing else is dialed instead. The other route, its PIN, Drag Lock and the preferences stay; favorites go only with the last address of that PC. The sheet was redrawn after the M9 prototype, with **Remote access** as its own page. Android only: no wire, config or PC change, and the PC is not told. Automated tests, rendered screens and a live dry run with and without PIN only; the [hands-on steps](research/OPEN_QUESTIONS.md#r9-c-g) are open.

**31 December 2026 — Connection planning only.** [M9.7–M9.8](IMPLEMENTATION_PLAN.md#m96) propose a cancellable three-attempt cycle and optional [two-phone control](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#turns) (both since implemented, see above). [R9-C](research/OPEN_QUESTIONS.md#r9-c) records the findings and pending checks. No contract or runtime change at that time.

**30 December 2026 — R9 research checkpoint only.** [Individual windows and TCL inputs](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md) reviews the M8.9 stack at `7c7e130`. [M9](IMPLEMENTATION_PLAN.md#m9) proposes one shared selection for Apps and Windows, with separate TV qualification under X5/X6. [W1–W6 and device checks](research/OPEN_QUESTIONS.md#r9) distinguish mock observations from open hardware questions. No feature, §6 contract, permission, dependency or implementation milestone changed. The actual PC HDMI port, direct input selection and safe standby on the 55C6K are unverified.

**M8.9 — The phone matches the prototype (30 December 2026).** Every panel was compared with [the approved M8 prototype](docs/mockups/pcremote-m8-interactive.html) screen by screen and redrawn: Controls, Settings and its pages, Sleep timer, Windows, Displays and profiles, Apps and favorites. Apps show their own icons, read from the approved program. **Windows** shows the app in front and its display, moves it to a named display and gets a window back from the TV. **Show desktop** is Win+D. The touchpad and the display map show where the PC's cursor is. The pad ends above an open panel. Additive wire changes: `auth_ok.windows` and `cursor`, `windows_get` / `window_move` / `icon_get` / `cursor_watch`, `windows_state` / `icon` / `cursor`, and `icon_key` and `display_id` in `apps_state` (§6.4 item 21, §6.5 item 12); `PROTOCOL_VERSION` stays 1. Needs the new exe and the new APK; older ones show simple icons and none of the new parts. Left out: the TCL TV entry (its own milestone). Automated tests, rendered screens and a live dry run only. The [hands-on steps](research/OPEN_QUESTIONS.md#r8-m-m89) are open.

**M8.3 — Remote access over Tailscale, off by default (30 December 2026).** The PC used to accept `100.64.0.0/10` like the home network. It now refuses that range until the owner opens **Settings > Tailscale**, approves one phone address and turns it on; the PIN is always required there. The phone saves a second, separate address with its own PIN entry, opens it only through the VPN and never falls back. Clipboard and display names need a permission each, layout changes stay at home. **Whoever already uses PcRemote over Tailscale has to allow it once on the PC and enter the PIN again.** Additive wire changes: `can_switch`, `result: "not_allowed"`, close reason `REMOTE_ACCESS_OFF`, `403` for the shared range (§6.2, §6.4, §6.5); `PROTOCOL_VERSION` stays 1. Automated tests and a loopback run only; the real network check (3a) is open ([steps](research/OPEN_QUESTIONS.md#r8-n-m83)).

**M8.4 — One Controls panel (30 December 2026).** The phone's Settings button became **Controls**, after the approved prototype: Displays, the three window moves, Power and Settings, each only where this PC can do it. The last quick button can open it. M7.12 (Power) is part of this stack and stays off over the Tailscale route. No wire change. Automated tests and rendered screens only; the [hands-on steps](research/OPEN_QUESTIONS.md#r8-d-m84) are open.

**M8.5 — One PC-owned sleep timer, off by default (30 December 2026).** Sleep, shut down or hibernate in 1 s to 24 h, from Controls > Power & timer on the phone. The PC runs the timer, so the phone may go. It needs **Sleep timer** and **Require PIN** in the PC window and a phone that logged in with the PIN; it is refused over the Tailscale route. It acts once or not at all: nothing missed is made up for. The PC window and tray show, warn and cancel. While it runs, sleep, restart and shut down from the Power menu are refused. Additive wire changes: `auth_ok.timer`, `timer_get` / `timer_set` / `timer_cancel`, `timer_state`, `power_result` `timer_active` (§6.4 items 17 and 18, §6.5 items 7 and 9); `PROTOCOL_VERSION` stays 1. New config keys `timer_enabled` and `sleep_timer`. Automated tests, rendered screens and a live dry run with and without PIN only; no real PC slept or shut down. The [hands-on steps](research/OPEN_QUESTIONS.md#r8-p-m85) are open, hibernate among them.

**M8.6 — Approved apps, off by default (30 December 2026).** The owner approves up to 12 programs in the PC window under **Settings > Approved apps**, each with its own permission, and another one for Tailscale. The phone lists them under Controls > Apps and shows up to four favorites per PC at the top of Controls. A tap brings the one open window forward or starts the program once. The phone sends only the entry's ID. Several windows, a changed program, a locked PC or missing rights mean that nothing starts, and a lost answer never leads to a second try. Additive wire changes: `auth_ok.apps`, `apps_get` / `app_launch`, `apps_state` / `app_result` (§6.4 item 19, §6.5 item 10); `PROTOCOL_VERSION` stays 1. New config keys `launcher_enabled`, `remote_launcher_enabled` and `apps`. Automated tests, rendered screens and a live dry run with and without PIN only; no real app was started. The [hands-on steps](research/OPEN_QUESTIONS.md#r8-a-m86) are open.

**M8.8 — Codex after wake, no code (30 December 2026).** The host that the phone's ChatGPT connects to is the ChatGPT desktop app, a Store package. Whether it reconnects after sleep has to be tried first ([steps](research/OPEN_QUESTIONS.md#r8-s-m88)). No Codex button was built, and no automatic route choice: neither has the evidence the plan asks for. No wire, config or dependency change.

**M8.7 — Desktop, Cinema and All displays (30 December 2026).** The Displays panel also lists connected displays that are off, each with **Enable**, and has a page of display profiles. A profile remembers which displays are on, their positions and the primary one; **All displays** is worked out from what is connected. A tap shows what would change, **Try layout** starts the usual 15 seconds with Keep / Revert. A display that is missing or can't be told apart makes the profile unusable, and no other one takes its place. The PC window can save, edit and try profiles, too (**Settings > Display profiles**). At home only. Additive wire changes: `auth_ok.display_setup`, `display_setup_get` / `display_profile_save` / `display_profile_delete` answered by `display_setup`, `set_display_config` with `enable` and `profile`, result `stale` and `change_detail` `adjusted` (§6.4 item 20, §6.5 items 6 and 11); `PROTOCOL_VERSION` stays 1. New config key `display_profiles`; it holds monitor keys, not Windows' runtime IDs. Automated tests against a fake of the Windows display calls, rendered screens and a live dry run with and without PIN only; no real display was changed. The [hands-on steps](research/OPEN_QUESTIONS.md#r8-d-m87) are open.

**M8.2 — Honest display changes (30 December 2026).** The PC reads the displays back after every change, save and undo, and reports only that. Windows calls never overlap, also after a timeout. Keep is refused after the deadline and after a hot-plug. Phone and PC window ask Keep / Revert above everything else, with the PC's remaining time, and keep a note while something is wrong. Additive wire fields `remaining_ms` and `change_detail` (§6.4 item 16, §6.5 item 6); `PROTOCOL_VERSION` stays 1, and phones and PCs from before M8.2 work with the new ones (live dry run, with and without PIN). Automated tests only, no real display was changed; the [hands-on steps](research/OPEN_QUESTIONS.md#r8-d-m82) are open.

**M8.1 — Window recovery (30 December 2026).** Displays says “Disconnect from desktop” instead of “Turn off”, stays reachable with one active screen, and can move the front window. Previous app and Move window left/right are pinnable shortcuts. No wire change (existing `key`). Automated tests only; the hands-on check (1c) is open.

**30 December 2026 — Research checkpoint only.** [M8 candidates](IMPLEMENTATION_PLAN.md#m8) cover [couch controls](research/CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md) and [remote access](research/REMOTE_ACCESS_RESEARCH.md). The [findings and hardware checks](research/OPEN_QUESTIONS.md#r8) remain open. The baseline is `v1.1.1`, with M7.12 reviewed separately in [PR #29](https://github.com/MONHuN23/PcRemote/pull/29). No feature, §6 contract, dependency, scope exclusion or milestone status changed.

**M7.12 — Power button (25 December 2026).** The phone's header has a Power button with Lock, Sleep, Restart and Shut down, after the approved mockup. Restart and Shut down ask first. The header buttons are icons only, so the PC's full name fits. Additive wire changes (§6): `auth_ok.power`, `power`, `power_result`, `lock_state`. Older PCs show no Power button. Checked with automated tests, rendered screens and the dry-run server. Not yet tried on a real phone and PC.

**M7.11 — Media controls v2 (24 December 2026).** The phone's main screen and Media panel follow the approved "Media controls v2" mockup: one row under the pad with playback, fullscreen and Jump, a list of places and a video card that open on the pad, a draggable timeline, a mute button for one app and mute states that stay visible. Additive wire changes (§6): `fullscreen` also works on `jump`, `set_app_volume.muted`, `app_muted`, `system_muted`, and `seek` accepts up to one day. Older PCs and phones keep working without them. Checked with automated tests, rendered screens and the dry-run server. Not yet tried on a real phone and PC.

**M7.10 — Fullscreen in any web player (24 December 2026).** "Jump and fullscreen" and the quick fullscreen button now press the player's own fullscreen button, with F as the fallback, and check that the window became fullscreen. There are no rules for single sites. Fullscreen Brave videos no longer disappear from the Jump list. `fullscreen_ok` changed its meaning (§6), no new fields. Checked in real Brave on the user's PC with Videa, Indavideo and YouTube, and with two fullscreen videos on two displays. Also checked from the Android app on a phone against the new server. Adult sites and the TV still need the user's check.

**M7.9 — Jump to browser tabs with sound (23 December 2026).** The phone's Jump list shows every browser tab that makes sound, on every display, also in the background. A tap shows that tab on the PC, moves the cursor there and focuses the page. The frame button also makes the video fullscreen. New optional messages: `list_tabs`, `jump_tab`, `media_tabs`, `can_list_tabs` (§6). Checked with fakes, in Windows CI with real Chrome and Edge, and with a read-only run in Brave on the user's PC. Jumping in Brave and the phone side still need the user's check.

**23 December 2026 — PC server and window fixes (no new fields).** The window and tray keep working through settings changes, which no longer restart the server. Repeated wrong PINs have to wait, clients outside the local network are refused, and a new PIN disconnects the phone. The cursor lock follows a changed display, a slow monitor no longer hides the display list, and a drag ends within seconds when the phone is lost. Checked with fake input on Linux; Windows and phone checks are pending.

**M7.8 — Targeted UI/UX refinement.** Android now uses the approved touchpad playback row, flat Settings, compact connection card, display cards with inline brightness and separated Media sections. The Windows companion uses distinct status, pairing and settings cards. Compared five 393 dp Android renders and the 392 × 952 logical-unit Windows capture. The Android controls use 48 dp minimum targets, and both apps retain their native sheet or window behavior.

Android passed 145 with one opt-in skip. Windows passed 636 core cases with four conditional skips, all 13 widget cases across the final run and targeted rerun, and the optional synthetic capture. Both isolated dry-run loopbacks passed. The debug APK and Windows executable built. Physical acceptance remains pending with the user.

**M7.7 — Automated baseline verified.** Updated Android tests to scroll to the Media player picker and Mute and to check the pinned keyboard actions directly in landscape. The focused run passed 24 cases. Android passed 145 with one opt-in skip, and Windows passed 635 core cases with five conditional skips plus all 13 widget cases. Both application packages and PIN and no-PIN loopbacks passed before M7.8 started.

**Cursor-aware media and Jump to Media.** Automatic controls prioritize the cursor display. Both Android control surfaces offer jumps to located players. The first gate passed 314 focused backend and 132 Android tests. The final gate passed 315 focused backend and 134 Android tests including isolated dry-run WebSocket integration. The Windows executable and debug APK built. Physical checks remain with the user.

**Contextual sliders.** Protocol v1 now includes optional display brightness and app volume. Dry-run simulates two adjustable monitors, one unsupported TV and a demo app mixer. Physical brightness writes and listening checks remain hands-on release checks.

**M7.6 — State-aware fullscreen shortcut.** The touchpad has one fullscreen button and labeled −15s/+15s seek controls. The backend reports the selected browser window's observed fullscreen state when it can match the video to a window. An unknown state uses the generic toggle. Android passed 127 tests with one opt-in loopback skipped. Windows passed 604 tests with six skips. Both packages built. Phone and TV acceptance remain with the user.

**M7.5 — Quick fullscreen and targeted video window.** Toggle fullscreen and Exit fullscreen are available beside the touchpad playback controls. The optional **Focus video for fullscreen** setting sends a targeted media command when the backend advertises the capability. The server resolves the selected browser window on the media worker and verifies foreground focus before sending the key. Android passed 126 tests with one opt-in loopback skipped. Windows passed 603 tests with six skips. Both packages built. Phone and multi-monitor acceptance remain with the user.

**M7.4 — Touchpad playback and page zoom.** The touchpad shows compact seek and play/pause controls for the selected playing or paused media session. Pinch and spread send atomic Ctrl+Minus and Ctrl+Plus key messages to the focused browser. Android automation passed 125 tests with one opt-in loopback skipped. The debug APK built. Windows automation passed 596 tests with six skips, counting the registry check that passed outside the sandbox. Phone and TV acceptance remain with the user.

**UI polish — written gates passed.** Android shares one ordered, fixed shortcut preference between Smart and Live, keeps PC edit pinned, and renders Live feedback inside the native typing surface. Media and Displays have pinned headers and height-limited scrolling bodies. Numbered map tiles match display rows by position while all actions continue targeting the display ID. Card Back uses the existing close paths. See [UI decisions](docs/frontend/keyboard-and-ui.md#reach-and-accessibility).

The complete Android suite passed twice (123 tests each, zero skips), with an isolated fake-input Windows backend in PIN and no-PIN modes. Debug assembly passed. The Windows suite passed 597 tests with five conditional skips. One-thumb, TalkBack and real IME checks remain assigned to the user.

**21 December 2026 — Improvement bundle A–E.** [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) consolidates the completed improvements and remaining UI, fullscreen, zoom and preset gesture work. Implemented mouse recovery, endpoint-bound PIN storage, session cleanup, Drag Lock, local Live preview, draft recovery, PC edits and accessibility changes. The approved v1 extension in §§6.3–6.5 permits only explicit plain-text transfers.

**Automation passed.** Windows 597 passed, 5 skipped including two platform guards, one foreground-dependent UIA case and two opt-in browser checks. HKCU passed outside the sandbox. Android 115 passed, 1 opt-in test skipped in the normal suite. Debug APK built. That integration test passed separately against both PIN and no-PIN dry runs using loopback, fake input and memory clipboard.

**Hardware acceptance pending.** Section E lists pairing, recovery timings, phone gestures, IMEs, TalkBack, real Windows and Android clipboard, video and mixed-DPI TV trials. No hardware measurements or release package were produced.

**23 December 2026 — Media, input and build fixes (no wire change).** Waiting seek taps are added up, one hung app no longer makes every media command fail, and unresponsive windows are left alone. `PcRemote.exe` reads only the `%APPDATA%` config. Refused key releases are retried, brightness and volume steps do less work, and builds use pinned packages with checksums. Checked with fakes; Windows and TV checks are pending.

### Historical checkpoints

* **Phase 1 (Research & Architecture — Gemini):** **COMPLETED.**
* **Phase 2 (Windows Backend — Claude):** **COMPLETED** — M2.1–M2.7 implemented and verified (`287 passed, 1 skipped` in `backend/` `pytest`; M2.8 optional/skipped). Config key for PIN toggle is `auth_enabled` (hello/announce wire field remains `auth_required`).
* **M2.4 notes (no wire change):** `text` line breaks (`\n`, `\r`, `\r\n`) and `\t` are injected as real Enter/Tab key taps (most apps ignore a Unicode `U+000A`); all other characters use `KEYEVENTF_UNICODE` UTF-16 code units. Modifiers map to generic `VK_CONTROL`/`VK_SHIFT`/`VK_MENU` + `VK_LWIN`; `plus`/`minus` map to `VK_OEM_PLUS`/`VK_OEM_MINUS`.
* **M2.6 notes (no wire change):** Before auth, any non-`auth` message gets `error` `UNAUTHORIZED` (malformed frames get their parse error) and the 10 s auth deadline keeps running; the 10 s deadline is total, not per attempt. Wrong PIN: `error` `AUTH_FAILED`, 500 ms delay, close `4001` (reason `AUTH_FAILED`) on the 3rd failure; timeout sends `error` `AUTH_FAILED` then closes `4001` (reason `AUTH_TIMEOUT`). `GET /health` with an `Origin` header also gets `403`; unknown paths get `404`. An `auth` frame on an already-authenticated session is ignored. Session `sensitivity` resets to `1.0` on every new session. permessage-deflate is disabled (tiny frames, lower latency); max frame size 64 KiB.
* **Auto keyboard (post-v0.1.0, additive wire change):** New server -> client `focus` message (§6.5 item 4) so the phone keyboard opens when a PC text field is clicked. Backend: `focus.py` (`FocusWatcher`, sampling thread) + `win32_focus.py` (raw-`ctypes` UI Automation `GetFocusedElement`, no new dependency); config key `focus_detection_enabled` (default `true`), CLI `--no-focus-detect`. Android: `FocusMessage`, `RemoteViewModel` auto-open/close of `KeyboardSheet`. Old clients ignore the unknown type (kotlinx decoding error is caught and the frame dropped).
* **Desktop app (post-v0.1.2, no wire change):** `PcRemote.exe` opens a window (status, IP/port, PIN copy/regenerate, Start with Windows, Auto keyboard, Require PIN) and keeps running in the tray when closed; single instance via loopback `127.0.0.1:39876`; `--gui`/`--no-gui`/`--minimized`. See `docs/backend/desktop.md`.
* **Browser video control (post-v0.1.2, additive wire change):** New client -> server `media_session` (§6.4 item 10) and server -> client `media_state` (§6.5 item 5). Backend: `media.py` (`MediaController` worker thread + timeouts, target choice, `DemoMediaProvider` for `--dry-run`) + `win32_media.py` (WinRT `GlobalSystemMediaTransportControlsSessionManager` via the optional PyWinRT `[media]` extra, bundled in `PcRemote.exe`); config key `media_control_enabled` (default `true`), CLI `--no-media-control`. Android: **Media** button in the top bar opens `MediaSheet` (title, time, -15 s / play-pause / +15 s / previous / next, system volume, session chips). See `docs/backend/media.md`.
* **Phase 3 (Android Client — Gemini):** **COMPLETED** — M3.1–M3.6 implemented under `android/`, verified via `./gradlew testDebugUnitTest` (45 passed, 0 failed), `./gradlew assembleDebug` (`app-debug.apk`), live backend integration check (`LiveBackendIntegrationTest` against `python -m pcremote --dry-run` with PIN auth over UDP `9877` and WebSocket `ws://127.0.0.1:9876/ws`), and installed on physical Android test device via `adb`.
* **Phase 4 (Integration & TV Validation):** **READY TO START** (installed debug APK ready for real-hardware TV testing).
* **Phase 5 (Post-v0.1.5 roadmap, decided 2026-12-19):** **IN PROGRESS.** M5.1, M5.2 and M5.4 are implemented. Phone and TV acceptance remains pending. M5.3 depends on the target hardware checks below. See `IMPLEMENTATION_PLAN.md` Phase 5.
* **M5.1 smart auto-keyboard (additive wire change, `PROTOCOL_VERSION` stays 1):** `focus` gains optional `intent: "open" | "hint"` (§6.5 item 4); `config` gains optional `keyboard_popup_mode` and `sensitivity` becomes optional (at least one field required, §6.4 item 8). Backend: new pure `focus_rules.py` (`is_text_input`, `popup_intent`, `effective_popup_mode`), `FocusWatcher.trigger(click=, shortcut=, point=, smart=)`, `win32_focus.py` reads `BoundingRectangle` (SAFEARRAY of doubles) + `FrameworkId` (BSTR) only for clicks in `smart` mode, `InputBackend.cursor_position()`; config key `keyboard_popup_mode` (default `"smart"`) replaces `focus_detection_enabled` (`false` -> `"disabled"`, still read; `--no-focus-detect` unchanged); the desktop window's Auto keyboard switch writes `"smart"`/`"disabled"`. Android: Settings > Auto Keyboard (Off / Manual / Smart, persisted, sent in every `config`), dot badge on the dock's Keyboard button, 1.5 s re-open cooldown. Compatibility: old phones get `intent` they ignore (they open on every `true`, as before); new phones read a missing `intent` as `"open"`, and old servers ignore `keyboard_popup_mode`. See `docs/backend/focus.md`.
* **M5.2 multi-monitor cursor jump/lock (additive wire change, `PROTOCOL_VERSION` stays 1):** new client -> server `get_displays` / `focus_display {id, lock, jump}` (§6.4 items 11-12) and server -> client `displays` (§6.5 item 6). Backend: `display_backend.py` (`DisplayProvider` seam, geometry helpers, `MockDisplayController` 3-display mixed-DPI desk for `--dry-run`), `win32_display.py` (read-only CCD `QueryDisplayConfig` + `DisplayConfigGetDeviceInfo` names/ids joined with `GetMonitorInfoW` rects and `GetDpiForMonitor` scale), `InputBackend.warp_cursor()` / `set_cursor_lock()` (software clamp with a cached rect, not `ClipCursor`; cleared by `release_all()`). No config key or CLI flag. Android: Displays card (layout map, Jump, Lock), top-bar chip for 2+ displays, Settings > Displays. Compatibility: old phones never send the new types; new phones hide the feature when an old server answers `UNKNOWN_TYPE`. See `docs/backend/display.md`.
* **M5.3 guarded display switching:** *Implemented 2026-12-22 (PR, mocked tests only; real-PC run still open).* Original hardware note: awaiting a paired TV on/standby/wake CCD capture and a controlled TV display-path disable/re-enable on the RTX 3070. On the target PC, both AMD desk monitors were active and the TCL “Beyond TV” target `d762-1100` reported `targetAvailable=false` on all routes. The sandboxed process received `ERROR_ACCESS_DENIED` from `SDC_VALIDATE` for the current layout. The TV needs to be awake on its PC HDMI input and the check run from the interactive Windows session.
* **M5.4 display nicknames (additive wire change, `PROTOCOL_VERSION` stays 1):** `rename_display {id, name}` (§6.4 item 13) sets or clears a nickname in the PC's `display_names` config. The stable CCD key stays on the PC. The phone receives `nickname` and `can_rename` (§6.5 item 6). Android uses the nickname in the card, map, lock status and chip, with a pencil and map long-press for editing. Older servers leave rename controls hidden. The editor lives on the phone.
* **Phase 5 target acceptance:** The written Windows focus and display checks passed with a native Edit control and the two active desk monitors. Hands-on checks remain for Brave/ChatGPT and the other M5.1 IME cases, the M5.2 TV jump/lock/disconnect flow, and M5.4 phone rename/reset, persistence across PC reboot and app reinstall, and mixed-version devices. Follow the Phase 4 TV checklist for release.
* **Phase 5 backend gate:** 560 passed, 6 conditionally skipped, and 1 existing HKCU Run-key test blocked by sandbox permissions. `backend/dist/PcRemote.exe` built with the GUI and WinRT media dependencies.
* **Phase 5 Android gate:** 93 unit and Robolectric tests passed. The written opt-in dry-run integration passed separately against the Windows backend, including the mock TV's rename and reset. `assembleDebug` built `android/app/build/outputs/apk/debug/app-debug.apk`.
* **Phase 6 (TV remote mode, decided 2026-12-19):** The [historical plan](https://github.com/MONHuN23/PcRemote/blob/423727be1d7a82c19d055f81a464494743d807bc/IMPLEMENTATION_PLAN.md#phase-6-tv-remote-mode--tcl-google-tv-over-wi-fi-decided-2026-12-19-late-phase) proposed Android-only v2 pairing, D-pad and volume (M6.1), then text (M6.2). The TV-only certificate exception was never recorded in AGENTS.md §5.1. See [R9](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#tv) and [the current X5/X6 decision tasks](IMPLEMENTATION_PLAN.md#m94) before any implementation. The PC link stays unchanged.

* **M7.2** Media’s Video menu uses session-bound atomic key messages independently of media selection. Focused media and keyboard checks passed. TV and keyboard-layout acceptance is pending.
* **M7.3** Android stores the three fixed gesture presets separately from Drag Lock. Reset preserves its migration state. Three-finger taps use the existing 220 ms multi-touch window and 4.5 mm slop. Horizontal swipes require all three fingers to travel at least 8 mm in the same direction with horizontal travel at least twice vertical travel. Seek uses media-session commands and reports unavailable players. Automated gates passed. Phone accessibility and TV checks remain open.
* **Android audit fixes (2026-12-23, no wire change):** FE-01, 03, 04, 06-13, 15-17, 19-25, the lint part of FE-26, FE-29 step 1, SEC-03, SEC-13 and SEC-18. The app now uses the existing `ping`/`pong` once a second while connected. Media `query` slows from ~1.5 s to 5 s while nothing plays and the Media card is closed (§6.4 still says ~1.5 s). A PC that stops asking for a saved PIN needs one confirmation on the phone. Behaviour: [networking](docs/frontend/networking.md), [touchpad](docs/frontend/touchpad.md), [keyboard and UI](docs/frontend/keyboard-and-ui.md). Checks on a real phone are pending.
