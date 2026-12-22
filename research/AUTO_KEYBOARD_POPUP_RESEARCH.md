# R6: Automatic Android Keyboard Popup Investigation (`AUTO_KEYBOARD_POPUP_RESEARCH.md`)

**Date:** 2026-12-19  
**Scope:** Research-only investigation of PcRemote codebase (`backend/` + `android/`), Windows/Brave/ChatGPT focus mechanics, intent disambiguation, and a Three-Mode setting (`Smart` / `Manual` / `Disabled`).  
**Constraints Respected:** Read-only across all existing source, config, protocol, and doc files; only `research/AUTO_KEYBOARD_POPUP_RESEARCH.md` created.

---

## 1. Executive Summary & Confirmed vs. Assumed Status

### Core Finding: Current Codebase State
**Confirmed Finding:** **PcRemote v1 does NOT currently implement automatic Android keyboard popup on Windows focus changes.**  
After inspecting every module in `backend/src/pcremote/`, `android/app/src/main/`, `CONTEXT.md`, and `docs/`, we confirmed:
1. **Zero focus-tracking on Windows:** `backend/src/pcremote/precision_uia.py` does not exist (Milestone M2.8 was skipped), and neither `server.py` nor `win32_input.py` registers `IUIAutomation` handlers, `SetWinEventHook`, or `GetGUIThreadInfo` polling.
2. **One-way server protocol for input:** `ServerMessage` (`protocol.py` and `Messages.kt`) contains only `hello`, `auth_ok`, `pong`, and `error`. There is no server-to-client focus or keyboard-state message.
3. **Manual-only keyboard opening on Android:** `KeyboardSheet` opens exclusively when `uiState.isKeyboardSheetOpen` becomes `true` via `RemoteViewModel.toggleKeyboardSheet()` triggered by the user tapping the `Keyboard` button (`btn_keyboard`) in `QuickControlsDock`. Once `KeyboardSheet` mounts, `LaunchedEffect(isLiveMode)` calls `focusRequester.requestFocus()`, which raises Android's soft IME (`adjustResize`).

### Why the R6 Problem Still Occurs in Any Naive Auto-Popup Design (or External Tooling)
If an automatic keyboard popup feature is added to PcRemote (or observed via an external Windows/UIA utility or Windows Touch Keyboard focus-tracking), **naive focus listeners (`IUIAutomationFocusChangedEventHandler` or `SetWinEventHook(EVENT_OBJECT_FOCUS)`) cannot distinguish intentional text activation from UI side-effect `.focus()` calls**:
* **Case A (Desirable — Brave New Tab):** `Ctrl+T` or clicking `+` focuses Brave's native Views address bar (`OmniboxViewViews`, `ControlType.Edit`), where the user genuinely wants to type a URL/search immediately.
* **Case B (Undesirable — ChatGPT Sidebar Toggle in Brave):** Clicking the sidebar hamburger button (`button[aria-expanded]`) triggers React/ARIA DOM mutations and focus management (either focusing a sidebar search input or restoring focus to `#prompt-textarea` on close). A naive "focus moved to editable control → pop keyboard" rule fires on Case B even though the user only clicked a toggle button.

### Classification Matrix: Confirmed vs. Assumed vs. Unverified

