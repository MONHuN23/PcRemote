# Backend Sleep Timer (`docs/backend/sleep-timer.md`)

> **Modules:** `sleep_timer.py`, `sleep_clock.py`, `timer_text.py`, `gui_timer.py` | **Milestone:** `M8.5` | **Wire:** `CONTEXT.md` §6.4 items 17 and 18, §6.5 items 7 and 9

The PC sleeps, shuts down or hibernates after 1 second to 24 hours. There is one timer, and it belongs to the PC: it goes on when the phone disconnects, closes or is replaced. Off by default.

| Part | Module | Role |
| :--- | :--- | :--- |
| `SleepTimer` (`set`, `cancel`, `revoke`, `info`, `last`, `actions`) | `sleep_timer.py` | The countdown, its record and the one action at its end |
| `Clock` / `SystemClock` | `sleep_clock.py` | Time including sleep (`GetTickCount64`), time awake (`QueryUnbiasedInterruptTime`), time of day for display only |
| `PowerControl.run_timed()`, `timed_actions` | `power.py` | The same provider and the same one-at-a-time rule as the Power menu ([power.md](power.md)) |
| `TimerStatus`, `ended()` | `timer_text.py` | What the window, the tray and the notification say |
| `TimerCard`, `TimerSwitch` | `gui_timer.py` | The running timer and the owner's switch in the window |

## Who may use it

`timer_enabled` (**Settings > Sleep timer** in the window, default off), the PIN turned on, and a phone that logged in with it. The server checks this for every message and again right before the action. A new PIN, turning off the PIN or the switch ends a running timer (`revoked`). The PC's own window needs no permission to cancel.

Home network only: `timer_*` messages are not in `REMOTE_MESSAGES`, so the [remote route](networking.md#remote-route-m83) refuses them and `auth_ok` has no `timer` there.

## It acts once or not at all

1. The timer is written to `config.json` (`sleep_timer`) before the phone hears `ok`. If that fails, nothing starts.
2. At the end it is first written down as `executing`. Then permission, time and conflicts are checked once more, and only then Windows is asked.
3. Nothing is made up for later. More than 5 s late, or the PC slept across the end: `missed`. PcRemote was closed: `interrupted`. PcRemote ended in the middle: `unverified` at the next start.
4. A Keep / Revert question about the displays (`display_trial`) or a running power command (`busy`) stops it, too.

Changing the clock or the time zone has no effect. While a timer runs, sleep, restart and shut down from the Power menu are refused with `timer_active`. Lock works.

## What it can honestly report

* **Sleep, hibernate:** `done` only if the two clocks show that the PC slept within 10 s. Otherwise `unverified`.
* **Shut down:** `accepted` means that Windows started. If PcRemote still runs after 60 s, it becomes `blocked`. Nothing is forced to close.
* **Hibernate** is offered only when `IsPwrHibernateAllowed` says so, and never replaced by something else. PcRemote doesn't turn hibernation on.

## On the PC

A card at the top of the window counts down and has **Cancel timer**. The tray menu shows the time and can cancel. In the last minute the card turns amber and the tray sends a notification, which Windows may hide in Focus or fullscreen. **Quit**, **New PIN** and turning off **Require PIN** ask first while a timer runs. The last outcome stays visible beside the switch.

Tests: `test_sleep_timer.py` with a fake clock and `MockPower`, `test_power.py` with fake DLLs. None of them may touch a real PC's power.
