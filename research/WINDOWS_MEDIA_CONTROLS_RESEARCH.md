# R2: Windows Media Controls Research (`PcRemote`)

> **Scope:** Research-only evaluation of how PcRemote can control **Spotify**, **YouTube Music (Brave/Chrome browser or PWA)**, **VLC**, and **general Windows media playback** beyond its current blind `VK_VOLUME_*` / `VK_MEDIA_*` key taps.  
> **Repo Constraint Baseline:** Checked against `AGENTS.md`, `CONTEXT.md`, and current `backend/` + `android/` codebases.

---

## 1. Executive Summary & Confirmed vs. Assumed Status

PcRemote currently implements **fire-and-forget Win32 virtual-key injection** (`SendInput` with `VK_VOLUME_*` and `VK_MEDIA_*`). It has **zero feedback** (no now-playing title/artist/artwork, playback state, timeline position, or master/per-app volume level) and **Android `QuickControlsDock.kt` only exposes volume/mute**, leaving `play_pause`, `next_track`, and `prev_track` unused in the UI despite existing in the wire protocol.

For controlling Spotify Desktop, YouTube Music (Chromium/Brave/Chrome), and general Windows players:
* **Windows SMTC (`Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager`)** is the single best **generic** playback + metadata + seeking API on Windows 10/11 (covers Spotify Desktop and Chrome/Brave/Edge Media Session tabs/PWAs with no cloud accounts or app-specific APIs).
* **Windows Core Audio / WASAPI COM (`IMMDeviceEnumerator`, `IAudioEndpointVolume`, `IAudioSessionManager2`, `ISimpleAudioVolume`)** is the standard **generic** API for exact master volume read/write and per-app volume mixer control.
* **VLC 3.x on Windows is the major exception**: standard desktop VLC 3.0.x does **not** expose SMTC out of the box (unlike Linux MPRIS). Controlling/reading VLC reliably requires either VLC's built-in **HTTP Lua interface** (`localhost:8080/requests/status.json`), a third-party VLC SMTC plugin (`vlc-win10smtc`), or blind `VK_MEDIA_*` / keyboard hotkeys.

### Epistemic Classification

| Category | Items |
| :--- | :--- |
| **Confirmed Findings** *(inspected source & official docs)* | Current PcRemote `protocol.py`, `win32_keys.py`, `win32_input.py`, `input_backend.py`, `server.py`, `Messages.kt`, `QuickControlsDock.kt`, `KeyboardSheet.kt`; Wiremote `Media.Windows.cs` / `Audio.Windows.cs` demonstrating live WinRT GSMTC & Core Audio usage; Microsoft Learn docs for `GlobalSystemMediaTransportControlsSessionManager`, `PlaybackControls`, `TimelineProperties`, `IAudioEndpointVolume`, `IAudioSessionManager2`, `ISimpleAudioVolume`; VideoLAN docs for `requests/status.json`; Spotify Web API reference; Chromium `Media Session` / `HardwareMediaKeyHandling` behavior; PyWinRT (`winrt-*`) requiring Python 3.11+ and calling `_winrt.init_apartment()` on import; `pycaw` depending on `comtypes` + `psutil`. |
| **Assumptions** | Users run Windows 10 (1809+) or Windows 11 in an interactive desktop user session (already assumed by `CONTEXT.md` §8.1 / `SetProcessDpiAwarenessContext`). Users have not manually launched Chrome/Brave with `--disable-features=HardwareMediaKeyHandling`. |
| **Unverified / Version-Dependent Unknowns** | Exact timeline-seeking reliability across specific Spotify Desktop CEF builds (`TryChangePlaybackPositionAsync` has historical user-reported desync bugs) and specific VLC 4.0 nightly builds (`win_smtc` module stability). Exact binary wheel size / transitive wheel count of `winrt-Windows.Media.Control` + `winrt-Windows.Foundation` + `winrt-Windows.Storage.Streams` on the target Windows host without running `pip`. |

---

## 2. Concrete Source File References

