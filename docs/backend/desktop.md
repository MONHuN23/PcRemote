# Desktop App: Window + Tray (`docs/backend/desktop.md`)

> **Modules:** `gui.py`, `gui_window.py`, `desktop.py`, `single_instance.py`, `autostart.py`, `app_icon.py`, `tray.py`
> **Extra:** `pip install ".[gui]"` (`customtkinter`, `pystray`, `Pillow`). The core server and its tests still need only `websockets`.

---

## 1. Pairing and window controls

Double-click **PcRemote.exe** to open the dark Windows companion. The Python command `python -m pcremote` starts in console mode unless you pass `--gui`.

![PcRemote pairing window with synthetic PC, address and PIN](img/desktop-window.png)

1. Wait for the ready message. A blue dot means the server is waiting, green means connected and amber means starting or restarting. A red dot accompanies the startup error and recovery steps. In **DRY RUN** the PC simulates input.
2. On the same Wi-Fi, open PcRemote on the phone and choose the name under **This PC**. For manual pairing, use the displayed address and port. **Copy** next to it copies the first endpoint. If there is no address, connect the PC to Wi-Fi or Ethernet; the open window looks again every 10 s.
3. Enter the four digits shown under **PIN** if prompted. **Copy** next to it copies the digits without spaces. **New PIN** disconnects the current phone, which then has to enter the new PIN. Turning **Require PIN** off asks for confirmation, because any device on the network can then control the PC; the window keeps showing that warning, the tray shows `PIN: off`, and both PIN buttons are disabled.

The window opens at 480 × 800 logical units where space permits. The scroll area contains separate status, connection details and Settings cards. Resize or scroll to reach Settings. On very short displays the header and footer scroll too. Tab and Shift+Tab move between available controls. Space toggles a switch. Space or Enter activates a focused button.

**Hide to tray**, X and Alt+F4 leave the server running. The first hide requests a notification. Open the tray icon or launch again to restore the same window. The tray lists the PC name, current status and the PIN (or `PIN: off`). A green dot on the icon indicates a connection. To stop the server, choose **Quit PcRemote** or **Quit** in the tray.

If the tray is unavailable, the window offers **Minimize**. Closing this window minimizes it to the taskbar. **Start with Windows** then starts with a visible window. If the window toolkit or display is unavailable, the server runs without a window and attempts to start a tray icon.

Configuration and input initialization failures use a startup dialog when available. A damaged settings file is kept as `config.json.broken` and replaced by defaults with a new PIN. Port conflicts appear in the status area, and the server tries again by itself after 5, 10, 20 and then every 30 seconds. If only the discovery port is taken, the server runs and the window asks you to enter the address in the app. Window mode logs to `pcremote.log` next to `config.json` with 512 KB rotation.

## 2. Threads

| Thread | Owns |
| :--- | :--- |
| main | Tk / customtkinter mainloop (`gui_window.PcRemoteWindow`) |
| `pcremote-server` | `desktop.ServerThread`: `asyncio.run(__main__.run(cfg, backend, stop=..., on_ready=...))` |
| pystray | tray icon (`tray.start_tray(..., on_open=...)`) |
| `pcremote-instance` | single-instance listener |

Tray and single-instance callbacks never touch Tk: they post `"show"` / `"quit"` to a queue that the window drains every 300 ms (it also polls `ServerThread.status()`). An error in one poll is logged and never ends the polling. Short-lived `pcremote-addresses` threads look up the PC's addresses while the window is visible.

## 3. Settings

`PcRemote.exe` reads only `%APPDATA%\PcRemote\config.json`, so a `config.json` in the folder it is started from is ignored (with a log line); use `--config <path>` for another file. From source, `./config.json` still comes first.

`desktop.SettingsActions` writes only the changed key with `config.update_config_file(path, {...})` (validated; CLI overrides such as `--port` or `--no-pin` are never written back):

