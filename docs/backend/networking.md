# Backend Networking & Tray (`docs/backend/networking.md`)

> **Modules:** `server.py` + `__main__.py` (M2.6 ✅), `discovery.py`, optional `tray.py` (M2.7 ✅) | **Milestones:** `M2.6`, `M2.7`

---

## 1. WebSocket Server (`server.py`)

Built on `websockets >= 14.0` using the modern `websockets.asyncio.server.serve` API.

### Class & Methods (`PcRemoteServer`)
* `__init__(config: ServerConfig, input_backend: InputBackend, ballistics: PointerBallistics | None = None, *, hostname=None, auth_timeout=10.0, auth_fail_delay=0.5, max_auth_attempts=3)` — `ballistics` defaults to `PointerBallistics.from_config(config.ballistics)`; raises `ValueError` if auth is enabled with an empty PIN. The keyword-only knobs exist so tests run fast.
* `port` property — the actually bound TCP port (tests use `ws_port=0`). `active` — the current authenticated `ServerConnection` or `None`. `sensitivity` — session gain multiplier set by `config` messages.
* `async start() -> None` / `async stop() -> None`
* `process_request(connection, request)` — Note: **modern `websockets` 14+ signature** `(connection, request)`:
  * `GET /health` → returns `200 OK` JSON (`{"status": "ok", "app": "pcremote", "version": 1, "hostname": ...}`).
  * Any request carrying an HTTP `Origin` header → returns `403 Forbidden` (blocks browser CSWSH).
  * `/ws` → returns `None` to proceed with WebSocket upgrade.
* `async handle_connection(connection)` — Single-argument modern handler:
  1. Immediately set `sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)` on the underlying TCP socket.
  2. Send `hello` (`version`, `hostname`, `auth_required`).
  3. If `auth_required` is `false`, immediately send `auth_ok`; otherwise wait up to `10s` for `auth` (max 3 attempts; wrong PIN sends `error(AUTH_FAILED)`, waits `500 ms`, closes with `4001`).
  4. **Clean Session Takeover:** If another authenticated session is active, call `input_backend.release_all()`, close the old socket with code `4002` (`"REPLACED_BY_NEW_SESSION"`), and promote this connection.
  5. Dispatch loop: parse JSON via `parse_client_message`, return `error` on `INVALID_JSON` / `UNKNOWN_TYPE` / `INVALID_PAYLOAD` **without** disconnecting authenticated clients.
  6. `finally:` block (always runs on disconnect, error, or takeover): if this connection is still the active session, call `input_backend.release_all()` and `ballistics.reset()`.

### Implementation notes (M2.6)
* `set_tcp_nodelay(connection)` (module function) is called first in the handler, before `hello`.
* `process_request` order: `Origin` present → `403` (also for `/health`); `/health` → `200` `application/json`; `/ws` → upgrade; anything else → `404`. Query strings are ignored.
* Auth: the 10 s deadline covers the whole exchange. Pre-auth non-`auth` messages get `error(UNAUTHORIZED)`; malformed frames get their parse error; neither counts as a PIN attempt. PIN compare uses `secrets.compare_digest`. Close reasons: `AUTH_FAILED` / `AUTH_TIMEOUT`.
* Takeover: the old socket's `close(4002)` runs as a background task so a dead phone socket can't stall the new client for `close_timeout`; frames still buffered on the replaced connection are dropped, never injected.
* Dispatch: `move` → `ballistics.process(dx, dy, dt, dpi_scale=input.get_dpi_scale(), sensitivity=session)` → `move_cursor_pixels` (skipped for a `(0, 0)` step). `ValueError` from the input backend → `error(INVALID_PAYLOAD)`; any other backend exception is logged and the session continues.
* `stop()` closes the listener (clients get `1001`) and runs the same release/reset cleanup.
* `compression=None`, `max_size=64 KiB`.

### CLI (`__main__.py`)
* `main(argv=None) -> int`, `build_input_backend(cfg)` (mock for `--dry-run`, else `Win32InputController(cfg.mouse_mode)`), `async run(cfg, backend)` (serves until cancelled, then `stop()`).
* Logs the PIN at startup when auth is on. On non-Windows without `--dry-run` it exits with code 2 and a clear message. `run()` also starts UDP discovery and, with `--tray`, the tray; Ctrl+C or tray Quit closes tray, UDP and WebSocket in order.

### Keepalive
* WebSocket protocol Ping/Pong: `ping_interval=15`, `ping_timeout=10`.
* App-level `ping` message replies immediately with `pong` echoing `ts`.

---

## 2. UDP LAN Discovery (`discovery.py`)

Zero-dependency discovery using Python `asyncio.DatagramProtocol` on `0.0.0.0:9877`.

* **Why UDP broadcast instead of mDNS?** Zero external packages (`zeroconf` is forbidden), avoids Android `MulticastLock`/OEM `NsdManager` bugs, and automatically yields the correct routable LAN IP on Windows PCs with WSL/Hyper-V/Docker/VPN adapters.
* **Functions/Class (implemented):**
  * `DiscoveryProtocol(asyncio.DatagramProtocol)` — handles `datagram_received(data: bytes, addr: tuple[str, int])`:
    * Ignores non-UTF8 bytes, malformed JSON, or packets where `type != "discover"` or `app != "pcremote"`.
    * Sends unicast JSON reply directly to `addr`:
      `{"type": "announce", "app": "pcremote", "version": 1, "hostname": ..., "ws_port": ..., "auth_required": ...}`.
  * `async start_discovery_server(host: str, port: int, ws_port: int, auth_required: bool, hostname: str) -> asyncio.DatagramTransport`

---

## 3. Optional System Tray (`tray.py`)

* Strictly optional, triggered only via `--tray`.
* Lazily imports `pystray` and `Pillow`. If not installed, logs a clear message and falls back cleanly to console mode.
* Implemented as `start_tray(hostname, pin, is_connected, on_quit, *, on_open=None) -> icon | None` (runs detached; returns `None` on fallback; `pin` may be a callable). Displays minimal menu: hostname/IP, connection status, 4-digit PIN (if enabled), and **Quit**; with `on_open` (desktop window) a default **Open PcRemote** item. Icon drawn by `app_icon.make_icon`.
* The desktop window (default for `PcRemote.exe`) always uses the tray; see [desktop.md](desktop.md).

---

## 4. Known Limitations

* **No cross-connection PIN brute-force throttle:** the 3-attempt limit and 0.5 s delay apply per connection only. A LAN attacker can reconnect and keep guessing the 4-digit PIN. Accepted for the home-Wi-Fi threat model; a global failure counter/lockout is a possible future hardening.
