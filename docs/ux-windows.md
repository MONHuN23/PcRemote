# M7.7 · Bundle B · Windows companion

[Roadmap](../IMPLEMENTATION_PLAN.md) · [Inventory and required tokens](ux-audit.md) · [Existing desktop behavior](backend/desktop.md)

Implementation specification, pending. Work in W0–W5 order. Use the existing Tk main loop, CustomTkinter and optional pystray. No new runtime package, page, tab, setup wizard or custom dialog framework. Phone controls for media, jumping, display brightness and app volume remain on Android. Keep the desktop focused on pairing, status and permissions.

**Ownership.** Edit only `backend/src/pcremote/gui_window.py`, `gui.py`, `tray.py`, `backend/tests/test_gui_window.py`, `test_desktop.py`, new `backend/tests/test_tray_ui.py` and `docs/backend/desktop.md` with its synthetic `img/desktop-window.png`. Read `desktop.py`, `autostart.py`, `app_icon.py`, `single_instance.py`, `config.py`, `__main__.py` and `backend/packaging/pcremote_exe.py` for behavior. Keep the public `PcRemoteWindow` constructor, named widget references used by tests and existing callback signatures compatible. Do not edit the server, config model, Windows input or media workers, registry handling or packaging.

## W0 · Frame, launch and connection status

**Files** — `gui_window.py` for layout, `gui.py` for launch and window lifetime. Use shared Windows type and color tokens. All sizes below are logical units before CTk scaling. Do not apply a second DPI multiplier. Keep the process DPI policy and default dark mode.

1. Replace `resizable(False, False)` and the fixed pack stack with a resizable root grid. Initial client size 480×720, minimum 360×400, both clamped to available work area with 16 clearance per side and allowance for native decorations. Keep the whole title bar reachable on launch, restore and monitor change. Prefer the toolkit's window-manager sizing, no new global DPI call. Center the content horizontally at large widths, cap at 600. Use 20 horizontal and 16 vertical page padding, 12 horizontal at client widths below 420.
2. Grid row 0 → fixed header, row 1 → single expanding `CTkScrollableFrame` on background, row 2 → footer. Use 12 between them. Transparent layout frames, zero stroke, zero corner radius. Give only the middle row weight. Inside the scroller stack status, pairing, settings, separated by 20. Reserve 16 for scrollbar, align header and footer with the body content. No horizontal scroll. For usable height below 400 move header and footer into the same scroll flow in that order. Never clip Quit. On resize, recompute wrap lengths from allocated content width after subtracting sibling widths and gaps. Schedule via `after_idle`, skip unchanged widths. Never refresh the scroll position for each poll.
3. Header minimum 40 → existing 40×40 icon, gap 12, “PcRemote” title, flexible space, version detail end aligned. DRY RUN appears in amber directly below version only when active. If icon missing omit the empty slot and gap. Keep native title, taskbar icon, application identity, minimize/maximize/close affordances and version source. No custom title bar.
4. Status uses the only filled section, surface radius 12, padding 12, no border. Top-aligned 10 dot, 12 gap, weighted wrapping column with `ServerStatus.headline` in action type and detail below with 4 gap. Keep error headline including actual port information. Remove fixed 300 wrap. Initialize starting state before first tick. Keep the 300 ms event queue poll, skip unchanged status. Update text in place, no modal for a runtime bind failure.

| Server state | Dot | Detail |
|---|---|---|
| starting | Pending | “Starting the server…” |
| stopped during restart | Pending | “Waiting for the server to restart.” |
| running, no client | Accent | “Open PcRemote on your phone on the same Wi-Fi and choose this PC.” |
| running with client | Success | “Connected from {client}.” In dry run append “Input is simulated.” |
| error, port occupied | Error | “Close other copies of PcRemote, then quit and reopen this app.” |
| other server error | Error | “Check the error above, then quit and reopen PcRemote.” |

**Test** — Extend `test_window_renders_states_and_actions` and add parameterized layout cases in `test_gui_window.py`. Exercise all rows, long error, 64-character hostname, missing icon, dry run and status changes while scrolled. Realize widget geometry in a test display, drain idle events, verify child bounds, wrapping, no horizontal overflow, footer reach and a stable scroll offset for unchanged updates. Use the fake status object, no real input.

## W1 · Connect your phone

**File** — `gui_window.py`. Replace the bordered pairing card and anonymous Copy buttons with a flat section. Reuse a two-column helper for values and actions. Use section heading “Connect your phone”, 8 below, 12 between groups. All text starts on the same left edge. No additional leading icons.

