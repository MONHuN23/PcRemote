# Frontend Touchpad & Quick Controls (`docs/frontend/touchpad.md`)

> **Planned Modules:** `GestureProcessor.kt`, `TouchpadScreen.kt`, `QuickControlsDock.kt` | **Milestones:** `M3.3`, `M3.4`

---

## 1. Gesture Engine (`ui/touchpad/GestureProcessor.kt`)

Pure Kotlin class (zero Compose imports) converting raw Android pointer events into wire messages.

### Physical Normalization (`px → mm`)
* Converts touch deltas using `DisplayMetrics.xdpi` / `ydpi`:
  * `dxMm = dxPx / xdpi * 25.4f`
  * `dyMm = dyPx / ydpi * 25.4f`
* Computes `dtMs` from hardware `uptimeMillis` (never wall-clock arrival time) so Wi-Fi jitter never distorts velocity.

### Drag Lock

**Double tap to lock drag** defaults on for a new setup. A saved PC keeps classic gestures until enabled. A single tap waits 250 ms. A second tap within 6 mm picks up without a preceding click. Lift and reposition as often as needed. Tap again to drop, or press Back. The pad shows **Dragging · tap to drop** through lifts. Use **Double click** to open an item. Opening a sheet, leaving the app or changing sessions cancels the gesture. A silent network loss can delay Windows cleanup until detection.

### Classic and shared gestures
* **1-finger move:** Emits at most **1 coalesced `move(dx, dy, dt)` per display frame** (60–120 Hz) after iterating `change.historical` samples chronologically before `change.position`.
* **Classic 1-finger tap** (`< 180 ms`, travel `< 3.5 mm`): emits `click(left)` + light haptic tick.
* **2-finger tap** (`< 220 ms`, travel `< 4.5 mm`): emits `click(right)` + medium haptic tick.
* **Long-press & drag** (`> 320 ms` stationary hold → haptic confirm → move) **and** **classic double-tap & drag**: emits `mouse_button(left, down)`, streams `move`, and requests `mouse_button(left, up)` on finger lift **or** gesture cancel (`try/finally`).
* **2-finger drag:** Streams smooth fractional `scroll(dx, dy)` scaled by `scrollSpeed`, inverting sign according to `naturalScroll` (wire rule: `dy > 0` = UP, `dy < 0` = DOWN).

---

## 2. Touchpad Surface (`ui/touchpad/TouchpadScreen.kt`)

* Occupies ~80–85% of screen height above the Quick Controls dock.
* Uses `Modifier.pointerInput` with `awaitPointerEventScope`, iterating `change.historical` first and calling `change.consume()`.
* Applies `Modifier.systemGestureExclusion()` on side edges so near-edge pointer drags don't trigger Android's system Back gesture.
* Shows compact top connection status badge (tap to open `ConnectionSheet` or minimal Settings).

---

## 3. Quick Controls Dock (`ui/controls/QuickControlsDock.kt`)

Two compact, thumb-friendly rows (≥ 52×48 dp targets) sitting directly under the touchpad:
* **Utility row:** `Browser Back` (`key: "browser_back"`), `Browser Forward` (`key: "browser_forward"`), `Scroll Up` (`scroll: dy=+1.0`), `Scroll Down` (`scroll: dy=-1.0`).
* **Primary row:** `Volume Down` (`media: "volume_down"`), `Mute` (`media: "volume_mute"`), `Volume Up` (`media: "volume_up"`), `Keyboard` toggle button.
* Holding `Volume Up/Down` or `Scroll Up/Down` triggers auto-repeat (`300 ms` initial delay, then `80 ms` interval) with subtle haptic feedback.
