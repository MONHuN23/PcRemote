# Media Session Control (`docs/backend/media.md`)

> **Goal:** from the phone, pause/play, jump -15 s / +15 s and skip a video that plays in a browser tab on
> the PC, without fullscreen, without focusing its window and without sending keystrokes.
> **Files:** `backend/src/pcremote/media.py`, `backend/src/pcremote/win32_media.py`;
> wire: `CONTEXT.md` §6.4 item 10 (`media_session`) and §6.5 item 5 (`media_state`).

---

## 1. How It Works

Windows keeps a list of **media sessions** (System Media Transport Controls, the list the volume/media
flyout shows). Every app that plays media registers one: Chrome, Edge, Firefox, Spotify, VLC, Media Player...

* A browser is **one** session that follows the tab whose media played **most recently** (Chrome:
  `content/browser/media/system_media_controls`; Edge is Chromium; Firefox since 125 also reports the
  timeline and accepts seeking). Several tabs with videos therefore do not confuse it: the browser hands
  Windows the last one started, which is also the one its own media button controls.
* `win32_media.WinRtMediaProvider` reads that list with WinRT
  `GlobalSystemMediaTransportControlsSessionManager` (PyWinRT) and asks the app to
  `TryTogglePlayPause` / `TryPlay` / `TryPause` / `TrySkipNext` / `TrySkipPrevious` /
  `TryChangePlaybackPosition`. The app does the work itself (for YouTube: the page's Media Session
  handlers), so the window keeps its size and focus stays where it is.
* **±15 s:** WinRT has no relative seek. The provider takes the timeline's `Position`, adds the time played
  since `LastUpdatedTime` (apps only report the position on changes), adds the offset, clamps to
  `[MinSeekTime, MaxSeekTime]` (else `[StartTime, EndTime]`) and calls `TryChangePlaybackPosition`.
* A session without a timeline (live streams, some players) reports `can_seek: false`; the phone disables
  -15/+15 and says why. No keystroke fallback is sent, because a key would go to whatever window has focus.

## 2. Which Session Gets the Command (`pick_target`)

1. A session pinned in Media takes priority while it exists. If an explicit playback ID disappears before dispatch, the command returns `no_session`. The refreshed snapshot can show another player without operating it.
2. In automatic mode, prefer playing or paused sessions on the cursor’s monitor.
3. If none match, consider all playing and paused sessions across displays.
4. Within the chosen group, prefer playing sessions, breaking ties with Windows’ current session and then list order.

With multiple sources, Android includes `follow_cursor: true` in automatic commands so Windows checks the cursor again after the last poll. A single player remains controllable across displays. The app volume slider follows the same selection. System volume remains global.

### Jump to Media

Jump uses an exact ID unless the phone requests cursor following. In that case a local eligible player wins, then the supplied ID. A missing fallback or timed-out lookup returns `jump_failed`. Each resolved Jump carries its own local window handle through the display lookup, even for two videos from the same browser. Only the result goes to the phone. The worker rechecks ownership and expiry before activation, tab changes and subsequent page focus. A Windows call already dispatched may finish.

The crosshair button in the quick bar and Media jumps to the automatic target. The arrow beside it opens a list of players and browser tabs. For a player, Windows checks the selected session again, then centers the pointer on its display. Jump keeps a lock on that display and releases a lock elsewhere. It then restores the player's window if it is minimized, brings it to the front and, for a browser, can switch to the tab that plays. Playback and explicit session selection stay unchanged.

The crosshair remains visible during playback and pause. If Windows cannot locate the chosen source, tapping it explains how to make the player visible. Browser matching first looks for a unique window showing the media title, then for a unique tab with it (UI Automation, only on an explicit Jump). Standalone players need one window matching the app, or one whose caption contains the title. If several windows or tabs match, or the tab search was cut short by its time limit, Jump does not guess. Edge adds "and 3 more pages" (translated) to its caption; that form is accepted when no window matches exactly.

