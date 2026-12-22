# Desktop App: Window + Tray (`docs/backend/desktop.md`)

> **Modules:** `gui.py`, `gui_window.py`, `desktop.py`, `single_instance.py`, `autostart.py`, `app_icon.py`, `tray.py`
> **Extra:** `pip install ".[gui]"` (`customtkinter`, `pystray`, `Pillow`). The core server and its tests still need only `websockets`.

---

## 1. Pairing and window controls

Double-click **PcRemote.exe** to open the dark Windows companion. The Python command `python -m pcremote` starts in console mode unless you pass `--gui`.

![PcRemote pairing window with synthetic PC, address and PIN](img/desktop-window.png)

1. Wait for the ready message. A blue dot means the server is waiting, green means connected and amber means starting or restarting. A red dot accompanies the startup error and recovery steps. In **DRY RUN** the PC simulates input.
2. On the same Wi-Fi, open PcRemote on the phone and choose the name under **This PC**. For manual pairing, use the displayed address and port. **Copy address** copies the first endpoint. If there is no address, connect the PC to Wi-Fi or Ethernet and reopen the window from the tray to refresh it.
3. Enter the four digits shown under **PIN** if prompted. **Copy PIN** copies the digits without spaces. **New PIN** changes the next login and keeps the current phone connected. With **Require PIN** off, both PIN buttons are disabled.

The window opens at 392 × 952 logical units where space permits. The scroll area contains separate status, connection details and Settings cards. Resize or scroll to reach Settings. On very short displays the header and footer scroll too. Tab and Shift+Tab move between available controls. Space toggles a switch. Space or Enter activates a focused button.

**Hide to tray**, X and Alt+F4 leave the server running. The first hide requests a notification. Open the tray icon or launch again to restore the same window and refresh addresses. The tray lists the PC name, current status and PIN when enabled. A green dot on the icon indicates a connection. To stop the server, choose **Quit PcRemote** or **Quit** in the tray.

If the tray is unavailable, the window offers **Minimize**. Closing this window minimizes it to the taskbar. **Start with Windows** then starts with a visible window. If the window toolkit or display is unavailable, the server runs without a window and attempts to start a tray icon.

Configuration and input initialization failures use a startup dialog when available. Port conflicts appear in the status area. Window mode logs to `pcremote.log` next to `config.json` with 512 KB rotation.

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
| Allow text transfer | `clipboard_enabled` | server restart in the background. Reconnect with the PIN to activate the new permission |
| Start with Windows | — (registry) | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` value `PcRemote` = `"<PcRemote.exe>" --minimized` |

Changing **Auto keyboard**, **Require PIN** or **Allow text transfer** restarts the server. Check the status before reconnecting. Auto keyboard respects a configured `manual` ceiling until you change the switch. Turning the switch back on selects `smart`.

Text transfer requires actual PIN authentication. Turning off Require PIN disables transfers while retaining your saved choice. Each action transfers one plain-text value. Use trusted Wi-Fi only because the text is unencrypted.

`autostart.Autostart(run_key, command)` takes a `RunKey` (`get/set/delete`) so tests use a dict fake. When the frozen exe starts and the Run value points elsewhere (exe moved), `repair()` re-points it.

## 4. Single Instance

`single_instance.SingleInstance` listens on `127.0.0.1:39876` (loopback only; `SO_EXCLUSIVEADDRUSE` on Windows). A second window-mode launch cannot bind it, sends `PCREMOTE SHOW\n`, gets `PCREMOTE OK\n`, and exits with code 0 while the first instance shows its window. If something else owns the port (no `OK`), the app runs without the guard. Console mode (`--no-gui`) does not take the lock.

## 5. CLI

| Flag | Purpose |
| :--- | :--- |
| `--gui` / `--no-gui` | Force window mode / console mode (exe default: window; `python -m pcremote` default: console) |
| `--minimized` | Start hidden only when the tray is available (used by Start with Windows) |

## 6. Tests

`tests/test_desktop.py` (no display needed): `ServerThread` start/health/connected client/port-in-use/restart/stop, `SettingsActions`, `update_config_file`, `main()` window vs console routing, single instance hand-off, Run-key fake (+ a real-registry round trip on Windows CI), IP filtering, icon. `tests/test_gui_window.py` builds the real window and is skipped without customtkinter or a display (CI runs it under `xvfb-run`).

`tests/test_tray_ui.py` uses fake menus, notifications, clocks and server callbacks. Widget tests use synthetic addresses and PINs, a fake clipboard and parented dialog stubs. On Windows with Pillow supporting capture by window handle, set `PCREMOTE_CAPTURE_DIR` to an isolated output directory to include the synthetic window captures. Check the resulting client dimensions and all four switches before updating this guide’s image. Narrator, mixed-DPI movement, taskbar behavior, actual tray notifications and packaged startup still need hands-on verification.
