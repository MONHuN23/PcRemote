# PcRemote — Media & Interaction Polish (`implementation_plan.md`)

> **Phase 1 Research & Architecture Deliverable.** Prepared from direct inspection of `AGENTS.md`, `CONTEXT.md`, `IMPLEMENTATION_PLAN.md`, `backend/`, and `android/` (baseline v0.2.0 / M7.8). No production files in `/home/antigravity/MONHuN23/PcRemote` were modified.

---

## 1. Executive Summary & Key Architectural Decisions

1. **Media Jump Target Selector (Split Button + Window/Tab Activation):**
   - Preserve existing automatic cursor-display routing (`pick_target(sessions, None)`). Change `JumpToMedia` from always opening a menu at `>= 2` sessions into a **split button**: primary **Jump** immediately jumps to the automatic target (prioritizing the cursor's display via `follow_cursor: true` on `jump`), and a compact upward chevron (`KeyboardArrowUp`) appears **only when `>= 2` eligible (playing/paused) sessions exist**.
   - Selecting a session from the chevron selector is a **one-shot jump** (`follow_cursor: false`) — it **never** mutates `MediaUiState.pinnedSession`, so subsequent media commands continue using automatic targeting (or whatever pin the user already had in `SessionChips`).
   - Extend the backend `jump` pipeline on Windows to: (a) warp the cursor to the target's display (preserving existing lock semantics), (b) restore minimized target windows (`IsIconic` -> `ShowWindow(SW_RESTORE)` — never on maximized/fullscreen windows), (c) bring the target window to foreground with an escalating Win32 sequence (`SetForegroundWindow` -> `AttachThreadInput` -> optional guarded `VK_MENU` fallback), and (d) activate an exact browser tab via lazy, DOM-pruned, pure-`ctypes` UI Automation (`SelectionItemPattern::Select`) **only on explicit `jump`**, never during 1.5 s polling.
   - Enrich `media_state.sessions[]` with optional `display_id`, `display_name` (honoring `config.display_names` nicknames), and `under_cursor` (omitted when absent/false) so the selector can show display names, distinguish multiple apps on the same display, and mark the current/cursor target without guessing. Do **not** advertise `can_activate_tab` on poll because UIA is intentionally not run during polling.

2. **Media Volume Control (Compact System / Active Media Selector):**
   - Keep main-screen system volume controls (`Vol −`, `Vol +`, `Mute`) in `QuickControlsDock.kt` completely untouched.
   - Replace the stacked dual-volume block in `MediaSheet.kt` with a compact **`System | Active Media`** segmented selector (reusing `KeyboardSheet`'s `Smart | Live` pill style) and persist the user's last selected mode in DataStore (`MediaVolumeTarget`, key `media_volume_target`, default `SYSTEM`).
   - Reuse existing `MediaMessage` (`VOLUME_DOWN` / `VOLUME_MUTE` / `VOLUME_UP`) for **System** (avoiding unnecessary `IAudioEndpointVolume` scope creep) and existing `SetAppVolumeMessage` + `PercentSlider` (`win32_audio.py` Core Audio `ISimpleAudioVolume`) for **Active Media**.
   - When `Active Media` is selected and per-app volume is unavailable (`!ready || target == null || target.appVolume !in 0..100`), **do not overwrite the saved preference**, render the slider **disabled** with a clear reason, and offer an explicit **`Switch to System volume`** fallback button — never silently turning the slider into system volume or retargeting an unrelated app.
   - When adjusting the named Active Media slider (`"{App} volume"`), pass `followCursor = false` so a cursor movement between the last 1.5 s poll and the drag can never silently alter a *different* application's volume.

3. **Smart Keyboard & Media Panel Coordination:**
   - Keep the exposed touchpad above `MediaSheet` fully interactive (already live because `LocalBlocked` covers only modals, not `WorkPanel`).
   - In `RemoteViewModel.onRemoteTextFocus`, relax the `isMediaSheetOpen` blocker **only** when `keyboardPopupMode == SMART`, `intent == FocusIntent.OPEN`, `connectionState is Connected`, no modal (`Connection`/`Settings`) or `DisplaySheet` is open, no drag lock/drop cooldown is active, and `KEYBOARD_REOPEN_COOLDOWN_MS` (1500 ms) has elapsed.
   - Atomically close `MediaSheet`, open `KeyboardSheet`, and store `private var restoreMediaSessionId: String?` (the `targetSession.id` only when `available && supported` and status is `playing`/`paused`).
   - Restore `MediaSheet` when the keyboard is dismissed (either by `FocusMessage(textInput = false)` when `keyboardAutoOpened && !protectDraft`, or by explicit Close/Back), **only if** `connectionState is Connected`, `media.supported && media.available`, no modal/`DisplaySheet` is open, and `restoreMediaSessionId` is still present in `media.sessions` as `playing`/`paused`. Always clear `restoreMediaSessionId` on close, explicit panel switch (`Displays`, manual `Keyboard`, manual `Media`), disconnect, session change, or endpoint switch. Manual close still arms the 1500 ms cooldown to prevent reopen loops.

---

## 2. Existing Codebase Inventory (Files, Symbols & Dependencies)

### 2.1 Windows Backend (`backend/`)
Runtime dependency remains strictly `websockets>=14.0` (`backend/pyproject.toml`). Optional `[media]` extra provides `winrt-runtime>=4,<5`, `winrt-Windows.Foundation`, `winrt-Windows.Foundation.Collections`, `winrt-Windows.Media`, `winrt-Windows.Media.Control`, `winrt-Windows.Storage.Streams` on `win32`. Zero new packages (`comtypes`/`pycaw`/`psutil`/`pywinauto` remain forbidden per `AGENTS.md` §8).

| File | Key Symbols & Current Behavior | Gaps / Findings |
| :--- | :--- | :--- |
| [protocol.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/protocol.py) | `MediaSession` (lines 250–271), `MediaSessionMessage` (lines 129–142), `MediaStateMessage` (lines 273–283), `DisplaysMessage` (lines 305–313), `_p_media_session` (lines 460–478), `_media_session_dict` (lines 619–627), `serialize_server_message` (lines 641–675). | `monitor_center` and `under_cursor` are NOT serialized to JSON. `_p_media_session` requires `session` for `action == "jump"`. No `display_id` / `display_name` on `MediaSession`, no `jump_detail` on `DisplaysMessage`. |
| [media.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/media.py) | `MediaProvider` (lines 50–61), `VideoWindow` (lines 63–71), `friendly_app_name` (79–92), `pick_target` (94–117), `order_sessions` (119–122), `DemoMediaProvider` (156–214), `MediaController` (218–423). | `MediaController._work` for `"jump"` (lines 398–405) ignores `msg.follow_cursor` and only returns `match` for cursor warp — does not foreground or switch tabs. `_snapshot` (356–378) reads `app_volume` only for `target`. `DemoMediaProvider` serves 1 session (`pcremote.demo`) located at `(4480, 1080)` (dry-run TV). |
| [win32_media.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_media.py) | `WinRtMediaProvider` (41–189), `sessions` (76–101), `_describe` (103–125), `control` (142–163), `app_volume` (182–186). | SMTC gives **no** HWND, PID, or tab ID. Subtle multi-profile bug on line 95: `app_id == current_app` always marks the first duplicate (`#1`) as `current` even if `#2` is `get_current_session()` (note `test_winrt_provider_lists_sessions` line 715 currently pins this behavior!). |
| [win32_video.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_video.py) | `BROWSER_EXES` (16–23), `_title_matches` (36–47), `MatchedVideoWindow` (49–88), `_WindowApi` (90–155), `find_video_window` (162–167), `_find_window` (170–194), `locate_media` (196–215). | `_find_window` skips minimized windows (`not user32.IsIconic(hwnd)`), only matches active browser tab title, and rejects `len(matches) >= 2` even for distinct standalone titles. `MatchedVideoWindow.activate()` calls bare `SetForegroundWindow(hwnd)` with no `SW_RESTORE`, `AttachThreadInput`, or fallback. |
| [win32_audio.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_audio.py) | `audio_executable` (19–32), `_matches` (64–71), `_level` (73–90), `app_volume` (92–120). | Working pure-`ctypes` Core Audio mixer (`IMMDeviceEnumerator` -> `IAudioSessionManager2` -> `IAudioSessionControl2` -> `ISimpleAudioVolume`). Reads `max(levels)` and writes all active matching sessions on the default multimedia output. Browser profiles/tabs sharing an exe share one volume level. `SetMute`/`GetMute` (slots 5/6) are unused. |
| [win32_focus.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_focus.py) | `make_guid`, `VARIANT`, `SAFEARRAY`, `com_method`, `com_release`, `CLSID_CUIAUTOMATION`, `IID_IUIAUTOMATION`, `Win32FocusProbe` (154–238). | Already implements raw-`ctypes` COM/UIA vtable calls (`GetFocusedElement` slot 8, `GetCurrentPropertyValue` slot 10) with `VariantClear` and `Release`. Helpers can be reused by a lazy tab activator module. |
| [focus.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/focus.py) & [focus_rules.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/focus_rules.py) | `FocusWatcher` (68–224), `DEFAULT_CHECK_DELAYS = (0.15, 0.45, 1.2)`, `is_text_input`, `popup_intent`, `effective_popup_mode`, `POPUP_SHORTCUTS`. | Pure, well-tested focus pipeline. Requires no backend change for Feature 3. `FocusWatcher` only triggers on `click`, `mouse_button up`, and `key` — never on phone panel toggles. |
| [win32_display.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_display.py) & [display_backend.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/display_backend.py) | `Win32DisplayProvider`, `MOCK_DISPLAYS` (`mock-left`, `mock-main`, `mock-tv`), `display_at`, `display_center`, `display_rect`, `find_display`. | Provides display IDs, EDID names, physical pixel rects, and `stable_key` for `config.display_names`. `list_displays(refresh_brightness=False)` avoids slow DXVA2 DDC/CI reads. |
| [server.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/server.py) | `PcRemoteServer` (99–629), `_media_request` (467–504), `_display_reply` (516–574), `_focus_display` (590–608), `_queue_level` / `_drain_levels` (438–464). | `_media_request` for `"jump"` only warps cursor via `_display_reply(conn, center)` and returns `DisplaysMessage`. No window activation or tab switching. `_queue_level` coalesces `SetAppVolumeMessage` by `session`. |
| [win32_input.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/win32_input.py) & [input_backend.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/input_backend.py) | `InputBackend`, `LoggingMockInputController`, `Win32InputController`, `warp_cursor`, `set_cursor_lock`, `release_all`, `send_key`. | `warp_cursor` uses `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK` pixel-center normalization. Safe lock handling (`_lock` software clamp). |
| [__main__.py](file:///home/antigravity/MONHuN23/PcRemote/backend/src/pcremote/__main__.py) | `build_media_controller` (47–60), `build_display_provider` (62–75), `run` (77–128). | Wires `WinRtMediaProvider`, `locate_media`, and `find_video_window` on `win32`; `DemoMediaProvider` on `--dry-run`. |

### 2.2 Android Client (`android/`)
Kotlin + Jetpack Compose (Material 3, BOM `2025.08.01`), `minSdk = 26`, `targetSdk = 35`, `compileSdk = 37`, `kotlinx-serialization-json:1.6.3`, `datastore-preferences:1.1.1`, `okhttp:4.12.0`, Robolectric `4.14.1` (`android/app/build.gradle.kts`).

| File | Key Symbols & Current Behavior | Gaps / Findings |
| :--- | :--- | :--- |
| [Messages.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/protocol/Messages.kt) | `ProtocolJson` (`ignoreUnknownKeys = true`), `MediaSessionMessage` (266–273), `SetAppVolumeMessage` (308–314), `MediaSessionInfo` (402–426), `MediaStateMessage` (434–444), `DisplaysMessage` (477–483). | `MediaSessionInfo` lacks `displayId`, `displayName`, `underCursor`. `DisplaysMessage` lacks `jumpDetail`. |
| [SettingsStore.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/data/SettingsStore.kt) | `AppSettings` (41–54), `SettingsStore` (59–71), `DataStoreSettingsStore` (77–184), `InMemorySettingsStore` (186–244). | No persisted media volume mode preference (`SYSTEM` / `ACTIVE_MEDIA`). |
| [RemoteViewModel.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt) | `MediaUiState` (47–69), `UiState` (90–127), `onRemoteTextFocus` (387–417), `noteKeyboardClosedByUser` (419–424), `toggleKeyboardSheet` / `setKeyboardSheetOpen` (555–583), `setMediaSheetOpen` (589–603), `jumpToMedia` (678–693), `onMediaState` (695–735), `setDisplaySheetOpen` (741–762), `setAppVolume` (803–814), `onDisplays` (837–851), `updateMediaPolling` (864–882). | `onRemoteTextFocus` line 402 blocks auto-open whenever `isMediaSheetOpen` is true. No `restoreMediaSessionId` tracking. `setAppVolume` line 807 sends `followCursor = _uiState.value.media.followCursor`, which can retarget another app if the cursor crossed monitors since the last poll. `jumpToMedia` requires a non-null `id` and has no auto-jump (`followCursor = true`) helper. |
| [MediaMenus.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/media/MediaMenus.kt) | `playerName` (56–59), `JumpToMedia` (62–87), `VideoMenuButton` (90–133), `VideoControlsPanel` (136–270). | `JumpToMedia` opens `ChoiceMenu` on tap when `sources.size >= 2` instead of executing an automatic jump; no split button / upward chevron; dropdown lacks display names and current-target badge. |
| [QuickPlaybackControls.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/media/QuickPlaybackControls.kt) | `PlaybackPauseIcon`, `EnterFullscreenIcon`, `ExitFullscreenIcon`, `PlaybackJumpIcon`, `QuickPlaybackControls` (41–100). | Calls `JumpToMedia(sessions, onJump = onJump)` as a single 48×48 slot; width calculation in `TouchpadScreen.kt` (lines 273–290) assumes `240dp` / `144dp + 2*seekWidth` and must account for the split chevron slot when `>= 2` eligible sessions exist. |
| [MediaSheet.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/media/MediaSheet.kt) | `MediaSheet` (60–230), `NowPlaying` (241–285), `SessionChips` (289–302), `Transport` (305–343). | Renders `{target.app} volume` slider (lines 177–200) and `PC volume` buttons (lines 201–226) simultaneously with no `System | Active Media` selector or disabled/fallback state. `JumpToMedia` in header (lines 132–133, 140) needs split-button width accounting. |
| [PercentSlider.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/PercentSlider.kt) | `PercentDrag` (20–38), `PercentSlider` (41–50), `Level` (54–81). | `Level` and `PercentSlider` have no `enabled: Boolean = true` parameter for rendering a disabled Active Media volume slider. |
| [TouchpadScreen.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/touchpad/TouchpadScreen.kt) & [QuickControlsDock.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/controls/QuickControlsDock.kt) | `TouchpadScreen` (47–358), `TopStatusBar` (361–458), `QuickControlsDock` (43–145). | `overlays` key (lines 69–75) safely resets `GestureProcessor` on panel changes. Touchpad above `MediaSheet` stays interactive. Main dock keeps `Vol −`, `Vol +`, `Mute`, `Keyboard` unchanged. |
| [MainActivity.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/MainActivity.kt) | `LocalNotice`, `LocalBlocked` (line 108), `CardBackHandler` (231–246), `MediaSheet` wiring (149–164), `KeyboardSheet` wiring (166–185). | `CardBackHandler` already delegates Back to `viewModel.setKeyboardSheetOpen(false)` when IME is hidden; passing `onAutoJumpMedia`, `mediaVolumeTarget`, `onMediaVolumeTargetChange` keeps wiring clean. |
| [Theme.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/theme/Theme.kt), [Panel.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/Panel.kt), [Controls.kt](file:///home/antigravity/MONHuN23/PcRemote/android/app/src/main/java/com/pcremote/client/ui/Controls.kt) | Color tokens, `Title`/`Section`/`Body`/`Action`/`Detail`/`Compact`/`Category`, `WorkPanel`, `panelHeight`, `ActionTile`, `ChoiceMenu`. | Authoritative design system tokens (see Section 8). |

### 2.3 Existing Tests Affected by Planned Behavior Changes
- `backend/tests/test_media.py`:
  - `test_winrt_provider_lists_sessions` (line 715) explicitly asserts `first.current` for duplicate `chrome.exe` profiles (`chrome.exe`, `chrome.exe#2`) — do **not** change `current` matching in this task unless updating that test intentionally. Recommend keeping `win32_media.py` line 95 unchanged in Bundle 1 (documenting as known limit) to avoid scope drift.
  - `test_video_window_uses_browser_and_title_instead_of_foreground_or_z_order` (lines 413–460) asserts strict `find_video_window` returns `None` when tab title changes or duplicates exist — keep `find_video_window` strictly unchanged for fullscreen safety!
  - `test_media_jump_rechecks_exact_paused_session_and_lock` (lines 808–833) asserts `moved["type"] == "displays" and moved["locked"] is None`, `missing["result"] == "jump_failed"`, and `warp` coordinates — preserve 100%!
- `android/app/src/test/java/com/pcremote/client/MediaControlTest.kt`:
  - `mediaAndKeyboardSheets_replaceEachOther_andFocusHintWaitsForMedia` (lines 389–405) asserts the **old** behavior (focus message ignored while Media is open). Update this test in Bundle 2 to assert the new Smart Keyboard coordination & restore contract.
  - `automaticControlsFollowCursorButJumpUsesTheChosenSession` (lines 242–264) calls `vm.setAppVolume(chrome.id, 30)` directly and asserts `followCursor = true`. Keep `vm.setAppVolume` default parameter `followCursor = _uiState.value.media.followCursor` while having `MediaSheet`'s labeled Active Media slider pass `followCursor = false`!
- `android/app/src/test/java/com/pcremote/client/MediaSheetTest.kt`:
  - `volumeNamesTheTargetApp` (lines 140–144) and `nowPlaying_showsTitleAndPosition_andButtonsSendCommands` (lines 147–175) assume both `slider_app_volume` and `btn_media_mute` are visible simultaneously. Update to pass `volumeTarget` explicitly (default `SYSTEM` in `MediaSheet`) and test both modes + disabled fallback.
  - `jumpOffersPlayingAndPausedDestinations` (lines 251–259) taps `"Jump to Media"` to open the chooser; update to tap the new split chevron (`btn_jump_media_selector`) and separately verify primary `"Jump to Media"` jumps immediately to the auto target.
- `android/app/src/test/java/com/pcremote/client/ShellTest.kt`:
  - `measuredDockAndPadAndOverlaysAcrossSafePanes` (lines 35–86) verifies exact bounds for 1-session `quick_playback` + `double_click` across 8 viewport sizes and 1×/1.5×/2× font scales — must keep passing identically for `< 2` eligible sessions (chevron hidden!). Add a separate 2-session assertion checking split chevron non-overlap.
- `android/app/src/test/java/com/pcremote/client/LiveBackendIntegrationTest.kt`:
  - Expects single-session `DemoMediaProvider` with `canJump == true` jumping to `TCL TV` (`demo.id`). Preserved untouched.

---

## 3. Wire Protocol Additions (Backward-Compatible v1 Extensions)

All changes obey `CONTEXT.md` §6 conventions: UTF-8 JSON, `snake_case`, additive optional fields omitted when `null`/`false` so older clients and existing serialization tests stay untouched. `PROTOCOL_VERSION` stays `1`.

### 3.1 `media_session` (Client -> Server, §6.4 item 10)
Allow `follow_cursor: true` on `action: "jump"`:
```json
{
  "type": "media_session",
  "action": "jump",
  "session": "brave.exe",
  "follow_cursor": true
}
```
- **Contract:** `session` remains required (1–256 chars) so older servers that ignore `follow_cursor` still jump to the client's best automatic target instead of returning `INVALID_PAYLOAD`.
- **New servers when `action == "jump"`:**
  - `follow_cursor: false` (default — used when user selects a session from the Jump chevron menu): strictly revalidate the exact `msg.session`. Never substitute another session; return `media_state` with `result: "jump_failed"` if gone/not playing-or-paused/not locatable.
  - `follow_cursor: true` (used by the primary Jump button when not pinned): call `pick_target(eligible_locatable, None)` on the worker at command time (prioritizing playing/paused sessions under the cursor). Fall back to `msg.session` only if none are under cursor and `msg.session` is still locatable.

### 3.2 `media_state.sessions[]` (Server -> Client, §6.5 item 5)
Add optional metadata fields per session, **omitted when `None` / `False`**:
```json
{
  "id": "brave.exe",
  "app": "Brave",
  "title": "Evening playlist",
  "artist": "Living room",
  "status": "playing",
  "position": 102.0,
  "duration": 536.0,
  "can_play_pause": true,
  "can_seek": true,
  "can_next": true,
  "can_previous": true,
  "current": true,
  "app_volume": 42,
  "can_jump": true,
  "under_cursor": true,
  "display_id": "1a2b3-1102",
  "display_name": "TCL TV"
}
```
- `under_cursor` (`bool`, optional, omitted when `false`): `true` when Windows located the session's window on the monitor currently holding the cursor. Gives Android accurate cursor-display indication even when `pinnedSession` overrides `media_state.target`.
- `display_id` (`string`, optional, omitted when `None`): Display ID matching `displays[].id`.
- `display_name` (`string`, optional, omitted when `None`): Display nickname (`config.display_names`) if configured, otherwise EDID friendly name (e.g., `"TCL TV"`, `"Main"`). Avoids stale joins or extra `get_displays` round-trips.
- **No `can_activate_tab` field on poll:** Deliberately omitted so polling never runs UIA or makes false promises.

### 3.3 `displays` (Server -> Client, §6.5 item 6)
Add optional outcome field for `media_session` `jump` replies, **omitted when `None`**:
```json
{
  "type": "displays",
  "available": true,
  "displays": [ ... ],
  "locked": null,
  "result": "ok",
  "jump_detail": "tab_activated"
}
```
Allowed `jump_detail` values (present **only** on `media_session` `jump` replies when `result == "ok"`):
- `"tab_activated"` — cursor warped, window foregrounded, and background browser tab activated via UIA.
- `"focused"` — cursor warped and window foregrounded (active tab matched or standalone player).
- `"window_only"` — cursor warped and browser window foregrounded, but the exact background tab could not be uniquely matched or activated (e.g., collapsed tab group, truncated/ambiguous title).
- `"focus_denied"` — cursor warped to display, but Windows denied `SetForegroundWindow` (e.g., UIPI elevated window or foreground lock).
- `"cursor_only"` — cursor warped to display, but the window disappeared or could not be uniquely matched for activation at the second check.

*(Older Android clients ignore `jump_detail` via `ignoreUnknownKeys = true`. Existing `result: "ok"` assertions pass unchanged.)*

### 3.4 No Changes Required for Features 2 & 3
- **Media Volume Control:** Reuses `MediaMessage` (`volume_down` / `volume_up` / `volume_mute`) and `SetAppVolumeMessage` (`session`, `app_volume`, `follow_cursor: false` from labeled Active Media slider).
- **Smart Keyboard & Media Panel Coordination:** Reuses existing `FocusMessage(text_input, intent)` and `ConfigMessage(sensitivity, keyboard_popup_mode)`. Purely client-side state coordination.

---

## 4. Deep-Dive Investigation & Architectural Decisions

### 4.1 Feature 1 — Reliable Session Identification, Foregrounding & Browser Tab Activation

#### Session Identification & Multiple Sessions on the Same Display
1. **What SMTC gives us:** `source_app_user_model_id` (deduplicated with `#2`, `#3` in `win32_media.py`), `title`, `artist`, `status`, timeline, and control booleans. SMTC **never** exposes an HWND, PID, or tab handle.
2. **Matching strategies (in priority order):**
   - **Browser active tab (Win32, fast, zero UIA):** Top-level visible window (`EnumWindows`, `!GetWindow(hwnd, GW_OWNER)`) matching `BROWSER_EXES[session.app]` (or package AUMID) and `_title_matches(window_title, session.title)`. Include minimized (`IsIconic`) windows in `find_jump_target` (using `MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST)` for display rect), while keeping `find_video_window` strictly `not IsIconic` for targeted fullscreen.
   - **Standalone player (Spotify, VLC, Media Player, etc.):** If exactly 1 visible/minimized unowned window matches executable or package AUMID, exact match. If 2+ windows exist for the same exe (e.g., two VLC instances), tie-break using normalized title match (`session.title` substring in window caption); reject only if still ambiguous (`len != 1`).
   - **Multiple apps on the same display** (e.g., `brave.exe` + `Spotify.exe` both on `TCL TV`): Already distinguishable by `id` and resolved to distinct `hwnd`s! Foregrounding the selected `hwnd` raises the chosen app above the other on the same display — previously impossible when `jump` only warped the cursor to the display center.
   - **Multiple sessions of the same browser on the same display** (e.g., two profiles `chrome.exe` and `chrome.exe#2` in two windows playing different videos): Distinguished by `_title_matches` against each window's title (or UIA tab item name on jump). Two tabs with identical titles in the same or different windows remain ambiguous and fall back safely instead of guessing.
   - **Background tab in a browser window:**
     - *During 1.5 s polling (`locate_media`):* Never invoke UIA. If active-tab title match fails, allow display-location fallback **only** if there is a unique visible/minimized top-level window for that browser executable (`len(browser_windows) == 1`). If multiple browser windows exist without an active title match, leave `can_jump = false` on poll unless we later want an opt-in lookup. (Keeps polling `< 1 ms` and zero `AXMode` activation.)
     - *On explicit `jump`:* If active-tab match fails, invoke `win32_tabs.find_and_activate_tab(candidate_hwnds, session.title)` on the `pcremote-media` MTA worker thread (up to 4 candidate browser windows, bounded 1.2 s deadline).
3. **Display Name Resolution:**
   - Avoid calling `Win32DisplayProvider.list_displays()` (CCD + DXVA2) on every 1.5 s media poll.
   - Maintain a lightweight cached rect -> `(display_id, label)` map inside `PcRemoteServer` (populated on `get_displays` / `focus_display` / `rename_display`, refreshed via `list_displays(refresh_brightness=False)` only when cache is empty or a window's `monitor_rect` is missing from cache, and invalidated when `config.display_names` changes).
   - `locate_media` records `monitor_rect` alongside `monitor_center` and `under_cursor`; `server.py` (or a callback injected into `MediaController`) attaches `display_id` and `display_name` (nickname `or` EDID name) before serializing `media_state`.

#### Windows Foreground Activation Restrictions & Escalating Strategy
Windows enforces Foreground Lock Timeout (`SPI_GETFOREGROUNDLOCKTIMEOUT`, default 200 s): a background process cannot steal focus unless it owns the foreground, received the last input event, or was granted foreground by the foreground process. Note that **`AllowSetForegroundWindow(target_pid)` does NOT help** unless PcRemote itself currently holds the foreground lock.

On explicit `jump` (after verifying `self.active is conn` and warping the cursor first):
1. **Un-minimize only if iconic:** If `IsIconic(hwnd)` -> `ShowWindow(hwnd, SW_RESTORE)` (`9`). **Never** call `SW_RESTORE` on a maximized or borderless fullscreen window (preserves TV fullscreen!).
2. **Step 1 — Direct `SetForegroundWindow(hwnd)`:** Zero side effects if foreground lock permits it (or if PcRemote recently injected input). Poll `GetForegroundWindow() == hwnd` briefly (e.g., 15 ms steps up to 150 ms).
3. **Step 2 — `AttachThreadInput` bridge:** Get `fg_hwnd = GetForegroundWindow()`, `fg_tid = GetWindowThreadProcessId(fg_hwnd, None)`, `cur_tid = GetCurrentThreadId()`. Only if `fg_tid != 0 and fg_tid != cur_tid`: call `AttachThreadInput(cur_tid, fg_tid, True)`, then `BringWindowToTop(hwnd)` + `SetForegroundWindow(hwnd)`, and **always** detach in a `finally:` block (`AttachThreadInput(cur_tid, fg_tid, False)`). **Caveats:** Fails under UIPI if the foreground window is elevated; can momentarily synchronize with a hung foreground thread — therefore run strictly on a worker or bounded step, never on `move`.
4. **Step 3 — Guarded `VK_MENU` (Alt) tap fallback (only if Steps 1–2 failed):** Windows treats an `Alt` input event as resetting foreground lock eligibility. To avoid leaving `Alt` stuck (`AGENTS.md` §2.3 "Zero Stuck Input State") and avoid popping menu bars on the target window, send `[VK_MENU down]` -> `SetForegroundWindow(hwnd)` -> **`finally:` `[VK_MENU up]`** (or use `InputBackend`-safe paired release with `KEYEVENTF_EXTENDEDKEY` / `VK_RMENU`? Note: plain `VK_MENU` down/up around `SetForegroundWindow` can still flash a menu bar in classic Win32 apps if the target receives the lone `keyup`, so use **only** as Step 3 fallback after Steps 1–2 fail, and immediately verify `GetForegroundWindow() == hwnd`).
5. **Step 4 — Graceful fallback:** If `GetForegroundWindow() != hwnd` after a final 200 ms poll, **keep the cursor on the target display** (do not undo `warp_cursor`) and return `DisplaysMessage(..., result="ok", jump_detail="focus_denied")`. Android displays a non-blocking `Notice` explaining Windows couldn't focus the window.

#### Browser Tab Activation Capabilities, Limitations & Rejected Alternatives
- **Mechanism (lazy pure-`ctypes` UI Automation in new `win32_tabs.py`):**
  - Reuses `win32_focus.py` helpers (`CLSID_CUIAUTOMATION`, `IID_IUIAUTOMATION`, `make_guid`, `com_method`, `com_release`, `VARIANT`, `VariantClear`) on the existing `pcremote-media` MTA thread. Zero new dependencies (`comtypes` not needed).
  - Calls `IUIAutomation::ElementFromHandle(hwnd)` and traverses **strictly bounded BFS** (max depth `10`, max nodes `500`, deadline `800 ms` per window / `1.2 s` total) using `ControlViewWalker` / `RawViewWalker` — **explicitly skipping subtrees where `ControlType == UIA_Document (50030)`** so Chromium never serializes or walks the web page DOM (e.g., YouTube comments/video controls).
  - Collects `ControlType == UIA_TabItem (50019)` elements and compares normalized `Name` against `session.title` (also stripping leading `"(N+) "` unread counters like `_title_matches`). Use **locale-agnostic prefix matching** (`tab == title` or `tab.startswith(title + " - ")` / `" — "` / `" – "`) rather than hardcoding English suffixes like `" - Audio playing"` (critical for non-English locales such as Hungarian Windows/browsers!).
  - **Uniqueness guard:** If `len(matches) == 1`, invoke `IUIAutomationSelectionItemPattern::Select()` (pattern ID `10010`). If `len(matches) == 0` or `len(matches) > 1`, do **not** guess — foreground the browser window if unique and report `jump_detail = "window_only"`.
  - **Order of operations for background tab:** Foreground browser window *first* (or restore if minimized so its UIA tab strip is materialized), then `Select()` the matching `TabItem`, then re-check window title matches (best-effort) -> report `"tab_activated"` or `"window_only"`.
  - **Important IDL verification note:** Bundle 1 must verify exact vtable slots (`IUIAutomation::ElementFromHandle`, `IUIAutomation::get_ControlViewWalker`, `IUIAutomationTreeWalker::GetFirstChildElement`/`GetNextSiblingElement`, `IUIAutomationElement::GetCurrentPattern`, `IUIAutomationSelectionItemPattern::Select`) and `IID_IUIAutomationSelectionItemPattern` directly against the Windows SDK `UIAutomationClient.idl` / `.h` header before merging, following the precedent in `docs/backend/focus.md`.
- **Known Platform Limitations:**
  - **Chromium `AXMode`:** Calling `ElementFromHandle` on a browser window activates Chromium's accessibility bridge for that process if not already turned on by `win32_focus.py`. Mitigated by executing **only** on explicit `jump`, never on polling, and pruning `UIA_Document` subtrees.
  - **Collapsed tab groups / suspended / overflowed tabs:** May omit `TabItem` from the UIA tree -> falls back cleanly to `"window_only"`.
  - **Firefox (Gecko):** Exposes `TabItem` elements under `tabbrowser-tabs` and supports `SelectionItemPattern::Select()`, though localized audio suffixes and custom themes vary; falls back to `"window_only"` if unmatched.
  - **PWAs / single-tab app windows:** Have no tab strip (`0` `TabItem`s) — window foregrounding already activates the exact media!
  - **Elevated browser windows (UIPI):** Both UIA pattern invocation and `SetForegroundWindow` may be denied by Windows if the browser runs as Administrator while PcRemote runs non-elevated.
- **Rejected Alternatives:**
  - *Chrome DevTools Protocol (`--remote-debugging-port`)* / *Browser extensions*: High setup friction, security exposure, violates `AGENTS.md` §2.1 ("Simplicity First").
  - *Ctrl+Tab cycling + title polling*: Visibly flickers tabs, risks leaving the user on the wrong tab or triggering page JS events.

#### Jump Target Selector Behavior (No Persistent Lock)
- Primary **Jump** button:
  - Always visible when `>= 1` playing/paused session exists (`sources.isNotEmpty()`).
  - Tap executes immediate automatic jump: sends `MediaSessionMessage(JUMP, session = autoTarget.id, followCursor = true)`.
    - Note: compute `autoTarget` client-side by preferring `sources.firstOrNull { it.underCursor && it.isPlaying }` -> `firstOrNull { it.underCursor }` -> `firstOrNull { it.isPlaying && it.current }` -> `firstOrNull { it.isPlaying }` -> `firstOrNull { it.current }` -> `sources.first()` (independent of `pinnedSession` so primary Jump **always** prioritizes the cursor's display!).
    - Wait: if `sources.size == 1`, `followCursor = false` and `session = sources.single().id` (identical to existing behavior).
- Upward **chevron** (`^`, `Icons.Default.KeyboardArrowUp`):
  - Rendered as the trailing half of a split button **only when `sources.size >= 2`**. Completely hidden when `< 2` eligible sessions exist.
  - Opens `ChoiceMenu` listing all eligible (`playing`/`paused`) sessions (note: unlocatable sessions stay listed with `"Window not located"` so clicking explains why, matching `docs/backend/media.md` and `MediaSheetTest.kt`).
  - Each row shows: **App name** (with duplicate ordinal from `playerName`), **status** (`Playing`/`Paused`), **media title** (or `id`), **display name** (`displayName ?: "Location unknown"`), and a subtle **`Cursor display`** / **`Current target`** tag where `underCursor || id == autoTarget.id`.
  - Selecting a row sends `MediaSessionMessage(JUMP, session = chosen.id, followCursor = false)` — **never** changes `media.pinnedSession`.
  - If the chosen session vanishes before tap (or `canJump == false`), recheck and emit `_videoFeedback` guidance with zero send and no auto-substitution.

### 4.2 Feature 2 — Media Volume Control

- **Volume Modes (`enum class MediaVolumeTarget { SYSTEM, ACTIVE_MEDIA }`):**
  - Default on fresh install: `SYSTEM` (always available on every PC, including older backends and when no media is playing).
  - Persisted via `DataStoreSettingsStore` key `stringPreferencesKey("media_volume_target")` so user's last choice survives restarts, disconnects, and temporary media absence.
- **UI Placement inside `MediaSheet`:**
  - Replaces the stacked `{app} volume` + `PC volume` blocks with a single `VOLUME` section:
    - Header row: `VOLUME` (`Category` uppercase) + compact **`System | Active Media`** segmented toggle (on narrow `320dp` or large font scale, wraps the toggle cleanly onto its own full-width line below `VOLUME` so labels never clip or shrink below `48dp` target height).
    - **System selected:** renders the 3 existing `ActionTile` buttons (`Vol −`, `Mute`, `Vol +`) sending `MediaMessage(VOLUME_DOWN / VOLUME_MUTE / VOLUME_UP)`.
    - **Active Media selected & available** (`ready && target != null && target.appVolume in 0..100`): renders `PercentSlider(target.id, "${activeLabel} volume", level, "slider_app_volume", enabled = true)` + helper `"Changes all audio from ${target.app} on the current output."`. (Use `playerName(target, sessions)` when duplicate app names exist so the slider unambiguously names which profile/app label is shown, noting Chromium shares mixer levels across same-exe processes.)
    - **Active Media selected & unavailable:** **keeps `Active Media` selected** (never resets DataStore preference), renders a **disabled** `PercentSlider` (`enabled = false`, placeholder `0` visually muted without claiming a real percentage — display `"—"` instead of `"0%"`!), shows the exact reason:
      - `!connected` -> `"Connect to a PC to control media volume."`
      - `!media.supported` -> `"Update PcRemote on the PC for per-app volume."`
      - `media.loading` -> `"Checking active media session…"`
      - `!media.available` -> `"Per-app volume unavailable on this PC."`
      - `target == null` -> `"No active media session."`
      - `target.appVolume == null` -> `"Per-app volume unavailable for ${target.app} (no active audio stream on default output)."`
      - Below the disabled slider: explicit fallback action button **`Switch to System volume`** (calls `onVolumeTargetChange(MediaVolumeTarget.SYSTEM)` — explicit user action, never silent fallback!).
- **Safety Guard (No Silent Misrouting):**
  - `MediaSheet` passes `followCursor = false` when invoking `onAppVolume(target.id, value)`, so dragging `"Brave volume"` can never change Spotify even if the cursor moved to another monitor within the 1.5 s poll window.
  - `RemoteViewModel.setAppVolume(id, value, allowFollowCursor = true)` keeps default `allowFollowCursor = true` solely so existing unit test `automaticControlsFollowCursorButJumpUsesTheChosenSession` remains valid; backend `media.py:set_app_volume` continues to drop stale IDs when `follow_cursor = False`.
- **Why NOT `IAudioEndpointVolume` right now:** Adding Core Audio master volume percentage read/write would introduce new COM vtables and new protocol fields (`system_volume`, `system_muted`, `set_system_volume`) when existing `MediaMessage` already controls system volume cleanly and `QuickControlsDock` keeps `Vol −`/`Vol +`/`Mute`. Document `IAudioEndpointVolume` as an optional future enhancement only if a numeric system slider is later requested.

### 4.3 Feature 3 — Smart Keyboard & Media Panel Coordination

#### State Variables (`RemoteViewModel` private fields)
Keep coordination state private in `RemoteViewModel` (single source of truth; no impossible states leaked into `UiState`):
- `private var keyboardAutoOpened: Boolean = false` *(existing)*
- `private var keyboardClosedAtMs: Long? = null` *(existing)*
- `private var restoreMediaSessionId: String? = null` *(new — non-null iff Smart Keyboard auto-closed `MediaSheet` while an eligible playing/paused session existed)*

*(Note: Because `MediaUiState.pinnedSession` lives in `UiState` and `MediaVolumeTarget` lives in `SettingsStore`/`UiState`, both survive `MediaSheet` temporarily unmounting. `MediaSheet`'s local `showVideoControls` `rememberSaveable` resets to closed on unmount, preventing dangling sub-panels on restore.)*

#### Eligibility Predicate (`canRestoreMedia(state, sessionId)`)
```kotlin
private fun canRestoreMedia(state: UiState, sessionId: String?): Boolean {
    if (sessionId == null) return false
    if (state.connectionState !is ConnectionState.Connected) return false
    if (!state.media.supported || !state.media.available) return false
    if (state.isDisplaySheetOpen || state.isConnectionSheetOpen || state.isSettingsSheetOpen) return false
    return state.media.sessions.any {
        it.id == sessionId && (it.isPlaying || it.status == "paused")
    }
}
```

#### Explicit State Transition Table

| Current State | Trigger / Event | Guard Conditions | Next Panel & Flags | Side Effects / Notes |
| :--- | :--- | :--- | :--- | :--- |
| `Media` open | Touch/drag/click on exposed pad above `MediaSheet` | Connected, no modal | `Media` stays open | Touchpad works normally (`LocalBlocked` is modal-only). Click triggers backend `FocusWatcher`. |
| `Media` open | `FocusMessage(true, HINT)` | Any mode | `Media` stays open | `pcTextFieldFocused = true`; no panel switch. |
| `Media` open | `FocusMessage(true, OPEN)` | Mode is `DISABLED` or `MANUAL` | `Media` stays open | `DISABLED` ignores completely; `MANUAL` sets `pcTextFieldFocused = true`. |
| `Media` open | `FocusMessage(true, OPEN)` | `SMART` + blocked (`locked`, `droppedAt` < 1.5s, `keyboardClosedAtMs` < 1.5s, modal open, `DisplaySheet` open, disconnected) | `Media` stays open | `pcTextFieldFocused = true`; no bounce. |
| `Media` open | `FocusMessage(true, OPEN)` | `SMART` + **unblocked** | **`Keyboard` open, `Media` closed** (atomic `_uiState.update`) | `leaveContext()`, `keyboardAutoOpened = true`, `restoreMediaSessionId = targetSession` if `available && supported && (playing || paused)` else `null`, bump `keyboardFocusRequest`. `GestureProcessor` resets cleanly via `overlays` key. |
| `Keyboard` open (`restoreMediaSessionId != null`) | Second `FocusMessage(true, OPEN)` | `SMART` + unblocked | `Keyboard` stays open | Bump `keyboardFocusRequest`; **keep** `restoreMediaSessionId` intact! |
| `Keyboard` open (`restoreMediaSessionId != null`, `keyboardAutoOpened = true`) | `FocusMessage(false)` | `protectDraft == true` | `Keyboard` stays open | Draft protected; keep `restoreMediaSessionId` for when user closes manually. |
| `Keyboard` open (`restoreMediaSessionId != null`, `keyboardAutoOpened = true`) | `FocusMessage(false)` | `protectDraft == false` & `canRestoreMedia == true` | **`Media` open, `Keyboard` closed** (atomic) | `leaveContext()`, `keyboardAutoOpened = false`, `restoreMediaSessionId = null`. Does **not** set `keyboardClosedAtMs` so immediate re-click on a new field works. |
| `Keyboard` open (`restoreMediaSessionId != null`, `keyboardAutoOpened = true`) | `FocusMessage(false)` | `protectDraft == false` & `canRestoreMedia == false` | **Touchpad** (both closed) | `leaveContext()`, `keyboardAutoOpened = false`, `restoreMediaSessionId = null`. |
| `Keyboard` open (`restoreMediaSessionId != null`) | User taps `Close` or presses Back (after IME hidden) -> `setKeyboardSheetOpen(false)` | `canRestoreMedia == true` | **`Media` open, `Keyboard` closed** (atomic) | `noteKeyboardClosedByUser` sets `keyboardClosedAtMs = clockMs()` (1.5 s cooldown prevents reopen loop!), `protectDraft = false`, `keyboardAutoOpened = false`, `restoreMediaSessionId = null`. |
| `Keyboard` open (`restoreMediaSessionId != null`) | User taps `Close` / Back -> `setKeyboardSheetOpen(false)` | `canRestoreMedia == false` | **Touchpad** (both closed) | Same cleanup + 1.5 s cooldown; no empty Media sheet resurrected. |
| `Keyboard` open (`restoreMediaSessionId != null`) | User opens `Displays` (`setDisplaySheetOpen(true)`) or manual `Keyboard` (`setKeyboardSheetOpen(true)`) or `Media` (`setMediaSheetOpen(false)`) | Any | Target panel open | Clear `restoreMediaSessionId = null` (explicit user choice cancels deferred restore). |
| `Keyboard` open (`restoreMediaSessionId != null`) | User opens & dismisses `Settings` or `Connection` modal | Same endpoint & session | `Keyboard` stays open | Preserve `restoreMediaSessionId` through transient modal (matches `RemoteViewModelTest.allPanelTransitionsAreExclusiveAndEndpointSwitchClearsThem`). |
| `Keyboard` open (`restoreMediaSessionId != null`) | Disconnect / session replaced (`4002`) / endpoint switch / `onAppBackground` | `changed` in `observeConnectionState` or `switching` | Cleared | Clear `restoreMediaSessionId = null`, `keyboardAutoOpened = false`, `keyboardClosedAtMs = null`. |
| `Media` open | User opens `Keyboard` manually (3-finger tap preset -> `toggleKeyboardSheet()`) | Any | `Keyboard` open, `Media` closed | Manual open: `keyboardAutoOpened = false`, `restoreMediaSessionId = null` (closing returns to touchpad). |

#### Edge-Case Checks
- **Zero overlapping panels:** Every transition uses a single atomic `_uiState.update { it.copy(...) }` flipping `isMediaSheetOpen` and `isKeyboardSheetOpen` together.
- **Focus-loop prevention:**
  1. Closing `Keyboard` manually arms `keyboardClosedAtMs = clockMs()` (1500 ms cooldown), blocking any trailing `FocusMessage(true, OPEN)` from immediately tearing down the restored `MediaSheet`.
  2. Opening/restoring `MediaSheet` sends no input messages to the PC, so `FocusWatcher` is never triggered.
  3. `FocusWatcher` on Windows already requires 2 consecutive `False` samples (or final 1.2 s sample) before emitting `text_input: false`.
- **Media poll stays active while Keyboard is open:** `updateMediaPolling()` already runs while connected in foreground regardless of open sheet, so `media.sessions` is fresh when checking `canRestoreMedia` on keyboard close.
- **Back-button ordering:** System Back drops an active drag first -> hides IME (`imeVisible == true`) -> `CardBackHandler` calls `setKeyboardSheetOpen(false)` (restores `Media` in one press) -> next Back closes `Media` -> next Back exits app. Single dismissal per press.

---

## 5. Sequential Implementation Bundles

### Bundle 1 — Windows Backend: Display Metadata, Foregrounding & UIA Tab Activation
- **Recommended executor model:** **`pro`** — Justified by raw-`ctypes` Win32/COM/UIA lifecycle (`VARIANT`/`BSTR`/pointer release, vtable verification against `UIAutomationClient.idl`), Windows foreground lock escalation (`SW_RESTORE`, `AttachThreadInput` with guaranteed detach, guarded `VK_MENU` fallback), thread-safety between MTA worker and `asyncio` loop, and backward-compatible wire protocol evolution.
- **Depends on:** None (first bundle).
- **Files to edit / create:**
  - `CONTEXT.md` — Update §6.4 item 10 (`jump` + `follow_cursor`), §6.5 item 5 (`under_cursor`, `display_id`, `display_name`), §6.5 item 6 (`jump_detail`).
  - `backend/src/pcremote/protocol.py` — Add optional `display_id`, `display_name` to `MediaSession` and emit `under_cursor`, `display_id`, `display_name` in `_media_session_dict` when set/true. Add optional `jump_detail: str | None = None` to `DisplaysMessage` (emitted only when non-null). Add `JUMP_DETAILS` frozenset. Update `parse_server_message` accordingly.
  - `backend/src/pcremote/win32_video.py` — Keep `find_video_window` strictly unchanged for fullscreen. Add:
    - `find_jump_target(session, *, api=None)` supporting minimized windows (`IsIconic`), unique standalone window title tie-breaking when 2+ exe matches exist, and returning `JumpCandidate(hwnd, pid, title, is_browser, is_minimized, active_tab_matched)`.
    - `find_browser_windows(session, *, api=None)` returning candidate visible/minimized top-level windows for the session's browser exe (capped at 4).
    - `activate_window(hwnd, api, *, send_alt_tap=None, timeout_s=0.35) -> bool` implementing `SW_RESTORE` (iconic only) -> `SetForegroundWindow` -> `AttachThreadInput` (always detached in `finally`) -> optional guarded `VK_MENU` tap -> `GetForegroundWindow() == hwnd` verification.
    - `locate_media(session, *, api=None)`: keep active-tab match first (now also allowing minimized windows to report `monitor_center` + `monitor_rect`), plus unique single-browser-window fallback when active tab title differs (never when 2+ browser windows exist).
  - `backend/src/pcremote/win32_tabs.py` *(new, ~160 lines)* — Pure-`ctypes` UIA tab finder reusing `win32_focus.py` helpers (`CLSID_CUIAUTOMATION`, `IID_IUIAUTOMATION`, `make_guid`, `com_method`, `com_release`, `VARIANT`, `VariantClear`). Bounded BFS (max depth `10`, max nodes `500`, deadline `800 ms`/window) skipping `UIA_Document (50030)`. Matches normalized `TabItem.Name` using locale-agnostic prefix logic (stripping `"(N+) "` prefix). Invokes `IUIAutomationSelectionItemPattern::Select()` (pattern `10010`) **only** when uniquely 1 tab matches. Verify all COM IIDs and vtable slots against Windows SDK `UIAutomationClient.idl`!
  - `backend/src/pcremote/media.py` — Update `MediaController` constructor with optional `find_jump_target` / `tab_activator` seams (default `None`). Update `_work` for `action == "jump"`: when `msg.follow_cursor` is true, resolve via `pick_target` over locatable active sessions (falling back to `msg.session` only if none under cursor); when `msg.follow_cursor` is false, strictly revalidate `msg.session` (never substitute!). Return structured `JumpPlan` (or `MediaStateMessage`) to `server.py`. Add optional `enrich_display` callback to populate `display_id` / `display_name`.
  - `backend/src/pcremote/server.py` — Add lightweight cached display-rect -> `(id, label)` map (honoring `config.display_names`, using `list_displays(refresh_brightness=False)` only on cold cache or rect miss). In `_media_request` for `action == "jump"`: check `self.active is conn` before warping or activating; warp cursor + preserve/drop lock (existing logic); execute `activate_window` (and `tab_activator` for background browser tab) off the event loop (`asyncio.to_thread` / media worker); return `DisplaysMessage(..., result="ok", jump_detail=...)`.
  - `backend/src/pcremote/__main__.py` — Wire `find_jump_target` and `tab_activator` on `sys.platform == "win32"`. Keep `DemoMediaProvider` single-session for `LiveBackendIntegrationTest.kt` compatibility.
  - `backend/tests/test_media.py`, `backend/tests/test_protocol.py` — Add unit/integration tests (see Section 6).
- **Acceptance criteria:**
  1. `pytest -q backend/tests` passes with zero real cursor movement, zero real window focus changes, and zero new runtime dependencies.
  2. Existing `test_media_state_serialization` and `test_media_jump_rechecks_exact_paused_session_and_lock` pass unchanged.
  3. On `follow_cursor=True` jump, cursor-display session beats non-local playing session; on `follow_cursor=False` jump, vanished/unlocatable `session` returns `jump_failed` without substitution.
  4. Minimized windows restore via `SW_RESTORE` before foregrounding; maximized/fullscreen windows never receive `SW_RESTORE`.
  5. `AttachThreadInput` always detaches even on exception; `VK_MENU` fallback always emits `KEYUP` even on exception.
  6. `win32_tabs` skips `UIA_Document`, respects node/depth/time caps, matches locale-agnostic prefixes, refuses ambiguous duplicates, and never runs during `query`.
  7. `display_name` honors `config.display_names` nicknames without running DXVA2 brightness queries on poll.

### Bundle 2 — Android Data, Protocol & ViewModel State Machine
- **Recommended executor model:** **`pro`** — Justified by multi-feature state coordination in `RemoteViewModel.kt` (atomic transitions, session-keyed restore eligibility, cooldown/loop/draft/lifecycle/Back invariants), `SettingsStore` DataStore schema addition, backward-compatible wire serialization, and protecting `setAppVolume` against misrouting.
- **Depends on:** Bundle 1 (wire contract finalized in `CONTEXT.md`).
- **Files to edit:**
  - `android/app/src/main/java/com/pcremote/client/protocol/Messages.kt` — Add `@EncodeDefault(NEVER)` optional `displayId: String? = null`, `displayName: String? = null`, `underCursor: Boolean = false` to `MediaSessionInfo`; optional `jumpDetail: String? = null` to `DisplaysMessage`. Add `MediaSessionInfo.isEligibleForJump` helper (`isPlaying || status == "paused"`).
  - `android/app/src/main/java/com/pcremote/client/data/SettingsStore.kt` — Add `enum class MediaVolumeTarget { SYSTEM, ACTIVE_MEDIA }`, `AppSettings.mediaVolumeTarget = MediaVolumeTarget.SYSTEM`, DataStore key `media_volume_target`, `saveMediaVolumeTarget` on `SettingsStore`, `DataStoreSettingsStore`, and `InMemorySettingsStore`.
  - `android/app/src/main/java/com/pcremote/client/ui/RemoteViewModel.kt`:
    - Expose `val mediaVolumeTarget: MediaVolumeTarget = MediaVolumeTarget.SYSTEM` on `UiState`; implement `setMediaVolumeTarget(target)`.
    - Add `autoJumpTarget(sessions): MediaSessionInfo?` helper (cursor display first, then playing+current, playing, current, first eligible — ignores `pinnedSession`).
    - Add `jumpToAutoMedia(expectedSession)` sending `followCursor = (eligible.size >= 2)` with `session = autoTarget.id`, never mutating `pinnedSession`. Keep `jumpToMedia(id, expectedSession)` sending `followCursor = false` and never mutating `pinnedSession`.
    - Handle `DisplaysMessage.jumpDetail` (`"focus_denied"`, `"window_only"`, `"cursor_only"`) in `onDisplays` by emitting non-blocking `_videoFeedback` hints.
    - Add `allowFollowCursor: Boolean = true` parameter to `setAppVolume` (default preserves existing test; `MediaSheet` Active Media slider passes `false`).
    - Implement `private var restoreMediaSessionId: String? = null`, `canRestoreMedia`, and the full state transition table from Section 4.3 across `onRemoteTextFocus`, `setKeyboardSheetOpen`, `toggleKeyboardSheet`, `setMediaSheetOpen`, `setDisplaySheetOpen`, `observeConnectionState`, and `connectToHost`.
  - `android/app/src/test/java/com/pcremote/client/MediaControlTest.kt`, `RemoteViewModelTest.kt`, `ProtocolTest.kt`, `DisplayControlTest.kt` — Add unit tests (Section 6) and update `mediaAndKeyboardSheets_replaceEachOther_andFocusHintWaitsForMedia`.
- **Acceptance criteria:**
  1. `.\gradlew.bat testDebugUnitTest` passes with `LoopbackMockTransport` and `InMemorySettingsStore`.
  2. Wire round-trips handle both old PC frames (fields absent) and new PC frames (fields present + unknown future fields ignored).
  3. `MediaVolumeTarget` persists across ViewModel recreation and is never overwritten when a media session ends or lacks `appVolume`.
  4. Selecting from Jump chevron never changes `pinnedSession`; primary Jump prioritizes `underCursor` sessions even when another session is pinned.
  5. Every row of the Smart Keyboard + Media state transition table (Section 4.3) is verified by unit tests.

### Bundle 3 — Android Compose UI, Split Button, Volume Selector & Tests
- **Recommended executor model:** **`flash`** — Justified because Bundle 2 freezes all ViewModel APIs/state and Phase 2 freezes the HTML/CSS visual specification; work is bounded Compose UI assembly + test updates. *(Escalate to `pro` only if dynamic width-measurement math on `320dp` / `2×` font scale requires layout redesign.)*
- **Depends on:** Bundle 2 + approved Phase 2 HTML/CSS mockup.
- **Files to edit:**
  - `android/app/src/main/java/com/pcremote/client/ui/PercentSlider.kt` — Add `enabled: Boolean = true` and `valueOverride: String? = null` (so disabled Active Media shows `"—"` instead of `"0%"`) to `Level` and `PercentSlider`, styling disabled track/thumb/text with `DisabledInk` / `SlateBorder`.
  - `android/app/src/main/java/com/pcremote/client/ui/media/MediaMenus.kt` — Convert `JumpToMedia` into a split button: primary Jump target (`PlaybackJumpIcon` + optional label, calls `onAutoJump`) + trailing upward chevron (`Icons.Default.KeyboardArrowUp`, shown **only** when `eligible.size >= 2`, `testTag = "btn_jump_media_selector"`, `contentDescription = "Choose media session to jump to"`). Upgrade `ChoiceMenu` rows to display `playerName`, `status`, `title`, `displayName ?: "Location unknown"`, `"Current target"` / `"Cursor display"` pill when applicable, and `"Window not located"` when `!canJump`.
  - `android/app/src/main/java/com/pcremote/client/ui/media/QuickPlaybackControls.kt` & `TouchpadScreen.kt` — Wire `onAutoJump` + `JumpToMedia` split button; update `clusterWidth` / `wrap` / `glyph` math in `TouchpadScreen.kt` lines 273–290 to include the `48dp` chevron width only when `eligible.size >= 2` (so `< 2` sessions renders identically to M7.8 and passes `ShellTest.kt`!). Ensure `Double click` cleanly collapses to `2×` at `393dp` when the chevron is visible.
  - `android/app/src/main/java/com/pcremote/client/ui/media/MediaSheet.kt` — Wire split `JumpToMedia` in header (reserving `Video` and `Close` first; collapsing `"Jump"` label -> icon+chevron -> body row if tight). Replace dual stacked volume sections with single `VOLUME` section featuring compact `System | Active Media` segmented pill (`testTag = "volume_target_system"`, `"volume_target_active_media"`), System tiles (`Vol −`/`Mute`/`Vol +`), Active Media `PercentSlider` (calling `onAppVolume(target.id, value, false)`), or disabled slider + reason + `"Switch to System volume"` fallback button (`testTag = "btn_fallback_system_volume"`).
  - `android/app/src/main/java/com/pcremote/client/MainActivity.kt` — Pass `onAutoJumpMedia`, `mediaVolumeTarget`, `onMediaVolumeTargetChange`, and `onAppVolume` (with `allowFollowCursor = false`).
  - `android/app/src/test/java/com/pcremote/client/MediaSheetTest.kt`, `ShellTest.kt`, `MediaScreenshotTest.kt`, `docs/frontend/keyboard-and-ui.md`, `IMPLEMENTATION_PLAN.md`, `CONTEXT.md` §10.
- **Acceptance criteria:**
  1. `.\gradlew.bat testDebugUnitTest assembleDebug` passes with zero errors.
  2. All controls maintain `>= 48dp` minimum touch targets, zero overlap, and zero click-through at `320dp`, `360dp`, `393dp`, landscape `640×320`, and `1.5×`/`2×` font scales.
  3. Chevron is hidden with `0` or `1` eligible sessions and visible with `>= 2`.
  4. `System` vs `Active Media` switching, disabled state, `"—"` readout, and fallback button render identically to the approved Phase 2 mockup (verified via `MediaScreenshotTest` PNGs).
  5. `QuickControlsDock` main-screen system volume controls remain visually and behaviorally unchanged.

---

## 6. Testing Strategy (Regression + New Tests)

Per `AGENTS.md` §7: **no real cursor movement or window hijacking** in automated suites. Backend uses fakes (`FakeProvider`, fake Win32 `user32`/`kernel32`, fake COM vtables, `LoggingMockInputController`); Android uses `LoopbackMockTransport`, `InMemorySettingsStore`, and Robolectric SDK 35.

### 6.1 Backend (`backend/tests/`)
- **Regression (must keep passing):** `test_media_state_serialization`, `test_cursor_routing_rechecks_paused_source_for_each_action`, `test_media_jump_rechecks_exact_paused_session_and_lock`, `test_video_window_uses_browser_and_title_instead_of_foreground_or_z_order`, `test_winrt_provider_lists_sessions`, `test_levels.py`, `test_focus.py`, `test_focus_rules.py`.
- **New unit / integration tests:**
  1. `protocol.py`: round-trip `MediaSession` with `display_id`, `display_name`, `under_cursor`; omit when `None`/`False`; round-trip `MediaSessionMessage("jump", "brave.exe", follow_cursor=True)`; round-trip `DisplaysMessage` with `jump_detail` (valid values accepted, omitted when `None`).
  2. `win32_video.py`: `find_jump_target` finds minimized (`IsIconic`) windows, tie-breaks 2 standalone windows by title, rejects genuinely ambiguous matches; `locate_media` single-browser-window fallback vs 2-window non-fallback; `find_video_window` stays strict.
  3. `win32_video.py` `activate_window`: direct success (no `AttachThreadInput`, no Alt tap); iconic window triggers `SW_RESTORE` (maximized window does NOT); direct failure escalates to `AttachThreadInput` and verifies detach even when `SetForegroundWindow` raises; `AttachThreadInput` failure escalates to guarded `VK_MENU` fallback and verifies `KEYUP` even on exception; total denial returns `False` so server emits `jump_detail="focus_denied"` while keeping cursor warp.
  4. `win32_tabs.py` (fake COM vtables): finds matching `TabItem`, skips `UIA_Document` subtree, locale-agnostic prefix match (e.g. Hungarian/non-English audio suffix + `"(3) "` prefix), enforces depth/node/deadline caps, refuses ambiguous duplicate tabs, calls `SelectionItemPattern::Select()`, verifies `Release` and `VariantClear` call counts equal allocations (zero COM leaks).
  5. `server.py`: `display_name` enrichment honors `config.display_names` nicknames without calling `list_displays(refresh_brightness=True)`; `jump` with `follow_cursor=True` prioritizes cursor-display session over non-local playing session; `jump` with `follow_cursor=False` never substitutes when session vanished; disconnected/replaced client mid-jump never warps or activates a window.
  6. Opt-in manual Windows smoke test (gated behind env var, skipped in CI): verify SDK `UIAutomationClient.idl` slot numbers, real Chromium/Firefox background tab switch, and real minimized window restore.

### 6.2 Android (`android/app/src/test/java/com/pcremote/client/`)
- **Regression (must keep passing / updated explicitly):** `ProtocolTest`, `PercentDragTest`, `GestureProcessorTest`, `DisplayControlTest`, `QuickControlsDockTest`, `TouchpadLockTest`, `ShellTest` (for 1-session layout), `MediaControlTest.automaticControlsFollowCursorButJumpUsesTheChosenSession`, `RemoteViewModelTest.pcTextFieldFocus_ignoredWhileOtherSheetsOpen`.
- **New unit tests (`MediaControlTest.kt`, `RemoteViewModelTest.kt`, `ProtocolTest.kt`):**
  1. `ProtocolTest`: decode old and new `MediaSessionInfo` (`display_id`, `display_name`, `under_cursor`) and `DisplaysMessage` (`jump_detail`).
  2. `MediaControlTest`: `autoJumpTarget` prioritizes `underCursor` even when another session is pinned; primary Jump sends `followCursor=true` when `>= 2` eligible; chevron selection sends `followCursor=false` and leaves `pinnedSession` untouched; `jumpDetail` partial outcomes emit feedback hints without clearing displays; `setAppVolume(..., allowFollowCursor = false)` sends `followCursor=false`.
  3. `MediaControlTest` / `SettingsStore`: `MediaVolumeTarget` persists (`SYSTEM` <-> `ACTIVE_MEDIA`), restores across ViewModel recreation, and is NOT reset when `target == null` or `appVolume == null`.
  4. `RemoteViewModelTest` (Smart Keyboard + Media coordination): full matrix covering all rows in Section 4.3 — exposed touchpad still interactive; `HINT` / `MANUAL` / `DISABLED` never close Media; `SMART` + `OPEN` closes Media atomically & opens Keyboard & saves `restoreMediaSessionId`; `text_input: false` restores Media when `!protectDraft` and skips restore when `protectDraft` or session vanished/stopped/unavailable; manual Keyboard close restores Media AND sets 1.5 s cooldown blocking immediate reopen; 2nd `OPEN` preserves `restoreMediaSessionId`; opening `Displays` or manual `Keyboard` cancels restore; `Settings`/`Connection` modal preserves restore on same endpoint; disconnect / `4002` / endpoint switch clears restore; no-session Media auto-closes to Keyboard and returns to touchpad on dismiss.
- **New Compose UI tests (`MediaSheetTest.kt`, `ShellTest.kt`, `MediaScreenshotTest.kt`):**
  1. `JumpToMedia`: chevron hidden for `0`/`1` eligible sessions, visible for `>= 2`; primary Jump triggers `onAutoJump`; chevron opens selector showing display names, app names, titles, duplicate ordinals, current/cursor badges, and `"Window not located"`.
  2. `MediaSheet` volume selector: `System` shows `Vol −`/`Mute`/`Vol +`; `Active Media` available shows named `PercentSlider` (and `0%` works) with `allowFollowCursor = false`; `Active Media` unavailable keeps segment selected, shows disabled slider with `"—"` and reason, and `"Switch to System volume"` invokes mode change.
  3. `ShellTest`: `>= 2` sessions in `QuickPlaybackControls` + `Double click`/`2×` across `320×568`, `360×800`, `393×852`, `640×320`, and `1×`/`1.5×`/`2×` font scales — all targets `>= 48dp`, zero overlap, gap still passes touches to touchpad.
  4. `MediaScreenshotTest`: render all 5 new states at `393×852` for visual comparison against Phase 2 mockup.

### 6.3 Hands-On Hardware Acceptance Checklist (User)
- 2 monitors + TV: primary Jump prioritizes cursor-display video; chevron lists sessions with TV nickname; selecting same-display Brave vs Spotify raises the exact window; selecting background YouTube tab in Brave/Chrome/Firefox switches to it; minimized Spotify restores; elevated Task Manager focused triggers `"focus_denied"` notice without losing cursor jump.
- Active Media volume changes Brave volume without moving system volume; closing Brave disables slider with `"Switch to System volume"` fallback; switching back keeps preference on relaunch.
- With Media open, dragging/clicking on exposed pad moves PC cursor; clicking a search bar closes Media and pops up Keyboard + Gboard; dismissing Keyboard (Back or Close or clicking outside) restores Media without bounce/reopen loops.

---

## 7. Exact Platform Limitations & Fallbacks Summary

| Scenario | Behavior / Fallback |
| :--- | :--- |
| Windows denies `SetForegroundWindow` (UIPI elevated foreground app or foreground lock) | Cursor still warps to target display; returns `result: "ok", jump_detail: "focus_denied"`; Android shows non-blocking notice. |
| Browser video is in a collapsed tab group, suspended tab, or localized/truncated title | Window foregrounds if unique; tab activation skipped; returns `jump_detail: "window_only"`. |
| Two open browser tabs share the exact same title | Never guesses; returns `jump_detail: "window_only"`. |
| Multiple browser windows open and video is in a background tab (poll time) | Poll does not invoke UIA; window stays `can_jump: false` on poll (or appears with `"Window not located"` until active). |
| Per-app audio unavailable (inactive stream, separate audio output device, older PC) | `Active Media` segment stays selected; slider disabled (`"—"`) with reason text + explicit `Switch to System volume` button. |
| Multiple tabs/profiles in the same browser executable (e.g., two Brave profiles) | Core Audio shares one exe-level volume slider; helper text explicitly states `"Changes all audio from Brave on the current output."`. |
| VLC 3.x without `vlc-win10smtc` plugin | Not exposed via SMTC (existing repo limit); System volume remains available. |
| Non-Windows backend / `--dry-run` | `DemoMediaProvider` simulates 1 session on `TCL TV` with `app_volume` and `can_jump: true`; multi-session/UIA covered by fakes. |

---

## 8. Mockup Requirements (Exact Specs for Phase 2 HTML/CSS Agent)

Use this section verbatim to build an exact-match HTML/CSS mockup without re-scanning the repository.

### 8.1 Viewport & Global Shell
- **Primary phone frame:** `393 × 852` logical px (matches `MediaScreenshotTest.kt` `w393dp-h852dp-xxhdpi`), dark OLED aesthetic, `font-family: Roboto, Inter, "Segoe UI", Arial, sans-serif`, `font-variant-numeric: tabular-nums`.
- **Safe chrome:** subtle status bar (`~35px` optional or `0px` safe area) + **TopStatusBar (`48px` height, `8px` horizontal padding)** + **Touchpad (`flex: 1`, margin `4px 8px 0 8px`, `border-radius: 12px`)** + **QuickControlsDock (`108px` total when visible)**.

### 8.2 Exact Color Tokens (from `Theme.kt`)
| Token | Hex | Usage |
| :--- | :--- | :--- |
| `OledBackground` | `#090B10` | Root background, dock background, segmented control outer track |
| `Pad` | `#0D111A` | Touchpad area, text field background |
| `SlateSurface` | `#11151E` | `WorkPanel` (`MediaSheet`, `KeyboardSheet`), disabled tile fill |
| `PanelSurface` | `#151A24` | `QuickPlaybackControls` floating pill, `VideoControlsPanel` |
| `SlateSurfaceVariant` | `#1A202E` | `ChoiceMenu` selector popover, `Notice` toast |
| `ControlSurface` | `#202735` | Media transport buttons, PC volume buttons, Double click button |
| `ButtonSurface` | `#273145` | `QuickControlsDock` tiles, default `ActionTile` |
| `SlateBorder` | `#30394B` | `1px` borders (`QuickPlaybackControls`, Double click outline), dividers, inactive slider/progress track |
| `Selected` | `#1A3557` | Active segmented control pill, active header button (`Media`), chosen player chip, highlighted selector row |
| `SelectedBorder` | `#385B83` | Active card border |
| `AccentBlue` | `#5CA9FF` | Primary Play/Pause fill, progress fill, active slider track/thumb, panel `Jump` icon/text, `Send` button, input focus border |
| `PressBlue` | `#4898ED` | Pressed primary fill |
| `OnAccent` | `#06162A` | Icon/text on `AccentBlue` |
| `OnSelectedBlue` | `#D6E8FF` | Active segment text/icon, selected `Media` header button |
| `TextPrimary` | `#E6EAF2` | Primary labels, titles, icons |
| `TextSecondary` | `#98A4BC` | Secondary labels, inactive segments, helper text, subtitles |
| `DisabledInk` | `#8390A8` | Disabled slider/button/text foreground |
| `FieldEdge` | `#72839F` | Unfocused input border |
| `HintDot` | `#64D2FF` | `8px` Keyboard hint dot (top-end inset `8px` on dock Keyboard tile) |
| `StatusConnectedColor` | `#4ADE80` | `8px` connected status dot + `"Connected"` text |
| `StatusNoteBlue` | `#8BC4FF` | `"Cursor display"` / `"Current target"` inline status badge text |
| `WarningColor` | `#D8AD65` | Optional subtle warning icon / unlocatable indicator |

### 8.3 Exact Typography Tokens (from `Theme.kt`)
- `Title`: `24px / 32px`, `font-weight: 700`, `letter-spacing: -0.3px` (`"Media"` header)
- `Section`: `17px / 24px`, `font-weight: 600` (Media title `max-lines: 2`)
- `Body` / `Action`: `16px / 22px`, `font-weight: 400` (dock labels, slider labels, menu titles)
- `Compact`: `13px / 18px`, `font-weight: 500` (top bar chips, timestamps, segmented toggle labels `600` when active, `−15s`/`+15s` in Media, button labels)
- `Detail`: `13px / 18px`, `font-weight: 400` (status line, artist, helper notes, selector secondary lines, `−15s`/`+15s` on QuickPlaybackControls)
- `Category`: `12px / 16px`, `font-weight: 600`, uppercase (`"PLAYER"`, `"VOLUME"`)
- Keyboard strip tiny labels: `10px / 12px` (`PC edit`, `Left`, `Right`, `Copy`, `Select all`, `Esc`)

### 8.4 Exact Spacing, Radii, Component Dimensions & Icons
- **TopStatusBar (`48px`):**
  - Left: `8px` `#4ADE80` dot + `"LIVINGROOM-PC"` (`Compact` `#E6EAF2`) above `"Connected"` (`Detail` `#4ADE80`).
  - Right: Displays chip (`DesktopWindows` 20px + `"3"`, `min-width: 48px`, `height: 48px`, `radius: 8px`), Media chip (`PlayCircleOutline` 20px + `"Media"`, `Selected #1A3557` + `OnSelectedBlue #D6E8FF` when open), Settings icon (`Settings` outline 20px, `48 × 48px`).
- **QuickPlaybackControls (floating bottom-left of pad, `left: 8px, bottom: 8px`):**
  - Container: `PanelSurface #151A24`, `1px solid #30394B`, `border-radius: 12px`, `height: 48px` (`min`).
  - Slots (LTR): `−15s` (`48×48`), Play/Pause (`40px` circle `#5CA9FF` with `#06162A` `Pause`/`PlayArrow` 20px centered inside `48×48`), `+15s` (`48×48`), Fullscreen (`Fullscreen`/`FullscreenExit` 20px in `48×48`), **Jump split button**: target crosshair (`PlaybackJumpIcon` SVG: `M20 12a8 8 0 1 1-16 0 8 8 0 1 1 16 0M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0M12 2v3m0 14v3M2 12h3m14 0h3`, 20px, `48×48`) + subtle `1px` vertical `#30394B` divider + upward chevron (`KeyboardArrowUp` 20px, `32–48px` visual/hit — **shown ONLY when `>= 2` eligible sessions**).
  - **Math check at `393px`:** Pad inner width = `393 - 16 = 377px`; available = `361px`. Cluster = `5×48 + 1 + 48 = 289px` (`288px` without divider). Gap `8px` + `2×` compact Double click (`48px`) = `345px ≤ 361px` (fits cleanly in one row! When `< 2` sessions, cluster is `240px`, allowing full `"Double click"` `~112px` -> `360px ≤ 361px`).
- **QuickControlsDock (`108px`):**
  - `#090B10`, padding `4px 8px`, 2 rows × 4 cols, gap `4px`. Each tile: `48px` high, `radius: 8px`, `#273145`, `20px` icon (`ChevronLeft`, `ChevronRight`, `KeyboardArrowUp`, `KeyboardArrowDown`, `VolumeDown`, `VolumeUp`, `VolumeOff`, `Keyboard`) or `Vol −` / `Vol +` / `Mute` labels. Keep main-screen system volume untouched!
- **WorkPanel (`MediaSheet`):**
  - `#11151E`, `border-radius: 16px 16px 0 0`, padding `0 16px 16px 16px`, max-height `74%` (`~630px` on `852px`, leaving `>= 174px` live exposed touchpad above!).
  - **Header (`56px` min):** `"Media"` (`Title`), **Jump split button** (in `#5CA9FF`, crosshair icon + `"Jump"` if space allows or icon-only `48px` + `1px` divider + `KeyboardArrowUp` chevron when `>= 2` sessions; note at `393px` inner width `361px`, `"Media"` `~70px` + `Video` `~88px` + `Close` `48px` leaves `~143px`, so icon-only `48px` + `1px` + `48px` = `97px` fits comfortably without squeezing!), `Video` (`OndemandVideo` 18px + `"Video"` 13px Medium), `Close` (`Close` 20px, `48×48`).
  - **Now Playing:** `"Brave · Playing"` (`Detail #98A4BC`), `"Evening playlist – Lo-fi synthwave live mix"` (`Section` 17/24 SemiBold, `#E6EAF2`), `"Living room"` (`Detail #98A4BC`), progress bar (`4px` high, `#30394B` track, `#5CA9FF` fill, pill radius), `"1:42"` / `"8:56"` (`Compact #98A4BC`).
  - **Transport row:** 5 equal columns (`gap: 6px`), `height: 48px`, `border-radius: 12px` (`14px` on Play/Pause). `[Prev (flat, #98A4BC), −15s (#202735), Pause (#5CA9FF / #06162A), +15s (#202735), Next (flat, #98A4BC)]`.
  - **Divider:** `1px solid #30394B`, vertical margin `4px`.
  - **PLAYER section:** `"PLAYER"` uppercase (`Category #98A4BC`) + wrapping chips (`Auto`, `Brave`, `Spotify`, `48px` high, `radius: 8px`, active `#1A3557`). Helper: `"Follows playback on the cursor’s display when available."`
  - **Divider:** `1px solid #30394B`.
  - **VOLUME section (NEW):**
    - Row: `"VOLUME"` uppercase (`Category #98A4BC`) on left + **compact segmented toggle** on right (track `#090B10`, padding `3px`, `border-radius: 10px`, gap `3px`; two equal segments `"System"` / `"Active Media"`, `height: 40px` visual inside `48px` touch row / `min-height: 48px` matching `ModeSegment`, `radius: 8px`, active `#1A3557` + `#D6E8FF` SemiBold, inactive transparent + `#98A4BC` Medium).
    - System mode body: 3 equal tiles (`gap: 6px`, `height: 48px`, `#202735`, `radius: 12px`): `Vol −`, `Mute`, `Vol +`.
    - Active Media available body: row `"Brave volume"` (`Body #E6EAF2`) + `"42%"` (`Body #5CA9FF`), `Slider` (`4px` track `#30394B`/`#5CA9FF`, `14px` `#5CA9FF` circle thumb, `48px` touch height), helper `"Changes all audio from Brave on the current output."`.
    - Active Media unavailable body: row `"VLC volume"` (`Body #8390A8`) + `"—"` (`Body #8390A8`), disabled `Slider` (`4px` track `#30394B`, `14px` `#8390A8` circle thumb), reason `"Per-app volume unavailable for VLC (no active audio stream on default output)."`, explicit fallback button `"Switch to System volume"` (`#202735`, `border: 1px solid #30394B`, `radius: 12px`, `height: 48px`, `#5CA9FF` label).
- **Jump Target Selector Popover (`ChoiceMenu`):**
  - Anchored upward directly above the chevron button (in State 2, show anchored above `QuickPlaybackControls`'s chevron with a dim callout showing it works identically in `MediaSheet`'s header).
  - Container: `#1A202E`, `border: 1px solid #30394B`, `border-radius: 12px`, width `320px` (`max: screenWidth - 32px`), vertical padding `8px`.
  - Header: `"Jump to media session"` (`Section` 17px SemiBold) + `"Moves cursor to its display and focuses the window."` (`Detail` 12–13px `#98A4BC`).
  - Rows (`min-height: 64px`, `padding: 10px 16px`, subtle hover/highlight `#1A3557` for the current target row):
    - Line 1: `"Brave · Playing"` (`Action` `#E6EAF2`) + right-aligned pill `"Current target"` / `"Cursor"` (`11px`, `#8BC4FF` on `#1A3557`, `radius: 6px`).
    - Line 2: `"Evening playlist – Lo-fi synthwave"` (`Detail #98A4BC`, ellipsis 1 line).
    - Line 3: monitor icon (`14px`) + `"TCL TV"` (`Detail #A9B6CA`) — use the same display name for 2 rows to showcase **same-display disambiguation**!
- **KeyboardSheet (State 5):**
  - `#11151E`, `top-radius: 16px`, padding `10px 12px`, gap `8px`.
  - Header: `Smart | Live` segmented toggle (`#090B10` track, `#1A3557` active `Smart`, `#D6E8FF`), `Auto Enter` checked box (`#5CA9FF`), `Close` icon.
  - Divider `#30394B`.
  - Shortcut strip (6 equal slots): `PC edit`, `Left`, `Right`, `Copy`, `Select all`, `Esc` (`20px` icon over `10px` label).
  - Input row: `OutlinedTextField` (`#0D111A`, `1.5px solid #5CA9FF`, `radius: 10px`, `"Type or dictate..."`) + `Send` button (`48×48`, `#5CA9FF`, `#06162A` Send icon, `radius: 12px`).
  - Hint: info icon + `"Send text and press Enter on PC"` (`11px #98A4BC`).
  - Native IME approximation block below (clearly labeled illustrative Gboard placeholder, ~`260px` high).

### 8.5 Five Required Mockup States (`393 × 852` each)
1. **State 1 — Touchpad · Jump Split Button (`>= 2` eligible sessions):** Main screen showing `QuickPlaybackControls` with `−15s`, `Pause`, `+15s`, `Fullscreen`, **split `Jump | ^`**, compact `2×` Double click button on the right, and untouched `QuickControlsDock` (`Vol −`, `Vol +`, `Mute`, `Keyboard`). Include a small inset/callout or companion mini-strip showing the `< 2` sessions state (chevron hidden, full `"Double click"` visible).
2. **State 2 — Media Jump Target Selector Open:** Upward popover anchored to the `^` chevron above `QuickPlaybackControls` showing **3 sessions across 2 displays**, explicitly demonstrating two distinguishable sessions on the **same display**:
   - `Brave · Playing` — `"Evening playlist"` — `TCL TV` — **`Current target`** (highlighted `#1A3557` row, `Cursor display`)
   - `Spotify · Paused` — `"Focus mix"` — `TCL TV` *(second session on the same display!)*
   - `Chrome · Playing` — `"Architecture walkthrough"` — `Main` *(plus subtle note for unlocatable session row example: `"Window not located"` in muted/warning style, e.g., optional 4th row `VLC · Paused — "Movie.mkv" — Window not located`)*
3. **State 3 — Media Panel · Active Media Volume (Available):** Open `MediaSheet` over exposed live touchpad (`>= 174px` visible above panel). Header shows `Media`, icon-only split `Jump | ^`, `Video`, `Close`. `PLAYER` chips show `Auto` (selected), `Brave`, `Spotify`. `VOLUME` section shows `System | Active Media` segmented control with **`Active Media`** selected, `"Brave volume"` **`42%`** slider, and `"Changes all audio from Brave on the current output."`.
4. **State 4 — Media Panel · Active Media Volume (Unavailable & System Fallback):** Open `MediaSheet` with 1 session (`VLC · Paused`, so **Jump chevron is hidden** in the header!). `VOLUME` section keeps **`Active Media`** selected, renders disabled `"VLC volume"` **`—`** slider in `#8390A8`, reason `"Per-app volume unavailable for VLC (no active audio stream on default output)."`, and explicit **`Switch to System volume`** fallback button.
5. **State 5 — Smart Keyboard Coordination (Media Auto-Closed -> Keyboard Open):** Exposed live touchpad visible above `KeyboardSheet` (with a faint tap ripple indicator showing where the user tapped a PC text field while Media was open). `MediaSheet` has automatically closed and `KeyboardSheet` (Smart mode) is open above the illustrative native IME, plus a subtle non-intrusive annotation outside the phone frame (or tiny mockup caption) noting: *"Closing or unfocusing the keyboard restores Brave's Media panel automatically while the session remains available."*
