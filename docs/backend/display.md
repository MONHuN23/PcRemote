# Displays: List, Cursor Jump, Cursor Lock & Nicknames (M5.2, M5.4)

> **Modules:** `display_backend.py`, `win32_display.py`, `input_backend.py` / `win32_input.py`, `server.py`, `config.py`, `__main__.py`. Displays that are off and saved layouts (M8.7): [display-profiles.md](display-profiles.md).
> **Wire:** [CONTEXT.md](../../CONTEXT.md) §6.4 items 11–14 and §6.5 item 6.

## What it does

On a PC with several screens (Boss: two desk monitors + the TV) the phone can:

* **list** the active displays with the monitor's own name (EDID friendly name, e.g. `"TCL TV"`), resolution, refresh rate, Windows scale, primary flag and which one holds the cursor;
* **jump** the cursor to the centre of a display;
* **lock** the cursor to a display: phone moves can't leave it (the PC's own mouse stays free). The lock ends with the session (disconnect, takeover `4002`, server stop) because `release_all()` clears it.

## `DisplayProvider` seam (`display_backend.py`)

```python
class DisplayProvider(Protocol):
    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]: ...
    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]: ...
```

* `Win32DisplayProvider` (Windows) and `MockDisplayController` (`--dry-run` and tests: `DELL U2719D` at `-2560`, `LG 27GL850` primary at `0` (125 %), `TCL TV` 3840x2160 at `+2560` (200 %)).
* Pure helpers: `display_rect`, `display_center`, `display_at(displays, point)`, `clamp_point`, `find_display`, `sort_displays` (left to right, then top to bottom: the order the phone shows).
* `DisplayInfo` lives in `protocol.py` (`id, name, x, y, width, height, scale, refresh_hz, primary, cursor`); coordinates are **physical pixels** on the virtual desktop (Per-Monitor DPI Awareness V2 is set once at startup, same as the input layer).

## Hardware brightness