### PcRemote Backend (`c:\Dev\projects\PcRemote\backend\`)
* `backend/pyproject.toml` (lines 9–14): `requires-python = ">=3.11"`, sole required runtime dependency `dependencies = ["websockets>=14.0"]`, optional extras `dev` (`pytest`, `pytest-asyncio`) and `tray` (`pystray`, `Pillow`).
* `backend/src/pcremote/protocol.py`:
  * Lines 22–24: `MEDIA_ACTIONS = frozenset({"volume_up", "volume_down", "volume_mute", "play_pause", "next_track", "prev_track"})`.
  * Lines 91–94, 245–246: `MediaMessage(action: str)` and `_p_media`.
  * Lines 113–136: `ServerMessage` union contains only `HelloMessage`, `AuthOkMessage`, `PongMessage`, `ErrorMessage` (no server-push media/volume state messages).
* `backend/src/pcremote/win32_keys.py`:
  * Lines 23–30: `VK_VOLUME_MUTE` (`0xAD`), `VK_VOLUME_DOWN` (`0xAE`), `VK_VOLUME_UP` (`0xAF`), `VK_MEDIA_NEXT_TRACK` (`0xB0`), `VK_MEDIA_PREV_TRACK` (`0xB1`), `VK_MEDIA_PLAY_PAUSE` (`0xB3`); mapped in `MEDIA_VK`.
  * Lines 54–58: `*MEDIA_VK.values()` included in `EXTENDED_VKS` (`KEYEVENTF_EXTENDEDKEY = 0x0001`).
* `backend/src/pcremote/win32_input.py`:
  * Lines 184–197: `Win32InputController.__init__` loads `user32` / `shcore` via `ctypes.WinDLL` and initializes Per-Monitor DPI Awareness V2 (`-4`).
  * Lines 360–363: `Win32InputController.media_action(self, action: str)` dispatches a single `[key_down, key_up]` `SendInput` batch for `MEDIA_VK[action]`. Blind injection; returns `None`.
* `backend/src/pcremote/input_backend.py`:
  * Lines 61–84: `InputBackend` protocol (`media_action(self, action: str) -> None`).
  * Lines 86–142: `LoggingMockInputController` records `("media", action)` in `self.events`.
* `backend/src/pcremote/server.py`:
  * Lines 225–273: `_serve_session` calls synchronous `self._dispatch(msg)` on the `asyncio` event loop thread; `MediaMessage` calls `inp.media_action(msg.action)`.
* `backend/src/pcremote/tray.py` (lines 11–47): Pattern for lazy optional dependency import (`pystray`, `Pillow`) with graceful console fallback.

### PcRemote Android Client (`c:\Dev\projects\PcRemote\android\`)
* `android/app/src/main/java/com/pcremote/client/protocol/Messages.kt`:
  * Lines 60–78: `MediaAction` enum defines `VOLUME_UP`, `VOLUME_DOWN`, `VOLUME_MUTE`, `PLAY_PAUSE`, `NEXT_TRACK`, `PREV_TRACK`.
  * Lines 170–174: `MediaMessage(val action: MediaAction)`.
  * Lines 188–218: `ServerMessage` sealed interface (`HelloMessage`, `AuthOkMessage`, `PongMessage`, `ErrorMessage`).
* `android/app/src/main/java/com/pcremote/client/ui/controls/QuickControlsDock.kt`:
  * Lines 101–166: Utility row has `Back`, `Forward`, `Scroll Up`, `Scroll Down`; Primary row has `Vol -`, `Mute`, `Vol +`, `Keyboard`. **`PLAY_PAUSE`, `NEXT_TRACK`, and `PREV_TRACK` are not wired to any dock button.**
* `android/app/src/main/java/com/pcremote/client/ui/keyboard/KeyboardSheet.kt` (lines 138–152): Shortcut strip includes `Space` (`key_space`) and `F` (`key_f`), usable only when the target player window has focus.

