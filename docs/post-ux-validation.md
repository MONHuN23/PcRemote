# Post-UX validation and issue record

2 January 2027 · `codex/post-ux-validation` · [Checkpoint](post-ux-progress.md)

The user liked the first preview on real hardware. This pass keeps that design. The baseline is the complete Antigravity tree at `4ef01f0` including local preview changes. The implementation and tests are at `1e876dc`. Both are local commits. No production release or merge.

## What changed

| Case | Baseline and cause | Matched result |
|---|---|---|
| A · Favorites | Controls always requested launch, even for the green Spotify tile. The Apps panel already knew how to select windows. | The same tap requests a current app-filtered list. One controllable Spotify window goes straight to [details](post-ux-validation/assets/window-favorite-single.png). Two Brave windows on different screens open the [picker](post-ux-validation/assets/window-favorite-two.png). Selecting one rechecks its reference. No launch or window action during navigation. A complete empty VLC answer sent one launch. |
| B · One active display | Both map and toggle required multiple screens. The prior test explicitly expected this, so the omission was intentional. | [One screen](post-ux-validation/assets/match-single-display.png) now has the compact map with no unsupported slider. Hide on one → add a second → still hidden. Show on two → return to one → still visible. Short views still start collapsed. |
| C · Brightness | Both profiles only tried DXVA2. A simulated embedded panel with no DDC/CI reading and a valid WMI level of 50 yielded no level. | Same panel returns 50. With five supported levels, requesting 73 produced 75 and required a matching readback. Missing methods, ambiguous devices, clones, stale identity and failed writes stay unavailable. [Hardware limits](#laptop-brightness) apply. |
| D · Browser shortcuts | The Controls row duplicated More, but the saved `PANEL` placement had no touchpad entry. | Removed the row. The same saved value shows More alongside Back/Forward for a focused browser. The dock, overlay, custom quick buttons, enable switch and foreground checks remain. All 13 actions were enabled in More. Back returns to the pad. |
| Header swipe | The old drag handler ignored a reversal through zero and launched a coroutine for each move. At density 1, +105 then −110 px closed the panel once. | The same sequence closes it zero times. A 20 px drag stays open and 90 px closes once. Direct offset updates retain the 56 dp threshold and return animation. |

[Annotated Controls before](post-ux-validation/assets/controls-before.png) · [Controls after](post-ux-validation/assets/window-browser-home.png). Both are 824 × 1676 Robolectric captures with a browser focused. The sheet's top moved down 130 px, leaving that much more touchpad exposed. The local annotations identify the duplicate shortcut (F-01, cosmetic, Nielsen 8) and the running indicator with no route to details (F-02, minor, Nielsen 7). The existing window panels, display numbers and separate scroll controls remain intact.

**Navigation and race checks.** An initial implementation showed the picker during lookup, risked relaunch after a stale green indicator and could leave an invisible page after denial. Three of four follow-up cases failed. The second pass keeps Controls visible until the answer, cancels on Back, drops a denied page and refreshes a stale running state. It skips an unmanageable sibling when only one window has actions. The 20-case rerun passed, including a 320 dp layout. Partial, late, manually refreshed and canceled answers cannot trigger an automatic launch. Older peers and routes without window actions retain the permitted app route.

**Repeatable tests.** Run `WindowActionScreenTest`, `TouchpadLockTest`, `UxRefinementTest`, `DisplaySheetTest` and `MockupMatchTest.singleDisplayWithNoBrightnessProvider` with `testDebugUnitTest`. Six new or extended cases failed on the baseline and passed after the changes. The two motion checks each observed 30 moves with zero composition changes. No latency or battery improvement is inferred.

## Laptop brightness

On this Windows desktop a read-only probe found DisplayPort, HDMI and HDMI. Two panels returned DXVA2 levels. Neither WMI class returned a usable provider. The workplace laptop was unavailable, so its driver support and the exact reason for its missing slider remain unverified. No physical brightness writes were attempted.

The [provider rules](backend/display.md#hardware-brightness) restrict fallback to a uniquely matched embedded target after DXVA2 fails. A full query verifies active reader and methods instances plus the reported levels. Cached lookups skip the provider. A write revalidates the device, checks the method result and reads back the level. It cannot redirect a failed write to another panel. The fixed Windows PowerShell command runs on the existing worker with a two-second limit. Conservative matching can hide a panel with a different instance naming convention.

Two paired `test_panel_brightness.py` cases failed before. All 13 provider cases passed after, including real Windows PowerShell with CIM operations replaced by fakes. A physical acceptance check still needs the laptop's actual connector, provider identity and response to a user-selected supported level.

## Brave fullscreen

**Confirmed limitation.** Two playing Brave tabs can appear as two Jump choices even when Windows exposes just one media session. In native fullscreen, Brave hid the tab strip from Windows UI Automation. Only the visible root title remained. The loss occurred before PcRemote filtered or targeted anything. The earlier [Jump fixes](feature-refinement.md) addressed target identity and timing. They cannot supply a missing tab reference.

For both runs a disposable real Brave profile played two different local WebM loops with audio. The second entered HTML video fullscreen with native browser bounds set to fullscreen, then exited. Both elements stayed unpaused and their playback times changed. A browser-wide mute prevented detection even before fullscreen. HTML fullscreen alone kept the window at 1128 of 1235 px, so those controls were excluded. The matched native runs reached 1235 of 1235 px. This reproduces the symptom with controlled clips. The user's YouTube pages were not tested.

| Observed state | Windowed | Native fullscreen | Back to windowed |
|---|---|---|---|
| Playing videos | A, B | A, B | A, B |
| Windows media sessions | B | B | B |
| Audible UI Automation tabs and PcRemote rows, both runs | A, B | B | A, B |
| Baseline scan complete | Yes | Yes | Yes |
| Updated scan complete | Yes | No | Yes |

[Before trace](post-ux-validation/assets/brave-before.txt) · [After trace](post-ux-validation/assets/brave-after.txt). Video tuples record paused, time in seconds, DOM fullscreen, inner height and screen height. The probe compared `WinRtMediaProvider.sessions`, `Win32BrowserTabs.scan` and `MediaController._list_tabs` at each stage.

The PC now signals an incomplete search when fullscreen hides the strip, keeping Jump accessible. Android advises exiting fullscreen and refreshes on observed transitions even with an unchanged title. Automatic requests remain at least 10 seconds apart. Opening Jump asks immediately. No hidden target is cached to fill the gap.

**Regression checks.** `test_fullscreen_root_view_cannot_confirm_background_tabs` failed before and passed after. Three of four new `JumpTabsTest` cases failed before. The same-title transition now issues the second scan, a manual scan prevents a redundant third request, and a late answer after capability loss restores no tabs. On exit only the new tab reference is valid. A separate second Windows session remained individually targetable throughout the synthetic test. Focused media runs passed 118 Python and 37 Android tests.

## Validation and preview handoff

- Compared the fetched [M9 mockup](mockups/pcremote-m9-interactive.html) at `f784060` in a browser at 393 and 320 px. Checked Controls, Apps, Windows, Back, two Brave windows, focus refusal, one display, TCL direct, Home-only and unverified states and the timer. Also exercised the [approved refinement](mockups/pcremote-ux-refinement-interactive.html) dock, Home, timer, Windows, Apps, Displays and Media.
- One local full gate. Windows pytest on an isolated desktop passed 1,789 with 17 skips (two other-platform checks, one foreground-dependent check and 14 opt-in or CI browser cases). Android ran 616 with 613 passes and three conditional skips. The two phone-sharing cases passed separately. The live remote route remained skipped. PIN loopback passed 2/2 and two-phone loopback 2/2. Debug APK and lint succeeded with zero errors, 23 warnings and one hint. A screenshot fixture was then corrected to match active displays by ID and its one case reran successfully.
- Real Android API 37 emulator and packaged GUI companion in PIN-protected loopback dry run, with simulated apps and monitors. Pinned VLC, Brave and Notepad. VLC opened details on the TV. Selected Brave window 2, returned through the picker, then moved only that simulated window and reopened the [cross-display list](post-ux-validation/assets/emulator-cross-display.png). Closed Notepad started once and opened details on the second tap. Three-screen map was visible. An 88 px swipe stayed open and a 329 px swipe dismissed. No real desktop input or power operation was needed.
- Both artifacts are `1.5.2-preview` under `dist/post-ux-preview/`. `PcRemote-Preview.apk` retained `com.pcremote.client.preview`, min 26, target 35 and the prior preview signer SHA-256 `7a0b640940af4357ff47f9dd646cac505893f1910f5ace6b9d58ea8fa19fd99f`. An in-place upgrade from 105021 to 105022 preserved first install time and the saved PC. The stable package stayed installed. This is the existing preview signing configuration with the updater off.
- `PcRemote-Preview.exe` was built from a staged copy with preview PE metadata. Verified its separate `PcRemote-Preview` configuration, HTTP health, TCP 9878, UDP 9879 and instance port 39878. Original artifacts remain in `dist/ux-refinement-preview/`. File hashes are beside the new builds in `SHA256SUMS.txt`. The real laptop, physical phone and YouTube scenario remain outside these local checks.
