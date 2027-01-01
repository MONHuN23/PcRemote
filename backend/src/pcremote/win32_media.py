"""Windows media sessions via WinRT ``GlobalSystemMediaTransportControlsSessionManager``.

The same API the Windows volume/media flyout uses: it lists every app that
plays media (each browser is one session that follows its most recently
playing tab) and lets us ask the app to play/pause, skip or jump to a position.
The app does the work itself, so the video keeps its size, its tab does not
need focus and no keystrokes are sent.

Needs the optional PyWinRT packages (``pip install .[media]``, bundled in
``PcRemote.exe``). Every object is created and used on ``MediaController``'s
single worker thread. Every WinRT async call is waited for with a timeout.
"""
from __future__ import annotations

import ctypes
import logging
import sys
import time
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from functools import cache
from typing import Any

from .media import extrapolate_position, friendly_app_name, seek_target
from .protocol import MediaSession
from .win32_dll import system_dll

log = logging.getLogger("pcremote.media")

OP_TIMEOUT_S = 1.5
SLOW_APP_RETRY_S = 30.0  # an app that didn't give its title in time isn't asked again for this long
TICKS_PER_SECOND = 10_000_000  # WinRT TimeSpan unit is 100 ns

# GlobalSystemMediaTransportControlsSessionPlaybackStatus
_STATUS = {0: "closed", 1: "opened", 2: "changing", 3: "stopped", 4: "playing", 5: "paused"}


def _seconds(value: Any) -> float:
    """WinRT TimeSpan -> seconds (projected as ``timedelta``; raw ticks just in case)."""
    if isinstance(value, timedelta):
        return value.total_seconds()
    if isinstance(value, (int, float)):
        return float(value) / TICKS_PER_SECOND
    return 0.0


@cache
def _keep_com_loaded() -> None:
    """Keep COM's multithreaded apartment for as long as the program runs.

    PyWinRT keeps each class factory it has used, but Windows can unload the DLL behind them once
    no thread uses COM. The next provider in the same program (each server start makes one) would
    then call into memory that is gone, which crashes everything.
    """
    if sys.platform == "win32":
        cookie = ctypes.c_void_p()
        hr = system_dll("ole32.dll").CoIncrementMTAUsage(ctypes.byref(cookie))
        if hr < 0:
            log.warning("COM cannot be kept loaded (0x%08X)", hr & 0xFFFFFFFF)


