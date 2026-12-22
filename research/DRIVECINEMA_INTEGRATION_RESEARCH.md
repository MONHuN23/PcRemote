# R3: DriveCinema Integration Research

> **Status:** Research-only investigation (no repository code, config, dependencies, or protocols modified).  
> **Target Systems:** PcRemote (`c:\Dev\projects\PcRemote`) + DriveCinema (`MONHuN23/DriveCinema`, inspected local clone at `4b6f95c` / post-D.2 `ed3b51c`+).

---

## 1. Executive Summary & Confirmed vs. Assumed Status

**Bottom Line:** PcRemote does **not** need custom DriveCinema integration code or DriveCinema's `PlayOnTv` protocol for either Windows or Google TV.
* When DriveCinema runs on **Windows PC (`:desktop`)**, PcRemote's existing v1 WebSocket protocol (`move`, `click`, `scroll`, `text`, `key`, `media`) **already controls DriveCinema completely** with zero changes to either app.
* When DriveCinema runs on **TCL 55C6K Google TV (`:app`)**, DriveCinema's existing `PlayOnTv` protocol (`TCP 8769`) is strictly a **one-shot, foreground-only, catalog-item launcher** (`"type": "PLAY"`), not a playback/navigation remote. Meanwhile, DriveCinema on TV exposes **no `MediaSession`** and relies entirely on standard Android `KeyEvent`s (`DPAD_*`, `BACK`, `MEDIA_*`). Controlling the TV generically at the OS input layer (see **R4**) controls DriveCinema *and* all other TV apps, while DriveCinema's own phone app already provides rich library-aware "Play on TV".

### Confirmed vs. Assumed Classification
| Claim | Status | Basis |
| :--- | :--- | :--- |
| DriveCinema ships 3 Gradle modules (`:app`, `:shared`, `:desktop`) targeting Android Mobile, Android TV/Google TV, and Linux/Windows Desktop | **Confirmed** | `settings.gradle.kts`, `app/build.gradle.kts`, `desktop/build.gradle.kts`, `AndroidManifest.xml`, `TvDeviceDetector.kt` |
| DriveCinema `:app` (Android/TV) uses Media3 ExoPlayer `1.9.0` + Jellyfin FFmpeg decoder, and has **no `MediaSession`** | **Confirmed** | `app/build.gradle.kts`, `PlayerActivity.kt`, full source grep for `MediaSession` / `media3.session` (0 matches) |
| DriveCinema `:desktop` uses Compose Multiplatform `1.11.1` + `vlcj` `4.12.1` (user-installed 64-bit VLC) and handles keyboard shortcuts + mouse clicks | **Confirmed** | `desktop/build.gradle.kts`, `VlcPlayer.kt`, `DesktopKeys.kt`, `PlayerScreen.kt` |
| DriveCinema `PlayOnTv` (`TCP 8769`, NSD `_drivecinema-play._tcp.`) only runs while DriveCinema TV is foregrounded and only supports `"type": "PLAY"` | **Confirmed** | `PlayOnTv.kt`, `PlayOnTvSession.kt`, `PlayOnTvReceiver.kt`, `docs/design/d1-play-on-tv.md` |
| DriveCinema `MediaHostServer` (`HTTPS`) is a read-only file/tree server for paired clients, not a remote-control endpoint | **Confirmed** | `MediaHostServer.kt` (only `GET`/`HEAD` on `/v1/ping`, `/v1/roots`, `/v1/tree/*`, `/v1/file/*`) |
| DriveCinema Desktop (`VlcPlayer` / `PlayerScreen`) does **not** bind Windows global hardware media keys (`VK_MEDIA_PLAY_PAUSE`) via SMTC/app-command | **Confirmed (Code) / Runtime Behavior Assumed** | `DesktopKeys.kt` and `PlayerScreen.kt` only handle Compose `onPreviewKeyEvent` (`Space`/`K`/`J`/`L`/`F`/`M`/`N`/`S`/Arrows/`Esc`/`Ctrl+*`); no Windows SMTC/JNI media hook exists in `:desktop` |

