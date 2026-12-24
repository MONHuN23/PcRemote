# Backend Input & Pointer Ballistics (`docs/backend/input.md`)

> **Modules:** `input_backend.py` (M2.2 ✅), `win32_input.py` (mouse M2.2 ✅; keyboard M2.4 ✅; scroll/media M2.5 ✅), `win32_keys.py` (M2.4 ✅), `ballistics.py` (M2.3 ✅), optional `precision_uia.py`
> **Milestones:** `M2.2`, `M2.3`, `M2.4`, `M2.5`, optional `M2.8`

---

## 1. Input Abstraction (`input_backend.py`)

Isolates Win32 `ctypes` calls so protocol, ballistics, and WebSocket tests never move the real cursor.

### `InputBackend` (`typing.Protocol`)
* `move_cursor_pixels(dx_px: int, dy_px: int) -> None`
* `mouse_click(button: str, count: int = 1) -> None`
* `mouse_button(button: str, action: str) -> None`
* `scroll(dx: float, dy: float) -> None`
* `send_text(text: str) -> None`
* `send_key(key: str, modifiers: list[str] | None = None) -> None`
* `warp_cursor(x: int, y: int) -> None` (M5.2: absolute jump to a virtual-desktop pixel, e.g. a display centre)
* `set_cursor_lock(rect: tuple[int, int, int, int] | None) -> None` (M5.2: clamp every `move_cursor_pixels` into the rect; `release_all()` clears it; see [display.md](display.md))
* `media_action(action: str) -> None`
* `release_all() -> None` — Releases any currently held mouse buttons and retries key releases that Windows refused.
* `get_dpi_scale() -> float` — Returns active display DPI scale (e.g., `1.0`, `1.5`, `2.0`).
* `cursor_position() -> tuple[int, int] | None` — Cursor position in physical screen pixels (`GetCursorPos`; `None` if unknown). Used by the M5.1 smart keyboard to check whether a click landed inside the focused text field. The mock returns its `cursor` attribute (default `None`).

### `LoggingMockInputController`
* Implements `InputBackend` purely in memory.
* Records dispatched events in a list (`events`) for test assertions and tracks `held_buttons: set[str]` so `release_all()` is verifiable.
* Used by `pytest` and `python -m pcremote --dry-run`.
* Event tuples: `("move", dx, dy)`, `("click", button, count)`, `("mouse_button", button, action)`, `("scroll", dx, dy)`, `("text", text)`, `("key", key, modifiers_tuple)`, `("media", action)`, `("warp", x, y)`, `("lock", rect_or_None)` (the mock also tracks `cursor`/`lock` and clamps its own cursor). `release_all()` records `("mouse_button", b, "up")` per held button (sorted).
* Bad button/action/count, unknown key/modifier, and non-`str` text raise `ValueError` (same validation as the Win32 controller, via `check_key`/`check_text`). `send_key` records modifiers de-duplicated in order.

---

## 2. Win32 `SendInput` Implementation (`win32_input.py`)

Uses Python stdlib `ctypes` calling `user32.dll` directly (zero third-party input libraries).

### Struct & DPI Rules
* Call `SetProcessDpiAwarenessContext(-4)` (Per-Monitor DPI Awareness V2) once at init.
* Define `POINT`, `MOUSEINPUT`, `KEYBDINPUT`, `HARDWAREINPUT`, and `INPUT` union.
* **Implementation notes (M2.2):** fields use fixed-width `c_int32`/`c_uint32`/`c_uint16` + `c_size_t` for `ULONG_PTR` (not `ctypes.wintypes`, whose `c_ulong` is 8 bytes on Linux), so the 40-byte layout is verified on Linux CI too. `Win32InputController(mouse_mode="absolute_delta", *, user32=None, shcore=None, init_dpi=True)` loads the real DLLs only when `user32` is `None` (raises `OSError` off Windows); tests inject fakes. `init_dpi_awareness(user32)` is guarded by a module-level once-flag.
* `SendInput` short count (e.g. `0` when UIPI blocks an elevated window) logs a `WARNING` (the first one, then at most one line every 5 s with the number of refusals) and returns `False` instead of raising, so the session keeps running.
* `get_dpi_scale()` = `GetDpiForMonitor(MonitorFromPoint(cursor, NEAREST), MDT_EFFECTIVE_DPI) / 96`, falling back to `1.0`.
* **Critical:** On 64-bit Windows, `ctypes.sizeof(INPUT) == 40` bytes (`28` on 32-bit). Always check that `SendInput(n, arr, sizeof(INPUT)) == n`.