class WinRtMediaProvider:
    """``MediaProvider`` backed by the Windows System Media Transport Controls."""

    def __init__(self, op_timeout: float = OP_TIMEOUT_S) -> None:
        try:  # (mypy: the winrt packages only install on Windows)
            from winrt.runtime import (  # type: ignore[import-not-found, unused-ignore]
                ApartmentType,
                init_apartment,
            )
            from winrt.windows.foundation import (  # type: ignore[import-not-found, unused-ignore]
                AsyncStatus,
            )
            from winrt.windows.media.control import (  # type: ignore[import-not-found, unused-ignore]
                GlobalSystemMediaTransportControlsSessionManager as Manager,
            )
        except ImportError as exc:
            raise OSError(f"{exc} (install the media extra: pip install \".[media]\")") from exc
        _keep_com_loaded()
        try:  # this is the media worker thread: give it a COM apartment
            init_apartment(ApartmentType.MULTI_THREADED)
        except Exception:
            log.debug("COM apartment already initialised", exc_info=True)
        self._timeout = op_timeout
        self._started = AsyncStatus.STARTED
        self._manager = self._wait(Manager.request_async())
        if self._manager is None:
            raise OSError("Windows media session manager is not available")
        self._by_id: dict[str, Any] = {}
        self._slow_until: dict[str, float] = {}

    def _wait(self, op: Any) -> Any:
        """Block until a WinRT async operation finishes (cancel it after the timeout)."""
        if op.wait(self._timeout) == self._started:
            op.cancel()
            raise TimeoutError("WinRT media call timed out")
        return op.get_results()

    def sessions(self) -> list[MediaSession]:
        manager = self._manager
        current = manager.get_current_session()
        current_app = current.source_app_user_model_id if current is not None else None
        now = datetime.now(UTC)
        out: list[MediaSession] = []
        by_id: dict[str, Any] = {}
        current_marked = False
        for session in manager.get_sessions():
            try:
                info = self._describe(session, now)
            except Exception:
                log.debug("skipping unreadable media session", exc_info=True)
                continue
            app_id = info.id
            n = 2
            while info.id in by_id:  # two sessions from the same app (e.g. two profiles)
                info = replace(info, id=f"{app_id}#{n}")
                n += 1
            if not current_marked and current_app is not None and app_id == current_app:
                info = replace(info, current=True)
                current_marked = True
            by_id[info.id] = session
            out.append(info)
        self._by_id = by_id
        return out

    def _describe(self, session: Any, now: datetime) -> MediaSession:
        app_id = session.source_app_user_model_id or "unknown"
        title = artist = ""
        if time.monotonic() >= self._slow_until.get(app_id, 0.0):
            try:
                props = self._wait(session.try_get_media_properties_async())
                if props is not None:
                    title = props.title or ""
                    artist = props.artist or props.album_artist or ""
            except TimeoutError:  # still listed and controllable, only without a title
                self._slow_until[app_id] = time.monotonic() + SLOW_APP_RETRY_S
                log.debug("%s did not answer; not asking for its title for %.0f s",
                          app_id, SLOW_APP_RETRY_S)
            except Exception:
                log.debug("no media properties for %s", app_id, exc_info=True)
        info = session.get_playback_info()
        status = _STATUS.get(int(info.playback_status), "unknown")
        controls = info.controls
        position, duration = self._timeline(session, now, status == "playing", info.playback_rate)
        return MediaSession(
            id=app_id, app=friendly_app_name(app_id), title=title, artist=artist,
            status=status, position=position, duration=duration,
            can_play_pause=bool(controls.is_play_pause_toggle_enabled
                                or controls.is_play_enabled or controls.is_pause_enabled),
            can_seek=bool(controls.is_playback_position_enabled) and duration is not None,
            can_next=bool(controls.is_next_enabled),
            can_previous=bool(controls.is_previous_enabled),
        )

    @staticmethod
    def _timeline(session: Any, now: datetime, playing: bool,
                  rate: float | None) -> tuple[float | None, float | None]:
        """(position, duration) in seconds from the start, or None when the app gives none."""
        tl = session.get_timeline_properties()
        start = _seconds(tl.start_time)
        end = _seconds(tl.end_time)
        if end <= start:
            return None, None
        duration = end - start
        position = extrapolate_position(
            _seconds(tl.position) - start, tl.last_updated_time, now,
            playing=playing, rate=float(rate or 1.0), duration=duration)
        return position, duration

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        session = self._by_id.get(session_id)
        if session is None:
            return False
        if action == "play_pause":
            op = session.try_toggle_play_pause_async()
        elif action == "play":
            op = session.try_play_async()
        elif action == "pause":
            op = session.try_pause_async()
        elif action == "next":
            op = session.try_skip_next_async()
        elif action == "previous":
            op = session.try_skip_previous_async()
        elif action == "seek":
            op = self._seek(session, offset)
            if op is None:
                return False
        else:
            return False
        return bool(self._wait(op))

    def _seek(self, session: Any, offset: float) -> Any:
        info = session.get_playback_info()
        tl = session.get_timeline_properties()
        start, end = _seconds(tl.start_time), _seconds(tl.end_time)
        if end <= start:
            return None
        playing = _STATUS.get(int(info.playback_status)) == "playing"
        # Absolute position (same scale as MinSeekTime/MaxSeekTime), extrapolated to now.
        pos = start + extrapolate_position(
            _seconds(tl.position) - start, tl.last_updated_time, datetime.now(UTC),
            playing=playing, rate=float(info.playback_rate or 1.0), duration=end - start)
        lo, hi = _seconds(tl.min_seek_time), _seconds(tl.max_seek_time)
        if hi <= lo:
            lo, hi = start, end
        target = seek_target(pos, offset, lo, hi)
        log.debug("seek %+.1fs: %.1f -> %.1f", offset, pos, target)
        return session.try_change_playback_position_async(int(target * TICKS_PER_SECOND))

    def app_levels(self, session: MediaSession) -> tuple[int | None, bool | None]:
        from .win32_audio import app_levels

        return app_levels(session)

    def app_volume(self, session: MediaSession, value: int | None = None) -> int | None:
        from .win32_audio import app_volume

        return app_volume(session, value)

    def app_muted(self, session: MediaSession, muted: bool | None = None) -> bool | None:
        from .win32_audio import app_muted

        return app_muted(session, muted)

    def system_muted(self) -> bool | None:
        from .win32_audio import system_muted

        return system_muted()

    def close(self) -> None:
        self._by_id = {}
