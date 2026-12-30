"""The window in front: which program it is, on which display, and moving it to another one.

Windows' side is ``win32_windows.py``. The phone learns the program's name and icon, never the
window's title, and it can only name displays.
"""
from __future__ import annotations

import logging
import threading
from collections.abc import Awaitable, Callable, Sequence
from dataclasses import dataclass
from typing import Protocol

from .app_icons import IconStore
from .display_backend import Rect, find_display, display_rect
from .launcher import on_thread
from .protocol import (
    DeskMessage,
    DisplayInfo,
    IconGetMessage,
    IconMessage,
    WindowInfo,
    WindowMoveMessage,
    WindowsStateMessage,
)

log = logging.getLogger("pcremote.windows")

LOOK_TIMEOUT_S = 1.5
MOVE_TIMEOUT_S = 4.0


@dataclass(frozen=True)
class DeskWindow:
    handle: int
    path: str  # of its program, "" if Windows doesn't say
    name: str  # what the program calls itself
    screen: Rect | None  # the display that shows it


class WindowDesk(Protocol):
    """This PC's windows. Every call may block."""

    def foreground(self) -> DeskWindow | None:
        """None: the desktop, the taskbar or nothing is in front."""

    def topmost(self, screen: Rect) -> DeskWindow | None:
        """The window that is in front on this display."""

    def move(self, window: DeskWindow, screen: Rect) -> bool:
        """Move it there and look whether it arrived."""

    def bring_forward(self, window: DeskWindow) -> bool: ...


class MockWindows:
    """``--dry-run`` and tests: two windows, one of them on the TV."""

    def __init__(self) -> None:
        self.windows = [
            DeskWindow(1, r"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe", "Brave",
                       (0, 0, 2560, 1440)),
            DeskWindow(2, r"C:\Program Files\VideoLAN\VLC\vlc.exe", "VLC media player", (2560, 0, 6400, 2160))]

    def foreground(self) -> DeskWindow | None:
        return self.windows[0] if self.windows else None

    def topmost(self, screen: Rect) -> DeskWindow | None:
        return next((w for w in self.windows if w.screen == screen), None)

    def move(self, window: DeskWindow, screen: Rect) -> bool:
        log.info("dry run: move window %d", window.handle)
        self.windows = [DeskWindow(w.handle, w.path, w.name, screen) if w.handle == window.handle else w
                        for w in self.windows]
        return True

    def bring_forward(self, window: DeskWindow) -> bool:
        self.windows.sort(key=lambda w: w.handle != window.handle)
        return True


class WindowService:
    """The phone's requests about windows and icons."""

    def __init__(self, desk: WindowDesk | None, icons: IconStore | None,
                 displays: Callable[[], Awaitable[Sequence[DisplayInfo]]],
                 names: Callable[[], dict[str, str]], in_the_way: Callable[[], bool]) -> None:
        self.desk, self.icons = desk, icons
        self._displays = displays
        self._names = names  # the owner's own names for approved programs, by path in lower case
        self._in_the_way = in_the_way
        self._busy = threading.Lock()  # a call stuck in Windows keeps it

    async def answer(self, msg: DeskMessage, still: Callable[[], bool]) -> WindowsStateMessage | IconMessage:
        if isinstance(msg, IconGetMessage):
            return IconMessage(msg.request_id, msg.key, self.icons.get(msg.key) if self.icons else None)
        result = await self._move(msg, still) if isinstance(msg, WindowMoveMessage) else None
        return WindowsStateMessage(msg.request_id, await self._foreground(), result)

    async def _foreground(self) -> WindowInfo | None:
        desk = self.desk
        if desk is None:
            return None
        try:
            window = await on_thread(desk.foreground, self._busy, LOOK_TIMEOUT_S)
            if window is None:
                return None
            displays = await self._displays()
        except Exception as exc:  # noqa: BLE001 - the page says that nothing is known
            log.debug("foreground window: %s", type(exc).__name__)
            return None
        keys = await self.icons.keys([window.path]) if self.icons and window.path else {}
        name = self._names().get(window.path.casefold()) or window.name
        return WindowInfo(name, display_of(displays, window.screen), keys.get(window.path))

    async def _move(self, msg: WindowMoveMessage, still: Callable[[], bool]) -> str:
        desk = self.desk
        if desk is None:
            return "failed"
        if self._in_the_way():
            return "busy"
        given_up = threading.Event()
        try:
            displays = await self._displays()
            target = find_display(displays, msg.display_id)
            source = find_display(displays, msg.from_display_id) if msg.from_display_id else None
            if target is None or (msg.from_display_id is not None and source is None):
                return "not_found"
            there = display_rect(target)

            def work() -> str:
                window = desk.foreground() if source is None else desk.topmost(display_rect(source))
                if window is None:
                    return "no_window"
                if given_up.is_set() or not still() or self._in_the_way():
                    return "busy"
                if window.screen != there and not desk.move(window, there):
                    return "failed"
                if source is not None:
                    desk.bring_forward(window)
                return "ok"

            result = await on_thread(work, self._busy, MOVE_TIMEOUT_S)
        except Exception as exc:  # noqa: BLE001 - incl. timeout: a hung program must not end the session
            log.warning("moving a window failed: %s", type(exc).__name__)
            return "failed"
        finally:
            given_up.set()
        return result or "busy"


def display_of(displays: Sequence[DisplayInfo], screen: Rect | None) -> str | None:
    return next((d.id for d in displays if display_rect(d) == screen), None)