| Claim / Observation | Classification | Basis / Verification |
| :--- | :--- | :--- |
| PcRemote v1 has no UIA/WinEvent focus watcher, no `precision_uia.py`, and no server→client keyboard push message. | **Confirmed** | Verified directly in all files under `backend/src/pcremote/` and `android/app/src/main/`. |
| `KeyboardSheet` opens only via `btn_keyboard` tap; `LaunchedEffect(isLiveMode)` auto-focuses `OutlinedTextField` once open. | **Confirmed** | `QuickControlsDock.kt:154-165`, `MainActivity.kt:83-90`, `KeyboardSheet.kt:178-180`. |
| `Ctrl+T` and `Ctrl+L` shortcut pills live inside `KeyboardSheet` (not `QuickControlsDock`), so when the keyboard is closed, new tabs are opened via touchpad click on `+` or physical keyboard. | **Confirmed** | `KeyboardSheet.kt:138-152` vs. `QuickControlsDock.kt:101-166`. |
| `GetGUIThreadInfo` (`hwndCaret`) fails to report web `<input>`/`<textarea>` carets in Chromium Aura windows. | **Confirmed** | Microsoft `GetGUIThreadInfo` docs + Chromium Aura rendering architecture (Blink renders without child Win32 `HWND`s). |
| `IUIAutomation::AddFocusChangedEventHandler` is system-wide (cannot be scoped to a single window) and requires a non-UI MTA thread. | **Confirmed** | Microsoft Learn UIA `AddFocusChangedEventHandler` and UIA Threading documentation. |
| Querying UIA/IA2 on Chromium triggers lazy `AXMode` activation in renderer/browser processes, imposing CPU/DOM-serialization overhead. | **Confirmed** | `CONTEXT.md` §5.3 + Chromium `BrowserAccessibilityManagerWin` / `AXMode` documentation (Chrome 126–138+ native UIA rollout). |
| Clicking ChatGPT's hamburger button shifts focus via JS/ARIA to `#prompt-textarea` or a sidebar input at a bounding box different from the clicked button. | **Assumed** (high confidence) | Standard React/ARIA drawer focus-management (`button[aria-expanded]`, `#prompt-textarea`) documented in web-automation analyses; exact ChatGPT DOM build varies over time. |
| Exact `AXMode` overhead on Brave 138+ native UIA vs. legacy MSAA/IA2 proxy on a living-room TV PC during 4K playback. | **Unverified / Version-Dependent** | Depends on installed Brave/Chromium build, `UiAutomationProviderEnabled` state, and page DOM churn; requires Windows Performance Analyzer / `chrome://accessibility` profiling. |

---

## 2. Concrete Source File References

### Windows Backend (`backend/src/pcremote/`)
* `backend/src/pcremote/protocol.py`
  * `ServerMessage` (`line 136`): `Union[HelloMessage, AuthOkMessage, PongMessage, ErrorMessage]` — confirms no `focus_changed` or `keyboard_hint` message exists.
  * `ClientMessage` (`lines 106-109`), `KEYS` (`lines 25-35`), `MODIFIERS` (`line 21`) — defines `ClickMessage`, `KeyMessage`, `TextMessage`, etc.
* `backend/src/pcremote/server.py`
  * `PcRemoteServer` (`line 73`), `_serve_session` (`line 225`), `_dispatch` (`line 245`) — strictly request/input-driven; only sends `HelloMessage` (`line 159`), `AuthOkMessage` (`line 223`), `PongMessage` (`line 269`), `ErrorMessage` (`lines 187, 190, 197, 204, 234, 237`).
* `backend/src/pcremote/config.py`
  * `ServerConfig.precision_assist_enabled: bool = False` (`line 40`), parsed in `config_from_dict` (`lines 110-113`), currently unreferenced elsewhere.
* `backend/src/pcremote/win32_input.py`
  * `Win32InputController` (`line 181`), `load_win32_libs` (`line 123`), `mouse_click` (`line 253`), `send_key` (`line 310`), `send_text` (`line 294`) — loads only `user32` and `shcore`; zero UIA or hook APIs.
* `backend/src/pcremote/precision_uia.py`
  * **Does not exist** on disk (Milestone M2.8 skipped per `CONTEXT.md` line 407 and `IMPLEMENTATION_PLAN.md` lines 154-168).

### Android Client (`android/app/src/main/java/com/pcremote/client/`)
* `protocol/Messages.kt`
  * `ServerMessage` (`lines 189-218`): `HelloMessage`, `AuthOkMessage`, `PongMessage`, `ErrorMessage` only.
* `ui/RemoteViewModel.kt`
  * `UiState.isKeyboardSheetOpen: Boolean = false` (`line 36`)
  * `observeIncomingMessages` (`lines 146-154`): handles only `ErrorMessage`.
  * `toggleKeyboardSheet()` (`lines 272-274`), `setKeyboardSheetOpen(open: Boolean)` (`lines 276-278`): only mutations of keyboard visibility.
* `MainActivity.kt`
  * `if (uiState.isKeyboardSheetOpen) { KeyboardSheet(...) }` (`lines 83-90`).
* `ui/controls/QuickControlsDock.kt`
  * `DockTapButton(label = "Keyboard", ..., testTag = "btn_keyboard", onClick = { ... onToggleKeyboard() })` (`lines 154-165`): sole UI entry point for opening `KeyboardSheet`.
