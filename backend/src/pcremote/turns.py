"""Whose turn it is while two phones share the PC (M9.8, CONTEXT.md §6.4 item 22).

The first action while the turn is free takes it. It ends after a short pause, but not while the
phone holds a button or the PC still works for it. Every turn has a higher number. An action
only counts from a phone that knows of the last turn, so nothing that was on its way while the
other phone was in control is carried out late.
"""
from __future__ import annotations

import asyncio
import time
from collections.abc import Callable
from typing import Generic, Protocol, TypeVar

from .protocol import (
    AppsGetMessage,
    AuthMessage,
    ClientMessage,
    ConfigMessage,
    ConfirmDisplayChangeMessage,
    ControlMessage,
    CursorWatchMessage,
    DisplaySetupGetMessage,
    GetDisplaysMessage,
    IconGetMessage,
    MediaSessionMessage,
    MoveMessage,
    PingMessage,
    ScrollMessage,
    TimerGetMessage,
    TurnAckMessage,
    WindowListGetMessage,
    WindowsGetMessage,
)

IDLE_S = 1.5  # a turn ends this long after its last action (trial value)
MIN_CHECK_S = 0.01

# They change nothing at the PC, or only settings of this phone. Keep / Revert is here because
# the display guard itself knows who may answer.
_PASSIVE = (PingMessage, TurnAckMessage, AuthMessage, ConfigMessage, CursorWatchMessage,
            GetDisplaysMessage, DisplaySetupGetMessage, TimerGetMessage, AppsGetMessage,
            WindowsGetMessage, WindowListGetMessage, IconGetMessage, ConfirmDisplayChangeMessage)


def is_action(msg: ClientMessage) -> bool:
    """Does ``msg`` need the turn? Whatever is added to the protocol later does."""
    if isinstance(msg, (MoveMessage, ScrollMessage)):
        return bool(msg.dx or msg.dy)
    if isinstance(msg, MediaSessionMessage):
        return msg.action not in ("query", "list_tabs")
    return not isinstance(msg, _PASSIVE)


class _Phone(Protocol):
    known_turn: int  # the last turn that this phone had or acknowledged


_P = TypeVar("_P", bound=_Phone)


class Turns(Generic[_P]):
    """Event-loop thread only. One timer for the whole turn, never one per input message."""

    def __init__(
        self,
        engaged: Callable[[_P], bool],
        on_change: Callable[[], None],
        *,
        idle_s: float = IDLE_S,
        clock: Callable[[], float] = time.monotonic,
        later: Callable[[float, Callable[[], None]], asyncio.TimerHandle] | None = None,
    ) -> None:
        self.number = 0
        self.owner: _P | None = None
        self.last: _P | None = None  # the owner, or who was it before the pause
        self.idle_s = idle_s
        self.clock = clock
        self._engaged = engaged  # holds a button, or the PC still works for it
        self._on_change = on_change
        self._later = later or (lambda delay, call: asyncio.get_running_loop().call_later(delay, call))
        self._used = 0.0
        self._timer: asyncio.TimerHandle | None = None

    def view(self, phone: _P) -> ControlMessage:
        state = "free" if self.owner is None else "yours" if self.owner is phone else "busy"
        return ControlMessage(state, self.number)

    def claim(self, phone: _P) -> bool:
        """May ``phone`` act now? Its first action while the turn is free takes it."""
        if self.owner is phone:
            self._used = self.clock()
            return True
        if self.owner is not None or phone.known_turn != self.number:
            return False
        self.number += 1
        phone.known_turn = self.number
        self.owner = self.last = phone
        self._used = self.clock()
        self._arm(self.idle_s)
        self._on_change()
        return True

    def acknowledge(self, phone: _P, turn: int) -> None:
        # Its own new turn can start before the echo of the previous one arrives.
        phone.known_turn = max(phone.known_turn, min(turn, self.number))

    def touch(self, phone: _P) -> None:
        """Something that kept the turn is over: the pause starts now."""
        if self.owner is phone:
            self._used = self.clock()

    def recheck(self) -> None:
        """Something that kept the turn is over, but it was no sign of life."""
        self._stop_timer()
        self._check()

    def drop(self, phone: _P) -> None:
        """``phone`` is gone."""
        if self.last is phone:
            self.last = None
        if self.owner is phone:
            self._end()

    def _check(self) -> None:
        self._timer = None
        if self.owner is None:
            return
        if self._engaged(self.owner):
            self._arm(self.idle_s)
            return
        left = self._used + self.idle_s - self.clock()
        if left > 0:
            self._arm(max(left, MIN_CHECK_S))
        else:
            self._end()

    def _end(self) -> None:
        self.owner = None
        self._stop_timer()
        self._on_change()

    def _arm(self, delay: float) -> None:
        self._timer = self._later(delay, self._check)

    def _stop_timer(self) -> None:
        if self._timer is not None:
            self._timer.cancel()
            self._timer = None
