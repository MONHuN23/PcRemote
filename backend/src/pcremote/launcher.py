"""Bring an approved app forward, or start it once (M8.6).

One launch at a time, on a thread of its own, because Windows may take seconds. What was asked
for is checked again right before anything happens. Logs name an app only by its ID.
"""
from __future__ import annotations

import asyncio
import logging
import threading
import time
from collections.abc import Callable, Iterable
from functools import partial
from typing import TYPE_CHECKING, Protocol, TypeVar

from .app_match import belongs
from .apps import AppEntry, PcFiles, problem

if TYPE_CHECKING:
    from .window_desk import MockWindows

log = logging.getLogger("pcremote.launcher")

LAUNCH_TIMEOUT_S = 10.0
WINDOW_WAIT_S = 6.0  # for the window of a program that was just started
WINDOW_POLL_S = 0.25
START_AGAIN_S = 15.0  # a start without a window yet isn't repeated before that
RUNNING_TIMEOUT_S = 1.5

# One change of windows at a time on this PC: opening an app, moving a window, bringing one
# forward. A call stuck in Windows keeps it, also across a restart of the server.
WINDOW_CHANGES = threading.Lock()

Valid = Callable[[], bool]
Rect = tuple[int, int, int, int]
_T = TypeVar("_T")


class AppDesk(Protocol):
    """This PC's windows and programs (``win32_launcher.py``). Every call may block."""

    def usable(self) -> bool:
        """This user is signed in at the PC's own screen, and it isn't locked. Unknown: False."""

    def elevated(self) -> bool:
        """PcRemote runs with administrator rights, which a program would inherit."""

    def windows(self, entry: AppEntry) -> list[int] | None:
        """The windows that belong to ``entry``, minimized ones too. None: can't tell."""

    def screen(self, window: int) -> Rect | None:
        """The display that shows this window."""

    def bring_forward(self, window: int, entry: AppEntry) -> bool:
        """Restore it if minimized, and put it in front, if it is still a window of ``entry``."""

    def start(self, entry: AppEntry) -> str:
        """``ok`` (Windows accepted it), ``missing``, ``admin`` or ``failed``."""


class MockDesk:
    """``--dry-run`` and tests: nothing is started. A started app has a window from then on."""

    def __init__(self, is_locked: Callable[[], bool | None] = lambda: False, shown: MockWindows | None = None) -> None:
        self.calls: list[tuple[str, str]] = []
        self.open: dict[str, list[int]] = {}
        self._is_locked = is_locked
        self._shown = shown  # the same windows as in the list

    def usable(self) -> bool:
        return self._is_locked() is False

    def elevated(self) -> bool:
        return False

    def windows(self, entry: AppEntry) -> list[int] | None:
        if self._shown is None:
            return list(self.open.get(entry.id, ()))
        return [w.handle for w in self._shown.windows
                if belongs(entry, w.path, partial(str, w.title), lambda: "")]

    def screen(self, window: int) -> Rect | None:
        if self._shown is None:
            return (0, 0, 2560, 1440)
        found = self._shown.look(window)
        return None if found is None else found.screen

    def bring_forward(self, window: int, entry: AppEntry) -> bool:
        self._note("forward", entry)
        if self._shown is None:
            return True
        found = self._shown.look(window)
        return found is not None and self._shown.bring_forward(found)

    def start(self, entry: AppEntry) -> str:
        self._note("start", entry)
        if self._shown is not None:
            self._shown.open(entry.target, entry.name)
        else:
            self.open[entry.id] = [len(self.open) + 1]
        return "ok"

    def _note(self, call: str, entry: AppEntry) -> None:
        log.info("dry run: %s app %s", call, entry.id)
        self.calls.append((call, entry.id))


