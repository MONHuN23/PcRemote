# Desktop App: Window + Tray (`docs/backend/desktop.md`)

> **Modules:** `gui.py`, `gui_window.py`, `desktop.py`, `single_instance.py`, `autostart.py`, `app_icon.py`, `tray.py`
> **Extra:** `pip install ".[gui]"` (`customtkinter`, `pystray`, `Pillow`). The core server and its tests still need only `websockets`.

---

## 1. Behaviour

* `PcRemote.exe` (double-click) opens a small dark window (Android app colours) and a tray icon. `python -m pcremote` stays console-only unless `--gui` is given.
* The window shows: server status (starting / ready / phone connected + its IP / error), this PC's name, LAN IP address(es) + port with **Copy**, the PIN in large digits with **Copy** and **New**, switches for **Start with Windows**, **Auto keyboard** (`keyboard_popup_mode`: on = `"smart"`, off = `"disabled"`; the phone picks Off / Manual / Smart within that) and **Require PIN** (`auth_enabled`), plus **Hide to tray** and **Quit PcRemote**.
* Closing the window (X) only hides it; the server keeps running. The first hide shows a tray notification. Tray menu: **Open PcRemote** (default, also on icon click), PC name, status, PIN, **Quit**. The tray icon gets a green dot while a phone is connected. Only **Quit** stops the server.
* Without pystray/Pillow (no tray) closing minimises to the taskbar instead. Without a usable window toolkit/display, `run_gui` falls back to console mode with the tray.
* Startup errors in window mode (bad `config.json`, port in use...) are shown in a message box / the status line instead of a console. Window mode also logs to `pcremote.log` next to `config.json` (rotating, 512 KB).

## 2. Threads

| Thread | Owns |
| :--- | :--- |
| main | Tk / customtkinter mainloop (`gui_window.PcRemoteWindow`) |
| `pcremote-server` | `desktop.ServerThread`: `asyncio.run(__main__.run(cfg, backend, stop=..., on_ready=...))` |
| pystray | tray icon (`tray.start_tray(..., on_open=...)`) |
| `pcremote-instance` | single-instance listener |

Tray and single-instance callbacks never touch Tk: they post `"show"` / `"quit"` to a queue that the window drains every 300 ms (it also polls `ServerThread.status()`).

## 3. Settings

`desktop.SettingsActions` writes only the changed key with `config.update_config_file(path, {...})` (validated; CLI overrides such as `--port` or `--no-pin` are never written back):

| Control | Config key | Applied |
| :--- | :--- | :--- |
| New PIN | `pin` | live (the server reads `cfg.pin` on every login; connected phone stays connected) |
| Require PIN | `auth_enabled` | server restart in the background (discovery advertises `auth_required` at start) |
| Auto keyboard | `keyboard_popup_mode` (`"smart"` / `"disabled"`) | server restart in the background (the focus watcher is created at start) |
| Start with Windows | — (registry) | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` value `PcRemote` = `"<PcRemote.exe>" --minimized` |

`autostart.Autostart(run_key, command)` takes a `RunKey` (`get/set/delete`) so tests use a dict fake. When the frozen exe starts and the Run value points elsewhere (exe moved), `repair()` re-points it.

## 4. Single Instance

`single_instance.SingleInstance` listens on `127.0.0.1:39876` (loopback only; `SO_EXCLUSIVEADDRUSE` on Windows). A second window-mode launch cannot bind it, sends `PCREMOTE SHOW\n`, gets `PCREMOTE OK\n`, and exits with code 0 while the first instance shows its window. If something else owns the port (no `OK`), the app runs without the guard. Console mode (`--no-gui`) does not take the lock.

## 5. CLI

| Flag | Purpose |
| :--- | :--- |
| `--gui` / `--no-gui` | Force window mode / console mode (exe default: window; `python -m pcremote` default: console) |
| `--minimized` | Window mode: start hidden in the tray (used by Start with Windows) |

## 6. Tests

`tests/test_desktop.py` (no display needed): `ServerThread` start/health/connected client/port-in-use/restart/stop, `SettingsActions`, `update_config_file`, `main()` window vs console routing, single instance hand-off, Run-key fake (+ a real-registry round trip on Windows CI), IP filtering, icon. `tests/test_gui_window.py` builds the real window and is skipped without customtkinter or a display (CI runs it under `xvfb-run`).
