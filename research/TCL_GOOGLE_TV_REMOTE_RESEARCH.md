# R4: TCL 55C6K Google TV Remote Control Research

> **Follow-up, 30 December 2026.** See [R9](WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#tv) for the later Wi-Fi decision, HDMI ↔ Google TV priority and conditional power options. This earlier comparison focused on a TV pointer and keyboard. [R9-T](OPEN_QUESTIONS.md#r9-t) tracks what remains unverified on this TV.

> **Status:** Research-only investigation (no repository code, config, dependencies, or protocols modified).  
> **Target Device:** TCL 55C6K QD-Mini LED Google TV (T653T01 hardware platform; verified used with DriveCinema in `DriveCinema/context.md`).

---

## 1. Executive Summary & Confirmed vs. Assumed Status

**Bottom Line:** No single network protocol provides *all* requested capabilities natively on a TCL 55C6K Google TV without tradeoffs:
* **Android TV Remote Protocol v2 (`TCP 6466/6467`)** is the standard Wi-Fi remote mechanism used by Google's own Google TV app and Home Assistant. It cleanly supports **D-pad, Back, Home, OK, Volume, Media controls, and Text/IME injection** without Developer Options—**but it does NOT support mouse/touchpad pointer movement** (only discrete D-pad keycodes), it relies on **reverse-engineered** Protobuf schemas, and its mandatory **mTLS client certificate + PIN pairing** directly conflicts with `AGENTS.md` §5.1 / `CONTEXT.md` §1.
* **Bluetooth HID Device Profile (`BluetoothHidDevice`, Android API 28+)** is an **official public Android API** that turns the Android phone into a standard Bluetooth keyboard + mouse + media remote. It is the **only clean, low-latency way to get a true 60–120 Hz mouse touchpad cursor** on TCL 55C6K alongside D-pad, Back, Home, OK, Volume, and Media controls, with **zero TLS certificates**, **zero Developer Options**, and **zero TV-side software**—at the cost of Bluetooth pairing/range (~10 m) and layout-dependent HID keystrokes rather than arbitrary Unicode IME text injection (plus OEM HID-device support caveats on some non-Pixel phones).
* **ADB over TCP (`5555` / Wireless Debugging)** supports keys, basic ASCII text, and high-latency `input mouse`/`trackball` shell commands, **but** requires Developer Options, RSA trust prompts, and poor consumer ergonomics.
* **HDMI-CEC / TCL proprietary TCP `4123` / Roku ECP `8060`** are **not viable** (desktop GPUs lack native CEC; TCL Google TV models do not use Roku ECP or legacy non-Android XML port `4123`).

### Confirmed vs. Assumed Classification
| Claim | Status | Basis |
| :--- | :--- | :--- |
| TCL 55C6K runs **Google TV** (Android TV 12 at launch, OTA/USB updates to Android 14 on T653T01 platform) with Wi-Fi + Bluetooth 5.4 + RC833A remote | **Confirmed** | Official TCL specs/manuals, DisplaySpecifications, XDA T653T01 firmware threads, DriveCinema `context.md` & `TV_COMPATIBILITY.md` |
| TCL 55C6K supports **Bluetooth HID Host** (external BT keyboards, mice, gamepads via Settings → Remotes & Accessories) | **Confirmed** | TCL manuals / Google TV OS standard HID host stack |
| Android TV Remote Protocol v2 uses mDNS `_androidtvremote2._tcp`, **TCP `6467` (pairing)**, **TCP `6466` (control)**, **mTLS client certificates**, and **Protobuf** | **Confirmed** | Verified `tronikos/androidtvremote2` source & protocol documentation |
| Android TV Remote Protocol v2 (`remotemessage.proto`) has **no mouse/pointer/touchpad message** (only `RemoteKeyInject`, `RemoteIme*`, voice, volume, app-link) | **Confirmed** | Inspected `RemoteMessage` fields 1–90 in `tronikos/androidtvremote2/src/androidtvremote2/remotemessage.proto` |
| Google provides **no official public third-party SDK** for Android TV Remote v2 (`androidtvremote2` is reverse-engineered) | **Confirmed** | Android developer documentation search & `androidtvremote2` / `androidtv-remote` repositories |
| `BluetoothHidDevice` (`android.bluetooth.BluetoothHidDevice`) is an official public Android API (API 28+) supporting combo keyboard + mouse + consumer media HID descriptors | **Confirmed** | Official Android API Reference (`developer.android.com/reference/android/bluetooth/BluetoothHidDevice`) |
| Google Pixel phones (e.g., `Pixel 9` / `Pixel 9a` referenced in PcRemote/DriveCinema) enable `bluetooth.profile.hid.device.enabled` out-of-the-box | **Confirmed (general Pixel line) / Unverified on specific user phone** | Android OEM compatibility reports; exact phone SKU runtime `getprop` must be checked on device |
| TCL 55C6K firmware has no hidden proprietary HTTP/TCP remote API (`4123` / `8060`) | **Assumed / Partially Confirmed** | Port `8060` is Roku ECP only; port `4123` is legacy non-Android TCL models. Exact T653T01 open-port scan on the user's 55C6K is unverified |

---

## 2. Concrete Source File References

### PcRemote (Inspected — Alignment & Reusable Seams)
* `c:\Dev\projects\PcRemote\AGENTS.md` — §1–§2 (simplicity, low-latency), §5.1 (plain `ws://`, **no TLS/X.509 certificates**), §5.2 (`CONTEXT.md` §1 non-goals), §8 (forbidden libraries).
* `c:\Dev\projects\PcRemote\CONTEXT.md` — §1 (Windows-only target, explicit non-goals: *"IR/NFC controls ... multi-OS backend support ... specialized app remotes, TLS certificate infrastructure"*), §4 (UDP `9877` chosen over mDNS/NSD), §6 (v1 wire protocol).
* `c:\Dev\projects\PcRemote\android\app\build.gradle.kts` / `AndroidManifest.xml` — Android `minSdk = 26`, `targetSdk = 35` (`BluetoothHidDevice` requires runtime API `>= 28` check or bumping `minSdk` to `28`).
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\ui\touchpad\GestureProcessor.kt` — Pure touch gesture math (`px -> mm`, taps, drag, 2-finger scroll) reusable if driving a Bluetooth HID mouse report generator.
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\data\transport\RemoteTransport.kt` — Transport abstraction (`connect`, `send`, `connectionState`).
* `c:\Dev\projects\PcRemote\android\app\src\main\java\com\pcremote\client\protocol\Messages.kt` — Existing `ClientMessage` models.

---

## 3. APIs, Protocols & Documentation Links

### Official & Standards Documentation
* **Android `BluetoothHidDevice` API (API 28+):** https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice
* **Android Debug Bridge (`adb` & Wireless Debugging):** https://developer.android.com/studio/command-line/adb
* **Android `KeyEvent` Reference (DPAD, MEDIA, VOLUME keycodes):** https://developer.android.com/reference/android/view/KeyEvent
* **USB HID Usage Tables (Keyboard `0x07`, Mouse/Generic Desktop `0x01`, Consumer `0x0C`):** https://usb.org/hid
* **TCL 55C6K / T653T01 Product & Support:** https://www.tcl.com (55C6K Google TV specs & RC833A remote; T653T01 hardware platform confirmed via firmware/spec references)

### Reverse-Engineered / Community Implementations
* **`tronikos/androidtvremote2` (Python, used by Home Assistant):** https://github.com/tronikos/androidtvremote2
  * Protobuf schema (`remotemessage.proto`): https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/remotemessage.proto
* **Home Assistant Android TV Remote Integration:** https://www.home-assistant.io/integrations/androidtv_remote/
* **`kud/androidtv-remote` (TypeScript/Node):** https://github.com/kud/androidtv-remote
* **`jkiddo/atvremote` (Go):** https://pkg.go.dev/github.com/jkiddo/atvremote
* **Android `adb shell input` sources (`mouse`, `trackball`, `keyevent`):** https://developer.android.com/studio/command-line/adb#shellcommands

---

## 4. Technical Analysis

### 4.1 Capability Matrix Across Protocols (TCL 55C6K Google TV)

| Capability | Android TV Remote v2 (Wi-Fi `6466/6467`) | Bluetooth HID (`BluetoothHidDevice`) | ADB over TCP (`5555` / Wireless Debug) | Google Cast (`8009`) | HDMI-CEC (from PC) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Official vs. Unofficial** | **Reverse-engineered** (built-in Google service, closed protocol) | **Official** Android public API (`API 28+`) | **Official** dev tool (not consumer UX) | **Official** Cast SDK (media apps only) | N/A (PC GPUs lack CEC) |
| **D-pad (Up/Down/Left/Right)** | **Yes** (`RemoteKeyInject`: `KEYCODE_DPAD_*`, short/long press) | **Yes** (HID Keyboard Arrows) | **Yes** (high-latency `input keyevent`) | No | Via TV remote only |
| **Back / Home / OK (Select)** | **Yes** (`KEYCODE_BACK`, `HOME`, `DPAD_CENTER`) | **Yes** (HID Consumer AC Back/Home + Enter) | **Yes** (`input keyevent`) | No | Limited |
| **Volume & Media Controls** | **Yes** (`KEYCODE_VOLUME_*`, `KEYCODE_MEDIA_*`) | **Yes** (HID Consumer Control `0x0C`) | **Yes** (`input keyevent`) | Cast playback only | Volume/Power only |
| **Keyboard / Text Input** | **Yes — Best** (`RemoteImeBatchEdit` / `RemoteImeKeyInject`, full Unicode/IME) | **Yes — Keycode-based** (ASCII/layout keys via HID `0x07`; no direct Unicode/emoji) | **Partial** (`input text`, ASCII/escaping quirks) | No | No |
| **Touchpad / Mouse Pointer** | **NO** (no pointer/cursor message in `remotemessage.proto`) | **YES — True 60–120 Hz** relative `(dx, dy)` + wheel + OS cursor | **Poor** (`input mouse`/`trackball` high latency, awkward cursor UX) | No | No |
| **TV-Side Setup Required** | None (PIN prompt on screen once) | Pair once in TV Bluetooth settings | Enable Developer Options + USB/Network Debugging + RSA prompt | None | Hardware USB-CEC adapter needed |

### 4.2 Deep Dive: Android TV Remote Protocol v2 (`6466` / `6467`)
* **Discovery:** mDNS `_androidtvremote2._tcp.local.`.
* **Pairing (Port `6467`) & Security:**
  * Requires **Mutual TLS (mTLS)**: the client must generate and persist an **RSA-2048 X.509 certificate + private key**, and accept/pin the TV's self-signed server certificate.
  * Pairing transmits `PairingRequest` / `PairingOption` / `PairingConfiguration` -> TV displays a **6-character hex/alphanumeric PIN** -> client computes a **SHA-256 hash** over `(serverCert modulus + exponent) || (clientCert modulus + exponent) || PIN bytes` and sends `PairingSecret`.
  * Once paired, the TV stores the client cert; future sessions connect directly to **Port `6466`** via mTLS without re-entering a PIN.
* **Control Stream (Port `6466`):** Varint-length-delimited Protobuf (`RemoteMessage`) frames:
  * Keys: `RemoteKeyInject { RemoteKeyCode key_code = 1; RemoteDirection direction = 2; }` where `direction` is `START_LONG=1`, `END_LONG=2`, `SHORT=3` (supports hold-to-repeat on D-pad and volume).
  * IME / Text: `RemoteImeShowRequest` / `RemoteTextFieldStatus` / `RemoteImeKeyInject` / `RemoteImeBatchEdit` (`RemoteEditInfo` with `start`/`end`/`value`). Works seamlessly when a TV search field is focused.
  * Heartbeat: `RemotePingRequest` (8) / `RemotePingResponse` (9).
  * App launching: `RemoteAppLinkLaunchRequest` (90) for deep links.
* **Critical Limitation — No Touchpad/Mouse:** Verified from `remotemessage.proto` (fields 1–90): there is **zero** mouse coordinate, relative delta, or virtual cursor message. Even Google's own Google TV app touchpad mode sends discrete `KEYCODE_DPAD_*` swipes.

### 4.3 Deep Dive: Bluetooth HID Device (`BluetoothHidDevice`)
* **Architecture:** Android phone (API 28+, `minSdk` currently `26` in PcRemote, can guard with `@RequiresApi(28)`) obtains `BluetoothProfile.HID_DEVICE`, registers a composite HID Report Descriptor (Report ID 1: Mouse `[buttons, dx, dy, wheel]`; Report ID 2: Keyboard `[modifiers, reserved, keycodes[6]]`; Report ID 3: Consumer Control `[16-bit media/AC usage]`), and connects directly to the paired TCL 55C6K.
* **Touchpad & Mouse Support:** Because the TCL 55C6K acts as a standard Bluetooth HID Host (Android 12/14), connecting a HID mouse immediately activates the **native Android TV mouse cursor**, scrolling, and left/right clicks at Bluetooth HID polling rates—allowing PcRemote's existing `TouchpadScreen` + `GestureProcessor` UX to drive the TV directly!
* **Pairing & Reconnection:** User pairs phone once via TV `Settings > Remotes & Accessories > Add accessory` (TV displays standard Bluetooth pairing confirmation). Subsequent connects call `BluetoothHidDevice.connect(bondedTvDevice)` without PINs, certs, or Wi-Fi IP/mDNS lookup.
* **Limitations:**
  1. Text input sends USB HID keyboard usage codes (US QWERTY mapping), not arbitrary UTF-8 strings (`KEYEVENTF_UNICODE` / `RemoteImeBatchEdit`), so accented/non-Latin/emoji characters from Gboard voice/swipe won't transfer cleanly.
  2. Requires `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE` runtime permissions on Android 12+.
  3. **OEM Phone Dependency:** Some Android OEMs disable `bluetooth.profile.hid.device.enabled` in system properties (causes `getProfileProxy` / `registerApp` failure). Google Pixel phones are known to ship with it enabled.

### 4.4 Deep Dive: ADB over TCP (`5555` / Wireless Debugging)
* Requires TV Developer Options (`Build` x7) + Network Debugging (`5555`) or Android 11+ Wireless Debugging (random port + pairing code).
* TCL 55C6K TVs running Android 12/14 can still expose `5555` when "USB/Network debugging" is enabled (as documented in DriveCinema `TV_COMPATIBILITY.md` §6).
* Implementing an ADB client directly in Android (`adb` RSA auth + transport framing) or routing through Windows `adb.exe` adds major setup friction, RSA prompt issues, and sluggish `input keyevent`/`input mouse` execution (~50–200 ms per shell invocation). Not suitable as a primary consumer remote.

---

## 5. Alternatives Evaluated

1. **Recommended if TV Remote is Built — Standalone or Modular "TV Mode" using `BluetoothHidDevice` (Official API, Touchpad + D-pad + Media):**
   * Preserves PcRemote's signature touchpad experience on the TV, requires zero TLS/X.509/Protobuf/mDNS dependencies, and works even when TV Wi-Fi drops or AP isolation is active.
2. **Alternative — Android TV Remote Protocol v2 (`6466/6467`) inside PcRemote Android (or via Python Backend):**
   * Superior **text/IME** injection (`RemoteImeBatchEdit`) and **Wi-Fi range/power-on** (if TV keeps Wi-Fi alive in standby), plus works from any Android phone regardless of OEM Bluetooth HID support.
   * **Downsides:** No mouse cursor support; reverse-engineered Protobuf schema; requires mTLS X.509 cert generation + mDNS (`_androidtvremote2._tcp`).
3. **Alternative — Separate Companion / Existing Apps (Do Not Build into PcRemote):**
   * Use the official **Google TV** app (for Wi-Fi D-pad + keyboard) or a dedicated Bluetooth HID app alongside PcRemote, keeping PcRemote 100% focused on low-latency Windows PC control.
4. **Hybrid (Overkill for MVP):** Bluetooth HID for mouse/D-pad/media + Android TV Remote v2 for IME text/Wi-Fi. Too much complexity for a small personal utility (`AGENTS.md` §1).

---

## 6. Limitations & Risks

* **No Single Protocol Does Both True Touchpad Mouse + Full Unicode IME:**
  * Android TV Remote v2 has full Unicode IME, **no mouse**.
  * Bluetooth HID has true 60–120 Hz mouse, **no arbitrary Unicode IME** (HID scancodes only).
* **Protocol Fragility (Android TV Remote v2):** Reverse-engineered from Google's private service; a future Google TV Remote Service APK update could alter fields or handshake requirements without warning.
* **Standby / Wake-on-LAN Behavior:** TCL 55C6K standby Wi-Fi/Bluetooth wake behavior depends on TV "Screenless service" / "Quick Start" / "Networked standby" settings; deep sleep may drop both Wi-Fi (`6466`) and Bluetooth connections, leaving IR/RC833A power button as the only reliable cold-wake.
* **Phone OEM `BluetoothHidDevice` Compatibility:** Non-Pixel phones (e.g., certain Motorola/OnePlus/Nokia vendor ROMs) may have `bluetooth.profile.hid.device.enabled = false`.
* **Android TV Mouse Cursor Quirks:** Some Leanback/Google TV apps (including parts of the Google TV launcher and streaming apps) are D-pad-first and may ignore hover or require clicking rather than D-pad focus.

---

## 7. `AGENTS.md` Constraint Alignment

| Option | `AGENTS.md` / `CONTEXT.md` Rule Impact | Exception Required? |
| :--- | :--- | :--- |
| **Keep PcRemote Windows-only; use Google TV app / RC833A for TV** | Fully aligned with `CONTEXT.md` §1 ("controlling a Windows PC") and `AGENTS.md` §1 ("Simplicity First"). | **No** |
| **Add `BluetoothHidDevice` TV Mode in PcRemote Android** | Uses only built-in Android SDK (`API 28+`), no TLS/certs, no mDNS, no new Gradle libraries (`AGENTS.md` §8 clean). **However**, expands scope beyond Windows-only (`CONTEXT.md` §1 *"multi-OS backend support ... specialized app remotes"*). | **Scope Sign-Off Required** (lightweight; no security/dependency violation) |
| **Add Android TV Remote v2 (`6466/6467`)** | **Conflicts directly with `AGENTS.md` §5.1 & `CONTEXT.md` §1** (*"Do not add self-signed TLS ... X.509 certificate generators, custom Android TrustManager certificate pinning"*; *"Explicit Non-Goals: TLS certificate infrastructure"*), **and** conflicts with `CONTEXT.md` §4 (mDNS/NSD avoided in favor of UDP `9877`) and `AGENTS.md` §8 (likely requires Protobuf dependency). | **YES — Explicit User Exception Required** to `AGENTS.md` §5.1, §8, and `CONTEXT.md` §1/§4 |
| **Add ADB over TCP (`5555`) Client** | Requires RSA key management/signing and ADB framing library + Developer Options on TV. | **YES — Exception to `AGENTS.md` §8 / §1** (not recommended) |

---

## 8. Estimated Complexity & Recommendations

### Complexity Estimates (if implemented in `:android`)
* **Option A — `BluetoothHidDevice` TV Mode:** **Medium (~3–5 days)**
  * Needs runtime BT permission flow (API 31+), HID Descriptor definitions (Mouse + Keyboard + Consumer), `BluetoothHidDevice` state machine + `GestureProcessor` adapter, and a small TV remote screen (Touchpad + D-pad/Back/Home/Media/Volume + ASCII key forwarding). No backend changes.
* **Option B — Android TV Remote v2 (`6466/6467`) Client:** **Medium-High (~5–8 days)**
  * Needs Protobuf schemas (`pairingmessage.proto` + `remotemessage.proto`), RSA-2048 X.509 self-signed cert generation + KeyStore/disk persistence, mTLS `SSLContext` + pairing PIN dialog + SHA-256 secret verifier, `NsdManager` `_androidtvremote2._tcp` discovery, reconnect logic, and UI. No backend changes (unless bridged).
* **Option C — Keep PcRemote Windows-only:** **0 days / 0 LOC.**

### Recommendation
1. **Do NOT implement ADB (`5555`), HDMI-CEC, or TCL legacy port `4123`.**
2. **Short-term / MVP:** Keep PcRemote strictly Windows-focused per `AGENTS.md` and `CONTEXT.md` (especially while Phase 4 real-hardware TV testing is pending). Use the TCL RC833A remote or Google TV app for TV navigation.
3. **If TV Control inside PcRemote is explicitly desired after Phase 4:**
   * Choose **`BluetoothHidDevice` (Option A)** if **true touchpad cursor control** + zero TLS/dependency compliance with `AGENTS.md` §5.1 is the priority (and confirm `bluetooth.profile.hid.device.enabled` on the user's primary Android phone).
   * Choose **Android TV Remote v2 (Option B)** *only* if the user explicitly waives `AGENTS.md` §5.1's no-TLS-certs rule and prioritizes **Wi-Fi range + full Unicode IME search typing** over mouse cursor support.

---

## 9. Open Questions / Unverified Version-Dependent Details

1. **Exact Firmware & Android TV Version on User's TCL 55C6K:** Whether the user's specific 55C6K unit is running Android 12 or updated T653T01 Android 14 firmware (e.g., V590+/V6xx), and whether TCL's "Quick Start" / "Networked Standby" keeps Wi-Fi (`6466`) or Bluetooth alive during standby.
2. **Target Android Phone `BluetoothHidDevice` Property:** Runtime verification via `adb shell getprop bluetooth.profile.hid.device.enabled` (or `BluetoothAdapter.getProfileProxy`) on the user's specific phone (Pixel models typically return `true`; other OEMs vary).
3. **TCL 55C6K Open Local Ports:** Unverified on the actual unit whether any TCL proprietary local port (like `4123` or UPnP/DLNA renderer endpoints) is active alongside `6466/6467` and Google Cast `8009`.
4. **Google TV Remote Service Version Stability:** TCL 55C6K updates to Google TV Remote Service (`com.google.android.tv.remote.service`) via Play Store could theoretically change edge behaviors in the reverse-engineered v2 protocol.
