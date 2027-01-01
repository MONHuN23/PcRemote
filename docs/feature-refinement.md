# Established feature refinement

Baseline `origin/main` at `3756f53`, branch `codex/feature-refinement`. The [roadmap checkpoint](../IMPLEMENTATION_PLAN.md#established-feature-refinement) tracks the work. The [previous performance audit](performance.md) supplies regression requirements. No changes to the UI, dependencies, permissions, retry policy or v1 wire fields.

## What assists aiming

[GestureProcessor](../android/app/src/main/java/com/pcremote/client/ui/touchpad/GestureProcessor.kt) converts each axis using the phone's physical DPI, processes history before the current position and coalesces movement after tap/drag thresholds. The server feeds millimetres and hardware milliseconds into [PointerBallistics](../backend/src/pcremote/ballistics.py). It smooths speed with an exponential moving average (weight 0.5). At defaults, 0–12 mm/s gives 1.2 logical px/mm, a power ramp (1.15) reaches 14 at 140 mm/s, and faster strokes keep that ceiling. An interval of at least 80 ms or a turn beyond 90° resets speed and fractional pixels.

Session sensitivity and the cursor monitor's DPI multiply gain after zone selection. Fractions carry forward. The default [Windows input path](../backend/src/pcremote/win32_input.py) reads the current cursor and injects an absolute virtual-desktop pixel centre. Display lock clamps phone moves only. A successful Jump resets the curve.

This precision zone works equally on a close button, adjacent icons and empty space. There is no target detector, ranking, attraction, or snapping. The M2.8 UI Automation proposal was skipped. `precision_assist_enabled` is a reserved configuration key. Detection accuracy and false detections therefore have no denominator. Keyboard focus and explicit browser actions use UI Automation separately.

### Timing defect and acceptance test

The same samples must yield the same moves whether stationary samples arrive as history or separate frames. Previously a zero-displacement frame advanced the sample timestamp but discarded its duration. The Android fix keeps that duration until the next movement on the same contact. There are no extra sends, timers, OS lookups or changes to the gain function.

At 254 dpi, cross slop by 40 px in 10 ms. For 40 pairs, hold position for 10 ms and advance 2 px over the next 10 ms. Lift on the final sample. The JVM test found 400 ms in the separate-frame stream before the fix and 800 ms after, matching the batched stream. Both send 40 correction moves. Reported speed fell from 20 to the intended 10 mm/s. A separate 80 ms pause previously arrived as 10 ms. It now reaches the idle reset in ordinary and locked drag motion. The next contact still starts at its own 8 ms.

Run `.\gradlew.bat testDebugUnitTest --tests "*GestureProcessorTest.stationary*"` from `android/`. The [Python replay](../backend/benchmarks/precision.py) uses the 10 and 20 ms correction intervals from this JVM trace and the unchanged curve at sensitivity 1. It counts only travel after the initial flick.

| Synthetic correction | Before | After | Batched reference |
|---|---:|---:|---:|
| Pixels at 100%, 175%, 200%, 300% | 19, 34, 39, 59 | 15, 26, 30, 46 | 15, 26, 30, 46 |
| Different final cell from reference, 8 logical px cells | 17/32 | 0/32 | 0/32 |
| Different final cell from reference, 16 logical px cells | 17/64 | 0/64 | 0/64 |
| First 0.1 mm after pause at 300%, whole pixels | 4 | 0 | 0 |

Across each cell width the replay varies the start by every whole logical pixel at all four scales. This is a 100% reduction in batching disagreement on those fixtures. The fractional part of the resumed movement remains available. No human hit rate, acquisition time, end-to-end latency or battery benefit is inferred.

### Rejected changes

On a continuous flick followed by a slow correction, prior speed can briefly raise gain. The replay uses 64 ms of 160/320/640 mm/s then 160 ms of 5/10/12 mm/s, both directions, 8/16 ms samples, four DPI scales and sensitivity 0.25/1/2/4. It tests 576 endpoints per interval in logical pixels relative to the end of the flick. A hit includes the lower bound and excludes the upper bound.

| Interval | Shipped short / hit / over | Low-speed caps | Half-ceiling blend |
|---|---:|---:|---:|
| [0, 4) | 0 / 222 / 354 | 0 / 364 / 212 | 0 / 254 / 322 |
| [1, 9) | 40 / 344 / 192 | 128 / 400 / 48 | 52 / 372 / 152 |
| [2, 18) | 136 / 368 / 72 | 216 / 360 / 0 | 160 / 374 / 42 |
| [6, 14) | 300 / 158 / 118 | 480 / 96 / 0 | 342 / 156 / 78 |

The three caps gave the same counts here. Near hits improved 16.3% at [1, 9), while farther hits fell 39.2% at [6, 14). The hard cutoff also produced a 0 → 6 px step between 12 and 13 mm/s immediately after a 320 mm/s flick at 200% and 16 ms. The blend altered faster corrections and still lost farther hits. Keep normal motion, including reversals, fast sweeps and brief dips in speed. No target-dependent mechanism was added.

To reproduce, use the same probe on both trees with `backend/src` on `PYTHONPATH` and run `python backend/benchmarks/precision.py`. In a disposable copy vary only the argument to `self.gain` in `process`. With `e = self._v_ema`, `v = v_raw`, `l = self.v_low`, and `h = self.v_high`, the shipped value is `e`. The alternatives in order were `v if v <= l else e`, `min(e, 2*v-l)`, `min(e, v*v/l)`, and `min(e, (h+v)/2)`. Leave EMA updates intact. Rounded median ns/frame on CPython 3.12.16 were 626 shipped, then 640, 679, 676 and 695 respectively. One warm-up and nine timed batches used 100,000 calls each. Shipped repeats varied from 620 to 758 under different machine loads. No speedup claim.

## Reliability checks

| Observed problem | Before → after using the same fixtures |
|---|---|
| A waiting phone sent an idle move between two 0.6 px steps | 0 → 1 px from the controlling phone. Zero movement still takes no turn. |
| Windows refused a warp, or the named display went missing | 0/3 → 3/3 correct result and valid prior lock retained. A refused fullscreen hover also skips the extra nudge. A true unplug still clears its lock. |
| An explicit player disappeared | 4/4 → 0/4 commands sent to a different player for pause, toggle, seek and next. Automatic selection and query refresh still work. |
| Jump used a previous poll after timeout | 1 → 0 stray warps to the left monitor. The server reports `jump_failed`. With cursor following, only an eligible local player overrides the requested fallback. |
| Overlapping Jumps shared the last browser window | Wrong single activation → both intended windows in order. The resolved handle stays local to each request. |
| Blocked browser lookup or activation outlived its owner or waiter | 3 → 0 late activation/page-focus calls. The worker checks validity between steps. A native call already dispatched may finish. |
| Foreground and recovery moves omitted the scale ratio used by listed windows | 0/2 → 2/2 normal and maximized fixtures preserve logical size. At 125% → 200%, 800 × 600 physical becomes 1280 × 960 and returns to 800 × 600. On the outbound move, each logical dimension previously shrank 37.5%. |
| Lock or permission change during approved-app window discovery | 3 → 0 unintended focus calls in four cases. An accepted start stays reported as started. No second launch. |

Use the tests named in the roadmap on both checkouts. Copy the new tests and probe to the baseline without replacing implementation files. Compare the failing regression cases and the passing controls. Use fake Windows providers, memory clipboards and loopback only. No live cursor injection.

## Validation

Follow [§E](../IMPLEMENTATION_PLAN.md#e-release-checks) and the [loopback procedure](performance.md#final-validation). The full Android run used a no-PIN dry run on 19878/19879. Separate PIN checks used disposable settings on 19876/19877. Counts for repeated integrations are separate.

| Local check | Result |
|---|---|
| Windows 11, Python 3.12.16, `python -m pytest -q -ra backend/tests` on an isolated desktop | 1,762 passed, 18 skipped, 0 failures in 89.23 s. HKCU passed. The 400 × 500 Tk test skipped on a transient Tcl script read error and passed in isolation. |
| 17 remaining Windows skips | Two non-Windows guards, one foreground UI Automation case, six opt-in browser checks, eight CI-only browser/input checks. |
| Android, JDK 17, Gradle 9.4.1, `testDebugUnitTest lintDebug assembleDebug` | 582 passed, 3 skipped, 0 failures. Lint had 0 errors, 23 warnings and 1 hint. Both pad recomposition checks passed. Debug APK built and archive verified. |
| Dedicated PIN integrations | 2/2 passed including memory clipboard and window management. Both skipped two-phone tests passed separately. The remote VPN test remains pending. |
| v1.3.0 (`47d59cd`) no-PIN compatibility | 2/2 passed with the prior server and 2/2 with the prior client. |
| Windows one-file build | Verified executable metadata and bundled WinRT media support. Isolated packaged `--dry-run --no-gui` passed health, PIN, media query and three-display listing. |

Both local builds use the non-tag default version `0.2.0`. Reviewed the Android and backend workflows. Linux/Xvfb, JDK 21, live browser input and hosted CI were outside this local run. No release was published.

## Decisions and remaining checks

* Keep per-app mixer reads separate from system volume keys. The slider reuses an owner-scoped app target during a burst. Preserve one mixer pass and shared display reads. Duplicate same-app sessions still use enumeration suffixes. Stable identification across reordering needs evidence from real players.
* Keep individual-window references, the foreground shortcut and approved-app launch distinct. They have different identity and permission guarantees. Profile resolution, trial ownership, Keep and rollback already verify topology. Power loss during a trial and hung native calls require separate fault testing.
* Reviewed gesture mappings, Smart/Live typing, shortcuts, favorites, both one-shot clipboard directions, VPN route restrictions, power interlocks and timer revisions. Retain them. Clipboard requires explicit transfer, PC opt-in and PIN. Wake-on-LAN is outside the shipped app. Recent updater and browser-control features remain separate.
* Resume with [§E](../IMPLEMENTATION_PLAN.md#e-release-checks) on a 60/120 Hz phone and a 1080p/4K desk. Compare the baseline and refined versions at identical sensitivity on close buttons, adjacent icons, empty-space sweeps, reversals, pauses, drag and mixed-DPI boundaries. Include lifting and touching down again after a flick. The v1 move stream has no separate contact boundary, so speed can carry over. Record hit/miss, overshoots, time and unintended changes per condition. Test concurrent browser players, refused focus, HDMI hot-plug and profile recovery, real IME and clipboard, Wi-Fi loss, sleep and an approved tailnet. No physical acceptance claimed.
