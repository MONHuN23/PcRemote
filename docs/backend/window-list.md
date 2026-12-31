# The list of open windows (M9.1)

`window_list.py` (who may see it, and one answer), `win32_window_scan.py` (one pass over Windows' windows), `app_match.py` (which approved app a window belongs to), `gui_permissions.py` (the two switches), with `window_desk.py` and `server.py` around them. The wire is in [CONTEXT.md](../../CONTEXT.md) §6.3 (`window_list`), §6.4 item 23 and §6.5 item 14. The phone's side: [keyboard-and-ui.md](../frontend/keyboard-and-ui.md#window-list-m91).

It is **only for looking**. One format serves every view: all windows, those of one display (`display_id`) or those of one approved app (`app_id`). Acting on a listed window is M9.2.

## Who may see it

* **List individual windows** (`window_list_enabled`) and **Show short window titles** (`window_titles_enabled`) in the PC window under **Permissions**, both off by default. Turning the list off turns titles off, too, so that turning it on again never brings them back by surprise.
* Only a phone that logged in with the PIN on the home network, and only while this user is at the PC's own unlocked screen. `WindowList.rights()` is asked for every answer and once more after Windows was asked: a switch turned off in between wins.
* `window_list_get` is not in `REMOTE_MESSAGES`. It is in `_PASSIVE` ([two-phones.md](two-phones.md)): both phones may look at any time.
* It says nothing about acting. `auth_ok.window_list` must never be read as "may move windows".
* The list is not limited to approved apps, and being on it gives no right to start anything.

## One answer

1. The displays, then one pass over all top-level windows on a worker thread (`WindowDesk.scan`). One pass at a time for the whole PC, and one unsent list per phone; anything more is `busy`. A pass ends after 1.2 s with what it has (`partial`), and the phone hears `failed` after 1.5 s even if Windows itself hangs. No second thread is started while one is stuck.
2. The filter, **before** the list is cut to 64 windows and 48 KiB (UTF-8). The window in front is never cut off.
3. Names, numbers, displays and matching apps. Then the rights again, and only then the references.

The window keeps its place and its number for as long as it is open (`Numbers`), so that rows don't change under a finger.

**What is listed:** what Alt+Tab would show, minimized windows included. Not dialogs (they belong to their window), tool windows, the desktop and taskbars, hidden windows and those on another virtual desktop, the stand-in that Windows draws over a hung program (class `Ghost`), and PcRemote's own. No program is asked for an answer, so a hung one can't hold it up.

**Names.** The owner's own name if exactly one approved app without a project folder has this program file; otherwise the file's description. A Store app is a window of `ApplicationFrameHost.exe`. Its caption can be a document's name, so the name comes from the app's registration (`store_app_name`), or it is “Windows app”. The same now holds for `windows_state` ([W3](../../research/OPEN_QUESTIONS.md#r9-issues)). No path, handle or process number leaves the PC, and no title, name or path is logged. Titles are cleaned by `clean()`: one line, no control or text direction characters, 96 characters.

**Displays.** By the monitor's exact rectangle, and only if exactly one display has it. Mirrored screens have the same one, so such a window has no `display_id`. For a minimized window it is the display it would come back to.

**Apps.** `app_match.belongs()` goes by the full path, never by name, icon or caption, and is the same rule that opening an app uses. Only a VS Code project is also told by its caption, and a Store app by its registration. When Windows doesn't say, the answer to `app_id` is `partial`.

## For M9.2

* `phone.refs.find(ref)` gives the `WindowId` (handle, process, thread, process start, window class) or `None`: never told, replaced by a later answer, older than 30 s, locked, or a switch changed. There is no second best: never act on the window in front instead.
* Compare the whole `WindowId` again before every step. Windows gives a handle to another window as soon as the first one is gone.
* The right to act needs its own switch, its own field in `auth_ok` and its own check. The mockup's third switch, **Manage individual windows**, goes between the two in `gui_permissions.py`.
* W1, W2, W4 and W6 stand in `test_window_findings.py` as strict `xfail`s and in `WindowListTest.kt` as known issues. Both fail as soon as one is repaired, so that they are turned into plain tests.

## Icons

`IconStore` ([windows-and-icons.md](windows-and-icons.md#icons)) names an icon by a salted hash of the file's path, size and date, without reading it. So the list never waits for a picture. The picture is read when the phone asks for it, and again if it was dropped since ([W5](../../research/OPEN_QUESTIONS.md#r9-issues)). A phone gets only pictures whose key it was told on this connection. The phone asks for two at a time.

## Measured

`pytest -s tests/test_window_list_load.py` moves the mock cursor 120 times a second for 2 s with a held button, while a second task asks for lists and icons without a pause. 80 windows with titles, icons that take 100 ms each. In a Linux container, 31 December 2026; the delay is from the moment a move was due to the call of the input backend:

| Scene | p50 | p95 | Longest gap | Lists |
|---|---|---|---|---|
| Only the pointer | 0.96 ms | 2.38 ms | 10.4 ms | |
| Lists and icons all the time | 1.00 ms | 4.10 ms | 14.4 ms | 136, half of them within 5.6 ms, 13 448 bytes each, 64 of 80 windows |
| One pass stuck in Windows | 1.00 ms | 2.34 ms | 32.3 ms | only `failed` and `busy`, one pass |

No move and no button release was lost or late, and each list took exactly one pass. The real cost of a pass on the PC is not measured yet ([steps](../../research/OPEN_QUESTIONS.md#r9-w-a)). Real use asks once when the page opens, not all the time.

Tests: `test_window_list.py`, `test_window_findings.py`, `test_window_list_load.py`, and the real test window in `test_window_desk.py` on Windows CI. `--dry-run` has five made-up windows, one of them minimized.
