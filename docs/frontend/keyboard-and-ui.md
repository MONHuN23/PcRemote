# Frontend Keyboard, Connection & UI (`docs/frontend/keyboard-and-ui.md`)

> **Modules:** `KeyboardSheet.kt`, `ConnectionSheet.kt`, `RemoteViewModel.kt`, `Theme.kt` | **Milestones:** `M3.2`, `M3.5`, `M3.6`

---

## 1. Native Keyboard Overlay (`ui/keyboard/KeyboardSheet.kt`)

Reuses Android's native IME (Gboard / Samsung Keyboard) — **no custom soft keyboard layout**. Docks cleanly above the IME so part of the touchpad remains usable.

### Two Input Modes
Smart keeps a local draft for swipe, prediction and dictation. **Send** queues text and optionally Enter (on by default). A rejected chunk leaves the unsent suffix in the field. If only Enter failed, tap Send with an empty draft and Enter enabled. Automatic focus loss preserves a draft. Switching PCs discards it. The draft, the mode and the Enter choice survive rotation.

**Live** sends ordinary typing immediately and waits for composing text to commit. **Typed here** estimates the last 128 code points locally. It cannot track the PC document or caret. Hide clears the preview. Show resumes it for subsequent typing. While hidden, the field asks for a password keyboard, so the keyboard app shouldn't suggest or learn the text. An unfinished word is sent once before the switch.

**PC edit** sends Copy, Paste, Cut or Undo to the focused PC app. **Phone → PC** and **PC → phone** replace the destination clipboard once. Wait for the source app to finish copying. If the app can't get window focus within 2 s, it says so instead of doing nothing. Transfer requires Allow text transfer on Windows and reconnecting with a PIN. Use trusted Wi-Fi and avoid sensitive text. The link is unencrypted.

### Automatic Opening (`focus` hint, Auto Keyboard modes, M5.1)
Settings > **Auto keyboard** has three choices. The app saves the choice in `SettingsStore` (`keyboard_popup_mode`, default **Smart**) and sends it to the PC in every `config` message (`ConfigMessage.keyboardPopupMode`).
* **Off** (`DISABLED`): `focus` messages are ignored; the PC stops its UI Automation queries.
* **Manual** (`MANUAL`): the sheet never opens by itself; while a PC text field is focused, the dock's **Keyboard** button shows a small dot (`UiState.showKeyboardHint`, tag `keyboard_hint_badge`).
* **Smart** (`SMART`): `{"type":"focus","text_input":true,"intent":"open"}` (you clicked into the field, or sent `Ctrl+T` / `Ctrl+L`) opens the sheet and bumps `UiState.keyboardFocusRequest`, which makes `KeyboardSheet` re-focus its field and show the IME again. `intent: "hint"` (a page script moved focus, e.g. the ChatGPT sidebar button in Brave) only shows the dot. A missing `intent` (PC older than M5.1) counts as `"open"`; an unknown value as a hint.

After the user closes the sheet (close button, Keyboard button, or opening the media sheet) it does not reopen by itself for `KEYBOARD_REOPEN_COOLDOWN_MS` = 1.5 s. `text_input: false` clears the dot and closes the sheet only if it was opened by a `focus` message and has no protected draft; a sheet opened with the Keyboard button is never closed by the PC. Opening is skipped while the connection, settings or media sheet is open (the dot still shows).

### Keyboard shortcuts

**PC edit** stays at the start of the row in Smart and Live. The default order is **←, →, Copy, Select all, Esc**. The row measures labels at the current font scale and shows as many whole 48 dp targets as fit. PC edit also contains every shortcut, including Enter and the browser keys, with one-shot clipboard transfers in their own section.

**Settings → Keyboard shortcuts** lets you add, remove or move up to five keys, restore defaults and save. Both modes use one ordered DataStore preference. An absent preference loads the defaults, while a saved empty list leaves just PC edit. The menu, settings and row use the same fixed shortcut definitions and existing atomic key messages.

