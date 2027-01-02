---
type: ux-audit
date: 2027-01-02
product: PcRemote
journey: End-to-End Couch PC/TV Remote (Android) & Windows Companion
platform: android + desktop-native (Windows)
screens: 9 annotated (26+ verified)
findings-critical: 0
findings-major: 9
findings-minor: 7
findings-optional: 4
findings-positive: 8
---

# PcRemote — UX Refinement & Feature Consolidation Audit

> **Status:** Audit and recommendations only — **no source code changed, no build or release performed**. Awaiting explicit user approval of individual recommendations before any implementation begins.
> **Baseline:** Synchronized `main` / `origin/main` at `cf014ca` (runtime code from `0853491` / v1.5.0). Preserves existing visual identity, OLED dark theme, v1 wire contract, and all local untracked files.

---

## Executive Summary

PcRemote already nails its core job: the full-screen low-glare touchpad, lower-thumb quick controls, smooth draw-phase reconnection animations, live multi-display spatial map, Smart/Live native keyboard, two-phone turn handover, and verified in-app updater are cohesive, calm, and genuinely pleasant to use on a couch. However, several rapid feature additions (M7.9–M9.8, browser controls, installed-app discovery, Tailscale, sleep timer, and window management) accumulated **duplicate entry points, inconsistent Back-stack routing, target-size squeezes on the touchpad playback bar, visual collisions, and settings fragmentation** across both Android and Windows.

No critical (S4) blockers were found. The **top three highest-value refinements** are:
1. **Fix touchpad quick-row target sizing, browser dock shifting, and visual collisions (`F-01`, `F-02`, `F-06`)** — bring `QuickRow` playback targets up to 48 dp, prevent toasts from overlapping the open Power menu (and browser overlay from colliding with `Zoomed in 2×`), and keep dock Scroll buttons spatially stable when browser focus changes (while preserving global Back/Forward when auto-show is off).
2. **Deduplicate `Connect to PC`, `Controls`, and `Settings` (`F-03`, `F-07`, `F-08`)** — stop repeating the same PC up to four times on `Connect to PC`, remove duplicate/misplaced rows in `Controls` and `Settings`, remove the misleading `Reconnect` button on a connected-but-locked PC (`F-05`), and fix predictable Back-stack returns (`F-04`).
3. **Streamline Windows Companion Settings and Installed Apps approval (`F-10`, `F-11`)** — compact four single-row section eyebrows so key controls fit above the default 480 × 800 fold, replace raw `shell:AppsFolder\...` URIs and blank focused search boxes, and let owners toggle per-app launch approval inline instead of repeating `Edit → Allow launch → Approve` for every picked app.

---

## Scope, Methodology & Frameworks Used

### Evaluation Approach
1. **Repository & Doc Alignment:** Verified `HEAD == origin/main` (`cf014ca`), read `AGENTS.md`, `CONTEXT.md`, `IMPLEMENTATION_PLAN.md`, `docs/ux-audit.md` (historical M7.7 audit, avoiding repetition), `docs/frontend/keyboard-and-ui.md`, `docs/frontend/in-app-updates.md`, `docs/backend/desktop.md`, and `docs/post-audit-validation.md`.
2. **Visual Verification (Current Renders Only):**
   - **Android:** Verified that Robolectric Compose screenshots in `android/app/build/reports/tests/screenshots/` were generated on `2027-01-02 00:07–00:08` against the exact current UI code (later commits `0853491` and `cf014ca` did not alter Compose layouts). Inspected 20+ current screens across main pad, media, video, jump list, controls, displays, profiles, windows, window details, apps, favorites, keyboard, connection, Tailscale, timer, power, two-phones, settings, shortcuts, quick buttons, and updater.
   - **Windows Companion:** Found `docs/backend/img/desktop-window.png` (`2026-12-24`) was outdated (predating Two phones, Sleep timer, Display profiles, Approved apps, Open windows permissions, and Tailscale). Captured fresh synthetic screenshots non-destructively via `test_synthetic_captures` and an isolated fake-state script (`desktop-window.png`, `waiting-480x780.png`, `win-main-bottom-480x800.png`, `win-permissions.png`, `win-tailscale.png`, `win-apps.png`, `win-picker.png`).
3. **Implementation Flow Tracing:** Traced conditional rendering, Back-navigation stacks, gesture/focus resets, permission states, and settings persistence directly across Kotlin (`android/app/src/main/java/com/pcremote/client/ui/**`, `MainActivity.kt`) and Python (`backend/src/pcremote/gui_*.py`, `tray.py`).
4. **Exact WCAG Contrast Math:** Calculated exact WCAG 2.1 luminance contrast ratios for 25 foreground/background and UI-boundary color pairs from `Theme.kt` and `gui_window.py` rather than guessing contrast visually.

### Skill Evaluation Frameworks Applied (Focused Mode)

Following `.agents/skills/ux-audit/SKILL.md` in focused mode:

| Framework | Applied? | Primary Contribution to This Audit |
| :--- | :--- | :--- |
| **Nielsen's 10 Usability Heuristics** | Yes | Anchored status visibility (`F-02`, `F-05`), real-world language (`F-11`, `F-16`), user control & predictable Back (`F-04`, `F-06`), consistency (`F-08`, `F-13`), error prevention (`F-12`), and minimalism (`F-03`, `F-07`, `F-10`). |
| **Fitts's Law** | Yes | Identified undersized 40–44 dp touchpad playback targets (`F-01`), horizontal Scroll-button shift on browser focus (`F-06`), non-clickable Windows row bodies (`F-10`), and top-bar one-handed reach trade-offs (`O-01`). |
| **Hick's, Miller's, Jakob's & Peak-End Laws** | Yes | Flagged 4× PC repetition (`F-03`), redundant entry points (`F-07`, `F-09`), 3 inconsistent shortcut editors (`F-13`), non-draggable grab bar (`F-14`), and praised calm reconnection/power closure (`P-02`, `P-07`). |
| **WCAG 2.1 (Static + Math Subset)** | Yes | Verified 48 dp target-size violations (`2.5.5`, `F-01`), unlabeled focused search box (`3.3.2`, `F-11`), non-text border contrast below `3.0:1` (`1.4.11`, `F-15`), while confirming all active text passes AA `≥ 4.5:1` (`1.4.3`, `P-01`). |
| **Norman & Shneiderman** | Yes | Surfaced misleading `Reconnect` mapping (`F-05`), fake grab-bar signifier (`F-14`), non-interactive foreground card (`F-09`), immediate dropdown display switch (`F-12`), and Back-stack control breaks (`F-04`). |
| **Bastien & Scapin / Gerhardt-Powals / Tognazzini** | Yes | Evaluated information density & grouping (`F-08`, `F-10`), workload reduction in app approval (`F-11`), spatial stability (`F-06`), and explicit data preservation (`P-05`, `P-06`). |
| **Gestalt Principles** | Yes | Caught figure/ground toast collisions (`F-02`), proximity mismatch of Windows security note (`F-10`), and grouping mismatch in Android Settings & Apps (`F-08`, `O-02`). |
| **Content Design Heuristics** | Yes | Identified terminology drift (`"Application"` vs `"<App> only"`, `PC Edit` vs `PC edit`), vague labels (`"Permissions"`, `"Hide"`), jargon leaks (`shell:AppsFolder\...`), and couch-hostile copy (`"Exit fullscreen on the PC"`) (`F-08`, `F-10`, `F-11`, `F-16`). |
| **Cialdini / Fogg Conversion Model** | Skipped | Explicitly excluded per prompt — irrelevant to a personal, zero-monetization home utility. |

### Limitations (Not Assessable Without Physical Hardware)
- **Physical ergonomics & reach:** Actual one-handed thumb stretch on 6.3–6.8" phones during couch posture, palm-rejection feel, and grip shifts cannot be measured statically.
- **Live assistive technologies:** TalkBack (Android) and Windows Narrator focus-ring traversal order, live-region timing, and spoken verbosity were not executed on live devices.
- **Dynamic motion & real IME behavior:** Actual 60–120 Hz frame feel, Gboard/Samsung Keyboard slide-in latency, composition edge cases, and three-finger Android OEM system-gesture conflicts require on-device checks.
- **Living-room TV viewing distance:** Real-world legibility of the Windows companion at 2–3 m on a 55" 4K TV (300% DPI scaling) and actual CustomTkinter hover/focus feel require live visual checks.

---

## Findings Overview

Severity uses Nielsen's 0–4 scale (`S4` Critical · `S3` Major · `S2` Minor · `S1` Cosmetic · `✓` Positive). Every finding is labeled **Confirmed** (directly verified in code + rendered evidence) or **Subjective / Needs Validation** (trade-off dependent on user preference).