* `ui/keyboard/KeyboardSheet.kt`
  * `focusRequester` (`line 177`) + `LaunchedEffect(isLiveMode) { runCatching { focusRequester.requestFocus() } }` (`lines 178-180`): automatically requests IME focus when `KeyboardSheet` mounts or switches mode.
  * `SHORTCUT_KEYS` (`lines 138-152`): `Ctrl+L` (`line 149`), `Ctrl+T` (`line 150`), `Ctrl+W` (`line 151`).
* `ui/touchpad/TouchpadScreen.kt` & `GestureProcessor.kt`
  * `TouchpadScreen` (`lines 66-242`) contains no `TextField`. `GestureProcessor` (`lines 37-592`) emits only `MoveMessage`, `ClickMessage`, `MouseButtonMessage`, `ScrollMessage`.
* `data/SettingsStore.kt` & `ui/connection/SettingsSheet.kt`
  * `AppSettings` (`SettingsStore.kt:25-33`) & `SettingsSheetContent` (`SettingsSheet.kt:68-215`): store sensitivity, scroll speed, natural scroll, and haptics; no keyboard auto-popup mode exists yet.
* `ui/connection/ConnectionSheet.kt`
  * Contains `pin_input` (`lines 203-221`) and `manual_host_input` (`lines 315-328`) without `FocusRequester`, so opening `ConnectionSheet` does not auto-raise the IME unless tapped.
* `AndroidManifest.xml`
  * `android:windowSoftInputMode="adjustResize"` (`line 20`).

### Architecture & Contract Docs
* `CONTEXT.md` §5.3 (`lines 107-109`): Documents Chromium `AXMode` IPC/DOM overhead, forbids cursor snapping/overlays, and requires any UIA worker to be off-by-default and isolated from the `asyncio` loop.
* `CONTEXT.md` §5.4 (`lines 111-115`) & `docs/frontend/keyboard-and-ui.md` (`lines 7-20`): Documents the dual-mode IME overlay and shortcut strip.

---

## 3. APIs, Protocols & Documentation Links

*Note: External documentation was verified via `search_web` against official Microsoft Learn, Chrome for Developers, and Android Developers documentation.*

| Component / API | Purpose & Behavior | Official Reference |
| :--- | :--- | :--- |
| **`IUIAutomation::AddFocusChangedEventHandler`** | System-wide focus change subscription (`cacheRequest`, `handler`). Cannot filter to a single `HWND`. | https://learn.microsoft.com/en-us/windows/win32/api/uiautomationclient/nf-uiautomationclient-iuiautomation-addfocuschangedeventhandler |
| **UI Automation Threading** | Mandates registering handlers and running UIA callbacks on a dedicated **MTA** background thread, never on UI/event-loop threads. | https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-threading |
| **`UIA_EditControlTypeId` (`50004`) / `ValuePattern.IsReadOnly` / `TextPattern2.GetCaretRange`** | Identifies editable controls, read-only state, and active caret range/focus (`isActive`). | https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-controltype-ids |
| **`SetWinEventHook` (`EVENT_OBJECT_FOCUS = 0x8005`)** | Out-of-context Win32 hook (`WINEVENT_OUTOFCONTEXT \| WINEVENT_SKIPOWNPROCESS`) receiving `(hwnd, idObject, idChild)` without forcing immediate UIA tree queries. Requires message loop (`GetMessage`/`PeekMessage`) on the hook thread. | https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setwineventhook |
| **`GetGUIThreadInfo` (`GUITHREADINFO.hwndCaret`)** | Queries Win32 caret window/rect; works for Win32 `EDIT`/`RICHEDIT` but **not** Chromium Blink web inputs. | https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getguithreadinfo |
| **Native UIA in Chromium (`AXMode`, `BrowserAccessibilityManagerWin`)** | Lazy accessibility tree activation (`kNativeAPIs`, `kWebContents`); native UIA rolled out Chrome 126–138+. | https://developer.chrome.com/blog/windows-ui-automation |
| **`IInputPanelConfiguration::EnableFocusTracking`** | Windows Shell touch-keyboard opt-in mechanism for desktop apps (contextual reference for how Windows OSK itself tracks focus). | https://learn.microsoft.com/en-us/windows/win32/api/inputpanelconfiguration/nf-inputpanelconfiguration-iinputpanelconfiguration-enablefocustracking |
| **Jetpack Compose `LocalSoftwareKeyboardController`, `FocusRequester`, `WindowInsets.ime`** | Android IME visibility, programmatic focus request, and `imePadding()` layout inset coordination. | https://developer.android.com/develop/ui/compose/touch-input/user-interactions/keyboard-actions |