- **This PC** — secondary detail label, 4 below, full hostname in body. Wrap unbroken hostnames. Keep name identical to discovery.
- **Address** — detail label above action-weight `IPv4:port`, no inserted spaces. Use reported port once bound, configured port before. At end a 124×36 raised “Copy address” button. Detail below for up to two additional IPs in existing order, prefixed “Also available on”. Hide when empty. Without an address show “No network address” and “Connect this PC to Wi-Fi or Ethernet.” Disable Copy address and never copy placeholders. Refresh on initial display, restore and bound port change. While offline show the configured or bound port on its own detail line.
- **PIN** — 1 separator with 12 above/below, label then existing four spaced digits in accent PIN type. End-align a vertical pair of 124×36 raised “Copy PIN” and “New PIN” buttons, gap 4. Detail “A new PIN applies the next time a phone connects.” With PIN disabled show “Off” in secondary, both buttons disabled and detail “Turn on Require PIN to use a code.” No active PIN in this state. Keep disabled controls in place.
- Use 12 between value and button columns. If usable inner width is below 360 or widest measured value plus 136 exceeds available width, stack actions below the value with 8 gap. In stacked PIN layout put buttons side by side with 8 gap if ≥256 available, otherwise vertical. No ellipsis on address, hostname or PIN.
- Copy uses raw endpoint without spaces or exactly four unspaced PIN digits, only on explicit click. Keep button dimensions stable. On success exchange label for “Copied” for 1200 ms. Cache original label once and cancel/rearm per-button timer on repeat. Reset immediately on endpoint/PIN changes and cancel timers on destruction. Catch Tk clipboard errors through W3. New PIN calls `regenerate_pin` once. Render the saved result and refresh the tray menu, without disconnecting the current phone. No additional confirmation step.

**Test** — `test_gui_window.py`, `test_desktop.py`. Fake address lists of lengths 0, 1, 3 and 4, changing bound port, offline→online, repeated and alternating Copy with timer advancement, clipboard failure, leading-zero PIN, new PIN success/failure, PIN off and re-enable. Verify exact fake clipboard writes, zero writes on display/refresh, no unintended server restart and no callback after destruction.

## W2 · Settings

**Files** — `gui_window.py` and `gui.py`. Use the existing `_switch_row` with flat background. “Settings” section heading, then 8 gap. Each row minimum 56, 8 vertical inset, weighted text column (action title, 4 gap, secondary wrapping detail), 12 gap and trailing switch centered. Switch visual 44×24 with 48×36 hit area, accent track on, field edge off, visible thumb position at both ends. Allow title and switch to toggle through the same callback exactly once. Disabled controls cannot be activated via labels or shortcuts. Keep descriptions readable and retain one focus stop per row.

| Order and label | Detail and behavior |
|---|---|
| 1 · Start with Windows | “Start in the tray when you sign in.” Use the current Run-key adapter and repair behavior. If unavailable disable with “Unavailable on this system.” No server restart. |
| 2 · Auto keyboard | “Let the phone respond to text fields. Its own setting can be more restrictive.” Reflect `focus_detection_enabled` including a configured manual ceiling. Existing toggle on sets smart, off disables. Do not overwrite manual on render. |
| 3 · Require PIN | “Ask phones for a four-digit PIN when connecting.” Refresh digits, buttons, transfer availability and tray after a successful change. |
| 4 · Allow text transfer | “One plain-text transfer at a time. Requires PIN sign-in. Use trusted Wi-Fi only. Text is unencrypted.” When PIN is off, disable and show “Require PIN is off. Transfers are unavailable.” Retain the saved choice separately, render effective off and restore saved value when PIN returns. |

Put “Changing the last three settings restarts the server. Your phone may need to reconnect.” below Start with Windows and above Auto keyboard in secondary detail, 8 vertical margins. Keep background restart via `SettingsActions`. Do not add a second restart or block the GUI. A saved setting does not imply a successful reconnection. Let W0 report server outcome. On write failure revert the displayed state and dependencies before opening W3. Never persist an unrelated override.

**Test** — Extend `test_gui_window.py` with fake actions for all four toggles via pointer and keyboard, unsupported autostart, saved manual mode, saved transfer on + PIN off, re-enable, failure rollback on each setting and a restart failure. Verify existing `test_desktop.py` settings and registry fake tests, no config writes at launch. Check a PIN-authenticated phone must reconnect to receive new transfer capability.

## W3 · Footer, dialogs and keyboard use

**Files** — `gui_window.py`, `gui.py`. Keep buttons visible at every supported window size.

