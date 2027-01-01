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
* `val connectionState: StateFlow<ConnectionState>` (`Disconnected`, `Connecting`, `Authenticating`, `Connected`, `PinRequired`, `NoPinConfirmation`, `ReplacedElsewhere`, `TwoPhones`, `Reconnecting`, `RestartWaiting`, `PowerOffline`, `Unreachable`, `RouteFailed`). `ConnectionState.attempt` is `1..maxAttempts` (`3` normally, `6` after restart) while dialing/retrying, else null; `isTrying` also covers `RestartWaiting`
* `fun connect(host: String, port: Int, pin: String?, remote: RemoteTarget? = null)`: with `remote` only the VPN may be used
* `fun submitPin(pin: String)`, `fun acceptNoPin()` (answer to `NoPinConfirmation`)
* `fun retryNow()`: ends a reconnect wait early, does nothing in other states (including `RestartWaiting` and `PowerOffline`). `fun retryRemote()`: the VPN came up; also leaves `RouteFailed` when the problem is `retryable`
* `fun pause()`, `fun resume()`: the app leaves the screen and comes back (never auto-dials `PowerOffline` or manual `Disconnected`)
* `fun disconnect(expectedSession: String? = null)`, `fun clearExpectedPower()`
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
  * `4003` (two phones are connected) → transition to `TwoPhones`, **stop** auto-retry.
  * `1001` with `PC_SHUTTING_DOWN` / `PC_SLEEPING` / `PC_HIBERNATING` (captured in both `onClosing` and `onClosed` so abrupt TCP resets after the close frame still work), or a socket drop after an acknowledged `power_result: "ok"` (`shutdown` / `sleep`) or executing/accepted sleep timer → transition to `PowerOffline`, **suppress** automatic reconnection and UDP moved-PC discovery.
  * `1001` with `PC_RESTARTING` or a drop after an acknowledged restart enters `RestartWaiting`. After 15 s, try up to six times with 10–20 s waits. Backgrounding stops the timer and retains the deadline. On resume the phone waits out any remaining time. Wi-Fi and VPN callbacks cannot shorten reboot waits. Cancel stops the cycle immediately.
  * Anything else (unexpected network/server loss, unacknowledged power commands, failed/cancelled/expired power transitions, normal `1001`) → the next of [three attempts](#three-attempts-m97). Never assumes the PC powered off solely from connection loss.
* On reconnect success, pushes saved `sensitivity` via `ConfigMessage`.

### Three attempts (M9.7)

A cycle has `MAX_ATTEMPTS = 3` attempts, then the state is `Unreachable` and nothing goes on by itself. There is never a fourth socket.

* **What starts a cycle:** the app's start, a choice or tap of the user (`connect`, `submitPin`, `acceptNoPin`), and the loss of a link that worked. The first dial is 1/3; after a lost link the first redial is 1/3. A login ends the cycle.
* **Waits:** 0.5 s before attempt 1 (only after a lost link), 2 s before 2, 5 s before 3. Together with the attempts that is long enough for a short Wi-Fi gap or a restart of PcRemote.
* **An attempt ends after 8 s** (`ATTEMPT_TIMEOUT_MS`), from dialing to `auth_ok`: also when the VPN's DNS, the `hello` or the answer to the PIN never comes. Waiting for the user to type a PIN has no limit. Several callbacks for one socket count once (`closedGen`).
* **No refill:** `MainActivity` calls `retryNow()` when Wi-Fi comes back and `retryRemote()` for the VPN. Both only end a wait early. An attempt that failed before it dialed (`VPN_OFF`, `NAME_NOT_FOUND`) keeps its number and is repeated when the VPN is back.
* **Leaving the app:** `pause()` disconnects and remembers what is left. An attempt under way counts as used. `resume()` goes on from there, or says `Unreachable`. A session that worked gets a new cycle. A given-up or cancelled one stays so.
* **Cancel** is `disconnect()`: it bumps the generation, so an answer that comes too late changes nothing. Address and PIN stay.
* `4001`, `4002`, `403` over Tailscale and the other `RouteProblem`s stop at once, as before.

### Two phones (M9.8)

Wire: [CONTEXT.md](../../CONTEXT.md) §6.4 item 22. PC: [two-phones.md](../backend/two-phones.md).

* **`share_id`** goes with every login. It is random, made once per run of the app and never saved, so all connections of one running app have the same.
* **`Connected.turns`** is null on a PC that doesn't share. Else `Turns(busy, lost)`: `busy` while the other phone is in control, `lost` counts how often it took control since this connection began. A turn that came and went before this phone heard of it counts too.
* **`turn_ack`** is sent in the same step in which the state changes, under the transport's lock. `send` checks and queues under that lock too, so no action can get in between or slip out before the answer.
* **While `busy`** `send` refuses every `isAction` message and returns `false`. Releases, `ping` and questions still go out. The state stays `Connected`: no attempts, no error text.
* **`isAction`** (`Messages.kt`) lists what is **not** an action, like the PC does.
* **`RemoteViewModel.onTurnLost`** runs when `lost` goes up. It lets go of the pad and gives up what the PC hasn't answered: clipboard, app, window, timer, display change, power command. It says "The other phone took control, so this wasn’t done." and asks the PC what is true. Nothing is sent again.
* **`sendTransportMessage(…, lost)`** also refuses an action from a screen that was drawn before the interruption.

### Remote route (M8.3)

`RemoteRoute.kt` keeps the Tailscale address apart from the home address:

* **Which addresses:** IPv4 in `100.64.0.0/10` or a full `….ts.net` name (`remoteHostOrNull`). Anything else from Tailscale (`isRemoteAddress`: IPv6, odd names) is explained, never tried as a home address. A short name that turns out to lead there ends with `FULL_NAME_NEEDED`.
* **Before each attempt** (`findRemoteRoute`, off the main thread): the active network must be a VPN with an own address in that range and a route to the PC. Names are asked from the VPN's DNS and must give exactly one such IPv4 (Tailscale's IPv6 answer is ignored). It must be the paired one (`RemoteTarget.ip`).
* **The socket** goes to that checked IP through the VPN network's own socket factory: no system proxy, no redirects, no other network.
* **PIN:** never sent when the PC asks for none (`PIN_OFF`; `NoPinConfirmation` does not exist here), or when it gives another name than the paired one (asks again). The address is bound from the first answer on, so it can't change between showing the PC and entering the PIN.
* **`RouteFailed(problem)`** stops the retries: `VPN_OFF`, `NAME_NOT_FOUND`, `ADDRESS_CHANGED`, `REFUSED` (`403`), `PIN_OFF`, `FULL_NAME_NEEDED`. The first two are `retryable`: the VPN callback in `MainActivity` and coming back to the app try again. A DNS gap during a session uses the three attempts like a lost link. `4001`, `4002` and Disconnect work as at home.
* **Limits:** the phone can't tell which VPN app is on and doesn't verify the PC cryptographically. There is no automatic choice between the routes.
* **`RemoteViewModel`:** `connectToHost` picks the route from the address. `candidatePin` belongs to one endpoint only. A remote PC is saved after a successful PIN login, never searched with discovery (`findMovedPc`), and discovery results in that range are dropped. `selectRoute` switches, `forgetPc` deletes.