---

## 4. Root Cause Analysis

### 4.1 In the PcRemote Repository
* **Confirmed:** There is currently **no** automatic Windows-to-Android keyboard trigger in PcRemote. If a user sees an unwanted keyboard popup while using Brave/ChatGPT today, it cannot originate from PcRemote's WebSocket protocol unless caused by (a) accidental tap on `btn_keyboard` (`QuickControlsDock.kt:157`), (b) Windows' built-in Touch Keyboard (*"Show the touch keyboard"* setting), or (c) another remote-input utility or experimental fork listening to Windows focus events.
* **Why R6 matters for PcRemote:** Adding a naive auto-keyboard feature (e.g., an `IUIAutomationFocusChangedEventHandler` pushing `{"type": "focus_edit"}` whenever `ControlType == Edit` or `TextPattern` becomes focused) would immediately reproduce the exact Case A vs. Case B conflict described below.

### 4.2 Windows / Brave / ChatGPT Focus Mechanics

1. **Case A — Brave New Tab (`Ctrl+T` or clicking `+`):**
   * Brave (Chromium Views UI) creates a new tab and executes `FocusLocation`, moving keyboard focus to `OmniboxViewViews`.
   * In UIA, `OmniboxViewViews` is a **browser-chrome** element (not inside web `Document` / `Chrome_RenderWidgetHostHWND`), with `ControlType = Edit (50004)`, `HasKeyboardFocus = true`, `IsEnabled = true`, and `ValuePattern.IsReadOnly = false`.
   * **Why mouse-click-only detection fails here:** `Ctrl+T` (from physical keyboard or shortcut) has no mouse click at all; clicking `+` *is* a mouse click, but the cursor at click time is over the **`+` `Button`**, not over the Omnibox `Edit` box!

2. **Case B — ChatGPT Sidebar / Hamburger Menu (`chatgpt.com` in Brave):**
   * The sidebar toggle (`button[aria-expanded]`) is an interactive `<button>` inside Chromium's web content (`Document` / `RootWebArea`).
   * **On Open / Close:** Modern SPAs like ChatGPT run JavaScript focus handlers on drawer transitions:
     * Opening the sidebar can shift focus to a sidebar search/filter `<input>` or drawer container.
     * Closing the sidebar either restores focus to the trigger button or programmatically calls `.focus()` on `#prompt-textarea` (or equivalent `contenteditable` / `<textarea>`) so desktop keyboard users can resume typing immediately.
   * **Why mouse-click-only detection ALSO fails here:** The user *did* click the mouse (`click(left)`)—specifically on the hamburger `Button`—and within ~16–250 ms an asynchronous JS `.focus()` side effect fires `EVENT_OBJECT_FOCUS` / `UIA_FocusChangedEventId` onto `#prompt-textarea` or a sidebar `<input>`.
   * **Why `GetGUIThreadInfo` fails:** Chromium's Blink renderer paints HTML inputs without native child `HWND`s, so `GUITHREADINFO.hwndCaret` does not reflect web `<input>`/`<textarea>` focus.

---

## 5. Solution Design: Intent Disambiguation & Three-Mode Setting

To support Case A (Brave New Tab → Omnibox) while rejecting Case B (ChatGPT hamburger open/close focus side effects) **and** respecting `AGENTS.md` / `CONTEXT.md` §5.3, intent disambiguation must combine **Input Provenance (what PcRemote just injected)**, **Geometric Containment (did the click land inside the newly focused edit box?)**, and **Control Semantic Context (Browser-Chrome Omnibox vs. Web Content)**.

### 5.1 Intent Disambiguation Rules (Causal + Geometric + Semantic)

Track a short-lived **`last_user_action`** record on the Windows backend (timestamped with `time.monotonic()`):