class AppLauncher:
    _busy = WINDOW_CHANGES

    def __init__(self, desk: AppDesk, files: PcFiles, *, clock: Callable[[], float] = time.monotonic,
                 sleep: Callable[[float], None] = time.sleep) -> None:
        self.desk, self.files = desk, files
        self.timeout = LAUNCH_TIMEOUT_S
        self._clock, self._sleep = clock, sleep
        self._started: dict[str, float] = {}  # without a window so far
        self._looking = threading.Lock()

    async def launch(self, entry: AppEntry, allowed: Valid, *, start: bool = True,
                     then: Callable[[int], None] | None = None) -> str:
        """One of the results in CONTEXT.md §6.5 item 10. ``allowed`` is asked from another thread.
        Without ``start`` an app that has no window stays closed. ``then`` gets exactly the window
        that came to the front, before anything else may change windows."""
        given_up = threading.Event()

        def valid() -> bool:
            return not given_up.is_set() and allowed()

        try:
            result = await on_thread(lambda: self._launch(entry, valid, start, then), self._busy, self.timeout)
        except TimeoutError:
            result = "unverified"
        finally:
            given_up.set()  # from here on nothing may happen for this request any more
        if result is None:
            return "busy"
        log.info("app %s: %s", entry.id, result)
        return result

    async def running(self, entries: Iterable[AppEntry]) -> dict[str, tuple[bool, Rect | None]]:
        """Which of them have a window, and the display of the only one. One that can't be told is missing."""
        apps = list(entries)

        def look() -> dict[str, tuple[bool, Rect | None]]:
            found = {app.id: self.desk.windows(app) for app in apps}
            return {app_id: (bool(windows), self.desk.screen(windows[0]) if len(windows) == 1 else None)
                    for app_id, windows in found.items() if windows is not None}

        try:
            return await on_thread(look, self._looking, RUNNING_TIMEOUT_S) or {}
        except (AttributeError, OSError, TimeoutError):
            return {}

    def _launch(self, entry: AppEntry, valid: Valid, start: bool, then: Callable[[int], None] | None) -> str:
        shown: list[int] = []
        try:
            result = self._steps(entry, valid, start, shown)
            if shown and then is not None and valid():
                then(shown[0])
            return result
        except (AttributeError, OSError) as exc:
            log.warning("app %s: %s", entry.id, type(exc).__name__)  # its text may name the path
            return "failed"

    def _steps(self, entry: AppEntry, valid: Valid, start: bool, shown: list[int]) -> str:
        if not self.desk.usable():
            return "locked"
        wrong = problem(entry, self.files)
        if wrong is not None:
            return wrong
        if not entry.can_switch and not start:
            return "multiple"
        if entry.can_switch:
            windows = self.desk.windows(entry)
            if windows is None or len(windows) > 1:
                return "multiple"
            if windows:
                self._started.pop(entry.id, None)
                if not self.desk.usable():
                    return "locked"
                if not valid():
                    return "disabled"
                if self.desk.bring_forward(windows[0], entry):
                    shown.append(windows[0])
                    return "focused"
                return "focus_denied" if start or self.desk.windows(entry) != [] else "closed"
            if not start:
                return "closed"
            if self._clock() - self._started.get(entry.id, -START_AGAIN_S) < START_AGAIN_S:
                return "started"  # it is still coming up, or it has no window of its own
        if self.desk.elevated():
            return "admin"
        if not self.desk.usable():
            return "locked"
        if not valid():
            return "disabled"
        self._started[entry.id] = self._clock()
        result = self.desk.start(entry)
        if result != "ok":
            self._started.pop(entry.id, None)
            return result
        return self._show(entry, valid, shown)

    def _show(self, entry: AppEntry, valid: Valid, shown: list[int]) -> str:
        """Windows lets a program that was started from the background open behind the others."""
        until = self._clock() + WINDOW_WAIT_S
        while self._clock() < until:
            self._sleep(WINDOW_POLL_S)
            if not valid() or not self.desk.usable():
                break
            windows = self.desk.windows(entry)
            if windows:
                self._started.pop(entry.id, None)
            if windows and len(windows) == 1:
                # The scan may have outlived the permission or an unlocked desktop.
                if not self.desk.usable() or not valid() or not self.desk.bring_forward(windows[0], entry):
                    return "started"
                shown.append(windows[0])
                return "opened"
        return "started"


async def on_thread(work: Callable[[], _T], guard: threading.Lock, timeout: float) -> _T | None:
    """``work`` on a new thread, one per ``guard``. None: the one before isn't done yet."""
    if not guard.acquire(blocking=False):
        return None
    loop = asyncio.get_running_loop()
    done: asyncio.Future[_T] = loop.create_future()

    def finish(result: _T | None, error: BaseException | None) -> None:
        if done.done():
            return
        if error is not None:
            done.set_exception(error)
        else:
            done.set_result(result)  # type: ignore[arg-type]

    def run() -> None:
        result, error = None, None
        try:
            result = work()
        except Exception as exc:  # noqa: BLE001 - handed to the caller
            error = exc
        finally:
            guard.release()
        try:
            loop.call_soon_threadsafe(finish, result, error)
        except RuntimeError:
            pass  # the server stopped meanwhile

    try:
        threading.Thread(target=run, daemon=True, name="pcremote-app").start()
    except RuntimeError:
        guard.release()
        raise OSError("no thread") from None
    return await asyncio.wait_for(done, timeout)