### Reference Implementation Inspected (`Wiremote`)
* `Wiremote/Media.Windows.cs` (lines 32–264): Working Windows SMTC implementation using `GlobalSystemMediaTransportControlsSessionManager.RequestAsync()`, `CurrentSessionChanged`, `MediaPropertiesChanged`, `PlaybackInfoChanged`, `TryGetMediaPropertiesAsync()`, `GetTimelineProperties()`, `TryTogglePlayPauseAsync()`, `TrySkipNextAsync()`, `TrySkipPreviousAsync()`, `TryChangePlaybackPositionAsync()`, plus `SendInput` `VK_MEDIA_*` / `VK_LEFT` / `VK_RIGHT` fallback.
* `Wiremote/Audio.Windows.cs` (lines 12–419): Working WASAPI master & per-app session volume control via `MMDeviceEnumerator`, `AudioEndpointVolume`, `AudioSessionManager`, and `SimpleAudioVolume`.

---

## 3. APIs, Protocols & Documentation Links

* **Windows SMTC (`Windows.Media.Control`):**
  * Namespace overview: <https://learn.microsoft.com/en-us/uwp/api/windows.media.control>
  * `GlobalSystemMediaTransportControlsSessionManager`: <https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager>
  * `PlaybackControls` capability flags: <https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionplaybackcontrols>
  * `TimelineProperties` (`StartTime`, `EndTime`, `Position`, `LastUpdatedTime`, `MinSeekTime`, `MaxSeekTime`): <https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessiontimelineproperties>
* **Python WinRT Bindings:**
  * PyWinRT modular packages (`winrt-Windows.Media.Control`, `winrt-Windows.Foundation`, `winrt-Windows.Storage.Streams`, `winrt-runtime`, Python >= 3.11): <https://pypi.org/project/winrt-Windows.Media.Control/> and <https://github.com/pywinrt/pywinrt>
  * `winsdk` (older monolithic bundle, largely superseded by PyWinRT `winrt-*`): <https://pypi.org/project/winsdk/>
* **Windows Core Audio / WASAPI COM APIs:**
  * `IAudioEndpointVolume` (`endpointvolume.h`): <https://learn.microsoft.com/en-us/windows/win32/api/endpointvolume/nn-endpointvolume-iaudioendpointvolume>
  * `IAudioSessionManager2` (`audiopolicy.h`): <https://learn.microsoft.com/en-us/windows/win32/api/audiopolicy/nn-audiopolicy-iaudiosessionmanager2>
  * `ISimpleAudioVolume` (`audioclient.h`): <https://learn.microsoft.com/en-us/windows/win32/api/audioclient/nn-audioclient-isimpleaudiovolume>
  * `pycaw` (Python Core Audio wrapper depending on `comtypes` + `psutil`): <https://pypi.org/project/pycaw/> and <https://github.com/AndreMiras/pycaw>
* **VLC HTTP Web Interface & SMTC Plugin:**
  * Official VLC HTTP interface docs (`status.json` commands & Lua HTTP): <https://wiki.videolan.org/Documentation:Modules/http_intf>
  * Official VLC `requests/README.txt`: <https://github.com/videolan/vlc/blob/master/share/lua/http/requests/README.txt>
  * Community VLC Windows SMTC plugin (`libwin10smtc_plugin.dll`): <https://github.com/spmn/vlc-win10smtc>
* **Spotify Web API (evaluated & rejected for PcRemote):**
  * Player endpoints reference: <https://developer.spotify.com/documentation/web-api/reference/get-information-about-the-users-current-playback-state>
* **Chromium Media Session / SMTC:**
  * Web Media Session API overview: <https://web.dev/articles/media-session>

---

## 4. Technical Analysis

### 4.1 Global Media Keys (`VK_*`) vs. Windows SMTC vs. App-Specific APIs

1. **Global Media Keys (`VK_MEDIA_*`, `VK_VOLUME_*`) — Current Mechanism:**
   * **How it works:** `SendInput` injects hardware-like extended virtual keys (`0xAD`–`0xB3`). Windows routes `VK_VOLUME_*` to the default audio endpoint OSD; Windows / Chromium / Spotify intercept `VK_MEDIA_*` (or `WM_APPCOMMAND`).
   * **Strengths:** Zero extra dependencies, < 0.1 ms dispatch, works even if no SMTC session exists (e.g., an unintegrated desktop player listening to global hotkeys).
   * **Weaknesses:** Completely **blind** (cannot read title, artist, album art, play/pause state, or timeline); **cannot seek**; **cannot target a specific app** if two players are open (e.g., Chrome hijacks `VK_MEDIA_PLAY_PAUSE` while Spotify is minimized); and `VK_VOLUME_UP/DOWN` only steps master volume in coarse OS increments (±2%).

