# Backend Front Window, App Icons and Cursor (`docs/backend/windows-and-icons.md`)

> **See also:** [the list of open windows](window-list.md) (M9.1)
>
> **Modules:** `window_desk.py`, `win32_windows.py`, `app_icons.py`, `win32_icons.py`, `cursor_watch.py` | **Milestone:** `M8.9` | **Wire:** `CONTEXT.md` §6.3, §6.4 item 21, §6.5 item 12

What the phone needs to look like the approved prototype: the apps' own icons, the window that is in front, moving it to a named display, and where the cursor is.

| Part | Module | Role |
| :--- | :--- | :--- |
| `WindowService` | `window_desk.py` | The phone's requests: `windows_get`, `window_move`, `icon_get` |
| `WindowDesk`, `MockWindows`, `Win32Windows` | `window_desk.py`, `win32_windows.py` | What is in front, what is topmost on a display, and moving it |
| `IconStore`, `icon_reader()`, `sample_icon()` | `app_icons.py`, `win32_icons.py` | A program file's icon as a 96 px PNG, by an opaque key |
| `CursorWatch` | `cursor_watch.py` | The cursor's place, up to 30 times a second while the phone shows it |

## What the phone learns

* **Program name and icon.** The owner's own name for an approved app wins. Never the window's title, because it can identify a page or document. The caption of a Store app's frame isn't its name either: that comes from the app's registration, or it is “Windows app” (M9.1, [window-list.md](window-list.md)).
* **No path.** The key of an icon is a salted hash of the file's path, size and date; it changes with every start of PcRemote. `icon_get` with a key that this phone wasn't told on this connection answers `png: null`.
* The home network only for windows and cursor: they are not in `REMOTE_MESSAGES`. `icon_get` is, because approved apps can be allowed over Tailscale.

## Icons

`PrivateExtractIconsW` reads the icon out of the file without running it. A file is read when a phone asks for its picture, and again after its size or date changed. The newest 64 pictures are kept; one that was dropped is read again (M9.1). Reading gets 1.5 s: what isn't ready is `null` this time and there the next time. Icons over 48 KB are left out. YouTube and other sites opened by a browser have the browser's icon, because that is the program that was approved.

## Moving a window

1. The window in front, or with `from_display_id` the topmost one on that display (**Recover window from TV**). Desktop, taskbar, Start, hidden and tool windows don't count; a dialog stands for its program's window.
2. The foreground and recovery commands use the same target/source DPI ratio as a listed window. The move preserves logical size and relative position within the destination work area, including the restore rectangle of a maximized window. A missing or ambiguous source cannot supply a reliable scale. The Windows provider declines fullscreen moves.
3. All calls are asynchronous for the other program, and a window that doesn't respond is left alone. `ok` only after Windows says within 1.2 s that the window is on that display. Otherwise `failed`: for example a program that runs as administrator.
4. `busy` while a display change is on trial. The session is checked before moving and before bringing the recovered window forward. A move already dispatched can finish after disconnect. Recovery's `ok` confirms location only. See [W1, W2 and W4](../../research/OPEN_QUESTIONS.md#r9-issues).

`Show desktop` needs nothing new: it is the `key` message Win+D.

## Cursor

Polled only between `cursor_watch` on and off, and stopped with the session. Only changes are sent, and a slow connection skips to the newest place. Nothing is logged for a move.

Tests: `test_window_desk.py` with fake windows, a fake `user32` and real sockets. `--dry-run` has five made-up windows and painted icons. No test moves a real window or the real cursor.