| ID | Sev | Category | Platform | Check | Summary | Status | Key Heuristics |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- | :--- |
| **F-01** | S3 | High-Value | Android | `TOUCH-TARGET` | `QuickRow` playback targets (`40–44 dp`) and media pills (`44 dp`) fall below 48 dp with 0 dp gaps | Confirmed | Fitts's Law, WCAG 2.5.5, Nielsen #5 |
| **F-02** | S3 | High-Value | Android | `STATE-GAP` | Floating toasts collide with open Power menu; Browser overlay collides with `Zoomed in 2×` pill | Confirmed | Nielsen #1/#8, Gestalt: Figure/Ground |
| **F-03** | S3 | High-Value | Android | `OVERLOAD` | `Connect to PC` repeats the same PC up to 4× (Local+Tailscale), highlights `Reconnect` while connected, and buries `Nearby PCs` on first launch | Confirmed | Hick's Law, Nielsen #8, G-P #3/#8 |
| **F-04** | S3 | High-Value | Android | `NAVIGATION` | Hardcoded `TIMER → POWER` and cross-panel `Displays ↔ Windows` / `Quick actions` Back jumps break return expectations | Confirmed | Nielsen #3/#4, Shneiderman #7, Tog: Navigation |
| **F-05** | S3 | High-Value | Android | `CTA-AMBIGUITY` | Misleading `Reconnect` button shown while still connected to a Locked / Sleeping / Shutting-down PC | Confirmed | Nielsen #1/#5, Norman: Mapping, Content #7 |
| **F-06** | S3 | High-Value | Android | `OVERLOAD` | Browser focus shifts dock Scroll buttons (4→6 items), and `Show automatically = Off` disables global Back/Forward outside browsers | Confirmed | Fitts's Law, Nielsen #3/#4, Shneiderman #1 |
| **F-07** | S3 | Consolidation | Android | `OVERLOAD` | `Controls` duplicates top-bar `Displays` & `Power & timer`, duplicates `Good Night`, and mixes non-immediate "Quick actions" next to 1-tap Favorites | Confirmed | Hick's Law, Norman: Conceptual Model, Nielsen #8 |
| **F-08** | S3 | Consolidation | Android | `PATTERN-DRIFT` | `Settings` mixes unrelated controls under `Video and displays`, duplicates `Connect to PC`/`Switch PC`, omits divider, and mirrors 3 inline controls with label drift | Confirmed | Gestalt: Common Region, Nielsen #4/#8, Content #5 |
| **F-11** | S3 | Workflow | Windows | `FORM-FRICTION` | Installed apps picker hides search label on focus, exposes `shell:AppsFolder\...` URIs, and requires N × `Edit → Allow → Approve` loops | Confirmed | Nielsen #2/#7, WCAG 3.3.2, G-P #1, Content #2 |
| **F-09** | S2 | Consolidation | Android | `OVERLOAD` | `Windows → Active` duplicates blind `Move window left/right` above direct display buttons and leaves `Foreground window` card non-interactive | Confirmed | Hick's Law, Norman: Affordances, Nielsen #7 |
| **F-10** | S2 | Consolidation | Windows | `HIERARCHY-FLAT` | Four 1-row eyebrows push sub-pages below 480×800 fold; vague `"Permissions"` title; stranded bottom note; small `Open`-only click target | Confirmed | Gestalt: Proximity, Fitts's Law, B&S: Density |
| **F-12** | S2 | Workflow | Both | `ERROR-PREVENTION` | `Display profiles` primary dropdown triggers immediate live switch without preview; `Hide/Show layout` sits at bottom of `Displays` | Confirmed | Nielsen #4/#5, Norman: Constraints, Fitts's Law |
| **F-13** | S2 | Workflow | Android | `PATTERN-DRIFT` | Three different shortcut customization patterns (`Favorites`, `Keyboard shortcuts`, `Browser controls`), plus extra launch confirm in `Apps` | Confirmed | Nielsen #4/#7, Jakob's Law, Shneiderman #1 |
| **F-14** | S2 | QoL | Android | `FAKE-AFFORDANCE` | `WorkPanel` draws a non-draggable `GrabBar` identical to swipeable `ModalPanel`; absent on `Media` and `Keyboard` | Confirmed | Norman: Signifiers, Jakob's Law, Nielsen #4 |
| **F-15** | S2 | QoL | Both | `CONTRAST-FAIL` | Non-text UI borders & off-switch tracks fall below WCAG 1.4.11 `3.0:1` (`1.50:1–2.93:1`), while all active text passes AA | Confirmed | WCAG 1.4.11, Tog: Readability |
| **F-16** | S2 | QoL | Both | `CONTENT` | Targeted copy, icon & loading polish: Live `"Hide"`, `PC Edit` casing, `"Exit fullscreen on the PC"`, reused Browser icons, Tailscale Copy/confirm, static `"Asking the PC…"` | Confirmed | Content #2/#3/#5/#6, Nielsen #1/#4/#9 |
| **O-01** | S1 | Optional | Android | `TOUCH-TARGET` | Top-bar icon reach on tall phones & sliders-icon ambiguity for `Controls` | Subjective | Fitts's Law, Norman: Signifiers |
| **O-02** | S1 | Optional | Android | `HIERARCHY-FLAT` | Reorder `Apps → Destination display` below `Favorites` to match functional scope | Subjective | Gestalt: Proximity & Common Region |
| **O-03** | S1 | Optional | Android | `PATTERN-DRIFT` | Evaluate `Displays` row-tap (select only) vs `Jump` button split | Subjective | Norman: Conceptual Model, Jakob's Law |
| **O-04** | S1 | Optional | Android | `OVERLOAD` | Evaluate `Media → Video` dual fullscreen buttons (`Toggle` + `Exit`) vs single state-aware toggle | Subjective | Hick's Law, Nielsen #5 |

---

## Annotated Visual Evidence

All annotated assets are stored in [docs/ux-refinement-audit/assets/](ux-refinement-audit/assets/) (color key: **Orange** = S3 Major · **Amber** = S2 Minor · **Blue** = S1 Optional · **Green** = Positive).

| Android Main Touchpad (`F-01`, `F-06`, `O-01`, `P-01`) | Power Menu Toast Collision (`F-02`, `F-07`) | Controls Hub Overlap (`F-07`, `F-14`) |
| :---: | :---: | :---: |
| ![Main annotated](ux-refinement-audit/assets/match-home-annotated.png) | ![Power menu annotated](ux-refinement-audit/assets/match-power-menu-annotated.png) | ![Controls annotated](ux-refinement-audit/assets/match-controls-0-annotated.png) |

| Connect to PC 4× Repetition (`F-03`) | Settings Organization (`F-08`) | Windows Active Redundancy (`F-04`, `F-09`) |
| :---: | :---: | :---: |
| ![Connect annotated](ux-refinement-audit/assets/393-connect-both-annotated.png) | ![Settings annotated](ux-refinement-audit/assets/match-settings-2-annotated.png) | ![Windows annotated](ux-refinement-audit/assets/match-windows-0-annotated.png) |

| Locked PC Misleading Action (`F-05`) | Windows Settings Density & Borders (`F-10`, `F-15`) | Windows Installed Picker (`F-11`) |
| :---: | :---: | :---: |
| ![Locked annotated](ux-refinement-audit/assets/power-locked-annotated.png) | ![Windows bottom annotated](ux-refinement-audit/assets/win-main-bottom-480x800-annotated.png) | ![Windows picker annotated](ux-refinement-audit/assets/win-picker-annotated.png) |

---

## 1. High-Value UX Refinements

