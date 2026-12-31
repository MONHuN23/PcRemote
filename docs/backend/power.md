# Backend Power (`docs/backend/power.md`)

> **Modules:** `power.py`, `win32_power.py` | **Milestone:** `M7.12`, `M8.5` | **Wire:** `CONTEXT.md` §6.3, §6.4 item 17, §6.5 items 7 and 8

The phone's Power menu: lock, sleep, restart and shut down. `PowerControl` runs one command at a time in a background task and watches whether the PC is locked. Windows calls run in a worker thread, so input never waits for them.

| Part | Module | Role |
| :--- | :--- | :--- |
| `PowerProvider` (Protocol: `actions()`, `is_locked()`, `lock()`, `suspend()`, `can_hibernate()`, `hibernate()`, `end(restart)`) | `power.py` | What the PC can do |
| `Win32Power` / `MockPower` | `win32_power.py` / `power.py` | Windows / `--dry-run` (only logs; a lock ends by itself after 10 s) |
| `PowerControl` (`actions`, `run(action, send)`, `watch(alive, send)`) | `power.py` | Answers the phone |
| `PowerControl` (`timed_actions`, `run_timed(action)`, `busy`) | `power.py` | The end of the [sleep timer](sleep-timer.md) |

## Windows calls

* **Lock:** `LockWorkStation` only says that it accepted the request. The answer waits until the PC is really locked, for up to 3 s.
* **Sleep:** `SetSuspendState`. The answer goes out 0.5 s before the call, because the network goes down with the PC. Offered only when `IsPwrSuspendAllowed` says so. That covers S1 to S3, not Modern Standby.
* **Restart and shut down:** `InitiateShutdownW` without a force flag, after enabling `SeShutdownPrivilege`. An app with unsaved work can therefore stop it, and success only means that Windows started. Shut down keeps Fast Startup (`SHUTDOWN_HYBRID`). Another signed-in user gives `other_users`. A shutdown that is already running counts as `ok`.
* **Hibernate** (sleep timer only): `SetSuspendState` with its hibernate argument, offered when `IsPwrHibernateAllowed` says so.
* **Privilege:** `AdjustTokenPrivileges` also succeeds when it granted nothing (`ERROR_NOT_ALL_ASSIGNED`). That counts as `failed`.
* An action that nobody knows is `unavailable`. It never falls through to a shutdown.
* **Locked or not:** `WTSQuerySessionInformationW(WTSSessionInfoEx)`, once a second per connected phone. `lock_state` is sent only on a change, or at the start when the PC is already locked.

## Limits

* While a sleep timer runs, sleep, restart and shut down answer `timer_active`. Lock works.
* The phone can't unlock, wake or start the PC. After a restart PcRemote is back once someone signed in to Windows, if it starts with Windows.
* A logged-in session is enough, as for every other command. With the PIN off, any device on the home network can use it.
* Home network only. Over the [remote route](networking.md#remote-route-m83) the phone gets no `power` list and no `lock_state`, and a `power` message is refused.

Tests use fake DLLs and `MockPower`. Nothing in them may lock, suspend or shut down a real PC or a CI machine.
