# Acting on one listed window (M9.2)

`window_actions.py` (one command, start to end), `window_list.py` (`Rights`, `WindowRefs`, `actions_for`), `win32_window_scan.py` (`look`), `win32_windows.py` (the native steps), `apps.py` and `launcher.py` (an app that shall only be switched to, and its destination display). The wire is in [CONTEXT.md](../../CONTEXT.md) §6.3 (`window_actions`), §6.4 items 19, 23 and 24 and §6.5 items 10, 14 and 15. The list itself: [window-list.md](window-list.md). The phone's side: [keyboard-and-ui.md](../frontend/keyboard-and-ui.md#window-details-m92).

## Who may act

**Permissions → Manage individual windows** (`window_actions_enabled`), off by default. It needs the list and with it Require PIN. Turning the list off turns it off, too. Everything that holds for the list holds here: a phone with the PIN, on the home network, this user at the PC's own unlocked screen. A command also needs the turn ([two-phones.md](two-phones.md)), and `window_action` is not in `REMOTE_MESSAGES`.

## One command

1. The phone names a window by the `ref` of the last list. A `ref` is good for one action, for 30 s and until the next list. Nothing else is accepted, and there is no second best: never the window in front instead.
2. `WINDOW_CHANGES` (`launcher.py`) lets one thing at a time change windows: an app launch, a `window_move` or a window action. It is held until Windows is done, not only until the phone has its answer. Meanwhile a second command, a display change and entering fullscreen are `busy`. A window action during a display trial is `busy`, too.
3. Before **each** native step: the session, its rights and what is in the way; the PC is unlocked; the window still has the same handle, process, thread, start time and class (`look`); then the session and rights once more, because looking takes time.
4. The step. Moving doesn't ask for focus and leaves the window in front where it is. It keeps the place within the work area; a maximized window is maximized again.
5. The result is what is read back. A move whose window isn't maximized again, or isn't on that display, is not `ok`. After 4 s the phone hears `unverified`, and the PC doesn't try again.

The same `request_id` with the same content gets the same answer for the whole connection and is carried out once. After a lost answer the phone looks at the window again (`window_list_get` with `ref`) and never repeats the action.

**What is offered** (`actions_for`): `focus` and `move` for a normal or maximized window, only `focus` for a minimized or fullscreen one, nothing if its display isn't certain. Moving minimized and fullscreen windows is M9.3.

## Apps

* `app_launch` with `start: false` only switches. If the app was closed in between, the result is `closed` and nothing starts ([W6](../../research/OPEN_QUESTIONS.md#r9-issues)). Without the field everything is as before.
* With `display_id` the PC moves exactly the window that it brought forward, in the same locked step, and says so in `placed`. The phone no longer compares icons or names ([W1](../../research/OPEN_QUESTIONS.md#r9-issues)). Only with the switch above on.

## For M9.3

* Extend `WINDOW_ACTIONS` (`protocol.py`), `actions_for` and `WindowActions._steps`, and on the phone `WindowPick.act` and `WindowDetails.kt`. Keep the lock, the check before each step and the read-back.
* `_window_monitor_info` still looks up a minimized window's display with workspace coordinates (the rest of W4). Media Jump uses it, too.
* The switch's text in `gui_permissions.py` names only what it allows now. Add size and close there.

No title, name or path is logged. Tests: `test_window_actions.py`, `test_window_findings.py`, `test_launcher.py`, and a real test window in `test_window_desk.py` on Windows CI. No real program was moved by hand yet ([steps](../../research/OPEN_QUESTIONS.md#r9-w-b)).
