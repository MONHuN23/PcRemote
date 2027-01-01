"""Lock, sleep, restart and shut down for the phone's Power menu and the sleep timer, and whether
the PC is locked."""
from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Awaitable, Callable
from typing import Protocol

from .protocol import LockStateMessage, PowerResultMessage, ServerMessage

log = logging.getLogger("pcremote.power")

LOCK_POLL_S = 1.0
LOCK_CONFIRM_S = 3.0  # Windows locks a moment after the call returns
SLEEP_DELAY_S = 0.5  # lets the answer reach the phone before the network goes down
PENDING_ACTION_TTL_S = 65.0  # matches the phone's wait for Windows to finish shutting down or sleeping

TIMED_ACTIONS = ("sleep", "shutdown")  # hibernate comes on top where the PC has it
TIMER_BLOCKS = ("sleep", "restart", "shutdown")  # refused while the sleep timer runs

Send = Callable[[ServerMessage], Awaitable[None]]


class PowerProvider(Protocol):
    """What the PC can do. Every call may block, so none runs on the event loop."""

    def actions(self) -> tuple[str, ...]: ...

    def is_locked(self) -> bool | None:
        """None when Windows doesn't say."""

    def lock(self) -> bool: ...

    def suspend(self) -> bool:
        """Returns after the PC woke up again, or at once with False."""

    def can_hibernate(self) -> bool:
        """Hibernation is on, and this process may use it. Changes nothing on the PC."""

    def hibernate(self) -> bool:
        """Like ``suspend``, but to disk."""

    def end(self, restart: bool) -> str:
        """Ask Windows to shut down or restart: ``ok``, ``failed``, ``other_users`` or ``locked``."""


class MockPower:
    """``--dry-run`` and tests: nothing happens to the real PC. A lock ends by itself."""

    def __init__(self, unlock_after: float = 10.0) -> None:
        self.calls: list[str] = []
        self.unlock_after = unlock_after
        self._locked_until = 0.0

    def actions(self) -> tuple[str, ...]:
        return "lock", "sleep", "restart", "shutdown"

    def is_locked(self) -> bool | None:
        return time.monotonic() < self._locked_until

    def lock(self) -> bool:
        self._note("lock")
        self._locked_until = time.monotonic() + self.unlock_after
        return True

    def suspend(self) -> bool:
        self._note("sleep")
        return True

    def can_hibernate(self) -> bool:
        return True

    def hibernate(self) -> bool:
        self._note("hibernate")
        return True

    def end(self, restart: bool) -> str:
        self._note("restart" if restart else "shutdown")
        return "ok"

    def _note(self, call: str) -> None:
        log.info("dry run: %s", call)
        self.calls.append(call)


