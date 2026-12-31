# Backend Networking & Tray (`docs/backend/networking.md`)

> **Modules:** `server.py` + `__main__.py` (M2.6 ✅), `discovery.py`, optional `tray.py` (M2.7 ✅) | **Milestones:** `M2.6`, `M2.7`

---

## 1. WebSocket Server (`server.py`)

Built on `websockets >= 14.0` using the modern `websockets.asyncio.server.serve` API.

### Class & Methods (`PcRemoteServer`)
* `__init__(config: ServerConfig, input_backend: InputBackend, ballistics: PointerBallistics | None = None, *, hostname=None, auth_timeout=10.0, auth_fail_delay=0.5, max_auth_attempts=3, throttle=None)` — `ballistics` defaults to `PointerBallistics.from_config(config.ballistics)`; raises `ValueError` if auth is enabled with an empty PIN. The keyword-only knobs exist so tests run fast.
* `port` property — the actually bound TCP port (tests use `ws_port=0`). `sessions` — the logged-in phones, one or two. `active` — the `ServerConnection` of the one in control (or that was it last) or `None`. `sensitivity` — its gain multiplier, set by `config` messages.
* `async start() -> None` / `async stop() -> None`
* `process_request(connection, request)` — Note: **modern `websockets` 14+ signature** `(connection, request)`:
  * `GET /health` → returns `200 OK` JSON (`{"status": "ok", "app": "pcremote", "version": 1, "hostname": ...}`).
  * `net_policy.client_route(peer, local, config)` returns `"lan"`, `"remote"` or `None` (→ `403 Forbidden`, also for `/health`). See [Remote route](#remote-route-m83). This check sees the source address presented to the socket, which may have been translated.
  * Any request carrying an HTTP `Origin` header → returns `403 Forbidden` (blocks browser CSWSH).
  * `/ws` → returns `None` to proceed with WebSocket upgrade.
* `async handle_connection(connection)` — Single-argument modern handler:
  1. Immediately set `sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)` on the underlying TCP socket.
  2. Send `hello` (`version`, `hostname`, `auth_required`).
  3. If `auth_required` is `false`, immediately send `auth_ok`; otherwise wait up to `10s` for `auth` (max 3 attempts; wrong PIN waits `500 ms`, sends `error(AUTH_FAILED)`, and the third one closes with `4001`).
  4. **Clean Session Takeover** (unless [two phones take turns](two-phones.md)): If another authenticated session is active, call `input_backend.release_all()`, close the old socket with code `4002` (`"REPLACED_BY_NEW_SESSION"`), and promote this connection.
  5. Dispatch loop: parse JSON via `parse_client_message`, return `error` on `INVALID_JSON` / `UNKNOWN_TYPE` / `INVALID_PAYLOAD` **without** disconnecting authenticated clients.
  6. `finally:` block (always runs on disconnect, error, or takeover): if this connection is still logged in, end its `Session`: release what it holds (`input_backend.release_all()` if it has the turn or had it last, so always with one phone) and `ballistics.reset()`.

### Implementation notes (M2.6)
* `set_tcp_nodelay(connection)` (module function) is called first in the handler, before `hello`.
* `process_request` order: `Origin` present → `403` (also for `/health`); `/health` → `200` `application/json`; `/ws` → upgrade; anything else → `404`. Query strings are ignored.
* Auth: the 10 s deadline covers the whole exchange. Pre-auth non-`auth` messages get `error(UNAUTHORIZED)`; malformed frames get their parse error; neither counts as a PIN attempt. PIN compare uses `secrets.compare_digest`. Close reasons: `AUTH_FAILED` / `AUTH_TIMEOUT` / `AUTH_THROTTLED`; ten messages that are not a login attempt also close with `4001`.
* **PIN attempt limits (`auth_throttle.AuthThrottle`):** wrong PINs are counted across connections. After 3 from one address it waits 30 s, doubling with every further failure up to 15 minutes; after 20 from addresses that never logged in, all such addresses wait (60 s, doubling, same maximum). While waiting even the right PIN is refused, with `AUTH_FAILED` and the remaining time in `message`. An address that logged in before is exempt from the total limit. Counts are forgotten after a day without failures or when **New PIN** is used, and survive a server restart because `__main__` keeps one instance.
* Connections that have not logged in: at most 4 per address and 16 in total; more are closed with `1013` (`TOO_MANY_CONNECTIONS`), which the app treats as a normal drop.
* At most 32 display, media and clipboard requests may wait for Windows; more get `error(INVALID_PAYLOAD)`.
* `pin_changed()` ends the active session with `4001` (`PIN_CHANGED`). `settings_changed()` ends it with `1001` (the app reconnects) only when the phone has to notice: Require PIN was switched on and it has not entered the PIN, or text transfer was switched on.
* Warnings that any device can trigger are written at most once per 10 s; the rest goes to `DEBUG`.
* Takeover: the old socket's `close(4002)` runs as a background task so a dead phone socket can't stall the new client for `close_timeout`; frames still buffered on the replaced connection are dropped, never injected.
* Dispatch: `move` → `ballistics.process(dx, dy, dt, dpi_scale=input.get_dpi_scale(), sensitivity=session)` → `move_cursor_pixels` (skipped for a `(0, 0)` step). `ValueError` from the input backend → `error(INVALID_PAYLOAD)`; any other backend exception is logged and the session continues.
* `stop()` closes the listener (clients get `1001`) and runs the same release/reset cleanup.
* `compression=None`, `max_size=64 KiB`, `close_timeout=1 s` (a phone that is asleep never answers the close).

### CLI (`__main__.py`)
* `main(argv=None) -> int`, `build_input_backend(cfg)` (mock for `--dry-run`, else `Win32InputController(cfg.mouse_mode)`), `async run(cfg, backend)` (serves until cancelled, then `stop()`). If the UDP port is busy the server runs without discovery (`server.discovery_error`), and phones connect by address.
* A settings file that is not valid JSON stops the console version with an error. The window version renames it to `config.json.broken`, starts with defaults and a new PIN, and says so.
* Logs the PIN at startup when auth is on. On non-Windows without `--dry-run` it exits with code 2 and a clear message. `run()` also starts UDP discovery and, with `--tray`, the tray; Ctrl+C or tray Quit closes tray, UDP and WebSocket in order.

### Remote route (M8.3)

`net_policy.py` is the only place that decides. Both ends of the socket count:

| Client / PC address | Route |
|---|---|
| Either one in `100.64.0.0/10` (also IPv4-in-IPv6) | `"remote"` if `remote_enabled`, `auth_enabled` with a PIN, client = `remote_phone` and PC = `remote_address` (and the two differ). Otherwise refused. Never `"lan"`. |
| Tailscale IPv6 `fd7a:115c:a1e0::/48`, Teredo, 6to4, `64:ff9b:1::/48` | refused |
| Private, loopback, link-local | `"lan"`, as before |
| Everything else | refused |

* **When:** in `process_request`, again after the login, and in `settings_changed()`, so a permission that ends during the login or the session counts at once (`1001 REMOTE_ACCESS_OFF`).
* **What it may do:** `REMOTE_MESSAGES` in `server.py` is an allowlist. A new message type is refused over the remote route until someone adds it there on purpose. Clipboard (`remote_clipboard_enabled` and `clipboard_enabled`), nicknames (`remote_rename_enabled`) and [approved apps](apps.md) (`remote_launcher_enabled`, `launcher_enabled` and the entry's own permission) are checked when they run. Display changes are always `not_allowed`: nobody may be there to see a wrong picture. Power commands, the sleep timer, [display profiles](display-profiles.md), the front window and the cursor's place are not on the list, and the PC does not offer them there.
* **Trust:** the client can't declare its route. An address does not identify a person or a VPN. Tailscale's access rules and the firewall have to do that ([limits](../../research/OPEN_QUESTIONS.md#r8-n-m83)).
* `refused_remote` keeps the last refused shared address, so the window can show which address asked.

### Keepalive
* WebSocket protocol Ping/Pong: `ping_interval=15`, `ping_timeout=10`.
* While the phone holds a mouse button, the server pings every second and releases the button if there is no answer within 3 s, so a lost phone can't leave a drag running. The connection itself stays open.
* App-level `ping` message replies immediately with `pong` echoing `ts`.

---

## 2. UDP LAN Discovery (`discovery.py`)

Zero-dependency discovery using Python `asyncio.DatagramProtocol` on `0.0.0.0:9877`.

* **Why UDP broadcast instead of mDNS?** Zero external packages (`zeroconf` is forbidden), avoids Android `MulticastLock`/OEM `NsdManager` bugs, and automatically yields the correct routable LAN IP on Windows PCs with WSL/Hyper-V/Docker/VPN adapters.
* **Functions/Class (implemented):**
  * `DiscoveryProtocol(asyncio.DatagramProtocol)` — handles `datagram_received(data: bytes, addr: tuple[str, int])`:
    * Ignores non-UTF8 bytes, malformed JSON, or packets where `type != "discover"` or `app != "pcremote"`.
    * Ignores senders outside the local network (`net_policy.is_local_peer`; the remote route counts as outside), and more than 5 probes per second from one address or 50 in total.
    * Sends unicast JSON reply directly to `addr`:
      `{"type": "announce", "app": "pcremote", "version": 1, "hostname": ..., "ws_port": ..., "auth_required": ...}`.
  * `async start_discovery_server(host: str, port: int, ws_port: int, auth_required: Callable[[], bool], hostname: str) -> asyncio.DatagramTransport`

---

## 3. Optional System Tray (`tray.py`)

* Strictly optional, triggered only via `--tray`.
* Lazily imports `pystray` and `Pillow`. If not installed, logs a clear message and falls back cleanly to console mode.
* Implemented as `start_tray(hostname, pin, is_connected, on_quit, *, on_open=None) -> icon | None` (runs detached; returns `None` on fallback; `pin` may be a callable). Displays minimal menu: hostname/IP, connection status, 4-digit PIN (or `PIN: off`), and **Quit**; with `on_open` (desktop window) a default **Open PcRemote** item. Icon drawn by `app_icon.make_icon`.
* The desktop window (default for `PcRemote.exe`) always uses the tray; see [desktop.md](desktop.md).

---

## 4. Known Limitations

* **No encryption:** the PIN, typed text and transferred text travel unencrypted over the home Wi-Fi (project decision, `AGENTS.md` §5).
* **Public networks look local:** the address check can't tell a café Wi-Fi from a home network. Keep the Windows firewall rule limited to private networks.
* **Virtual adapters** can also receive traffic on the default wildcard listener. Private VPN ranges other than Tailscale's pass the filter as home network, and so does traffic that a subnet router translates to its own home address. PIN settings apply across reachable interfaces. Limit the firewall to trusted interfaces and sources, keep the PIN enabled and never forward the ports publicly. See [R8-N](../../research/OPEN_QUESTIONS.md#r8) for the open compatibility and policy checks.
