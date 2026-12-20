# Displays: List, Cursor Jump & Cursor Lock (M5.2)

> **Modules:** `display_backend.py`, `win32_display.py`, `input_backend.py` / `win32_input.py` (`warp_cursor`, `set_cursor_lock`), `server.py` (`get_displays` / `focus_display`), `__main__.py` (`build_display_provider`).
> **Wire:** [CONTEXT.md](../../CONTEXT.md) §6.4 items 11-12, §6.5 item 6. **Phase B (switching the Windows display setup)** is M5.3 and not here: nothing in this module changes display settings.

## What it does

On a PC with several screens (Boss: two desk monitors + the TV) the phone can:

* **list** the active displays with the monitor's own name (EDID friendly name, e.g. `"TCL TV"`), resolution, refresh rate, Windows scale, primary flag and which one holds the cursor;
* **jump** the cursor to the centre of a display;
* **lock** the cursor to a display: phone moves can't leave it (the PC's own mouse stays free). The lock ends with the session (disconnect, takeover `4002`, server stop) because `release_all()` clears it.

## `DisplayProvider` seam (`display_backend.py`)

```python
class DisplayProvider(Protocol):
    def list_displays(self) -> list[DisplayInfo]: ...  # blocking, called on a worker thread
```

* `Win32DisplayProvider` (Windows) and `MockDisplayController` (`--dry-run` and tests: `DELL U2719D` at `-2560`, `LG 27GL850` primary at `0` (125 %), `TCL TV` 3840x2160 at `+2560` (200 %)).
* Pure helpers: `display_rect`, `display_center`, `display_at(displays, point)`, `clamp_point`, `find_display`, `sort_displays` (left to right, then top to bottom: the order the phone shows).
* `DisplayInfo` lives in `protocol.py` (`id, name, x, y, width, height, scale, refresh_hz, primary, cursor`); coordinates are **physical pixels** on the virtual desktop (Per-Monitor DPI Awareness V2 is set once at startup, same as the input layer).

## Windows (`win32_display.py`, read-only, pure `ctypes`)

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

* `get_displays` / `focus_display` are handled off the input path: the list is read with `asyncio.to_thread` (3 s timeout), requests are serialized with an `asyncio.Lock` (so Lock then Unlock apply in order), and the reply is dropped / nothing is applied if the session was replaced meanwhile.
* `focus_display`: `lock: false` first clears any lock; unknown id -> `result: "not_found"`; `jump` (or a lock while the cursor is on another display) warps to the centre and resets the ballistics; `lock: true` sets the input lock and `locked_display`.
* Every reply re-reads the list; a locked display that is gone (TV switched off) is unlocked.
* No provider (not Windows and not `--dry-run`) -> `available: false` (`result: "unavailable"` for commands); a provider error -> `available: false`, `result: "failed"`.

## Android

`DisplaySheet` (bottom card, exclusive with the keyboard and media cards): a small map of the desktop layout (tap a screen = Jump), one row per display with **Jump** and a **Lock** toggle. The app sends `get_displays` once per connection (the top-bar Displays chip appears only with 2+ displays and shows the locked display's name) and again when the card opens. Settings > Displays > **Choose** opens it too. Jumping to another display releases a lock; jumping to the locked one keeps it. Older PCs answer `UNKNOWN_TYPE`: the feature hides itself without an error banner. See [frontend/keyboard-and-ui.md](../frontend/keyboard-and-ui.md).

## Planned: display nicknames (M5.4, not implemented yet)

Requested 2026-12-20: rename monitors from the phone ("Left", "Desk", "TV"). Full spec in [IMPLEMENTATION_PLAN.md](../../IMPLEMENTATION_PLAN.md) M5.4. Key points for this module:

* Names are stored on the PC in `config.json` as `display_names: {"<stable key>": "TV"}`, so every phone and the desktop window share them.
* The key can't be the wire `id` (the adapter LUID can change after a reboot). It is the monitor's device interface path, `DISPLAYCONFIG_TARGET_DEVICE_NAME.monitorDevicePath` (already in the struct read here), with `edidManufactureId` + `edidProductCodeId` + `connectorInstance` as a fallback. The key stays on the PC; the phone keeps using `id`.
* Wire (additive): `displays[]` gains `nickname` + `can_rename`; new `rename_display {id, name}` (`null`/`""` clears) answered by `displays` with `result`. `name` keeps the EDID name, so old phones are unaffected.
* Moving a monitor to another port/cable gives it a new key (the nickname must be set again); displays listed without CCD can't be renamed.
