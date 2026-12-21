# Frontend Keyboard, Connection & UI (`docs/frontend/keyboard-and-ui.md`)

> **Planned Modules:** `KeyboardSheet.kt`, `ConnectionSheet.kt`, `RemoteViewModel.kt`, `Theme.kt` | **Milestones:** `M3.2`, `M3.5`, `M3.6`

---

## 1. Native Keyboard Overlay (`ui/keyboard/KeyboardSheet.kt`)

Reuses Android's native IME (Gboard / Samsung Keyboard) — **no custom soft keyboard layout**. Docks cleanly above the IME so part of the touchpad remains usable.

### Two Input Modes
Compose keeps a local draft for swipe, prediction and dictation. **Send** queues text and optionally Enter (on by default). A rejected chunk leaves the unsent suffix in the field. If only Enter failed, tap Send with an empty draft and Enter enabled. Automatic focus loss preserves a draft. Switching PCs discards it.

**Live** sends ordinary typing immediately and waits for composing text to commit. **Typed here** estimates the last 128 code points locally. It cannot track the PC document or caret. Hide clears and disables the preview for this sheet.

**PC edit** sends Copy, Paste, Cut or Undo to the focused PC app. **Phone → PC** and **PC → phone** replace the destination clipboard once. Wait for the source app to finish copying. Transfer requires Allow text transfer on Windows and reconnecting with a PIN. Use trusted Wi-Fi and avoid sensitive text. The link is unencrypted.

### Automatic Opening (`focus` hint, Auto Keyboard modes, M5.1)
Settings > **Auto Keyboard** has three chips, saved in `SettingsStore` (`keyboard_popup_mode`, default **Smart**) and sent to the PC in every `config` message (`ConfigMessage.keyboardPopupMode`):
* **Off** (`DISABLED`): `focus` messages are ignored; the PC stops its UI Automation queries.
* **Manual** (`MANUAL`): the sheet never opens by itself; while a PC text field is focused, the dock's **Keyboard** button shows a small dot (`UiState.showKeyboardHint`, tag `keyboard_hint_badge`).
* **Smart** (`SMART`): `{"type":"focus","text_input":true,"intent":"open"}` (you clicked into the field, or sent `Ctrl+T` / `Ctrl+L`) opens the sheet and bumps `UiState.keyboardFocusRequest`, which makes `KeyboardSheet` re-focus its field and show the IME again. `intent: "hint"` (a page script moved focus, e.g. the ChatGPT sidebar button in Brave) only shows the dot. A missing `intent` (PC older than M5.1) counts as `"open"`; an unknown value as a hint.

After the user closes the sheet (close button, Keyboard button, or opening the media sheet) it does not reopen by itself for `KEYBOARD_REOPEN_COOLDOWN_MS` = 1.5 s. `text_input: false` clears the dot and closes the sheet only if it was opened by a `focus` message and has no protected draft; a sheet opened with the Keyboard button is never closed by the PC. Opening is skipped while the connection, settings or media sheet is open (the dot still shows).

### Special Keys & TV Browser Shortcut Strip
One-tap pills above the text bar:
* Navigation/editing: `Esc`, `Tab`, `Backspace`, `Enter`, `←`, `↑`, `↓`, `→`. `Backspace` and the arrows **auto-repeat while held** (first press at 350 ms, then every 50 ms). A quick tap fires on lift. A horizontal swipe cancels the key. TalkBack activation sends one press.
* TV/Browser shortcuts: `Space` (play/pause), `F` (fullscreen), `Ctrl+L` (URL/search bar), `Ctrl+T` (new tab), `Ctrl+W` (close tab).

---

## 2. Connection & Settings Sheets (`ui/connection/ConnectionSheet.kt`)

* **Connection Sheet:** Lists UDP-discovered PCs, manual `IP:Port` fallback field, conditional 4-digit PIN prompt (shown **only** when `auth_required == true` or close code `4001`), and clear status badges: `Connected`, `Reconnecting...`, `PIN Required`, `Disconnected`.
* **Minimal Settings Sheet** (scrollable): Pointer Sensitivity slider (`0.5x..2.5x`, sends `config`), Scroll Speed slider (`0.5x..2.5x`), Natural Scrolling toggle, Double tap to lock drag, Haptic Feedback toggle, Auto Keyboard chips (Off / Manual / Smart, sends `config`), Reconnect / Switch PC button.

---

## 3. ViewModel & Theme

* **`RemoteViewModel.kt`:** Single source of truth exposing immutable `UiState` via `StateFlow`. Coordinates `RemoteTransport`, `UdpDiscoveryClient`, `SettingsStore`, and lifecycle pause/resume (suspends reconnect drain when screen locks, reconnects `< 1s` on unlock).
* **`Theme.kt`:** Low-glare OLED / dark-slate Material 3 palette tuned for dark living-room TV viewing.

### Media Card (`ui/media/MediaSheet.kt`)
The **Media** pill in the top bar toggles `MediaSheet` (bottom-aligned like the keyboard sheet; opening one closes the other, and `focus` hints are ignored while it is open). While it is open and connected, `RemoteViewModel` polls `media_session` `query` every 1.5 s and stores the reply in `UiState.media` (`MediaUiState`). The card shows the target session's app, status, title, artist and a progress bar (the position advances locally between polls via `mediaPositionNow`), and buttons **Previous / -15s / Play-Pause / +15s / Next** (each disabled when the session lacks the capability) plus system **Vol - / Mute / Vol +** (`media` messages). With several sessions, chips let the user pin one (`selectMediaSession`); **Auto** follows the PC's pick. Commands always name the shown session, so they never hit a different app. An older PC that answers `UNKNOWN_TYPE` shows "Update PcRemote on the PC" instead of an error banner.

![Media card on the main screen](img/media-card.png)

### Displays Card (`ui/display/DisplaySheet.kt`, M5.2)
On connect `RemoteViewModel` sends `get_displays` once and keeps the reply in `UiState.displays` (`DisplayUiState`). With 2+ displays a **Displays** chip appears in the top bar (lock icon + the locked display's name while locked); Settings > Displays > **Choose** opens the card too. The card (bottom-aligned, exclusive with the keyboard and media cards; `focus` hints don't open the keyboard while it is open) re-sends `get_displays`, shows a small map of the desktop layout (tap = Jump; the cursor's display filled, the locked one outlined) and one row per display (name, resolution, Hz, scale, "cursor here" / "main display") with **Jump** (`focus_display {id, lock: <keep if same display>, jump: true}`) and a **Lock** toggle (`{id, lock: true, jump: false}` / `{id: null, lock: false, jump: false}`). Jumping to another display releases a lock. The lock is forgotten on disconnect (the PC drops it too). An older PC (`UNKNOWN_TYPE`) hides the chip and shows "Update PcRemote on the PC" in the card. Wire: [CONTEXT.md](../../CONTEXT.md) §6.4 items 11-12, §6.5 item 6.

For displays that support nicknames (M5.4), tap the row's pencil or long-press its rectangle on the map. Enter up to 32 characters and tap **Save** or the keyboard's **Done** action. **Use monitor name** clears the nickname. Nicknames appear on the card, map and locked-display chip. The row also shows the monitor's original name. The PC stores nicknames for all phones that connect. Older PCs leave the pencil hidden.

*Rendered by `MediaScreenshotTest` (Robolectric native graphics; written to `app/build/reports/tests/screenshots/`).*