A pinned arrow or Backspace repeats after 350 ms and then every 50 ms. A quick tap fires on lift, a swipe cancels, and semantic activation sends one press. Copy preserves the Live estimate. Select all clears it. Both preserve the Smart draft.

---

## 2. Connection & Settings Sheets (`ui/connection/ConnectionSheet.kt`)

Tap the status in the header to open **Connect to PC**. Use **Reconnect** after another phone takes over. **Disconnect** stops automatic retries. A discovery lock reports the advertised PIN policy. Only a challenge from the PC opens the masked field. Enter four ASCII digits, including any leading zero, and tap **Verify PIN**. Rescan retains the last results. An empty port uses 9876. Invalid ports block Connect.

**Settings** applies touchpad, gesture, keyboard and fullscreen preferences immediately. The two sliders save once, on release. **Keyboard shortcuts** keeps a local draft until Save. Cancel and Back discard edits. **Displays** also works with a single monitor. **Switch PC** opens the connection sheet.

---

## 3. ViewModel & Theme

* **`RemoteViewModel.kt`:** Single source of truth exposing immutable `UiState` via `StateFlow`. Coordinates `RemoteTransport`, `UdpDiscoveryClient`, `SettingsStore`, and lifecycle pause/resume (suspends reconnect drain when screen locks, reconnects `< 1s` on unlock).
* **`Theme.kt`:** Low-glare OLED / dark-slate Material 3 palette tuned for dark living-room TV viewing.

### Media Card (`ui/media/MediaSheet.kt`)
While connected in the foreground, the app polls the PC for media state: every 1.5 s while something plays or the Media card is open, otherwise every 5 s. Opening the card asks at once. An unchanged idle answer causes no redraw. A playing or paused session shows **−15s**, **Play/Pause**, **+15s**, **Fullscreen** and **Jump to Media** in the group at the left below the pad. When Drag Lock is enabled, **Double click** has its own button on the right. The controls hide when another panel opens or the phone disconnects.

One fullscreen button sits beside playback. It switches between **Enter fullscreen** and **Exit fullscreen** as the PC reports the state of the video window. It shows **Toggle fullscreen** when the state is unknown. The Media card keeps both fullscreen actions in the Video menu and previous and next in the playback row.

Turn on **Settings → Focus video for fullscreen** to bring the selected video window forward before sending F or Esc. With two or more playing or paused sources, supported PCs already target the selected player. Otherwise the shortcut goes to the focused app when the setting is off. Targeting requires an updated Windows backend and a uniquely matching browser window with the video tab selected. The cursor stays where it is.

The **Media** button opens the full card with the app, title, playback progress, previous and next, volume and the Video menu. Buttons follow the active player's capabilities. With several sessions, select one in the card or choose **Auto** to follow the PC's pick. Both sets of controls send commands to the selected session. On an older PC without media support, the app stops polling and the card shows an update hint.

Under **Auto**, a supported PC with several active players resolves the target on the cursor’s display at command time. Pin a player to keep targeting it until it closes or you choose Auto. **Jump to Media** moves the cursor to the chosen player’s display and leaves that pin alone. Tapping it goes to the automatic target. If Windows cannot locate the window, make the playing tab visible and try again.

### Jump list (`ui/media/JumpPicker.kt`, M7.9)

An arrow beside **Jump to Media** opens the list of places to go. It shows with two or more playing or paused sources, or when the PC reports `can_list_tabs` (`MediaUiState.hasJumpChoice`). Both the touchpad row and the Media panel use the same `JumpToMedia`.

* **Browser tabs with sound** — asked for with `list_tabs` each time the list opens, never while polling. While waiting it shows "Looking for playing tabs…", for at most 4 s. Tapping a row jumps to the tab. The frame button at its end also makes the video fullscreen. A row shows the title (without " - YouTube"), browser and display, a crossed-out speaker for a tab muted in the browser, and **Background tab** or **Cursor display**. "Some tabs could not be checked." means that the PC knows it may have missed one.
* **Other players** — the media sessions whose title matches none of the listed tabs: Spotify, or a paused browser video.
* The list sits on top of its button and grows upwards (`AbovePosition`), so rows don't hop below the finger when the answer arrives.
* `RemoteViewModel.jumpToTab` drops a pin on another app, because the playback buttons should follow to the tab. After the PC's answer it asks for the media state once more after 0.4 s, when the browser has moved its session to that tab.
* A PC without M7.9 gets the same list with only the players, without section headings.

