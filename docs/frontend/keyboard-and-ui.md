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

Tap the status in the header to open **Connect to PC**. Use **Reconnect** after another phone takes over. **Cancel** ends the attempts, **Disconnect** the connection. A discovery lock reports the advertised PIN policy. Only a challenge from the PC opens the masked field. Enter four ASCII digits, including any leading zero, and tap **Verify PIN**. Rescan retains the last results. An empty port uses 9876. Invalid ports block Connect.

### Connect to PC (M9.6)

The sheet follows [the M9 prototype](../mockups/pcremote-m9-interactive.html). From top to bottom:

* **The chosen PC's card:** name, address and status, **Disconnect** (only while connected) and **Reconnect**, and **Forget PC** when the address is saved. Once a home and a remote address are saved it also shows **Local / Tailscale**. A tap switches at once; nothing switches by itself. The PIN is entered in this card. The status says "Connected · Tailscale", and a name also shows the address behind it. A `RouteProblem` is shown as the status (`title`) with what to do (`help`).
* **Remote access** opens its own page (`RemoteAccess.kt`) with a Back arrow: the PC's Tailscale address and port, **Use IP** / **Use MagicDNS**, **Connect via Tailscale** and **Forget remote address**. Over Tailscale the Displays card replaces the setup buttons with a note when the PC sends `can_switch: false`.
* **Saved PCs:** only the saved addresses that are not in the card, each with its own **Forget PC**.
* **Nearby PCs** with Rescan, then **Manual connection** (the home address) and **Troubleshooting**, both closed at first.

**Forget PC (`ForgetPc.kt`)** asks first, also offline. The question names the PC, the route and `address:port`, so two PCs with the same name can't be mixed up. It says which other address stays saved and whether favorites go too. Cancel and Back change nothing. A failed delete puts the entry back and says so. What happens underneath: [networking.md](networking.md#forget-pc-m96).

![Prototype and app: Connect to PC connected, with both routes, offline](img/forget-pc-1.png)
![Prototype and app: the Forget question and Remote access](img/forget-pc-2.png)

*Different from the prototype:* Forget PC and Saved PCs are new, in the style of its Forget TV. There is no **Auto** route, **Wake-on-LAN** or **Open TCL TV**, because the app has no such feature. Local / Tailscale appears only when both are saved. The Remote access page also has a port field. The lists stay visible while connecting and entering a PIN, so another PC can be chosen. "No PIN" is part of the nearby PC's text.

### On the way to a PC (M9.7)

`ui/connection/ConnectionNotice.kt`. The same card stands on the pad and in **Connect to PC**: what the phone does, **Attempt n of 3** (or **Waiting for PC** / **Attempt n of 6** after restart), a continuously rotating spinner (`SpinningLoader`, graphics-layer rotation), a smooth indeterminate progress track (`IndeterminateProgressBar`, draw-phase Canvas), and **Cancel** (`AttemptCard`). Both animations read state outside composition so animation frames trigger zero recompositions and stay continuous across attempts. The header says it too, for example "Reconnecting · 2/3" or "PC restarting".

| State | Pad | Connect to PC |
|---|---|---|
| Dialing, automatic login, waiting | card with smooth spinner, indeterminate bar and **Cancel** | the card takes the place of the route choice and the buttons |
| Known PC shutdown / sleep / hibernate | **PC powered off** / **PC sleeping** / **PC hibernating** with **Reconnect** (no auto-retry) | matching status label and **Reconnect**, no error text |
| Known PC restart | **PC restarting** with waiting/reconnecting card and **Cancel** (then **Reconnect** if cancelled or timed out) | matching card with **Cancel**, then **Reconnect** |
| Three attempts failed | **PC unavailable**, **Retry**, **Switch PC**, and **Connect to new address** when the PC was found | the same in the PC's card. **Switch PC** scans and scrolls to the other PCs |
| Cancelled or disconnected | **Not connected**, **Reconnect**, **Switch PC** | **Reconnect** |

