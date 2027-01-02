# PcRemote

**Turn your Android phone into a touchpad, keyboard and video remote for your Windows PC.**

PcRemote is made for a PC that is connected to a TV. You sit on the couch, and your phone moves the cursor, types, pauses the video and makes it fullscreen. The phone talks directly to the PC over your home Wi-Fi. There is no account, no cloud, no subscription and no driver to install.

**[Download the latest version](https://github.com/MONHuN23/PcRemote/releases/latest)** (`PcRemote.exe` for the PC, `PcRemote.apk` for the phone)

<p align="center">
  <img src="docs/frontend/img/main-screen.png" width="260" alt="Main screen with the touchpad, the list of playing videos, playback buttons and quick controls">
  &nbsp;&nbsp;
  <img src="docs/frontend/img/media-panel.png" width="260" alt="Media panel with the title, timeline, playback buttons, jump button and volume">
</p>

## What it can do

| | |
| :--- | :--- |
| 🖱️ **[Touchpad](#touchpad)** | Move, click, drag, scroll and zoom with gestures |
| ⌨️ **[Keyboard](#keyboard-and-clipboard)** | Type with your own phone keyboard, including swipe and voice |
| 🎬 **[Video control](#video-and-media)** | Play, pause, seek and fullscreen for browsers and media apps |
| 🎯 **[Jump to media](#jump-to-media)** | See what is playing on the PC and go there with one tap |
| 🔊 **[Volume](#volume-and-zoom)** | Change the volume of the whole PC or only the playing app |
| 🖥️ **[Displays](#displays)** | Move the cursor between monitors, set brightness and change the Windows desktop layout |
| 🔌 **[Power](#power)** | Lock, sleep, restart or shut down the PC, now or with a timer |
| 🚀 **[Favorite apps](#favorite-apps)** | Open programs that you approved on the PC |
| 🔒 **[Private](#connection-and-security)** | Designed for trusted home networks, with PIN protection enabled by default |

## Features

### Touchpad

* **Natural pointer speed.** Slow movements are precise enough for small buttons. A quick flick crosses a 4K TV.
* **Gestures:**

| Gesture | What it does |
| :--- | :--- |
| Tap | Left click |
| Hold, then move | Drag |
| Double tap, then move | Drag Lock: keep dragging even when you lift your finger, then tap to drop |
| Slide two fingers | Scroll up, down or sideways |
| Pinch or spread | Zoom the web page |
| Two-finger tap | Right click, or choose middle click or play/pause |
| Three-finger tap | Off at first. Choose keyboard, play/pause, mute or fullscreen |
| Three-finger swipe | Off at first. Choose browser back/forward or seek −15 / +15 s |

* **Your settings.** Change pointer sensitivity, scroll speed, scroll direction, vibration and the two- and three-finger gestures.
* **Quick buttons.** Back, Forward, scroll, volume, mute and keyboard are always under the touchpad. One more button does a double click or zooms the screen, whichever you choose.
* **No stuck buttons.** If the phone loses the connection, the PC releases every held mouse button and key.

### Keyboard and clipboard

* **Your own keyboard.** Use Gboard, Samsung Keyboard or any other, with suggestions, swipe typing and voice input.
* **Two ways to type.** *Smart* lets you write the text first and send it in one go. *Live* sends each letter as you type.
* **Opens by itself.** Click a text field on the PC and the phone keyboard appears. You can switch this to a small hint dot, or turn it off.
* **Shortcuts.** Copy, paste, cut, undo, arrows, `Esc`, `Tab`, browser keys and more. Pin up to five favourites next to the keyboard.
* **Clipboard transfer.** Send copied text from the phone to the PC or back, only when you tap the button. It is off until you allow it on the PC, and it needs a PIN.

### Video and media

* **Playback buttons appear when something plays.** Play, pause, −15 s, +15 s and fullscreen sit right under the touchpad. Play, pause and seek work even when the video is not in front.
* **Media panel.** See the app, title and channel, drag the timeline to any point, and skip to the previous or next item.
* **Works with most players.** Browsers, Spotify, VLC and other apps that show up in the Windows media controls. What you can do depends on the app: some players do not allow seeking, for example.
* **Fullscreen on many video sites.** PcRemote presses the player's own fullscreen button and tries the `F` key if that fails. It is not limited to YouTube.
* **Fullscreen from anywhere.** Turn on **Focus video for fullscreen** in the phone's settings, and the PC first brings the video window to the front.

### Jump to media

* **One list of everything that plays.** It shows media apps and browser tabs with sound on all your monitors, including background tabs.
* **One tap to go there.** The PC brings up the tab or app and moves the cursor to it. The frame button next to it also makes the video fullscreen.

The tab list works with Chromium browsers such as Brave, Chrome and Edge.

### Volume and zoom

* **Whole PC or one app.** Change or mute the volume of the whole PC, or only of the app that is playing.
* **Screen magnifier.** Zoom in around the cursor with the Windows Magnifier when text on the TV is too small.

### Displays

* **Map of your monitors.** See where the cursor is, plus each monitor's resolution, refresh rate and scaling. The map is also available with one active display.
* **Jump and lock.** Move the cursor to another monitor with one tap, or keep the phone's cursor on one monitor. Your normal mouse stays free.
* **Brightness.** Adjust brightness from the phone on supported DDC/CI monitors and compatible Windows laptop panels.
* **Switch displays.** Use one screen, change the main display or remove a screen from the Windows desktop (“Disconnect from desktop”). This leaves the panel's power controls alone. The PC goes back to the previous layout after 15 seconds unless you choose **Keep** on the phone or in the PC window. If that doesn't work, both say so.
* **Bring a window back.** With more than one screen, Displays can move the front window left or right. “Previous app”, “Move window left” and “Move window right” can also be pinned as keyboard shortcuts.
* **Desktop, Cinema, All displays.** Save the layouts you use as display profiles, on the phone (Displays → Display profiles) or in the PC window (Settings → Display profiles). Later one tap shows the profile and another one tries it. Keep saves it, otherwise the PC goes back. A profile only changes which displays are on, not a screen's power or its input.
* **Turn on one display.** A connected display that is off is listed under “Connected · outside desktop” with **Enable**.
* **Bring a display back.** If it isn't listed there, open Controls → Displays → Extend all. Windows may recall an earlier layout. If a screen stays missing, check its power and input, then press Win+P on the PC or enable it in Windows Display settings. The same helps if PcRemote stops before it could go back.
* **Nicknames.** Give monitors names you recognise, such as "Living room TV".

### Power

* **Lock, sleep, restart or shut down.** The Power button is in the top corner. Restart and shut down ask first.
* **Unsaved work is safer.** PcRemote never forces apps to close. If one still wants to save something, the PC stays on and the phone tells you.
* **Sleep timer.** Turn on **Sleep timer** in the PcRemote window (it needs the PIN). Then open Controls → Power & timer on the phone and choose sleep, shut down or hibernate in 1 second to 24 hours. The timer runs on the PC, so you can close the app. PcRemote has to keep running there. You can cancel it on the phone or at the PC. A TV's own sleep timer is separate.
* **Turning it back on happens at the PC.** The phone cannot unlock, wake or start it. After a restart, sign in to Windows (PcRemote has to start with Windows), then tap **Reconnect** on the phone. It tries three times by itself and then stops.

### Favorite apps

* **Open an app from the couch.** On the PC open **Settings → Approved apps** in the PcRemote window, choose up to 12 programs and turn on **Allow launch** for each. Then turn on **Allow phone to open apps** (it needs the PIN). On the phone they are under Controls → Apps.
* **Four favorites.** Pin up to four to the top of Controls. Tap a running favorite to open its window details or choose from its windows. Tap a closed favorite to start it if the PC allows it.
* **Projects.** Visual Studio Code can open a project folder that you chose on the PC.
* **The PC decides.** The phone sees only names and icons. It can't choose a file, add a parameter or get administrator rights. Over Tailscale each app needs its own permission.

### Connection and security

* **Finds your PC automatically.** You can also enter the address by hand.
* **Two phones (optional, off by default).** Turn on **Two phones** in the PcRemote window. Two phones at home then stay connected and take turns: the first touch gets control, and the other phone can go on 1.5 seconds after the last one. Without it, a second phone replaces the first.
* **4-digit PIN.** You enter it once per PC. Repeated wrong attempts have to wait, and you can create a new PIN at any time.
* **Network access.** The PC rejects web page connections and filters client addresses. Devices on other private networks and some VPNs may also pass that filter. Keep the PIN on and limit Windows Firewall access to trusted devices and networks. Never forward the ports to the internet.
* **Away from home (optional, off by default).** Connect through [Tailscale](https://tailscale.com) after you allow your phone on the PC. See [Use it over Tailscale](#use-it-over-tailscale).
* **Runs quietly.** The Windows app shows the status and PIN, hides in the system tray and can start when you sign in to Windows.

> [!WARNING]
> The connection is **not encrypted** by PcRemote. Use it only on a home network you trust, or through Tailscale.

## Getting started

You need a **Windows 10 or 11** PC and a phone with **Android 8.0 or newer**, both on the same home network.

1. **PC:** download `PcRemote.exe` from the [latest release](https://github.com/MONHuN23/PcRemote/releases/latest) and start it. The file is not signed, so Windows may warn you. Choose **More info → Run anyway**.
2. **Firewall:** when Windows asks, allow access on **private networks**.
3. **Phone:** download and install `PcRemote.apk`. Android may ask you to allow installing apps from your browser.
4. **Connect:** open PcRemote on the phone, tap your PC and enter the PIN shown in the PC window.

**The phone cannot find the PC?** Check that both are on the same Wi-Fi and that the router's *AP isolation* or *client isolation* is off. The PC must accept TCP port `9876` and UDP port `9877`. You can also type in the address shown in the PC window.

**Remove a PC from the phone:** open **Connect to PC** and choose **Forget PC**. It works while the PC is off, too. The phone removes that address and its PIN. The PC itself does not change.

### Use it over Tailscale

Not yet tried on a real network by the developers. The [checklist](research/OPEN_QUESTIONS.md#r8-n-m83) also explains the limits.

1. Install the official Tailscale app on the PC and the phone and sign in to the same account.
2. **PC:** open **Settings > Tailscale** in the PcRemote window. Enter the **phone's** address from the Tailscale app (`100.x.y.z`), choose **Approve**, then turn on **Allow remote access**. The PIN has to be on.
3. **Phone:** in **Connect to PC > Remote access** enter the **PC's** address, connect and type the PIN. From then on you can choose **Local** or **Tailscale**.

Mouse and keyboard work as at home, so an allowed phone has full control of the PC. Text transfer and display names need an extra permission on the PC. Changing the display setup works at home only. Never open a port on your router for PcRemote.

**Did you use PcRemote over Tailscale before?** The PC now refuses that until you do step 2 once. The phone then asks for the PIN again. A short name such as `tv-pc` no longer works there: use the `100.x.y.z` address or the full name ending in `.ts.net`.

## Known limits

* **Administrator windows.** Windows does not let PcRemote control apps that run as administrator, such as Task Manager, or permission prompts. Start `PcRemote.exe` as administrator only if you need this.
* **Fullscreen.** Some free video sites open an ad on the first press, so you may need to tap again. A few players do not support it at all.
* **Jump to media.** Firefox tabs are not listed, and paused videos in background tabs may be missing. Brave can hide background tabs from Windows during fullscreen. Exit fullscreen and reopen Jump to refresh the list.
* **Sleep.** PCs that only have Modern Standby, such as many new laptops, do not offer it. The phone then shows no Sleep.
* **Brightness.** The slider appears only when the PC finds a supported brightness provider. The internal-panel fallback passed simulated tests. Compatibility on the physical work laptop is still unverified.
* **3D games.** Some games ignore the cursor position. Set `"mouse_mode": "relative_raw"` in `config.json` for them.

---

# For developers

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

## Run from source

**Windows server** (Python 3.11 or newer):

```bash
cd backend
pip install -e ".[gui,media]"
python -m pcremote --gui
```

`websockets` is the only required package. The `gui` extra adds the window and tray icon, and `media` adds video control.

| Option | What it does |
| :--- | :--- |
| `--gui` / `--no-gui` | Start with the window, or in the console (the default from source) |
| `--no-pin` | Do not ask for a PIN |
| `--dry-run` | Only log input and never move the real cursor |
| `--no-media-control` | Turn off video and media control |
| `--no-focus-detect` | Do not open the phone keyboard automatically |
| `--config <path>` | Use another settings file |

`PcRemote.exe` accepts the same options and keeps its settings in `%APPDATA%\PcRemote\config.json`.

**Android app:** open `android/` in Android Studio, or build it with Gradle:

```bash
cd android
./gradlew assembleDebug
```

The app is created at `android/app/build/outputs/apk/debug/app-debug.apk`.

## Running tests

### Backend (Python)
```bash
python -m pytest -q backend/tests
```

### Android (unit and Robolectric)
```bash
cd android
./gradlew testDebugUnitTest
```

### Live loopback integration test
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

## Repository and documentation

```text
backend/                 Windows server (Python, websockets, Win32 through ctypes)
android/                 Android app (Kotlin, Jetpack Compose)
docs/                    Documentation of every module
CONTEXT.md               Architecture and the wire protocol
IMPLEMENTATION_PLAN.md   Roadmap and release checks
```

Start with [docs/index.md](docs/index.md). It lists what is documented where.