A window that does not respond is never activated (`IsHungAppWindow`), and windows are restored with `ShowWindowAsync`, because waiting for a hung program would block the only media thread. The phone then shows the `focus_denied` hint.

For a playing session of a Chromium browser, Jump first looks through the tabs of its windows (below) and shows the tab that has the session's title. If several tabs have it, or none, the one that makes sound decides. If that is not clear either, the older matching above is used.

### Jump to a browser tab with sound (M7.9)

A browser has one media session, so the session list can't tell two playing videos apart. The tab strip can: Chromium adds "Audio playing" (translated) to the accessible name of a tab with sound.

* `browser_tabs.py` is the part without Windows: `parse_tab_name` (English, Hungarian and German markers; with other languages the speaker icon decides), `sounding_tabs`, `refind` and `tab_of_session`. `win32_tab_list.py` reads the windows of Brave, Chrome, Edge, Vivaldi and Opera with UI Automation. The list never looks inside web pages.
* Opening Jump requests `list_tabs`. While the phone app is in the foreground, a change in players, titles or observed video fullscreen state also requests a scan. Automatic scans remain at least 10 s apart. A manual scan satisfies a pending identical refresh. The limits are 0.8 s per window and 2 s total. Only tabs with sound are sent. Names of silent tabs stay on the PC and out of the log.
* A minimized or fullscreen window can hide its tab strip. The window's root view can still identify the visible tab. An unmatched playing browser or a fullscreen window with no strip makes the scan incomplete. The [Brave reproduction](../post-ux-validation.md#brave-fullscreen) showed one Windows session and two audible tabs before fullscreen. A hidden background tab has no reliable Jump target. Exit fullscreen and reopen Jump to request a fresh list.
* `jump_tab` finds the tab again by its runtime id, else by an unambiguous title, and refuses to guess. Order: select the tab, move the pointer (lock rules as above), bring the window forward, focus the page, then the [fullscreen steps](#fullscreen-in-any-web-player-m710) if asked for. A phone that is replaced meanwhile stops the rest.
* The page gets the focus for two reasons: F would otherwise go to the address bar, and the browser moves its media session to that tab, so ±15 s and pause act on it.

### Targeted fullscreen

Multiple sources automatically enable targeted fullscreen on supported PCs. With one source the phone can opt in to targeting **Toggle fullscreen** and **Exit fullscreen** at the selected media session. `win32_video.py` matches the session title to a visible, non-minimized window belonging to the reported browser. The video tab needs to be selected in that window. The resolver runs on the media worker. Activation uses the same focus fallbacks as Jump and can take about half a second, so it must not run on the event loop. The server verifies that the phone still owns the session and that Windows foregrounded the matched window before it presses anything. A missing match, duplicate match or refused activation returns a status for the phone to show. The window stays on its current display.

`jump` with `fullscreen: true` (M7.11) runs the same steps for the player that was just jumped to (`PcRemoteServer._fullscreen_session`). It presses nothing if the window is already fullscreen. If the jump had to show another tab, the caption can be late, so an unmatched window is looked up once more.

A site can tell Windows another title than the page's (Videa does), so no caption matches. For an explicit fullscreen command only, the visible tab with sound is then used, if there is exactly one.

### Fullscreen in any web player (M7.10)

PcRemote looks inside a web page only after a fullscreen tap, never while polling. Nothing read there is logged or sent to the phone. There are no rules for single sites.

| Module | Job |
| :--- | :--- |
| `fullscreen_button.py` | Pure rules: which elements are a fullscreen button, where the player is, which embedded page it is in |
| `win32_page.py` | The search below the visible page (one cached UI Automation call), the press, the focus of a frame |
| `fullscreen_flow.py` | The order of the steps, the waits and the stop rules |

1. Already fullscreen: press nothing. (The quick button sends Esc instead.)
2. Press the player's button, at most two different ones for one tap.
3. No button: move the pointer onto the player, wait 0.25 s for its controls and look again. Not with a mouse button held or if the cursor lock excludes the player. After the quick button the pointer goes back, unless it was moved meanwhile.
4. Send F to the player's embedded page, then to the main page. Never into a text field.

Every step needs the window in front with the same caption and the same phone, and is checked with `is_fullscreen`. A press that opens an ad ends the flow, and a second tap usually works. The limit is 6 s. The permission is asked again on the worker right before each press, so a late worker presses nothing. Firefox keeps the plain F.

`is_fullscreen` also accepts a window 1 px shorter than its display: Brave does that while another window on that display is active.

Known limits: a button that UI Automation can't see (`aria-hidden`, `visibility: hidden`, a canvas) on a site without an F shortcut fails. A site may also forbid fullscreen for an embedded player.

Media snapshots can report `video_fullscreen` for their target. The backend checks the matched window's frame and its bounds against that window's own display. A read performs no activation. If the window cannot be matched or measured, the snapshot omits fullscreen state. [Chromium fullscreen window behavior](https://chromium.googlesource.com/chromium/src/+/lkgr/ui/views/win/fullscreen_handler.cc)

## 3. Threads, Timeouts, Failure Handling (`MediaController`)

* All provider calls run on **one worker thread** (`pcremote-media`); WinRT objects are created there
  (MTA apartment). The provider is created in the background at server start (`warm_up()`).
  COM's multithreaded apartment stays for the life of the program (`CoIncrementMTAUsage`): PyWinRT keeps its
  class factories, and the provider of the next server start could otherwise call into a DLL that Windows has
  already unloaded. Without this the full test suite crashed on Windows every time.
* Each WinRT async call is waited for with `IAsyncOperation.wait(1.5 s)` and cancelled after; the whole
  request is bounded by `asyncio.wait_for(4 s)`. The server handles `media_session` in a background task,
  so a hung app never delays `move`/`click` frames.
* A `query` arriving while one is still running is dropped (no reply); more than 8 queued requests are dropped.
* Seek taps for the same player that arrive while an earlier seek is still waiting are added to it (limit ±86400 s)
  and get no reply of their own. Another command in between ends the merging, so the order is kept. The 0.35 s pause
  between seeks stays: players report the new position late, and the next offset would start from the old one.
* If a command was carried out but re-reading the state took too long, the reply is `ok`. A timeout reply keeps
  the last known session list.
* Each turn has its own pending seeks and cached volume target. Handover and disconnect invalidate queued
  playback and app volume writes. The worker checks ownership after player lookup and drops playback if
  the request timed out or was cancelled during lookup. A native command already issued can still finish.
* An app that does not give its title within 1.5 s stays listed and controllable without a title, and is asked again
  after 30 s.
* Volume slider steps within 1 s for the same player reuse the last look-up. Process names are cached for 5 s, and
  one request shares one window list per player.
* Provider start failure (WinRT missing, service unavailable): `available: false`, retried at most every
  30 s. Any error during a request: reply `result: "failed"`, the provider is recreated on the next request.
* After a command the controller waits 0.35 s and re-reads the sessions, so the reply shows the new state.

## 4. Configuration and Dependencies

* `config.json` key `media_control_enabled` (default `true`); CLI `--no-media-control`.
* `--dry-run` serves `DemoMediaProvider`: one fake 10-minute "Demo video" whose position, play state and
  episode change with the commands, so the phone UI can be tried without Windows. `DemoBrowserTabs` adds two
  browser windows with three videos.
* Non-Windows without `--dry-run`: no provider, replies say `available: false`.
* Optional extra `[media]` (Windows only): `winrt-runtime` 4.x, `winrt-Windows.Foundation`,
  `winrt-Windows.Foundation.Collections`, `winrt-Windows.Media`, `winrt-Windows.Media.Control`,
  `winrt-Windows.Storage.Streams`. PyWinRT ships a PyInstaller hook (`winrt.__pyinstaller`) that collects the
  projection tables, so the exe build only needs `pip install ".[gui,media]"`. Without the extra, the log
  says `media session control unavailable: ... (install the media extra ...)`.

## 5. Public Surface

| Name | Where | Purpose |
| :--- | :--- | :--- |
| `MediaSessionMessage(action, session=None, offset=0.0, tab=None, fullscreen=False)` | `protocol.py` | Parsed client request |
| `MediaSession(...)`, `MediaStateMessage(available, sessions, target, result)` | `protocol.py` | Reply data |
| `MediaProvider` (Protocol: `sessions()`, `control(id, action, offset)`, `close()`) | `media.py` | Blocking OS seam |
| `BrowserTab(...)`, `MediaTabsMessage(available, tabs, complete)` | `protocol.py` | Reply to `list_tabs` |
| `BrowserTabs` (Protocol: `apps`, `scan()`, `select(tab)`, `monitor(hwnd)`, `activate(hwnd)`, `focus_page(hwnd)`, `video_window(tab)`, `press_fullscreen(hwnd, skip, allowed)`, `player_area(hwnd)`, `focus_player(hwnd)`) | `browser_tabs.py` | Blocking OS seam for tabs |
| `Win32BrowserTabs` / `DemoBrowserTabs` | `win32_tab_list.py` / `browser_tabs.py` | Windows / `--dry-run` tabs |
| `MediaController(provider_factory, *, tabs, timeout, settle_delay, retry_after)` | `media.py` | `await handle(msg)`, `list_tabs()`, `select_tab(id)`, `activate_tab(jump)`, `on_page(step, *args)`, `warm_up()`, `close()` |
| `enter_fullscreen(window, steps)` | `fullscreen_flow.py` | The fullscreen steps; `PageSteps` is what they need from the server |
| `pick_target`, `order_sessions`, `extrapolate_position`, `seek_target`, `friendly_app_name` | `media.py` | Pure helpers |
| `DemoMediaProvider` | `media.py` | `--dry-run` session |
| `WinRtMediaProvider` | `win32_media.py` | Windows implementation |
| `build_media_controller(cfg)` | `__main__.py` | Picks demo / WinRT / none |
| `PcRemoteServer(..., media=MediaController)` | `server.py` | Default: unavailable controller |

## App mixer

`MediaController.set_app_volume` resolves the exact playing or paused session on its existing MTA worker. `MediaProvider.app_volume(session, value=None)` reads or writes a percentage. `win32_audio.py` uses Core Audio via ctypes, with no additional dependencies. It matches packaged process AppUserModelIDs or known executable names, including browser aliases and duplicate SMTC IDs. It reads the highest active matching level and sets every active match on the default multimedia endpoint. Browser tabs and profiles sharing the executable share this control. Separate output devices, inaccessible processes and inactive streams may have no slider. System volume and mute are independent.

`MediaProvider.app_levels(session)` reads both fields for a snapshot in a single traversal. It prefers the highest readable unmuted level, falling back to muted streams. Mute is true if all matched streams are muted. A failed level read can still yield mute state. No matching active streams yields two unknowns.

`MediaProvider.app_muted(session, muted=None)` reads or sets the mute of the same mixer entries. The level is readable while muted and setting it does not unmute. `system_muted()` reads the default multimedia endpoint. Both return `None` when unknown.

## 6. Known Limits

* Only what Windows' media sessions offer: a site that registers no Media Session handlers may allow
  play/pause but not seek or next. Chrome's single session means the "most recently played" tab is the one
  controlled; jump to another tab from the phone's Jump list to control that one.
* The Jump list finds only tabs with sound. Paused videos and videos muted in their own player are not listed,
  except the one that owns the browser's session. Firefox is not supported.
* Positions are as precise as the app reports them (typically within a second).
* Verified on Linux with fakes and in Windows CI (session list; best-effort real Edge/Chrome tab test).
  Real-world behaviour per site/browser still needs checking on the user's PC.
