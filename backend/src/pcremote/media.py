"""Media-session control (play/pause, +/-15 s, next/previous) without touching the window.

Windows keeps a list of "media sessions" (System Media Transport Controls): each
browser, Spotify, VLC, ... registers one. A browser has ONE session that follows
the tab whose media played most recently, so the phone can control a video in a
background tab without fullscreen, focus changes or keystrokes. The Windows
side lives in ``win32_media.py``; this module holds the OS-independent parts:

* the ``MediaProvider`` seam (blocking calls, run on one worker thread),
* pure helpers (target choice, seek maths, app names) unit-tested on Linux,
* ``DemoMediaProvider`` for ``--dry-run``,
* ``MediaController``: the asyncio facade the server uses, with timeouts so a
  hung app can never stall the input loop.
"""
from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Awaitable, Callable, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, replace
from datetime import UTC, datetime
from threading import Event, Lock
from typing import Any, Protocol

from .browser_tabs import (
    BrowserTabs,
    RawTab,
    TabJump,
    parse_tab_name,
    sounding_tabs,
    tab_of_session,
    tab_title_matches,
)
from .protocol import (
    FULLSCREEN_ACTIONS,
    MAX_SEEK_OFFSET_S,
    BrowserTab,
    MediaSession,
    MediaSessionMessage,
    MediaStateMessage,
    MediaTabsMessage,
)


@dataclass(frozen=True)
class JumpPlan:
    """Resolved jump destination returned by the media worker before warping cursor."""

    session: MediaSession
    center: tuple[int, int]
    hwnd: int | None = None
    is_browser: bool = False
    active_tab_matched: bool = False
    browser_windows: tuple[int, ...] = ()

log = logging.getLogger("pcremote.media")

CALL_TIMEOUT_S = 4.0  # whole request (list + command + re-list) on the worker thread
SETTLE_DELAY_S = 0.35  # let the player apply a command before reading its new state
VOLUME_TARGET_S = 1.0  # slider steps within this time go to the same app without a new look-up
RETRY_UNAVAILABLE_S = 30.0  # how often to retry a provider that failed to start
MAX_TAB_TITLE = 200
MAX_TAB_LISTS = 4  # phones whose last list of tabs is remembered
MAX_PENDING = 8  # requests queued behind a slow app; more are dropped

# Actions and the capability each one needs.
_NEEDS: dict[str, str] = {
    "play_pause": "can_play_pause", "play": "can_play_pause", "pause": "can_play_pause",
    "next": "can_next", "previous": "can_previous", "seek": "can_seek",
}

# Friendly names for common AppUserModelIDs / exe names (lower-case keys).
_KNOWN_APPS: dict[str, str] = {
    "chrome": "Chrome", "chromehtml": "Chrome", "msedge": "Edge", "msedgehtm": "Edge", "firefox": "Firefox",
    "308046b0af4a39cb": "Firefox", "6f193ccc56814779": "Firefox",  # Firefox installs
    "opera": "Opera", "brave": "Brave", "bravehtml": "Brave", "vivaldi": "Vivaldi", "spotify": "Spotify",
    "vlc": "VLC", "zunevideo": "Movies & TV", "zunemusic": "Media Player",
}


class MediaProvider(Protocol):
    """Blocking access to the OS media sessions (always called from one thread)."""

    def sessions(self) -> list[MediaSession]: ...

    def app_levels(self, session: MediaSession) -> tuple[int | None, bool | None]: ...

    def app_volume(self, session: MediaSession, value: int | None = None) -> int | None: ...

    def app_muted(self, session: MediaSession, muted: bool | None = None) -> bool | None: ...

    def system_muted(self) -> bool | None: ...

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        """Send ``action`` to a session from the last ``sessions()``; True if accepted."""

    def close(self) -> None: ...


class VideoWindow(Protocol):
    """A matched video window. These calls use only its top-level Win32 handle."""

    @property
    def page(self) -> int | None:
        """Window handle for the page steps of ``BrowserTabs``; None = not a browser it knows."""

    def activate(self) -> bool: ...

    def is_foreground(self) -> bool: ...

    def fullscreen_state(self) -> bool | None: ...


def fullscreen_reply(result: str) -> MediaStateMessage:
    return MediaStateMessage(available=True, result=f"fullscreen_{result}")