2. **Windows SMTC (`GlobalSystemMediaTransportControlsSessionManager`):**
   * **How it works:** Desktop apps running in an interactive Windows 10/11 user session can call `RequestAsync()` without UWP packaging (`globalMediaControl` manifest capability is only enforced for UWP/packaged Store containers, though non-interactive Windows Services/`LOCAL SYSTEM` sessions fail on Windows 11).
   * **What it provides generically:**
     * Enumerate **all** active media sessions (`get_sessions()`, each tagged with `source_app_user_model_id` such as `Spotify.exe`, `chrome.exe`, `brave.exe`) or follow the OS-selected active session (`get_current_session()`).
     * **Playback state:** `PlaybackStatus` (`Playing`, `Paused`, `Stopped`, `Opened`, `Changing`, `Closed`) + `PlaybackControls` booleans (`IsPlayPauseToggleEnabled`, `IsNextEnabled`, `IsPreviousEnabled`, `IsPlaybackPositionEnabled`, `IsShuffleEnabled`, `IsRepeatEnabled`).
     * **Metadata & Artwork:** `try_get_media_properties_async()` returns `title`, `artist`, `album_artist`, `album_title`, `track_number`, `genres`, and `thumbnail` (`IRandomAccessStreamReference`).
     * **Timeline & Seeking:** `get_timeline_properties()` returns `start_time`, `end_time`, `position`, `last_updated_time`, `min_seek_time`, `max_seek_time`. Current position while playing is extrapolated as `position + (now_utc - last_updated_time)`. Seeking invokes `try_change_playback_position_async(target_ticks)` (100-nanosecond WinRT ticks).
     * **Events:** `current_session_changed`, `sessions_changed`, `media_properties_changed`, `playback_info_changed`, `timeline_properties_changed`.
   * **Python Binding Options:**
     * **`winrt-Windows.Media.Control` (PyWinRT, recommended over `winsdk`):** Actively maintained modular projection for CPython 3.11+. Requires companion namespace wheels (`winrt-Windows.Foundation`, `winrt-Windows.Storage.Streams`, plus `winrt-runtime`). Note: `winsdk` is an older monolithic package and largely superseded by modular PyWinRT.
     * **PowerShell / C# Helper Subprocess:** Avoids Python WinRT wheels, **but** spawning PowerShell per command adds 300–800 ms cold-start latency and keeping a persistent C#/.NET helper adds a second runtime/toolchain (evaluated further in `WIREMOTE_INTEGRATION_RESEARCH.md`).
     * **Raw COM / WinRT via `ctypes`:** Theoretically zero external deps (`RoGetActivationFactory` in `combase.dll`), **but** WinRT `IInspectable` ABI, `HSTRING` lifecycle, async `IAsyncOperationCompletedHandler` COM callback vtables, and delegate reference counting in raw `ctypes` would require ~500–1,000+ fragile lines of error-prone boilerplate—violating `AGENTS.md` §2.1 ("Simplicity First").