### Touchpad zoom

Spread or pinch two fingers on the touchpad to zoom the focused browser page using Ctrl+Plus or Ctrl+Minus. Resting one finger and moving the other towards or away from it zooms too. Slide both fingers together to scroll. The gesture keeps its selected mode until the fingers lift.

![Media card on the main screen](img/media-card.png)

### Displays Card (`ui/display/DisplaySheet.kt`, M5.2)
On connect `RemoteViewModel` sends `get_displays` once and keeps the reply in `UiState.displays` (`DisplayUiState`). With 2+ displays a **Displays** chip appears in the top bar (lock icon + the locked display's name while locked); Settings > **Displays** opens the card too. The card (bottom-aligned, exclusive with the keyboard and media cards; `focus` hints don't open the keyboard while it is open) re-sends `get_displays`, shows a small map of the desktop layout (tap = Jump; the cursor's display filled, the locked one outlined) and one row per display (name, resolution, Hz, scale, "cursor here" / "main display") with **Jump** (`focus_display {id, lock: <keep if same display>, jump: true}`) and a **Lock** toggle (`{id, lock: true, jump: false}` / `{id: null, lock: false, jump: false}`). Jumping to another display releases a lock. The lock is forgotten on disconnect (the PC drops it too). An older PC (`UNKNOWN_TYPE`) hides the chip and shows "Update PcRemote on the PC" in the card. Wire: [CONTEXT.md](../../CONTEXT.md) §6.4 items 11-12, §6.5 item 6.

**Display setup (M5.3):** under the rows, **Extend all**, **Only <selected>**, **Make primary** and **Turn off** send `set_display_config`. On `display_change_pending` the card opens by itself with a Keep / Revert countdown (`DisplayUiState.pendingRevertSeconds`); Keep/Revert send `confirm_display_change`. The PC undoes the change itself after 15 s, on disconnect and on takeover.

For displays that support nicknames (M5.4), tap the row's pencil or long-press its rectangle on the map. Enter up to 32 characters and tap **Save** or the keyboard's **Done** action. **Use monitor name** clears the nickname. Nicknames appear on the card, map and locked-display chip. The row also shows the monitor's original name. The PC stores nicknames for all phones that connect. Older PCs leave the pencil hidden.

*Rendered by `MediaScreenshotTest` (Robolectric native graphics; written to `app/build/reports/tests/screenshots/`).*

### Contextual sliders

Opening Displays defaults to the cursor monitor. Tap a card to select it in place. The map and Jump button select and move the cursor. Each supported monitor has its brightness slider inside its card. Media shows the selected app's volume above PC volume when reported. Both use `PercentSlider`, keyed by target, with local drag state, at most one interim send every 100 ms and an unconditional final send on release.

## Reach and accessibility

The full-width **Typed here** surface is the native Live editor. Its decoration draws the local preview and scrolls to the newest composing text. The editor keeps receiving IME events while its underlying buffer and caret stay out of sight. Tapping the surface reopens the IME. When hidden, the editor announces “Live typing · preview hidden” and exposes an empty text value.

Media and Displays use content-sized bottom cards capped at 74% of the available height. Close stays above the scrollable body. The cap reserves space for the exposed pad even with six monitors. In short windows the layout map starts collapsed. Displays opens at the top and keeps the scroll position during PC updates.

Three or more monitors, duplicate names or long labels use corresponding numbers on the proportional map and rows. Names, cursor/lock/primary state and technical details occupy separate lines. Each row has dedicated actions that target the monitor ID. The top bar gives connection and lock status priority over the hostname and compacts Media to a labeled icon when space is tight.

System Back releases an active drag first. Dialogs and the native IME handle their own dismissal. With those closed, Back uses the card’s existing Close action, including the keyboard’s manual reopen cooldown.