# ---- pure helpers -------------------------------------------------------------

def friendly_app_name(app_id: str) -> str:
    """``chrome.exe`` -> ``Chrome``; ``SpotifyAB.SpotifyMusic_x!Spotify`` -> ``Spotify``."""
    raw = (app_id or "").strip()
    if not raw:
        return "Unknown app"
    name = raw.split("!")[-1].replace("\\", "/").split("/")[-1]
    if name.lower().endswith(".exe"):
        name = name[:-4]
    for token in name.lower().split(".") + raw.lower().replace("!", ".").split("."):
        label = _KNOWN_APPS.get(token.split("_")[0])
        if label is not None:
            return label
    return name or raw


def pick_target(sessions: Sequence[MediaSession], requested: str | None) -> MediaSession | None:
    """Which session a command goes to.

    An explicit choice wins. Prefer local playing/paused sessions, then
    all playing/paused sessions. Within that group prefer the only
    playing session; with several playing, Windows' current one (what the
    keyboard media keys control); else any playing one; else the current one;
    else the first.
    """
    if requested:
        for s in sessions:
            if s.id == requested:
                return s
    active = [s for s in sessions if s.status in ("playing", "paused")]
    local = [s for s in active if s.under_cursor]
    sessions = local or active or sessions
    playing = [s for s in sessions if s.status == "playing"]
    if len(playing) == 1:
        return playing[0]
    current = next((s for s in sessions if s.current), None)
    if playing:
        return current if current is not None and current.status == "playing" else playing[0]
    return current or (sessions[0] if sessions else None)


def order_sessions(sessions: Sequence[MediaSession]) -> list[MediaSession]:
    """Playing first, then Windows' current one; otherwise keep the OS order."""
    return sorted(sessions, key=lambda s: (s.status != "playing", not s.current))


def extrapolate_position(
    position: float,
    last_updated: datetime | None,
    now: datetime,
    *,
    playing: bool,
    rate: float = 1.0,
    duration: float | None = None,
) -> float:
    """Apps report the position only on changes; add the time played since then."""
    pos = position
    if playing and last_updated is not None and last_updated.year >= 2000:
        if last_updated.tzinfo is None:
            last_updated = last_updated.replace(tzinfo=UTC)
        elapsed = (now - last_updated).total_seconds()
        if 0 < elapsed < 24 * 3600:
            pos += elapsed * (rate if rate > 0 else 1.0)
    if duration is not None and duration > 0:
        pos = min(pos, duration)
    return max(0.0, pos)


def seek_target(position: float, offset: float, lo: float, hi: float) -> float:
    """``position + offset`` kept inside the seekable range [lo, hi] (hi <= lo: no upper bound)."""
    target = position + offset
    if hi > lo:
        target = min(target, hi)
    return max(lo, target)


# ---- dry-run provider ------------------------------------------------------------