For an [embedded display connector](https://learn.microsoft.com/en-us/windows/win32/api/wingdi/ne-wingdi-displayconfig_video_output_technology) with no DXVA2 level, a full refresh can use local Windows PowerShell CIM on the display worker. It needs one active [brightness instance with supported levels](https://learn.microsoft.com/en-us/windows/win32/wmicoreprov/wmimonitorbrightness) and one [methods instance](https://learn.microsoft.com/en-us/windows/win32/wmicoreprov/wmimonitorbrightnessmethods) matching the complete CCD panel identity. A missing match, clone, timeout or failed check leaves brightness unavailable. No provider is selected by monitor order or model.

Each WMI write rechecks the panel, rounds to a supported level, checks [WmiSetBrightness](https://learn.microsoft.com/en-us/windows/win32/wmicoreprov/wmisetbrightness-method-in-class-wmimonitorbrightnessmethods) and reads the result back. Failure drops the slider until a successful refresh. The fixed command has a two-second timeout. There is no test write, polling loop or power plan change. Preview and stable use the same provider logic.

`win32_brightness.py` opens one physical monitor per unambiguous desktop using DXVA2, normalizes its native min/max range and releases the handle in a finally block. Clones, unsupported panels and failed probes have no slider. Listing refreshes levels. Focus and rename reuse cached levels: `list_displays(refresh_brightness=False)` never waits for a monitor. The native range is read once and reused for slider steps. A monitor whose read fails after 0.5 s or more is skipped for 60 s. Writes re-enumerate the requested ID and operate only on that panel. The server runs blocking calls on workers and keeps the latest pending value per display.

## Windows (`win32_display.py`, pure `ctypes`)

1. CCD: `GetDisplayConfigBufferSizes` + `QueryDisplayConfig(QDC_ONLY_ACTIVE_PATHS)` (retried on `ERROR_INSUFFICIENT_BUFFER` when the topology changes between the calls), then per path `DisplayConfigGetDeviceInfo` with `GET_TARGET_NAME` (friendly name) and `GET_SOURCE_NAME` (GDI name `\\.\DISPLAY3`). Refresh rate = target `refreshRate` numerator / denominator.
2. `EnumDisplayMonitors` + `GetMonitorInfoW` (`MONITORINFOEXW`: `rcMonitor`, primary flag, `szDevice`) + `GetDpiForMonitor(MDT_EFFECTIVE_DPI)` / 96.
3. `build_displays()` joins the two by GDI name. **Id** = `"<adapter LUID hex>-<target id hex>"` (CCD's stable path id; `\\.\DISPLAYn` numbers can change when a display is plugged in). The LUID is stable while Windows runs but can change after a reboot, so the phone never stores ids. Without a friendly name (many laptop panels) the name is `"Display n"`; duplicate names get `" 2"`, `" 3"`. If CCD fails (some remote sessions), monitors are still listed with the GDI name as id.

Strings are `c_uint16` arrays (not `c_wchar`, which is 4 bytes on Linux), so `EXPECTED_SIZES` (x64 SDK sizes: `PATH_INFO` 72, `MODE_INFO` 64, `TARGET_DEVICE_NAME` 420, `SOURCE_DEVICE_NAME` 84, `MONITORINFOEXW` 104, ...) is asserted in `test_display.py` on every platform. `test_win32_display_live.py` lists the real displays on the Windows CI runner.

## Jump & lock in the input layer

* `warp_cursor(x, y)`: one absolute `SendInput` move (`MOUSEEVENTF_MOVE | ABSOLUTE | VIRTUALDESK`, pixel-centre normalized), the same path `absolute_delta` moves use, so mixed-DPI layouts land on the exact pixel.
* `set_cursor_lock(rect | None)`: stores the display rect (`left, top, right, bottom`, right/bottom exclusive). While set, `move_cursor_pixels` clamps `cursor + delta` into the rect and sends an absolute move (also in `relative_raw` mode, so the edge is exact); a move that would not change the position sends nothing. A cursor the desk mouse pushed off the display comes back on the next phone move. **Not** `ClipCursor`: that would also trap the desk mouse and leaks across Alt+Tab/UAC.
* Cost: unlocked moves pay one `is None` check; the rect is cached, no per-move display query.
* `release_all()` clears the lock (mock records `("lock", None)`).

## Server (`server.py`)

* `get_displays` / `focus_display` are handled off the input path: the list is read on the server's own display threads (3 s timeout), requests are serialized with an `asyncio.Lock` (so Lock then Unlock apply in order), and the reply is dropped / nothing is applied if the session was replaced meanwhile.
* `focus_display` with a null ID explicitly unlocks. Otherwise the server resolves the ID and obtains acceptance of any required jump before changing the lock. A missing target (`not_found`) or refused move (`failed`) preserves a still-valid lock. An accepted jump resets ballistics. Media jumps use this same path.
* If reading or setting brightness fails or is too slow, the list is read again without it, so one slow monitor doesn't hide Jump and Lock (`set_brightness` then answers `"failed"`). At most one brightness call runs at a time.
* Every reply re-reads the list. While a display is locked the list is also checked every 2 s: a display that is gone (TV switched off) is unlocked, one with a new size or position keeps its lock with the new rectangle, and the phone gets a `displays` message with `result: null` it did not ask for.
* Media sessions and browser tabs share a 30 s display name cache. A missing location can trigger an earlier refresh. Overlapping requests share one metadata read without brightness and one 3 s deadline. A cancelled waiter leaves that read alone. If the driver stalls, later requests can use known labels or omit missing ones without queuing another read. A late result cannot overwrite a rename or a newer display list.
* No provider (not Windows and not `--dry-run`) -> `available: false` (`result: "unavailable"` for commands); a provider error -> `available: false`, `result: "failed"`, with `locked` still telling the truth.

## Android

`DisplaySheet` (bottom card, exclusive with the keyboard and media cards): a small map of the desktop layout (tap a screen = Jump), one row per display with **Jump** and a **Lock** toggle. The app sends `get_displays` once per connection (the top-bar Displays chip appears only with 2+ displays and shows the locked display's name) and again when the card opens. Settings > Displays > **Choose** opens it too. Jumping to another display releases a lock; jumping to the locked one keeps it. Older PCs answer `UNKNOWN_TYPE`: the feature hides itself without an error banner. See [frontend/keyboard-and-ui.md](../frontend/keyboard-and-ui.md).

## Display nicknames (M5.4)

* The PC saves up to 64 nicknames in the existing `config.json` under `display_names`. The same names are available to every phone that connects.
* Windows uses `DISPLAYCONFIG_TARGET_DEVICE_NAME.monitorDevicePath` as the key. An empty path falls back to the EDID manufacturer and product IDs plus `connectorInstance` when CCD supplies valid EDID IDs. Displays without a usable CCD key have renaming disabled. Moving a display to a different port can give it a new key.
* The stable key stays on the PC. The phone sends `rename_display {id, name}` with the current display ID. The reply carries `nickname`, `can_rename`, and the operation result. The original EDID `name` stays in the reply for older phones.
* In the Displays card, tap the pencil or long-press a display on the map. **Use monitor name** clears a nickname. The locked-display chip and lock status use the current display label.

## Display switching with auto-revert (M5.3)

* **Wire:** `set_display_config {action, id}`, `confirm_display_change {keep}`, `display_change_pending {seconds, remaining_ms}`, `displays.change_detail` ([CONTEXT.md](../../CONTEXT.md) §6.4 item 16, §6.5 item 6).
* `display_backend.py`: `check_change` (pure rules: `not_found`, `last_display`, `no_change`), `layout_after` (pure desk model used by `MockDisplayController`, which also implements `snapshot_config / apply_change / restore_config / commit_config`), `DisplayChangeError(result)`, and `Layout` / `layout_of` (which displays are on, where and how large). A provider without those four methods doesn't offer switching (`unavailable`).
* `enable` and `profile` (M8.7) go through the same guard, with an `Arrangement` instead of an action. See [display-profiles.md](display-profiles.md).
* `win32_display_switch.py` uses `plan_config` for `only`, `disable` and `set_primary`. It compacts the modes and shifts every source to put the primary at (0,0). Validation precedes the temporary apply. Only `commit_config(snapshot)` after Keep uses `SDC_SAVE_TO_DATABASE`, and it saves the layout that was just checked, not whatever is on by then.
* `extend_all` directly requests `SDC_APPLY | SDC_TOPOLOGY_EXTEND`. Windows requests the [last extended configuration](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig). If Windows changes nothing the answer is `no_change`, even when a connected target is absent. Clients must not call that "all on".
* `display_switch.py` (`DisplayChangeGuard`) owns the one change under way. `start` tries it, `confirm(keep, owner)` answers it, `abort` undoes it when the phone is gone (disconnect, `4002`, new PIN, stop). It counts 15 s from the moment the change is on screen. The phone that asked can answer, and so can the PC's own window (`owner=None`). Another phone can't.
* **One Windows call at a time.** Every snapshot, apply, save and restore runs on one worker thread for the whole process. A call that outlasts its limit (20 s to apply, 10 s to save or undo) is reported as `failed` + `unverified` and still waited for. Until it returns every new change answers `busy`. A layout that arrives after its limit is undone, never offered.
* `display_trial.py` (`Trial`) is the part on that thread. `change`, `keep` and `go_back` each end with a look at the displays (up to 1.5 s for Windows to settle), and only that look decides the result:

| After | The displays show | `result` + `change_detail` |
|---|---|---|
| apply | the requested change | `pending` |
| apply | anything else, then the old layout again | `failed` |
| Keep, saved | the kept layout | `confirmed` |
| Keep, Windows refused to save | the kept layout | `confirmed` + `temporary` |
| Keep after the deadline | the old layout again | `reverted` + `expired` |
| Keep after a hot-plug or Win+P | the old layout again | `reverted` + `screens_changed` |
| any undo | the old layout | `reverted` |
| any undo | something else | `failed` + `not_restored` |
| anything | nothing readable, or the call still runs | `failed` + `unverified` |

* `temporary`, `not_restored` and `unverified` stay as a note (`DisplayChangeGuard.detail`). Every `displays` reply carries it until `recheck` finds that the displays changed or are in order again. The PC window rechecks every 5 s while it shows the note.
* `server.py`: replies are the normal `displays` listing with a `result`, read after the change. `display_change_pending` goes out before that listing, because listing can take seconds. Applying a change drops the cursor lock.
* **PC window** (`gui_display.py`): the same Keep / Revert question with the server's countdown, and the note with the way out. See [desktop.md](desktop.md).
* **Recovery.** “Disconnect from desktop” (`disable`) removes a path from the desktop. Hardware brightness is separate. There is no physical wake command, arrangement editor or resolution/refresh picker. A single display that is off, or a whole saved set, comes back with [`enable` and `profile`](display-profiles.md) (M8.7). With an older phone app and one active screen use the header's Displays button (or Settings → Displays) → Extend all. If the target stays absent, check panel power, input and Windows Display settings locally.
* A taking-over phone gets `auth_ok` while undo runs, then a refreshed listing. Normal quit waits up to 25 s for undo.
* **Limits.** If PcRemote crashes or is ended in Task Manager during the 15 s, nobody goes back. Press Win+P or open Windows Settings > System > Display. PcRemote had not saved the new layout yet, so a Windows restart should bring the old one back too (not tried on hardware). "Verified" means what Windows lists as active. PcRemote can't see whether the panel shows a picture. Real-device checks are open: [R8-D for M8.2](../../research/OPEN_QUESTIONS.md#r8-d-m82).
