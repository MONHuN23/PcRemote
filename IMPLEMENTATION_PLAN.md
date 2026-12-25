# PcRemote implementation plan

**Single roadmap · v0.2.0 baseline.** Read [AGENTS.md](AGENTS.md) for engineering constraints and [CONTEXT.md](CONTEXT.md) §6 for the v1 protocol. Update this plan and §10 after each milestone. Earlier plans and audit details remain in Git at `423727b`.

**Next work** — Physical phone, PC and TV acceptance, now including [M7.10](#m710--fullscreen-in-any-web-player), fullscreen in any web player, [M7.11](#m711--media-controls-v2), the new media controls, and [M7.12](#m712--power-button), the Power button.

## Completed baseline

- [x] Windows input, DPI-aware movement, fractional scrolling, atomic shortcuts, discovery, optional PIN, tray, desktop settings and dry-run mode.
- [x] Android touchpad, two-row dock, native keyboard, reconnect, Smart/Manual/Off focus behavior, media controls, display jump, cursor confinement and display nicknames.
- [x] **M5.3 guarded display switching** (2026-12-22) — `set_display_config` (only / extend_all / set_primary / disable) with 15 s auto-revert, `confirm_display_change`, Keep / Revert card. Mocked tests only; real-PC round trip (TV awake, interactive session) is still open. Details: [display.md](docs/backend/display.md#display-switching-with-auto-revert-m53).

### A. Input and session safety

- [x] Track accepted mouse events, retry outstanding releases once and retain failures for cleanup before the next session. Cover abort, takeover and stop. Windows can still block input into elevated windows.
- [x] Save host, port and PIN together after authentication. Clear the PIN on no-PIN success. Bind delayed actions to the session, cancel on replacement and suppress success feedback after rejected sends.

### B. Drag Lock (M7.1)

- [x] Fresh setups enable **Double tap to lock drag**. Existing saved PCs retain classic instant clicks. Long press still releases on lift. Keep **Double click** available when unlocked in lock mode.
- [x] Wait 250 ms after a tap. A nearby second tap within 6 mm picks up without a click. Motion of 1.5 mm or a 320 ms hold can engage on the second contact. Show **Dragging · tap to drop** through lifts. Cancel safely on extra fingers, Back, overlays, background or session loss.
- [x] Regression trace — double tap, reposition over three strokes with a pause over five seconds, then tap to drop. Expect one down, movement only during strokes, one up and zero clicks.

### C. Keyboard and accessibility

- [x] Live sends ordinary input immediately and waits for IME composition to commit. **Typed here** shows up to 128 local code points. Hide clears it. Smart Send retains the unsent suffix and lets the user retry Enter alone.
- [x] Pin **PC edit** before the scrolling keys. Copy, Paste, Cut and Undo send Ctrl+C/V/X/Z to the focused app. Keep the draft and IME. Swipes send no key. Tap on lift or repeat after 350 ms every 50 ms. Dock repeats remain immediate with 300/80 ms timing.
- [x] Preserve semantic activation, 48 dp targets, narrow layouts and a reachable Close, Send and PC edit.

### D. Explicit clipboard transfer

- [x] **Phone → PC** and **PC → phone** replace the destination clipboard once. Confirm only after success. No automatic reads, sync, history, rich content or paste. Require PC opt-in and actual PIN authentication. The LAN connection is unencrypted.
- [x] Follow §6.3–6.5 for capability, IDs, validation and replies. Keep one operation outstanding, Windows work off the input loop and phone access foreground-only. Ignore stale replies. Keep clipboard content out of logs.

## Planned work

### UI polish — reach and accessibility

- [x] **Keyboard shortcuts** — Keep PC edit pinned. Default to ←, →, Copy, Select all and Esc in both modes. Move less-used keys into the menu. Let users choose and order shortcuts from a fixed list in Settings.
- [x] **Live typing** — Show one full-width **Typed here** area. Tap anywhere on it to reopen the native keyboard. Remove the separate empty box and blinking caret. Preserve composition, immediate typing and Hide.
- [x] **Three or more displays** — Keep Close visible above a scrollable list. Use matching numbers on map and rows when names get crowded. Keep cursor, lock and primary indicators readable. See [UI details](docs/frontend/keyboard-and-ui.md#reach-and-accessibility).

- [x] Keep the large pad, dark theme, familiar dock and bottom-right Keyboard button. Prioritize connection and lock status over long hostnames. Make Media and Displays bodies scroll when space is tight. Keep Close, playback, Jump, Lock and Rename reachable.
- [x] Back drops an active drag first. Otherwise dismiss the top dialog, IME or card in order before leaving the activity. Preserve manual keyboard cooldown and exposed touchpad access.
- [x] Check 320 and 360 dp widths, landscape, 1.5× text, long or identical names and 1, 2, 3, 4 and 6 displays. Test semantic activation, a single dismissal per Back, 48 dp targets and no accidental input while scrolling.
- [ ] Physical acceptance (user) — verify one-thumb reach, TalkBack, real IME dismissal/reopening and text composition on the phone.

### M7.2 — Video fullscreen and zoom

- [x] Add a labeled **Video** menu in Media, accessible without opening the keyboard or selecting a media session. Keep existing playback and volume controls. Retain the keyboard F and Esc shortcuts.
- [x] Send one atomic `key` per action. Fullscreen toggle uses F, Exit fullscreen uses Esc, Zoom in uses Win+Plus, Zoom out uses Win+Minus and Zoom off uses Win+Esc.
- [x] Explain that F depends on the focused player and Windows Magnifier enlarges the screen around the pointer. Show “Click the video once if nothing happens.” Never force focus or change the selected session.
- [x] Assert all five payloads in Compose, no repeats, no IME and no media-session command.
- [ ] Test foreground video, a background media session, the actual keyboard layout and recovery with Zoom off on the TV.

### M7.3 — Gesture preferences

- [x] Add a compact **Gestures** section in Settings. Keep the existing Drag Lock preference and its migration behavior. Show a short description of the current tap, drag and scroll controls.
- [x] Offer the following proposed presets. Use fixed choices only. Preserve current behavior until the user opts in.

| Gesture | Default | Other choices |
|---|---|---|
| Double tap | Existing Drag Lock setting | Classic or Drag Lock |
| Two-finger tap | Right click | Middle click, Play/Pause, Off |
| Three-finger tap | Off | Keyboard, Play/Pause, Mute, Fullscreen |
| Three-finger horizontal swipe | Off | Browser Back/Forward or Seek −15/+15 seconds |

- [x] Use a picker per row with a short explanation. Left selects the first action in a pair. Save locally, restore after restart and provide **Reset gestures** without changing unrelated settings or the existing Drag Lock choice. No gesture drawing, arbitrary key bindings, macros or profiles.
- [x] Recognize gestures in `GestureProcessor.kt`. Once scrolling or dragging starts, extra contacts must never trigger a preset. While locked, release once and consume the remaining contacts. Cancel on sheet, session or lifecycle changes. Reuse existing dispatch and indicate unavailable seek without fallback keystrokes.
- [x] Test staggered fingers, drift, cancellation, one action per gesture, disabled presets, persistence and reset. Re-run classic click, Drag Lock, two-finger scroll and disconnect tests.
- [ ] Check three-finger conflicts with Android accessibility and system gestures on hardware.

### M7.4 — Touchpad playback and page zoom

- [x] Show back 15 seconds, play/pause and forward 15 seconds at the lower left of the touchpad during playback or pause. Follow the selected media session and its capabilities.
- [x] Use two-finger pinch and spread for page zoom through atomic Ctrl+Minus and Ctrl+Plus commands. Preserve two-finger scrolling and tap presets.
- [x] Android debug APK built. Android automation passed 125 tests with one opt-in loopback skipped. Windows passed 596 tests, including the registry check rerun outside the sandbox. Six Windows tests were skipped.
- [ ] Physical acceptance (user) — try playback controls with a video on the PC and pinch, spread and scroll on a browser page.

### M7.5 — Quick fullscreen and video window targeting

- [x] Put Toggle fullscreen and Exit fullscreen beside touchpad playback. Keep both paths available in the Media card.
- [x] Add an opt-in phone setting that targets the selected video session. Match the browser and title to one top-level window, confirm Windows has foregrounded it and leave the cursor in place.
- [x] Android passed 126 tests with one opt-in loopback skipped. Windows passed 603 tests with six skips, including a separate successful run of the registry test. The debug APK and Windows executable built.
- [ ] Physical acceptance (user) — with Brave playing on the TV, focus an app on another monitor, then test both fullscreen buttons with the setting enabled. Test a denied or ambiguous match and the focused-player shortcuts with the setting off.

### M7.6 — State-aware fullscreen shortcut

- [x] Label touchpad seeking **−15s** and **+15s**. Keep previous and next in Media.
- [x] Show one touchpad fullscreen button using the PC's observed state for the selected video window. A missing state shows a generic toggle.
- [x] Android passed 127 tests with one opt-in loopback skipped. Windows passed 604 tests with six skips, including a separate successful run of the registry test. Both packages built.
- [ ] Physical acceptance (user) — enter and exit fullscreen from the phone and directly on the PC. Check the icon in each state and ensure a maximized browser still offers Enter fullscreen.

### Contextual sliders

- [x] Add optional per-monitor brightness and per-app volume, worker-side coalescing, drag throttling and dry-run loopback coverage.
- [ ] Verify on the phone that panel brightness changes, unsupported TVs hide the slider, browser volume leaves system volume unchanged and the touchpad stays responsive during adjustments.

### Cursor-aware media

- [x] Route automatic playback, seek, targeted fullscreen and app volume to playing or paused media on the cursor display. Keep explicit choices and single-source controls.
- [x] Add Jump to Media on the touchpad and Media panel with a source chooser and session revalidation.
- [ ] User verification on the phone and multi-display PC.

### M7.7 — UI and UX refinement

The [audit, complete inventory and design tokens](docs/ux-audit.md), [Android specification](docs/ux-android.md) and [Windows specification](docs/ux-windows.md) describe this milestone. Earlier entries record previous releases. Retain the current input and wire behavior including the two sections immediately above.

Keep the touchpad as home. Give the thumb one stable row for playback, Jump to Media and Double click, one shared style for the three working panels, and a single place to manage PC connections. Use one Settings detail view for shortcut ordering. Make the desktop pairing window usable at TV scale. Retain the native keyboard, direct shortcuts, all existing commands, authentication and optional capabilities.

**Parallel ownership.** Start both bundles from the same working baseline including the current slider and cursor-aware changes. Freeze the shared tokens, action names, availability rules and §6 payloads before splitting. Neither bundle waits on the other or edits shared documents. Each owner updates its platform guide and tests with its UI. No protocol, settings schema, build, dependency or input-engine changes.

- [x] **Bundle A · Android** — 145 passed and one opt-in skip. The three reproduced failures were fixed by scrolling to Media body controls before tapping and asserting that the pinned keyboard actions remain visible in landscape. The focused rerun passed all 24 cases. Debug APK built.
- [x] **Bundle B · Windows** — 635 passed with five conditional skips in the core run, and all 13 fake-service Tk widget cases passed separately. The Windows executable built.
- [x] **Automated integration gate** — Both isolated dry-run WebSocket loopbacks passed with their expected mock input, discovery, media and display events. PIN mode exercised clipboard transfer and no-PIN mode exercised its unavailability.
- [ ] **Hardware gate (user)** — Record the device matrices and §E workflows, including the earlier outstanding hardware checks.

### M7.8 — Targeted UI/UX refinement

The approved HTML mockups, full preview and Main controls close-up specify the presentation. Render live state and preserve the v1 wire contract.

- [x] **Android** — Implemented the five approved views and compared the 393 dp synthetic renders. Main uses 48 dp targets and scales the pad with the available height. Settings and Connect to PC retain native sheet behavior. Monitor geometry, media capabilities and connection details follow live state.
- [x] **Windows** — Restored separate status, pairing and settings cards with the fixed footer and scrolling fallback. Compared the 392 × 952 logical-unit connected render. The native caption, app icon and run-state information remain visible in the companion.
- [x] **Release automation** — Android 145 passed with one opt-in skip. Windows core 636 passed with four conditional skips. All 13 widget checks passed across the final run and a targeted rerun after an intermittent Tcl initialization skip. The opt-in capture also passed. Both PIN and no-PIN dry-run loopbacks passed. Built `android/app/build/outputs/apk/debug/app-debug.apk` and `dist/m7.8/PcRemote.exe`.
- [ ] **Physical acceptance (user)** — Verify on the phone and Windows displays using the workflows in §E.

### M7.9 — Jump to browser tabs with sound

- [x] **Windows** — `list_tabs` / `jump_tab` / `media_tabs` (`CONTEXT.md` §6). Every tab with sound in Brave, Chrome, Edge, Vivaldi and Opera, on every display, background tabs included. Jump shows the tab, moves the cursor, focuses the page and can make the video fullscreen. The main Jump button picks the tab that really plays.
- [x] **Android** — Jump list with "Browser tabs with sound" and "Other players", after the approved mockup. Older PCs get the players only.
- [x] **Automated gate** — Backend 816 passed with 13 conditional skips. Android 218 passed, with the no-PIN dry-run loopback on. Windows CI lists and jumps between four tabs with sound in real Chrome and Edge. A read-only run on the user's PC found the three tabs with sound in Brave.
- [ ] **Physical acceptance (user)** — Two Brave windows on two displays, a background tab, a minimized window, "Jump and fullscreen" (also with the address bar focused), and ±15 s after a jump.

### M7.11 — Media controls v2

- [x] **Windows** — `fullscreen` on `jump`, `set_app_volume.muted`, `app_muted`, `system_muted`, `seek` up to one day (`CONTEXT.md` §6).
- [x] **Android** — Main screen and Media panel after the approved "Media controls v2" mockup: quick row under the pad with playback, fullscreen and Jump, list of places and video card on the pad, timeline with drag to seek, app and PC volume with mute, choice of the last quick button (double click or magnifier zoom). See [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#media-controls-v2-m711).
- [x] **Automated gate** — Backend 899 passed with 15 conditional skips. Android 224 passed, with the no-PIN dry-run loopback on. Screens rendered at 412, 360 and 320 dp and in landscape and compared with the mockup.
- [ ] **Physical acceptance (user)** — On the phone: the list and a jump with fullscreen from each kind of row, dragging the timeline of a long video, both mute buttons, the zoom button (the PC opens the Windows Magnifier at 200 %), landscape. Checked on the Pixel 9a and the PC on 24 December 2026, with test pages and YouTube on three displays. Still open: Videa and Indavideo.

### M7.12 — Power button

- [x] **Windows** — `auth_ok.power`, `power`, `power_result`, `lock_state` (`CONTEXT.md` §6). Never forces apps to close. See [power.md](docs/backend/power.md).
- [x] **Android** — Header with icons only, Power menu, question before Restart and Shut down, and a notice on the pad while the PC is locked, asleep or off, after the approved mockup. See [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#power-menu-m712).
- [x] **Automated gate** — Backend 942 passed with 16 conditional skips. Android 242 passed, with the no-PIN dry-run loopback on. Screens rendered at 412 and 320 dp, in landscape and with double text size, and compared with the mockup.
- [ ] **Physical acceptance (user)** — Each of the four actions on the PC, unlocking it again, a shutdown that an app with unsaved work holds up, waking from sleep, and the reconnect after a restart.

### M7.10 — Fullscreen in any web player

**Status: implemented 24 December 2026, physical acceptance open.** Before it, "Jump and fullscreen" and the targeted fullscreen button only sent F. That works on YouTube. Videa has no F shortcut, and Indavideo only hears F when its embedded player frame has the focus. The goal is one generic way that works on any site with a normal web player. No site names, addresses or per-site rules in the code.

#### Idea

Do what a person does: press the player's own fullscreen button. UI Automation sees the buttons inside web pages, and Chromium treats its press as a real user action, so the page may enter fullscreen. The mouse is not needed for the press, and it also works on faded-out controls and inside embedded players. F stays as the fallback. After every step the PC checks whether the window really became fullscreen.

```text
start: window in front, right tab shown, phone still connected
  0  already fullscreen?                          -> ok, press nothing
  1  find the player's fullscreen button, press it -> fullscreen? ok
  2  no button: move the pointer onto the player,
     wait 0.25 s (hidden controls appear), search again, press -> ok
  3  focus the player's own frame, send F          -> ok
     focus the main page, send F                   -> ok
  4  give up                                       -> fullscreen_failed
stop at once if: fullscreen reached, another page opened, the window left the front, the phone was replaced
```

Leaving fullscreen stays Esc. The browser handles it itself, so it works on every site.

#### What was tested

Real Chrome and Edge on a Windows CI machine, with a throwaway script. Its code and workflow are in the project files under `PcRemote/research/fullscreen-any-player/`. Times are from the start of step 0 on a loaded page.

| Page | What worked | Time |
|---|---|---|
| Videa | button without a name, class `videa-toolbar-fullscreen` | 0.4–0.6 s |
| Indavideo, player alone | pointer move, then button `fulls_button` | 0.5 s |
| Indavideo, full page with ad and consent box | F in the player's frame | 2.5–2.6 s |
| Dailymotion, PeerTube, Streamable, Internet Archive, TED, videojs.org, browser's own video controls (W3Schools) | button | 0.1–0.6 s, once 1.4 s |
| Twitch | pressing the button did nothing, then F | 1.4–1.6 s |
| YouTube | F. The CI machine got a "not a bot" page, so its button was not seen | 1.1–1.2 s |
| Local pages: embedded frame of another site, shadow DOM, invisible or off-screen button, two players, controls shown only on hover | button | up to 0.5 s |
| Local page that opens an ad window on the first press | stopped as planned, no fullscreen | 1.3 s |
| Local pages with a `visibility: hidden` button, or a plain `div` whose click is handled elsewhere, and no F | nothing | 1.4 s |

Not tested: Brave, the user's PC, the phone, YouTube's own button, Vimeo (blocked the CI machine) and adult sites. Player libraries were also read from npm (video.js, Fluid Player, Flowplayer, Shaka, DPlayer, XGPlayer, OpenPlayerJS, Vidstack, Media Chrome, MediaElement, CKPlayer, MUI Player). Their button classes are the source of the rules below.

#### Architecture

| Part | Thread | Job |
|---|---|---|
| `fullscreen_button.py` (new, no Windows) | any | Score elements, pick at most two buttons, find the player's area and frame. Takes and returns plain data |
| `win32_page.py` (new) | media worker | One cached UI Automation search below the page. Press a button, focus a frame. Releases every COM reference before it returns |
| `fullscreen_flow.py` (new) | event loop | The steps above with their waits, time limit and stop rules. Knows only the interfaces |
| `BrowserTabs` in `browser_tabs.py` | media worker | New `press_fullscreen(hwnd, skip)`, `player_area(hwnd)` and `focus_player(hwnd, attempt)`, also in `DemoBrowserTabs` and the test fakes |
| `server.py` | event loop | `_fullscreen_tab` and `toggle_fullscreen` call the flow. `exit_fullscreen` keeps sending Esc |

`server.py` already has 1,094 lines, so the flow must not go there. All UI Automation calls stay on the one media worker, as today. No new dependency, message, config key or setting. No Android change is required.

**Finding the button** (`fullscreen_button.py`)

- Search only below the page's document (`AutomationId` = `RootWebArea`). A search of the whole window found the browser's own Maximize button and pressed it.
- Read in one call with `FindAllBuildCache`: Name, ClassName, AutomationId, HelpText, FullDescription, ControlType, BoundingRectangle and IsOffscreen. Chromium puts the HTML `class` in ClassName and the `id` in AutomationId.
- A name match gives 4 points: "full screen", "fullscreen", "teljes képerny", "vollbild", "plein écran", "pantalla completa", "schermo intero", "tela cheia", "pełny ekran", "полноэкран", "полный экран", "全屏", "全画面". A class or id match gives 3: `fullscreen`, `full-screen`, `fullscr`, `fulls`, `btn-full`, `icon-full`, `full-button`, `full-switch`, `fs-button`. Test each class token on its own, not the joined text.
- `btn-full` and the other forms without "scr" can also mean "full width". Accept them only on an element inside the player's area, or a "Subscribe" button could be pressed. This rule was not part of the tests, so cover it first.
- A real button loses 0 points, a list item, text, link or image 1, a group 2. Anything that is not a button needs a class match, or "Fullscreen tips" links win.
- Never accept: names with exit, leave, close, kilép, bezár, beenden, quitter or salir. Names over 60 characters. Class tokens such as `w-full`, `h-full`, `rounded-full`, `full-width`, `full-name`, `web-fullscreen`, `css-fullscreen`, `theater` or `tooltip`. "Web fullscreen" only fills the browser tab.
- Order by score, then on-screen first, then the button inside the larger player. Try the second one only if the first press changed nothing.

**Pressing** (`win32_page.py`)

- Use Invoke. If the element lacks it, use Toggle, then LegacyIAccessible `DoDefaultAction`. Toggle buttons such as Dailymotion's have no Invoke.
- Poll `is_fullscreen` every 20 ms for up to 1.2 s. In the tests it changed after 0.02–0.2 s.
- The page tree can be empty just after a tab change. Wait up to 2 s for it, then go on to F. The longest wait seen was 4.5 s, in a fresh browser on a heavy page.

**Player area and frame**

- Read these from the **raw** view. `<video>` and plain containers are missing from the control view.
- Area: visible, at least 200 × 110, width to height between 0.9 and 2.7. Prefer a class, id or name with video, player, vjs, jw, media or embed, then the largest.
- Frame: the outermost page document that contains the centre of that area, excluding the main page. The order matters. Trying ad frames first took 4.6 s instead of 2.5 s.

**Safety rules**

- Check the caption, the foreground window and the active phone before every press, pointer move and key. After a press, a changed caption without fullscreen means that an ad opened. Stop there. Never send F into the new page. One tap does not press the same button twice.
- Check `is_fullscreen` again directly before each F. A slow site may just have switched, and F would switch it back.
- Keep the text-field check before F.
- Never click with the mouse. A real click can open an ad, pause the video or hit an overlay.
- The pointer move in step 2 respects the cursor lock. After `toggle_fullscreen` put the pointer back, because M7.5 promises that it stays in place. After a jump it may stay on the player.
- Whole flow at most 6 s. A late worker result is ignored. A second request gets `fullscreen_busy`.
- Page content is searched only after an explicit fullscreen tap, never while polling. Names from the page are not logged or sent to the phone.

**Contract.** `fullscreen_ok` now means "fullscreen was seen". `CONTEXT.md` §6 says "the key was sent" today, so change that text first. `fullscreen_failed` covers every other end. For windows that are not one of the known Chromium browsers, keep today's behavior: send F and report that it was sent.

#### Rejected

| Option | Why not |
|---|---|
| Browser extension | Most exact, but needs an `AGENTS.md` exception, access to every page and a separate install in each browser |
| DevTools port | Chrome ignores it for the normal profile since version 136 |
| Rules per site | Breaks when a site changes and never covers "any site" |
| Click at the usual button position | Hits ads and overlays, and the position differs per player |
| Double click on the video | Works on many players, but it is a real click. Keep as a later opt-in idea if F and the button leave gaps |
| F11 | Enlarges the browser, not the video |

#### Steps

- [x] **1. Fix two known errors first.** M7.10 depends on the first one.
  - `is_fullscreen` (`win32_video.py`): also accept `bounds.bottom == screen.bottom - 1`. Brave makes a fullscreen window 1 px shorter while another window on that display is active. Without the fix the flow could end a running fullscreen.
  - `_MARKER` (`browser_tabs.py`): also accept ` -- ` after the sound marker, as in "Title – Hanglejátszás -- Brave". Fullscreen videos are missing from the Jump list without it.
- [x] **2. Check in real Brave on the user's PC**, before writing the product code. Use a separate temporary profile, never the user's tabs. Run the script on Videa, Indavideo and YouTube. If Brave hides the page tree or refuses the press, stop and report.
- [x] **3. `fullscreen_button.py`** with its table of tests.
- [x] **4. `win32_page.py`.** Raw `ctypes` with the helpers in `win32_focus.py` and `win32_tabs.py`. No `comtypes` in the product. Vtable slots: `ElementFromHandle` 6, `get_RawViewCondition` / `get_ControlViewCondition` 17 / 18, `CreateCacheRequest` 20, `CreateTrueCondition` 21, `CreatePropertyCondition` 23. Element: `SetFocus` 3, `FindFirst` 5, `FindAllBuildCache` 8, `GetCachedPropertyValue` 12, `GetCurrentPattern` 16. Cache request: `AddProperty` 3, `put_TreeFilter` 9. Array: `get_Length` 3, `GetElement` 4. `Invoke` 3, `Toggle` 3. `DoDefaultAction` 4.
- [x] **5. `fullscreen_flow.py`** and the new `BrowserTabs` methods, the demo and the fakes. Connect "Jump and fullscreen".
- [x] **6. Connect `toggle_fullscreen`.** Videa tells Windows another title than the page's, so the caption match finds no window. Then use `tab_of_session` (sound decides), but only if that tab is already the visible one in its window. Only on this explicit command, never for snapshots.
- [x] **7. Docs.** `CONTEXT.md` §6 and §10, `docs/backend/media.md`, `docs/backend/testing.md`, `docs/index.md` and this plan. `media.md` says that PcRemote never looks inside web pages. That changes to "only after a fullscreen tap".
- [x] **8. Optional, Android.** Change "Couldn’t send the fullscreen shortcut." to a text that helps: "The video didn’t go fullscreen. Tap again, or use the button in the player." The second tap matters on sites that open an ad first.

**Result of step 2** (Brave 159, Hungarian, separate profile, product code): Videa by its button in 0.13 s, YouTube by its own button in 0.12 s, Indavideo with ad and consent box by F in the player's frame in 1.2 s. The local pages behaved as in the table above. Two fullscreen videos on two displays were both listed, and stayed fullscreen after selecting and activating each.

**Checked from the phone** (Pixel, debug app, new server on the user's PC, Brave test profile): "Jump and fullscreen" and leaving fullscreen with the quick button on Videa, Indavideo and an embedded YouTube player. Two fullscreen windows on two displays both stayed in the Jump list and stayed fullscreen when jumping between them, also with a small window in front of one. In a window so small that the player is out of view, fullscreen fails with the message.

**Differences from the plan.** `focus_player(hwnd)` has no `attempt`: the main page is focused with the existing `focus_page`. The page is found with the existing walk to the visible document, not by `AutomationId`. `press_fullscreen` also takes `allowed`, asked right before the press. The quick button sends Esc if the window is already fullscreen, because the phone may not know the state.

#### Tests

- [x] **Unit, no Windows.** One row per known button class and name, in English, Hungarian and German. Decoys: Maximize, Exit fullscreen, Theater, web fullscreen, `w-full`, `rounded-full`, a "Fullscreen tips" link. Two players. An ad frame beside the player.
- [x] **Fake UI Automation**, as in `test_win32_tab_list.py`. Invoke missing, Toggle only, empty tree, time limit, search never leaves the page document, no leaked COM reference.
- [x] **Flow over a real WebSocket**, as in `test_jump_tabs.py`. Each step wins once. Already fullscreen presses nothing. Late fullscreen sends no F. An ad window stops the flow without F. Takeover, lost foreground, text field, 6 s limit and pointer put back.
- [x] **Windows CI with real Chrome and Edge**, in the "Real browser tabs" step of `test_win32_media_live.py`. Local pages only: unnamed button in an embedded frame, controls shown on hover, F only in the frame, ad window. Public sites are not a gate, because they change.
- [x] Automated tests never move the real pointer on a user's PC. The live pages run only in CI.

#### Acceptance (user)

- [ ] In Brave, from the phone, "Jump and fullscreen" on Videa, Indavideo, YouTube and at least three other video sites of the user's choice. Each goes fullscreen, at the latest on the second tap where an ad opens first.
- [ ] The same with the quick fullscreen button, then exit with the same button.
- [ ] A video that is already fullscreen stays fullscreen after another jump to it.
- [ ] Two videos on two displays. Only the chosen one changes.

#### Known limits

- A site that spends the first press on an ad window needs a second tap. This is common on free video sites.
- A player fails if its button is not visible to UI Automation (`aria-hidden`, `visibility: hidden`, drawn on a canvas, or a bare `div` with its click handled elsewhere) and it has no F shortcut either. The phone then shows a message.
- DRM and login do not matter, because nothing reads the video. A page that forbids fullscreen for an embedded player cannot be forced.
- Firefox is not covered. It keeps the plain F.
- The first search in a tab turns on the browser's accessibility support, which costs it some work. The tab list already does this for the browser window.

## E. Release checks

**Recorded for the improvement bundle, 21 December 2026.** Backend 597 passed, 5 skipped (two platform guards, one foreground UIA case, two opt-in browser checks). HKCU passed outside the sandbox. Android 115 passed, one opt-in integration test skipped in the normal suite. Debug APK built. Both isolated integration runs passed. These results predate the planned work.

- [x] UI polish automated gates. Both full Android runs passed all 123 tests with the opt-in loopback enabled (PIN and no PIN). Debug APK built. Windows 597 passed, 5 conditional skips. Phone acceptance remains open.
- [x] M7.2/M7.3 automated gates. Android 119 passed, one opt-in test skipped in the normal suite. Debug APK built. PIN and no-PIN dry-run loopbacks passed separately. Backend 597 passed, 5 skipped. The HKCU test passed outside the sandbox.
- [ ] Complete the four hardware workflows below. Record observed results separately from automation.

1. **Automated.** Use fake input and clipboards, including Tk. Run `python -m pytest -q backend/tests` at the root and `.\gradlew.bat testDebugUnitTest assembleDebug` in `android/`. Use the project Python environment with dev dependencies and the configured Android SDK. Keep live input disabled. Report failures and skips separately, including any environment restriction on the existing HKCU Run-key test. A failing required test blocks completion.
2. **Loopback.** Extend `T/LiveBackendIntegrationTest.kt:47–138`. Preserve the existing no-PIN CI run in `.github/workflows/android.yml` and assert transfers unavailable there. Separately run an isolated `python -m pcremote --dry-run --no-gui --host 127.0.0.1 --port 19876 --discovery-port 19877 --config <temporary-json>` with a disposable config containing `{"auth_enabled":true,"pin":"4829","clipboard_enabled":true}`. From Android run `.\gradlew.bat testDebugUnitTest --tests "*LiveBackendIntegrationTest" "-Dpcremote.liveIntegration=true" "-Dpcremote.testPort=19876" "-Dpcremote.discoveryPort=19877" "-Dpcremote.testPin=4829" --rerun-tasks`. Verify memory clipboard set/get, edit keys, lock trace, discovery, media and display rename/reset. Use server fake assertions for exact injected events. Stop only the test process. Never point this suite at the everyday PC session.
3. **Hands-on release checks.** Record phone/IME, build, display scale, pass/fail and observed times. Use a disposable document. Keep hardware checks pending if unavailable.

| Workflow | Acceptance |
|---|---|
| Pair and recover | Discovery and manual fallback, wrong PIN then recovery, zero-tap relaunch, switch PCs, server bounce, PC sleep/wake, phone locked five minutes then unlock. Time first listing and first usable input separately. Subsecond discovery/resume remain unverified historical targets. |
| Point and drag | At 1080p and 4K test tiny targets, a fast sweep, both scroll directions and the three-stroke Drag Lock trace in B. Check left released on drop, Back, overlay, rotation, app switch, 4002, server stop and airplane mode. Record silent-loss release time separately. No action replays. |
| Browse and edit | Brave sidebar should give at most a badge. Smart opens on direct search field, Notepad, Ctrl+L/T. Manual only hints, Off suppresses hints. Verify cooldown, Smart Send ± Enter, Live, all four edits, both transfers, and ordinary typing after 20 shortcut cycles. |
| Watch and switch displays | Play a video, hold volume, mute, seek, use F/Esc, scroll, browser Back. Jump to the TV, lock, flick at edges, verify desk mouse stays free and disconnect unlocks. Check nickname and reset in card, map and chip, old-peer fallback and persistence across reboot or a clean test client. No display topology changes. |