class DemoMediaProvider:
    """A fake 10-minute "video" so the phone UI can be tried with ``--dry-run``."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._volume = 55
        self._muted = False
        self._episode = 1
        self._duration = 600.0
        self._pos = 42.0
        self._playing = True
        self._since = clock()

    def app_levels(self, session: MediaSession) -> tuple[int | None, bool | None]:
        return self._volume, self._muted

    def app_volume(self, session: MediaSession, value: int | None = None) -> int | None:
        if value is not None:
            self._volume = value
        return self._volume

    def app_muted(self, session: MediaSession, muted: bool | None = None) -> bool | None:
        if muted is not None:
            self._muted = muted
        return self._muted

    def system_muted(self) -> bool | None:
        return False  # the dry run doesn't touch the PC's sound

    def _position(self) -> float:
        if self._playing:
            return min(self._duration, self._pos + self._clock() - self._since)
        return self._pos

    def _set(self, pos: float, playing: bool) -> None:
        self._pos = max(0.0, min(self._duration, pos))
        self._playing = playing
        self._since = self._clock()

    def sessions(self) -> list[MediaSession]:
        return [MediaSession(
            id="pcremote.demo", app="PcRemote demo", title=f"Demo video {self._episode}",
            artist="Dry run (nothing is really playing)",
            status="playing" if self._playing else "paused",
            position=self._position(), duration=self._duration,
            monitor_center=(4480, 1080),  # dry-run TV
            can_play_pause=True, can_seek=True, can_next=True,
            can_previous=self._episode > 1, current=True,
        )]

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        if session_id != "pcremote.demo":
            return False
        pos = self._position()
        if action == "play_pause":
            self._set(pos, not self._playing)
        elif action in ("play", "pause"):
            self._set(pos, action == "play")
        elif action == "seek":
            self._set(seek_target(pos, offset, 0.0, self._duration), self._playing)
        elif action in ("next", "previous"):
            self._episode = max(1, self._episode + (1 if action == "next" else -1))
            self._set(0.0, True)
        else:
            return False
        log.info("demo media: %s%s", action, f" {offset:+g}s" if action == "seek" else "")
        return True

    def close(self) -> None:
        pass


# ---- asyncio facade ------------------------------------------------------------------

class MediaController:
    """Runs provider calls on one worker thread and turns them into ``media_state`` replies.

    ``provider_factory`` is called on the worker thread (WinRT/COM objects stay
    on the thread that made them). ``None`` means media control is unavailable
    (not Windows, disabled, or the WinRT packages are missing): every request
    then answers ``available: false``.
    """

    def __init__(
        self,
        provider_factory: Callable[[], MediaProvider] | None,
        *,
        timeout: float = CALL_TIMEOUT_S,
        settle_delay: float = SETTLE_DELAY_S,
        retry_after: float = RETRY_UNAVAILABLE_S,
        clock: Callable[[], float] = time.monotonic,
        locate: Callable[[MediaSession], MediaSession] | None = None,
        find_video_window: Callable[[MediaSession], VideoWindow | None] | None = None,
        find_jump_target: Callable[[MediaSession], Any | None] | None = None,
        find_browser_windows: Callable[[MediaSession], list[int]] | None = None,
        window_activator: Callable[[int], bool] | None = None,
        tab_activator: Callable[[Sequence[int], str], int | None] | None = None,
        window_monitor_center: Callable[[int], tuple[int, int] | None] | None = None,
        tabs: BrowserTabs | None = None,
    ) -> None:
        self._locate = locate
        self._factory = provider_factory
        self._timeout = timeout
        self._settle = settle_delay
        self._retry_after = retry_after
        self._clock = clock
        self._find_video_window = find_video_window
        self._find_jump_target = find_jump_target
        self._find_browser_windows = find_browser_windows
        self._window_activator = window_activator
        self._tab_activator = tab_activator
        self._window_monitor_center = window_monitor_center
        self._preactivated_jump: tuple[str, int, str] | None = None  # session, hwnd, jump_detail
        self._tabs = tabs
        self._tab_scans = 0
        self._listed: dict[str, dict[str, RawTab]] = {}  # ids of each phone's last list only
        self._list_busy = False
        self._provider: MediaProvider | None = None
        self._failed_at: float | None = None
        self._query_busy = False
        self._fullscreen_busy = False
        # Seeks that have not started yet: (session, follow_cursor) -> [total offset].
        self._seeks: dict[tuple[str | None, bool], list[float]] = {}
        self._seek_lock = Lock()
        self._sent: tuple[MediaSessionMessage, bool] | None = None  # last command, accepted?
        self._last_state: MediaStateMessage | None = None
        self._owner = object()  # Identifies one period of control, without retaining a connection.
        self._volume_target: tuple[tuple[object, str, bool], MediaSession, float] | None = None
        self._pending = 0
        self._executor: ThreadPoolExecutor | None = None
        if provider_factory is not None:
            self._executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="pcremote-media")

    @property
    def enabled(self) -> bool:
        return self._executor is not None

    def change_owner(self) -> None:
        """Invalidate outstanding commands before a replacement phone can add a seek."""
        self._owner = object()
        with self._seek_lock:
            self._seeks.clear()

    def _sessions(self, provider: MediaProvider) -> list[MediaSession]:
        sessions = provider.sessions()
        if self._locate:
            for index, session in enumerate(sessions):
                if session.status in ("playing", "paused"):
                    try:
                        sessions[index] = self._locate(session)
                    except Exception:
                        log.debug("Media monitor unavailable", exc_info=True)
        return [replace(s, can_jump=True) if s.monitor_center is not None else s for s in sessions]

    async def set_app_volume(
        self, session_id: str, value: int, follow_cursor: bool = False, muted: bool | None = None,
    ) -> None:
        owner = self._owner

        def write(provider: MediaProvider, target: MediaSession) -> None:
            if owner is not self._owner:
                return
            provider.app_volume(target, value)
            if muted is not None and owner is self._owner:
                provider.app_muted(target, muted)

        def apply() -> None:
            if owner is not self._owner:
                return
            provider = self._ensure_provider()
            if provider is not None:
                key = (owner, session_id, follow_cursor)
                cached = self._volume_target
                if cached is not None and cached[0] == key and self._clock() < cached[2]:
                    write(provider, cached[1])
                    return
                sessions = self._sessions(provider) if follow_cursor else provider.sessions()
                target = pick_target(sessions, None if follow_cursor else session_id)
                if target and (follow_cursor or target.id == session_id) and target.status in ("playing", "paused"):
                    write(provider, target)
                    self._volume_target = (key, target, self._clock() + VOLUME_TARGET_S)

        if self._executor is not None:
            await asyncio.get_running_loop().run_in_executor(self._executor, apply)

    def warm_up(self) -> None:
        """Connect to the OS media service in the background, so the first request is quick."""
        if self._executor is not None:
            self._executor.submit(self._ensure_provider)

    async def handle(
        self,
        msg: MediaSessionMessage,
        *,
        apply_fullscreen: Callable[[VideoWindow], Awaitable[str]] | None = None,
    ) -> MediaStateMessage | None:
        """Run one request.

        None when there is nothing to say: a query is already running, the queue is
        full, or this seek was added to one that is still waiting (whose reply covers it).
        """
        fullscreen = msg.action in FULLSCREEN_ACTIONS
        if fullscreen and (self._executor is None or self._find_video_window is None or apply_fullscreen is None):
            return fullscreen_reply("unavailable")
        if self._executor is None:
            return MediaStateMessage(available=False, result=None if msg.action == "query" else "unavailable")
        if msg.action == "seek" and self._join_waiting_seek(msg):
            return None
        if self._pending >= MAX_PENDING or (msg.action == "query" and self._query_busy) or (fullscreen and self._fullscreen_busy):
            return fullscreen_reply("busy") if fullscreen else None
        seek = self._open_seek(msg)
        if msg.action == "query":
            self._query_busy = True
        if fullscreen:
            self._fullscreen_busy = True
        self._pending += 1
        loop = asyncio.get_running_loop()
        owner = self._owner
        expired = Event()

        def valid() -> bool:
            return owner is self._owner and not expired.is_set()

        try:
            fut = loop.run_in_executor(self._executor, self._work, msg, seek, valid)
            reply = await asyncio.wait_for(fut, self._timeout)
            if isinstance(reply, MediaStateMessage):
                return reply
            assert apply_fullscreen is not None
            return fullscreen_reply(await apply_fullscreen(reply))
        except TimeoutError:
            log.warning("media %s timed out (an app is not responding)", msg.action)
            if fullscreen:
                return fullscreen_reply("failed")
            sent = self._sent
            done = sent is not None and sent[0] is msg and sent[1]  # only the re-read was too slow
            # Keep the last known players on the phone instead of emptying its media card.
            return replace(self._last_state or MediaStateMessage(available=True),
                           result="ok" if done else "failed")
        except RuntimeError:  # executor shut down while the server stops
            return fullscreen_reply("unavailable") if fullscreen else MediaStateMessage(available=False, result="unavailable")
        finally:
            expired.set()  # wait_for cannot cancel a lookup already running on the worker
            self._pending -= 1
            if seek is not None:
                self._take_seek(msg, seek)  # cancelled before it started: leave nothing behind
            if msg.action == "query":
                self._query_busy = False
            if fullscreen:
                self._fullscreen_busy = False

    # -- merging seek taps --------------------------------------------------------

    def _join_waiting_seek(self, msg: MediaSessionMessage) -> bool:
        with self._seek_lock:
            waiting = self._seeks.get((msg.session, msg.follow_cursor))
            if waiting is None:
                return False
            waiting[0] += msg.offset
            return True

    def _open_seek(self, msg: MediaSessionMessage) -> list[float] | None:
        """Let later taps join this seek until it starts, or until another command is queued."""
        if msg.action == "query":
            return None
        with self._seek_lock:
            if msg.action != "seek":
                self._seeks.clear()  # keep the order: a tap after "next" belongs to the next video
                return None
            entry = self._seeks[(msg.session, msg.follow_cursor)] = [msg.offset]
            return entry

    def _take_seek(self, msg: MediaSessionMessage, entry: list[float]) -> float:
        """Close ``entry`` for further taps and return its total offset."""
        with self._seek_lock:
            key = (msg.session, msg.follow_cursor)
            if self._seeks.get(key) is entry:
                del self._seeks[key]
            return max(-MAX_SEEK_OFFSET_S, min(MAX_SEEK_OFFSET_S, entry[0]))

    def close(self) -> None:
        self.change_owner()
        ex, self._executor = self._executor, None
        if ex is None:
            return
        ex.submit(self._close_provider)
        ex.shutdown(wait=False, cancel_futures=False)

    # -- worker thread ----------------------------------------------------------

    def _close_provider(self) -> None:
        provider, self._provider = self._provider, None
        self._volume_target = self._last_state = None
        if provider is not None:
            try:
                provider.close()
            except Exception:
                log.debug("media provider close failed", exc_info=True)

    def _ensure_provider(self) -> MediaProvider | None:
        if self._provider is not None or self._factory is None:
            return self._provider
        if self._failed_at is not None and self._clock() - self._failed_at < self._retry_after:
            return None
        try:
            self._provider = self._factory()
            self._failed_at = None
            log.info("media session control active (%s)", type(self._provider).__name__)
        except Exception as exc:  # noqa: BLE001 - e.g. winrt missing, no media service
            self._failed_at = self._clock()
            log.warning("media session control unavailable: %s", exc)
        return self._provider

    def _snapshot(self, provider: MediaProvider, requested: str | None,
                  result: str | None) -> MediaStateMessage:
        sessions = order_sessions(self._sessions(provider))
        target = pick_target(sessions, requested)
        fullscreen = muted = None
        if target is not None and target.status in ("playing", "paused"):
            try:
                index = sessions.index(target)
                level, app_muted = provider.app_levels(target)
                sessions[index] = replace(target, app_volume=level, app_muted=app_muted)
            except Exception:
                log.debug("Could not read app volume", exc_info=True)
        try:
            muted = provider.system_muted()
        except Exception:
            log.debug("Could not read the mute state", exc_info=True)
        if self._find_video_window is not None and target is not None and target.status in ("playing", "paused"):
            try:
                window = self._find_video_window(target)
                if window is not None:
                    fullscreen = window.fullscreen_state()
            except Exception:
                log.debug("could not read video fullscreen state", exc_info=True)
        state = MediaStateMessage(available=True, sessions=tuple(sessions),
                                  target=target.id if target else None, result=result,
                                  can_target_fullscreen=self._find_video_window is not None,
                                  video_fullscreen=fullscreen, system_muted=muted,
                                  can_list_tabs=self._tabs is not None
                                  and any(s.app in self._tabs.apps for s in sessions))
        self._last_state = state
        return state

    async def activate_jump(self, session: MediaSession) -> str | None:
        """Foreground the target window and activate a background tab on the media worker."""
        if self._executor is None or (self._find_jump_target is None and self._window_activator is None):
            return None

        def run() -> str:
            pre = self._preactivated_jump
            self._preactivated_jump = None
            if pre is not None and pre[0] == session.id:
                hwnd = pre[1]
                if self._window_activator is not None:
                    try:
                        if not self._window_activator(hwnd):
                            return "focus_denied"
                    except Exception:
                        log.debug("window_activator failed", exc_info=True)
                        return "focus_denied"
                return pre[2]

            candidate = None
            if self._find_jump_target is not None:
                try:
                    candidate = self._find_jump_target(session)
                except Exception:
                    log.debug("find_jump_target failed", exc_info=True)
            if candidate is not None:
                ok = True
                if self._window_activator is not None:
                    try:
                        ok = bool(self._window_activator(candidate.hwnd))
                    except Exception:
                        log.debug("window_activator failed", exc_info=True)
                        ok = False
                if not ok:
                    return "focus_denied"
                if candidate.is_browser and not candidate.active_tab_matched and self._tab_activator is not None:
                    try:
                        activated = self._tab_activator((candidate.hwnd,), session.title)
                        return "tab_activated" if activated is not None else "window_only"
                    except Exception:
                        log.debug("tab_activator failed", exc_info=True)
                        return "window_only"
                return "focused"

            browser_windows: list[int] = []
            if self._find_browser_windows is not None:
                try:
                    browser_windows = list(self._find_browser_windows(session))
                except Exception:
                    log.debug("find_browser_windows failed", exc_info=True)
            if browser_windows:
                if len(browser_windows) == 1:
                    hwnd = browser_windows[0]
                    if self._window_activator is not None:
                        try:
                            if not self._window_activator(hwnd):
                                return "focus_denied"
                        except Exception:
                            log.debug("window_activator failed", exc_info=True)
                            return "focus_denied"
                    if self._tab_activator is not None:
                        try:
                            activated = self._tab_activator((hwnd,), session.title)
                            return "tab_activated" if activated is not None else "window_only"
                        except Exception:
                            log.debug("tab_activator failed", exc_info=True)
                    return "window_only"
                if self._tab_activator is not None:
                    try:
                        activated = self._tab_activator(browser_windows, session.title)
                    except Exception:
                        log.debug("tab_activator failed", exc_info=True)
                        activated = None
                    if activated is not None:
                        if self._window_activator is not None:
                            try:
                                if not self._window_activator(activated):
                                    return "focus_denied"
                            except Exception:
                                log.debug("window_activator failed", exc_info=True)
                                return "focus_denied"
                        return "tab_activated"
                return "window_only"
            return "cursor_only"

        try:
            loop = asyncio.get_running_loop()
            return await asyncio.wait_for(loop.run_in_executor(self._executor, run), self._timeout)
        except (TimeoutError, RuntimeError):
            return "cursor_only"

    def _show_session_tab(self, session: MediaSession, valid: Callable[[], bool]) -> MediaSession | None:
        """Show the tab that plays ``session`` (worker thread). None = use the older look-up."""
        if self._tabs is None or session.app not in self._tabs.apps or session.status != "playing":
            return None
        try:
            tabs, searched, hidden = self._tabs.scan()
            tab = tab_of_session(tabs, session.app, session.title)
            if tab is not None and (hidden or not searched) and not (
                    parse_tab_name(tab.name)[1] == "playing" and tab_title_matches(tab.name, session.title)):
                tab = None  # an unseen tab could fit better
            if not valid():
                return None
            if tab is not None and not tab.selected:
                tab = self._tabs.select(tab)
            place = self._tabs.monitor(tab.hwnd) if tab is not None else None
        except Exception:
            log.debug("browser tab look-up failed", exc_info=True)
            return None
        if tab is None or place is None:
            return None
        self._preactivated_jump = (session.id, tab.hwnd, "focused" if tab.selected else "tab_activated")
        return replace(session, monitor_center=place[0], monitor_rect=place[1])

    def _shown_tab_window(self, session: MediaSession) -> VideoWindow | None:
        """The window of a video whose site tells Windows another title than the page's.

        Sound decides, and the tab must already be the visible one in its window. Only for an
        explicit fullscreen command.
        """
        if self._tabs is None or session.app not in self._tabs.apps or session.status != "playing":
            return None
        tabs, searched, _ = self._tabs.scan()
        tab = tab_of_session(tabs, session.app, session.title) if searched else None
        return self._tabs.video_window(tab) if tab is not None and tab.selected else None

    # -- browser tabs with sound ------------------------------------------------

    async def list_tabs(self, phone: str = "") -> MediaTabsMessage | None:
        """Look for browser tabs with sound; None while an earlier request is still running."""
        if self._executor is None or self._tabs is None:
            return MediaTabsMessage(False)
        if self._list_busy:
            return None
        self._list_busy = True
        try:
            found = await self._run_tabs(self._list_tabs, phone)
        finally:
            self._list_busy = False
        return found if found is not None else MediaTabsMessage(True, complete=False)

    async def select_tab(self, tab_id: str, phone: str = "") -> TabJump | None:
        """Show a tab from ``phone``'s last list; None if it is gone, ambiguous or the call failed."""
        with self._seek_lock:
            self._seeks.clear()  # a seek after this belongs to the next video
        return await self._run_tabs(self._select_tab, tab_id, phone)

    async def activate_tab(self, jump: TabJump) -> str:
        """Bring the tab's window forward and focus the page; returns the ``jump_detail``."""
        return await self._run_tabs(self._activate_tab, jump) or "focus_denied"

    async def on_page(self, step: str, *args: Any) -> Any:
        """One page step of ``BrowserTabs`` for the fullscreen flow; None if it failed."""
        return await self._run_tabs(lambda tabs: getattr(tabs, step)(*args))

    async def _run_tabs(self, func: Callable[..., Any], *args: Any) -> Any:
        """Run ``func(tabs, *args)`` on the media thread; None if it failed or took too long."""
        if self._executor is None or self._tabs is None or self._pending >= MAX_PENDING:
            return None
        self._pending += 1
        try:
            call = asyncio.get_running_loop().run_in_executor(self._executor, func, self._tabs, *args)
            return await asyncio.wait_for(call, self._timeout)
        except Exception as exc:  # noqa: BLE001 - timeout, COM error, shutdown
            log.warning("browser tab request failed: %s", type(exc).__name__)
            log.debug("browser tab request failed", exc_info=True)
            return None
        finally:
            self._pending -= 1

    def _list_tabs(self, tabs: BrowserTabs, phone: str) -> MediaTabsMessage:
        started = self._clock()
        scanned, searched, hidden = tabs.scan()
        complete = searched and not (hidden and self._sound_unseen(tabs, scanned))
        found: list[tuple[RawTab, BrowserTab]] = []
        places: dict[int, Any] = {}
        for raw, title, state in sounding_tabs(scanned):
            if raw.hwnd not in places:
                places[raw.hwnd] = tabs.monitor(raw.hwnd)
            center, rect = places[raw.hwnd] or (None, None)
            found.append((raw, BrowserTab("", raw.app, title[:MAX_TAB_TITLE], state, raw.selected,
                                          monitor_center=center, monitor_rect=rect)))
        windows = list(dict.fromkeys(t.hwnd for t in scanned))
        found.sort(key=lambda f: (f[1].monitor_rect is None, f[1].monitor_rect or (),
                                  windows.index(f[0].hwnd), f[0].index))
        self._tab_scans += 1
        named = [(raw, replace(tab, id=f"{self._tab_scans}-{n}"))
                 for n, (raw, tab) in enumerate(found, 1)]
        self._listed.pop(phone, None)
        self._listed[phone] = {tab.id: raw for raw, tab in named}
        if len(self._listed) > MAX_TAB_LISTS:
            del self._listed[next(iter(self._listed))]
        log.debug("%d tabs, %d with sound, complete=%s, %.2f s",
                  len(scanned), len(named), complete, self._clock() - started)
        return MediaTabsMessage(True, tuple(tab for _, tab in named), complete)

    def _sound_unseen(self, tabs: BrowserTabs, scanned: list[RawTab]) -> bool:
        """A browser says that it plays something, but no tab we can see is the one."""
        provider = self._ensure_provider()
        return provider is not None and any(
            s.app in tabs.apps and s.status == "playing" and tab_of_session(scanned, s.app, s.title) is None
            for s in provider.sessions())

    def _select_tab(self, tabs: BrowserTabs, tab_id: str, phone: str) -> TabJump | None:
        self._volume_target = None  # the jump may change which player is meant
        listed = self._listed.get(phone, {}).get(tab_id)
        tab = tabs.select(listed) if listed is not None else None
        place = tabs.monitor(tab.hwnd) if tab is not None else None  # after the select: it may be new
        if tab is None or place is None:
            return None
        return TabJump(tab.hwnd, place[0], tab.selected, tabs.video_window(tab))

    @staticmethod
    def _activate_tab(tabs: BrowserTabs, jump: TabJump) -> str:
        if not tabs.activate(jump.hwnd):
            return "focus_denied"
        try:
            # Without this the browser keeps its media session on the old tab, and F goes to
            # the address bar if that had the focus.
            if not tabs.focus_page(jump.hwnd):
                log.debug("the page did not take the focus")
        except Exception:
            log.debug("could not focus the page", exc_info=True)
        return "focused" if jump.was_selected else "tab_activated"

    def _work(self, msg: MediaSessionMessage, seek: list[float] | None,
              valid: Callable[[], bool]) -> MediaStateMessage | VideoWindow:
        if msg.action != "query" and not valid():
            return MediaStateMessage(available=True, result="failed")
        provider = self._ensure_provider()
        if msg.action != "query":
            self._volume_target = None  # the command may change which player is meant
        if msg.action in FULLSCREEN_ACTIONS:
            if provider is None or self._find_video_window is None:
                return fullscreen_reply("unavailable")
            try:
                target = (pick_target(self._sessions(provider), None) if msg.follow_cursor else
                          next((s for s in provider.sessions() if s.id == msg.session), None))
                if target is None or target.status not in ("playing", "paused"):
                    return fullscreen_reply("no_session")
                window = self._find_video_window(target) or self._shown_tab_window(target)
                return window if window is not None else fullscreen_reply("window_not_found")
            except Exception:
                log.debug("could not resolve fullscreen window", exc_info=True)
                return fullscreen_reply("failed")
        if provider is None:
            return MediaStateMessage(available=False,
                                     result=None if msg.action == "query" else "unavailable")
        try:
            if msg.action == "jump":
                self._preactivated_jump = None
                eligible = [s for s in self._sessions(provider)
                            if s.status in ("playing", "paused")
                            and (s.monitor_center is not None or s.can_jump)]
                if msg.follow_cursor:
                    match = pick_target(eligible, None)
                else:
                    # Never substitute another player if the chosen session vanished.
                    match = next((s for s in eligible if s.id == msg.session), None)
                if match is None or not valid():
                    return MediaStateMessage(available=True, result="jump_failed")
                located = self._show_session_tab(match, valid)
                if located is not None:
                    match = located
                elif match.monitor_center is None:
                    # Lazy UIA lookup across multiple browser windows (only on explicit jump).
                    browser_windows: list[int] = []
                    if self._find_browser_windows is not None:
                        try:
                            browser_windows = list(self._find_browser_windows(match))
                        except Exception:
                            log.debug("find_browser_windows failed", exc_info=True)
                    activated_hwnd: int | None = None
                    if browser_windows and self._tab_activator is not None and valid():
                        try:
                            activated_hwnd = self._tab_activator(browser_windows, match.title)
                        except Exception:
                            log.debug("tab_activator failed", exc_info=True)
                    center = (self._window_monitor_center(activated_hwnd)
                              if activated_hwnd is not None and self._window_monitor_center is not None
                              else None)
                    if activated_hwnd is None or center is None:
                        return MediaStateMessage(available=True, result="jump_failed")
                    self._preactivated_jump = (match.id, activated_hwnd, "tab_activated")
                    match = replace(match, monitor_center=center)
                return MediaStateMessage(available=True, sessions=(match,), target=match.id)
            requested = None if msg.follow_cursor else msg.session
            if msg.action == "query":
                return self._snapshot(provider, requested, None)
            # Volume and fullscreen state are only needed for the reply, not to find the target.
            target = pick_target(order_sessions(self._sessions(provider)), requested)
            if target is None:
                return self._snapshot(provider, requested, "no_session")
            if not getattr(target, _NEEDS[msg.action]):
                return self._snapshot(provider, requested, "unsupported")
            offset = self._take_seek(msg, seek) if seek is not None else msg.offset
            if seek is not None and offset == 0:  # one tap forward, one back
                return self._snapshot(provider, target.id, "ok")
            if not valid():
                return MediaStateMessage(available=True, result="failed")
            ok = provider.control(target.id, msg.action, offset)
            self._sent = (msg, ok)
            log.debug("media %s -> %s: %s", msg.action, target.id, ok)
            if self._settle > 0:
                time.sleep(self._settle)
            return self._snapshot(provider, target.id, "ok" if ok else "failed")
        except Exception:  # any WinRT/COM failure: report it and restart the provider
            log.warning("media %s failed", msg.action, exc_info=log.isEnabledFor(logging.DEBUG))
            self._close_provider()  # start fresh next time (e.g. after Explorer restarted)
            return MediaStateMessage(available=True, result="failed")

