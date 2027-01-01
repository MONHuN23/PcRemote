"""This PC's windows as the rest of PcRemote sees them, and the window in front.

Windows' side is ``win32_windows.py``. For the window in front the phone learns the program's name
and icon, never the title, and it can only name displays. The list of all windows is
``window_list.py``.
"""
from __future__ import annotations

import logging
import threading
from collections.abc import Awaitable, Callable, Sequence
from dataclasses import dataclass, field, replace
from typing import Protocol

from .app_icons import IconStore
from .display_backend import Rect, find_display, display_rect
from .launcher import WINDOW_CHANGES, on_thread
from .protocol import DeskMessage, DisplayInfo, WindowInfo, WindowMoveMessage, WindowsStateMessage

log = logging.getLogger("pcremote.windows")

LOOK_TIMEOUT_S = 1.5
MOVE_TIMEOUT_S = 4.0
Guard = Callable[[], bool]


@dataclass(frozen=True)
class WindowId:
    """Which window it is. Windows uses its numbers again, so none of them is enough alone.
    It never leaves this PC."""

    handle: int
    pid: int = 0
    thread: int = 0
    started: int = 0  # when its process started
    kind: str = ""  # its class


@dataclass(frozen=True)
class DeskWindow:
    handle: int
    path: str  # of its program, "" if Windows doesn't say
    name: str  # what the program calls itself, never the title
    screen: Rect | None  # the display that shows it; minimized: that showed it
    id: WindowId = field(default=WindowId(0), compare=False)
    title: str = field(default="", repr=False)  # only from ``scan``
    state: str = "normal"  # protocol.WINDOW_STATES
    app_id: str | None = ""  # of a Store app; None: Windows doesn't say
    manageable: bool = True
    can_minimize: bool = True
    can_maximize: bool = True
    can_close: bool = True


@dataclass(frozen=True)
class Scan:
    windows: tuple[DeskWindow, ...]  # front to back
    front: int = 0  # the handle of the one in front
    complete: bool = True


class WindowDesk(Protocol):
    """This PC's windows. Every call may block."""

    def foreground(self) -> DeskWindow | None:
        """None: the desktop, the taskbar or nothing is in front."""

    def topmost(self, screen: Rect) -> DeskWindow | None:
        """The window that is in front on this display."""

    def scan(self, seconds: float) -> Scan:
        """Every window of a program, minimized ones too, in one pass. It stops after ``seconds``."""

    def look(self, handle: int) -> DeskWindow | None:
        """The window that has this number now, as ``scan`` would show it. It can be another one than
        before: compare its ``id``."""

    def move(self, window: DeskWindow, screen: Rect, *, guard: Guard, scale: float = 1.0) -> bool:
        """Move it there and look whether it arrived."""

    def bring_forward(self, window: DeskWindow, *, guard: Guard = lambda: True) -> bool: ...

    def show(self, window: DeskWindow, action: str, guard: Guard) -> str: ...

    def close(self, window: DeskWindow, guard: Guard) -> str: ...


BRAVE_PATH = r"C:\Program Files\BraveSoftware\Brave-Browser\Application\brave.exe"
# More of them for ``--dry-run``, so that a phone has a list to show. The titles are made up.
SAMPLE_WINDOWS = (
    DeskWindow(3, BRAVE_PATH, "Brave", (0, 0, 2560, 1440), title="Harbour timelapse at dusk"),
    DeskWindow(4, r"C:\Windows\explorer.exe", "Windows Explorer", (0, 0, 2560, 1440), title="Downloads"),
    DeskWindow(5, r"C:\Users\Me\AppData\Roaming\Spotify\Spotify.exe", "Spotify", (-2560, 0, 0, 1440),
               title="Late Lights", state="minimized"),
)