class PowerControl:
    """Runs one power action at a time, for the connected phone or for the sleep timer."""

    def __init__(self, provider: PowerProvider | None, *, clock: Callable[[], float] = time.monotonic) -> None:
        self._provider = provider
        self._clock = clock
        self._busy = False
        self._pending: tuple[str, float] | None = None
        self._end_canceled = False
        self.actions: tuple[str, ...] = ()
        self.timed_actions: tuple[str, ...] = ()
        self.timer_active: Callable[[], bool] = lambda: False
        if provider is not None:
            try:
                self.actions = provider.actions()
                self.timed_actions = tuple(a for a in TIMED_ACTIONS if a in self.actions)
                if provider.can_hibernate():
                    self.timed_actions += ("hibernate",)
            except (AttributeError, OSError) as exc:
                log.warning("power control unavailable: %s", exc)

    @property
    def busy(self) -> bool:
        return self._busy

    async def run(self, action: str, send: Send) -> None:
        if self._provider is None or action not in self.actions:
            await send(PowerResultMessage(action, "unavailable"))
            return
        if self._busy:
            await send(PowerResultMessage(action, "busy"))
            return
        if action in TIMER_BLOCKS and self.timer_active():
            await send(PowerResultMessage(action, "timer_active"))
            return
        self._busy = True
        try:
            log.info("the phone asked for: %s", action)
            if action == "sleep":
                await self._sleep(self._provider, send)
                return
            if action in ("restart", "shutdown"):
                self._remember(action)
            result = await self._do(self._provider, action)
            if action in ("restart", "shutdown"):
                if self._end_canceled:
                    # WM_ENDSESSION(FALSE) already sent "failed" while the worker was returning.
                    return
                if result != "ok":
                    self._clear_pending(action)
            await send(PowerResultMessage(action, "failed" if result == "locked" else result))
        finally:
            self._busy = False

    async def run_timed(self, action: str) -> str:
        """Run the sleep timer's action. For sleep and hibernate this returns after the PC woke up.

        ``ok`` only means that Windows said yes.
        """
        if self._provider is None or action not in self.timed_actions:
            return "unavailable"
        if self._busy:
            return "busy"
        self._busy = True
        try:
            log.info("the sleep timer starts: %s", action)
            if action in ("sleep", "hibernate", "shutdown"):
                self._remember(action)
            result = await self._do(self._provider, action)
            if action == "shutdown" and self._end_canceled:
                return "failed"
            if result != "ok" or action in ("sleep", "hibernate"):
                self._clear_pending(action)
            return result
        finally:
            self._busy = False

    def resolve_system_event(self, event: str) -> str:
        """Refine a raw Windows event (``shutdown`` or ``sleep``) using a fresh PcRemote command."""
        pending = self._current_pending()
        self._pending = None
        if event == "shutdown":
            return "restart" if pending == "restart" else "shutdown"
        if event == "sleep":
            return "hibernate" if pending == "hibernate" else "sleep"
        return event

    def cancel_pending(self) -> str | None:
        """Clear and return a fresh PcRemote shutdown/restart when Windows reports cancellation."""
        pending = self._current_pending()
        if pending in ("shutdown", "restart"):
            self._pending = None
            self._end_canceled = True
            return pending
        return None

    def _remember(self, action: str) -> None:
        self._end_canceled = False
        self._pending = (action, self._clock() + PENDING_ACTION_TTL_S)

    def _clear_pending(self, action: str) -> None:
        if self._pending is not None and self._pending[0] == action:
            self._pending = None

    def _current_pending(self) -> str | None:
        if self._pending is None:
            return None
        action, deadline = self._pending
        if self._clock() > deadline:
            self._pending = None
            return None
        return action

    async def _do(self, provider: PowerProvider, action: str) -> str:
        """Every action has its own line: one that is missing here does nothing."""
        try:
            match action:
                case "lock":
                    result = "ok" if await self._lock(provider) else "failed"
                case "sleep":
                    result = "ok" if await asyncio.to_thread(provider.suspend) else "failed"
                case "hibernate":
                    if not await asyncio.to_thread(provider.can_hibernate):
                        result = "unavailable"  # switched off since the start
                    else:
                        result = "ok" if await asyncio.to_thread(provider.hibernate) else "failed"
                case "restart":
                    result = await asyncio.to_thread(provider.end, True)
                case "shutdown":
                    result = await asyncio.to_thread(provider.end, False)
                case _:
                    result = "unavailable"
        except (AttributeError, OSError):
            log.exception("%s failed", action)
            result = "failed"
        if result != "ok":
            log.warning("%s: %s", action, result)
        return result

    async def _lock(self, provider: PowerProvider) -> bool:
        """Windows only says that it accepted the request: wait until the PC is locked."""
        if not await asyncio.to_thread(provider.lock):
            return False
        deadline = time.monotonic() + LOCK_CONFIRM_S
        while await asyncio.to_thread(provider.is_locked) is False:
            if time.monotonic() >= deadline:
                return False
            await asyncio.sleep(0.1)
        return True

    async def _sleep(self, provider: PowerProvider, send: Send) -> None:
        self._remember("sleep")
        try:
            await send(PowerResultMessage("sleep", "ok"))
            await asyncio.sleep(SLEEP_DELAY_S)
            if await self._do(provider, "sleep") != "ok":
                await send(PowerResultMessage("sleep", "failed"))
        finally:
            self._clear_pending("sleep")

    async def watch(self, alive: Callable[[], bool], send: Send) -> None:
        """Tell the phone when the PC is locked and unlocked, however that happened."""
        if self._provider is None or "lock" not in self.actions:
            return
        known = False
        while alive():
            try:
                locked = await asyncio.to_thread(self._provider.is_locked)
            except (AttributeError, OSError) as exc:
                log.warning("can't tell whether the PC is locked: %s", exc)
                return
            if locked is not None and locked != known and alive():
                known = locked
                await send(LockStateMessage(locked))
            await asyncio.sleep(LOCK_POLL_S)
