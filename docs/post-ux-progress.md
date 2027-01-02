# Post-UX progress · 2 January 2027

**Local pass complete.** Branch `codex/post-ux-validation`. Antigravity finished on `feature/ux-refinement` at base `cf014ca` with local work. Preserved that tree and isolated preview configuration in `4ef01f0` before editing. Source and tests in `1e876dc`. [Issue record, paired traces and screenshots](post-ux-validation.md) · [Roadmap](../IMPLEMENTATION_PLAN.md#post-ux-validation--2-january-2027). No merge, tag, push or release. Pre-existing untracked `.agents/`, `.codex-attachments/` and `Reference/` left untouched.

## Investigation and implementation ledger

| Work | Implementation attempts | Result and evidence |
|---|---|---|
| Preparation | — | Fetched origin, matched M9 `f784060`, exercised M9 and approved prototype, reviewed §5–6 and earlier audits. Six paired Android cases failed on baseline, passed after. |
| A · Favorites | 2 | MainActivity, ControlsSheet, RemoteViewModel, AppsPanel, WindowGroups and WindowList. Replaced automatic start with a fresh app lookup and reference recheck. Attempt 1 passed basic routes but flashed a picker, risked restarting a stale green tile and mishandled denial. Three of four follow-ups failed. Attempt 2 kept Controls during lookup and cleared denied state. 20 passed, including 320 dp, cancellation, stale, permission and older-peer checks. |
| B · Map | 1 | DisplaySheet and DisplayMap intentionally required several screens. One → two → one now respects hide/show. Single-screen capture has no unsupported slider. Fixed the screenshot fixture to match active targets by ID and reran that capture. |
| C · Brightness | 1 | win32_display and win32_brightness were DXVA2-only. Two baseline failures (no level instead of 50), 13 provider tests passed including Windows PowerShell with simulated CIM. Exact embedded match, active method and levels, bounded worker, verified write. Physical DP/HDMI/HDMI read only, two DXVA2 readings, no WMI provider. |
| D · Browser | 1 | BrowserSettings, BrowserControls, QuickControlsDock, TouchpadScreen and ControlsSheet. Removed duplicate row, recovered 130 px in matched captures. Saved PANEL previously lost More. All 13 actions reachable, dock and overlay retained. |
| E · Fullscreen | 1 | Five controlled Brave runs total. Mute hid sound markers. Two HTML-only runs never filled the native window. Matched native runs with local WebM showed one WinRT session throughout, accessible tabs 2/1/2. win32_tab_list now reports complete yes/no/yes instead of yes/yes/yes. RemoteViewModel and JumpList refresh after transitions and ignore late or redundant work. One Python and three Android cases failed before, 118 Python and 37 Android passed after. No speculative cache. |
| Swipe | 1 | Panel now handles reversal synchronously. +105 then −110 px at density 1 closed once before, zero after. 20 px and 90 px still behave correctly. |

## Validation and handoff

- One full local cycle. Windows 1,789 passed and 17 skipped. Android 613 passed with 3 conditional skips, PIN 2/2 and turns 2/2 separately. Live remote route skipped. Lint 0 errors, 23 warnings, 1 hint. Debug and preview builds passed. Motion measured 30 moves and zero composition changes at each of two sizes.
- APK and EXE in `dist/post-ux-preview/`, version `1.5.2-preview`. Verified hashes, metadata and previous preview signer. Disposable API 37 upgrade 105021 → 105022 kept the saved PC, original installation time and both packages. GUI dry run isolated on loopback TCP 9878/39878, UDP 9879. VLC direct, Brave selection and simulated move across displays, Back twice, Notepad started once then details. Three-display map and short/long swipes verified. Test processes stopped.
- [Roadmap](../IMPLEMENTATION_PLAN.md), CONTEXT §§6/10, docs index, display, media and UI guides updated. Evidence links and PNGs verified. Focused test files in `git show --stat 1e876dc`. Local logs in `.venv/uxv-*`, Android XML in `.venv/post-gate-b43adca2f64f4cb7a5cabb3c12888986/{full,pin,turns}`.
- **Blocked on device access.** Verify the physical work laptop's internal panel and the new preview on a phone. Actual YouTube tabs may differ from the controlled Brave clips. A hidden tab cannot be individually targeted until Windows exposes it again. Exit fullscreen and reopen Jump to request a fresh scan. No local implementation or test is running. Production release remains out of scope.