### F-01 · Undersized, tightly packed targets on the main Touchpad Quick Playback row (`QuickRow`) and Media controls
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `TOUCH-TARGET` · **Heuristics:** Fitts's Law, WCAG 2.5.5, Nielsen #4/#5, Tog: Efficiency.
- **Current behavior and identified problem:** On the main screen's lower playback strip (`QuickRow`), the most frequently tapped couch controls are narrower than Android's 48 dp touch-target floor and packed directly edge-to-edge with zero spacing: `PLAY_WIDTH = 44.dp`, `FULLSCREEN_WIDTH = 44.dp`, and `−15s` / `+15s` only wrap below `40.dp`. In `MediaSheet`, the source-switcher pill (`CountButton`) and `VolumeSection` segments (`Whole PC` / `<App> only`) are `44.dp` tall, and `Kit.kt`'s shared `Segments` defaults to `46.dp`. When watching TV in a dim room, hitting `+15s` instead of `Pause` or `Fullscreen` is an avoidable mis-tap hazard.
- **Supporting evidence & affected screens:** [QuickRow.kt](../android/app/src/main/java/com/pcremote/client/ui/media/QuickRow.kt#L31-L72), [MediaSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/media/MediaSheet.kt#L91), [VolumeSection.kt](../android/app/src/main/java/com/pcremote/client/ui/media/VolumeSection.kt#L77), [Kit.kt](../android/app/src/main/java/com/pcremote/client/ui/Kit.kt#L190); annotated in `match-home-annotated.png`.
- **Proposed refinement:** Raise `PLAY_WIDTH`, `FULLSCREEN_WIDTH`, and the `QuickRow` seek wrap threshold to `48.dp` (keeping the visual 44 dp circular Play pill centered inside a 48 dp hit box if desired, and using the existing clean 2-row wrap slightly earlier on 320–360 dp phones when `JumpChoice` is split). Raise `MediaSheet`'s `CountButton`, `VolumeSection`'s `Segment`, and `Kit.kt`'s `Segments` default `heightIn(min = ...)` from `44–46.dp` to `48.dp`.
- **Expected UX benefit:** Fewer accidental seeks/fullscreen toggles during one-handed dark-room playback and uniform 48 dp touch compliance across every media control.
- **Before / after interaction steps:** Same 1-tap actions, with larger hit zones and fewer error-recovery taps.
- **Complexity & regression risk:** **S (Low)** — isolated dimension constants; verify narrow (`320 dp`) and `1.5×/2×` font-scale screenshot tests (`MediaPolishTest`, `MediaScreenshotTest`).
- **Trade-offs:** On 360 dp phones with 2+ media sources, `QuickRow` may wrap `Jump` onto a second compact line slightly more often, taking ~52 dp of extra pad height while media is playing.
- **Priority & worth implementing?** **High — Yes**, especially raising `44/46 dp → 48 dp` on `Play`, `Fullscreen`, `MediaSheet` pills, and `Segments` (keeping visual proportions virtually identical).

---

### F-02 · Visual collisions: Toast notices overlap the open Power menu; Browser overlay overlaps `Zoomed in 2×`
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `STATE-GAP` · **Heuristics:** Nielsen #1/#8, Gestalt: Figure/Ground, B&S: Guidance/Legibility.
- **Current behavior and identified problem:**
  1. `MainActivity` displays top-center floating `Notice` toasts whenever `!panel && !modal`. Because `PowerMenu` is rendered inside `TouchpadScreen` and is **not** included in `panel`, any active toast (e.g., `"Timer started on the PC"`, `"Seek unavailable"`) renders at `top = 72.dp` **directly on top of `PowerMenu`'s top `Lock` row**, obscuring its label and icon.
  2. When `BrowserPlacement.OVERLAY` is enabled and `Zoom 2×` is active, both `BrowserButtons` (`Alignment.TopCenter`, `padding(8.dp)`) and `PadNotes`'s `"Zoomed in 2×"` badge (`Alignment.TopCenter`, `padding(top = 16.dp)`) occupy the exact same top-center coordinates inside the touchpad.
- **Supporting evidence & affected screens:** [MainActivity.kt](../android/app/src/main/java/com/pcremote/client/MainActivity.kt#L130-L132) & [L346-L348](../android/app/src/main/java/com/pcremote/client/MainActivity.kt#L346-L348), [TouchpadScreen.kt](../android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt#L343-L353) & [L406-L410](../android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt#L406-L410); visually confirmed in `match-power-menu-annotated.png`.
- **Proposed refinement:**
  1. Include `uiState.power.menuOpen` in the condition that either suppresses or bottom-anchors floating toasts while the Power menu is open (or offset the toast below/beside the menu).
  2. Offset `"Zoomed in 2×"` below the browser overlay bar (`top = if (overlay) 64.dp else 16.dp`) when both are visible.
- **Expected UX benefit:** Zero obscured actions in the Power menu and clean readability when combining Browser overlay + Magnifier zoom.
- **Complexity & regression risk:** **S (Very Low)** — 2-line layout condition guards with straightforward Compose UI tests.
- **Trade-offs:** None.
- **Priority & worth implementing?** **High — Yes (Quick Win)**; unambiguously confirmed visual bug.

---

### F-03 · `Connect to PC` repeats the same PC up to 4 times, highlights `Reconnect` while connected, and buries `Nearby PCs` on first launch
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `OVERLOAD` / `CTA-AMBIGUITY` · **Heuristics:** Hick's Law, Nielsen #6/#8, Gerhardt-Powals #3/#8, Gestalt: Common Region.
- **Current behavior and identified problem:**
  1. When a single PC has both a Local and Tailscale route saved, `ConnectionSheet` displays `LIVING-ROOM-PC` **four separate times**: (a) inside `CurrentPc` (which already includes a `Local | Tailscale` toggle and `Forget PC`), (b) inside `Remote access` (`Tailscale · living-room.home.ts.net`), (c) again under `Saved PCs` (because `otherPcs` only filters out the active `(host, port)`, not the paired alternate route of the same PC!), and (d) a fourth time under `Nearby PCs` with no "Connected" indicator.
  2. While already healthy and `Connected · Local`, `CurrentPc` displays both `Disconnect` and a blue-highlighted `Reconnect` button — giving primary visual emphasis to reconnecting an already live session.
  3. On first launch (`No saved PC`, `393-connect-nothing.png`), an empty `"No saved PC"` card and `"Remote access (Tailscale · not set up)"` sit above `"Nearby PCs"`, pushing the primary first-time onboarding action (tapping your home PC) halfway down the sheet.
- **Supporting evidence & affected screens:** [ConnectionSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/connection/ConnectionSheet.kt#L78-L96) & [L146-L158](../android/app/src/main/java/com/pcremote/client/ui/connection/ConnectionSheet.kt#L146-L158); annotated in `393-connect-both-annotated.png` and verified in `393-connect-nothing.png`.
- **Proposed refinement:**
  1. When `CurrentPc` already shows the `Local | Tailscale` switcher for the active PC, exclude its paired alternate route from `Saved PCs` (its remote endpoint remains manageable/forgettable via `Remote access`, and its active route via `CurrentPc → Forget PC`).
  2. In `Nearby PCs`, mark the currently connected host as `"Connected"` (non-clickable or clearly badged) rather than repeating it as an identical clickable `>` entry.
  3. When `Connected` and healthy (`power.stage == null`), hide `Reconnect` (or demote it to secondary/overflow) so `Disconnect` is the clean, unambiguous session action.
  4. When `currentHost == null` (first-time setup), place `Nearby PCs` first and tuck `Remote access (Tailscale)` below `Nearby PCs` (next to `Manual connection`).
- **Expected UX benefit:** Cuts visual clutter in `Connect to PC` nearly in half for Local+Tailscale users and puts first-time LAN discovery immediately at the top of the sheet.
- **Before / after interaction steps:**
  - *Before (first launch):* Open Connect → scan past `"No saved PC"` card → scan past `"Remote access"` → tap PC in `Nearby PCs`.
  - *After (first launch):* Open Connect → tap PC immediately at top in `Nearby PCs`.
  - *Before (Local+Tailscale connected):* Scan 4 cards for `LIVING-ROOM-PC` and wonder why `Reconnect` is highlighted blue while already connected.
  - *After:* One unified `CurrentPc` card (`Local | Tailscale` + `Disconnect` + `Forget PC`), `Remote access` for configuration, and `Saved PCs` / `Nearby PCs` showing only *other* PCs (or a clear `Connected` badge).
- **Complexity & regression risk:** **M (Low–Medium)** — update list filtering and tests in `ForgetPcTest` / `ConnectionSheetTest` so forgetting a remote address remains clearly reachable (via `Remote access → Forget remote address` or when switched to the Tailscale route).
- **Trade-offs:** Users who want to forget the *inactive* Tailscale route while connected locally will tap `Remote access → Forget remote address` (2 taps instead of 1 inline `Forget PC` in `Saved PCs`).
- **Priority & worth implementing?** **High — Yes**.

---

### F-04 · Unexpected Back-navigation jumps across `Sleep timer`, `Quick actions`, `Displays`, and `Windows`
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `NAVIGATION` · **Heuristics:** Nielsen #3/#4, Shneiderman #1/#7, Jakob's Law, Tog: Explorable Interfaces & Visible Navigation.
- **Current behavior and identified problem:** Navigation Back does not always return to where the user came from:
  1. `RemoteViewModel.controlsBack()` hardcodes `ControlsPage.TIMER → ControlsPage.POWER` whenever power actions exist. Opening Sleep timer from **Header Power icon → Sleep timer**, from **Controls → Quick actions → Good Night**, or from **Controls → Active Timer → Edit** and pressing Back unexpectedly drops the user into `Controls → Power & timer` instead of returning to the touchpad or `Controls HOME`.
  2. Tapping **Controls → Quick actions → Desktop / Cinema** opens `Display profiles` + a preview modal; cancelling the preview leaves the user stranded in `Display profiles` (requiring 2 additional Back taps through `Displays` to return to `Controls`).
  3. Cross-jumping via **Displays → Window controls** or **Windows → Manage displays** drops the originating panel from the Back stack and routes Back to `Controls HOME`.
- **Supporting evidence & affected screens:** [RemoteViewModel.kt](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt#L1359-L1372), [L1482-L1485](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt#L1482-L1485), [L1523-L1533](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt#L1523-L1533), [L2051-L2059](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt#L2051-L2059); annotated in `match-windows-0-annotated.png`.
- **Proposed refinement:** Reuse the existing `controlsTrail` stack (`openFromHere`) consistently for `TIMER` and `FAVORITES`, and track the true origin for `openTimer()` (direct from Power menu → Back closes panel), `openProfileFromControls()` (cancelling preview returns straight to `Controls`), and `Displays ↔ Windows` cross-links (or remove redundant cross-links if `Controls` is simplified per `F-07`).
- **Expected UX benefit:** Every Back gesture or header Back arrow deterministically reverses the user's last navigation step.
- **Before / after interaction steps:**
  - *Before (`Power menu → Sleep timer`, then back out):* Tap Power → Sleep timer → Back *(lands in Controls Power & timer!)* → Back *(lands in Controls Home)* → Back *(back to Touchpad)* = **3 Back presses**.
  - *After:* Tap Power → Sleep timer → Back *(back to Touchpad)* = **1 Back press**.
  - *Before (`Controls → Desktop`, then Cancel):* Tap Desktop → Cancel *(lands in Display profiles)* → Back *(Displays)* → Back *(Controls)* = **3 steps to undo 1 tap**.
  - *After:* Tap Desktop → Cancel *(back in Controls)* = **1 step**.
- **Complexity & regression risk:** **S–M (Low)** — uses the existing `controlsTrail` pattern already proven for `APP_WINDOWS` and `WINDOW`; update Back assertions in `ControlsTest` / `TimerScreenTest`.
- **Trade-offs:** None.
- **Priority & worth implementing?** **High — Yes**.

---

### F-05 · Misleading `Reconnect` button while still connected to a Locked, Sleeping, or Shutting-down PC
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `CTA-AMBIGUITY` · **Heuristics:** Nielsen #1/#2/#5, Norman: Mapping & Feedback, Shneiderman #3, Content #7.
- **Current behavior and identified problem:** `PowerNotice` displays a prominent `Reconnect` button whenever `attempts == null`, including during `PowerStage.LOCKED`, `GOING_TO_SLEEP`, and `SHUTTING_DOWN` — states where the WebSocket is **still connected**. When the PC is locked (`lock_state: true`), tapping `Reconnect` tears down and re-opens the WebSocket to the exact same locked PC, which immediately reports `lock_state: true` again and returns the user to the identical `"The PC is locked"` screen.
- **Supporting evidence & affected screens:** [PowerMenu.kt](../android/app/src/main/java/com/pcremote/client/ui/power/PowerMenu.kt#L118-L132), [RemoteViewModel.kt](../android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt#L1239-L1251); annotated in `power-locked-annotated.png`.
- **Proposed refinement:**
  - For `PowerStage.LOCKED` (still connected): omit `Reconnect` and display calm status text (e.g., `"Connected · Waiting for Windows sign-in"` — unlocking the PC automatically clears the notice via `lock_state: false`). Optionally show a subtle `"Switch PC"` link if the user has multiple PCs.
  - For `GOING_TO_SLEEP` and `SHUTTING_DOWN` (in-flight transition while socket is still alive): show a calm progress indicator (`SpinningLoader` + status) instead of `Reconnect`; reveal `Reconnect` only once the PC reaches an actual offline stage (`ASLEEP`, `HIBERNATING`, `OFF`, or cancelled/timed-out `RESTARTING`).
- **Expected UX benefit:** Eliminates a dead-loop action and communicates truthful connection state.
- **Complexity & regression risk:** **S (Very Low)** — conditional render inside `PowerNotice` based on `stage.isOffline` / `connectionState !is Connected`; update `PowerMenuTest` / `PowerScreenTest`.
- **Trade-offs:** If a buggy PC somehow missed sending `lock_state: false`, the user can still tap the top-bar PC status pill to open `Connect to PC` and reconnect manually.
- **Priority & worth implementing?** **High — Yes (Quick Win)**.

---

### F-06 · Browser focus shifts dock Scroll buttons horizontally (4→6 items), and `Show automatically = Off` disables global Back/Forward
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `OVERLOAD` / `B&S: Explicit Control` · **Heuristics:** Fitts's Law (spatial memory), Nielsen #3/#4/#5, Shneiderman #1/#7, Norman: Mapping.
- **Current behavior and identified problem:**
  1. With default `BrowserPlacement.DOCK` (`Navigation row`), focusing or unfocusing Chrome/Edge/Brave dynamically morphs the top dock row between **4 buttons** (`[Back | Forward | Scroll↑ | Scroll↓]`, ~74–92 dp each) and **6 buttons** (`[Back | Forward | Close tab | More | Scroll↑ | Scroll↓]`, shrinking to ~49–61 dp each) — shifting `Scroll↑` and `Scroll↓` to the right right under the user's thumb whenever a browser window gains or loses focus (or on a media poll update).
  2. When the user turns **`Show automatically` OFF** in `Settings → Browser controls` (expecting persistent controls), `QuickControlsDock` keeps `BrowserButtons` mounted with `enabled = ref.isNotEmpty()` (`false` outside Chrome/Edge/Brave) **instead of falling back to global `Back` / `Forward`**. This silently breaks global Back/Forward in File Explorer, Spotify, Steam, Firefox, etc.!
- **Supporting evidence & affected screens:** [QuickControlsDock.kt](../android/app/src/main/java/com/pcremote/client/ui/controls/QuickControlsDock.kt#L53-L68), [BrowserControls.kt](../android/app/src/main/java/com/pcremote/client/ui/controls/BrowserControls.kt#L31-L43), [TouchpadScreen.kt](../android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt#L108-L111); annotated in `match-home-annotated.png`.
- **Proposed refinement:**
  1. **Bug fix (immediate):** When `browserRef.isEmpty()` and `automatic == false`, allow `BrowserAction.BACK` and `BrowserAction.FORWARD` slots to fall back to standard global `browser_back` / `browser_forward` keys (or revert those slots to working global Back/Forward) instead of disabling them.
  2. **Spatial stability refinement:** Split the top dock row into two stable visual groups — keep `[Scroll↑ | Scroll↓]` anchored at a fixed right-side width (matching the bottom row's `[Volume | Keyboard]` rhythm or fixed `weight(2f)`), while the left `weight(2f)` group swaps cleanly between `[Back | Forward]` and compact browser actions (or default to `[Back | Forward]` + a single `More` button that only uses 3 slots instead of 4, keeping every target ≥ 58 dp and keeping `Scroll↑/↓` in the exact same horizontal coordinates 100% of the time!).
- **Expected UX benefit:** Preserves muscle memory for `Scroll↑/↓` during couch browsing and stops `Show automatically = Off` from breaking Back/Forward in non-Chromium apps.
- **Complexity & regression risk:** **S–M (Low)** — layout weight adjustment in `QuickControlsDock.kt` and fallback dispatch when `ref.isEmpty()`.
- **Trade-offs:** Keeping `[Scroll↑ | Scroll↓]` fixed at 50% width reduces horizontal width for 4 browser buttons if all 3 quick slots + `More` stay on the left; offering 2 quick slots + `More` (or a fixed 2:1 split where `Scroll↑/↓` stays fixed at `weight(2f)` vs `weight(3f)` on the left) balances target size and stability.
- **Priority & worth implementing?** **High — Yes** (especially the global Back/Forward fallback bug fix and Scroll anchor stability).

---

## 2. Feature & Control Consolidation Opportunities

### F-07 · Redundant entry points and mismatched mental model inside `Controls`
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `OVERLOAD` / `PATTERN-DRIFT` · **Heuristics:** Hick's Law, Nielsen #4/#8, Norman: Conceptual Model, Gerhardt-Powals #3/#8, Content #5.
- **Current behavior and identified problem:**
  1. **Duplicate top-bar destinations:** `Displays` and `Power` (which already contains `Lock`, `Sleep`, `Restart`, `Shut down`, **and** `Sleep timer`) sit 1 tap away in `TopStatusBar`. Inside `Controls`, both `Displays` and `Power & timer` are duplicated again, making `Controls` feel like a second copy of the header.
  2. **Duplicate `Good Night`:** `Good Night` appears in **two places inside `Controls`** — under `QUICK ACTIONS` on `Controls HOME` **and** under `LATER` inside `Controls → Power & timer`.
  3. **Mental-model clash in `QUICK ACTIONS`:** On `Controls HOME` (`match-controls-0-annotated.png`), `Favorites` at the top execute immediately on tap 1, while `QUICK ACTIONS` (`Cinema`, `Desktop`, `Good Night`) at the bottom look like action tiles yet **never execute on tap 1** (`Good Night` opens a prefilled form requiring `Review timer → Start timer`, i.e. 3 taps + confirmation; `Desktop`/`Cinema` open `Display profiles` + preview modal).
- **Supporting evidence & affected screens:** [TopStatusBar.kt](../android/app/src/main/java/com/pcremote/client/ui/touchpad/TopStatusBar.kt#L54-L62), [ControlsSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/controls/ControlsSheet.kt#L139-L217); annotated in `match-controls-0-annotated.png` and `match-power-menu-annotated.png`.
- **Proposed consolidation:**
  1. Remove the duplicate `Good Night` entry from `Controls → Power & timer` (keep it only in `Quick actions`, or rename `Quick actions` to **`Presets`** / **`Shortcuts`** with subtle subtitles like `"Preview layout"` / `"Sleep in 30 min"` so expectations match reality).
  2. Streamline `Good Night` to jump directly into the **review confirmation sheet** (`"Sleep in 30 min · Ends around 12:37 AM"`, with an `Edit duration` link and `Start timer` primary button) — cutting 2 taps while preserving explicit confirmation!
  3. Evaluate whether `Controls HOME` needs `Power & timer` as a full separate sub-page when the header `Power` menu already offers all 4 power actions + `Sleep timer`: keeping a single direct **`Sleep timer`** entry in `Controls` (showing the live countdown when running, and keeping `Lock/Sleep/Restart/Shut down` exclusively in the header `Power` menu) eliminates an entire redundant sub-page (`ControlsPage.POWER`) while keeping `Sleep timer` 1 tap closer! *(Note: if the user uses `LastButton = Controls` for one-handed access without reaching the top bar, keeping `Power` in `Controls` is a valid trade-off — documented below.)*
- **Expected UX benefit:** Fewer duplicate menus, honest action labels, and 1–2 fewer taps for bedtime sleep timer activation.
- **Before / after interaction steps (`Good Night`):**
  - *Before:* Tap Controls → tap `Good Night` → tap `Review timer` → tap `Start timer` (**4 taps**, plus Back lands in `Power & timer`).
  - *After:* Tap Controls → tap `Good Night` → tap `Start timer` (with `Change time` option if needed) (**3 taps**, Back returns cleanly to `Controls`).
- **Complexity & regression risk:** **M (Low–Medium)** — updates `ControlsSheet.kt` and `ControlsTest` / `TimerScreenTest`; zero wire protocol changes.
- **Trade-offs:** Removing `Power & timer` or `Displays` from `Controls` would require users who configured `LastButton = Controls` (for one-handed bottom access) to reach the top bar for Power/Displays. **Recommendation:** Keep `Displays` if `LastButton = Controls` is retained, or keep `Power & timer` compact while definitely deduplicating `Good Night` and clarifying `Quick actions`!
- **Priority & worth implementing?** **High — Yes** (definitely deduplicate `Good Night`, clarify `Quick actions`, and cut the extra `Review timer` step; optionally consolidate `ControlsPage.POWER` based on user preference).

---

### F-08 · Android `Settings` mixes unrelated controls under `Video and displays`, duplicates `Connect to PC`/`Switch PC`, and mirrors 3 inline controls with label drift
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `OVERLOAD` / `PATTERN-DRIFT` · **Heuristics:** Gestalt: Common Region & Grouping, Nielsen #4/#6/#8, Content #5/#9, B&S: Grouping/Distinction & Consistency.
- **Current behavior and identified problem:**
  1. **Grab-bag `VIDEO AND DISPLAYS` section (`match-settings-2-annotated.png`):** Houses five unrelated items together: `Focus video for fullscreen` (video), `Media volume` (audio duplicate), `Displays` (3rd navigation jump to a working panel, not a setting), `Quick buttons` (touchpad bottom-right button!), and `Browser controls` (touchpad dock / browser shortcuts!).
  2. **Terminology drift on `Media volume`:** `MediaSheet` labels the two choices **`Whole PC`** and **`<App> only`**; `Settings` labels the exact same setting **`Whole PC`** and **`Application`**.
  3. **Duplicate `CONNECTION` buttons & missing divider:** There is no `Rule()` divider between `Browser controls` and `CONNECTION`. Under `CONNECTION`, when connected, **both** `Connect to PC · Connected · DESKTOP-EJ70I1V >` **and** `Switch PC` execute the exact same `onSwitchPc` callback (opening `ConnectionSheet`). When disconnected, `Connect to PC >` displays a navigation chevron (`>`) yet executes an immediate `onReconnect` instead of navigating!
  4. **Undescribed inline duplicates in `KEYBOARD`:** `Auto Enter` and `Live typing preview` duplicate toggles already right in `KeyboardSheet` and pass empty description strings (`""`), giving no explanation of what they do.
- **Supporting evidence & affected screens:** [SettingsSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/connection/SettingsSheet.kt#L194-L221); annotated in `match-settings-2-annotated.png`.
- **Proposed consolidation:**
  1. **Regroup Settings cleanly (preserving exact visual style):**
     - `TOUCHPAD` (Pointer sensitivity, Scroll speed, Natural scrolling, Haptic feedback, **Quick buttons**, **Browser controls**)
     - `GESTURES` (Two-finger tap, Three-finger tap, Three-finger swipe, Double tap to lock drag, Reset gestures)
     - `KEYBOARD` (Auto keyboard, Keyboard shortcuts; add 1-line subtitles to `Auto Enter` / `Live typing preview` — or remove them from Settings if inline keyboard toggles suffice)
     - `MEDIA & VIDEO` (Focus video for fullscreen; rename `"Application"` → `"Playing app"` to match `MediaSheet`, or remove duplicate if `MediaSheet` toggle suffices; **remove the redundant `Displays` navigation jump** from Settings since Displays is already in Top Bar and Controls)
     - *(add `Rule()`)* `CONNECTION` — **single row** `Connect to PC` (always opens `ConnectionSheet`, matching its `>` chevron); remove redundant `Switch PC` button!
     - `UPDATES` (`Check for updates`)
- **Expected UX benefit:** Every setting sits under the category a user naturally expects, eliminates 2 redundant rows (`Displays` link + duplicate `Switch PC`), fixes chevron honesty, and unifies volume terminology.
- **Complexity & regression risk:** **S (Low)** — pure reorganization in `SettingsSheet.kt` with corresponding test-tag checks in `ControlsTest` / `MockupMatchTest`.
- **Trade-offs:** Users accustomed to tapping `Settings → Displays` will use the top-bar `Displays` chip (1 tap instead of 3) or `Controls → Displays` (2 taps instead of 3).
- **Priority & worth implementing?** **High — Yes**.

---

### F-09 · `Windows → Active` duplicates blind `Move window left/right` above direct display buttons and leaves `Foreground window` non-interactive
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `OVERLOAD` · **Heuristics:** Hick's Law, Nielsen #7/#8, Norman: Affordances, Gerhardt-Powals #3.
- **Current behavior and identified problem:**
  1. On a modern PC (`desk.offered && displays.hasList`), `Windows → Active` (`match-windows-0-annotated.png`) shows `Move window left` and `Move window right` (blind `Win+Shift+Arrow` keystrokes that ignore mixed-DPI size preservation) directly above the exact **`MOVE ACTIVE WINDOW TO: [1 · Main] [2 · Bal] [3 · TCL TV]`** buttons. Having two competing move methods stacked together creates ambiguity.
  2. The **`FOREGROUND WINDOW`** card (`Brave · 1 · Main`) looks like a standard list row, yet cannot be tapped even when `window_actions` is enabled — to minimize, maximize, or close the front window, the user must switch to `By display`, locate the same window again, and tap it.
- **Supporting evidence & affected screens:** [WindowsPanel.kt](../android/app/src/main/java/com/pcremote/client/ui/windows/WindowsPanel.kt#L67-L109); annotated in `match-windows-0-annotated.png`.
- **Proposed consolidation:**
  1. Show `Move window left` / `Move window right` **only as fallback** when `desk.offered` is false (older PCs or Tailscale), keeping `Previous app` and `Show desktop` as a clean 2-button row above `MOVE ACTIVE WINDOW TO` on modern LAN PCs.
  2. When `list.allowed == true && list.canAct == true` and the foreground window matches a listed window, make the `FOREGROUND WINDOW` card tappable (with a `>` chevron) to open `Window details` directly!
- **Expected UX benefit:** Removes 2 redundant buttons from the common LAN view and turns the Foreground Window card into a 1-tap gateway to Minimize/Maximize/Close.
- **Before / after interaction steps (close/minimize front window from `Windows → Active`):**
  - *Before:* Tap `By display` → find front window → tap window → tap Minimize/Close (**4 taps**).
  - *After:* Tap `Foreground window` card → tap Minimize/Close (**2 taps**).
- **Complexity & regression risk:** **S–M (Low)** — conditional grid in `WindowsPanel.kt`; foreground-to-ref lookup already exists in `WindowListUiState`.
- **Trade-offs:** Power users who deliberately prefer `Win+Shift+Arrow` (e.g., snapping across virtual monitors) can still access it via `Keyboard → PC edit` (or keep it if preferred).
- **Priority & worth implementing?** **Medium — Yes**.

---

### F-10 · Windows Companion `Settings` uses 4 single-row sections pushing all sub-pages below the 480×800 fold, uses a vague `"Permissions"` title, and limits click targets to small `Open` buttons
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `OVERLOAD` / `HIERARCHY-FLAT` · **Heuristics:** Gestalt: Proximity & Common Region, Fitts's Law, Nielsen #2/#8, B&S: Information Density, Content #1/#5.
- **Current behavior and identified problem:**
  1. In `gui_window.py`, `DISPLAYS`, `APPS`, `OPEN WINDOWS`, and `REMOTE ACCESS` each render a horizontal divider plus an uppercase eyebrow for **just one single row** (`Display profiles`, `Approved apps`, `Permissions`, `Tailscale`). Together with the permanently displayed amber text-transfer warning (shown even while `Allow text transfer` is OFF!), the default `480 × 800` window (`waiting-480x780.png`) slices `Sleep timer` in half at the bottom edge and hides all four sub-pages completely below the fold.
  2. `OPEN WINDOWS → Permissions` opens a sub-page whose title is just **`Permissions`** (`win-permissions.png`), which is vague when Tailscale also has *"Additional remote permissions"* and Settings has *"Security & privacy"*.
  3. The footnote `"Turning on a security setting may briefly disconnect the phone."` sits stranded at the bottom below `Tailscale` instead of next to `SECURITY & PRIVACY` (`win-main-bottom-480x800-annotated.png`).
  4. **Click-target friction:** Clicking a switch's subtitle text (`sw.detail`) does not toggle the switch (`gui_window.py:424-426` only binds `title`, `icon_label`, and `_bg_canvas`), and clicking a sub-page row's title/summary does nothing — the user must hit the small `66 × 30` `Open` button on the right (`gui_page.py:74`).
- **Supporting evidence & affected screens:** [gui_window.py](../backend/src/pcremote/gui_window.py#L345-L428), [gui_page.py](../backend/src/pcremote/gui_page.py#L67-L80), [gui_permissions.py](../backend/src/pcremote/gui_permissions.py#L31); fresh renders `waiting-480x780.png`, `win-main-bottom-480x800-annotated.png`, `win-permissions.png`.
- **Proposed consolidation:**
  1. Group the four sub-page entries cleanly under **one** section eyebrow (`FEATURES & ACCESS` or `PC CONTROLS & ACCESS`, saving 3 dividers + 3 eyebrows ≈ ~90 logical units of height), and show the amber `TRANSFER` warning banner dynamically when `Allow text transfer` is ON (keeping a short 1-line inline detail `"Unencrypted · requires PIN"` when OFF — saving another ~65 logical units!).
  2. Move `RECONNECT_NOTE` directly under `SECURITY & PRIVACY` where it applies.
  3. Rename `Permissions` → **`Open windows`** (page title: **`Open windows`** or **`Window permissions`**) so the label is self-explanatory both in the list and inside the sub-page.
  4. Bind `<Button-1>` on `sw.detail` for switch rows and on the whole sub-page entry row (with subtle hover/cursor feedback) so users don't have to snipe a `66 × 30` `Open` button from the couch.
- **Expected UX benefit:** Makes the Windows companion noticeably calmer and easier to scan at `480 × 800`, brings sub-pages into view without hunting past a subtle dark scrollbar, clarifies `Open windows`, and widens click targets 4–5×.
- **Complexity & regression risk:** **S–M (Low)** — layout/copy adjustments in `gui_window.py`, `gui_page.py`, and `gui_permissions.py`; update widget tests in `test_gui_window.py`.
- **Trade-offs:** Hiding the full amber callout while `Allow text transfer` is OFF slightly reduces upfront visibility of the unencrypted caveat before toggling it on (mitigated by keeping `"Unencrypted · requires PIN"` in the switch's subtitle and showing the full amber callout immediately when enabled).
- **Priority & worth implementing?** **Medium–High — Yes**.

---

## 3. Workflow Simplification Opportunities

### F-11 · Windows `Installed apps` picker hides its Search label on focus, exposes raw `shell:AppsFolder\...` URIs, and requires N × `Edit → Allow → Approve` loops
- **Severity & Status:** `[S3 · Major]` · **Confirmed** · **Check:** `FORM-FRICTION` / `JARGON-LEAK` · **Heuristics:** Nielsen #2/#7, WCAG 3.3.2, Shneiderman #2/#8, Gerhardt-Powals #1, Content #2.
- **Current behavior and identified problem:**
  1. **Unlabeled focused search box (`win-picker-annotated.png`, `F-11a`):** `gui_apps.py:162` calls `self.picker.search._entry.focus_set()` immediately on opening `Installed apps`, which causes CustomTkinter to hide `placeholder_text="Search apps"` before the user ever sees it — displaying a completely blank, unlabeled input box.
  2. **Internal URI jargon (`F-11c`):** Microsoft Store apps display raw paths like `shell:AppsFolder\Microsoft.WindowsCalculator_8wekyb3d8bbwe!App` directly to end users.
  3. **Repetitive approval tax (`F-11b`):** Selecting 4 apps in `Installed apps` and clicking `Save (4)` adds all 4 with `Allow launch = OFF`. The user must then return to `Approved apps` and repeat **`Edit → toggle Allow launch → Approve`** separately for each app (~15 clicks for 4 apps).
- **Supporting evidence & affected screens:** [gui_picker.py](../backend/src/pcremote/gui_picker.py#L49-L54) & [L146-L157](../backend/src/pcremote/gui_picker.py#L146-L157), [gui_apps.py](../backend/src/pcremote/gui_apps.py#L118-L163); annotated in `win-picker-annotated.png` and verified in `win-apps.png`.
- **Proposed refinement:**
  1. Add a persistent `"Search installed apps"` label (or leading search icon) above the entry so focus never erases its identity.
  2. Format Store targets cleanly as `"Windows app"` (or `"Microsoft Store app"`, optionally showing the full ID only in the `Edit` screen for advanced troubleshooting).
  3. Add an inline **`Allow`** switch directly on each row of `Approved apps` (`win-apps.png`) — preserving the security invariant that newly picked apps start OFF until explicitly enabled by the owner on the PC, while eliminating the `Edit → toggle → Approve` round-trip for every single app!
- **Expected UX benefit:** Turns adding and enabling 4 apps from a 15-click chore into a clean 6-click flow without weakening any security guarantee, and removes cryptic Windows shell URIs.
- **Before / after interaction steps (add & allow 4 installed apps):**
  - *Before:* `Find apps` → check 4 apps → `Save (4)` → for each of 4 apps: `Edit` → toggle `Allow launch` → `Approve` = **18 interactions across 9 screen transitions**.
  - *After:* `Find apps` → check 4 apps → `Save (4)` → toggle inline `Allow` on each of the 4 rows = **10 interactions across 2 screen transitions**.
- **Complexity & regression risk:** **M (Low)** — label + display formatter in `gui_picker.py`; inline row switch in `gui_apps.py` reusing `actions.save_app(...)` validation.
- **Trade-offs:** Slightly denser row layout on `Approved apps` (`icon | name/status | Allow switch | ↑ ↓ | Edit`) — at 400 px minimum width, test wrapping carefully (e.g., keeping `Allow` toggle + `Edit` compact, or hiding `↑ ↓` when only 1 app exists).
- **Priority & worth implementing?** **High — Yes**.

---

### F-12 · `Display profiles` primary-display dropdown triggers an immediate live switch without preview, and `Hide/Show layout` is buried at the bottom of `Displays`
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `ERROR-PREVENTION` / `PATTERN-DRIFT` · **Heuristics:** Nielsen #4/#5, Norman: Constraints & Mapping, Fitts's Law, Shneiderman #5.
- **Current behavior and identified problem:**
  1. On both Android (`ProfilesSheet.kt:55-60`) and Windows (`gui_profiles.py:187-196`), selecting a monitor from the `"Primary display · Current layout"` dropdown **immediately fires a live Windows display switch** (and if a profile is active, keeping it also overwrites that profile's default primary!). Every other layout action on the same page opens a preview dialog first (`ProfilePreview` → `Try layout`). Users who open the dropdown expecting to inspect or configure options can accidentally trigger a 15-second screen flash/trial.
  2. On Android `Displays` (`DisplaySheet.kt:168-174`, `match-displays-1.png`), `Hide layout` / `Show layout` sits at the **very bottom** of the scrolled panel (below every monitor card and the entire `DISPLAY SETUP` section), even though it controls the spatial map at the **very top** of the panel!
- **Supporting evidence & affected screens:** [ProfilesSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/display/ProfilesSheet.kt#L55-L61), [gui_profiles.py](../backend/src/pcremote/gui_profiles.py#L187-L197), [DisplaySheet.kt](../android/app/src/main/java/com/pcremote/client/ui/display/DisplaySheet.kt#L131-L175); verified in `match-profiles-0.png` and `match-displays-1.png`.
- **Proposed refinement:**
  1. Either require confirmation / a small `"Apply"` button beside the primary-display picker (or clarify `"Changes immediately (15 s trial)"` inside the dropdown note), so choosing from a dropdown never triggers an unexpected monitor flash.
  2. Place a compact `Hide map` / `Show map` toggle right next to the helper text / map header at the top of `Displays` (where the map actually lives!).
- **Expected UX benefit:** Prevents accidental display-switch trials and makes collapsing/expanding the layout map effortless in both portrait and landscape.
- **Complexity & regression risk:** **S (Low)** — UI placement & confirmation guard only; wire protocol unchanged.
- **Trade-offs:** Adding an explicit confirmation step to switching the primary display adds 1 tap for deliberate switches, which is worthwhile given the visual disruption of a Windows primary-monitor change (and consistent with `Try layout`).
- **Priority & worth implementing?** **Medium — Yes**.

---

### F-13 · Three inconsistent shortcut customization patterns (`Favorites`, `Keyboard shortcuts`, `Browser controls`), plus launch confirmation friction in `Apps`
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `PATTERN-DRIFT` · **Heuristics:** Nielsen #4/#7, Jakob's Law, Shneiderman #1, B&S: Consistency.
- **Current behavior and identified problem:**
  1. **Three different editors for the same mental task ("choose & order 3–5 quick shortcuts"):**
     - `Favorites` (`AppsPanel.kt`): instant-apply `OrderRow` (`↑ ↓ ×`) + full-width `+` available rows. No Save button.
     - `Keyboard shortcuts` (`ShortcutSettings.kt`): buffered draft requiring explicit `Save` (top-right) + `Restore defaults` + `Cancel` (mid-page) + 2-column `+ <key>` pill grid.
     - `Browser controls` (`SettingsSheet.kt`): 3 separate `SelectField` dropdowns (`Button 1..3`) with silent slot swapping + `Restore defaults` at bottom.
  2. **Inconsistent app launch confirmation:** Tapping an app tile in `Controls → Favorites` launches a closed app on **tap 1**. Tapping the exact same closed app inside `Controls → Apps` pops up a modal `"Launch <App>? It opens on the PC where it usually does."` confirmation dialog.
- **Supporting evidence & affected screens:** [AppsPanel.kt](../android/app/src/main/java/com/pcremote/client/ui/apps/AppsPanel.kt#L87-L176), [ShortcutSettings.kt](../android/app/src/main/java/com/pcremote/client/ui/connection/ShortcutSettings.kt#L16-L47), [SettingsSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/connection/SettingsSheet.kt#L131-L147); verified in `match-favorites-0.png`, `match-shortcuts-0.png`, `window-apps.png`.
- **Proposed refinement:**
  1. Unify `Keyboard shortcuts` with `Favorites` by applying changes immediately (removing the `Save`/`Cancel` trap where pressing Back silently discards edits!) while keeping `Restore defaults`. Optionally align `Browser controls`'s 3 quick slots to the same `OrderRow` + available list pattern (or keep the 3 dropdowns if 3-slot replacement feels simpler — clearly lower priority than removing `Keyboard shortcuts`'s silent-discard Save trap).
  2. Consider dropping the non-destructive `"Launch <App>?"` modal in `Apps` (matching `Favorites`'s 1-tap behavior — note trade-off below!).
- **Expected UX benefit:** Consistent instant-apply behavior across all Settings sub-pages (matching Touchpad, Gestures, Quick buttons, Browser controls, and Favorites) so users never lose shortcut edits on Back.
- **Complexity & regression risk:** **S–M (Low)** — `ShortcutSettings` becomes simpler code; update `ShortcutSettingsTest` / `AppsTest`.
- **Trade-offs:** Instant-apply on `Keyboard shortcuts` means accidental taps take effect right away (easily undone with 1 tap or `Restore defaults`). Removing `Launch <App>?` in `Apps` increases the chance of an accidental launch while scrolling a long app list (keeping the confirmation only when launching over **Tailscale** or keeping it as-is is a completely defensible middle ground!).
- **Priority & worth implementing?** **Medium — Yes for unifying `Keyboard shortcuts` instant-apply; Conditional/Optional for removing `Apps` launch confirmation**.

---

## 4. Minor Quality-of-Life Improvements

### F-14 · Non-draggable `GrabBar` on `WorkPanel` (`Controls`, `Displays`, `Windows`), absent on `Media` and `Keyboard`
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `FAKE-AFFORDANCE` / `PATTERN-DRIFT` · **Heuristics:** Norman: Signifiers, Jakob's Law, Nielsen #4.
- **Current behavior and identified problem:** `WorkPanel` (`Panel.kt:67, 83-85`) draws the exact same centered gray drag-handle pill (`GrabBar`) as `ModalPanel` (`Settings`, `Connect to PC`), yet its pointer handler swallows drags and does nothing (`"Closing it is the X's job"`). Meanwhile `MediaSheet` and `KeyboardSheet` omit `GrabBar` altogether. Users naturally try swiping down on `Controls` or `Displays` and think the app froze.
- **Supporting evidence & affected screens:** [Panel.kt](../android/app/src/main/java/com/pcremote/client/ui/Panel.kt#L60-L112), [MediaSheet.kt](../android/app/src/main/java/com/pcremote/client/ui/media/MediaSheet.kt#L79); annotated in `match-controls-0-annotated.png`.
- **Proposed refinement:** Either add a lightweight downward-drag dismiss gesture on the `WorkPanel` header/grab-bar region (matching `ModalPanel`, with high-enough drag threshold not to fight body scroll), **or** remove the non-functional `GrabBar` pill from `WorkPanel` so it matches `MediaSheet` honestly.
- **Expected UX benefit:** Eliminates a dead drag signifier — every pill either works when swiped or isn't shown.
- **Complexity & regression risk:** **S (Low)** — removing `GrabBar` is trivial (zero risk); adding header drag-to-close is small and needs touch-conflict testing with the panel's `verticalScroll`.
- **Trade-offs:** Adding swipe-down on the header improves couch one-handed dismissal dramatically (no need to reach top-right `×`), whereas removing the pill is zero-risk but keeps closing tied to `×` or system Back.
- **Priority & worth implementing?** **Medium — Yes** (prefer enabling header swipe-down dismiss; fallback to removing fake pill).

---

### F-15 · Non-text UI borders and off-switch tracks fall below WCAG 1.4.11 `3.0:1` on both Android and Windows
- **Severity & Status:** `[S2 · Minor]` · **Confirmed (Mathematically Verified)** · **Check:** `CONTRAST-FAIL` · **Heuristics:** WCAG 1.4.11, Tog: Readability.
- **Current behavior and identified problem:** While **all active text colors pass WCAG 2.1 AA with generous margins** (`5.31:1–15.40:1` on Android; `6.95:1–14.45:1` on Windows), several interactive component boundaries fall below the `3.0:1` non-text contrast requirement (WCAG 1.4.11), making outline buttons, off-state switches, and empty input fields harder to spot at low screen brightness:
  - **Android (`Theme.kt`):** `CardEdge` (`#323B4E` on `PanelSurface #151A24`) = **`1.55:1`** (used for `OutlineButton` borders like `Switch PC`, `Cancel`, `Extend`, `Disconnect from desktop`, `Delete download`); `SwitchOff` (`#424E62` on `#151A24`) = **`2.07:1`**; `FieldLine` (`#53617A` on `#10151E`) = **`2.93:1`** (borderline).
  - **Windows (`gui_window.py`):** `BORDER` (`#30394B` on `CARD #151A24`) = **`1.50:1`** (input fields like `Search apps` and `Approved phone address`); `SWITCH_OFF` (`#343E50` on `#151A24`) = **`1.62:1`**; `QUIT_BORDER` (`#49303C` on `BG #090B10`) = **`1.66:1`**.
- **Supporting evidence & affected screens:** [Theme.kt](../android/app/src/main/java/com/pcremote/client/ui/theme/Theme.kt#L40-L60), [gui_window.py](../backend/src/pcremote/gui_window.py#L36-L56); annotated in `win-main-bottom-480x800-annotated.png`.
- **Proposed refinement:** Introduce a dedicated interactive-border token (e.g., `#596882` on `#151A24` ≈ `3.15:1`) for `OutlineButton` strokes, text-field borders (`FieldLine` / Windows `BORDER`), and `SwitchOff` tracks (plus `#7C485B` ≈ `3.05:1` for `QUIT_BORDER`), while keeping decorative card dividers subtle (`CardEdge` / `CARD_BORDER` remain unchanged so the calm dark aesthetic is completely preserved!).
- **Expected UX benefit:** Clearer interactive edges and switch states in dim living rooms and on TV displays with zero visual redesign.
- **Complexity & regression risk:** **S (Very Low)** — 3–5 hex token tweaks; zero layout or behavioral impact.
- **Trade-offs:** Slightly crisper outlines on secondary buttons and off-switches; keeps exact dark OLED aesthetic intact.
- **Priority & worth implementing?** **Low–Medium — Yes (Quick Win)**.

---

### F-16 · Targeted copy, icon, and loading-state polish across Keyboard, Window Details, Browser, Tailscale, and PIN entry
- **Severity & Status:** `[S2 · Minor]` · **Confirmed** · **Check:** `CONTENT` / `STATE-GAP` · **Heuristics:** Content #2/#3/#5/#6, Nielsen #1/#4/#9, Norman: Signifiers.
- **Current behavior, evidence & proposed micro-refinements (7 small, concrete items bundled together):**
  1. **Live keyboard `"Hide"` button ([KeyboardSheet.kt:238](../android/app/src/main/java/com/pcremote/client/ui/keyboard/KeyboardSheet.kt#L238)):** Sits directly beside `×` Close with no noun — easily misread as "Hide keyboard". **Fix:** Label `"Hide preview"` / `"Show preview"` (or icon + `"Preview"`).
  2. **`PC Edit` vs `PC edit` casing ([EditMenu.kt:107](../android/app/src/main/java/com/pcremote/client/ui/keyboard/EditMenu.kt#L107) vs [KeyboardSheet.kt:552](../android/app/src/main/java/com/pcremote/client/ui/keyboard/KeyboardSheet.kt#L552)):** Panel header says `"PC Edit"`, toolbar button and Settings say `"PC edit"`. **Fix:** Standardize on sentence-case `"PC edit"` (matching `docs/ux-audit.md` content rules).
  3. **`WindowDetails` fullscreen dead-end copy ([WindowDetails.kt:70](../android/app/src/main/java/com/pcremote/client/ui/windows/WindowDetails.kt#L70)):** Says `"Exit fullscreen on the PC to move or resize this window."` — tells a couch user to walk to the PC when the phone can send Esc / exit fullscreen. **Fix:** Reword to `"Exit fullscreen first to move or resize this window."` (or offer an `"Exit fullscreen"` button when the window is in front).
  4. **Browser icon reuse ([BrowserControls.kt:15-29](../android/app/src/main/java/com/pcremote/client/ui/controls/BrowserControls.kt#L15-L29)):** `Find on page` reuses `Glyphs.Zoom` (magnifying glass with `+` inside = Windows Magnifier), and `Address bar` reuses `Glyphs.Pencil` (same as Rename). **Fix:** Use a plain magnifying glass (without `+`) for `Find on page` and a link/globe/cursor-bar icon for `Address bar`.
  5. **Windows `Tailscale` page missing Copy button, placeholder, & save feedback ([gui_remote.py:72-86, 134-152](../backend/src/pcremote/gui_remote.py#L72-L86)):** No `Copy` button next to `This PC · 100.64.0.10` (unlike LAN address on the main card), no `placeholder_text="100.x.y.z"` on the phone IP field, and clicking `Approve` while `Allow remote access` is OFF gives no visible confirmation that the phone IP was saved. **Fix:** Add `Copy` next to the PC Tailscale IP, add `placeholder_text="100.x.y.z"`, and confirm `"Saved <ip> · turn on Allow remote access to enable"` when saved while OFF.
  6. **Static `"Asking the PC…"` text ([AppsPanel.kt:54](../android/app/src/main/java/com/pcremote/client/ui/apps/AppsPanel.kt#L54), [WindowGroups.kt:47](../android/app/src/main/java/com/pcremote/client/ui/windows/WindowGroups.kt#L47), [TimerPanel.kt:94](../android/app/src/main/java/com/pcremote/client/ui/timer/TimerPanel.kt#L94)):** Displays static text with no spinner, unlike `Displays`, `JumpList`, `Connection`, and `Updates`. **Fix:** Pair with a small `SpinningLoader` or `CircularProgressIndicator(16.dp)`.
  7. **Android `"Wrong PIN"` guidance ([ConnectionSheet.kt:190](../android/app/src/main/java/com/pcremote/client/ui/connection/ConnectionSheet.kt#L190), `393-connect-pin.png`):** Shows bare `"Wrong PIN"` without telling a first-time user where to read the current PIN. **Fix:** Clarify `"Wrong PIN — check the PcRemote window or system tray on the PC."`
- **Expected UX benefit:** Sharper clarity, consistent terminology, and smoother loading/error feedback across edge cases.
- **Complexity & regression risk:** **S (Very Low)** — self-contained copy, icon, and spinner tweaks.
- **Trade-offs:** `"Hide preview"` is 6 characters wider than `"Hide"` in Live mode; `KeyboardSheet` already computes `overflow` dynamically and wraps gracefully on narrow/large-text screens.
- **Priority & worth implementing?** **Medium — Yes (Quick Wins)**.

---

## 5. Optional or Subjective Recommendations (Needs User Validation)

These items involve genuine UX trade-offs rather than unambiguous defects. **Do not implement unless you confirm they match your personal usage.**

### O-01 · Top-bar icon reach on tall phones & `Controls` sliders-icon discoverability
- **Status:** **Subjective / Needs User Validation** · **Check:** `TOUCH-TARGET` / `SIGNIFIERS` · **Heuristics:** Fitts's Law, Norman: Signifiers.
- **Observation:** `Displays`, `Media`, `Controls`, and `Power` sit in the top-right header (`match-home-annotated.png`), which is the hardest thumb zone on tall 6.3–6.8" phones during one-handed couch use. Additionally, the `Controls` icon (three horizontal equalizer sliders) visually reads like "Settings" or "Audio EQ" rather than a hub for Apps, Windows, Sleep Timer, and Settings. PcRemote already includes `Settings → Quick buttons → Controls` to place `Controls` in the bottom-right thumb corner, but it defaults to `Double click` (which is genuinely needed if `Drag Lock` is enabled!).
- **Options for user decision:**
  - *Option A (Keep as-is):* Keep `Double click` default and top-bar icons unchanged — familiar to existing muscle memory.
  - *Option B:* Swap the `Controls` icon from equalizer sliders to a 4-dot grid / remote-hub icon (or add a subtle hint on first use that the bottom-right button can be switched to `Controls` or `Zoom 2×`).
- **Trade-offs:** Changing an established top-bar icon temporarily breaks visual muscle memory; changing default `LastButton` away from `Double click` hurts Drag Lock users.
- **Worth implementing?** **Optional — only if you personally notice top-bar reach friction or icon ambiguity.**

### O-02 · Move `Destination display` below `Favorites` on the `Apps` page
- **Status:** **Subjective / Needs User Validation** · **Check:** `HIERARCHY-FLAT` · **Heuristics:** Gestalt: Proximity & Common Region.
- **Observation:** In `AppsPanel` (`window-apps.png`), `Destination display` sits at the very top *above* the `Favorites` row, visually implying it applies to `Favorites` (which on `Controls HOME` always launch with `display = null`). Moving `Destination display` directly beneath `APPROVED APPS` aligns visual grouping with actual behavior.
- **Complexity & trade-offs:** **S (Very Low)**; pushes the first app row down by zero pixels (just swaps two rows).
- **Worth implementing?** **Optional QoL.**

### O-03 · `Displays` card tap (`Select only`) vs dedicated `Jump` button
- **Status:** **Subjective / Needs User Validation** · **Check:** `PATTERN-DRIFT` · **Heuristics:** Norman: Conceptual Model, Jakob's Law.
- **Observation:** Tapping a monitor on the spatial map jumps the cursor immediately, whereas tapping a monitor card only selects it (revealing brightness and setting the target for `DISPLAY SETUP`) without moving the cursor — requiring the separate `Jump` button inside the card. While `DisplaySheet` explicitly explains `"Tap a row to select. Tap the map to move the cursor."`, some users intuitively tap a monitor row expecting the cursor to jump there.
- **Trade-offs:** Merging tap-to-jump would make adjusting a second monitor's brightness or setting `Only <X>` move the cursor away from your TV involuntarily. **Current split is intentional and reasonable — keep unless it personally annoys you.**

### O-04 · `Media → Video` card dual fullscreen buttons (`Toggle fullscreen` + `Exit fullscreen`)
- **Status:** **Subjective / Needs User Validation** · **Check:** `OVERLOAD` · **Heuristics:** Hick's Law, Nielsen #5.
- **Observation:** `QuickRow` uses one state-aware fullscreen button, whereas `Media → Video` (`media-video.png`) provides both `Toggle fullscreen` (`F`) and `Exit fullscreen` (`Esc`). However, having an explicit `Esc` button is a valuable manual escape hatch when a web player's fullscreen state isn't detected cleanly.
- **Trade-offs:** Merging them saves 1 button in `VideoCard` at the cost of losing a guaranteed `Esc` exit when state detection is stale. **Keeping both is safer — only simplify if you find `VideoCard` cluttered.**

---

## 6. Rejected Ideas & Reasons

The following ideas were explicitly evaluated and **rejected** to protect simplicity, safety, and the existing visual identity:

| ID | Considered Idea | Reason Rejected |
| :--- | :--- | :--- |
| **R-01** | Remove confirmation dialogs on `Restart`, `Shut down`, `Sleep timer`, or `Display Keep/Revert` | **Safety regression (Nielsen #5):** Couch mis-taps on irreversible power or black-screen display actions are high-cost; existing confirmations are concise and well-designed. |
| **R-02** | Move `Power` button into the lower thumb dock for easier one-handed reach | **Accidental-trigger hazard (Norman: Constraints):** Keeping `Power` in the top-right corner acts as deliberate friction against accidentally sleeping/shutting down the PC mid-movie. |
| **R-03** | Strip overlapping shortcuts (`F`, `Ctrl+T/W/L`, `Previous app`, `Move window`) out of `Keyboard → PC edit` | **Efficiency loss (Nielsen #7):** Users already typing with the IME open benefit from firing a quick `Ctrl+L` or `Esc` without closing the keyboard and switching panels. |
| **R-04** | Auto-switch between Local Wi-Fi and Tailscale routes | **Trust & predictability violation (`CONTEXT.md` §6.2):** Explicit manual switching prevents silent traffic routing over VPN and respects home-only capability rules. |
| **R-05** | Add a Windows companion auto-updater, QR-code pairing, or custom soft keyboard | **Out of scope:** Violates the audit mandate (*"without introducing new features"*) and `AGENTS.md` §2/§8 anti-bloat constraints. |
| **R-06** | Replace the `Displays` proportional spatial map with a plain list | **Loss of core clarity:** The live cursor-tracking proportional map (`P-04`) is dramatically clearer than text labels alone for 3-monitor + TV layouts. |
| **R-07** | Redesign the main screen into a permanent split dashboard (shrinking the touchpad) | **Violates core ergonomics:** The large, calm dark touchpad (`P-01`) is PcRemote's defining strength over bloated competitors like Unified Remote and KDE Connect. |

---

## 7. Areas That Should Remain Unchanged (What Works Well)

Explicitly preserve these strengths during any future refinements:

- **`P-01` Main Dark OLED Touchpad & Lower Thumb Dock (`match-home.png`):** Crisp low-glare palette where all active text passes WCAG AA (`5.31:1–15.40:1`), generous ~75%+ uncluttered pad area with zero idle watermark, and intuitive lower-thumb volume/scroll/keyboard placement (`Nielsen #8`, `WCAG 1.4.3`, `Fitts's Law`).
- **`P-02` Reconnection & Power-State Polish (`pad-trying.png`, `power-off.png`):** Smooth draw-phase `SpinningLoader` and `IndeterminateProgressBar` with zero per-frame recompositions, immediate `Cancel`, and calm separation between known offline states (`PC powered off` / `PC sleeping` — zero futile auto-retries) and `PC restarting` (`Nielsen #1`, `Peak-End Rule`, `Tog: Latency Reduction`).
- **`P-03` Unified Media Jump List & Local-Drag Timeline (`main-many.png`, `media-app.png`):** Combines browser tabs with sound and other players in one deduplicated list, offers 1-tap `Jump and fullscreen` per row, and gives tactile timeline scrubbing + per-app volume/mute control (`Gerhardt-Powals #3`, `Nielsen #7`).
- **`P-04` Live Multi-Display Map & 15 s Auto-Revert Safety Trial (`match-displays-0.png`, `display-trial.png`):** Real-time cursor tracking on numbered proportional rectangles, clear `Primary` / `Locked` / `Cursor here` states, and bulletproof 15 s Keep/Revert recovery with explicit `Win+P` rescue guidance (`Norman: Mapping`, `Nielsen #5/#9`).
- **`P-05` Dual-Mode Native IME Keyboard & Explicit One-Shot Clipboard (`match-keyboard.png`):** Reuses Gboard/Samsung swipe and voice dictation cleanly in Smart mode, preserves unsent drafts across disconnect and two-phone handovers, and keeps clipboard transfer strictly opt-in and transparent (`Tog: Protect Users' Work`, `Nielsen #3/#5`).
- **`P-06` Calm, Verified In-App Android Updater (`update-available.png`, `update-ready.png`):** Non-blocking Controls badge, clean `installed → available` summary, readable release notes, honest SHA-256 + signing verification status, and clear data-preservation messaging (`Nielsen #1`, `Content #7/#8`).
- **`P-07` Non-Destructive Two-Phone Turn Handover (`two-busy.png`):** Auto-clearing `"The other phone is in control"` overlay that never drops the connection, preserves drafts, and leaves local Settings/Connect accessible (`Nielsen #1/#3`, `Shneiderman #7`).
- **`P-08` Windows Companion Connection Card & System Tray (`desktop-window.png`, `tray.py`):** Large spaced PIN with instant `"Copied"` feedback, multi-coded status card (icon + color + text, never color alone), reassuring `"Closing the window keeps PcRemote running."` footer, and live status/PIN/timer tray menu (`WCAG 1.4.1`, `Nielsen #1`, `Content #7`).

---

## Before / After Workflow Comparison Summary

| Workflow | Current (Before) | Proposed (After) | Net Reduction / Gain |
| :--- | :--- | :--- | :--- |
| **Open Sleep timer from Power menu, then back out (`F-04`)** | Power → Sleep timer → Back *(Power & timer)* → Back *(Controls)* → Back *(Pad)* (5 steps) | Power → Sleep timer → Back *(Pad)* (3 steps) | **−2 surprise Back taps** |
| **Start `Good Night` 30 min sleep timer (`F-07`)** | Controls → Good Night → Review timer → Start timer (4 taps, 3 views) | Controls → Good Night → Start timer (3 taps, 2 views) | **−1 tap, honest mental model** |
| **Connect first-time PC on Home Wi-Fi (`F-03`)** | Open Connect → scroll past `"No saved PC"` + `"Remote access"` → tap Nearby PC | Open Connect → tap Nearby PC at top of sheet | **Immediate top-of-sheet CTA** |
| **Inspect & act on foreground window (`F-09`)** | Controls → Windows → `By display` → find front window → tap → Minimize/Close (6 taps) | Controls → Windows → tap `Foreground window` card → Minimize/Close (4 taps) | **−2 taps, removes tab switch** |
| **Add & enable 4 installed apps on Windows (`F-11`)** | `Find apps` → pick 4 → `Save (4)` → repeat 4× (`Edit` → toggle `Allow launch` → `Approve`) (18 clicks, 9 screens) | `Find apps` → pick 4 → `Save (4)` → toggle inline `Allow` on 4 rows (10 clicks, 2 screens) | **−8 clicks, −7 screen jumps; same explicit owner consent** |
| **Check Settings for Quick buttons / Browser controls (`F-08`)** | Scroll to `VIDEO AND DISPLAYS` (unexpected category) → hunt past `Displays` link | Directly under `TOUCHPAD` where pointer/dock controls live | **Predictable grouping, −2 duplicate rows** |

---

## Prioritized Implementation Proposal (Awaiting User Approval)

Only changes that deliver clear, verifiable user value are proposed below. **None have been implemented.** Approve items individually (e.g., *"Approve Phase 1 + F-08 + F-11"*) when ready:

### Phase 1 — High-Value Quick Wins (Low Risk, Immediate Everyday Payoff)
- [ ] **`F-02`** Suppress/reposition floating toasts while `PowerMenu` is open; offset `Zoomed in 2×` below Browser overlay.
- [ ] **`F-05`** Remove misleading `Reconnect` button while still connected to `LOCKED` / `GOING_TO_SLEEP` / `SHUTTING_DOWN` PCs.
- [ ] **`F-01`** Raise `QuickRow` (`Play`, `Fullscreen`, seek wrap) and `MediaSheet`/`Segments` touch targets to `≥ 48 dp`.
- [ ] **`F-06`** Fix global Back/Forward fallback when `Show automatically = Off`, and keep dock `Scroll↑/↓` anchored horizontally.
- [ ] **`F-04`** Fix `controlsBack()` (`TIMER`, `Good Night`, `Desktop/Cinema` cancel, and `Displays ↔ Windows` return paths).
- [ ] **`F-15`** Bump non-text border/switch-off tokens to meet WCAG 1.4.11 `≥ 3.0:1` on both Android and Windows.
- [ ] **`F-16`** Apply the 7 bundled copy, icon, Tailscale Copy/confirmation, and loading-spinner micro-fixes.

### Phase 2 — High-Value Consolidations & Workflow Simplifications (Medium Effort, Low Risk)
- [ ] **`F-03`** Deduplicate `Connect to PC` (hide paired alternate route from `Saved PCs`, badge active LAN host in `Nearby PCs`, hide/demote `Reconnect` while connected, promote `Nearby PCs` when no PC is saved).
- [ ] **`F-08`** Reorganize Android `Settings` (move `Quick buttons` & `Browser controls` under `Touchpad`, remove duplicate `Displays` jump & duplicate `Switch PC`, add missing divider, align `"Playing app"` wording, add subtitles to `Auto Enter` / `Live typing preview`).
- [ ] **`F-07`** Deduplicate `Good Night`, clarify `Quick actions` framing, and streamline `Good Night` straight to confirmation (optional: decide whether to keep or remove `Controls → Power & timer`).
- [ ] **`F-11`** Upgrade Windows `Installed apps` + `Approved apps` (persistent Search label, human-readable Store labels instead of `shell:AppsFolder\...`, inline per-row `Allow` toggle on `Approved apps`).
- [ ] **`F-10`** Compact Windows `Settings` (merge 4 single-row eyebrows, show full amber text-transfer warning only when enabled, relocate `RECONNECT_NOTE`, rename `Permissions` → `Open windows`, make full rows clickable).

### Phase 3 — Targeted Polish & Optional Items (User Choice)
- [ ] **`F-09`** Hide blind `Move window left/right` when direct display targets exist; make `Foreground window` card tappable when `window_actions` is enabled.
- [ ] **`F-12`** Guard `Display profiles` primary-display dropdown against accidental immediate switch; move `Hide/Show layout` next to the map at the top of `Displays`.
- [ ] **`F-13`** Make `Keyboard shortcuts` instant-apply (matching `Favorites`); optionally decide whether to keep or remove `Launch <App>?` confirmation in `Apps`.
- [ ] **`F-14`** Make `WorkPanel`'s header/grab-bar swipe-dismissible (or remove the non-draggable `GrabBar` pill).
- [ ] **`O-01` – `O-04`** Only if explicitly desired after review (top-bar `Controls` icon, `Destination display` row order, `Displays` row-tap split, `VideoCard` fullscreen buttons).

---

## Framework Coverage

| Framework | Findings Surfaced |
| :--- | :--- |
| Nielsen's 10 Heuristics | `F-01`, `F-02`, `F-03`, `F-04`, `F-05`, `F-06`, `F-07`, `F-08`, `F-09`, `F-10`, `F-11`, `F-12`, `F-13`, `F-14`, `F-16`, `P-01`–`P-08` |
| Fitts's Law | `F-01`, `F-06`, `F-10`, `F-12`, `O-01`, `P-01` |
| Hick's / Miller's / Jakob's / Peak-End | `F-03`, `F-04`, `F-07`, `F-09`, `F-13`, `F-14`, `O-03`, `O-04`, `P-02` |
| WCAG 2.1 (Static + Contrast Math) | `F-01` (2.5.5), `F-11` (3.3.2), `F-15` (1.4.11), `P-01` (1.4.3), `P-08` (1.4.1) |
| Norman's Design Principles | `F-05`, `F-06`, `F-07`, `F-09`, `F-12`, `F-14`, `F-16`, `O-01`, `O-03`, `P-04` |
| Shneiderman's 8 Golden Rules | `F-04`, `F-05`, `F-06`, `F-11`, `F-12`, `F-13`, `P-07` |
| Bastien & Scapin / Gerhardt-Powals / Tognazzini | `F-01`, `F-02`, `F-03`, `F-04`, `F-06`, `F-07`, `F-08`, `F-09`, `F-10`, `F-11`, `F-13`, `F-15`, `P-02`, `P-03`, `P-05` |
| Gestalt Principles | `F-02`, `F-03`, `F-08`, `F-10`, `O-02` |
| Content Design Heuristics | `F-05`, `F-07`, `F-08`, `F-10`, `F-11`, `F-16`, `P-06`, `P-08` |
| Cialdini / Fogg Conversion | Intentionally skipped (not applicable to personal home utility) |

## Sources
Nielsen: https://www.nngroup.com/articles/ten-usability-heuristics/ · Shneiderman: https://www.cs.umd.edu/users/ben/goldenrules.html · Gerhardt-Powals: Int. J. HCI (1996) · Bastien & Scapin: INRIA RT-0156 (1993) · Laws of UX: https://lawsofux.com/ · Norman: https://jnd.org/ · Tognazzini: https://asktog.com/atc/principles-of-interaction-design/ · WCAG 2.1: https://www.w3.org/WAI/WCAG21/quickref/ · Content Design: https://contentdesign.london/