3. **Target Applications Analysis:**
   * **Spotify (Windows Desktop App):**
     * **Local SMTC (Recommended):** Spotify Desktop registers a full SMTC session (`Spotify.exe` / `SpotifyAB.SpotifyMusic_*` for Store build). Exposes title, artist, album, cover art, play/pause/next/prev, and sets `IsPlaybackPositionEnabled = true` (`TryChangePlaybackPositionAsync`). Works with **both Free and Premium** accounts, zero OAuth, zero internet latency. *Caveat:* Spotify's CEF client has occasional documented timeline desync glitches when scrubbing rapidly.
     * **Spotify Web API / Connect:** Exposes full queue, playlist search, exact volume (`PUT /v1/me/player/volume`), and playback (`PUT /v1/me/player/play`, `/pause`, `/seek`). However, requires OAuth2 developer app credentials, user login, **Spotify Premium**, and cloud round-trips—directly conflicting with `CONTEXT.md` §1 ("zero cloud/account/database bloat", "no specialized app remotes").
   * **YouTube Music (Browser Tab / PWA in Brave or Chrome):**
     * **No Official Public Playback API:** Google provides no public YouTube Music REST/local playback API.
     * **Chromium SMTC Integration (Recommended):** Chrome, Brave, and Edge bridge the web **Media Session API** (`navigator.mediaSession`) directly into Windows SMTC via `HardwareMediaKeyHandling`. In Brave/Chrome, a YouTube Music tab or installed PWA automatically reports track title, artist, album, video/album thumbnail, playback status, play/pause, next/prev, and timeline/seeking to SMTC.
     * **Caveats:** (a) Breaks if the user launches Brave/Chrome with `--disable-features=HardwareMediaKeyHandling`; (b) Chromium pauses/skips `next`/`prev` only if YouTube Music's active queue/playlist allows it; (c) If multiple browser tabs play media, Chrome/Brave's internal Global Media Controls heuristic determines which tab owns the browser's SMTC session.
   * **VLC Media Player (Windows):**
     * **MPRIS:** Linux D-Bus only — **not available on Windows**.
     * **SMTC Status (Confirmed):** Standard **VLC 3.0.x does NOT include native Windows SMTC support**. **VLC 4.0** (still in development/nightlies) has experimental `win_smtc` support, with variable stability across nightly builds. Community plugin **`spmn/vlc-win10smtc`** (`libwin10smtc_plugin.dll`) adds SMTC to both VLC 3.0.x and 4.0-dev, but requires manual DLL placement and enabling in VLC preferences.
     * **Global Media Keys:** Work only when VLC is focused or when global hotkeys are configured in VLC Preferences.
     * **VLC HTTP Web Interface (App-Specific Option):** Built into VLC (`http://127.0.0.1:8080/requests/status.json`). Exposes exact playback state, metadata, duration/position, seeking (`?command=seek&val=+15` or seconds), play/pause (`pl_pause`), next/prev (`pl_next`/`pl_previous`), and VLC software volume (`?command=volume&val=...`, 0–512). Requires the user to enable *Web* interface in VLC Preferences and configure a Lua HTTP password (HTTP Basic Auth with blank username `""` and password).

### 4.2 Capability Matrix

| Capability | Blind `VK_*` Keys *(Current)* | Windows SMTC (`Windows.Media.Control`) | WASAPI Core Audio (`IAudioEndpointVolume` + `ISimpleAudioVolume`) | VLC HTTP Interface (`status.json`) | Spotify Web API |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Works Generically** | Yes (focused/global hotkey apps) | **Yes** (Spotify, Chrome/Brave/Edge, WMP; *not* stock VLC 3.x) | **Yes** (all Windows audio endpoints & app sessions) | No (VLC only) | No (Spotify only) |
| **Play / Pause / Next / Prev** | Blind toggle/skip | **Yes** (targeted by session + capability check) | N/A | Yes | Yes (Premium) |
| **Playback State** | No | **Yes** (`Playing`/`Paused`/`Stopped`) | N/A | Yes | Yes |
| **Metadata (Title/Artist/Album)** | No | **Yes** | N/A | Yes | Yes |
| **Album Artwork / Thumbnail** | No | **Yes** (`IRandomAccessStreamReference`) | N/A | Yes (`/art`) | Yes (HTTPS URL) |
| **Timeline Position & Seeking** | No (only blind `Left`/`Right` arrow keys) | **Yes** (`TimelineProperties` + `TryChangePlaybackPositionAsync`, app-dependent) | N/A | Yes (`seek` exact/relative) | Yes (Premium) |
| **Master Volume & Mute** | Blind step (`VK_VOLUME_*`) | No | **Yes** (exact `0–100%` + mute + live change events) | No | No |
| **Per-App Volume & Mute** | No | No | **Yes** (`ISimpleAudioVolume` per audio session) | VLC internal gain only | Spotify Connect volume only |
| **User Setup Friction** | **Zero** | **Zero** (except VLC 3.x needs `vlc-win10smtc` plugin) | **Zero** | Manual VLC Web UI + password setup | OAuth2 app + Premium |

### 4.3 Python `asyncio`, WinRT/COM Apartments (MTA/STA), and Protecting the 60–120 Hz Hot Path

