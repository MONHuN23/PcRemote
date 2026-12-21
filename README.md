# PcRemote

A lightweight, personal **Android-to-Windows wireless touchpad, keyboard, and media remote** built for controlling a Windows PC connected to a living-room TV from the couch over home Wi-Fi.

No cloud accounts, no subscriptions, no custom kernel drivers, and no bloat—just a fast, dark-themed native Android app talking directly to a minimal Python Windows server over your local network.

---

## Key Features

### Pointer & Touchpad
* **Adaptive 3-Zone Pointer Ballistics:** Velocity-based acceleration calculated in physical `mm/s` with sub-pixel remainder accumulation. Effortlessly sweep across a 4K TV with a quick flick, or make micro-precision adjustments on tiny browser buttons without Windows OS double-acceleration.
* **Drag Lock:** Double-tap to lock a drag across multiple strokes, lift your finger as needed, and tap again to drop. Classic instant-click mode is also supported.
* **Customizable Gesture Presets:** Configure two-finger tap (Right click, Middle click, Play/Pause), three-finger tap (Keyboard, Play/Pause, Mute, Fullscreen), and three-finger horizontal swipe (Browser Back/Forward or Seek −15/+15s).
* **Pinch-to-Zoom & High-Res Scrolling:** Smooth two-finger vertical/horizontal scrolling and pinch/spread page zoom (`Ctrl+Plus` / `Ctrl+Minus`).
* **Safe Session Cleanup:** Disconnecting, switching apps, or losing Wi-Fi automatically releases any held mouse buttons so you never get stuck in a drag state.

### Keyboard & Clipboard
* **Dual-Mode Native Android Keyboard:**
  * **Smart Mode:** Type, swipe, or voice-dictate full queries using your native keyboard (Gboard, Samsung Keyboard, etc.) and send them atomically.
  * **Live Mode:** Stream characters and backspaces immediately with a local preview surface.
* **Smart Auto-Keyboard:** Automatically opens the phone keyboard (or shows a subtle hint badge) when you click a text field or open a new tab/address bar on Windows. Configurable as *Smart*, *Manual*, or *Off*.
* **Pinned PC Edits & Custom Shortcuts:** One-tap `Copy`, `Paste`, `Cut`, `Undo`, and customizable navigation/shortcut pills (`Esc`, `Tab`, `Arrows`, `Ctrl+T/W/L`, etc.).
* **Explicit Plain-Text Clipboard Transfer:** Opt-in, one-shot **Phone → PC** and **PC → Phone** text transfer (requires PC opt-in and PIN authentication). No background syncing or clipboard snooping.

### Media, Video & Multi-Monitor
* **Touchpad Playback & State-Aware Fullscreen:** Compact `−15s`, `Play/Pause`, `+15s`, and fullscreen controls right on the touchpad when media is active.
* **Windows Media Session Integration:** Control browser videos and media apps directly via Windows SMTC without needing window focus. Includes an optional setting to target the selected video window for fullscreen toggles and a **Video** menu for Windows Magnifier zoom.
* **Multi-Monitor Jump, Lock & Nicknames:** View your display layout map, jump the cursor directly to your TV, lock phone cursor movement to a single display (while keeping your physical desk mouse free), and assign custom nicknames (e.g., *"TV"*).

### Networking & Security
* **Zero-Config LAN Discovery:** Automatic UDP subnet broadcast discovery (port `9877`) with manual IP fallback—no mDNS/Bonjour headaches.
* **Low-Latency WebSocket Transport:** Single TCP port (`9876`) with `TCP_NODELAY` enabled for smooth 60–120 Hz tracking.
* **Simple Home Auth:** Optional 4-digit PIN (entered once and cached per host) plus HTTP `Origin` header rejection to block Cross-Site WebSocket Hijacking from browser tabs.
* **Desktop App & System Tray:** Runs as a standard (non-elevated) user process with an optional GUI window and system tray icon.

---

## Architecture