- Footer on background → two equal-width 40-high buttons, 12 gap. Primary “Hide to tray”, raised “Quit PcRemote” in error text. Underneath, 8 gap and wrapped detail “Closing this window keeps PcRemote running in the tray.” At inner width below 304 stack buttons 8 apart. Pass the actual tray result to a window method immediately after `start_tray`. On failure use “Minimize” and “Closing this window minimizes it to the taskbar.” Update startup detail in W2 to “Starts when you sign in. The window stays visible without a tray.” X and Alt+F4 always match Hide or Minimize. Quit stops the server. Do not map Escape or generic Enter to Quit.
- Use native parented Tk error boxes, title “PcRemote”, native error icon, message, OK and standard dismissal. No duplicate inline failure and popup. Preserve the existing exception detail for switch and PIN-save errors. First line identifies the failed setting or “Could not save the new PIN”. For failed copy use “Could not copy the address” or “Could not copy the PIN” and “Try again when the clipboard is available.” Never display clipboard contents in errors. Restore focus to invoking control and preserve scroll. W5 governs failures before window creation.
- Tab order follows visual order, skips disabled controls, scrolls each focused row into view and supports Shift+Tab. Space toggles a focused switch. Enter/Space activate a focused button once. Give focusable Tk widgets a 2 inset focus indicator without changing layout. Use explicit bindings only where CTk lacks them, never global command bindings. Keep visible action labels and pair each switch with its title. Verify speech output on Windows, record any toolkit limitation.

**Test** — Fake message boxes and button callbacks in `test_gui_window.py`. Test disabled focus exclusion, one activation, keyboard-only traversal in a short window, dialog dismissal, normal hide, tray fallback, Quit and close separately. No system clipboard or real server needed.

## W4 · Tray, notification and instance handoff

**Files** — `gui.py`, `tray.py`. Keep OS-provided sizing, type, colors, focus, separators and right-click behavior. No popover or custom tray graphics.

- Preserve `PcRemote` tooltip, existing icon and connected green dot in GUI mode. Menu order → default Open PcRemote (also icon activation), separator, disabled PC name, disabled Status, disabled PIN only when enabled, separator, Quit. Use live callbacks for labels. In GUI mode present Starting, Waiting, Connected, Restarting or Server error from W0. For tray-only mode retain Waiting/Connected with no Open item or leading separator. Keep the existing callable/static PIN sources. No PIN in tooltip or notifications.
- Refresh the GUI menu on status, PIN regeneration and auth change even when connection boolean is unchanged. Redraw icon on connection changes only. Use existing queue for show/quit, no Tk calls on tray or server threads. Preserve first-hide notification “PcRemote keeps running here. Right-click the icon to quit.” once per run. A notification failure must not undo hiding. Start minimized only if tray exists. No extra notification on startup.
- Open or second launch restores the same window, refreshes IPs, briefly lifts and releases topmost after the existing 150 ms, then focuses. No second server or permanent always-on-top. Preserve foreign-listener fallback, no-window toolkit → headless runner with optional tray, missing tray → W3, normal and tray Quit cleanup.

**Test** — New `test_tray_ui.py` with fake pystray menu, icon, callback queue, clocks and unavailable dependencies. Assert order, default item, dynamic text/visibility, PIN renewal without toggling connection, both variants, first-hide count, minimize fallback and stop once per user request. Retain `test_desktop.py` single-instance, unavailable GUI and icon tests. No real tray or notification during automation.

## W5 · Console, help and startup failures

**Keep** — `__main__.py`, console settings and `backend/packaging/pcremote_exe.py`. No graphical redesign. Preserve Python console default, EXE GUI default, `--gui`, `--no-gui`, `--tray`, `--minimized`, `--help`, invalid argument usage, `--dry-run`, PIN or disabled message, version banner, Ctrl+C and logging. Keep the native startup box with hidden parent for bad config, input initialization error or packaged GUI exception and stderr when available. Runtime bind errors remain in W0. Preserve attached versus newly allocated console and Enter-to-close only on failure in an owned interactive console. No extra logging of sensitive data.

**Test** — `test_desktop.py` with fake argv, streams, error box, runner and GUI launcher. Verify mode dispatch, help and exit codes, existing startup failure paths and absence of duplicate windows. Check packaged behavior manually using disposable config and dry run only.

## Bundle B evidence and exit

Run `python -m pytest -q backend/tests` from the root with dev and GUI extras. Use fake clipboard, registry adapter, mocked input, fake tray and temporary config for new tests. The GUI test requires a display and CTk. A skip is pending evidence, not a pass. Report the existing HKCU test separately as in [§E](../IMPLEMENTATION_PLAN.md#e-release-checks). Do not enable live-input tests.

Capture synthetic starting, waiting, connected, offline, disabled, failed and no-tray examples at 360×400, 480×720 and 640×800 logical client sizes. Test 100%, 150%, 175%, 200% and 350% on available hardware, including moving the same window from desk to TV and back, small work areas, taskbar, mouse wheel, keyboard traversal and Narrator. Verify no off-screen footer, double scaling, clipped values, lost dialog or unreachable controls. Record actual scale, work area, skips, foreground behavior and cleanup. Update the desktop guide and image with all four switches and correct fallback copy.
