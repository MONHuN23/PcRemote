# Backend Overview (`docs/backend/overview.md`)

> **Owner:** Claude (Phase 2) | **Runtime:** Python 3.11+ on Windows 10/11 | **Location:** `backend/src/pcremote/`
> **Status:** M2.1–M2.7 implemented (config, protocol, input, ballistics, WebSocket server, CLI, UDP discovery, optional tray).

---

## 1. Purpose

The Windows backend receives low-latency JSON commands from the Android client over a single local WebSocket (`ws://<ip>:9876/ws`), responds to UDP LAN discovery probes (`9877`), applies 3-zone adaptive pointer ballistics, and injects mouse, scroll, keyboard, and volume events into Windows via Win32 `SendInput`.

---

## 2. Dependencies

| Package | Role | Status |
| :--- | :--- | :--- |
| `websockets >= 14.0` | Async WebSocket + HTTP `/health` server (`websockets.asyncio.server`) | **Required** (sole runtime dependency) |
| Python stdlib (`asyncio`, `ctypes`, `dataclasses`, `json`, `logging`, `socket`, `secrets`) | UDP discovery, Win32 API calls, config, validation | Built-in |
| `pystray` + `Pillow` | Optional `--tray` system tray icon | Optional extra (`[tray]`) |
| `customtkinter` + `pystray` + `Pillow` | Desktop window + tray (`--gui`, default for `PcRemote.exe`); see [desktop.md](desktop.md) | Optional extra (`[gui]`), bundled in the exe |
| Python stdlib `ctypes` (CCD `QueryDisplayConfig`, `GetMonitorInfoW`) | Multi-monitor list, cursor jump/lock (M5.2); see [display.md](display.md) | Built-in |
| PyWinRT (`winrt-runtime` 4.x + `winrt-Windows.Media.Control` & co.) | Browser/app media sessions (play/pause, ±15 s); see [media.md](media.md) | Optional extra (`[media]`, Windows only), bundled in the exe |
| `comtypes` | Optional `M2.8` UIA gain dampener (off by default; recommended skip for MVP) | Optional extra (only if requested) |
| `pytest`, `pytest-asyncio` | Automated unit & integration tests | Dev only |

**Forbidden:** `pyautogui`, `pynput`, `fastapi`, `flask`, `django`, `sqlalchemy`, `zeroconf`, `pydantic`.

---

## 3. Planned Module Dependency Graph

```mermaid
flowchart TD
    Main["__main__.py<br/>(CLI entry)"] --> Config["config.py<br/>(config.json & PIN)"]
    Main --> Server["server.py<br/>(WebSocket lifecycle)"]
    Main --> Discovery["discovery.py<br/>(UDP 9877 responder)"]
    Main --> Tray["tray.py<br/>(optional --tray)"]
    Main -.--gui.-> Gui["gui.py + gui_window.py<br/>(window, hide-to-tray)"]
    Gui --> Desktop["desktop.py<br/>(ServerThread, settings)"]
    Gui --> Tray
    Gui --> Single["single_instance.py"]
    Gui --> Auto["autostart.py<br/>(HKCU Run)"]
    Win32 --> Dll["win32_dll.py<br/>(DLLs from System32 only)"]
    Main --> Win32["win32_input.py<br/>(ctypes SendInput)"]
    Main --> Mock["input_backend.py<br/>(InputBackend + Mock)"]

    Server --> Protocol["protocol.py<br/>(JSON parse & validate)"]
    Server --> Ballistics["ballistics.py<br/>(3-zone mm/s curve)"]
    Server --> Mock
    Win32 -.implements.-> Mock
    Ballistics -.optional lock-free read.-> UIA["precision_uia.py<br/>(optional M2.8)"]
```

---

## 4. CLI Entry (`__main__.py`, M2.6 ✅)

`main(argv, *, default_gui=False)`; `run(cfg, backend, *, stop=None, on_ready=None)` also serves the desktop window's background thread. Invoked as `python -m pcremote` (starts both WebSocket `9876` and UDP discovery `9877`, shuts down cleanly on `Ctrl+C`):

| Flag | Default | Purpose |
| :--- | :--- | :--- |
| `--host` | `0.0.0.0` | Bind address for WebSocket and UDP discovery |
| `--port` | `9876` | WebSocket TCP port |
| `--discovery-port` | `9877` | UDP discovery port |
| `--no-pin` | `false` | Disables PIN prompt (`auth_required: false`) |
| `--dry-run` | `false` | Uses `LoggingMockInputController` (never moves real cursor) |
| `--no-focus-detect` | `false` | Don't send `focus` hints (no automatic phone keyboard on PC text fields) |
| `--no-media-control` | `false` | Don't let the phone control media sessions (browser videos); `media_session` then answers `available: false` |
| `--tray` | `false` | Lazily loads `tray.py` (`pystray` + `Pillow`); falls back to console if missing |
| `--verbose` | `false` | Enables `DEBUG` logging (never log every `move` at `INFO`) |
| `--gui` / `--no-gui` | console for `python -m pcremote`, window for `PcRemote.exe` | Desktop window + tray; closing the window keeps the server running ([desktop.md](desktop.md)) |
| `--minimized` | `false` | With the window: start hidden in the tray (Start with Windows uses it) |

---

## 5. Runtime Process Rules

* Run as a **normal user process** (not a Windows Service, no Administrator required). Documented limitation: Windows UIPI blocks `SendInput` into elevated Administrator windows (e.g., Task Manager).
* Call `SetProcessDpiAwarenessContext(-4)` (Per-Monitor DPI Awareness V2) once at startup before querying cursor or screen metrics.
* Keep each module ~100–250 lines with full type annotations (`from __future__ import annotations`).
