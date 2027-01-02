# PcRemote implementation plan

**Single roadmap · v0.2.0 baseline.** Read [AGENTS.md](AGENTS.md) for engineering constraints and [CONTEXT.md](CONTEXT.md) §6 for the v1 protocol. Update this plan and §10 after each milestone. Earlier plans and audit details remain in Git at `423727b`.

**Next work** — Physical phone, PC and TV acceptance, now including [M7.10](#m710--fullscreen-in-any-web-player), fullscreen in any web player, [M7.11](#m711--media-controls-v2), the new media controls, [M7.12](#m712--power-button), the Power button, [M9.6](#m96), Forget PC, [M9.7](#m97), three attempts and Cancel, [M9.8](#m98), two phones taking turns, [M9.1](#m91), the read-only window list, and [M9.2](#m92), switching to and moving one window, and [M9.3](#m93), minimize, maximize, restore and close. The connection and window work is complete in code.

The [M8 work and remaining device checks](#m8) include the Controls, Apps and Windows panels. [M9](#m9) has the [window list](#m91), proposes individual window actions, a separate TCL input trial and [connection controls for one or two phones](#m96). Keep experiments separate from release checks.

## Production release fix (`v1.5.3`) · 2 January 2027

- [x] Audited published `v1.5.2` GitHub Release assets against `v1.5.1`: confirmed `v1.5.2` `PcRemote.apk` (`com.pcremote.client`, `105029`, `IS_PREVIEW=false`, persistent signer `a9bbbc84...`) had no preview leakage, while `v1.5.2` `PcRemote.exe` dynamically trusted `os.environ["PCREMOTE_PREVIEW"]` at runtime even when frozen and `win32_launcher.clean_environment()` leaked `PCREMOTE_PREVIEW` to child processes launched from `PcRemote-Preview.exe`.
- [x] Locked production mode in `app_profile.py` (frozen builds default to production and ignore `PCREMOTE_PREVIEW` unless locked via `lock_profile(preview=True)`) and `packaging/pcremote_exe.py` (strips `PCREMOTE_PREVIEW` and locks `preview=False`), stripped `PCREMOTE_PREVIEW` in `win32_launcher.clean_environment()`, preserved explicit `packaging/pcremote_preview_exe.py` isolation, and added targeted regression tests plus Windows/Android CI release guards.
- [ ] Pass local backend/Android gates, verify `dist\PcRemote.exe` runtime production checks on GitHub's `windows-latest` runner under `PCREMOTE_PREVIEW=1`, publish `v1.5.3` (`105039`), and verify all four uploaded release assets.

## Post-UX validation · 2 January 2027

- [x] Preserved the completed Antigravity tree at `4ef01f0` on `codex/post-ux-validation`. [Issue record and before/after evidence](docs/post-ux-validation.md) · [progress checkpoint](docs/post-ux-progress.md).
- [x] Implemented and tested contextual Favorites, the single-display map, a guarded internal-panel brightness fallback, touchpad access to all Browser shortcuts, accurate fullscreen tab coverage and swipe reversal. Reused the existing panels, permissions and v1 messages.
- [x] Passed the local Windows and Android gates with conditional skips. Verified the preview APK upgrade and GUI companion together on loopback. Updated isolated builds are in `dist/post-ux-preview/`, separate from the first preview.
- [ ] Physical acceptance on the workplace panel and actual phone. Brave can hide background tabs from Windows during fullscreen. Recheck with the user's YouTube configuration.
- [x] Prepared the [v1.5.2 release notes](docs/releases/v1.5.2.md) for the combined Antigravity and Astra checkpoints. The production tag supplies the shared artifact version and Android version code `105029`.

## UX refinement & feature consolidation · 2 January 2027 (`feature/ux-refinement`)

- [x] Synced with `origin/main` (`cf014ca`), preserved all local untracked files, verified current Android Robolectric renders (`2027-01-02`), captured fresh synthetic Windows companion screenshots (`480×800` main + sub-pages), traced all Android Compose and Windows CustomTkinter flows, and mathematically checked WCAG 2.1 contrast ratios.
- [x] Published [docs/ux-refinement-audit.md](docs/ux-refinement-audit.md) with 9 annotated screenshots in [docs/ux-refinement-audit/assets/](docs/ux-refinement-audit/assets/): 9 major (`S3`) and 7 minor (`S2`) confirmed findings, 4 optional/subjective items, 7 explicitly rejected ideas, 8 preserved strengths, and before/after workflow comparisons.
- [x] Created interactive Current/Proposed comparison prototype at [docs/mockups/pcremote-ux-refinement-interactive.html](docs/mockups/pcremote-ux-refinement-interactive.html) (offline self-contained HTML covering Android + Windows flows, `F-01`–`F-16`, and separately toggleable `O-01`–`O-04`), verified in headless Chromium across all 23 scenarios with zero runtime errors.
- [x] Implemented all approved UX refinements on branch `feature/ux-refinement`: Android `F-01`–`F-09`, `F-12`–`F-16`, `O-01`, `O-02`, `O-04`, `F-07*`, `F-13*`, and Windows `F-10`, `F-11`, `F-12`, `F-15`, `F-16`. Kept `O-03` explicitly unimplemented and isolated the experimental `F-06` split browser dock (`EXPERIMENTAL_SPLIT_BROWSER_DOCK` in `QuickControlsDock.kt`) for easy independent revert.
- [x] Built isolated side-by-side preview artifacts in `dist/ux-refinement-preview/`: `PcRemote-Preview.apk` (`com.pcremote.client.preview`, label `PcRemote Preview`, default ports `9878`/`9879`, in-app updater disabled) and `PcRemote-Preview.exe` (isolated `%APPDATA%\PcRemote-Preview`, ports `9878`/`9879`, single-instance port `39878`, startup registry disabled).
- [x] Automated & visual verification passed (2 January 2027): Backend `1,725` + `59` Windows-host/GUI/isolation tests passed (`0` failed); Android `605` unit/Compose tests passed (`0` failed, `lintDebug` clean); live Android Emulator (`Medium_Phone_API_37.0`) co-installed `com.pcremote.client` + `com.pcremote.client.preview` side-by-side and connected live to `PcRemote-Preview.exe --dry-run` on port `9878`; actual Android & Windows renders verified side-by-side against the interactive mockup.
- [x] User tested the initial preview on real hardware and liked the overall UX. Follow-up findings are tracked above. Keep the experimental F-06 dock and the approved prototype.

## Post-audit feature validation

- [x] Fetched origin. One worktree, `codex/feature-refinement` = `origin/main` at `3756f53`. Saved initial diff and hashes of 69 existing paths locally in `.venv/post-before.diff` and `.venv/post-snapshot.txt`. Preserve the [performance](docs/performance.md) and [refinement](docs/feature-refinement.md) results, including input timing, zero recompositions, ownership, targeting, DPI and focus.
- [x] Traced browser and picker in `3e44c03` (shared audit commit), reconnect/power and updater in `0b867a9`, watcher import fix in `3756f53`. Corrected Store coverage in [apps](docs/backend/apps.md). Local scan 82 candidates, 5/5 known Store IDs. No search tuning.
- [x] Four failing simulations now pass on first approach. `browser_controls.py` treats an OS probe error as stale. `power.py` prevents late success after Windows cancellation (shutdown, restart, timer). Focused pytest 269 passed, one real-file check reserved for full Windows run. See `test_browser_controls.py` and `test_power.py`.
- [x] Android baselines in `.venv/post-baseline*xml`. Nine failing assertions now pass, 98/98 focused including motion and spinner controls. Stalled APK cancellation 9,952 → 1 ms on loopback. `AppUpdater.kt`, `RemoteViewModel.kt`, `GitHubReleaseClient.kt`, `UpdateModels.kt` and transport fix file ownership, foreground gating, dismissal, version consistency and restart scheduling. No visual or v1 changes.
- [x] A Wi-Fi callback after resume still advanced dial 2. Guarded the reboot deadline in the shared retry path. Kept two cache writes to preserve interruption backoff. Android follow-up 70 passed. Cold icon reads took 13.90–76.71 ms per six on this PC. `gui_picker.py` now reads off Tk and drops superseded work. Blocked-search regression and selection test both passed.
- [x] [§E local results and reproduction](docs/post-audit-validation.md#final-validation). Windows 1,767 passed, 18 skipped including one Tcl skip passed separately. Android 591 passed, 3 skipped, lint 0 errors, debug build passed. PIN, two-phone and both v1.3.0 pairs passed. Forced cached prior-client pair to execute. Local evidence in `.venv/post-windows.xml`, `.venv/post-tk-profiles.xml` and `.venv/post-gate-*`.
- [ ] Resume with [device checks and distribution handoff](docs/post-audit-validation.md#next-checks-and-release-handoff). Verify real browser, Store, power and VPN behavior, then signed APK handoff and data retention. No release changes here.

## Established feature refinement

- [x] Fetch and compare main (equal at `3756f53`). Work on `codex/feature-refinement`. Preserve the existing untracked attachments, Reference and updater guide. Reviewed v1, §E and both workflows. No visual changes, new wire fields or release.
- [x] Protect [previous results](docs/performance.md) through existing tests. Keep touch recomposition, foreground scheduling, cancellation, ownership and timeout checks, the single mixer pass and shared display reads. Keep mock input and disposable loopbacks.
- [x] Traced `GestureProcessor` → `move` → `PointerBallistics` → per-monitor DPI + `SendInput`. M2.8 is unimplemented. Baseline 24 ballistics tests pass. [Replay](backend/benchmarks/precision.py) at 3756f53 gave 344/576 hits at [1,9), 158/576 at [6,14). Raw speed caps gave 400 and 96. Reject blanket retuning. Keep the curve and hot path.
- [x] `GestureProcessor.kt` retains elapsed time across suppressed stationary frames until movement or a new contact. `GestureProcessorTest.kt` reproduced 400 instead of 800 ms and 10 instead of 80 ms. Now 39/39 focused tests pass including the original two pad counters. Replayed split vs batched displacement error at 100/175/200/300% fell from 4/8/9/13 px to zero. No extra frames.
- [x] Reproduced five Windows failures. Focused run after fixes had 397 passes and one skip. `input_backend.py` and `win32_input.py` propagate warp acceptance. `server.py` keeps a valid lock on stale/refused Jump and isolates fractional motion from the idle phone. See `test_display.py`, `test_two_phones.py`.
- [x] Media routing and Jump in `media.py`, local-only destination in `protocol.py`. Ten failing cases reproduced in `test_media.py` / `test_jump_tabs.py`, then 349/349 media and protocol checks passed. Explicit commands refuse substitutions. Each Jump keeps its own window, follows §6.4 and expires across worker delays and handover.
- [x] `window_desk.py` and `launcher.py` with `test_window_findings.py` / `test_launcher.py`. Five failures and one passing control became six passes. Preserved logical size at 125 ↔ 200% and blocked three late focus attempts. Focused window, app and display checks 365 passed in sandbox, both restricted Windows checks passed on normal desktop.
- [x] Reviewed display trials and rollback, approved apps and favorites, keyboard, clipboard, Tailscale, power and timers. Retain one-shot transfers and no built-in Wake-on-LAN. Updater and recent feature audits remain separate.
- [x] §E Windows 1,762 passed, 18 skipped. Isolated Tk 400×500 retry passed. Android 582 passed, 3 conditional skips. Debug APK, lint (0 errors, 23 warnings, 1 hint), EXE metadata and packaged dry-run smoke passed.
- [x] PIN, two-phone and v1.3.0 no-PIN compatibility in both directions passed, two tests per run. See the [refinement report](docs/feature-refinement.md) for reproduction, decisions and limits.
- [ ] Resume with [§E](#e-release-checks) on a phone, PC and TV. Compare pointing against `3756f53` first, then check concurrent players, mixed DPI, display recovery, IME, clipboard, sleep and network recovery.

## In-app Android update mechanism · 1 January 2027

- [x] **Lightweight verified GitHub Releases updater (`data/update/*.kt`, `ui/update/AppUpdater.kt`, `ui/connection/UpdateSettings.kt`, `SettingsStore.kt`, `SettingsSheet.kt`, `ControlsSheet.kt`, `TopStatusBar.kt`, `RemoteViewModel.kt`, `MainActivity.kt`, `AndroidManifest.xml`, `res/xml/update_file_paths.xml`, [docs/frontend/in-app-updates.md](docs/frontend/in-app-updates.md)):** Added foreground-only official GitHub Releases API checks (`MONHuN23/PcRemote/releases/latest`, stable SemVer only, no new dependencies) with ETag/`304` caching, 12 h optional automatic check toggle (`auto_check_updates`), 1 h error/rate-limit backoff, manual **Settings → Check for updates** sub-page displaying installed version, available version, and release notes, quiet non-intrusive Controls badge/entry, strict HTTPS + GitHub host/redirect allowlist, SHA-256 verification (`PcRemote.apk.sha256` + API digest cross-check), pre-install package ID / `minSdk` / monotonic `versionCode` / release tag / signing certificate consistency verification (plus re-verification before install launch and debug-to-release migration messaging), scoped `FileProvider` handoff to Android's native package installer, unknown-sources permission flow, cancel/stale-file cleanup, and UTF-8 BOM tolerance for local `android/keystore.properties` in `android/app/build.gradle.kts`.
- [x] **Targeted automated validation:** 114/114 targeted Android unit & Compose tests passed (18 new tests across `UpdateCoreTest`, `AppUpdaterFlowTest`, `UpdateUiTest` including loopback HTTP, cancellation, cache tampering, manifest/XML `FileProvider`, DataStore preservation + 96 existing tests across `ConnectionSheetTest`, `ControlsTest`, `ForgetPcTest`, `RemoteViewModelTest`, `AdversarialRegressionTest`, `ConnectionNoticeTest`, `MockupMatchTest`); `lintDebug` passed with 0 errors and 0 new warnings in updater files; visually inspected rendered `update-available.png`, `update-downloading.png`, and `update-ready.png`.
- [ ] **Production signing & physical-device acceptance (user):** After configuring the persistent keystore secrets and publishing a release-signed tag, verify on a real phone: live GitHub API check & asset redirect download, real `PackageManager` V2/V3 signing-cert inspection, `FileProvider` → Android Package Installer UI and "Install unknown apps" permission round-trip, in-place compatible upgrade preserving saved PCs/PINs/Tailscale/settings, and debug-to-release mismatch messaging.

## Pre-release distribution, signing & metadata prep · 1 January 2027

- [x] **Android persistent release signing & CI (`android/app/build.gradle.kts`, `android/keystore.properties.example`, `.github/workflows/android.yml`, `.gitignore`, [docs/frontend/release-signing.md](docs/frontend/release-signing.md)):** Added env-var and gitignored `keystore.properties` release signing (V2/V3, fail-fast on partial or missing release config, no debug fallback), tag-driven `versionName`/`versionCode` calculation, CI `apksigner` verification, temporary keystore cleanup, and migration/backup/recovery documentation. Verified via Gradle `--dry-run` (missing-config fail-fast, partial-config fail-fast, and disposable PKCS12 keystore task graph).
- [x] **Windows PE version & product metadata (`backend/packaging/make_version_info.py`, `.github/workflows/backend.yml`, `backend/tests/test_packaging.py`):** Added PyInstaller `VSVersionInfo` generator wired into Windows CI (`--version-file version_info.txt`) with post-build `FileVersionInfo` checks. Verified 12/12 unit tests including PyInstaller parser and `.toRaw()`.
- [x] **Authenticode / SignPath investigation ([docs/backend/release.md](docs/backend/release.md) §4):** Researched and documented SignPath Foundation, Microsoft Artifact Signing (Trusted Signing), Certum Open Source SimplySign Cloud HSM, and commercial OV/EV Cloud HSM options, eligibility, costs, and CI integration without purchasing or integrating any external service.
- [x] **Native Windows check of the 3 sandbox-blocked tests:** Re-ran `test_apps.py::test_real_windows_files`, `test_desktop.py::test_winreg_run_key_roundtrip`, and `test_window_desk.py::test_real_icons_and_names` outside the sandbox — **3/3 passed (0.48 s)**, confirming all three were sandbox restrictions only.
- [ ] **User prerequisite — generate Android release keystore & add GitHub secrets:** Run `keytool` locally outside the repository, store the keystore + passwords + SHA-256 fingerprint in an encrypted backup/password manager, configure `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` in GitHub Actions Secrets, and optionally smoke-test `workflow_dispatch` with `release_signing=true`.
- [ ] **User decision — Windows Authenticode signing:** Choose whether to adopt SignPath Foundation (requires adding an OSI-approved `LICENSE` file and signing policy first), Certum Open Source SimplySign, Microsoft Artifact Signing (requires an EU business entity), or remain unsigned with PE metadata + WDSI submission.
- [ ] **Final combined release (deferred by request):** Run final combined backend/Android validation, physical acceptance checks, and cut the `v*` tag only when ready.

## Reconnection behavior & UI polish · 1 January 2027

- [x] **Reconnection UI smoothness (`ConnectionNotice.kt`, `PowerMenu.kt`, `TopStatusBar.kt`, `ConnectionSheet.kt`):** Replaced static `Glyphs.Loader` and discrete jumping `attempt/3` bar with draw/graphics-layer `SpinningLoader` and `IndeterminateProgressBar` (verified 0 extra recompositions over 120 frames in `ConnectionNoticeTest` and visually inspected rendered `pad-trying.png` / `power-trying.png`). Preserved continuous animation across attempts, smooth mode crossfades, immediate Cancel, and consistent `PC powered off` / `PC sleeping` / `PC hibernating` / `PC restarting` labels.
- [x] **Intentional vs. unexpected disconnection (`win32_power_events.py`, `power.py`, `server.py`, `OkHttpWebSocketTransport.kt`, `RemoteViewModel.kt`):** Added hidden top-level Win32 `WM_ENDSESSION` / `WM_POWERBROADCAST` (`PBT_APMSUSPEND`) watcher and additive `1001` close reasons (`PC_SHUTTING_DOWN`, `PC_RESTARTING`, `PC_SLEEPING`, `PC_HIBERNATING`), suppressing reconnect on acknowledged/notified shutdown/sleep/hibernate, adding bounded `RestartWaiting` (15 s wait + 6 gentle attempts) for restarts, preserving normal 3-attempt reconnect for unexpected drops and unacknowledged/failed/cancelled power commands, and keeping manual disconnect non-reconnecting.
- [x] **Automated gate:** Backend `test_power.py` 61/61 passed (full non-Tk suite 1,687 passed / 18 skipped; 3 unrelated sandboxed Win32 OS checks failed: `mklink`, HKCU Run-key, `GetGuiResources`), real x64 `Win32PowerEventWatcher` `WNDPROC` lifecycle smoke passed; Android 565 tests (560 passed, 5 skipped, 0 failed), `assembleDebug`, and `lintDebug` (0 errors, 15 warnings, 1 hint) passed.
- [ ] **Physical acceptance (user):** Verify on real phone + Windows PC: smooth 60–120 Hz spinner/bar feel, PcRemote Shutdown/Sleep/Restart/Cancel, manual Windows Start-Menu Shutdown and Sleep/Wake (including Modern Standby if applicable), cancelled shutdown blocked by Notepad, Wi-Fi dropout recovery, and manual disconnect.

## Browser controls and installed apps · 1 January 2027

Base is the optimized working tree on 47d59cd. Keep the existing media cadence and LAN-only foreground references. Use the existing navigation row by default and keep the playback row intact. Verify the tab strip only on Close. Discover apps only in the PC picker and revalidate every selection before saving.

- [x] Guard browser actions, extend v1 and add phone placement and shortcuts. Three Chrome-family browsers. Exercised M9 Controls → Apps/Windows and Back, focus refusal, connection failure, TCL direct, Home-only and unverified, timer and playback at 393/320 dp. Initial tests caught outdated query expectations. Verified live non-destructive tab-strip checks (`can_close_tab`): Chrome (`TabContainer`), Brave (`BraveTabContainer`) and Edge (`EdgeTabContainerImpl`) all return `False` with 1 tab and `True` with 2 tabs without sending a close key.
- [x] Search local installed targets and add several with launch permissions off (`installed_apps.py`, `gui_picker.py`, `test_picker_filters_and_commits_together`, `test_search_installed`).
- [x] Run §E automation, review artifacts, build APK and Windows exe, tag `v1.4.0` and verify both workflows. Combined gate: Windows 1,713 passed, 18 skipped (1 transient Tk skip passed in isolated 39/39 `test_gui_window.py` rerun → 1,714 passed, 17 skipped; HKCU passed); Android 555 tests (552 passed, 3 skipped, 0 failed), lint 0 errors / 21 warnings / 1 hint; PIN (2/2), two-phone turns (2/2), and v1.3.0 cross-version loopbacks (2/2 both directions) all passed.

## Performance and reliability audit · 1 January 2027

- [x] Synced `codex/performance-reliability` to `origin/main` at `47d59cd` (v1.3.0). Verified the 11 pre-existing Android edits already match that tree. Read project constraints, v1, roadmap and CI. Preserve UI, wire format, authentication and input semantics.
- [x] Review touch → socket → injection, lifecycle and retry, polling, UI, native workers, startup and cleanup. Measure selected bottlenecks before code changes, reproduce defects with fakes, then repeat against the same workload.
- [x] Run §E automation, lint, packaging and cross-version loopbacks. See [measurements, test procedures and hardware follow-up](docs/performance.md).

**Review** — Covered gesture sampling, Compose pad and cursor, ViewModel, keyboard, discovery, retry, PIN and turns, dispatch, input, desktop, persistence, timers, apps, windows, display, media, startup and cleanup. M9 reference `f784060` matches the local HTML. Exercised Controls → Apps/Windows and Back, TCL direct, Home-only and unverified, timer and Back, focus refusal, connection failure, connected and Drag Lock at 393/320 dp. Compared normal and compact pad and Windows renders. No UI redesign.

**Android done** — 87 focused tests passed. `TouchpadScreen` derives contact separately from draw positions. `TouchpadLockTest` counted 30 → 0 Compose changes for 30 sent moves at 393 and 320 dp. `PcDesk` starts polling only on an offered, visible page. `DeskLinkTest` first request 2000 → 0 ms virtual. `RemoteViewModel` defers startup and disconnects on clear. Its test recorded 1 → 0 connections and 8 → 0 sends over 30 virtual seconds when settings arrived after backgrounding. `OkHttpWebSocketTransport` cancels unfinished sockets and closes established ones gracefully. `TransportTest` silent upgrade exceeded 2010 ms before and closed in 0.138 ms after on loopback.

**Windows measurements** — `backend/benchmarks/performance.py --mixer` measured 420 → 210 Core Audio scans over 210 snapshots, median batch mean 5.924 → 3.708 ms per snapshot. Eight concurrent cold label requests took 76.856 → 25.839 ms with eight → one 25 ms fake reads on three threads. `media.py`, `win32_media.py`, `win32_audio.py` now read both app levels together. `server.py` shares a label refresh, including across caller cancellation, without blocking explicit display work. 190 focused tests passed including new cases in `test_display.py`, `test_levels.py` and updated `test_media_robustness.py`.

**Reliability** — In `test_media.py`, an old +15 s seek merged with the replacement's −5 s, and the old volume write ran. `test_media_robustness.py` also reproduced a pause after timeout. Owner changes now invalidate pending playback, seek merging and volume targets in `server.py` and `media.py`. Timeout invalidates the worker's permission to send after lookup. Both reproductions passed in 168 focused tests. Cache isolation passed in the full suite.

**Validation** — Windows 1,703 passed, 18 skipped. One Tk file-read skip passed on isolated repeat, leaving 17 skips. HKCU passed. Android 550 passed, 3 conditional skips with no PIN. PIN, two phones and each direction with v1.3.0 passed 2 tests apiece. Only the live remote route remains skipped on Android. Lint 0 errors, 21 warnings and 1 hint. Local debug APK and Windows executable in `dist/performance-reliability/`. Packaged dry-run passed health, PIN, media and display checks. Updated §10 and the platform guides.

**Resume on hardware** — Start with §E Pair and recover and Point and drag. Compare latency, power, CPU and retained memory on the same hardware, then check editing, actual playback, display drivers and the VPN route. Keep browser automation during handover and isolation of stuck native calls for a separate fault-injection pass.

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

<a id="m8"></a>

### M8 — Convenience and remote access candidates

**Research only · 30 December 2026.** [Couch controls, comparisons and UX](research/CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md) · [Remote access, wake and development](research/REMOTE_ACCESS_RESEARCH.md) · [Issues and physical tests](research/OPEN_QUESTIONS.md#r8). Reviewed `origin/main` at `3e39d52` (v1.1.1). [PR #29](https://github.com/MONHuN23/PcRemote/pull/29) at `960ee29` contains M7.12. It is outside this baseline. Check its disposition before touching Power, the header or session state. Reuse its reviewed work once integrated. If unavailable, leave dependent tasks open. Do not duplicate its provider or allocate M7.12 again.

**Order.** Keep M7 physical acceptance and §E open. Start with M8.1 and the M5.3 evidence for M8.2. Verify manual connectivity before adding route automation. Add the Controls panel when timers or favorites justify it. Prefer the timer first if Power is ready, otherwise the launcher can proceed independently with its own desktop check. Profiles follow safe switching. For Codex, try 8a immediately. Use 3c and 6e only if manual startup is needed. Optional trials do not gate the ordinary releases.

**How to read the tasks.** Each unchecked row is one task. S means one focused change or evaluation, M spans state and integration, L is a platform-sensitive change to split across its listed checks. Dependencies are task IDs unless named explicitly. Acceptance and test columns apply in addition to §E. No runtime or protocol changes are approved by this entry.

- Before each bundle, read AGENTS.md and CONTEXT.md §5–6. Document any necessary additive v1 changes in §6 **first**, including bounds, old peers and errors. The descriptions below are design constraints only. Reuse optional authenticated capabilities, `request_id` and session checks. Do not add a handshake or a command interpreter. Unknown or absent capabilities must never cause a substitute action.
- For any new privileged operation, require PC opt-in and actual PIN verification. Recheck authorization and session immediately before accepting work. Schedule only an explicitly confirmed timer beyond the session. Keep one-shot clipboard permissions separate. Preserve ordinary trusted LAN no-PIN control. Before exposing any new action, account for the existing shared-address policy in M8.3. Never treat a claimed phone route as authorization.
- Bound work and replies within the existing queue and frame limits. Keep blocking Windows calls, filesystem access and COM off the movement loop. Maintain TCP_NODELAY, release on loss, no replay, no sensitive log content and no new required runtime dependencies. Use existing JSON updates with the shared writer lock and Android preferences. No database.
- Each shipping bundle extends the relevant platform guides and mock, parser and lifecycle tests. Run §E automation, both isolated PIN modes when the boundary changes and old/new client pairs. No physical input, power, topology, wake packets or app launches in automation. Record separate physical outcomes by device and build. Update this plan and CONTEXT.md §10 only for work actually completed.

#### M8.1 — Bring a window back and make display recovery visible

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 1a · Clarify Displays in `DisplaySheet`, Settings and help | M5.2–3 · S | Replace “Turn off” with “Disconnect from desktop”. Distinguish cursor Jump, main display and panel power. With one active screen retain a reachable route to Displays and explain Extend limitations and local recovery. Do not change `disable`. | `DisplaySheetTest` / `DisplaySwitchAuditTest` with 1, 2 and 3 screens, no provider, old PC, long names and last-display guard. Check Settings after Only. |
| [x] 1b · Recover foreground windows with fixed shortcuts | Existing `key` · S | Add Previous app (Alt+Tab) and Move window left/right (Win+Shift+arrow) to `KeyboardShortcut` and reuse the two moves in Displays with multiple active screens. Single tap, no repeat, unchanged five defaults. Indicate the foreground window, never claim a verified destination. | `ShortcutSettingsTest`, `ProtocolTest` and fake input assert exact keys and reversed releases once. Verify swipe, rotation, disconnect, held touch and no IME popup. Try a disposable normal and maximized window on the TV. |
| [ ] 1c · Check the actual return path before extending CCD | Q1.2, 1a · S | Record R8-D in [open questions](research/OPEN_QUESTIONS.md#r8). Classify missing target, inactive path, wrong input and panel sleep separately. Record a working physical recovery before any disruptive trial. | Existing M5.3 hands-on Keep, Revert and timeout with a local operator, plus the two-monitor extended layout and TV. Record untested combinations. |

1a and 1b were built on 30 December 2026 and checked with automated tests only. 1c, and trying the moves on a normal and a maximized window on the TV, are hands-on: [steps](research/OPEN_QUESTIONS.md#r8-d-steps).

#### M8.2 — Make guarded display changes report what happened

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 2a · Reproduce result and deadline mismatches | M5.3 · S | Add deterministic failing fixtures for refused restore, failed persistence, expired Keep, delayed enumeration, late native completion and unchanged two-of-three Extend. Separate observed state from intended state. | Extend `test_display_switch.py` with fake provider, clock, DLL and WebSocket. Reproduce the old false success before changing behavior. |
| [x] 2b · Serialize and verify apply, commit and undo | 2a · M | Reuse `DisplayChangeGuard`. Serialize native mutations through completion, including after timeout. Recheck owner, deadline and trial layout before saving. Restore the original snapshot on mismatch or lost owner. Distinguish verified rollback, temporary-only Keep, unknown state and failure. A stalled worker cannot overlap another change. | Race Keep against expiry, late apply, hot-plug, `4002`, disconnect and stop. Assert no second mutation in flight, no save before Keep, no stale success, no cursor lock, and continuous fake movement processing. |
| [ ] 2c · Surface recovery and time remaining on both clients | 2b · M | Use the server deadline for the displayed remaining time. After any failed mutation return a fresh listing or explicit uncertainty. Recovery stays visible above IME, Settings, Power and panels. Explain local rescue and process-crash limits. No false “all on” for an unchanged subset. | Compose countdown, delayed replies, Back, rotation, stale confirmation and older peers. Repeat 1c with slow HDMI. Verify the actual layout and audio endpoint before and after each trial. |

All three were built on 30 December 2026 and checked with automated tests only. No real display was changed. 2c stays open for its hands-on half: slow HDMI, the actual layout and the audio endpoint ([steps](research/OPEN_QUESTIONS.md#r8-d-m82)). The PC window can answer Keep / Revert too, as in the approved prototype.

#### M8.3 — Basic Tailscale compatibility, independently of wake

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] 3a · Verify the existing manual route and document its limits | Official clients, isolated PIN server · S | Follow [remote research §1–2](research/REMOTE_ACCESS_RESEARCH.md). Record IP and MagicDNS separately, one allowed phone, effective grants, firewall profile and one denied device. Document the present shared-address and no-PIN risk before recommending use. No network discovery outside LAN. | R8-N hands-on with mobile data, DNS disabled, VPN disconnected, wrong port and unchanged home pairing. Record inability to perform any case. |
| [x] 3b · Add explicit PC permission for the remote route | 3a, explicit scope decision on stricter shared-range policy · M | Default off. Check local destination, exact allowed peer, normalized shared ranges and actual PIN on the server. Deny unsupported tailnet IPv6 and ambiguous paths. Scope health and WS consistently, exclude remote discovery. Block or close on permission and PIN changes. Preserve Origin rejection, throttling and trusted LAN behavior. Explain migration to existing VPN users. | `test_auth_throttle.py`, `test_discovery.py`, `test_server.py`, GUI fakes. Cover mapped IPv4, CGNAT outside allowlist, IPv6, wrong interface, `--no-pin`, revocation during auth, old client and both LAN modes. Test against the effective host firewall separately. |
| [x] 3c · Add one optional manual remote address to Connect to PC | 3b · M | Reuse `SettingsStore`, `ConnectionSheet` and `OkHttpWebSocketTransport`. Migrate one saved LAN endpoint unchanged. Pair remote separately. Accept an approved IPv4 or bound MagicDNS FQDN. Reject changed resolutions, redirects, proxy fallback and PIN downgrade. Show selected route, help, retry and forget. Never equate address with verified VPN identity. | `ConnectionSheetTest`, `TransportTest` and `RemoteViewModelTest` with fake resolver, endpoint changes, app background, stale callbacks, user stop, `403`, `4001` and `4002`. Verify no credential crosses endpoints. Repeat R8-N including ordinary LAN without Tailscale. |
| [x] 3d · Limit optional remote actions | 3b, each applicable capability · S | Deny clipboard, topology, immediate Power, timer and launcher over the remote route by default. Check on dispatch even if a legacy client sends the request. Where allowed later, require explicit PC permission per feature. Document that keyboard and mouse control themselves are powerful. | Fake WS with missing capability, forged client-side route label and permission revoked mid-operation. Confirm media and LAN clipboard behavior have not changed. Repeat when integrating M7.12. |

3b–3d were built on 30 December 2026, off by default. They change an existing behavior: the shared address range is refused until the owner allows it. Merging that is the scope decision that 3b asks for. 3a's limits and hands-on list are written down ([steps](research/OPEN_QUESTIONS.md#r8-n-m83)), but nobody has run it on a real tailnet yet, so 3a stays open. Timer, Power and launcher do not exist on this branch: the server refuses every message type that is not on its remote list, so they start out refused. Repeat 3d's check when M7.12 is merged. Done with M8.4: Power is not offered and is refused over the remote route (`test_power_is_for_home_only`).

#### M8.4 — One Controls panel, same touchpad

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 4a · Fit Controls into the existing shell | M7.11, reconcile PR #29 · S | Use the Settings slot for Controls, with Settings still reachable inside. Reuse `WorkPanel`, fixed Close, scrollable content and the current theme. Keep PC, Media, conditional Displays, Jump, playback, dock and Keyboard intact. Stage with real actions, never ship empty categories. | Render `ShellTest` and Compose previews at 320, 360 and 412 dp, landscape, 1.5× and 2× text, with and without M7.12. Confirm 48 dp targets and no lost pad area. |
| [x] 4b · Wire a single menu and detail path | 4a · M | Active timer, up to four favorites, Apps, Displays, Power & timer, configured TV and Settings per [R8 §2](research/CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md). Reuse existing panels, with a single Back destination. Suppress unsupported sections. Preserve last-known offline status and independent TV access. Optional last quick button opens Controls only. | `ActivityRecreationTest`, `TouchpadLockTest` and LoopbackMockTransport cover drag release once, Smart IME, scrolling, pending display confirmation, offline and rotation. Verify one-thumb reach and TalkBack on the phone. |

4a and 4b were built on 30 December 2026 and checked with automated tests and rendered screens. One-thumb reach and TalkBack need the phone ([steps](research/OPEN_QUESTIONS.md#r8-d-m84)). Only what exists is listed: Displays, the window moves from the approved prototype, Power and Settings. Timer, favorites, Apps and TV appear with their own tasks.

#### M8.5 — One PC-owned sleep timer

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 5a · Reuse immediate power safely | Accepted M7.12 or equivalent reviewed provider · S | Share `PowerControl` serialization, mock and capabilities for immediate and timed actions. Explicit allowlist for sleep and shutdown. Never map an unknown action to shutdown. Report accepted, blocked, failed and unverified outcomes accurately. No forced closure. | Extend fake `test_power.py` for veto, other users, privileges, already shutting down, sleep acknowledgement followed by failure and unknown action. No real power calls. |
| [x] 5b · Implement one countdown independent of the socket | 5a, config writer · M | Follow [R8 §5](research/CONVENIENCE_AND_REMOTE_ACCESS_RESEARCH.md). Validate 1–86,400 integer seconds. Use elapsed time including sleep, persist one revision and last result. Claim once before dispatch. Phone closure or replacement leaves it running. Missed deadlines, process restart, uncertain completion or revoked permission never trigger catch-up. | Fake clock, resume before and after deadline, time-zone and clock changes, write failure, crash either side of dispatch, competing edits, duplicate requests, timer during display trial and conflict with immediate power. Check unrelated config survives. |
| [x] 5c · Provide authoritative status, edit and cancellation | 5b, §6 design · M | After PC opt-in and verified PIN, support query, create, revision-checked replacement and cancellation. Refresh on connect and change. Lost acknowledgement leads to a query only. A second phone can manage the authenticated PC timer after takeover. Stop stale requests. Reject edits once dispatch starts. | Wire fixtures and both dry-run modes. Disconnect before and after commit, new owner, duplicate ID, bad unit, stale revision, `4002`, no-PIN, old clients, malformed and oversized input. |
| [x] 5d · Put the same timer on phone and PC | 4b, 5c · M | 15/30/45/60 min, custom seconds or minutes, target, finish time, unsaved-work warning and explicit confirmation. Show remaining time, edit, cancel, offline uncertainty and last outcome. PC status, warning, local cancel and quit warning remain usable without a phone. | Compose and Tk fakes, boundaries 0/1/86,400/86,401, overflow, phone killed, delayed acknowledgement and local cancellation. R8-P with disposable work and a separate TV timer. |
| [ ] 5e · Optional hibernation | 5a–d, R8-P hardware support · S | Offer hibernate only after capability and privilege checks. No change to system power settings. Never fall back to shutdown. | Fake unsupported, denied and successful suspend-to-disk. Separately verify physical resume and timer status. |

5a–5d and the code of 5e were built on 30 December 2026, off by default ([design](docs/backend/sleep-timer.md)). Everything was checked with fakes, rendered screens and the dry run, never with a real sleep or shutdown. 5e stays open until a real PC has hibernated and come back ([steps](research/OPEN_QUESTIONS.md#r8-p-m85)). Choices made while building: hibernate is only in the timer and not in the Power menu; an immediate sleep, restart or shutdown waits until the timer is canceled; there is no display-off or TV action, and no permission for the remote route.

#### M8.6 — Approved favorites and project shortcuts

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 6a · Define PC-owned favorites and local editor | Existing config and desktop window · M | Owner selects and approves up to 12 installed applications, names, local EXE and optional working directory. Suggest installed browser, player, calculator and a fixed Sound settings destination. Allow add, inspect, reorder and remove. Retire changed IDs. No unapproved launch, shell, script, elevation, remote path or client arguments. | Config round trip and Tk fakes for duplicate IDs, rename, uninstall, replaced targets, redirected paths, spaces, non-ASCII and disabled permission. Verify tray and console still work. |
| [x] 6b · Resolve and activate or start one app | 6a, §6 design, verified interactive session · M | Reuse the unique-window checks from `win32_video.py`. On a worker restore and verify a single eligible window, otherwise start an approved absent app once. Distinguish multiple matches, denied focus, missing target and launch accepted. No second launch after ambiguity or timeout. Return only safe labels, icon category, ID and outcome. | Mock process and HWND APIs, same-name different EXE, PID reuse, minimized, multiple windows, broker process, locked or unknown session, stale ID, duplicate request and disconnect. Verify PIN and no-PIN loopbacks with fake launch. |
| [x] 6c · Present the approved list on the phone | 4b, 6b · S | Reuse shortcut ordering patterns. Users choose, hide and reorder up to four pinned entries per PC. PC removal takes effect on refresh. No broad inventory, file picker or configuration writes from Android. | Compose with empty, disabled, stale and long-name entries, old server, PC switch, restart, rapid double tap, failed focus and safe retry after status check. |
| [x] 6d · Add a trusted project preset | 6a–c · S | Local folder and validated, application-specific fixed argument vector only. Check VS Code with a trusted folder. Preserve app trust prompts. Keep unsupported tools manual. A project change requires renewed local approval. | Fake argument-vector assertions for quotes, spaces and rejected switches. Test two disposable local projects, running editor and ambiguous window. Verify no paths or parameters in replies or logs. |
| [x] 6e · Allow selected favorites remotely | 3c–d, 6b–c · S | Separate PC approval per entry, active unlocked console required. No automatic launch on wake or reconnect. Include only allowed entries on that route. | Old and new clients, wrong endpoint, removed permission, session switch and replay. Hands-on launch of an innocuous app over the restricted test route. |

6a–6e were built on 30 December 2026, off by default ([design](docs/backend/apps.md)). Everything was checked with fakes, rendered screens and the dry run; no test started an app. A real browser, player, VS Code project and the launch over Tailscale are still to be tried ([steps](research/OPEN_QUESTIONS.md#r8-a-m86)). Choices made while building: an approval is bound to the program's version information, so an app may update itself, and this is not a signature check; an elevated PcRemote starts nothing; several windows mean that nothing happens; project presets exist only for VS Code; there is no choice of a target display.

#### M8.7 — Desktop, Cinema and All displays

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] 7a · Enumerate inactive but available targets on demand | 1c, 2c · M | Keep `displays` active-only for existing clients. Build a separate, bounded CCD candidate list for setup. Deduplicate possible paths by target, distinguish missing, busy and ambiguous, and exclude unsafe guesses. Do not query all paths during movement or media polling. | Fake CCD, insufficient buffers, hot-plug, identical names, unavailable targets, multiple adapters, virtual modes and clones. Compare against Windows Settings on the target desk. |
| [x] 7b · Capture and resolve known-good profiles | 7a, M5.4 · M | Store PC-only stable keys, primary and relative positions in the existing config. Capture a working Desktop or Cinema. Compute All displays from current compatible targets. Resolve against fresh paths after reboot. Require remapping on ambiguity. | Pure fixtures for two desk displays and a TV, changed LUID, primary removed, duplicate EDID, port change, gaps, negative positions and missing TV. Verify no binary snapshots or persistent runtime IDs. |
| [x] 7c · Apply a complete target set once | 7b, 2b · L | Plan compatible source assignments, valid mode indices and a connected layout with one origin. Enable one inactive target without enabling others. Validate before temporary apply. Read back the exact set and primary before Keep. Use one guard. Roll back a mismatch. Preserve current `only`, `disable` and `set_primary` semantics. | Extend pure planner, DLL, mock and WS tests. Include unchanged Extend with missing TV, bandwidth refusal, failed rollback, stale target, concurrent requests, takeover and zero targets. Ensure brightness and cursor state refresh. |
| [ ] 7d · Put profiles and recovery in Displays | 7c, §6 design · M | Preview changed screens and primary. Show active and available targets separately, with Enable and Disconnect. Keep the existing confirmation. No blind keep, automatic TV-only, remote-only trial or hidden configuration on older PCs. | Compose with 1/2/3/6 targets, unsupported list, mixed scale, lost and renamed target. R8-D including relaunching apps after Desktop, prompt recovery from Cinema, HDMI sound, reboot and cable change. |

7a–7d were built on 30 December 2026 ([design](docs/backend/display-profiles.md)). Everything was checked against a strict fake of the Windows display calls, rendered screens and the dry run; no real display was changed. 7a and 7d stay open until the list has been compared with Windows Settings at the desk and the profiles were tried on the real screens ([steps](research/OPEN_QUESTIONS.md#r8-d-m87)). Choices made while building: a saved position wins over what Windows remembers, a guessed one gives way to it; All displays is worked out each time and can't be deleted; saving the current layout takes its primary display, too; Keep with another primary makes it the profile's default; the PC window can save and try profiles as well; Cinema only changes the displays and starts no app or TV action; profiles work at home only and need no extra switch on the PC, like the other display changes.

#### M8.8 — Codex startup check and optional route selection

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] 8a · Try the existing desktop host first | Paired ChatGPT mobile app and Windows host · S | Follow [remote research §5](research/REMOTE_ACCESS_RESEARCH.md). If the host already runs at sign-in and survives sleep, simply wake the PC and switch to ChatGPT. No PcRemote development UI. | R8-S. After resume check the host in ChatGPT and edit a disposable local file. Record any lock or login requirement. |
| [ ] 8b · Start Codex through one ordinary favorite if needed | 8a, 6e · S | Approve the actual desktop host locally. One tap requests startup or reports already running. Switch manually to ChatGPT. No CLI session, project parameters, mobile link or status polling. | Test stopped and running hosts, blocked launch and backgrounding PcRemote. Verify no duplicate instance and confirm readiness in ChatGPT only. |
| [ ] 8c · Optional Auto mode | 3c–d, R8-N, trustworthy route evidence · M | Keep a healthy socket. After loss select one eligible endpoint at a time. Never send a cached PIN to an ambiguous network. Suggest a route for manual choice if trust cannot be established. Bound retries, suppress stale results and stop on rejection, replacement, cancellation or downgrade. | Fake Wi-Fi, VPN, cellular, overlapping private addresses, slow relay, DNS change, captive network, `4001` and `4002`. Compare LAN input and release timing before and after. No two authenticated sockets. |

M8.8 added no code (30 December 2026). 8a needs the real PC and phone ([steps](research/OPEN_QUESTIONS.md#r8-s-m88)). 8b is not shown to be needed; if it is, the M8.6 editor is unlikely to be enough, because the ChatGPT desktop app is a Store package whose folder changes with updates. 8c has no route evidence: R8-N has not been run.

#### M8.9 — The phone matches the prototype

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] 9a · Icons, front window and cursor from the PC | 5a, 6a · M | The PC gives each approved program's own icon, names the app in front without its title, moves it to a named display and reads back where it is, and says where the cursor is while the phone shows it. At home only, except the icons. | Fake windows and `user32`, real sockets, remote refusal, dry run. |
| [x] 9b · Every panel as in the prototype | 9a · L | Controls, Settings, Sleep timer, Windows, Displays, profiles, Apps and favorites match the prototype's layout, words, sizes and colors. Small phones, large text and landscape still work. | Rendered pages beside the prototype, existing panel tests. |
| [ ] 9c · Try it on the real PC, phone and TV | 9a–b, new exe and APK · S | [Steps](research/OPEN_QUESTIONS.md#r8-m-m89). | Hands-on. |

#### Independent experiments and parking list

**These tasks do not block M8.** Each experiment starts with evidence from existing tools. A positive trial can justify a separate implementation decision. No live power or network changes in automated tests.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] X1 · Evaluate PC display sleep | 1c, local recovery · S | Separate OS display sleep from CCD disable, brightness and physical standby. Add a timer target only in a later decision if wake is repeatable. Exclude generic DDC power writes. | R8-D with input wake, media active, dock, deep sleep and panel-button fallback. |
| [ ] X2 · Verify local PC wake externally | Owner hardware, no PcRemote WoL · S | Record eligible adapter, wake states and failure guidance. Built-in sending remains excluded by AGENTS.md §5. | R8-W using an existing LAN sender before and after long idle. Distinguish packet sent from authenticated readiness. |
| [ ] X3 · Verify remote wake with existing equipment | X2, restricted access to a local sender · S | Confirm router, NAS, Pi or UpSnap can wake one authorized target. Document the no-sender case. No extra PcRemote daemon. | R8-W over mobile data including denied device, sender down, loss, timeout, cancellation and cold boot waiting for sign-in. |
| [ ] X4 · Evaluate an optional return-to-PC flow | 3c, X3, explicit scope approval for any integrated wake · M | Offer a saved private control page, then bounded foreground status checks and normal reconnection. No credential-bearing link or automatic resend. A local sender would require separate scope approval. | Fake time and status replies, unavailable sender, user cancellation, background, `4001`, `4002` and duplicate wake. Verify no direct public traffic. |
| [ ] X5 · Qualify TV actions without building a provider | TCL owner, official remote or existing HA · S | [M9.4, bundle D](#m94) breaks down this trial. Record each direction on this firmware, including the actual PC port. | R8-T and R9-T. PC off for independent checks, live HDMI for PC picture and sound. No ADB, root or assumed URI. |
| [ ] X6 · Decide on combined actions | 5d + X5 for Good Night, 6c + 7d for Cinema · M | [M9.4, bundle E](#m94) covers the timer decision. Keep Cinema manual through input verification and Keep before any launch. | Fake partial and late results, no phone, TV already off, PC veto, lost HDMI and skipped launch. Verify both devices separately. |

**M8.9 supersedes part of the parking list.** Icons, foreground moves to named displays and an Apps destination selector exist. Reliable placement of a specific window is covered by M9. **Postpone** Start menu import, saved per-app placement rules, extra keyboard presets and process indicators. **Reject** arbitrary arguments or scripts, custom routines, an embedded VPN, a new remote desktop or terminal, a pre-login input service, automated login, universal TV adapters and public port exposure. [IMPROVEMENT_PLAN.md](IMPROVEMENT_PLAN.md) remains an index to this single backlog.

<a id="m9"></a>

### M9 — Individual windows, TCL input selection and connection controls

**Research and planning · 30–31 December 2026.** [R9 findings and options](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md) · [Reproductions and device checks](research/OPEN_QUESTIONS.md#r9) · [Task prompts in Hungarian](docs/m9-prompts.md). The reviewed M8.9 tree at `7c7e130` matches `main` at `72873bb` (v1.2.0). Existing M7, M8.9 9c and §E hardware gates remain open. Bundles A, G, H and I are implemented since, at the owner's request. B and C follow, the TV bundles D–F wait.

**Every M9 UI change.** Use the [interactive mockup](docs/mockups/pcremote-m9-interactive.html) for layout, copy, navigation and behavior. Run `git fetch origin` and read `git show origin/codex/m9-interactive-mockup:docs/mockups/pcremote-m9-interactive.html` (reference `f784060`). Open the matching HTML in a browser. Try Controls → Apps and Windows, TCL TV and Sleep timer. Change Scenario and TCL capabilities, including failure and limited modes. Compare the affected screens and Back behavior against the running UI at normal and small sizes. Record the cases checked and explain any differences.

The demo simulates devices. Use real permissions, capabilities and §6. Keep unverified TV actions and combined scheduling unavailable. For G–I reuse Connect to PC and touchpad styling. The demo's “Connected elsewhere” shows legacy takeover. Follow G–I for Forget PC, the retry limit, Cancel and automatic handoff. [Browser observations](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#prototype).

**Order.** A → B → C for windows. D can be tried independently now, starting with HDMI. D and E detail X5/X6, so record the results once. A positive D decision can unlock F without waiting for a shared timer. TV work never blocks window releases. Use M8's S/M/L sizes, task gates and authorization rules. Before each bundle read AGENTS.md, CONTEXT.md §5–6 and the linked findings. Define any additive v1 changes in §6 first. Keep legacy messages and defaults intact. Each shipping bundle requires its platform guides, §E automation, isolated PIN and no-PIN loopbacks, old/new pairs and separate device evidence. Update §10 and task status only for completed work.

<a id="m91"></a>

#### M9.1 — A shared, read-only window list

**Bundle A · Windows and contract.** [Selection, privacy and budgets](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#windows). A list must be useful even with titles off. **A1–A4 are implemented and tested with fakes, sockets and a dry-run PC. Off until the owner turns on “List individual windows” on the PC. The [hands-on check](research/OPEN_QUESTIONS.md#r9-w-a) is open.** Details: [window-list.md](docs/backend/window-list.md) and [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#window-list-m91).

The phone's **Active** and **By display** views were built here and not in B3, because the prompt for A asks for the same list on the phone. What is left for B3 is the selection, the details page and its actions. The list for one app (`app_id`) is ready for B4.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] A1 · Reproduce M8.9 limitations | 9a–b · S | Turn [W1–W6](research/OPEN_QUESTIONS.md#r9-issues) into deterministic fixtures before changing behavior. Record the current 9c baseline separately. | Fake desks, DLLs and clocks, `MockupMatchTest`, lost and reordered replies. No real input. |
| [x] A2 · Define what each session may see and do | A1 · M | Document separate optional list and action capability, strict bounds, request IDs, expiry, partial results and legacy behavior. Default off on PC, local PIN session and unlocked console only. Separate title consent. Include PC switches, revocation and cleanup. Preserve launch approvals. | Parser fixtures both ways. Reject forged IDs, extra fields, stale grants, locked and remote requests. Verify no caption, path or native handle leaks, including W3. |
| [x] A3 · Enumerate and match once | A2 · M | Extend `WindowDesk`, `MockWindows` and `WindowService`. Filter top-level windows, include minimized ones, match approved entries on PC, map active displays uniquely, issue short-lived references. Filter by app or monitor before truncation. One worker scan per snapshot. | `test_window_desk.py`, `test_launcher.py`, `test_apps.py`. Same EXE, project and Store exceptions, hung, cloaked, modal, duplicate and missing screens, partial scan. |
| [x] A4 · Deliver bounded snapshots and icons | A3 · M | Share one snapshot format for both views. Send text before optional icons. Scope icon access to allowed keys, handle eviction and limit concurrent requests. Keep the input path clear. | Fake WebSocket and phone with 0/1/64/65+ windows, Unicode byte limit, W5, slow readers and 120 Hz mock input. Compare latency to baseline in [R9-W](research/OPEN_QUESTIONS.md#r9-w). |
| [ ] A5 · Hands-on check | A4 · S | The [steps](research/OPEN_QUESTIONS.md#r9-w-a) with the real PC, phone and TV. | By the owner. |

**Automated gate, 31 December 2026.** Backend 1584 tests passed, 19 skipped, 4 strict expected failures (W1, W2 and two for W4). Android 514 tests, 0 failed, 5 opt-in live tests skipped. Lint without errors. `LiveBackendIntegrationTest` with and without a PIN and `LiveTwoPhonesTest` passed against `--dry-run`. 120 Hz mock input beside constant lists and icons: p95 4.1 ms instead of 2.4 ms, longest gap 14 ms, nothing lost ([all numbers](docs/backend/window-list.md#measured)). Compared with the prototype at 412×838 (Active, By display with and without titles, partial list, unknown display, permission off) and 320×640; also rendered in landscape and with double text. Differences: rows have no arrow and can't be tapped before M9.2, with a partial list every empty display says “Could not read this display”, and the PC window's Permissions page holds only the two switches of this bundle, because the others have their own places there. Nothing was tried on a real phone or PC.

<a id="m92"></a>

#### M9.2 — Select, switch and move from either panel

**Bundle B · Shared phone controls and exact targeting.** [Interaction choices](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#ux). This is the first useful release for moving a background window. **B1–B4 are implemented and tested with fakes, sockets and a dry-run PC. Off until the owner turns on “Manage individual windows” on the PC. The [hands-on check](research/OPEN_QUESTIONS.md#r9-w-b) is open.** Details: [window-actions.md](docs/backend/window-actions.md) and [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#window-details-m92).

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] B1 · Bind one command to one selection | A4 · M | Revalidate session, permissions, window identity and layout before every step. Serialize conflicting changes through native completion. Deduplicate commands. No foreground substitute or replay. | Fake handles reused in same/different processes, changed owner, lock, hot-plug, `4002`, timeout, display trial and fullscreen races. Cover W2. |
| [x] B2 · Focus or move a normal window | B1 · M | Focus only on request. Move without prior focus, preserve work-area position and verify the selected window. Replace icon/name matching for Apps placement. Hide unsupported destination controls. Keep the legacy manual moves. | W1, W4 and W6. Change focus between replies, refuse focus, lose an answer and close a running app before tapping. No unintended start, move or duplicate. |
| [x] B3 · Share the list and actions in Controls | B2 · M | One ViewModel selection and detail view. (Active / By display is there since A.) Keep Previous app, Show desktop, both directional moves, recovery and Displays. | `WindowRecoveryTest`, `ControlsTest`, `MockupMatchTest`. One display, duplicate labels, rename, no target, stale data, reconnect and Keep / Revert. |
| [x] B4 · Add the Apps secondary action | B3 · M | Preserve favorite taps, normal launch confirmation and special targets. Separate the running row's switch action from its window button. One match goes to details, several open a filtered picker. Back restores the caller. | `AppsScreenTest`, `AppFavoritesTest`, `LoopbackMockTransport`. Zero, one, multiple and uncertain matches. Confirm identical targets from both panels, legacy fallback and R9-W reach. |
| [ ] B5 · Hands-on check | B4 · S | The [steps](research/OPEN_QUESTIONS.md#r9-w-b) with the real PC, phone and TV. | By the owner. |

**Automated gate, 31 December 2026.** Backend 1618 tests passed, 20 skipped, no expected failures left; 38 tests of the PC window. Android 540 tests, 0 failed, 5 opt-in live tests skipped. Lint without errors. `LiveBackendIntegrationTest` with and without a PIN and `LiveTwoPhonesTest` passed against `--dry-run`. Compared with the prototype at 412 and 320 dp, in landscape and with double text. Differences: **Window size** and **Close** are not shown before M9.3; minimized and fullscreen windows can't be moved yet and say so; the destination display in Apps appears only with the new switch on; notices stand where the app already shows them. Not verified: real Windows programs and a real phone.

<a id="m93"></a>

#### M9.3 — Manage the selected window

**Bundle C · State and close.** Ship only the operations verified for that window. A failed operation must leave other windows alone.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] C1 · Minimize, maximize and restore | B4 · M | Offer valid actions for the observed state. Read back the target and report denied or uncertain results. Explain possible activation. | Fake delayed and refused show events, foreground unchanged or changed, hung, elevated and non-resizable targets. |
| [x] C2 · Move special states | C1 · L | Verify maximized placement and later restore. Qualify minimized moves separately. If preservation fails, offer explicit restore then move or disable the action. Keep unsupported fullscreen cases out. | W4, negative coordinates, mixed DPI, taskbar offsets, unplug between steps, restore after move and [R9-W](research/OPEN_QUESTIONS.md#r9-w). |
| [x] C3 · Request close safely | B4, C1 · M | Confirm the named target separately, revalidate, post once. Distinguish requested, gone and unverified. Never dismiss a save prompt or terminate a process. | Changed selection during confirmation, duplicate titles, save, veto, hide to tray, timeout, lost reply, old clients and takeover. |
| [ ] C4 · Verify the complete path | C1–3 · S | Record §E and R9-W with actual phone, PC and TV. Compare original shortcuts and both paths to the same window. Document unavailable cases. | Normal and large text, landscape, TalkBack, one thumb, physical display changes and reconnect with disposable windows. |

**Automated gate, 31 December 2026.** C1–C3 done. Backend 1699 tests passed, 17 skipped; Android 546 tests, 0 failed, 5 opt-in live tests skipped; lint without errors (local Windows run). C4 and real windows, PC and phone are not verified.

<a id="m94"></a>

#### M9.4 — TCL 55C6K input and power decisions

**Bundle D · X5, existing tools only.** [R9 TV evidence](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#tv). Either direction can fail independently. An unsupported or untested capability is a valid recorded outcome.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] D1 · Identify the PC port and verify both directions | R8-T · S | Record region, build, service, wiring and actual source. Verify Home from live HDMI, then direct PC input from Home, another source and the same port. Classify direct, menu only, ignored or untested. | [R9-T](research/OPEN_QUESTIONS.md#r9-t) with factory remote, Google TV app and any existing paired controller. Confirm picture, sound, timing and CEC side effects. |
| [ ] D2 · Qualify power separately | D1 · S | Check discrete standby on an awake and already sleeping TV, wake by standby duration and the built-in timer. Record any existing HA source readback. | PC off, Wi-Fi or Ethernet, full shutdown, network loss and firmware retest. Never infer standby from disconnection. |
| [ ] D3 · Choose the smallest useful route | D1–2 · S | Prefer working external controls or a configured HA panel. Consider direct Android v2 only for proven value. Reconcile historical M6.1 and AGENTS.md §5 before any client work. Keep M6.2 text and a full remote deferred. | Review pairing, peer verification, revocation, offline behavior and UX. Record go/no-go per action. No change to the PC link. |

**Bundle E · X6, conditional planning.** [Good Night constraints](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#timer). No shared timer implementation in this decision.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] E1 · Check independent timers | 5d, D2 · S | Verify PC Good Night and the TCL's own timer separately, including edit and cancel. A phone-only TV link keeps combined scheduling hidden. | R8-P and R9-T with the phone absent. Record both endpoints and actual outcomes. |
| [ ] E2 · Decide whether combined operation is justified | E1, D3 · M | Require phone-independent control and verified discrete standby. Preserve one durable claim, TV first, PC last, separate outcomes and no catch-up. Default to stopping on uncertainty. | Walk through time budget, stale revision, revocation, PC veto, TV already asleep, toggle-only provider, interruption and display trial. If evidence is insufficient, keep independent timers. |

#### M9.5 — Optional TCL controls after device qualification

**Bundle F · Android only, conditional.** Choose at most one route from D3. Stop at F1 if an existing panel meets the need. If the external tools suffice on their own, leave the app unchanged.

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [ ] F1 · Offer the existing TV panel if chosen | D3, configured HA Companion · S | Open only a locally configured TV dashboard from Controls, also with the PC offline. No credentials in links or automatic commands. Hide when unconfigured. | Missing handler, wrong instance, offline, Back, no PC session and no effect on the Windows controls. |
| [ ] F2 · Pair a single TV if direct control is chosen | D3, recorded TV-only scope decision · L | Isolate pairing and control from PC credentials and transport. Verify the peer, store the client identity in Keystore, support forget and re-pair. No PC-side TV service. | Fake discovery and service, changed peer, invalid code, revoked pairing, timeouts, permission denial and lifecycle. Confirm on the recorded firmware. |
| [ ] F3 · Offer only verified input and power actions | F2, D1–2 · M | One TCL row in Controls. Offer Google TV Home and the observed PC HDMI port, or a manual Inputs menu where appropriate. Expose standby and wake independently. Distinguish sent from verified. No timer dependency. | Fake unsupported actions and dropped replies, no repeats on reconnect, phone-only operation and full R9-T retest after firmware changes. |

<a id="m96"></a>

#### M9.6 — Forget a saved PC from Connect to PC

**Bundle G · Android, 31 December 2026.** [Connection UX and design](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#connections) · [R9-C findings and checks](research/OPEN_QUESTIONS.md#r9-c). G → H → I is independent of the window and TV work. Apply the M9 gates above. G and H need no wire change. **G1–G2 are implemented and tested with fakes and a dry-run PC. The [hands-on check](research/OPEN_QUESTIONS.md#r9-c-g) on a real phone, PC and tailnet is open.** H and I are implemented too; I changes the wire (additive). Details: [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#connect-to-pc-m96) and [networking.md](docs/frontend/networking.md#forget-pc-m96).

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] G1 · Forget the selected saved endpoint | M8.3, M8.6 · S | Extend both SettingsStore implementations. Remove the selected local host, port, name and PIN or the separate Tailscale record atomically. Preserve the other route, shared favorites still in use, Drag Lock and unrelated preferences. Never match credentials by hostname. | DataStore and memory fixtures for local only, remote only, both, equal names, legacy preferences, failed write and delayed login save. |
| [x] G2 · Put Forget PC beside each saved entry | G1 · M | In Connect to PC show the route, name and address in a confirmation, even offline. Keep Disconnect separate. Stop matching work before removal. Clear the forgotten target and credentials from memory. Forgetting the active endpoint leaves the phone disconnected without fallback. Removing an unused entry leaves the current session alone. | ConnectionSheetTest and RemoteViewModelTest with cancel, active drag, pending login, another selected host, late callbacks, restart and rediscovery as an unsaved PC. No server reset or timer cancellation. |
| [ ] G3 · Hands-on check | G2 · S | The [seven steps](research/OPEN_QUESTIONS.md#r9-c-g) on the real phone, PC and tailnet. | By the owner. |

**Automated gate, 31 December 2026.** Android 435 tests, 0 failed, 3 opt-in live tests skipped. Lint without errors, debug APK built. The live session test and `LiveForgetTest` passed against `--dry-run` with and without a PIN. Screens rendered at 393 and 320 dp and at double text size and compared with the prototype.

<a id="m97"></a>

#### M9.7 — Three attempts and a visible Cancel

**Bundle H · Android connection lifecycle.** Keep zero-tap connection on startup. A saved PC being offline must not leave the phone trying forever. **H1–H3 are implemented and tested with fakes, loopback sockets and a dry-run PC. The [hands-on check](research/OPEN_QUESTIONS.md#r9-c-h) is open.** Details: [networking.md](docs/frontend/networking.md#three-attempts-m97) and [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#on-the-way-to-a-pc-m97).

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] H1 · Bound each connection cycle | G2 · M | Count the initial dial as 1/3. After an established link drops, count the first redial as 1/3. Stop after three failed attempts, including timeouts. Bound silent handshakes. Preserve PIN, route and takeover stops. Wi-Fi/VPN callbacks may shorten a wait but cannot refill the budget. | TransportTest with virtual time, duplicate callbacks, no hello, success on third, second outage, rotation, background/resume, VPN loss, 4001/4002 and remote 403. No fourth socket. |
| [x] H2 · Make retries interruptible | H1 · S | Display attempt n/3 and Cancel during dial, automatic authentication and backoff. On failure show PC unavailable with Retry and Switch PC. Cancel keeps pairing and stops this cycle immediately. Keep status reachable from the pad and after sleep or shutdown. | Compose and LoopbackMockTransport. Cancel at each stage, including the last wait and a late success. Closing the sheet is distinct from Cancel. Retry starts exactly one new cycle. |
| [x] H3 · Keep moved-PC recovery | H1–2 · S | Replace the fourth-attempt trigger and its state check. After three failures search once for a saved LAN hostname. Offer a unique changed address for manual confirmation without reusing the PIN. Never auto-dial, search a remote route or reopen a canceled prompt. | Update FrontendAuditTest, ConnectionSheetTest and RemoteViewModelTest. Unique, duplicate and absent names, new port, Cancel, Forget, switch and stale scan. Run R9-C on a powered-off PC. |
| [ ] H4 · Hands-on check | H3 · S | The [eight steps](research/OPEN_QUESTIONS.md#r9-c-h) on the real phone, PC, router and tailnet. | By the owner. |

**Automated gate, 31 December 2026.** Android 457 tests, 0 failed. Lint without errors. The live session, `LiveForgetTest` and the remote route passed against `--dry-run`, the first two with and without a PIN, the remote one in a network namespace. Screens rendered at 393 and 320 dp, landscape and double text, and compared with the M9 prototype. No APK was built for this bundle, and nothing was tried on a real phone, PC or tailnet.

<a id="m98"></a>

#### M9.8 — Two phones taking turns on one PC

**Bundle I · Optional shared control on the home network.** [Turn rules](research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md#turns). Two phones may stay connected. Exactly one controls the PC at a time. No manual reconnect or takeover is needed between turns. **I1–I4 are implemented and tested with fakes, loopback clients and a dry-run PC. Off until the owner turns on “Two phones” on the PC. The [hands-on check](research/OPEN_QUESTIONS.md#r9-c-i) with two real phones is open.** Details: [two-phones.md](docs/backend/two-phones.md), [networking.md](docs/frontend/networking.md#two-phones-m98) and [keyboard-and-ui.md](docs/frontend/keyboard-and-ui.md#two-phones-m98).

| Task and scope | Needs · size | Acceptance | Tests |
|---|---|---|---|
| [x] I1 · Define compatibility and admission before coding | H3, §5.5 and §6 review · M | Document optional, PC-enabled sharing for two compatible PIN-authenticated LAN sessions. Specify capability negotiation, free/controlling/busy updates, stale input rejection and mixed clients in §6 first. Preserve ordinary single-session takeover and 4002 outside sharing. | Old/new client and PC matrix, no PIN, remote route, third phone, settings or PIN change and failed authentication. No participant can evict a protected pair by reconnecting. |
| [x] I2 · Grant one turn on first input | I1 · L | Separate authenticated connections from the input owner. First eligible action wins and executes once. Ignore competing actions without queueing. Release automatically after 1.5 s of inactivity as a trial value. Passive traffic never claims or prolongs control. | Two real loopback sockets, fake time and input. Simultaneous motion, idle boundary, spam, delayed frames, A → B → A, continuous 120 Hz input and no blocking on the movement path. |
| [x] I3 · Protect held input and session work | I2 · M | Keep ownership through held buttons and Drag Lock. Release safely on loss. Isolate settings, focus, cursor lock, replies and pending actions by session and turn. Preserve display trial ownership and the PC timer. | Fake loss, held drag beyond timeout, observer leaving, buffered key repeats, pending close, launch, clipboard, Keep / Revert, timer and server stop. No stale action, leaked reply or stuck button. |
| [x] I4 · Show who can control the PC | I2–3 · M | Show a quiet busy message on the other phone and disable PC actions while preserving local navigation and Disconnect. Clear automatically on release. Require fresh input after a blocked gesture. Waiting is connected and consumes no retry attempts. | Compose, transport and [two-phone R9-C checks](research/OPEN_QUESTIONS.md#r9-c). Test reversed roles, lock, rotation, foreground return, simultaneous starts, loss during drag and legacy takeover. Record actual handoff delay and tune if needed. |
| [ ] I5 · Hands-on check | I4 · S | The [ten steps](research/OPEN_QUESTIONS.md#r9-c-i) with two real phones and the PC. Decide whether 1.5 s stays. | By the owner. |

**Automated gate, 31 December 2026.** Backend 1512 tests passed, 19 skipped (91 of them new, for turns). Android 487 tests, 0 failed, 5 opt-in live tests skipped. Lint without errors. `LiveTwoPhonesTest`, the live session and `LiveForgetTest` passed against `--dry-run`. The other phone may act 1.50 s after the last action, and 4 ms after the phone in control disconnects. Screens rendered at 393 and 320 dp, landscape and double text. The prototype has no screen for a waiting phone, so its components were reused. Nothing was tried on a real phone, PC or Wi-Fi.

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