class MockWindows:
    """``--dry-run`` and tests: two windows, one of them on the TV."""

    def __init__(self, more: Sequence[DeskWindow] = ()) -> None:
        self.scans = 0
        self._before: dict[WindowId, str] = {}
        self.windows = [
            DeskWindow(1, BRAVE_PATH, "Brave", (0, 0, 2560, 1440), title="Intervals - YouTube", state="maximized"),
            DeskWindow(2, r"C:\Program Files\VideoLAN\VLC\vlc.exe", "VLC media player", (2560, 0, 6400, 2160),
                       title="Planet Earth", state="fullscreen"),
            *more]

    def foreground(self) -> DeskWindow | None:
        return next((_told(w) for w in self.windows if w.state != "minimized"), None)

    def topmost(self, screen: Rect) -> DeskWindow | None:
        return next((w for w in self.windows if w.screen == screen and w.state != "minimized"), None)

    def scan(self, seconds: float) -> Scan:
        self.scans += 1
        front = self.foreground()
        return Scan(tuple(_told(w) for w in self.windows), front.handle if front else 0)

    def look(self, handle: int) -> DeskWindow | None:
        return next((_told(w) for w in self.windows if w.handle == handle), None)

    def open(self, path: str, name: str) -> int:
        """Another window, behind the others."""
        handle = max((w.handle for w in self.windows), default=0) + 1
        self.windows.append(DeskWindow(handle, path, name, (0, 0, 2560, 1440)))
        return handle

    def move(self, window: DeskWindow, screen: Rect, *, guard: Guard = lambda: True, scale: float = 1.0) -> bool:
        if not guard():
            return False
        log.info("dry run: move window %d", window.handle)
        self.windows = [replace(w, screen=screen) if w.handle == window.handle else w for w in self.windows]
        return True

    def show(self, window: DeskWindow, action: str, guard: Guard) -> str:
        if not guard():
            return "unverified"
        if action == "minimize":
            self._before[window.id] = window.state
            state = "minimized"
        elif action == "maximize":
            state = "maximized"
        else:
            state = self._before.pop(window.id, "normal")
        self.windows = [replace(w, state=state) if w.handle == window.handle else w for w in self.windows]
        return "ok"

    def close(self, window: DeskWindow, guard: Guard) -> str:
        if not guard():
            return "unverified"
        self._before.pop(window.id, None)
        self.windows = [w for w in self.windows if w.handle != window.handle]
        return "gone"

    def bring_forward(self, window: DeskWindow, *, guard: Guard = lambda: True) -> bool:
        if window.state == "minimized" and self.show(window, "restore", guard) != "ok":
            return False
        if not guard():
            return False
        log.info("dry run: window %d to the front", window.handle)
        self.windows.sort(key=lambda w: w.handle != window.handle)
        return True


def _told(window: DeskWindow) -> DeskWindow:
    """A sample needs no ``id`` of its own, only one whose number is used again."""
    return window if window.id.handle else replace(window, id=WindowId(window.handle))


class WindowService:
    """The phone's requests about the window in front."""

    def __init__(self, desk: WindowDesk | None, icons: IconStore | None,
                 displays: Callable[[], Awaitable[Sequence[DisplayInfo]]],
                 names: Callable[[], dict[str, str]], in_the_way: Callable[[], bool]) -> None:
        self.desk, self.icons = desk, icons
        self._displays = displays
        self._names = names  # the owner's own names for approved programs, by path in lower case
        self._in_the_way = in_the_way
        self._busy = threading.Lock()  # a call stuck in Windows keeps it

    async def answer(self, msg: DeskMessage, still: Callable[[], bool],
                     number: Callable[[DeskWindow], int | None] = lambda window: None) -> WindowsStateMessage:
        """``number``: which of several windows with one name it is, if this phone may know that."""
        result = await self._move(msg, still) if isinstance(msg, WindowMoveMessage) else None
        return WindowsStateMessage(msg.request_id, await self._foreground(number), result)

    async def _foreground(self, number: Callable[[DeskWindow], int | None]) -> WindowInfo | None:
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
        return WindowInfo(name, display_of(displays, window.screen), keys.get(window.path), number(window))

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
                def guard() -> bool:
                    return not given_up.is_set() and still() and not self._in_the_way()

                if not guard():
                    return "busy"
                if window.screen != there:
                    # Match listed-window moves, including a maximized window's restore bounds.
                    origin = _unique_display(displays, window.screen)
                    if origin is None:
                        return "failed"
                    if not desk.move(window, there, guard=guard, scale=target.scale / origin.scale):
                        return "failed"
                if source is not None and guard():
                    desk.bring_forward(window, guard=guard)  # "ok" is about the place only
                return "ok"

            result = await on_thread(work, WINDOW_CHANGES, MOVE_TIMEOUT_S)
        except Exception as exc:  # noqa: BLE001 - incl. timeout: a hung program must not end the session
            log.warning("moving a window failed: %s", type(exc).__name__)
            return "failed"
        finally:
            given_up.set()
        return result or "busy"


def _unique_display(displays: Sequence[DisplayInfo], screen: Rect | None) -> DisplayInfo | None:
    """The one display with exactly this place. None: there is none, or more than one (mirrored)."""
    found = [d for d in displays if display_rect(d) == screen]
    return found[0] if len(found) == 1 else None


def display_of(displays: Sequence[DisplayInfo], screen: Rect | None) -> str | None:
    display = _unique_display(displays, screen)
    return display.id if display else None