### Forget PC (M9.6)

The phone has at most two saved addresses, one at home and one over Tailscale. `AppSettings.savedPcs()` (`data/SavedPc.kt`) lists them, and `UiState.saved` shows them, also offline. A nearby PC is not a saved one.

* **By exact address.** `SettingsStore.forget(host, port)` removes one address with its PIN and name in a single write. It never looks at the name. The other route, its PIN and all preferences stay. **Drag Lock** gets its effective value written first, because an older install without a value derives it from the saved PC. The PC's favorites go only when no other saved address may belong to that PC (same name, or an unknown name).
* **`RemoteViewModel.forgetPc`** ends the connection or dial to that address first: held buttons are released, retries, the search for a moved PC and late callbacks stop, and `RemoteTransport.forget()` drops the address and PIN from memory. Then it writes. Forgetting an address that is not in use leaves the session alone.
* **A login that is still being saved** is cancelled and can't bring the address back. A login after the Forget waits for it, then is saved as new.
* **Afterwards** the phone stays disconnected. The other saved address is shown but only **Reconnect** dials it. A fresh start of the app connects to it as to any saved PC. The forgotten PC may show up in Nearby PCs again and starts from zero, with its PIN.
* **If the write fails** the entry comes back and `UiState.forgetError` says so. The connection stays closed.
* **The PC is not told.** Its settings, its timer and its approval of this phone over Tailscale stay.

### Lifecycle and a changed PC address
* If the app leaves the foreground before the first settings read completes, startup waits for foreground before connecting or discovering. Clearing the ViewModel disconnects the transport and stops its independent timers.
* Disconnect, pause and replacement invalidate callbacks before closing the old socket. The transport cancels an unfinished connection directly, including an unanswered HTTP upgrade. An established session still closes gracefully with code `1000` so queued input releases can drain.
* Leaving the app disconnects; returning goes on (`pause` / `resume`). Rotation, theme and fold changes recreate the activity but keep the session.
* When all three attempts have failed (`Unreachable`), the ViewModel searches the home network once for the saved PC name, never for a Tailscale address. If exactly one PC with that name answers at another address or port, the pad and the connection sheet offer **Connect to new address**. Nothing connects by itself and the saved PIN is never sent there, because a name is easy to fake. Retry, Cancel, Forget and another PC end the search and drop its result. No sheet opens by itself.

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
* `remote: RemoteEndpoint?` (address, port, its own PIN, the IP it led to, the PC's name) and `useRemote: Boolean` (last used route), in their own keys. `saveLastHost` never touches `remote`. `forget(host, port)` removes one of the two addresses, see [Forget PC](#forget-pc-m96). A Tailscale address that an older version saved as `lastHost` is paired again with the PIN and then moves over.
* `favorites: Map<String, List<String>>`: the IDs of the pinned [apps](keyboard-and-ui.md#apps-and-favorites-m86) for each PC name, as JSON in one key. The eight PCs changed last are kept.
* `sensitivity: Float` (default `1.0f`, range `0.5f..2.5f`)
* `scrollSpeed: Float` (default `1.0f`, range `0.5f..2.5f`)
* `naturalScroll: Boolean` (default `true`)
* `hapticsEnabled: Boolean` (default `true`)