| Control | Config key | Applied |
| :--- | :--- | :--- |
| New PIN | `pin` | live; the connected phone is disconnected (`4001`) and earlier wrong attempts are forgotten |
| Require PIN | `auth_enabled` | live; switching it on disconnects a phone that connected without the PIN |
| Two phones | `two_phones_enabled` | live; switching it on makes a phone that can take turns reconnect once, switching it off keeps the phone that had the last turn. Needs Require PIN ([two-phones.md](two-phones.md)) |
| Auto keyboard | `keyboard_popup_mode` (`"smart"` / `"disabled"`) | live; `"disabled"` makes no UI Automation call |
| Allow text transfer | `clipboard_enabled` | live; switching it on makes the phone reconnect, because the app learns about it at login |
| Tailscale > Allow remote access | `remote_enabled` | live; switching it off cuts a remote phone (`1001`). Needs Require PIN |
| Tailscale > Approve | `remote_phone`, `remote_address` | live; saves the phone's address together with the PC address shown at that moment. An empty field withdraws the approval |
| Tailscale > Text transfer, Display nicknames | `remote_clipboard_enabled`, `remote_rename_enabled` | live |
| Sleep timer | `timer_enabled` | live; switching it off ends a running timer. Needs Require PIN |
| Approved apps > Allow phone to open apps | `launcher_enabled` | live; the phone hears about it. Needs Require PIN |
| Approved apps > Add app, Edit, up / down, Remove approval | `apps` | live; the open phone gets the new list |
| Permissions > List individual windows | `window_list_enabled` | live; a phone that asked for the list hears about it. Switching it off also switches titles off. Needs Require PIN ([window-list.md](window-list.md)) |
| Permissions > Manage individual windows | `window_actions_enabled` | live. Needs the list; goes off with it ([window-actions.md](window-actions.md)) |
| Permissions > Show short window titles | `window_titles_enabled` | live; the phone forgets its list and asks again. Needs the switch above |
| Tailscale > Approved apps | `remote_launcher_enabled` | live; each app also needs its own **Allow over Tailscale** |
| Display profiles > Save, Edit, Delete | `display_profiles` | live; the phone sees it the next time it opens the page |
| Start with Windows | — (registry) | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` value `PcRemote` = `"<PcRemote.exe>" --minimized` |

No switch restarts the server. `ServerThread.settings_changed()` / `pin_changed()` tell it on its own thread. Auto keyboard respects a configured `manual` ceiling until you change the switch. Turning the switch back on selects `smart`.

Text transfer requires actual PIN authentication. Turning off Require PIN disables transfers while retaining your saved choice. Each action transfers one plain-text value. Use trusted Wi-Fi only because the text is unencrypted.

`autostart.Autostart(run_key, command)` takes a `RunKey` (`get/set/delete`, `approved()`, `clear_approval()`) so tests use a dict fake. The switch shows off when Task Manager disabled the entry; turning it on in PcRemote clears that. When the frozen exe starts and the Run value points elsewhere (exe moved), `repair()` re-points it and leaves a Task Manager choice alone.

## 4. Single Instance

`single_instance.SingleInstance` listens on `127.0.0.1:39876` (loopback only; `SO_EXCLUSIVEADDRUSE` on Windows). A second window-mode launch cannot bind it, sends `PCREMOTE SHOW\n`, gets `PCREMOTE OK\n`, and exits with code 0 while the first instance shows its window. If something else owns the port (no `OK`), the app runs without the guard. Console mode (`--no-gui`) does not take the lock.

### Tailscale page (`gui_remote.py`, M8.3)

**Settings > Tailscale > Open** replaces the window's content with one page; **Back** or Esc returns. It shows this PC's `100.x.y.z` address (no approval without exactly one), the approved phone, one line about the state (`remote_state`) and the extra permissions. When a shared address was refused, the line names it, so the owner can compare it with the Tailscale app. It never fills it in: approving stays a decision. If the PC gets another Tailscale address later, the route is closed until the phone is approved again.

The Phone connection card lists home addresses only, because the Tailscale address does not work before the approval.

### Sleep timer in the window (M8.5)

While a [sleep timer](sleep-timer.md) runs, a card at the top counts down with **Cancel timer**, and the tray menu shows it. New PIN, turning off Require PIN, Quit in the window and Quit in the tray ask first, because each of them ends it.

### Approved apps page (`gui_apps.py`, M8.6)

**Settings > Approved apps > Open** lists up to 12 [approved apps](apps.md) in the order the phone shows them, each with what it may do or what is wrong with it. **Add app** suggests installed browsers, players, Calculator, VS Code and Sound settings, or takes a program with **Browse**. A new app starts with **Allow launch** off. Changing the program, folder, start option or project turns **Allow launch** and **Allow over Tailscale** off again, and the editor says so before saving. **Back** or Esc returns without saving. The button reads **Approve** while Allow launch is on, otherwise **Save**.

### Display profiles page (`gui_profiles.py`, `gui_profile_view.py`, M8.7)

**Settings > Display profiles > Open** shows the displays that are on, with a choice of the primary one, and the [profiles](display-profiles.md). **Save current layout** makes a profile of what is on now and suggests Desktop, then Cinema as its name. **Edit** changes the name and default primary display, replaces the layout with the current one, or deletes the profile. **Try** first shows what would be on and off; **Try layout** there starts the change with the usual question. Saving never changes the displays. The page asks the server, so it is empty while the server is stopped. It reads the displays when it opens and after each change, never on a timer.

### Display changes in the window (M8.2)

While a new display setup waits for an answer, "Keep this display setup?" covers the window, with a small map, the server's countdown and **Revert** / **Keep** (`gui_display.py`). It opens with the focus on Revert, Tab stays inside and Escape means Revert. The phone shows the same question; the first answer counts. The window doesn't come to the front by itself, because the screen it would open on may be the one that is off.

If the PC couldn't go back, couldn't save, or can't tell what is on, a yellow note at the top says so and names Win+P and Windows Settings > System > Display. It goes away by itself once the displays are in order. When the window is in the tray, a notification tells about the first and the last case.

## 5. CLI

| Flag | Purpose |
| :--- | :--- |
| `--gui` / `--no-gui` | Force window mode / console mode (exe default: window; `python -m pcremote` default: console) |
| `--minimized` | Start hidden only when the tray is available (used by Start with Windows) |

## 6. Tests

`tests/test_desktop.py` (no display needed): `ServerThread` start/health/connected client/port-in-use/restart/stop, `SettingsActions`, `update_config_file`, `main()` window vs console routing, single instance hand-off, Run-key fake (+ a real-registry round trip on Windows CI), IP filtering, icon, Keep / Revert from the PC. `tests/test_gui_window.py` builds the real window and is skipped without customtkinter or a display (CI runs it under `xvfb-run`).

`tests/test_tray_ui.py` uses fake menus, notifications, clocks and server callbacks. Widget tests use synthetic addresses and PINs, a fake clipboard and parented dialog stubs. On Windows with Pillow supporting capture by window handle, set `PCREMOTE_CAPTURE_DIR` to an isolated output directory to include the synthetic window captures. Check the resulting client dimensions and all four switches before updating this guide’s image. Narrator, mixed-DPI movement, taskbar behavior, actual tray notifications and packaged startup still need hands-on verification.
