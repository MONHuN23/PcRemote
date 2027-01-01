# Performance and reliability audit · 1 January 2027

Baseline `origin/main` at `47d59cd` (v1.3.0). Changes on `codex/performance-reliability`. The [roadmap checkpoint](../IMPLEMENTATION_PLAN.md#performance-and-reliability-audit--1-january-2027) tracks progress. Protocol v1, authentication, permissions, retry limits, UI layout and movement math are unchanged.

## What changed and what was measured

| Workload | Before | After | Change |
|---|---:|---:|---|
| Touchpad, 30 moves at each of two sizes | 30 Compose changes per run | 0 per run | 100% fewer, all 30 moves sent |
| Open the foreground window page on an immediate dispatcher | 2,000 ms to first request | 0 ms | 2 s of virtual scheduling delay removed |
| Background before the first settings read, 30 virtual seconds | 1 connect, 8 sends | 0 connects, 0 sends | 100% fewer in this race |
| Cancel a stalled HTTP upgrade on loopback | Still open at 2,010.0175 ms | Closed in 0.1378 ms | Baseline timed out, no percentage |
| Media snapshot with the real Windows mixer | 5.924 ms | 3.708 ms | 37.4% less time |
| App session enumerations for 210 snapshots | 420 | 210 | 50% fewer |
| Eight concurrent media label requests, 25 ms fake driver | 76.856 ms | 25.839 ms | 66.4% less time per burst |
| Metadata reads per cold burst | 8 | 1 | 87.5% fewer |

These are component measurements. The Android counters exclude hardware rendering, network transit and Windows input injection. The mixer sample excludes WinRT metadata lookup and the display burst deliberately forces contention. No end-to-end speedup, battery savings, memory reduction or startup improvement was measured.

### Windows procedure and samples

Windows 11 build 26300, Ryzen 5 7600X, 32 GB RAM, CPython 3.12.16 and websockets 17.4. Use the same Windows account, active audio endpoint, mix of programs and Python environment on both versions. From each checkout, with project dependencies installed, run the same [probe](../backend/benchmarks/performance.py). Copy the probe to the baseline tree first. Omit `--mixer` for the simulated display case alone.

```powershell
$env:PYTHONPATH = "$PWD/backend/src"
python backend/benchmarks/performance.py --mixer
```

Each probe discards one warm-up batch and reports the median of seven timed batches (`perf_counter`). Percentages use the reduction relative to the old median or count. The probe performs no input, volume, display or settings writes.

* **Mixer** — Each batch averages 30 calls to `MediaController._snapshot` on one synthetic playing session with a nonmatching executable name. It reads the real default endpoint and system mute. A counter wraps `IAudioSessionManager2.GetSessionEnumerator`. The new `app_levels` reads volume and mute in one traversal. Fake streams cover matching, mixed mute states and failed level reads. Results depend on the active streams.
* **Display** — Each batch creates a cold server with three display workers and runs eight concurrent `_with_display_names` calls for the same monitor. The fake list call sleeps 25 ms and rejects brightness reads. The probe checks every returned ID. The seven bursts used 56 reads before and 7 after. Ordinary cache hits and physical brightness calls were outside this test.

| Milliseconds in run order | Before | After |
|---|---|---|
| Mean per mixer snapshot | 6.156, 5.924, 5.930, 5.886, 5.858, 5.932, 5.824 | 3.630, 3.708, 3.771, 3.726, 3.634, 3.734, 3.556 |
| Total per label burst | 76.873, 76.443, 76.770, 76.856, 76.627, 77.050, 76.982 | 25.781, 26.101, 25.888, 25.721, 25.842, 25.839, 25.695 |

### Android procedure

Use the same JDK 17.0.21, Gradle wrapper 9.4.1 and Robolectric SDK 35. In a separate checkout of `47d59cd`, copy **only** the four test files named below from [the test directory](../android/app/src/test/java/com/pcremote/client/). Keep the original application sources. Run from `android` on both trees. The baseline intentionally fails the new assertions. Read the suite's `system-out` and failures in `app/build/test-results/testDebugUnitTest/TEST-*.xml` before the next run. Local runs used the cached Robolectric SDK offline.

```powershell
.\gradlew.bat testDebugUnitTest --continue --console=plain --tests "*TouchpadLockTest.motion*" --tests "*DeskLinkTest" --tests "*RemoteViewModelTest.backgroundBeforeSettings*" --tests "*TransportTest.cancelClosesSilentUpgradeImmediately"
```

* `TouchpadLockTest.kt` renders a connected pad at 393 × 852 and 320 × 640 dp, xhdpi. After crossing slop with a 100 px move, it settles and sends 30 separate 4 px moves, 16 ms apart, waiting for idle after each. It sums the change in `Recomposer.changeCount`, checks move count and verifies a single contact and lift. The canvas still redraws finger positions. Composition observes the change in contact.
* `DeskLinkTest.kt` uses an immediate test dispatcher to expose the job assignment race. Requests in the first 2.1 s changed from `[2000]` to `[0, 2000]` ms. Hiding the page stops the loop. Reconnecting on a visible page asks immediately if supported. This measures scheduling of the foreground inquiry, separate from the individual window list.
* `RemoteViewModelTest.kt` backgrounds the app before allowing initial settings to run. The saved host waits for resume, discovery starts once when needed and clearing the ViewModel disconnects the transport.
* `TransportTest.kt` accepts a real OkHttp connection on localhost, reads its HTTP headers and withholds the upgrade. It times disconnect to EOF, reset or the 2 s read timeout. The final suite observed 0.1214 ms after the fix. This is a local observation, with no submillisecond guarantee. A separate fake verifies cancellation on replacement and graceful close for a connected phone.

## Reliability and regression evidence

* **High priority, stale playback** — With a lookup blocked and a replacement phone connected, a +15 s seek merged with the new phone's −5 s and sent +10 s. The old 35% volume write also reached the fake. Only −5 s now reaches the player. A different blocked lookup used to pause after its timeout. It now sends zero pauses. See `test_takeover_during_media_lookup_drops_old_seek_and_queued_volume` and `test_timed_out_lookup_cannot_send_a_late_pause`. Ownership also scopes the cached volume target.
* **High priority, blocked display driver** — One cancelled waiter leaves other readers intact. A newer listing wins over the outstanding read. Five requests across a simulated timeout occupy just one worker and an explicit display list succeeds. Tests in `test_display.py` also verify recovery after the blocked call finishes.
* **Connection lifecycle** — The transport invalidates old callbacks before cancelling an incomplete handshake. A connected socket can drain input releases. Foreground-only startup and explicit cleanup cover the race with a slow settings store. The existing reconnect budget, PIN handling, Origin rejection and session replacement rules still apply.

### Final validation

Used [§E](../IMPLEMENTATION_PLAN.md#e-release-checks) with disposable configuration, mock input and clipboard, separate ports and live browser input disabled. Counts below keep repeated integrations separate.

| Check | Result |
|---|---|
| Windows `python -m pytest -q -ra backend/tests`, isolated desktop | 1,703 passed, 18 skipped, 0 failures in 84.91 s. One skipped 480 × 780 Tk test passed on its own after a transient Tk script read error. Effective coverage 1,704 passed, 17 skipped. HKCU passed. |
| Windows remaining skips | 2 non-Windows guards, 1 foreground UI Automation case, 6 opt-in browser checks, 8 CI browser/input checks |
| Android `testDebugUnitTest lintDebug assembleDebug` with no-PIN dry run | 550 passed, 3 skipped, 0 failures. Lint 0 errors, 21 warnings, 1 hint. Debug APK built. |
| Dedicated PIN loopbacks | 2 passed with PIN, memory clipboard and window management. Both skipped two-phone tests passed separately, leaving only the remote VPN route untested on Android. |
| Turn timing on loopback | After the last action 1,500, 1,505, 1,507, 1,516, 1,523 and 1,525 ms. After disconnect 2 ms. No before comparison. |
| v1.3.0 compatibility | 2 no-PIN checks passed in each direction, current client with prior server and prior client with current server |
| Windows PyInstaller one-file executable | Built with GUI, tray and WinRT modules. Packaged `--dry-run --no-gui` on an isolated desktop passed `/health`, PIN over `/ws`, media query and three-display listing. |

The no-PIN pair uses `LiveBackendIntegrationTest.liveDiscovery*` and `LiveForgetTest`. Run with `-Dpcremote.liveIntegration=true` and matching ports. For the PIN check use the §E test PIN, enable timer, launcher, window list and actions in the disposable config, approve a test editor and add `-Dpcremote.liveWindowManagement=true`. For `LiveTwoPhonesTest` enable `two_phones_enabled` and use `-Dpcremote.liveTwoPhones=true` with the PIN and matching ports. Keep all servers on loopback with `--dry-run`.

**M9 comparison** — Fetched the reference at `f784060`. Exercised Controls, Apps, Windows, Back, timer, direct, Home-only and unverified TCL, focus refusal, connection failure, connected and Drag Lock states in the prototype at normal and small sizes. Checked rendered Compose pads and Windows panels at normal and narrow sizes, including Active and By display. The app keeps its capability-dependent actions and compact dock. TV trials remain prototype-only. Physical Back and touch behavior still need a phone.

## Review decisions and next checks

| Area reviewed | Decision and next evidence needed |
|---|---|
| Gesture history, cursor feedback, keyboard, input dispatch, DPI and button release | Keep historical samples, per-frame cursor checks and fractional remainders. Caching physical cursor state across moves risks fighting the desk mouse or a display change. Compare touch-to-cursor latency and dropped frames on the same 60/120 Hz phone and PC. |
| UDP, WebSocket, PIN, retries, remote route, two phones, clipboard and persistence | Keep current boundaries and retry policy. Check Wi-Fi loss, roaming, sleep/resume, VPN and silent drop with a held button. Profile queue depth under UI stalls before changing buffering or delivery semantics. |
| Compose panels, icons, app and window lists, desktop UI, startup, timers and shutdown | Retain lazy optional imports, bounded caches and worker warm-up. Measure cold launch, retained heap, threads, handles, idle CPU and battery over repeated reconnect and panel cycles. Profile icon decoding on a slow phone before introducing another asynchronous cache. |
| Media, browser automation, power, monitor labels, brightness and topology | Keep player settling and polling intervals until tested against real players. Already dispatched native operations can finish. Test browser focus during handover and slow DDC/CI hardware. Isolating hung native calls in other processes or changing monitor rollback needs separate design and fault injection. |

Start with the four [hardware workflows](../IMPLEMENTATION_PLAN.md#e-release-checks) on the same device, network and display scale for both builds. Record build, device, refresh rate, sample counts and median and tail latency. Use Android frame and power traces and Windows CPU, private bytes and handle counts. No sustained resource or physical latency result is inferred from the automated checks.