| Triggering Action (at $t_0$) | Focus Event Observed (at $t_1 \in [t_0, t_0 + 400\text{ ms}]$) | Classification & Decision |
| :--- | :--- | :--- |
| **1. Direct Left-Click at $(x, y)$** (`ClickMessage("left")` or `MouseButtonMessage("left", "up")`) | Focused element is editable (`Edit` / `IsReadOnly == false`) **AND** $(x, y) \in \text{BoundingRectangle}$ (with small 6 px padding) | **INTENTIONAL** → User clicked directly inside a text box (Omnibox, search bar, chat prompt). **Trigger keyboard.** |
| **2. Direct Left-Click at $(x, y)$** on a **Browser-Chrome New-Tab Button** (native Views `Button` outside web `Document` whose `Name` / `AutomationId` matches New Tab, e.g., `"New tab"` / `NewTabButton`) | Within 400 ms, focus lands on Browser-Chrome `Edit` (`OmniboxViewViews`, `IsReadOnly == false`) | **INTENTIONAL (Case A)** → Clicking `+` in Brave/Chrome/Edge reliably intends Omnibox entry. **Trigger keyboard.** |
| **3. Direct Left-Click at $(x, y)$** on a **Web Content `Button` / `MenuItem` / `TabItem`** (e.g., ChatGPT hamburger `button[aria-expanded]`), OR $(x, y) \notin \text{BoundingRectangle}$ of the newly focused editable element | Within 0–500 ms, focus jumps to `#prompt-textarea`, sidebar search `<input>`, or any other `Edit`/`Document` whose rect does not contain $(x, y)$ | **SIDE-EFFECT (Case B)** → Suppress! Clicking a toggle button that shifts focus elsewhere via JS `.focus()` is **never** treated as intentional typing activation. |
| **4. Explicit Navigation Shortcut (`Ctrl+T`, `Ctrl+L`, `Win+S`, `Alt+D`)** injected by PcRemote (`KeyMessage`) or pressed on PC | Focus lands on Browser-Chrome `Edit` (`OmniboxViewViews`) or OS search `Edit` within 400 ms | **INTENTIONAL (Case A)** → **Trigger keyboard** (note: if initiated from `KeyboardSheet`, sheet is already open; useful if `Ctrl+T` is added to `QuickControlsDock` or fired from hardware keyboard). |
| **5. Unsolicited / Background / Page-Load Focus** (e.g., page `autofocus` on navigation, `Tab` focus restoration after closing a dialog, window switch `Alt+Tab`) with no matching click-in-rect or `Ctrl+T`/`Ctrl+L` | Any `Edit` focus without matching recent intent | **SUPPRESS** (or optional subtle hint only in `Manual`). |

**Key Invariant:** **Never** trigger auto-popup from `EVENT_OBJECT_FOCUS` / `UIA_FocusChangedEventId` alone. A focus change may open the keyboard **only** when corroborated by either:
1. `click(x, y)` geometrically inside the focused editable control's `BoundingRectangle`, **or**
2. `click` on a browser-chrome New-Tab `+` button / `Ctrl+T` / `Ctrl+L` / `Alt+D` transitioning to a non-WebContent browser-chrome `Edit` (`OmniboxViewViews`).

### 5.2 Three-Mode Setting Semantics (`Smart` / `Manual` / `Disabled`)

Stored in Android `SettingsStore` (`DataStoreSettingsStore`) and surfaced in `SettingsSheet.kt` (and communicated to Windows backend via `ConfigMessage` or a new `keyboard_assist` capability field so Windows does zero work when `Disabled`):

| Mode | User-Visible Behavior (Android) | Backend Behavior (Windows) | Best For |
| :--- | :--- | :--- | :--- |
| **`Smart`** | Automatically opens `KeyboardSheet` + IME **only** on high-confidence intentional text activation (Rules 1, 2, 4 above). Suppresses JS `.focus()` side effects (Rule 3) and page-load `autofocus` (Rule 5). Applies a cooldown (e.g., 1.5 s after user manually taps `btn_close_keyboard`) so closing the keyboard does not immediately re-pop it. | Runs isolated background UIA/WinEvent intent evaluator **only** during an active WebSocket session. Zero work when disconnected. | Users who want seamless Brave New Tab / search-bar auto-typing without ChatGPT-menu or SPA popups. |
| **`Manual`** | **Never** forces `KeyboardSheet` or the IME open automatically (touchpad size stays 100% predictable). Two design options (recommend **Option B** to avoid redundancy with `Disabled`):<br>• *Option A (Explicit-Only):* Identical to current v1 behavior.<br>• *Option B (Non-Intrusive Hint — Recommended):* When Rule 1/2/4 intent is detected, pulses/badges `btn_keyboard` (or shows a tiny dismissible `"Type?"` pill above `QuickControlsDock`) so the user opens the keyboard with one tap without sudden layout jumps. | In *Option A*: zero hooks (same as `Disabled`).<br>In *Option B*: same intent evaluator as `Smart`, emitting advisory `keyboard_hint` events. | Couch users who dislike sudden IME layout jumps while watching video, yet appreciate a subtle visual cue when a text box is ready. |
| **`Disabled`** | Strictly v1 behavior: keyboard opens **only** when user taps `btn_keyboard`. Ignores any focus hints. | **Completely off:** Zero `SetWinEventHook`, zero `IUIAutomation` COM objects, zero Chromium `AXMode` activation. | Maximum performance / zero Chromium accessibility overhead (`CONTEXT.md` §5.3). |

