# PcRemote implementation plan

**Single roadmap · v0.2.0 baseline.** Read [AGENTS.md](AGENTS.md) for engineering constraints and [CONTEXT.md](CONTEXT.md) §6 for the v1 protocol. Update this plan and §10 after each milestone. Earlier plans and audit details remain in Git at `423727b`.

**Next work** — Physical phone, PC and TV acceptance. The M7.7, M7.8 and M7.9 automated gates passed.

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
