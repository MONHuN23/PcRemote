# Frontend Keyboard, Connection & UI (`docs/frontend/keyboard-and-ui.md`)

> **Planned Modules:** `KeyboardSheet.kt`, `ConnectionSheet.kt`, `RemoteViewModel.kt`, `Theme.kt` | **Milestones:** `M3.2`, `M3.5`, `M3.6`

---

## 1. Native Keyboard Overlay (`ui/keyboard/KeyboardSheet.kt`)

Reuses Android's native IME (Gboard / Samsung Keyboard) — **no custom soft keyboard layout**. Docks cleanly above the IME so part of the touchpad remains usable.

### Two Input Modes
1. **Smart Input Bar (Default):** Focused `OutlinedTextField` (`ImeAction.Send`) supporting Gboard swipe typing, autocorrect, emojis, and voice dictation. Tapping Send dispatches one atomic `text` message (+ optional `key: "enter"`).
2. **Live Keystroke Toggle:** Auto-correct-disabled sentinel buffer that immediately emits single-character `text` and `key: "backspace"` as typed.

### Automatic Opening (`focus` hint)
When the backend reports `{"type":"focus","text_input":true}` (a PC text field got focus after a click/key), `RemoteViewModel` opens the sheet and bumps `UiState.keyboardFocusRequest`, which makes `KeyboardSheet` re-focus its field and show the IME again. `text_input: false` closes the sheet only if it was opened this way; a sheet opened with the keyboard button is never closed by the PC. Hints are ignored while the connection or settings sheet is open.

### Special Keys & TV Browser Shortcut Strip
One-tap pills above the text bar:
* Navigation/editing: `Esc`, `Tab`, `Backspace` (hold-repeat), `Enter`, `←`, `↑`, `↓`, `→`.
* TV/Browser shortcuts: `Space` (play/pause), `F` (fullscreen), `Ctrl+L` (URL/search bar), `Ctrl+T` (new tab), `Ctrl+W` (close tab).

---

## 2. Connection & Settings Sheets (`ui/connection/ConnectionSheet.kt`)

* **Connection Sheet:** Lists UDP-discovered PCs (`< 1s` scan), manual `IP:Port` fallback field, conditional 4-digit PIN prompt (shown **only** when `auth_required == true` or close code `4001`), and clear status badges: `Connected`, `Reconnecting...`, `PIN Required`, `Disconnected`.
* **Minimal Settings Sheet:** Pointer Sensitivity slider (`0.5x..2.5x`, sends `config`), Scroll Speed slider (`0.5x..2.5x`), Natural Scrolling toggle, Haptic Feedback toggle, Reconnect / Switch PC button.

---

## 3. ViewModel & Theme

* **`RemoteViewModel.kt`:** Single source of truth exposing immutable `UiState` via `StateFlow`. Coordinates `RemoteTransport`, `UdpDiscoveryClient`, `SettingsStore`, and lifecycle pause/resume (suspends reconnect drain when screen locks, reconnects `< 1s` on unlock).
* **`Theme.kt`:** Low-glare OLED / dark-slate Material 3 palette tuned for dark living-room TV viewing.
