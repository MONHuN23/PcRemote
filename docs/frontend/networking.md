# Frontend Networking & Persistence (`docs/frontend/networking.md`)

> **Planned Modules:** `Messages.kt`, `SettingsStore.kt`, `UdpDiscoveryClient.kt`, `transport/*.kt` | **Milestones:** `M3.1`, `M3.2`
> **Authoritative Wire Contract:** [CONTEXT.md](../../CONTEXT.md) §6

---

## 1. Wire Models (`protocol/Messages.kt`)

`kotlinx.serialization` data classes using `snake_case` (`@SerialName` where needed) matching `CONTEXT.md` §6 byte-for-byte:
* **Client → Server:** `AuthMessage`, `MoveMessage`, `ClickMessage`, `MouseButtonMessage`, `ScrollMessage`, `TextMessage`, `KeyMessage`, `MediaMessage`, `ConfigMessage`, `PingMessage`.
* **Server → Client:** `HelloMessage`, `AuthOkMessage`, `PongMessage`, `ErrorMessage`, `FocusMessage` (optional hint, `CONTEXT.md` §6.5 item 4).
* **Discovery:** `DiscoverProbe`, `AnnounceReply`.

---

## 2. Transport Seam (`data/transport/`)

### `RemoteTransport` Interface
* `val connectionState: StateFlow<ConnectionState>` (`Disconnected`, `Connecting`, `Authenticating`, `Connected`, `PinRequired`, `NoPinConfirmation`, `ReplacedElsewhere`, `Reconnecting`)
* `fun connect(host: String, port: Int, pin: String?)`
* `fun submitPin(pin: String)`, `fun acceptNoPin()` (answer to `NoPinConfirmation`)
* `fun retryNow()`: ends a reconnect wait early, does nothing in other states
* `fun disconnect(expectedSession: String? = null)`
* `fun send(message: ClientMessage, expectedSession: String? = null): Boolean`

### `OkHttpWebSocketTransport`
* Connects to `ws://$host:$port/ws` with a 3 s connect timeout and a 15 s WebSocket ping. `NoDelaySocketFactory` sets `TCP_NODELAY`, because OkHttp has no switch for it.
* `wsUrlOrNull` checks the address first. A malformed one is rejected with an error in the connection sheet; the transport never throws. The manual address field also accepts a pasted `ip:port`.
* **Lost link (FE-11):** while connected it sends `ping` every second, at most one unanswered at a time. After 700 ms without a `pong`, `move` and `scroll` are dropped (`send` still returns `true`), so old movement can't arrive in a burst. Button releases, clicks, keys and text always go out. After 5 s the socket is cut and the normal reconnect starts.
* **PC stops asking for a PIN (SEC-03):** with a saved PIN and `auth_required == false`, the state becomes `NoPinConfirmation`, the socket closes and nothing is sent. The saved PIN stays until the user taps **Connect without PIN**.
* **Limits (SEC-13):** messages over 262,144 characters are ignored. `ServerMessage.bounded()` (`protocol/Bounds.kt`) keeps at most 16 displays and 32 media sessions, drops displays with impossible sizes or positions, and shortens names.
* Automatically responds to `hello` with `auth` using cached PIN (or goes straight to `Connected` when `auth_required == false`).
* **Close-code rules:**
  * `4001` (auth failed/timeout) → transition to `PinRequired`, **stop** auto-retry.
  * `4002` (session replaced) → transition to `ReplacedElsewhere`, **stop** auto-retry.
  * Network drop while app is in foreground → capped exponential backoff (`0.5s → 1s → 2s → 5s`). `MainActivity` calls `retryNow()` when Wi-Fi becomes available between `onStart` and `onStop`.
* On reconnect success, pushes saved `sensitivity` via `ConfigMessage`.

### Lifecycle and a changed PC address
* Leaving the app disconnects; returning reconnects. Rotation, theme and fold changes recreate the activity but keep the session.
* On the 4th reconnect attempt the ViewModel searches once for the saved PC name. If exactly one PC with that name answers at another address, the connection sheet offers **Connect to new address**. Nothing connects by itself and the saved PIN is never sent there, because a name is easy to fake.

### `LoopbackMockTransport`
* Implements `RemoteTransport` in memory with a recorded list of sent `ClientMessage`s and helpers to simulate `hello`/`auth_ok`/`4001`/`4002` transitions.
* Used by Compose UI tests and offline development.

---

## 3. UDP Discovery (`data/UdpDiscoveryClient.kt`)

Runs on `Dispatchers.IO` using `java.net.DatagramSocket`:
* `suspend fun discover(timeoutMs: Long = 1500): List<DiscoveredHost>`
* Broadcasts `{"type":"discover","app":"pcremote","version":1}` to the active Wi-Fi subnet broadcast address and `255.255.255.255:9877`.
* Sends the question at 0, 300 and 700 ms, because Wi-Fi may drop a single broadcast.
* Stops at 32 results and ignores invalid ports.
* Collects and deduplicates unicast `announce` replies (reading the PC's routable IP directly from `DatagramPacket.address.hostAddress`).

---

## 4. Key-Value Settings (`data/SettingsStore.kt`)

Uses Jetpack DataStore Preferences (or `SharedPreferences`) — **no Room/SQLite database**:
* `lastHost: String?`, `lastPort: Int` (default `9876`), `savedPin: String?`, `lastHostname: String?`
* `sensitivity: Float` (default `1.0f`, range `0.5f..2.5f`)
* `scrollSpeed: Float` (default `1.0f`, range `0.5f..2.5f`)
* `naturalScroll: Boolean` (default `true`)
* `hapticsEnabled: Boolean` (default `true`)