### Mouse Movement (`absolute_delta` default vs `relative_raw`)
* **`absolute_delta` (default):** Bypasses Windows *"Enhance pointer precision"* double-acceleration:
  1. Read current physical cursor via `GetCursorPos(&pt)`.
  2. Add `(dx_px, dy_px)` and clamp to virtual desktop bounds (`SM_XVIRTUALSCREEN`, `SM_YVIRTUALSCREEN`, `SM_CXVIRTUALSCREEN`, `SM_CYVIRTUALSCREEN`).
  3. Normalize pixel center to `[0, 65535]`:
     * `norm_x = ((target_x - v_left) * 65536 + 32768) // v_width`
     * `norm_y = ((target_y - v_top) * 65536 + 32768) // v_height`
  4. Send `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK`.
* **`relative_raw` (fallback for 3D games):** Sends plain `MOUSEEVENTF_MOVE` with `(dx_px, dy_px)`.
* A `(0, 0)` move sends nothing; a failed `GetCursorPos` (locked/secure desktop) drops the move.

### Held-Button Tracking & Cleanup
* Track `held_buttons: set[str]` on `mouse_button(button, "down" / "up")`.
* `release_all()` emits `up` events **only** for buttons currently in `held_buttons`, then clears the set.
* A `down` whose `SendInput` fails is not tracked; `mouse_click(button)` also clears that button (a click ends with it up). Held `up` events go out in one `SendInput` batch. Double-click = `[down, up, down, up]` in one batch.
* **Implementation notes (M2.5):** `scroll` accumulates a per-axis remainder in WHEEL_DELTA units (`notches*120`), emits the whole part (truncated toward zero, tolerant of float error such as `0.05*120`) and keeps the rest; vertical `MOUSEEVENTF_WHEEL` (`0x0800`) and horizontal `MOUSEEVENTF_HWHEEL` (`0x1000`) go in one `SendInput` batch. Negative `mouseData` is packed as an unsigned two's-complement DWORD (`-120 -> 0xFFFFFF88`). `release_all()` also clears the scroll remainders. `media_action` taps the VK from `win32_keys.MEDIA_VK` (`0xAD`-`0xB3`, extended flag set). NaN/inf/non-numeric scroll and unknown media actions raise `ValueError` (also in the mock).

### Scrolling (`scroll`)
* Convert wheel notches to Win32 `WHEEL_DELTA` (`1.0 -> 120`).
* Accumulate fractional remainders (`rem_scroll_x`, `rem_scroll_y`) so gentle 2-finger drags scroll smoothly.
* Sign convention: `dy > 0` = positive `MOUSEEVENTF_WHEEL` (UP); `dy < 0` = negative (DOWN); `dx > 0` = positive `MOUSEEVENTF_HWHEEL` (RIGHT); `dx < 0` = negative (LEFT).
* Pack signed deltas safely into unsigned `DWORD mouseData` (`delta & 0xFFFFFFFF`).

### Unicode Text (`send_text`)
* Encode string as UTF-16LE and split into 16-bit code units (handles BMP, accents, CJK, and emoji surrogate pairs).
* Emit `KEYEVENTF_UNICODE` down + `KEYEVENTF_UNICODE | KEYEVENTF_KEYUP` up pairs batched in one `SendInput` call.
* **Implementation notes (M2.4):** `wVk = 0`, `wScan = code_unit`; a non-BMP char yields high-surrogate down/up then low-surrogate down/up. `\n`, `\r`, `\r\n` become one `VK_RETURN` tap and `\t` a `VK_TAB` tap (in the same batch), because many apps ignore Unicode control characters. Empty text sends nothing.