* The X of the sheet only closes the sheet. While an open panel shortens the pad, the pad has one line of text instead.
* After an acknowledged Restart, the [power notice](#power-menu-m712) keeps its words while the card waits and tries bounded reconnection; Cancel leaves the notice with **Reconnect**. After an acknowledged Shut down, Sleep, Hibernate, or manual Windows shutdown/sleep notification, auto-reconnect is suppressed and the notice offers **Reconnect** directly.
* In Settings, **Connect to PC** opens the sheet while the phone tries or waits for restart, so that Cancel is there.
* A PIN that the user typed keeps its own Cancel beside the field.

![Prototype and app: an attempt on the pad and in the sheet](img/attempts-1.png)
![App: PC unavailable, a new address, cancelled, restarting](img/attempts-2.png)

*Different from the prototype:* its "1 of 3" counts the steps of a demo ("Attempt 1", "Waiting for Wi-Fi", "Attempt 2") that always ends connected. The app counts real attempts and has the state after them. On the pad **Reconnect** connects at once instead of opening the sheet, which is what **Switch PC** is for.

### Two phones (M9.8)

The prototype has no screen for this, only "Connected elsewhere" for the old takeover. The new states use its components.

| State | Pad | Everything else |
|---|---|---|
| The other phone is in control | **The other phone is in control** · You can use the PC again after a short pause. With an open panel only the first line | the same layout, and what acts on the PC is dimmed |
| Taken over (`4002`) | **Not connected** · Another phone took control. **Reconnect** | the same sentence in **Connect to PC** |
| Two others are connected (`4003`) | **Two phones connected**, **Reconnect**, **Switch PC** | the same in **Connect to PC** |

* **The notice goes away by itself.** The header still says Connected. Panels, Back, Settings, favorites, the keyboard's draft, **Connect to PC** and **Disconnect** work all the time. A question that is open can only be cancelled.
* **How a button knows** (`ui/Turns.kt`): the shared buttons, rows and sliders read `LocalTurns` themselves, so a new one rests without further work. `OnThisPhone { … }` marks what only opens something on the phone.
* **A fresh touch is needed.** Whatever runs under a finger is keyed by `turns.lost`: pad gestures, Drag Lock, held keys and scroll buttons, sliders. It ends when the other phone takes control and does not go on afterwards.
* **Text.** Smart keeps the draft. If control is lost within a second after Send, the PC did not type it, and it comes back with "draft kept". Live starts again with an empty line.
* A text field that the other phone clicked opens no keyboard here.

![App: the other phone is in control, on the pad and with open panels](img/two-phones-1.png)
![App: landscape, small phone with large text, taken over, two others connected](img/two-phones-2.png)

**Settings** (in [Controls](#controls-panel-m84)) applies touchpad, gesture, keyboard and fullscreen preferences immediately. Its parts are Touchpad, Gestures, Keyboard, Video and displays, Connection, and Updates. **Keyboard shortcuts**, **Quick buttons**, **Browser controls**, and **App updates** are pages of their own with a Back arrow. **Auto Enter**, **Live typing preview** and **Media volume** are the same choices as in the Keyboard and Media panels. The two sliders save once, on release. **Keyboard shortcuts** keeps a local draft until Save. Cancel and Back discard edits. **Displays** also works with a single monitor. **Switch PC** opens the connection sheet. **Check for updates** opens **App updates** with installed/available versions, release notes, optional periodic checks, verified download, and native Android installation ([in-app-updates.md](in-app-updates.md)); when an unseen compatible update is available, a quiet dot appears on the top bar's **Controls** icon and an **Update available** row appears inside **Controls**.

---

## 3. ViewModel & Theme

### M9 UI work

Use the [interactive M9 prototype](../mockups/pcremote-m9-interactive.html) for new UI work. Follow the [browser comparison steps](../../IMPLEMENTATION_PLAN.md#m9) and reuse the components below. The screenshots document the shipped M8.9 baseline.

### Look (M8.9)

All panels follow [the approved prototype](../mockups/pcremote-m8-interactive.html) in sizes, colors and words. Shared parts live in `ui/Kit.kt` (`Entry`, `TileButton`, `Grid`, `SwitchRow`, `Segments`, `SelectField`, `OutlineCard`, `CategoryLabel`), `ui/Controls.kt`, `ui/Panel.kt` and `ui/Glyphs.kt`; use them before drawing a new button. Above a font scale of 1.3 grids get fewer columns and rows stack. `MockupMatchTest` opens every page in the real activity and renders it as `match-*.png`, to hold beside the prototype.

![Prototype and app: Controls, Windows, Displays, Apps](img/mockup-match-1.png)
![Prototype and app: Sleep timer, Settings](img/mockup-match-2.png)
![Prototype and app: Media, Keyboard, cursor, Favorites](img/mockup-match-3.png)

*The logos in these pictures come from the prototype. On the phone they come from the PC's program files.*

Not from the prototype: the TCL TV entry and its remote (their own milestone), "Phone time" instead of "PC time" under the timer's finish (it is worked out on the phone), and Cinema among the quick actions only when the PC has a profile of that name.

* **`RemoteViewModel.kt`:** Single source of truth exposing immutable `UiState` via `StateFlow`. Coordinates `RemoteTransport`, `UdpDiscoveryClient`, `SettingsStore`, and lifecycle pause/resume (suspends reconnect drain when screen locks, reconnects `< 1s` on unlock).
* **`Theme.kt`:** Low-glare OLED / dark-slate Material 3 palette tuned for dark living-room TV viewing.

### Media controls v2 (M7.11)

While connected in the foreground, the app polls the PC for media state: every 1.5 s while something plays or the Media panel is open, otherwise every 5 s. Opening the panel asks at once. An unchanged idle answer causes no redraw. On an older PC without media support the polling stops and the panel shows an update hint.

**Main screen** (`ui/touchpad/TouchpadScreen.kt`, `ui/media/QuickRow.kt`)
* The **quick row** under the pad has −15 s, play / pause, +15 s, fullscreen and **Jump to media** in one group. With more than one place to go, Jump has a second half with their number, which opens the [list](#jump-list-uimediajumplistkt) on the pad. The row wraps on very narrow screens and at large type.
* A short note on the pad says where the cursor went after a jump, and that the magnifier is on.
* The **last button** is a double click, or with **Settings → Quick buttons** the magnifier (**Zoom 2×**) or **Controls**, which only opens that panel. The magnifier sends Win+Plus and Win+Esc. The PC opens the Magnifier at 200 %. `UiState.zoomed` only remembers what the phone sent.
* With nothing playing the media parts disappear and the pad takes their place, with the last button in its corner.
* In a window lower than 480 dp the header is 48 dp, the quick row lies inside the pad and the Media panel opens beside it.

**Media panel** (`ui/media/MediaSheet.kt`)
* The first line shows the app and its state. With more than one place it is a button that opens the same list.
* `MediaPosition`: the timeline. Dragging shows the time under the finger and sends one relative `seek` on release, worked out from where the video is now (`RemoteViewModel.seekTo`). Without a known length it is not shown.
* Previous, −15 s, play / pause, +15 s and next follow the player's capabilities.
* **Jump to this tab** (or player) moves the cursor there. **Video** opens the video card on the pad (`VideoCard`): fullscreen and Windows Magnifier.
* `VolumeSection`: **Whole PC** (the volume keys) or only the playing app (a slider). The app's mute button needs `app_muted`, the PC's mute state needs `system_muted`. A tap shows the new state at once, and the PC is asked 0.4 s later.

### Controls panel (M8.4)

`ui/controls/ControlsSheet.kt`, `isControlsSheetOpen` / `controlsPage` / `fromControls` in `RemoteViewModel.kt`. The header's **Controls** button stands where Settings was. It is a `WorkPanel` like Displays, so the dock and the quick row make room and the pad above stays usable.

| Entry | Shown when | Opens |
|---|---|---|
| **Displays** | the PC lists its screens (also one) or the cursor is locked | the Displays card |
| **Quick actions: Cinema, Desktop** | `auth_ok.display_setup` is there (never over Tailscale); Cinema only with a profile of that name | the preview of the saved Desktop profile, or the profiles page with a hint if there is none. It changes nothing by itself |
| **Windows** | the PC can be controlled | the [Windows page](#windows-page-m89) |
| **Quick action: Good Night** | the PC's timer offers Sleep | the timer page with Sleep and 30 minutes filled in. It starts nothing by itself |
| **Active timer** | the PC's sleep timer runs, also on a locked PC. Offline it is what was last seen | countdown, Edit and Cancel timer |
| **Favorites** and **Apps** | `auth_ok.apps` is there (over Tailscale only if the owner allows it) | up to four tiles that act on the first tap, and the list of approved apps |
| **Power** (**Power & timer** when the PC has a timer) | `auth_ok` offered power actions (never over Tailscale) | the same rows as the header's Power menu, and the way to the sleep timer. Restart and Shut down ask first |
| **Connect to PC** | the PC can't be controlled: offline, locked or going off | the connection sheet |
| **Settings** | always | Settings |

* Displays and Settings opened from here have a Back arrow that returns. System Back does the same, then closes the panel. Close leaves everything.
* Opening it releases a held or locked drag once, like every panel. A `focus` hint does not open the keyboard over it.
* A display trial closes it, and Controls can't be opened until Keep / Revert is answered. The Power button, Media and Keyboard replace it.
* It stays open over a rotation and a lost connection. A TV entry comes with its own milestone; no empty section is shown before.

### Windows page (M8.9)

`ui/windows/`: `DeskLink` (`PcDesk.kt`) talks to the PC, `WindowsPanel.kt` is the page.

* **Foreground window** shows the app in front, its icon and its display. When the PC offers this feature the phone asks on opening the page or reconnecting, then every 2 s while the page remains open. Apps can also request a foreground check for placement.
* **Previous app**, **Show desktop** (Win+D) and **Move window left** / **right** are `key` messages and also work with older PCs. The moves are off with one screen.
* **Move active window to** has a button for each display; the one it is on is off. **Recover window from TV** moves the topmost window of the TV to the primary display. A display counts as the TV when "TV" is a word in its name or nickname.
* The card shows what the PC read back after a move, not what was asked for. After a lost answer the phone looks again and doesn't repeat the move.
* Without `auth_ok.windows` (older PC, Tailscale) only the four key buttons are there.
* Displays have their number in front, as in the Displays panel: **1 · Main** *(M9.1)*.

### Window list (M9.1)

`WindowListLink` (`ui/windows/WindowList.kt`) talks to the PC, `WindowGroups.kt` draws it. PC: [window-list.md](../backend/window-list.md).

![Prototype and app: Active and By display with titles](img/window-list-1.png)
![Prototype and app: partial list, unknown display](img/window-list-2.png)

* With `auth_ok.window_list: true` the Windows page has two views. **Active** is the page from before; the window in front also has its number. **By display** lists every open window under its display, in the order of the Displays panel. The chosen view outlives the page and the connection, but nothing else does.
* A row has the program's icon and name, its number if there are several, the title if the PC allows it, and the state. A minimized window says **Last display**. The window in front has a blue edge and **In front**.
* With **Manage individual windows** on, a row has an arrow and opens the [details](#window-details-m92). Otherwise it can't be tapped.
* **Never a claim that isn't certain.** A window whose display the PC can't tell stands under **Unknown display**. With `partial` an amber line says so, and a display without windows says **Incomplete** and **Could not read this display** instead of **No open windows**. The prototype shows this for the one display it simulates; the PC only knows that something is missing.
* The phone asks when the page opens, when **By display** is chosen, after **Refresh**, and 0.35 s after the set of displays changed. Never on a timer. Only the answer to the last question counts. `busy` is tried twice more, 0.7 s apart; a lost answer is said after 5 s.
* The list is gone when the page closes, the PC is locked, the app leaves the screen, the session ends or the owner changes a switch. It is never saved and stands in no message.
* With `window_list: false` the phone asks once after login, only to hear when the owner allows it. The page is as before until then, also with older PCs and over Tailscale.
* It takes no turn, so it also works while [another phone](#two-phones-m98) is in control.

### Window details (M9.2)

`WindowPick` (`ui/windows/WindowPick.kt`) holds the one chosen window and talks to the PC, `WindowDetails.kt` draws it. PC: [window-actions.md](../backend/window-actions.md).

![Prototype and app: Apps, details and picker](img/window-actions-1.png)
![Prototype and app: minimized; app: fullscreen, unknown display, moved](img/window-actions-2.png)

* The details show the window, its display and state, **Bring to front** and the other displays. Only what the PC offers for this window is there. With one display there is no move. A minimized window offers **Restore and move to**. **Window size** holds Minimize, Maximize and Restore as offered, and **Close window** asks first (M9.3). A fullscreen window says “Exit fullscreen on the PC to move or resize this window.”
* **Both panels, one selection.** From Windows and from Apps it is the same page. Back leads to where the user came from, at the same place in the list.
* **Never another window.** The choice ends after 30 s, when the window is gone, the PC is locked, the app leaves the screen, the session ends or the owner turns the switch off. Then it says so and offers to choose again.
* While one command runs, no other can be tapped. A lost answer is never sent again: the phone asks for this window once more and says that it can't tell.
* **Apps:** the row of a running app switches to it and never starts it. If it was closed in between, the phone says so. The button beside it shows how many windows there are: one opens the details, several a picker (`AppWindows`). If the PC can't tell, the page says so. An app that isn't running and the favorites are as before.
* With an older PC, over Tailscale or with the switch off, rows can't be tapped and Apps is as before.

### Sleep timer (M8.5)

`ui/timer/`: `TimerLink` (`PcTimer.kt`) talks to the PC, `TimerPanel.kt` is the page in Controls, `TimerText.kt` has the words and the limits. The header's Power menu leads there, too, while the PC allows the timer.

* **The PC owns the timer.** The phone shows only what `timer_state` says and never runs one of its own. The countdown uses `SystemClock.elapsedRealtime()`, which goes on while the phone sleeps. The time of day is an estimate.
* Sleep, Shut down or Hibernate (what the PC offers), 15 / 30 / 45 / 60 min or a custom number of seconds, minutes or hours up to 24 h. **Review timer** asks with the finish time and a warning about unsaved work. Edit replaces the running one after the same question.
* **Lost answer:** after 5 s the phone asks for the state (`timer_get`). It never sends the command again.
* **Offline** the card says "Last seen" and has no buttons. A new connection asks the PC first.
* In the last minute a short message appears. When the PC begins, the Power notice takes over (`PowerStage`, with **Hibernating** as its own). If the PC is still there, the remote comes back and says why.
* While a timer runs, Sleep, Restart and Shut down answer "Cancel it first". Lock works.
* A PC that has the timer turned off gets a page that says where to turn it on. A PC from before M8.5 shows nothing new.

### Apps and favorites (M8.6)

`ui/apps/`: `AppsLink` (`PcApps.kt`) talks to the PC, `AppsPanel.kt` has the favorite tiles and the pages **Apps** and **Favorites** in Controls.

* **Icons (M8.9):** each app shows its program's own icon (`AppPictures.kt`, `AppIcon.kt`). The phone asks for a picture once per key, two at a time, and keeps it in memory. One that couldn't be asked for or didn't come is asked for again when it is needed again, three times at most (M9.1). Until it arrives, and with older PCs, a simple icon stands in. A green dot marks a running app.
* **Destination display (M8.9, exact since M9.2):** the chosen display goes along with the launch, and the PC moves exactly the window it brought forward. The chooser is only there with **Manage individual windows** on and more than one display.
* **The PC owns the list.** The phone gets a name and an icon for each approved app and sends back only its ID. There is no file picker and nothing to set up on the phone.
* On home Wi-Fi, an approved favorite with window access requests its current windows. One controllable window opens [details](#window-details-m92) directly. Several show the picker. Back retraces these pages to Controls. A complete empty result can launch a closed app. A stale running badge, cancellation, refusal or partial result cannot trigger a launch. Peers without window actions use the existing app route. The Apps list keeps its own launch and switch behavior.
* Up to four favorites for each PC, saved by the PC's name (`AppSettings.favorites`), so home and Tailscale share them. One that this route doesn't offer is hidden and keeps its place; one that the PC removed is gone.
* While the PC works on one, no other can be tapped. The result stands in the panel until the next tap.
* **Lost answer:** after 15 s, or when the connection drops, the phone says that it can't tell. It asks only for the list (`apps_get`) and never sends the launch again.
* A PC that doesn't allow it gets a page that says where to turn it on. A PC from before M8.6 shows nothing new.

### Browser shortcuts

Tap **More** on the touchpad with a supported browser focused. Back returns to the pad. Navigation row and overlay retain the three customizable buttons. Saved `PANEL` settings now show **More button only** alongside the usual Back and Forward. Turning browser controls off still hides them. Controls home has no duplicate browser entry.

### Power menu (M7.12)

`ui/power/PowerMenu.kt`, `PowerUiState` in `RemoteViewModel.kt`. The header (`TopStatusBar.kt`) shows only icons, so the PC's name has room. **Power** is at the right end while the PC offers at least one action in `auth_ok`.

* The menu lists what the PC offers: **Lock**, **Sleep**, **Restart**, **Shut down**. The last two ask first. A tap beside it, Back, or another panel closes it.
* After an acknowledged command (or a manual Windows shutdown/sleep notification from the PC), a notice (`PowerStage`) takes the place of the touchpad's content, and the dock is off. "Shutting down" becomes "PC powered off", and "Going to sleep" becomes "PC sleeping", only after the PC acknowledges it and the connection ends. An unacknowledged drop reconnects normally instead of assuming the PC powered off. If the PC stays connected after 60 s (or Windows reports a cancelled shutdown), the remote comes back with a message.
* **Locked** also appears when the PC gets locked in another way (`lock_state`), and goes away when someone signs in.
* Shut down, Sleep and Hibernate suppress automatic reconnection; tap **Reconnect** once the PC is awake or powered back on. Restart enters a brief waiting state (`PC restarting`) followed by bounded gentle reconnection attempts (`1..6`) with immediate **Cancel**, falling back to manual **Reconnect** if Windows is still waiting for sign-in.

### Jump list (`ui/media/JumpList.kt`)

The same list opens on the pad and in the Media panel. Tapping a row makes it the controlled player and moves the cursor there. The frame button at its end also makes the video fullscreen, for tabs and since M7.11 for players too. `MediaUiState.jumpRows()` puts both kinds in one list.

* Without a pin the PC follows the player on the cursor's display. A pinned player stays until it closes or **Auto** is tapped, which the list shows only while something is pinned. The Jump button goes to the pinned player, else to the automatic target.
* **Browser tabs with sound** come from `list_tabs` when the list opens or when players, titles or observed fullscreen state change. Automatic requests run in the foreground at least 10 s apart. The list waits up to 4 s. The latest answer replaces the old rows. Losing tab support clears them. A session matching a listed tab appears once. If fullscreen hides tabs, exit fullscreen to check again.
* `RemoteViewModel.jumpToTab` drops a pin on another app, because the playback buttons should follow to the tab. After the PC's answer it asks for the media state once more after 0.4 s, when the browser has moved its session to that tab.
* A PC without M7.9 gets the list with only the players.
* If Windows cannot locate a player's window, make its tab visible and try again.

Turn on **Settings → Focus video for fullscreen** to bring the selected video window forward before sending F or Esc. With two or more playing or paused sources, supported PCs already target the selected player. Otherwise the shortcut goes to the focused app when the setting is off.

### Touchpad zoom

Spread or pinch two fingers on the touchpad to zoom the focused browser page using Ctrl+Plus or Ctrl+Minus. Resting one finger and moving the other towards or away from it zooms too. Slide both fingers together to scroll. The gesture keeps its selected mode until the fingers lift.

![Media card on the main screen](img/media-card.png)

### Displays Card (`ui/display/DisplaySheet.kt`, M5.2)
On connect `RemoteViewModel` sends `get_displays` once and keeps the reply in `UiState.displays` (`DisplayUiState`). Once the list has arrived a **Displays** chip appears in the top bar, also with one active screen so that Extend all stays in reach (lock icon + the locked display's name while locked); Settings > **Displays** opens the card too. The card (bottom-aligned, exclusive with the keyboard and media cards; `focus` hints don't open the keyboard while it is open) re-sends `get_displays`, shows a small map of the desktop layout (tap = Jump; the cursor's display filled, the locked one outlined) and one row per display (name, resolution, Hz, scale, "cursor here" / "main display") with **Jump** (`focus_display {id, lock: <keep if same display>, jump: true}`) and a **Lock** toggle (`{id, lock: true, jump: false}` / `{id: null, lock: false, jump: false}`). Jumping to another display releases a lock. The lock is forgotten on disconnect (the PC drops it too). An older PC (`UNKNOWN_TYPE`) hides the chip and shows "Update PcRemote on the PC" in the card. Wire: [CONTEXT.md](../../CONTEXT.md) §6.4 items 11-12, §6.5 item 6.

**Display setup (M5.3):** under the rows, **Extend all**, **Only <selected>**, **Make primary** and **Disconnect from desktop** send `set_display_config` (the last one is `disable`). The PC undoes a change itself after 15 s, on disconnect and on takeover.

**Keep / Revert (`DisplayTrialDialog.kt`, M8.2):** on `display_change_pending` a modal question covers everything, including the keyboard, Settings and Power. It shows the new layout and counts down from `remaining_ms` (`seconds` from older PCs) on the phone's monotonic clock, so a late frame or rotation doesn't stretch it. Back means Revert. Tapping outside does nothing. At zero, or after a tap, both buttons are off and the question stays until the PC says how it ended. If nothing comes for 30 s (45 s for the change itself), the phone says that the layout is unverified and asks for the list.

**What the card says afterwards (M8.2):** `displayResultHint(result, detail, action)` is the short line, `displayNote` the lasting box (`temporary`, `not_restored`, `unverified`) with Win+P and Windows display settings as the way out and **Refresh display list**. While the layout is unverified the card shows no list to pick from. An Extend all that changed nothing says that a connected screen can still be off. The setup buttons are off while a change is on its way.

**Displays that are off and profiles (M8.7):** only with `auth_ok.display_setup`. `DisplaySetupLink` (`DisplaySetup.kt`) asks for `display_setup` when the card opens and after a change, never on a timer, and keeps the answer in `UiState.displaySetup`.

* **Connected · outside desktop** lists displays that are off. **Enable** turns on that one alone. A display that Windows can't add, or can't tell from another, says why and has no button.
* **Display profiles** (`ProfilesSheet.kt`) is a page of the same card (`DisplayPage`); Back returns to the displays. It has the primary display of the current layout, a map, and the PC's profiles. A tap opens the preview (`ProfileDialogs.kt`): map, default primary display, what is on and off. Only **Try layout** sends the change. The pencil changes the name, the default primary display or, with **Use the current layout**, the whole profile. All displays can't be deleted.
* Every change names the `revision` that the user was looking at. On `stale` the phone loads the list again and repeats nothing. A lost answer (15 s) leads to another look, too.
* The Keep / Revert question adds when Windows chose other sizes or positions, and when Keep also changes a profile's default.
* While a layout is unverified or didn't come back, the card returns to its first page, which has the way out.

**Window recovery (M8.1):** **Window controls** at the end of the card opens the [Windows page](#windows-page-m89). Its **Move window left** / **right** are the same Win+Shift+arrow `key` messages as the pinnable shortcuts. **Previous app** (Alt+Tab) and both moves are in PC edit and Settings > Keyboard shortcuts; they are single taps, never repeat, and are not in the five defaults. They act on whatever window is in front on the PC, so no message claims where it went.

**Cursor on the map (M8.9).** Show map and Hide map work with one or more active displays. While the card is open the PC reports the cursor position and an arrow moves on the map in real time (`DisplayMap.kt`). "Cursor here" and the selected card follow it, too.

For displays that support nicknames (M5.4), tap the row's pencil or long-press its rectangle on the map. Enter up to 32 characters and tap **Save** or the keyboard's **Done** action. **Use monitor name** clears the nickname. Nicknames appear on the card, map and locked-display chip. The row also shows the monitor's original name. The PC stores nicknames for all phones that connect. Older PCs leave the pencil hidden.

*Rendered by `MediaScreenshotTest` (Robolectric native graphics; written to `app/build/reports/tests/screenshots/`).*

### Contextual sliders

Opening Displays defaults to the cursor monitor. Tap a card to select it in place. The map and Jump button select and move the cursor. Each supported monitor has its brightness slider inside its card. Media shows either the PC volume buttons or the playing app's slider. The sliders share `LineSlider` and `PercentDrag`, keyed by target, with local drag state, at most one interim send every 100 ms and an unconditional final send on release.

## Reach and accessibility

The full-width **Typed here** surface is the native Live editor. Its decoration draws the local preview and scrolls to the newest composing text. The editor keeps receiving IME events while its underlying buffer and caret stay out of sight. Tapping the surface reopens the IME. When hidden, the editor announces “Live typing · preview hidden” and exposes an empty text value.

Media and Displays use content-sized bottom cards capped at 74% of the available height (Media opens beside the pad in low windows). Close stays above the scrollable body. The cap reserves space for the exposed pad even with six monitors. In short windows the layout map starts collapsed. Displays opens at the top and keeps the scroll position during PC updates.

Three or more monitors, duplicate names or long labels use corresponding numbers on the proportional map and rows. Names, cursor/lock/primary state and technical details occupy separate lines. Each row has dedicated actions that target the monitor ID. The top bar gives connection and lock status priority over the hostname and compacts Media to a labeled icon when space is tight.

System Back releases an active drag first. Dialogs and the native IME handle their own dismissal. With those closed, Back uses the card’s existing Close action, including the keyboard’s manual reopen cooldown.