This is a critical architectural constraint for `PcRemote`:
1. **The Hot Path (`server.py` lines 245–252):** `MoveMessage` executes synchronously inside `PcRemoteServer._dispatch` at 60–120 Hz (`~0.15 ms` budget per frame, `CONTEXT.md` §4). Any blocking COM call, WinRT `await` inside the `move` branch, or heavy thumbnail decode on the `asyncio` loop thread would introduce cursor stutter.
2. **COM Apartment Collision Risk:**
   * Importing any `winrt.*` (or `winsdk`) module triggers `_winrt.init_apartment()` on that thread, locking it into **MTA** (`COINIT_MULTITHREADED`) for its lifetime.
   * Calling `CoInitialize` / `comtypes` (STA) on a thread already initialized as MTA raises `RPC_E_CHANGED_MODE` (`0x80010106` / `RuntimeError: Cannot change thread mode after it is set`).
   * Meanwhile, optional M2.8 (`precision_uia.py` in `IMPLEMENTATION_PLAN.md`) requires an **STA** thread (`CoInitialize`), `tray.py` runs `pystray`'s Win32 message loop in a detached thread, and `pycaw`/`comtypes` initialize COM when used.
   * **WinRT Event Threading:** `GlobalSystemMediaTransportControlsSession` events (`MediaPropertiesChanged`, `PlaybackInfoChanged`, `CurrentSessionChanged`) fire on Windows Runtime MTA thread-pool threads—**not** on PcRemote's `asyncio` event loop thread.
3. **Safe Architecture Pattern:**
   * **Do not import or run WinRT/COM on the main `asyncio` server thread.**
   * Run a dedicated daemon worker thread (or single-worker `ThreadPoolExecutor` / background `threading.Thread` with its own private `asyncio` loop for WinRT `IAsyncOperation`s, or dedicated COM thread for WASAPI) where COM apartment mode (MTA for WinRT SMTC; STA or explicit `CoInitializeEx` for Core Audio) is deterministic and isolated.
   * Bridge state updates (e.g., debounced `now_playing` metadata or `volume_state`) back to the main WebSocket `asyncio` loop strictly via `loop.call_soon_threadsafe(...)` and an `asyncio.Queue` or atomic snapshot reference.
   * Keep thumbnail reads (`OpenReadAsync` + `DataReader`) asynchronous off the `move` path, size-capped (e.g., `<= 256 KiB` or scaled/hashed before sending, or served via HTTP on port `9876` like `/health` to avoid blocking the WebSocket text frame stream with huge base64 payloads).

---

## 5. Alternatives Evaluated

| Option | Capabilities | Dependencies | Pros | Cons |
| :--- | :--- | :--- | :--- | :--- |
| **A. Status Quo + Wire Existing `MEDIA_ACTIONS` in UI** | Play/Pause, Next, Prev, Vol Up/Down/Mute (blind) | **Zero new deps** | Zero backend risk; `protocol.py`, `win32_keys.py`, `Messages.kt` already support it; only UI changes in `QuickControlsDock.kt` | No metadata, no state sync, no seeking, no per-app volume, blind routing |
| **B. Hybrid SMTC + Fallback `VK_MEDIA_*` (Optional `winrt-*`)** | Generic play/pause/next/prev, state, metadata, artwork, timeline/seek + `VK_*` fallback | `winrt-Windows.Media.Control`, `winrt-Windows.Foundation`, `winrt-Windows.Storage.Streams` (can be optional `[project.optional-dependencies]`) | Covers Spotify + Chrome/Brave YTM cleanly; targets specific sessions; zero app logins | Needs optional PyWinRT wheels; stock VLC 3.x still falls back to `VK_*` unless user installs `vlc-win10smtc` |
| **C. Hybrid SMTC + WASAPI Core Audio** | Everything in B + exact master volume/mute + per-app volume mixer | B + `pycaw` (`comtypes`, `psutil`) **or** pure `ctypes` COM vtables | Full couch media & audio mixer (turn down browser vs VLC independently) | More COM lifecycle/device-change code; `pycaw` adds `comtypes` + `psutil` unless written in raw `ctypes` COM |
| **D. Add VLC HTTP Adapter (`status.json`)** | Full VLC 3.x state/seek/metadata | Stdlib `urllib`/`http.client` or `asyncio` TCP | Solves VLC 3.x SMTC gap without plugins | Requires user to enable VLC Web UI + password in VLC settings; app-specific maintenance |
| **E. Spotify Web API** | Spotify Connect control | OAuth2 + `httpx`/HTTP + cloud token | Works even if Spotify runs on another device | Requires Premium + Developer Client ID + cloud internet; violates `AGENTS.md` / `CONTEXT.md` |

