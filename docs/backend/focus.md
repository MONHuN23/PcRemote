# Text-Field Focus Detection (`docs/backend/focus.md`)

> **Modules:** `focus.py`, `win32_focus.py` | **Wire:** server -> client `focus` (`CONTEXT.md` §6.5 item 4) | **Config:** `focus_detection_enabled` (default `true`), CLI `--no-focus-detect`

Goal: when the user clicks (via the phone touchpad) into a search box or any other text field on the PC, the phone keyboard opens by itself.

## 1. Flow

1. `PcRemoteServer._dispatch` calls `FocusWatcher.trigger(click=True)` after `click` and `mouse_button` `up`, and `trigger(click=False)` after `key`. `move`, `scroll`, `text` never trigger.
2. The watcher thread samples focus at `0.15 s`, `0.45 s`, `1.2 s` after the latest trigger (`DEFAULT_CHECK_DELAYS`; a new trigger restarts the schedule).
3. Each sample: `FocusProbe.query() -> FocusInfo | None`, then `is_text_input(info)`.
4. Reporting rules: `True` is reported on change, and once after every click even if unchanged; `False` is reported on change only when two samples of the schedule agree (or on its last sample), so a one-sample focus hop doesn't close the phone keyboard.
5. The callback hops onto the asyncio loop (`call_soon_threadsafe`) and sends `FocusMessage` to the active session only. The watcher is `reset()` on every new/ended session.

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
* Properties read: `ControlType` (30003), `IsEnabled` (30010), `IsValuePatternAvailable` (30043), `ValueIsReadOnly` (30046, only when a ValuePattern exists). Every `VARIANT` is `VariantClear`ed and the element `Release`d.
* Chromium browsers (Chrome, Edge) build their accessibility tree on the first UI Automation query, so web text fields are detected without any browser setting. Elevated (Administrator) windows may not be readable from a normal-user process; then only the caret fallback applies.
* Read-only: the probe never moves the cursor or injects input. Off Windows, `__main__.build_focus_probe_factory` returns `None` and the feature is silently off.