---

## 2. Concrete Source File References

### PcRemote (Inspected)
* `c:\Dev\projects\PcRemote\AGENTS.md` — Architectural constraints, forbidden dependencies, plain `ws://` rule (§5.1).
* `c:\Dev\projects\PcRemote\CONTEXT.md` — Scope non-goals (§1), Wire Protocol v1 (§6), `move`/`click`/`scroll`/`text`/`key`/`media` contracts.
* `c:\Dev\projects\PcRemote\backend\src\pcremote\protocol.py` — `KEYS` (lines 25–35), `MODIFIERS` (line 21), `MEDIA_ACTIONS` (lines 22–24), `parse_client_message` (lines 271–290).
* `c:\Dev\projects\PcRemote\backend\src\pcremote\win32_keys.py` — `MEDIA_VK` (lines 26–30), `KEY_VK` (lines 39–49), `shortcut_sequence` (lines 66–71), `text_units` (lines 74–94).
* `c:\Dev\projects\PcRemote\backend\src\pcremote\discovery.py` — `DiscoveryProtocol` on UDP `9877` (lines 17–53).
* `c:\Dev\projects\PcRemote\backend\src\pcremote\server.py` — `PcRemoteServer` WebSocket server on TCP `9876` (lines 73–120).
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\protocol\Messages.kt` — `ProtocolConstants`, `ClientMessage` sealed hierarchy (lines 118–186).
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\ui\controls\QuickControlsDock.kt` — Quick action buttons (lines 68–169).
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\ui\keyboard\KeyboardSheet.kt` — Dual-mode IME + shortcut strip (lines 74–120+).

### DriveCinema (Inspected)
* `DriveCinema\settings.gradle.kts` — Gradle modules `:app`, `:shared`, `:desktop` (lines 33–35).
* `DriveCinema\context.md` — Architecture dossier, platform targets including TCL 55C6K (lines 22–25, 32–55, 106).
* `DriveCinema\DESKTOP.md` — Desktop JVM + `vlcj` + Windows `.msi` design (§1–§7).
* `DriveCinema\TV_COMPATIBILITY.md` — TV device families, key handling, sideload instructions (§1–§6).
* `DriveCinema\app\build.gradle.kts` — Android `minSdk = 26`, `targetSdk = 36`, Media3 `1.9.0`, `media3-ffmpeg-decoder`, `bouncycastle`, `androidx.tv.material` (lines 12–164).
* `DriveCinema\app\src\main\AndroidManifest.xml` — Single APK with both `LAUNCHER` and `LEANBACK_LAUNCHER`, `android:banner="@drawable/tv_banner"`, `MainActivity` `singleTask` (lines 10–39).
* `DriveCinema\app\src\main\java\com\drivecinema\app\core\device\TvDeviceDetector.kt` — `TvDeviceDetector.isTv` detecting Leanback, TV UI mode, Fire TV, or no touchscreen (lines 23–45).
* `DriveCinema\app\src\main\java\com\drivecinema\app\core\pairing\TvPairingServer.kt` — SRP-6a pairing server on TCP `8765`, NSD `_drivecinema._tcp.` `"DriveCinema-TV"`, `PairingLink` exchange (lines 24–245).
* `DriveCinema\shared\src\main\kotlin\com\drivecinema\app\core\pairing\SrpPairingCrypto.kt` — `SrpPairingServerCrypto`, `SrpPairingClientCrypto` (RFC 5054 2048-bit SRP-6a + HKDF-SHA256 + AES-GCM) (lines 25–157).
* `DriveCinema\shared\src\main\kotlin\com\drivecinema\app\core\remote\PlayOnTv.kt` — `PlayOnTvProtocol` (`PORT = 8769`, `SERVICE_TYPE = "_drivecinema-play._tcp."`), `DeviceLink`, `PairingLink`, `PlayStatus`, `PlayRequest` (`TYPE_PLAY = "PLAY"`) (lines 8–149).
* `DriveCinema\shared\src\main\kotlin\com\drivecinema\app\core\remote\PlayOnTvSession.kt` — `PlayOnTvCrypto`, `PlayOnTvServerSession`, `PlayOnTvClient`, `AuthFailureThrottle` (lines 21–146).
* `DriveCinema\shared\src\main\kotlin\com\drivecinema\app\core\remote\PlayOnTvRouting.kt` — `PlayOnTvRouting.find` / `decide` / `buildRequest` (lines 31–78).
* `DriveCinema\app\src\main\java\com\drivecinema\app\core\remote\PlayOnTvReceiver.kt` — `PendingPlay`, `PlayOnTvReceiver.install` lifecycle listener (R1: foreground-only), NSD registration, TCP `ServerSocket` loop (lines 28–202).
* `DriveCinema\app\src\main\java\com\drivecinema\app\core\remote\PhonePlayOnTv.kt` — Phone sender trying `lastAddress` then NSD `_drivecinema-play._tcp.` (lines 22–124).
* `DriveCinema\app\src\main\java\com\drivecinema\app\core\remote\DeviceLinkStore.kt` — AES-GCM `AndroidKeyStore` storage (`linked_tvs.enc` / `linked_phones.enc`) (lines 25–127).
* `DriveCinema\app\src\main\java\com\drivecinema\app\MainActivity.kt` — `PlayOnTvReceiver.install` (line 532), `handlePlayOnTvIntent` (lines 605–618), `playOnTv` (line 634), `PairingLink.answer` (line 1259).
* `DriveCinema\app\src\main\java\com\drivecinema\app\ui\player\PlayerActivity.kt` — ExoPlayer setup & `dispatchKeyEvent` (lines 36–633, esp. 539–620).
* `DriveCinema\app\src\main\java\com\drivecinema\app\ui\player\RemoteKeyMapper.kt` — `RemoteKeyMapper.normalizedKeyCode`, `mediaAction`, `isNavigationKey` (lines 20–67).
* `DriveCinema\app\src\main\java\com\drivecinema\app\ui\player\MinimalPlayerView.kt` — Compose player overlay & `BackHandler` (lines 57–200).
* `DriveCinema\desktop\build.gradle.kts` — Compose Multiplatform, `vlcj`, `jna`, `.deb`/`.rpm`/`.msi` `jpackage` config (lines 1–109).
* `DriveCinema\desktop\src\main\kotlin\com\drivecinema\desktop\Main.kt` — Desktop entry, `MediaHost`, `DesktopKeys` window key handler (lines 133–250).
* `DriveCinema\desktop\src\main\kotlin\com\drivecinema\desktop\DesktopKeys.kt` — `DesktopKeys.action` (`Esc`, `Ctrl+F`, `Ctrl+1/2/3`) (lines 19–48).
* `DriveCinema\desktop\src\main\kotlin\com\drivecinema\desktop\ui\PlayerScreen.kt` — Desktop player shortcuts (`Space`/`K`/`J`/`L`/`Up`/`Down`/`M`/`F`/`N`/`S`) & mouse controls (lines 125–415).
* `DriveCinema\desktop\src\main\kotlin\com\drivecinema\desktop\player\VlcPlayer.kt` — `VlcPlayer` libVLC callback surface & playback/volume/track APIs (lines 104–348).
* `DriveCinema\desktop\src\main\kotlin\com\drivecinema\desktop\host\MediaHostServer.kt` — Read-only HTTPS LAN media server (`GET`/`HEAD` `/v1/*`) (lines 63–160).

---

## 3. APIs, Protocols & Documentation Links

* **DriveCinema Repository & Internal Specs:**
  * Public repository: `https://github.com/MONHuN23/DriveCinema` (`context.md` line 6)
  * `docs/design/d1-play-on-tv.md` — Play on TV design spike & "As built" notes
  * `docs/design/i2-local-server-architecture.md` — PC local media server architecture
* **Android Platform APIs Used by DriveCinema:**
  * `NsdManager` (DNS-SD service discovery): https://developer.android.com/reference/android/net/nsd/NsdManager
  * `AndroidKeyStore`: https://developer.android.com/training/articles/keystore
  * AndroidX Media3 ExoPlayer: https://developer.android.com/media/media3/exoplayer
* **Desktop Libraries Used by DriveCinema:**
  * `vlcj` (Java bindings for libVLC): https://github.com/caprica/vlcj

---

## 4. Technical Analysis

### 4.1 Platforms DriveCinema Runs On
Verified directly from `settings.gradle.kts` and build scripts:
1. **Android Mobile (Phones & Tablets)** — `:app` module, `LAUNCHER` intent, Compose Material 3 touch UI (`minSdk = 26`, `targetSdk = 36`).
2. **Android TV / Google TV (e.g., TCL 55C6K)** — Same `:app` APK (`LEANBACK_LAUNCHER` + `tv_banner`), switched at runtime via `TvDeviceDetector.isTv(context)` to Compose for TV (`androidx.tv:tv-material`).
3. **Desktop (Linux `.deb`/`.rpm` & Windows `.msi`)** — `:desktop` module using Compose Multiplatform `1.11.1` on JVM 17 (`Main.kt`). Windows `.msi` installs per-user into `%LOCALAPPDATA%` with app data in `%APPDATA%\DriveCinema`.

### 4.2 Playback Architecture
* **Android / TV (`:app`):** Media3 `ExoPlayer` (`1.9.0`) + Jellyfin `media3-ffmpeg-decoder` (`1.9.0+1`) for software AC-3/E-AC-3/DTS/TrueHD decoding. Streams Google Drive via `OkHttp` byte-range requests (`DriveDataSourceFactory`), local files via SAF `content://`, or paired PC files via pinned HTTPS (`HostRoutingDataSource`).
* **Desktop (`:desktop`):** `vlcj` `4.12.1` driving user-installed 64-bit VLC 3.x via `CallbackVideoSurface` into Skia bitmaps rendered in Compose (`VlcPlayer.kt`). Drive streams route through an internal loopback HTTP proxy (`DriveStreamProxy`); paired PC streams route through `HostStreamProxy`.
* **MediaSession Status (Confirmed Absent):** Neither `:app` nor `:desktop` registers an Android `MediaSession` or Windows SMTC integration. On Android/TV, remote playback control works exclusively through `Activity`/`Compose` key dispatch (`PlayerActivity.dispatchKeyEvent` + `RemoteKeyMapper`) and UI focus.

### 4.3 Discovery, Pairing, Auth & Remote Control in DriveCinema
1. **Phone ↔ TV Account Pairing (`TvPairingServer` / `PhonePairingClient`):**
   * Temporary NSD `_drivecinema._tcp.` (`"DriveCinema-TV"`) + TCP `8765` only while pairing dialog is open.
   * 6-char PIN with **SRP-6a** (RFC 5054 2048-bit) mutual PAKE + HKDF-SHA256 + AES-256-GCM (`SrpPairingCrypto.kt`), transferring Google credentials and optionally exchanging a 256-bit `linkKey` (`PairingLink`) stored in `AndroidKeyStore`-encrypted `linked_tvs.enc` / `linked_phones.enc` (`DeviceLinkStore.kt`).
2. **Phone → TV "Play on TV" (`PlayOnTv*`):**
   * **Lifecycle constraint (R1):** `PlayOnTvReceiver` registers an `ActivityLifecycleCallbacks` counter (`PlayOnTvReceiver.kt` lines 71–88) and **only opens TCP `8769` + NSD `_drivecinema-play._tcp.` while a DriveCinema activity is started/visible**. If DriveCinema is closed, backgrounded, or the TV is asleep, it is unreachable (`d1-play-on-tv.md` §5 explicitly deferred background/sleep support).
   * **Wire protocol:** Line-delimited JSON over plain TCP (`PairingLines`, max 16 KB) encrypted per connection with `HKDF-SHA256(linkKey, nonce, "DriveCinema-PlayOnTV-v1")` + AES-GCM (`PlayOnTvSession.kt`).
   * **Supported commands:** **Only `"type": "PLAY"`** (`PlayRequest.kt`), containing `{mediaItemId, kind, tmdbId?, season?, episode?, title, positionMs}`.
3. **Desktop PC Sharing (`MediaHostServer`):**
   * HTTPS server with pinned self-signed cert + Bearer device key (`MediaHostServer.kt`). Exposes **only read-only `GET`/`HEAD`** endpoints (`/v1/ping`, `/v1/roots`, `/v1/tree/<id>`, `/v1/file/<id>`). It has **no** playback or UI remote-control endpoints.

### 4.4 Evaluating Integration Approaches

#### A. Controlling DriveCinema on Windows PC (`:desktop`)
| Approach | Mechanism | Assessment |
| :--- | :--- | :--- |
| **1. Existing PcRemote v1 (Zero Changes)** | PcRemote touchpad moves Windows cursor & clicks Compose/VLC UI; `text` injects search strings; `key` sends `space`/`k`/`j`/`l`/`up`/`down`/`m`/`f`/`n`/`s`/`escape`/`enter`/`ctrl+f`/`ctrl+1..3`. | **Works today.** Covers 100% of DriveCinema Desktop navigation and player shortcuts (`DesktopKeys.kt`, `PlayerScreen.kt`). System volume (`media: volume_up/down/mute`) controls Windows master audio. |
| **2. Custom HTTP/WS Control Endpoint in `:desktop`** | Add a local control server in DriveCinema `:desktop` for PcRemote to call. | **Unnecessary bloat.** Duplicates OS input, adds auth/port/firewall surface, violates `CONTEXT.md` §1 ("No specialized app remotes"). |

*Minor UX note on Windows:* Because `PlayerScreen.kt` (lines 258–269) binds `Space`/`K` (play/pause) and `Up`/`Down` (VLC 0–150% volume) inside Compose `.onPreviewKeyEvent` rather than Windows `WM_APPCOMMAND`/SMTC (`VK_MEDIA_PLAY_PAUSE`), sending PcRemote's `space` key or clicking the video canvas toggles pause reliably, whereas `VK_MEDIA_PLAY_PAUSE` may be ignored by `vlcj`.

#### B. Controlling DriveCinema on TCL 55C6K Google TV (`:app`)
| Approach | Mechanism | Assessment |
| :--- | :--- | :--- |
| **1. Reuse DriveCinema `PlayOnTv` (`TCP 8769`)** | PcRemote implements SRP-6a + BouncyCastle + HKDF + `PlayOnTvClient` + NSD `_drivecinema-play._tcp.`. | **Unsuitable.** `PlayOnTv` has **no** D-pad, Back, Pause, Seek, or Volume commands—only `PLAY` by DriveCinema catalog ID—and doesn't work when DriveCinema isn't foregrounded. PcRemote lacks DriveCinema's catalog DB/IDs. |
| **2. Add a Custom Remote Endpoint inside DriveCinema `:app`** | Extend `PlayOnTvReceiver` (or add a WebSocket server) in DriveCinema to accept D-pad/pause/seek commands and dispatch synthetic `KeyEvent`s or player calls. | **Poor ROI & brittle.** Still dead whenever DriveCinema is closed (Android 10+ blocks background activity launch), cannot control TV volume/Home/HDMI/other apps, and forces changes across two separate repositories. |
| **3. Generic TV Input Control (Android TV Remote v2 / Bluetooth HID — see R4)** | Send standard Android `KeyEvent`s (`DPAD_*`, `BACK`, `HOME`, `MEDIA_*`, `VOLUME_*`) or HID events to the TCL TV OS. | **Best fit.** DriveCinema's `MainActivity` and `PlayerActivity` (`dispatchKeyEvent` + `RemoteKeyMapper.kt`) already handle all standard Android TV D-pad and media keys natively, and this works across the whole TV. |
| **4. Android `MediaSession` Control** | Query/control DriveCinema via Android TV's system media session / Cast bridge. | **Not possible currently.** DriveCinema does not implement `MediaSession` (`media3-session` is absent). |

---

## 5. Alternatives Evaluated

1. **Zero-Integration Coexistence (Recommended):**
   * On Windows: Use PcRemote v1 directly to drive DriveCinema Desktop.
   * On TV: Use DriveCinema's own Phone app ("Play on TV") when wanting catalog-based deep-launch from phone, and use generic TV remote controls (R4) for couch D-pad/media/volume/keyboard control of DriveCinema and the TV OS.
2. **DriveCinema `PlayOnTv` Protocol Extension (Rejected):**
   * Extending `PlayOnTv` with pause/seek/dpad and implementing SRP-6a + AES-GCM + NSD in PcRemote adds heavy crypto/discovery dependencies to PcRemote for a single app that only listens when already open on screen.
3. **Adding `MediaSession` to DriveCinema (Optional Future Enhancement, Low Priority for PcRemote):**
   * Useful for Google Assistant / OS media controls on TV, and could let Android TV Remote v2 / system buttons interact more cleanly with ExoPlayer metadata, **but** still would not enable D-pad menu browsing in DriveCinema's Compose UI without OS-level key injection.

---

## 6. Limitations & Risks

* **No Background Wake/Launch via `PlayOnTv`:** Confirmed in `PlayOnTvReceiver.kt` (lines 71–88) and `d1-play-on-tv.md` §5: `PlayOnTvReceiver` stops listening as soon as DriveCinema leaves the foreground on the TV.
* **No `MediaSession` in DriveCinema:** Any third-party controller relying on `MediaSession` metadata/transport will see nothing from DriveCinema.
* **Desktop `VK_MEDIA_PLAY_PAUSE` Gap:** DriveCinema `:desktop` handles `Space`/`K` in Compose focus, not OS-wide Windows media keys (`VK_MEDIA_PLAY_PAUSE`), so PcRemote must send `space` (or click) rather than `media: play_pause` when controlling DriveCinema Desktop.

---

## 7. `AGENTS.md` Constraint Alignment

* **Zero-Integration on Windows:** **100% aligned** with `AGENTS.md` §1, §5, §8 and `CONTEXT.md` §1 — zero new dependencies, zero wire changes, no specialized app remote code.
* **Integrating `PlayOnTv` into PcRemote (Rejected):** Would violate `AGENTS.md` §5.1 / §8 and `CONTEXT.md` §1 by pulling BouncyCastle/SRP-6a/AES-GCM pairing, mDNS/NSD (`CONTEXT.md` §4 explicitly rejected mDNS/NSD), and "specialized app remotes" (`CONTEXT.md` §1) into PcRemote.

---

## 8. Estimated Complexity & Recommendations

* **DriveCinema on Windows PC:** **0 days / 0 LOC.** Already works with existing PcRemote v1. Optional quality-of-life tip (no code required, or tiny preset): `Space` toggles play/pause, `Left`/`Right` seek 10s, `F` toggles fullscreen, `Esc` exits fullscreen/goes back.
* **DriveCinema on TCL 55C6K Google TV:** **Do not build DriveCinema-specific integration.** Address via generic TV remote control evaluated in **R4**, which natively drives `PlayerActivity.dispatchKeyEvent` (`RemoteKeyMapper.kt`) and Compose for TV D-pad focus.

---

## 9. Open Questions / Unverified Version-Dependent Details

1. **DriveCinema Desktop `VK_MEDIA_PLAY_PAUSE` via AWT/Compose:** Unverified at runtime on Windows whether `KeyEvent` translation in Compose Multiplatform Desktop ignores Windows `VK_MEDIA_PLAY_PAUSE` completely (assumed yes from inspecting `PlayerScreen.kt` lines 258–269 and `DesktopKeys.kt`).
2. **DriveCinema `d1-play-on-tv` Follow-up:** `d1-play-on-tv.md` §5 mentions an optional future spike (R2 foreground service or R3 Android TV Remote v2) for launching DriveCinema when closed; not implemented in the inspected codebase.
