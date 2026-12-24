# Text-Field Focus Detection (`docs/backend/focus.md`)

> **Modules:** `focus_rules.py` (pure rules), `focus.py` (watcher thread), `win32_focus.py` (Windows probe) | **Wire:** server -> client `focus` (`CONTEXT.md` §6.5 item 4), client -> server `config.keyboard_popup_mode` (§6.4 item 8) | **Config:** `keyboard_popup_mode` = `"disabled" | "manual" | "smart"` (default `"smart"`; legacy `focus_detection_enabled: false` = `"disabled"`), CLI `--no-focus-detect` (= `"disabled"`)

Goal: when the user clicks (via the phone touchpad) into a search box or any other text field on the PC, the phone keyboard opens by itself, but **not** when a page script merely moves focus into a text field (M5.1: e.g. the ChatGPT sidebar button in Brave focuses the prompt box).

## 1. Flow

1. `PcRemoteServer._dispatch` triggers the watcher after `click` and `mouse_button` `up` (`trigger(click=True, point=input.cursor_position())` for the left button; the right and middle buttons, and the end of a drag of more than 8 pixels, pass `click=False` and can only cause a `"hint"`), and after `key` (`shortcut=True` for `Ctrl+T`, `Ctrl+L`, `Alt+D`, `F6`, else a plain key). `move`, `scroll`, `text` never trigger. With the effective mode `"disabled"` nothing is triggered (zero UI Automation calls); `"manual"` passes `smart=False`.
2. The watcher thread samples focus at `0.15 s`, `0.45 s`, `1.2 s` after the latest trigger (`DEFAULT_CHECK_DELAYS`; a new trigger restarts the schedule; a plain key arriving while a click/shortcut schedule is pending keeps the click's meaning).
3. Each sample: `FocusProbe.query(detailed) -> FocusInfo | None` (`detailed` only for clicks in `smart` mode), then `is_text_input(info)` and, for text fields, `popup_intent(info, trigger)` -> `"open" | "hint"`.
4. Reporting rules: `True` is reported (with its intent) on change, once after every click/shortcut even if unchanged, and when an `"open"` follows a reported `"hint"`; `False` is reported on change only when two samples of the schedule agree (or on its last sample), so a one-sample focus hop doesn't close the phone keyboard.
5. The callback hops onto the asyncio loop (`call_soon_threadsafe`) and sends `FocusMessage(text_input, intent)` to the active session only. The watcher is `reset()` on every new/ended session and when the phone switches to `"disabled"`.

## 1a. Modes and intent (M5.1, `focus_rules.py`)

* **Effective mode** = the stricter of the PC's `keyboard_popup_mode` and the phone's `config.keyboard_popup_mode` (`disabled` < `manual` < `smart`; phone unset = PC's). `PcRemoteServer.keyboard_popup_mode` exposes it. With the PC at `"disabled"` the watcher thread idles: the probe is created by the first trigger, so there is no UI Automation call, and the window can switch the mode without a restart.
* **`popup_intent`** returns `"open"` only when (`smart` mode and):
  1. a click landed inside the focused element's `BoundingRectangle`, allowing `CLICK_SLOP_PX` = 12 physical pixels around it (web search boxes have padding and icons), or
  2. the trigger was one of the shortcuts above (the address bar gets focus), or
  3. a click put focus into a native `Edit` (UIA `FrameworkId` known and not `Chrome`/`Gecko`: Notepad, Explorer, dialogs), wherever the click was, or
  4. UI Automation gave no element at all (caret-only legacy app): the click is trusted.
  Everything else (page script focus, `autofocus`, `Tab`/`Enter`, unreadable rectangle in a browser, `manual` mode) is `"hint"`.
* Click point and rectangle are both physical screen pixels: the process is Per-Monitor-V2 DPI aware, so `GetCursorPos` and UIA agree on mixed-DPI multi-monitor setups.

If creating the probe fails (Windows may still be starting), the next trigger after 5, 15 and then every 60 s tries again; a probe without UI Automation (`degraded`) is replaced once after 5 s.

`FocusWatcher.query_now(timeout)` answers "what has the focus now?" on the same thread. Targeted fullscreen uses it: with a text field focused it answers `fullscreen_failed` and does not send the `F` key. With no answer in 0.3 s, or mode `"disabled"`, the key is sent. The question is only asked before F, not before a press of the player's own button.

All probe calls run on the watcher's daemon thread (COM initialized there as MTA), never on the event loop: cross-process UI Automation calls can take milliseconds or block on a hung app.

## 2. Classification (`is_text_input`)

| Focused element (UI Automation) | Text input? |
| :--- | :--- |
| `Edit` (50004) | yes, unless `ValuePattern.IsReadOnly` |
| `Document` (50030) / `ComboBox` (50003) with `ValuePattern` | yes if not read-only (web page body = read-only Document; Google/YouTube search = writable ComboBox) |
| `Document` / `ComboBox` without `ValuePattern` | only if a system caret exists (e.g. Word) |
| anything else, or UI Automation unavailable | only if a system caret exists in the foreground thread (`GetGUIThreadInfo().hwndCaret`) |
| disabled element | no |

## 3. Windows Probe (`win32_focus.py`)

* No new dependency: `CoCreateInstance(CLSID_CUIAutomation, IID_IUIAutomation)` and two vtable calls through `ctypes`: `IUIAutomation::GetFocusedElement` (slot 8) and `IUIAutomationElement::GetCurrentPropertyValue` (slot 10), slots checked against `UIAutomationClient.idl`.
* Properties read: `ControlType` (30003), `IsEnabled` (30010), `IsValuePatternAvailable` (30043), `ValueIsReadOnly` (30046, only when a ValuePattern exists). Detailed queries (clicks in `smart` mode) also read `BoundingRectangle` (30001, `VT_ARRAY | VT_R8` SAFEARRAY `[left, top, width, height]`, decoded by `rect_from_bounds`; empty/offscreen -> `None`) and `FrameworkId` (30024, `VT_BSTR`). Every `VARIANT` is `VariantClear`ed (which frees the BSTR/SAFEARRAY) and the element `Release`d.
* Chromium browsers (Chrome, Edge) build their accessibility tree on the first UI Automation query, so web text fields are detected without any browser setting. Elevated (Administrator) windows may not be readable from a normal-user process; then only the caret fallback applies.
* Read-only: the probe never moves the cursor or injects input. Off Windows, `__main__.build_focus_probe_factory` returns `None` and the feature is silently off.