> **Default Recommendation:** Default to **`Disabled`** (or **`Manual` Option A/B**) out of the box if preserving zero Chromium `AXMode` overhead (`CONTEXT.md` §5.3) is top priority, and make **`Smart`** an explicit opt-in toggle in `SettingsSheet` — **or** default to **`Smart`** only if click-scoped UIA profiling on Brave confirms negligible 4K video impact.

### 5.3 Proposed Minimal Wire Contract Extension (Additive, Backward-Compatible)
To keep `CONTEXT.md` §6 v1 backward-compatible:
* **Server → Client:** `{"type": "keyboard_hint", "reason": "omnibox_new_tab" | "direct_edit_click" | "shortcut"}` (only sent when client enables `Smart` or hint-based `Manual`).
* **Client → Server:** Extend `ConfigMessage` (or optional field `"auto_keyboard_mode": "smart" | "manual" | "disabled"`, default `"disabled"` if omitted) so old clients behave identically to v1.
* **Android Manual-Close Cooldown:** If the user dismisses `KeyboardSheet` via `btn_close_keyboard`, `RemoteViewModel` records `lastManualKeyboardCloseMs` and suppresses `keyboard_hint` auto-open for ~1500 ms.

---

## 6. Alternatives Evaluated

| Alternative | Mechanism | Pros | Cons / Why Rejected as Sole Solution |
| :--- | :--- | :--- | :--- |
| **1. Naive UIA `AddFocusChangedEventHandler`** | Open keyboard whenever focused UIA element is `Edit` or supports `TextPattern`. | Simple (~60 lines); catches `Ctrl+T` and clicks. | **Causes Case B directly:** triggers on ChatGPT hamburger open/close `.focus()`, page `autofocus`, and `Tab` restoration; forces system-wide Chromium `AXMode` continuously. |
| **2. Pure Mouse-Click + UIA Focus (No Bounding-Rect Check)** | Open keyboard if an `Edit` gains focus within 300 ms of any `ClickMessage`. | Filters out `Alt+Tab` and background `autofocus`. | **Still fails Case B:** clicking ChatGPT's hamburger icon *is* a mouse click followed < 200 ms later by JS `.focus()` on `#prompt-textarea`. |
| **3. Win32 `GetGUIThreadInfo` (`hwndCaret`) Only** | Poll `GUITHREADINFO.hwndCaret` without UIA. | Zero Chromium `AXMode` overhead; pure `user32.dll`. | **Fails in Brave/Chrome/Edge:** Chromium Blink web inputs do not create Win32 carets (`hwndCaret == NULL`). Only works in legacy Win32 `EDIT` controls. |
| **4. Browser Extension / Chrome DevTools Protocol (CDP)** | Inject content script into Brave to read `document.activeElement` & click targets. | Exact DOM knowledge (`#prompt-textarea`, `aria-expanded`). | Fails on Brave's native `OmniboxViewViews` (Case A!), fails in all other Windows apps, violates PcRemote's simplicity/zero-extension principle. |
| **5. Click-Scoped Intent + Browser-Chrome Exception (Recommended)** | At `click`/`key` time only, check `ElementFromPoint(x, y)` (on isolated MTA/STA worker) + short-lived post-click/shortcut focus correlation with strict rect containment + Omnibox exception. | Solves both Case A (Brave New Tab) and Case B (ChatGPT hamburger), works across desktop & browsers, never triggers on passive browsing/scrolling. | Still activates Chromium `AXMode` once a browser click triggers `ElementFromPoint` (mitigated by `Disabled` mode and zero continuous polling). |