```mermaid
flowchart LR
    subgraph Android["Android Client (Kotlin + Jetpack Compose)"]
        Touch["Touchpad & Gesture Processor<br/>(px -> mm, hardware timestamps)"]
        Controls["Quick Controls, Media,<br/>Displays & Native Keyboard"]
        WSClient["OkHttp WebSocket Client<br/>+ UDP Broadcast Discovery"]
        Touch --> WSClient
        Controls --> WSClient
    end

    subgraph Network["Local Home Wi-Fi LAN"]
        UDP["UDP Port 9877<br/>(Broadcast -> Unicast Reply)"]
        WS["WebSocket ws://IP:9876/ws<br/>(JSON frames, TCP_NODELAY=1)"]
    end

    subgraph Windows["Windows Backend (Python 3.11+)"]
        Disc["Asyncio UDP Discovery"]
        WSServer["websockets Server<br/>(PIN Auth, Clean Takeover)"]
        Ballistics["3-Zone Ballistics &<br/>Sub-Pixel Accumulator"]
        Input["Win32 ctypes SendInput<br/>(Per-Monitor DPI V2)"]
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

## Getting Started

### Prerequisites
* **Windows PC:** Windows 10/11, Python 3.11+ (or the packaged `PcRemote.exe`).
* **Android Device:** Android device on the same local Wi-Fi network (AP/client isolation must be disabled on your router).
* **Firewall:** Allow inbound traffic on **TCP `9876`** (WebSocket) and **UDP `9877`** (Discovery) on your private network profile.

### 1. Run the Windows Backend

Clone the repository and install the backend package:

```bash
cd backend
pip install -e .
```

Optional extras:
* `[gui]` — Desktop window (`customtkinter`) and system tray (`pystray`, `Pillow`)
* `[media]` — Windows SMTC media session control (`PyWinRT`)

Start the server:

```bash
# Console mode
python -m pcremote

# With desktop GUI & system tray
python -m pcremote --gui

# Without PIN authentication
python -m pcremote --no-pin

# Dry-run mode (logs input without moving the real cursor — great for testing)
python -m pcremote --dry-run
```

On first launch, a 4-digit PIN is generated and saved to `config.json` (unless `--no-pin` is used).

### 2. Build & Install the Android Client

Open the `android/` directory in Android Studio, or build the debug APK via Gradle:

```bash
cd android
./gradlew assembleDebug
```

Install `android/app/build/outputs/apk/debug/app-debug.apk` on your phone, open **PcRemote**, select your PC from the discovered list, and enter the 4-digit PIN.

---

## Running Tests

### Backend (Python)
```bash
python -m pytest -q backend/tests
```

### Android (Unit & Robolectric)
```bash
cd android
./gradlew testDebugUnitTest
```

### Live Loopback Integration Test
Start an isolated dry-run backend on loopback with a temporary config, then run the opt-in Android integration test:

```bash
# Terminal 1 (Backend)
python -m pcremote --dry-run --no-gui --host 127.0.0.1 --port 19876 --discovery-port 19877 --config temp_config.json

# Terminal 2 (Android)
cd android
./gradlew testDebugUnitTest --tests "*LiveBackendIntegrationTest" \
  -Dpcremote.liveIntegration=true \
  -Dpcremote.testPort=19876 \
  -Dpcremote.discoveryPort=19877 \
  -Dpcremote.testPin=4829 \
  --rerun-tasks
```

---

## Repository Structure

```text
PcRemote/
├── CONTEXT.md               # Technical architecture & v1 wire protocol contract
├── IMPLEMENTATION_PLAN.md   # Roadmap, milestones & release checklists
├── backend/                 # Windows Python 3.11+ server (websockets + Win32 ctypes)
│   ├── src/pcremote/
│   └── tests/
└── android/                 # Android Kotlin + Jetpack Compose client
    └── app/src/
        ├── main/java/com/pcremote/client/
        └── test/java/com/pcremote/client/
```

---

## Known Limitations

* **Elevated Windows (UIPI):** Because the backend runs as a standard non-elevated user process for safety, Windows blocks simulated input when an Administrator window (e.g., Task Manager, UAC prompts) is focused. Launch the backend as Administrator only if you need to control elevated windows.
* **Unencrypted LAN Traffic:** Designed strictly for trusted home Wi-Fi networks (`ws://`). The 4-digit PIN gates access but does not encrypt WebSocket frames.
* **3D Games Using Raw Input (`WM_INPUT`):** Default `absolute_delta` mode is optimized for desktop/TV browsing without OS acceleration interference. Switch `"mouse_mode"` to `"relative_raw"` in `config.json` for games that ignore cursor coordinates.