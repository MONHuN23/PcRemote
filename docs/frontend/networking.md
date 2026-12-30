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
* `val connectionState: StateFlow<ConnectionState>` (`Disconnected`, `Connecting`, `Authenticating`, `Connected`, `PinRequired`, `NoPinConfirmation`, `ReplacedElsewhere`, `Reconnecting`, `RouteFailed`)
* `fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget? = null)`: with `remote` only the VPN may be used
* `fun submitPin(pin: String)`, `fun acceptNoPin()` (answer to `NoPinConfirmation`)
* `fun retryNow()`: ends a reconnect wait early, does nothing in other states. `fun retryRemote()`: the VPN came up; also leaves `RouteFailed` when the problem is `retryable`
* `fun disconnect(expectedSession: String? = null)`
* `fun send(message: ClientMessage, expectedSession: String? = null): Boolean`

### `OkHttpWebSocketTransport`
* Connects to `ws://$host:$port/ws` with a 3 s connect timeout and a 15 s WebSocket ping. `NoDelaySocketFactory` sets `TCP_NODELAY`, because OkHttp has no switch for it.
* `wsUrlOrNull` checks the address first. A malformed one is rejected with an error in the connection sheet; the transport never throws. The manual address field also accepts a pasted `ip:port`.
* **Lost link (FE-11):** while connected it sends `ping` every second, at most one unanswered at a time. After 700 ms without a `pong`, `move` and `scroll` are dropped (`send` still returns `true`), so old movement can't arrive in a burst. Button releases, clicks, keys and text always go out. After 5 s the socket is cut and the normal reconnect starts.
* **PC stops asking for a PIN (SEC-03):** with a saved PIN and `auth_required == false`, the state becomes `NoPinConfirmation`, the socket closes and nothing is sent. The saved PIN stays until the user taps **Connect without PIN**.
* **Limits (SEC-13):** messages over 262,144 characters are ignored. `ServerMessage.bounded()` (`protocol/Bounds.kt`) keeps at most 16 displays and 32 media sessions, drops displays with impossible sizes or positions, and shortens names. A display setup (M8.7) is cut to 16 displays and 13 profiles, and a profile with an impossible place can't be tried.
* Automatically responds to `hello` with `auth` using cached PIN (or goes straight to `Connected` when `auth_required == false`).
* **Close-code rules:**
  * `4001` (auth failed/timeout) → transition to `PinRequired`, **stop** auto-retry.
  * `4002` (session replaced) → transition to `ReplacedElsewhere`, **stop** auto-retry.
  * Network drop while app is in foreground → capped exponential backoff (`0.5s → 1s → 2s → 5s`). `MainActivity` calls `retryNow()` when Wi-Fi becomes available between `onStart` and `onStop`.
* On reconnect success, pushes saved `sensitivity` via `ConfigMessage`.

### Remote route (M8.3)

`RemoteRoute.kt` keeps the Tailscale address apart from the home address:

* **Which addresses:** IPv4 in `100.64.0.0/10` or a full `….ts.net` name (`remoteHostOrNull`). Anything else from Tailscale (`isRemoteAddress`: IPv6, odd names) is explained, never tried as a home address. A short name that turns out to lead there ends with `FULL_NAME_NEEDED`.
* **Before each attempt** (`findRemoteRoute`, off the main thread): the active network must be a VPN with an own address in that range and a route to the PC. Names are asked from the VPN's DNS and must give exactly one such IPv4 (Tailscale's IPv6 answer is ignored). It must be the paired one (`RemoteTarget.ip`).
* **The socket** goes to that checked IP through the VPN network's own socket factory: no system proxy, no redirects, no other network.
* **PIN:** never sent when the PC asks for none (`PIN_OFF`; `NoPinConfirmation` does not exist here), or when it gives another name than the paired one (asks again). The address is bound from the first answer on, so it can't change between showing the PC and entering the PIN.
* **`RouteFailed(problem)`** stops the retries: `VPN_OFF`, `NAME_NOT_FOUND`, `ADDRESS_CHANGED`, `REFUSED` (`403`), `PIN_OFF`, `FULL_NAME_NEEDED`. The first two are `retryable`: the VPN callback in `MainActivity` and coming back to the app try again. A DNS gap during a session is waited out like a lost link. `4001`, `4002` and Disconnect work as at home.
* **Limits:** the phone can't tell which VPN app is on and doesn't verify the PC cryptographically. There is no automatic choice between the routes.
* **`RemoteViewModel`:** `connectToHost` picks the route from the address. `candidatePin` belongs to one endpoint only. A remote PC is saved after a successful PIN login, never searched with discovery (`findMovedPc`), and discovery results in that range are dropped. `selectRoute` switches, `forgetRemote` deletes.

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
* `remote: RemoteEndpoint?` (address, port, its own PIN, the IP it led to, the PC's name) and `useRemote: Boolean` (last used route), in their own keys. `saveLastHost` never touches `remote`. A Tailscale address that an older version saved as `lastHost` is paired again with the PIN and then moves over.
* `favorites: Map<String, List<String>>`: the IDs of the pinned [apps](keyboard-and-ui.md#apps-and-favorites-m86) for each PC name, as JSON in one key. The eight PCs changed last are kept.
* `sensitivity: Float` (default `1.0f`, range `0.5f..2.5f`)
* `scrollSpeed: Float` (default `1.0f`, range `0.5f..2.5f`)
* `naturalScroll: Boolean` (default `true`)
* `hapticsEnabled: Boolean` (default `true`)