### Atomic Keys & Media (`send_key`, `media_action`)
* Map canonical names to `VK_*` codes; set `KEYEVENTF_EXTENDEDKEY` for arrows, nav cluster (`home`, `end`, `page_up`, `page_down`, `delete`), and `VK_LWIN`.
* Dispatch `[mods_down..., key_down, key_up, reversed_mods_up...]` in **one atomic `SendInput` array** so modifiers never stick.
* **Implementation notes (M2.4):** tables live in `win32_keys.py` (`KEY_VK`, `MODIFIER_VK`, `EXTENDED_VKS`, `shortcut_sequence()`, `text_units()`). Modifiers: `ctrl`→`VK_CONTROL` `0x11`, `shift`→`VK_SHIFT` `0x10`, `alt`→`VK_MENU` `0x12`, `win`→`VK_LWIN` `0x5B`. `plus`/`minus` → `VK_OEM_PLUS` `0xBB` / `VK_OEM_MINUS` `0xBD`. Extended flag also set on `browser_back`/`browser_forward` (E0-prefixed scan codes). `wScan` is filled from `MapVirtualKeyW(vk, MAPVK_VK_TO_VSC)` (0 if unavailable). If `SendInput` accepts only a prefix of the batch, every key whose down got through without its up is released (reverse order) in a follow-up batch. If Windows refuses that too (administrator window, lock screen), the keys stay in `_stuck_vks` and are released before the next key, text or media key and in `release_all()`.
* **Win+Plus (M7.11):** if the Windows Magnifier is closed (no `MagUIClass` window), `send_key` first sets its saved level to 200 % (`set_magnifier_level`, `HKCU\Software\Microsoft\ScreenMagnifier`, `Magnification` and every monitor under `PerMonitorZoom`). Win+Plus only opens it at that level, so a saved 100 % would show no zoom. To test the level, close the Magnifier and read the monitor's `PerMonitorZoom` value: that is when Windows writes the real one. Screen captures and `MagGetFullscreenTransform` do not show it. When it is open, Win+Plus zooms one step closer.
* Media keys: `VK_VOLUME_UP` (`0xAF`), `VK_VOLUME_DOWN` (`0xAE`), `VK_VOLUME_MUTE` (`0xAD`), `VK_MEDIA_PLAY_PAUSE` (`0xB3`), `VK_MEDIA_NEXT_TRACK` (`0xB0`), `VK_MEDIA_PREV_TRACK` (`0xB1`).

---

## 3. Adaptive Pointer Ballistics (`ballistics.py`)

Pure math module (no Win32 imports). Converts physical Android finger movement `(dx_mm, dy_mm, dt_ms)` to integer Windows pixel steps `(step_x_px, step_y_px)`.

* **Class:** `PointerBallistics(v_low=12.0, v_high=140.0, g_min=1.2, g_max=14.0, power=1.15, ema_alpha=0.5)`
* **Methods:**
  * `process(dx_mm: float, dy_mm: float, dt_ms: int, dpi_scale: float = 1.0, sensitivity: float = 1.0, damp_factor: float = 1.0) -> tuple[int, int]`
  * `reset() -> None` — Clears EMA velocity and sub-pixel remainders (`rem_x`, `rem_y`).
* **3-Zone Gain Curve (base logical px/mm):**
  * Zone 1 (`v < 12 mm/s`): flat `g_min = 1.2` (sub-pixel micro-precision).
  * Zone 2 (`12 <= v < 140 mm/s`): `g_min + (g_max - g_min) * ((v - 12) / (140 - 12)) ** 1.15`.
  * Zone 3 (`v >= 140 mm/s`): capped at `g_max = 14.0` (predictable fast TV traversal).
* **Helpers:** `gain(v_mm_s) -> float` (base px/mm curve) and `PointerBallistics.from_config(BallisticsConfig)`. Constructor raises `ValueError` on inconsistent parameters; non-finite `dx`/`dy` return `(0, 0)`; `dt_ms < 1` is treated as `1`.
* **Implementation notes:** First sample after a reset seeds the EMA with the raw speed. Zero-movement frames still feed the EMA (speed 0) but do not update the remembered direction. Integer steps use truncation toward zero so positive/negative remainders are symmetric. `dpi_scale`, `sensitivity` and `damp_factor` multiply the gain only; they never move the 12/140 mm/s boundaries.
* **Resets:** Reset EMA + remainders when `dt_ms >= 80` or direction reverses (`dot_product < 0`).
* **Sub-pixel carry-over:** Accumulate float pixel output into `(rem_x, rem_y)`, emit `trunc`/`round` integer step, keep fractional remainder.

---

## 4. Optional UIA Gain Dampener (`precision_uia.py` — Off by Default)

* **Do NOT implement unless user explicitly requests `M2.8`.**
* Never snap cursor coordinates and never draw HWND highlight overlays.
* If enabled (`"precision_assist_enabled": true`), runs on an isolated daemon STA thread (`CoInitialize`), queries `ElementFromPoint` at ≤ 10 Hz only when `v < 25 mm/s` using a single `IUIAutomationCacheRequest`, and exposes a lock-free `damp_factor = 0.55` only over small (`<= 40x40 logical px`) `Button`/`Hyperlink` controls (excluding `Edit`, `Document`, `Pane`, `Window`, `List`).
