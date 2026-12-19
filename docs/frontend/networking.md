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
* `val connectionState: StateFlow<ConnectionState>` (`Disconnected`, `Connecting`, `Authenticating`, `Connected`, `PinRequired`, `ReplacedElsewhere`, `Reconnecting`)
* `fun connect(host: String, port: Int, pin: String?)`
* `fun disconnect()`
* `fun send(message: ClientMessage): Boolean`

### `OkHttpWebSocketTransport`
* Connects to `ws://$host:$port/ws` with `OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS)`.
* Automatically responds to `hello` with `auth` using cached PIN (or goes straight to `Connected` when `auth_required == false`).
* **Close-code rules:**
  * `4001` (auth failed/timeout) → transition to `PinRequired`, **stop** auto-retry.
  * `4002` (session replaced) → transition to `ReplacedElsewhere`, **stop** auto-retry.
  * Network drop while app is in foreground → capped exponential backoff (`0.5s → 1s → 2s → 5s`).
* On reconnect success, pushes saved `sensitivity` via `ConfigMessage`.

### `LoopbackMockTransport`
* Implements `RemoteTransport` in memory with a recorded list of sent `ClientMessage`s and helpers to simulate `hello`/`auth_ok`/`4001`/`4002` transitions.
* Used by Compose UI tests and offline development.

---

## 3. UDP Discovery (`data/UdpDiscoveryClient.kt`)

Runs on `Dispatchers.IO` using `java.net.DatagramSocket`:
* `suspend fun discover(timeoutMs: Long = 1500): List<DiscoveredHost>`
* Broadcasts `{"type":"discover","app":"pcremote","version":1}` to the active Wi-Fi subnet broadcast address and `255.255.255.255:9877`.
* Collects and deduplicates unicast `announce` replies (reading the PC's routable IP directly from `DatagramPacket.address.hostAddress`).

---

## 4. Key-Value Settings (`data/SettingsStore.kt`)

Uses Jetpack DataStore Preferences (or `SharedPreferences`) — **no Room/SQLite database**:
* `lastHost: String?`, `lastPort: Int` (default `9876`), `savedPin: String?`
* `sensitivity: Float` (default `1.0f`, range `0.5f..2.5f`)
* `scrollSpeed: Float` (default `1.0f`, range `0.5f..2.5f`)
* `naturalScroll: Boolean` (default `true`)
* `hapticsEnabled: Boolean` (default `true`)