---

## 7. Limitations & Risks

1. **Chromium `AXMode` Activation Overhead (`CONTEXT.md` §5.3):**
   * Calling `IUIAutomation::ElementFromPoint` or `AddFocusChangedEventHandler` on a Brave window flips Chromium's `AXMode` upward (`kNativeAPIs` / `kWebContents`). Once enabled on a tab/browser process, Blink serializes `AXTreeUpdate`s on dynamic pages (YouTube chat, ChatGPT streaming responses).
   * **Mitigation:** Never run UIA when mode is `Disabled`; never query UIA during `move` or `scroll` streams (unlike M2.8, auto-keyboard only inspects at `click` or `Ctrl+T`/`Ctrl+L` events, i.e., < 1–2 Hz during active interaction); and test on Brave with `chrome://accessibility` during 4K playback.
2. **COM Threading & `asyncio` Loop Isolation:**
   * Registering `IUIAutomation` or calling `ElementFromPoint` on the `asyncio` WebSocket thread risks blocking cursor `move` frames (violating the 60–120 Hz budget) or deadlocking COM.
   * **Mitigation:** Run all COM/UIA work on a dedicated daemon worker thread (`CoInitializeEx(COINIT_MULTITHREADED)` for UIA event handlers, or dedicated STA thread with strict timeout/drop if a hung HWND stalls) communicating with `asyncio` via `loop.call_soon_threadsafe(...)`.
3. **Browser-Chrome New-Tab (`+`) Localization / UI Changes:**
   * Detecting Brave's `+` button via UIA `Name` (`"New tab"`) is locale-dependent; `AutomationId` / `ClassName` (`TabSearchButton` vs `NewTabButton` vs `OmniboxViewViews`) can change across Brave/Chromium updates.
   * **Mitigation:** Rely primarily on structural cues (focused element is `ControlType == Edit` + `ClassName == "OmniboxViewViews"` + parent chain is browser chrome, **not** inside `Document`, occurring ≤ 400 ms after a click in the top tab-strip band or `Ctrl+T`), with `Name` as secondary hint only.
4. **ChatGPT / SPA Edge Cases:**
   * If a user clicks directly *inside* ChatGPT's `#prompt-textarea`, Rule 1 triggers (intended). If a user uses keyboard `Tab` to move into a form, no click occurred so `Smart` stays silent (trade-off: avoids false positives, user can tap `btn_keyboard`).
   * **Latency race:** On heavy pages, JS `.focus()` may fire 250–500 ms after a click; setting the correlation window too long increases false positives, too short misses slow New Tab creation on low-power mini-PCs.
5. **UIPI (Elevated Windows):**
   * Standard-user PcRemote cannot inspect elevated (Administrator) UIA windows; failing UIA calls must log at `DEBUG`/`WARNING` and degrade silently to `Manual`.

---

## 8. `AGENTS.md` Constraint Alignment

| `AGENTS.md` Constraint | Alignment Assessment |
| :--- | :--- |
| **§2.1 Simplicity First (~100–250 line modules)** | Intent evaluator + UIA worker fits cleanly in one self-contained optional module (`backend/src/pcremote/focus_intent.py`), off unless enabled. |
| **§2.2 Low-Latency Input Path (60–120 Hz `move` hot path)** | Preserved: `move` and `scroll` paths never touch UIA/COM; only discrete `click` / `key` events notify the background worker non-blockingly. |
| **§2.5 & §6 Contract Stability (`CONTEXT.md` §6)** | Any new `keyboard_hint` server message or `ConfigMessage` field **must** be documented in `CONTEXT.md` §6 and §10 before implementation, and remain backward-compatible with v1 clients. |
| **§5.3 No synchronous COM on `asyncio` loop** | Enforced by dedicated background COM thread (`MTA` for UIA event handlers) + `call_soon_threadsafe`. |
| **§7 Automated tests must not hijack cursor / require real UIA** | Unit tests can inject a fake focus/rect provider behind a small protocol seam (mirroring `InputBackend`), keeping `pytest` CI cross-platform (Linux/Windows). |
| **§8 Forbidden Python & Android packages** | **Python:** Use stdlib `ctypes` (`ole32`/`oleacc`/`UIAutomationCore` COM vtable or minimal `comtypes` only if explicitly approved — note `AGENTS.md` §3 lists `comtypes` only as an optional extra for M2.8; pure `ctypes` or `SetWinEventHook` + minimal `IUIAutomation` COM via `ctypes` keeps `pyproject.toml` at `websockets`-only!). **Android:** Keep `SettingsStore` (DataStore) and `RemoteViewModel` manual DI (no Hilt/Room). |

