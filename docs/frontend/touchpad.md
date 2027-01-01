# Frontend Touchpad & Quick Controls (`docs/frontend/touchpad.md`)

> **Modules:** `GestureProcessor.kt`, `TouchpadScreen.kt`, `QuickControlsDock.kt` | **Milestones:** `M3.3`, `M3.4`

---

## 1. Gesture Engine (`ui/touchpad/GestureProcessor.kt`)

Pure Kotlin class (zero Compose imports) converting raw Android pointer events into wire messages.

### Physical Normalization (`px → mm`)
* Converts touch deltas using `DisplayMetrics.xdpi` / `ydpi`:
  * `dxMm = dxPx / xdpi * 25.4f`
  * `dyMm = dyPx / ydpi * 25.4f`
* Computes `dtMs` from hardware `uptimeMillis` (never wall-clock arrival time) so Wi-Fi jitter never distorts velocity.
* After movement starts, a stationary frame sends no packet. Its elapsed time counts toward the next move on that contact, including during a drag. A fresh contact starts its own clock. This keeps the speed and the PC's 80 ms idle reset consistent when Android delivers stationary samples separately or as history.

### Drag Lock

**Double tap to lock drag** defaults on for a new setup. A saved PC keeps classic gestures until enabled. A single tap waits 250 ms. Starting a scroll, a multi-finger gesture or the keyboard in that time sends the click first. A second tap within 6 mm picks up without a preceding click. Lift and reposition as often as needed. Tap again to drop, or press Back. The pad shows **Dragging · tap to drop** through lifts. Use **Double click** to open an item. Opening a sheet, leaving the app or changing sessions cancels the gesture. A silent network loss can delay Windows cleanup until detection.

### Classic and shared gestures
* **1-finger move:** Emits at most **1 coalesced `move(dx, dy, dt)` per display frame** (60–120 Hz) after iterating `change.historical` samples chronologically before `change.position`. Movement starts at 3.5 mm, or at 1.5 mm once 180 ms have passed and the touch can no longer be a tap. Slow, precise pointing therefore moves the pointer instead of starting a long-press drag.
* **Classic 1-finger tap** (`< 180 ms`, travel `< 3.5 mm`): emits `click(left)` + light haptic tick.
* **2-finger tap** (`< 220 ms`, travel `< 4.5 mm`): emits `click(right)` + medium haptic tick.
* **Long-press & drag** (`> 320 ms` stationary hold → haptic confirm → move) **and** **classic double-tap & drag**: emits `mouse_button(left, down)`, streams `move`, and requests `mouse_button(left, up)` on finger lift **or** gesture cancel (`try/finally`).
* **2-finger drag:** Streams smooth fractional `scroll(dx, dy)` scaled by `scrollSpeed`, inverting sign according to `naturalScroll` (wire rule: `dy > 0` = UP, `dy < 0` = DOWN). The first message includes the distance used to tell the scroll from a tap.

---

## 2. Touchpad Surface (`ui/touchpad/TouchpadScreen.kt`)

* Fills the space between the 48 dp header and the controls. At 360 × 800 dp with playback visible the pad is 584 dp tall. Opening Keyboard, Media, Displays or Controls removes the dock and playback row. The exposed pad stays usable.
* Uses `Modifier.pointerInput` with `awaitPointerEventScope`, iterating `change.historical` first and calling `change.consume()`.
* The canvas reads finger positions at draw time. Composition observes whether any fingers are down, so continuous motion between first contact and final lift can redraw the feedback without recomposing the screen.
* Ends 8 dp above an open panel (`LocalPanelCover` in `ui/Panel.kt`), so its frame and label stay in sight. On its side the panel leaves room beside it, and the pad keeps its height.
* While a finger is down, an arrow shows where the PC's cursor is (M8.9): the whole pad stands for the display that the cursor is on (`ui/display/PcPointer.kt`). It fades after the finger lifts. It is only a picture and changes no gesture. The PC is asked for the place (`cursor_watch`) only then and while the display map is open.
* Applies `Modifier.systemGestureExclusion()` on side edges so near-edge pointer drags don't trigger Android's system Back gesture.
* Shows the PC name over its connection status. Tap either line to open **Connect to PC**.

---

## 3. Quick Controls Dock (`ui/controls/QuickControlsDock.kt`)

The 108 dp dock uses two rows of 48 dp actions. Below 480 dp of height with at least 460 dp of width it becomes a 56 dp single row. Volume actions use text where it fits and accessible icons in tighter spaces. Offline, Keyboard still opens a local draft.
* **Utility row:** `Browser Back` (`key: "browser_back"`), `Browser Forward` (`key: "browser_forward"`), `Scroll Up` (`scroll: dy=+1.0`), `Scroll Down` (`scroll: dy=-1.0`).
* **Primary row:** `Volume Down` (`media: "volume_down"`), `Volume Up` (`media: "volume_up"`), `Mute` (`media: "volume_mute"`), `Keyboard` toggle button.
* Holding `Volume Up/Down` or `Scroll Up/Down` triggers auto-repeat (`300 ms` initial delay, then `80 ms` interval) with subtle haptic feedback.
