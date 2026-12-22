# PcRemote UI audit and shared decisions

Part of [M7.7](../IMPLEMENTATION_PLAN.md#m77--ui-and-ux-refinement) · proposed changes only. Use with [Bundle A](ux-android.md) and [Bundle B](ux-windows.md).

## Evidence and scope

Reviewed the working tree including pending slider and cursor-aware edits. Traced the manifest, launch resources, every Compose entry, nested menu, dialog and message, state holders, transport states, preferences, Windows GUI, tray and packaged entry, and the corresponding tests. Compared the [documented phone](frontend/img/media-card.png) and [desktop](backend/img/desktop-window.png) images with twelve local phone captures and the two existing Robolectric Media and Displays renders. Captures span versions. For example, the old separate Live box is already gone, the latest Jump button adds a fifth playback action, and Windows now has four switches. Use current code when images differ. No private captures or real session data belong in the repository.

This is a source and existing-image review. Risks below follow from layout constraints and state transitions. No new build, live device trial, timing study or assistive technology session was performed. The bundle matrices define how to verify them. System IME, Android text selection tools, system bars, Windows title bar, native dialogs, tray menus and notifications retain OS rendering. Include their boundaries, focus, callbacks and fallback states in testing. The health endpoint is JSON. There is no browser UI, separate onboarding, TV remote screen or Windows media panel in this build.

## Findings in priority order

1. **Keep the pad predictable.** The current header takes at least 60 dp, dock 124 and pad margins another 8. At 800 dp safe height the surface gets at most 608 dp before overlays. Five 48 dp playback targets plus a divider now compete with a text button. The 380 dp stacking rule uses width and font scale instead of measured content. A player starting can move Double click up a row or crowd it. Reserve 156 dp total for normal phone chrome, anchor Double click and fit six targets on one baseline at 320 dp. Preserve all eight dock actions.
2. **Make the destination explicit.** Auto, choosing a player, bringing its window forward, moving the cursor and changing its volume have different effects. A crosshair alone, clipped horizontal chips and two sets of volume controls make the distinction hard to learn. Label Jump in Media, show how Auto chose the player, keep the one-tap pad route, separate app and PC volume, and state what a jump will move. A display row selects brightness while the map jumps. Explain both before the first action.
3. **Keep recovery visible.** Independent modal flags, a provisional PIN prompt, a sheet that closes on connect, a port silently replaced by 9876, short toasts and errors below a long display list make outcomes easy to miss. Use one connection flow, inline actionable errors, one transient notice at a time and one Back target. Make session loss unmistakable while preserving same-PC drafts.
4. **Reduce visual competition.** The pad outline, bordered pills, eight bordered keys, elevated inset panels and nested display surfaces all signal containment. Reserve outlines for focus, active drag, locked map tiles and fields. Differentiate active states with words, glyphs and fill. Preserve the dark palette and the empty central pad. Align the three work panels to the same edge and keep covered controls out of the hit and accessibility trees.
5. **Separate planning from frequent actions.** “Touchpad Settings” also contains PC switching, video, text and display control. Move reconnect and switch into Connect to PC, keep direct access via the status control and a single Settings link. Keep everyday preferences together. Replace the shortcut dialog and nested Add popup with one detail view inside Settings. Five editable positions plus 18 choices warrant space. A second new page for gestures, playback or pairing would add a return trip to frequently used controls.
6. **Make Windows tell the truth at every scale.** Fixed, non-resizable content and 300-unit wrapping give long names, the fourth switch and errors little room. The tray can fail while the button still promises to hide there. A disconnected machine can copy a placeholder. Repeated Copy can restore “Copied” as its own label. Use a scrollable window, stable copy feedback and actual availability. Preserve native tray and console paths.

## Surface inventory and disposition

Each row identifies current controls and states reviewed, including unchanged paths. IDs are also the execution and evidence checklist in the platform specifications. “Keep” includes regression coverage.

| ID | Surface and states | Decision |
|---|---|---|
| [A0](ux-android.md#a0--shell-and-shared-components) | Launcher and round icon, dark launch window, edge-to-edge activity, bars, cutouts, resize, foreground, pause, stop, resume, rotation, Back | Keep assets and lifecycle. Unify insets, stacking and focus. |
| [A1](ux-android.md#a1--header-and-connection-status) | Status dot, host, seven connection states, Displays count or lock, Media, Settings, compact variants, active panel | Flatten header. Prioritize state and lock. |
| [A2](ux-android.md#a2--pad-and-thumb-dock) | Pad idle hint, touch points, movement, tap, hold, classic and locked drag, drop, Double click, scroll, pinch, presets, cancellation and send failure | Remove idle watermark. Keep gestures and active feedback. |
| [A2](ux-android.md#a2--pad-and-thumb-dock) | Dock Back, Forward, Scroll up/down, volume down/up, Mute, Keyboard, focus dot, tap, hold, reject, disabled | Keep order and timing. Reduce framing. |
| [A3](ux-android.md#a3--connect-to-pc-and-pin) | Connect modal, first launch, saved PC, open while connected, Rescan, progress, empty, failure, host row, PIN/no PIN, manual address and port, Disconnect, Reconnect, Switch PC | Consolidate connection actions, validate explicitly. |
| [A3](ux-android.md#a3--connect-to-pc-and-pin) | PIN section, numeric IME, verify, wrong, timeout, retry, caching, no auth, manual disconnect, reconnect/backoff, replacement | Inline one verified target. Keep transport policy. |
| [A4](ux-android.md#a4--settings-and-gesture-menus) | Settings modal, sensitivity, scroll speed, natural direction, haptics, Drag Lock, gesture help, three menus, reset | Group rows and keep immediate changes. |
| [A4](ux-android.md#a4--settings-and-gesture-menus) | Off/Manual/Smart and help, fullscreen targeting, Displays/Choose, current PC and connection actions | Clarify scope and destinations. |
| [A5](ux-android.md#a5--keyboard-shortcuts-detail) | Keyboard shortcuts dialog, ordered list, move, remove, Add menu, zero/full, restore, cancel/save | One in-sheet detail with inline available list. |
| [A6](ux-android.md#a6--keyboard-and-native-ime) | Keyboard panel, automatic/manual open, hint, cooldown, Smart draft, Send, + Enter, retries, Live, Typed here, provisional text, Hide/Show, native IME and focus loss | Explicit mode choice and pinned Close. Keep native input. |
| [A7](ux-android.md#a7--pc-edit-shortcuts-and-transfers) | PC edit, measured shortcuts, repeat, swipes, full key menu, focused PC edits, both transfer directions, consent, pending, cancellation, failure, confirmation | Keep all keys. Distinguish clipboard replacement. |
| [A8](ux-android.md#a8--quick-playback-and-double-click) | Quick playback, seek, Play/Pause, observed fullscreen and Jump to Media, hidden and capability states | One adaptive row beside Double click. |
| [A9](ux-android.md#a9--media-player-selection-jump-to-media-and-video) | Media panel, loading, unsupported, unavailable, empty, all playback states, title, artist, time, progress, result, five transport buttons, PC volume | Stable header and playback. Label scope. |
| [A9](ux-android.md#a9--media-player-selection-jump-to-media-and-video) | Auto, cursor routing, pinned session chips, duplicate apps, Jump direct and chooser in both places, Video menu, targeted/ordinary fullscreen, Magnifier | Separate selection from movement. Preserve routing and failures. |
| [A10](ux-android.md#a10--contextual-levels) | App volume and selected display brightness, absent, zero, drag, pending, release and target change | One shared level control. |
| [A11](ux-android.md#a11--displays-and-layout-map) | Displays panel, refresh, absent/old PC, list, status, compact map toggle, map tap/hold, row selection, cursor/main/locked indicators, Jump, Lock/Unlock, errors | Flatten rows. Keep independent actions and geometry. |
| [A12](ux-android.md#a12--rename-display) | Rename dialog, nickname, original name, reset, Done, Save, Cancel, unsupported or lost target | Keep dialog, add context and counter. |
| [A13](ux-android.md#a13--feedback-and-accessibility) | Seek and video toasts, pad failure, server errors, inline transfer, media, display and keyboard messages, busy states, haptic cues | Route each outcome once. |
| [W0](ux-windows.md#w0--frame-launch-and-connection-status) | EXE and Python launch, taskbar/icon fallback, version, dry run, status dot/headline/subline, starting, waiting, connected, stopped/restart, errors | Resize and wrap. Keep status model. |
| [W1](ux-windows.md#w1--connect-your-phone) | PC name, address, actual port, alternate IPs, offline, PIN on/off, both Copy actions, flash, New and failed save | One pairing section with explicit labels. |
| [W2](ux-windows.md#w2--settings) | Start with Windows, Auto keyboard, Require PIN, Allow text transfer, unavailable, disabled, retained choice, restart and rollback | Keep four switches. Explain dependencies. |
| [W3](ux-windows.md#w3--footer-dialogs-and-keyboard-use) | Footer, X, Hide, minimize, Quit, error message boxes, copy confirmation and failure | Match action to tray availability. |
| [W4](ux-windows.md#w4--tray-notification-and-instance-handoff) | Tray icon, connection dot, tooltip, default Open, status, PC, conditional PIN, Quit, first hide notification, hidden launch, second instance, missing tray/toolkit | Retain OS mechanisms and refresh state. |
| [W5](ux-windows.md#w5--console-help-and-startup-failures) | Console and tray-only modes, help, flags, PIN/no PIN, dry run, logs, startup/fatal errors, console pause, Ctrl+C | Keep public interface and fallback. |

## Shared tokens

Define values once per platform in `ui/theme/Theme.kt` and `gui_window.py`. Use the existing color names where values match. No cross-platform dependency. Android dimensions are dp and text is sp. Windows dimensions and font sizes are CustomTkinter logical units before scaling. Sizes in the specifications are minima unless identified as fixed or capped.

| Role | Value and use |
|---|---|
| Background / pad / surface / raised | `#090B10` / `#0D111A` / `#11151E` / `#1A202E`. Raised for keys, fields and menus. Zero tonal elevation. |
| Main / secondary / disabled | `#E6EAF2` / `#98A4BC` / `#8390A8`. Disabled uses surface, no ripple and disabled semantics. Keep explanations secondary. |
| Accent / on accent / selected / on selected | `#5CA9FF` / `#06162A` / `#1A3557` / `#D6E8FF`. Solid accent for primary actions. Selected uses fill plus check, state text or active icon. |
| Success / pending / error / offline | `#4ADE80` / `#FBBF24` / `#FF6B7A` / secondary. Pair with state text. Windows waiting uses accent. |
| Separator / field edge / focus | `#273145` 1 decorative only / `#72839F` 1 / accent 2 inset, dark ink on accent. No other default button strokes. |
| Spacing / radii | Steps 4, 8, 12, 16, 20, 24. Radius 4 map tiles, 12 controls, 20 panels and dialogs. Circular dots and quick Play only. Native switches, sliders, menus on Windows and OS chrome keep native shapes. |
| Android type | System sans. Title 20/28 semibold, section 16/24 semibold, body 16/24 regular, action 14/20 medium, detail 14/20 regular, compact 12/16 medium. Numbers tabular where supported. |
| Windows type | Existing `_family` order. Title 20 bold, section 16 bold, body 14 regular, action 14 bold, detail 13 regular, PIN 32 bold. Use measured line height and wrap. |
| Interaction | Press uses selected fill, primary press `#4898ED` with dark ink. Windows hover raised → `#273145`, accent → `#7DBBFF`. Keyboard focus always visible. No hover-only actions. |

Use sentence case except proper names, PC, PIN and key names. “Auto keyboard” is the opening policy, “Smart” and “Live” in the editor are typing modes. “Jump to Media” moves the pointer. “Focus video for fullscreen” can foreground a window. “PC volume” is system-wide. Use “Allow text transfer” on both sides. No new settings or wire fields.

Require at least 4.5:1 for normal text and 3:1 for meaningful glyphs and boundaries against their actual backgrounds. Check all enabled, pressed, selected and focused pairs. Keep dynamic text legible without shrinking fonts. Each platform owner records narrow, large-text and failure-state captures with synthetic data, plus input traces for behavior changes. Keep tests and images free of private hostnames, titles, drafts, clipboard data and real PINs.

## Integration scenarios

These are shared acceptance criteria. A owns Compose and ViewModel assertions. B verifies the desktop and existing provider suites. The coordinator compares results after merge. No extension of the production demo provider is required.

| Fixture | Action and required observation |
|---|---|
| Real dry-run loopback, one demo player and three mock displays | In both §E runs check app volume 23 survives seek +15 s. Change a supported monitor to 72% brightness. The TV has no brightness control. Lock to the TV and jump to the demo player. The resulting display snapshot shows the cursor on the TV with lock retained. Assert ordinary F/Esc separately since dry run lacks targeted fullscreen. |
| Two-player snapshots via `LoopbackMockTransport` and existing Python media fakes | Player A plays on desk, B is paused on TV, both locatable. Start Auto with cursor on desk, then move to TV. After the new snapshot both panels show B. Verify command-time cursor routing even between snapshots. Pin A and jump to B from the pad, repeat from Media. Both jumps use B alone, release a conflicting desk lock and leave A pinned. Seek and app volume still target A. System volume remains independent. |
| Same two players, active-window and stale-target variations | With targeting available, fullscreen targets A even with preference off. Simulate focus denied, busy and missing window. No substitute F key. Remove B while chooser is open. No fallback jump to A. Remove pinned A, verify automatic selection and discard stale fullscreen and slider state. Verify same-app sessions with distinct IDs. |
| Older-peer snapshots and missing fields | Omit optional levels, jump capability, fullscreen state, rename and clipboard support independently. Hide unsupported levels and pencil, explain unavailable jump and transfer, show generic fullscreen toggle. Check old media/display command rejection produces update guidance and leaves ordinary input usable. |
| Physical PC and phone after automation | Repeat both jump routes with two real players and different monitors. Compare current pointer, foreground window, keyboard focus, media target and lock before/after each action. Verify real panel brightness, browser mixer versus system output and continued pointer response. Record unsupported hardware separately. |