---

## 9. Estimated Complexity & Recommendations

### Complexity Estimate
* **Backend (`focus_intent.py` + `protocol.py` + `server.py` + `config.py`):** ~220–320 LOC + ~150 LOC unit tests (mocked COM/rect fixtures). Medium-High complexity due to raw Win32 COM (`IUIAutomation` / `SetWinEventHook`) via `ctypes` without adding heavy dependencies.
* **Android (`SettingsStore.kt`, `SettingsSheet.kt`, `Messages.kt`, `RemoteViewModel.kt`, `QuickControlsDock.kt`):** ~120–160 LOC + ~80 LOC unit/Compose tests. Low-Medium complexity.

### Actionable Recommendations
1. **Confirm First Before Implementing:** Confirm whether the user is asking for this as a **new PcRemote feature** (since v1 does not have auto-keyboard popup yet) or experiencing an external Windows Touch Keyboard / prototype popup.
2. **Implement the Three-Mode Setting (`Disabled` / `Manual` / `Smart`) with `Disabled` or `Manual` (Hint-Only) as Safe Default:**
   * Keep **`Disabled`** zero-overhead (zero COM/UIA/`AXMode` impact, honoring `CONTEXT.md` §5.3).
   * In **`Manual`**, surface a non-intrusive `"Tap to type"` chip/highlight instead of seizing screen space with the IME, or keep explicit-only if maximum simplicity is preferred.
   * In **`Smart`**, gate every auto-popup on **(a) `click(x, y)` inside focused `Edit` bounds** OR **(b) `Ctrl+T`/`Ctrl+L`/browser-chrome `+` → `OmniboxViewViews`**, and **explicitly reject** focus shifts caused by clicking non-edit `Button` elements inside web content (eliminating ChatGPT hamburger open/close false positives).
3. **Also Consider Promoting `Ctrl+T` / `Ctrl+L` Accessibility on Android:** Currently `Ctrl+T` and `Ctrl+L` are inside `KeyboardSheet.kt` (`lines 149-150`), so the keyboard must already be open to tap them. Exposing a quick `"New Tab"` or `"Address Bar"` action (or `Smart` detection on `+` click) makes Case A effortless without needing `Smart` UIA if the user wants zero `AXMode` overhead.

---

## 10. Open Questions / Unverified Version-Dependent Details

1. **Brave Version & Native UIA Behavior:** Exact `ClassName` (`OmniboxViewViews`), `AutomationId`, and `AXMode` CPU impact when `IUIAutomation` touches `BraveSoftware/Brave-Browser` on the target Windows 10/11 TV PC (especially Chromium 138+ native UIA vs. older MSAA bridge) must be measured empirically via `chrome://accessibility` and Windows Task Manager / WPA during 4K video playback.
2. **ChatGPT Web UI Focus Variations:** Depending on viewport width (desktop sidebar vs. mobile-width overlay drawer) and OpenAI frontend updates, closing the ChatGPT sidebar may focus `button[aria-expanded]` or `#prompt-textarea` (often a ProseMirror `<div contenteditable="true">` rather than a native `<textarea>`). How Brave's UIA tree maps `#prompt-textarea` (`Edit` vs. `Document` with `IsEditable` / `ValuePattern`) should be inspected live on the target machine with Windows `Accessibility Insights` (`Inspect.exe`).
3. **Meaning of `Manual` vs. `Disabled`:** Product confirmation is needed on whether `Manual` means *"show subtle non-blocking hint pill to open keyboard"* (distinct from `Disabled`) or *"explicit `btn_keyboard` only"* (in which case 2 modes—`Smart` and `Manual`/`Disabled`—would avoid redundant states).
4. **Hardware Keyboard Co-existence:** If a physical wireless keyboard is also attached to the living-room PC, `Ctrl+T` pressed on the physical keyboard would trigger `Smart` auto-popup on the phone unless suppressed when physical keyboard activity occurred within the last few seconds.
