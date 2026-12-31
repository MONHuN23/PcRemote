"""Act on one listed window (M9.2–3).

A command names one window by the reference that only this phone was told. Who may do it, which
window it is and where the displays are is checked again right before each step. If the window
isn't the same one any more nothing happens: never to the window in front instead. What is
reported is what was read back. The wire format is CONTEXT.md §6.4 item 24 and §6.5 item 15.
"""
from __future__ import annotations

import asyncio
import logging
import threading
from collections.abc import Awaitable, Callable, Sequence
from typing import TYPE_CHECKING

from .display_backend import Rect, find_display, display_rect
from .launcher import WINDOW_CHANGES, on_thread
from .protocol import DisplayInfo, ProtocolError, WindowActionMessage, WindowResultMessage
from .window_desk import DeskWindow, WindowDesk, WindowId, display_of
from .window_list import Offer, WindowList, actions_for, close_target, front_of

if TYPE_CHECKING:
    from .sessions import Session

log = logging.getLogger("pcremote.windows")

ACT_TIMEOUT_S = 4.0
MAX_REMEMBERED = 256

Stop = Callable[[], str | None]  # why nothing more may be done, from any thread


class WindowActions:
    """Event-loop thread only; Windows is asked on a thread of its own."""

    def __init__(self, desk: WindowDesk | None, usable: Callable[[], bool] | None, listed: WindowList,
                 displays: Callable[[], Awaitable[Sequence[DisplayInfo]]],
                 connected: Callable[[Session], bool], in_the_way: Callable[[], bool]) -> None:
        self._desk = desk
        self._usable = usable
        self._listed = listed  # knows what each phone may do and was shown
        self._displays = displays
        self._connected = connected
        self._in_the_way = in_the_way  # a display trial, or a video that becomes fullscreen

    def run(self, phone: Session, msg: WindowActionMessage) -> asyncio.Task[WindowResultMessage]:
        """Carry out ``msg`` once, however often it comes on this connection."""
        known = phone.window_calls.get(msg.request_id)
        if known is not None:
            if known[0] != msg:
                raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
            return known[1]
        task = asyncio.create_task(self._run(phone, msg))
        phone.window_calls[msg.request_id] = msg, task
        if len(phone.window_calls) > MAX_REMEMBERED:
            del phone.window_calls[next(iter(phone.window_calls))]
        return task

    async def placer(self, phone: Session, display_id: str) -> Callable[[int], str]:
        """For an app that was just brought forward: moves exactly its window, on the same thread
        and before anything else may change windows."""
        there: Rect | None = None
        displays: Sequence[DisplayInfo] = ()
        try:
            displays = await self._displays()
            target = find_display(displays, display_id)
            there = None if target is None else display_rect(target)
        except Exception as exc:  # noqa: BLE001 - the app opens all the same
            log.debug("no displays for an app: %s", type(exc).__name__)

        def place(handle: int) -> str:
            try:
                window = None if self._desk is None else self._desk.look(handle)
                if window is None:
                    return "gone"
                if there is None:
                    return "not_found"
                return self._steps(window.id, "move", there, displays, self._stop(phone, threading.Event()))[0]
            except Exception as exc:  # noqa: BLE001 - its text may hold a title
                log.warning("placing an app failed: %s", type(exc).__name__)
                return "failed"

        return place

    async def _run(self, phone: Session, msg: WindowActionMessage) -> WindowResultMessage:
        def answer(result: str) -> WindowResultMessage:
            log.debug("window %s: %s", msg.action, result)
            return WindowResultMessage(msg.request_id, result)

        given_up = threading.Event()
        stop = self._stop(phone, given_up)
        if not self._listed.rights(phone).act:
            return answer("disabled")
        offer = phone.refs.offered(msg.ref)
        window = phone.refs.use(msg.ref)
        if window is None or offer is None:
            return answer("expired")
        if msg.action not in offer.actions:
            return answer("unavailable")
        try:
            displays = await self._displays()
            target = None if msg.display_id is None else find_display(displays, msg.display_id)
            if msg.display_id is not None and (target is None or display_of(displays, display_rect(target)) is None):
                return answer("not_found")
            there = None if target is None else display_rect(target)
            done = await on_thread(lambda: self._steps(window, msg.action, there, displays, stop, offer),
                                   WINDOW_CHANGES, ACT_TIMEOUT_S)
        except TimeoutError:
            return answer("unverified")  # Windows may still finish the step it is in, but no other one
        except Exception as exc:  # noqa: BLE001 - its text may hold a title
            log.warning("a window action failed: %s", type(exc).__name__)
            return answer("failed")
        finally:
            given_up.set()
        if done is None:
            return answer("busy")
        result, found, front = done
        row = None
        if found is not None and offer.valid() and self._connected(phone):
            row = await self._listed.tell(phone, found, front, displays, msg.ref)
        return WindowResultMessage(msg.request_id, answer(result).result, row)

    def _stop(self, phone: Session, given_up: threading.Event) -> Stop:
        def why() -> str | None:
            if given_up.is_set():
                return "unverified"
            if not self._connected(phone) or not self._listed.rights(phone).act:
                return "disabled"
            return "busy" if self._in_the_way() else None

        return why

    # -- on the worker thread ---------------------------------------------------------

    def _steps(self, window: WindowId, action: str, there: Rect | None, displays: Sequence[DisplayInfo],
               stop: Stop, offer: Offer | None = None) -> tuple[str, DeskWindow | None, int]:
        """The result, the window as it is afterwards, and which one is in front."""
        desk = self._desk
        assert desk is not None
        reason: str | None = None

        def blocked() -> str | None:
            if why := stop():
                return why
            if self._usable is None or not self._usable():
                return "locked"
            if offer is not None and not offer.valid():
                return "expired"
            return stop()

        def guard() -> bool:
            # Also called between native steps, including after an asynchronous restore.
            nonlocal reason
            if reason := blocked():
                return False
            current = self._same(desk, window)
            if current is None:
                reason = "gone"
            elif action not in actions_for(current, display_of(displays, current.screen)):
                reason = "unavailable"
            elif action == "close" and offer is not None and close_target(current) != offer.close_target:
                reason = "expired"
            else:
                reason = blocked()
            return reason is None

        if reason := blocked():
            return reason, None, 0
        front, found = front_of(desk), self._same(desk, window)
        if reason := blocked():
            return reason, None, 0
        if found is None:
            return "gone", None, 0
        if action not in actions_for(found, display_of(displays, found.screen)):
            return "unavailable", found, front
        if action == "close":
            try:
                result = desk.close(found, guard)
            except OSError:
                result = "unverified"
            return reason or result, None, 0

        if action == "restore_move":
            result = desk.show(found, "restore", guard)
            if reason or result != "ok":
                return reason or result, None, 0
            found = self._same(desk, window)
            if found is None:
                return "gone", None, 0
            if "move" not in actions_for(found, display_of(displays, found.screen)):
                return "unverified", found, front_of(desk)
            action = "move"

        result = "ok"
        if action == "focus":
            if front != window.handle:
                desk.bring_forward(found, guard=guard)
        elif action == "move":
            assert there is not None
            if found.screen != there:
                source = next(d for d in displays if display_rect(d) == found.screen)
                target = next(d for d in displays if display_rect(d) == there)
                if not desk.move(found, there, guard=guard, scale=target.scale / source.scale):
                    result = "failed"
        else:
            result = desk.show(found, action, guard)

        if reason or (reason := blocked()):
            return reason or "unverified", None, 0
        front, after = front_of(desk), self._same(desk, window)
        if after is None:
            return "gone", None, 0
        if action == "focus":
            result = "ok" if front == window.handle else "denied"
        elif action == "move":
            if after.screen != there or after.state != found.state:
                result = "failed"
        elif result == "ok":
            expected = {"minimize": ("minimized",), "maximize": ("maximized",),
                        "restore": ("normal", "maximized") if found.state == "minimized" else ("normal",)}
            if after.state not in expected[action]:
                result = "unverified"
        return result, after, front

    @staticmethod
    def _same(desk: WindowDesk, window: WindowId) -> DeskWindow | None:
        found = desk.look(window.handle)
        return found if found is not None and found.id == window else None
