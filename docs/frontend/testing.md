# Frontend Testing Strategy (`docs/frontend/testing.md`)

> **Location:** `android/app/src/test/java/com/pcremote/client/`
> **Offline Seam:** Use `LoopbackMockTransport` so UI and ViewModel tests run with no Windows host needed.

---

## 1. Planned Test Files

| Test File | Milestone | Required Coverage |
| :--- | :--- | :--- |
| `ProtocolTest.kt` | `M3.1` | Exact JSON serialization/deserialization round-trips matching every `CONTEXT.md` §6 example |
| `GestureProcessorTest.kt` | `M3.3` | `px -> mm` conversion across 320 dpi and 520 dpi; 1-finger tap vs move slop; 2-finger tap vs scroll disambiguation; long-press drag & guaranteed `up` on cancel; `historical` sample coalescing |
| `JumpTabsTest.kt`, `JumpListTest.kt` | `M7.9` | `list_tabs` / `jump_tab` / `media_tabs` JSON; asking when the list opens or the players change; 4 s limit; pin and follow-up query after a jump; error texts; an older PC. The list itself in every state, both taps, and pictures of it (`build/reports/tests/screenshots/jump-*.png`) |
| `MediaControlTest.kt`, `MediaSheetTest.kt`, `MediaPolishTest.kt` | `M7.11` | drag to seek from where the video is now; mute states shown at once and checked on the PC; zoom on / off; the video card; the app volume hidden or shown; targets |
| `MediaScreenshotTest.kt` (host: `MediaScreen.kt`) | `M7.11` | main screen and Media panel in every state at 412, 360 and 320 dp and in landscape (`build/reports/tests/screenshots/main*.png`, `media*.png`) |
| `PowerMenuTest.kt` | `M7.12` | asking first; shutting down → off only when the connection ends; an app that stops it; refusals; lock and unlock; sleep and restart; Reconnect; the menu and the other panels; JSON |
| `PowerScreenTest.kt` | `M7.12` | the menu, question and notices as a user meets them, no input while locked, an older PC; renders at 412 and 320 dp, in landscape and with double text size (`power-*.png`) |
| `SleepTimerTest.kt` | `M8.5` | JSON; 1 s to 24 h without overflow; nothing shown before the PC says so; a lost answer only asks; stale, too late, not allowed; other phones; last seen and reconnect; last minute; the notices at the end; Power refused meanwhile |
| `TimerScreenTest.kt` | `M8.5` | form, question, edit, cancel, countdown, locked, offline, an older PC, rotation; renders at 412, 360 and 320 dp, landscape, 1.5× and 2× text (`timer-*.png`) |
| `AppFavoritesTest.kt` | `M8.6` | JSON; nothing opens before this connection's list; a double tap asks once; a lost answer or connection only asks for the list; every refusal; favorites per PC, at most four, hidden over Tailscale, removed on the PC; an older PC |
| `AppsScreenTest.kt` | `M8.6` | tiles, list, question before a start, adding, moving and removing favorites, not allowed, empty, locked, an older PC, rotation; renders at 412, 360 and 320 dp, landscape, 1.5× and 2× text (`apps-*.png`) |
| `DisplaySetupTest.kt` | `M8.7` | when the PC is asked and when not; one request at a time; stale, refused and lost answers; the new default; a new connection, an older PC, an unverified layout; Back and the Desktop shortcut; limits on what a PC may send |
| `ProfilesScreenTest.kt` | `M8.7` | 1, 2, 3 and 6 displays, preview, trial, another primary, saving, editing and deleting, a lost and a renamed display, Enable, a PC that can't tell, an older PC; renders at 412, 360 and 320 dp, landscape, 1.5× and 2× text (`profiles-*.png`) |
| `RemoteViewModelTest.kt` | `M3.2`, `M3.6` | Discovery deduplication; saved-server auto-connect on launch; wrong-PIN (`4001`) prompt; session replaced (`4002`) stop-retry; manual IP fallback; sensitivity `config` dispatch |
| `TransportTest.kt`, `RemoteViewModelTest.kt`, `ConnectionSheetTest.kt` (`remote_*`), `VpnAccessTest.kt`, `RemoteAccessScreenshotTest.kt` | `M8.3` | fake VPN and DNS: unclear or changed names, VPN lost and back, `403`, `4001`, `4002`, PIN off, late DNS answers, no PIN on another endpoint, no proxy, no redirect; pairing, forgetting, older settings; pictures (`remote-*.png`) |
| `ForgetPcTest.kt`, `ConnectionSheetTest.kt` and `TransportTest.kt` (`forget_*`), `MockupMatchTest.kt` (`connectToPcForgets…`) | `M9.6` | both stores with one or two addresses, equal names, an older install and a failed write; forgetting while offline, dialing, connected and dragging; a login still being saved; another PC in use; a new start; the question, Cancel, Back and rotation; pictures at 393 and 320 dp and 2× text (`*-connect-*.png`, `*-remote-*.png`) |
| `TransportTest.kt`, `ConnectionCycleTest.kt`, `ConnectionNoticeTest.kt`, `FrontendAuditTest.kt` (`fe12_*`) | `M9.7` | virtual time: three sockets and never a fourth, after an outage and a second one, duplicate callbacks, a silent PC, Cancel at every stage with a late success, leaving the app, VPN that comes and goes; real loopback sockets counted; one cycle for several taps; the search for a moved PC and what ends it; a sleeping PC; the pad and the sheet, renders at 393 and 320 dp, landscape and double text (`pad-*.png`) |
| `LiveForgetTest.kt` | `M9.6` | opt-in, against `--dry-run`: forget while connected, no redial, choose it again and enter the PIN again |
| `WindowListTest.kt`, `ProtocolTest.kt` (`windowList_*`) | `M9.1` | virtual time: asked when the page opens and never on a timer; lost, late, foreign and reordered answers; busy twice, then no more; switches, lock, background, another session, an older PC; icons two at a time with failed sends and lost answers. W1 and W6 of [R9](../../research/OPEN_QUESTIONS.md#r9-issues) as known issues: these tests fail when they are repaired |
| `WindowListScreenTest.kt` | `M9.1` | the prototype's windows in the real activity: both views, titles, partial list, unknown display, no permission, 64 rows, rotation, another phone in control; renders `windows-*.png` at 412 and 320 dp, landscape and double text |
| `WindowActionTest.kt` | `M9.2` | virtual time: one command for one window, expired, gone, refused and lost answers, never sent twice; switch off, lock, background, reconnect; running app closed before the tap; exact destination; an older PC |
| `WindowActionScreenTest.kt` | `M9.2` | details, picker and Apps rows in the real activity, back to where one came from; renders `window-*.png` at 412 and 320 dp, landscape and double text |
| `ProtocolTest.kt` and `TransportTest.kt` (`turns_*`), `TwoPhonesTest.kt` | `M9.8` | what is an action; the answer before anything else; interruptions that were never seen; two minutes of waiting without an attempt; `4003`; an older PC. In the whole app: what rests and what works, a finger that stays down, Drag Lock, held keys, sliders, drafts, everything unanswered given up once, clipboard, rotation, coming back, lock, the old takeover; renders at 393 and 320 dp, landscape and double text (`two-*.png`) |
| `LiveTwoPhonesTest.kt` | `M9.8` | opt-in, against `--dry-run`: two transports and two whole apps, A → B → A, both at once, a drag beyond the limit, a third phone, leaving during a drag. Prints the handoff time |
| Compose UI Tests | `M3.4`, `M3.5` | Quick controls tap & hold auto-repeat via `LoopbackMockTransport`; Compose-mode batch send + Enter-after-send switch state; Backspace/arrow hold auto-repeat (stops on release or real drag, survives small drift); Live Keystroke sentinel diffing; shortcut pill `key`+`modifiers` payloads |

---

## 2. Running Tests

From `android/` run the unit tests and debug build.

```powershell
./gradlew testDebugUnitTest assembleDebug
```

`LiveBackendIntegrationTest` has a remote case for a real `--dry-run` server. It needs `100.64.0.0/10` addresses on the machine, so run server and test inside a throwaway network namespace (`unshare -n`, addresses on `lo`) with `-Dpcremote.remoteHost`, `-Dpcremote.remotePhone`, `-Dpcremote.remoteStranger` and `-Dpcremote.testPin`. Never add such addresses to a real network.

`LiveTwoPhonesTest` runs with `-Dpcremote.liveTwoPhones=true` and `-Dpcremote.testPin`. The server's config needs that PIN, `"two_phones_enabled": true` and `"auth_enabled": true`. No other phone may be connected to it.

With `-Dpcremote.testPin` the main case also needs `"clipboard_enabled": true`, `"timer_enabled": true`, `"launcher_enabled": true` and one allowed program in `apps` in the server's config. With `"window_list_enabled": true` it also checks the list of windows against the window in front, the filter and each icon, and with `"window_actions_enabled": true` also moves and switches to a window. The dry run accepts any well-formed path if the entry's `identity` is `"dry run"`.

After both backend (`pytest backend/tests`) and Android tests pass, execute the real-hardware couch/TV checklist in section E of [IMPLEMENTATION_PLAN.md](../../IMPLEMENTATION_PLAN.md) after both isolated dry-run checks.

## M7.7 layout and input checks

Run `./gradlew.bat testDebugUnitTest assembleDebug` from `android/`. The Robolectric fixtures use SDK 35. `ShellTest` measures the header, pad, quick row and dock in several safe pane sizes with a loopback session. `ShortcutSettingsTest` checks the draft limit, ordering and saving an empty list. `DisplaySheetTest` and `MediaScreenshotTest` render the five M7.8 Android views with synthetic data under `app/build/reports/tests/screenshots/`. The map keeps each tile's true proportions. The card provides Jump, Rename and Lock with full touch targets.

`DisplayTrialDialogTest` checks the Keep / Revert question (Back, large text, landscape, above the other panels) and renders it. `DisplayTrialActivityTest` rotates the real activity during the countdown. `DisplaySwitchAuditTest` covers late and stale answers and older PCs. `LiveBackendIntegrationTest` tries, undoes and keeps a display setup and a display profile against `--dry-run`.

The [device matrix](../ux-android.md#bundle-a-evidence-and-exit) includes checks that still need a physical phone and Windows PC. Record navigation mode, cutout, TalkBack, IME, focus restoration, held input during sleep and network loss, and pointer latency while polling. An emulator screenshot cannot establish those results.