---

## 6. Limitations & Risks

1. **VLC 3.x SMTC Gap:** Out of the box, VLC 3.0.x does not publish an SMTC session. Users who rely heavily on VLC will only get blind `VK_MEDIA_*` (or keyboard `Space`/`Left`/`Right`) unless they install `vlc-win10smtc` or PcRemote adds an opt-in VLC HTTP adapter.
2. **Multi-Session Ambiguity:** When Chrome/Brave and Spotify are both open (even paused), Windows `GetCurrentSession()` may point to a paused YouTube tab instead of Spotify. Any SMTC UI should either allow switching active sessions from `GetSessions()` or prefer the session with `PlaybackStatus == Playing`.
3. **Browser Flag Sensitivity:** If a user previously disabled `HardwareMediaKeyHandling` in Brave/Chrome to suppress the Windows volume flyout, Chromium stops registering with SMTC—SMTC will neither see nor control YouTube Music.
4. **Thumbnail Payload Size on WebSocket:** `server.py` enforces `MAX_FRAME_BYTES = 64 * 1024` (`server.py` line 57). High-res album art from SMTC (often 300×300 to 1000×1000 PNG/JPEG) easily exceeds 64 KiB if base64-encoded inside a JSON WebSocket frame. Serving artwork over HTTP on port `9876` (e.g., `GET /media/artwork`, like `/health`, gated or tokenless only with `Origin` rejection) or downscaling/re-encoding to small WebP/JPEG (requiring `Pillow`, which is currently optional!) is mandatory.
5. **UIPI & Session Isolation:** As documented in `CONTEXT.md` §8.1, non-elevated PcRemote cannot `SendInput` into elevated windows; SMTC works across normal interactive user apps, while Windows Services (`Session 0`) cannot access SMTC at all on Windows 11.
6. **Wire Protocol Compatibility:** `CONTEXT.md` §6 freezes v1. Adding server->client push messages (`now_playing`, `volume_state`, `audio_sessions`) or new client->server commands (`media_seek`, `set_volume`, `set_session_volume`) requires a versioned or additive v1.1/v2 contract update across `protocol.py` and `Messages.kt`.

---

## 7. `AGENTS.md` Constraint Alignment

| Constraint (`AGENTS.md`) | Alignment Assessment |
| :--- | :--- |
| **§3 / §8 Sole Required Runtime Dep (`websockets >= 14.0`)** | **Requires explicit exception OR optional extra pattern:** Requiring `winrt-*` or `pycaw`/`comtypes`/`psutil` unconditionally in `pyproject.toml` `dependencies` violates §8. Making SMTC/WASAPI optional extras (e.g., `pip install pcremote[media]`, lazily imported with graceful fallback to `VK_MEDIA_*` just like `tray.py` does for `pystray`) preserves the lean core while enabling rich controls. Alternatively, WASAPI (`IAudioEndpointVolume` / `ISimpleAudioVolume`) can be written in pure stdlib `ctypes` COM with zero new deps. |
| **§5.2 Explicit Scope Exclusions ("no cloud relays", `CONTEXT.md` §1 "no specialized app remotes")** | **Spotify Web API is misaligned** (cloud + account OAuth + app-specific). **VLC HTTP** is borderline ("specialized app remote"), though small if strictly opt-in; **SMTC + WASAPI are generic OS primitives** and align well. |
| **§5.3 Never call synchronous COM / WinRT on the `asyncio` WebSocket thread** | Requires isolating SMTC & WASAPI on dedicated background thread(s) and communicating via thread-safe snapshots/queues. |
| **§2.2 / §4 Hot-path protection (60–120 Hz `move`)** | `MoveMessage` dispatch must never block on SMTC queries, thumbnail I/O, or `logging` at `INFO`. |
| **§2.5 / §6 Wire Contract Stability** | Phase 2/3 v1 is frozen; any new fields/message types (`seek`, `now_playing`, `set_volume`) must be added cleanly to `CONTEXT.md` §6 (with `ignoreUnknownKeys = true` already present in `Messages.kt` line 35 for additive evolution). |
| **§7 Automated Tests Must Not Touch Real OS** | Any new `MediaBackend` / `AudioBackend` must follow the `InputBackend` + `LoggingMockInputController` pattern so `pytest` and `--dry-run` run cleanly on any OS without touching host audio/media. |

