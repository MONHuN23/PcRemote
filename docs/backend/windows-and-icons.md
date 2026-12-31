# Backend Front Window, App Icons and Cursor (`docs/backend/windows-and-icons.md`)

> **Modules:** `window_desk.py`, `win32_windows.py`, `app_icons.py`, `win32_icons.py`, `cursor_watch.py` | **Milestone:** `M8.9` | **Wire:** `CONTEXT.md` §6.3, §6.4 item 21, §6.5 item 12

What the phone needs to look like the approved prototype: the apps' own icons, the window that is in front, moving it to a named display, and where the cursor is.

| Part | Module | Role |
| :--- | :--- | :--- |
| `WindowService` | `window_desk.py` | The phone's requests: `windows_get`, `window_move`, `icon_get` |
| `WindowDesk`, `MockWindows`, `Win32Windows` | `window_desk.py`, `win32_windows.py` | What is in front, what is topmost on a display, and moving it |
| `IconStore`, `icon_reader()`, `sample_icon()` | `app_icons.py`, `win32_icons.py` | A program file's icon as a 96 px PNG, by an opaque key |
| `CursorWatch` | `cursor_watch.py` | The cursor's place, up to 30 times a second while the phone shows it |

## What the phone learns

* **Program name and icon.** The owner's own name for an approved app wins. §6 excludes window titles because they can identify a page or document. For `ApplicationFrameHost.exe` the current implementation assumes the first 64 characters of the frame caption are an app name. [W3](../../research/OPEN_QUESTIONS.md#r9-issues) records the unverified assumption and a synthetic counterexample.
* **No path.** The key of an icon is a hash of its PNG. `icon_get` with an unknown key answers `png: null`.
* The home network only for windows and cursor: they are not in `REMOTE_MESSAGES`. `icon_get` is, because approved apps can be allowed over Tailscale.

## Icons

`PrivateExtractIconsW` reads the icon out of the file without running it. A file is read once, and again after its size or date changed. Reading gets 1.5 s: what isn't ready is missing this time and there the next time. Icons over 48 KB are left out. YouTube and other sites opened by a browser have the browser's icon, because that is the program that was approved.

## Moving a window

1. The window in front, or with `from_display_id` the topmost one on that display (**Recover window from TV**). Desktop, taskbar, Start, hidden and tool windows don't count; a dialog stands for its program's window.
2. It keeps its size and its relative place, inside the other display's work area. A maximized window is maximized there, a fullscreen one fills the display.
3. All calls are asynchronous for the other program, and a window that doesn't respond is left alone. `ok` only after Windows says within 1.2 s that the window is on that display. Otherwise `failed`: for example a program that runs as administrator.
4. `busy` while a display change is on trial. The session is checked before moving. A move already dispatched can finish after disconnect. Recovery currently attempts to bring the window forward without a second check. Its `ok` confirms location only. See [W1, W2 and W4](../../research/OPEN_QUESTIONS.md#r9-issues).

`Show desktop` needs nothing new: it is the `key` message Win+D.

## Cursor

Polled only between `cursor_watch` on and off, and stopped with the session. Only changes are sent, and a slow connection skips to the newest place. Nothing is logged for a move.

Tests: `test_window_desk.py` with fake windows, a fake `user32` and real sockets. `--dry-run` has two made-up windows and painted icons. No test moves a real window or the real cursor.
