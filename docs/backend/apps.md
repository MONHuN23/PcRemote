# Backend Approved Apps (`docs/backend/apps.md`)

> **Modules:** `apps.py`, `launcher.py`, `win32_launcher.py`, `win32_files.py`, `app_service.py`, `gui_apps.py`, `gui_page.py` | **Milestone:** `M8.6` | **Wire:** `CONTEXT.md` §6.3, §6.4 item 19, §6.5 item 10

The phone opens programs that the owner approved on the PC, or brings their window forward. Off by default. The phone picks an entry by its ID and can't add a path, a parameter, a folder or an environment.

| Part | Module | Role |
| :--- | :--- | :--- |
| `AppEntry`, `approve()`, `problem()`, `read_apps()` | `apps.py` | The list, what may be on it, and whether an entry still is what was approved. No I/O |
| `Win32Files` / `AnyFiles`, `suggested_apps()` | `win32_files.py` | Questions about files: real path, drive, version information. Installed apps to suggest |
| `AppLauncher`, `AppDesk`, `MockDesk` | `launcher.py` | One launch at a time, its steps and its time limit |
| `Win32Desk` | `win32_launcher.py` | Windows, focus and the start itself |
| `AppService` | `app_service.py` | Who may see and open what; the same request is never carried out twice |
| `AppsPage`, `AppEditor` | `gui_apps.py` | The owner's page ([desktop.md](desktop.md)). `SubPage` in `gui_page.py` is shared with the Tailscale page |

`apps_state` also carries the program's own icon as a key and the display of its window ([windows-and-icons.md](windows-and-icons.md)).

## What can be approved

Up to 12 entries can be local fixed-drive executables, supported Store apps or **Sound settings**. Executables may have a working directory and fixed start options such as New window for Chromium, Fullscreen for VLC and Open project folder for VS Code.

The PC's **Installed apps** picker reads AppsFolder and App Paths on demand. Search filters the local results. Only the six visible entries request thumbnails, with up to 64 cached. Saving rechecks the selection and rejects duplicate or redirected targets before writing the batch. Enable launch separately in Edit.

Refused: network paths, links that lead elsewhere, scripts, shortcuts, command interpreters, terminals, script hosts and `explorer.exe` (`INTERPRETERS`).

**Allow launch** and **Allow over Tailscale** start off, **Allow as a favorite** starts on. A change of the program, folder, start option or project takes both permissions away and gives the entry a new ID. Old IDs are never used again. A new name or permission keeps the ID.

`identity` is what the owner approved: company, product and original file name from the version information, so that an app may update itself. It is **not a signature check**: whoever can replace files in the program's folder can also copy these names. A program without them is bound to its size and date, so each update needs a new approval. A program whose folder name changes with every update (Discord, for example) becomes `missing` and has to be chosen again.

## Who may open one

All of these, checked for every message and again right before Windows is asked:

1. `launcher_enabled` (**Allow phone to open apps**), the PIN turned on, a session that logged in with it.
2. The entry's own **Allow launch**.
3. Over the [remote route](networking.md#remote-route-m83) also `remote_launcher_enabled` and the entry's own **Allow over Tailscale**. Other entries are not listed there.
4. The PC is unlocked and this user sits at it. A remote desktop session or another user's screen gives `locked`.

## One launch

Window discovery can outlast the phone's permission or the unlocked desktop. The launcher checks both again after finding a single window, including after starting a program. If Windows already accepted the start, loss of permission at this point leaves the result at `started` and skips focus and placement.

1. Look for windows of that program by its full path. Exactly one: restore it and bring it forward. More than one, or unclear: `multiple`, and nothing happens. A background process without a window doesn't count.
   With `start: false` the launcher stops here: no window is `closed`. With a `display_id` it then moves exactly this window (M9.2, [window-actions.md](window-actions.md#apps)).
2. No window: check the file, its identity and the folder again, then start it once with `shell=False`, a fixed program name and separate arguments. PcRemote's own DLL folder and variables are not passed on.
3. Wait up to 6 s for its window. None yet is `started`, and the same entry isn't started again for 15 s.

VS Code with a project and Sound settings are always handed to the program itself, which has a single instance and picks the right window. VS Code's own trust question stays.

**Store apps** use only the exact package family and application IDs in [`PACKAGED`](../../backend/src/pcremote/apps.py). Windows activates that ID without arguments. The picker skips direct executables under `WindowsApps`. A saved ID can outlive an uninstall, so activation can still fail.

There is no elevation. A program that asks for administrator rights is `admin`. If PcRemote itself runs as administrator, it only brings windows forward, because a started program would inherit the rights.

Everything runs on a worker thread, so the pointer never waits. After 10 s the answer is `unverified`; a late step then does nothing more. A display change or a fullscreen switch under way gives `busy`.

Replies and logs name the entry's ID and the result, never a path, a parameter or a window title.

Config keys: `launcher_enabled`, `remote_launcher_enabled` (both `false`), `apps`. Tests: `test_apps.py` and `test_launcher.py` with `MockDesk` and fake DLLs. No test starts an app. `--dry-run` only notes it.