---

## 8. Estimated Complexity & Recommendations

### Phased Recommendation

1. **Quick Win (Zero Backend Change — ~0.5 day):**
   * Wire the already-implemented `PLAY_PAUSE`, `NEXT_TRACK`, and `PREV_TRACK` `MediaAction`s into Android UI (e.g., collapsible mini media row or toggleable quick-control bar in `QuickControlsDock.kt` or `KeyboardSheet.kt`). Zero backend or wire-protocol changes required.
2. **Phase A: Generic SMTC + WASAPI Master Volume (~2–4 days):**
   * Introduce an optional `MediaController` backend (alongside `InputBackend`) using `winrt-Windows.Media.Control` + `winrt-Windows.Foundation` as an optional extra (`[media]`), isolated on a dedicated WinRT worker thread.
   * For every `play_pause` / `next_track` / `prev_track` / `seek`, try the active SMTC session first (preferring a `Playing` session if multiple exist) and fall back cleanly to `Win32InputController.media_action` (`VK_MEDIA_*`) / `VK_LEFT`/`VK_RIGHT` when no SMTC session supports the command (covering stock VLC 3.x automatically!).
   * Push lightweight `now_playing` metadata (`title`, `artist`, `status`, `can_seek`, `duration_ms`, `position_ms`, `app_id`, plus optional HTTP `/artwork` endpoint on port `9876` if `Storage.Streams` is enabled) and WASAPI master volume (`0–100%`, `muted`) over an additive protocol extension.
3. **Phase B (Optional): Per-App Volume Mixer & VLC HTTP Fallback (~2–3 days):**
   * Add `IAudioSessionManager2` + `ISimpleAudioVolume` (pure `ctypes` COM to keep zero deps, or optional `pycaw`) for controlling Chrome/Brave vs. Spotify vs. VLC volume independently.
   * Only add VLC HTTP (`localhost:8080/requests/status.json`) if VLC 3.x timeline/metadata without `vlc-win10smtc` is a high user priority.

---

## 9. Open Questions / Unverified Version-Dependent Details

1. **Spotify Desktop `TryChangePlaybackPositionAsync` Reliability:** Does the current Windows Spotify Desktop version (installed on the target PC) reliably report `IsPlaybackPositionEnabled == True` and honor `TryChangePlaybackPositionAsync` without snapping back? *(Needs live test on target Windows PC.)*
2. **VLC Version on Target PC:** Is the user running VLC 3.0.x (requiring `vlc-win10smtc` or VLC HTTP for metadata/seeking) or a VLC 4.0 nightly (experimental `win_smtc`)?
3. **Chromium / Brave PWA Behavior:** Verify on target PC whether YouTube Music launched as a Brave/Chrome PWA reports track artwork and `IsNextEnabled`/`IsPreviousEnabled` cleanly to `GlobalSystemMediaTransportControlsSession` when minimized or behind another fullscreen app.
4. **Artwork Strategy:** Determine whether album art is actually desired for couch use (requires either HTTP `/artwork` endpoint on port `9876` or raising/bypassing `MAX_FRAME_BYTES = 64 KiB` + optional `Pillow` downscaling) or if text metadata + play/pause/seek state is sufficient to keep the protocol minimal.
5. **Exception Approval for `winrt-*`:** Confirm whether adding `winrt-Windows.Media.Control` (+ `winrt-Windows.Foundation`) as an optional `[project.optional-dependencies]` extra (or core dependency) is acceptable under `AGENTS.md` §8.
