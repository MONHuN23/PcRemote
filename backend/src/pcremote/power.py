"""Lock, sleep, restart and shut down for the phone's Power menu, and whether the PC is locked."""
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

Send = Callable[[ServerMessage], Awaitable[None]]


class PowerProvider(Protocol):
    """What the PC can do. Every call may block, so none runs on the event loop."""

    def actions(self) -> tuple[str, ...]: ...

    def is_locked(self) -> bool | None:
        """None when Windows doesn't say."""

    def lock(self) -> bool: ...

    def suspend(self) -> bool:
        """Returns after the PC woke up again, or at once with False."""

    def end(self, restart: bool) -> str:
        """Ask Windows to shut down or restart: a ``PowerResultMessage`` result."""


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

    def end(self, restart: bool) -> str:
        self._note("restart" if restart else "shutdown")
        return "ok"

    def _note(self, call: str) -> None:
        log.info("dry run: %s", call)
        self.calls.append(call)


class PowerControl:
    """The power commands of the connected phone; one at a time."""

    def __init__(self, provider: PowerProvider | None) -> None:
        self._provider = provider
        self._busy = False
        self.actions: tuple[str, ...] = ()
        if provider is not None:
            try:
                self.actions = provider.actions()
            except (AttributeError, OSError) as exc:
                log.warning("power control unavailable: %s", exc)

    async def run(self, action: str, send: Send) -> None:
        if self._provider is None or action not in self.actions:
            await send(PowerResultMessage(action, "unavailable"))
            return
        if self._busy:
            await send(PowerResultMessage(action, "busy"))
            return
        self._busy = True
        try:
            log.info("the phone asked for: %s", action)
            if action == "sleep":
                await self._sleep(self._provider, send)
                return
            try:
                if action == "lock":
                    result = "ok" if await self._lock(self._provider) else "failed"
                else:
                    result = await asyncio.to_thread(self._provider.end, action == "restart")
            except (AttributeError, OSError):
                log.exception("%s failed", action)
                result = "failed"
            if result != "ok":
                log.warning("%s: %s", action, result)
            await send(PowerResultMessage(action, result))
        finally:
            self._busy = False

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
        await send(PowerResultMessage("sleep", "ok"))
        await asyncio.sleep(SLEEP_DELAY_S)
        try:
            slept = await asyncio.to_thread(provider.suspend)
        except (AttributeError, OSError):
            log.exception("sleep failed")
            slept = False
        if not slept:
            await send(PowerResultMessage("sleep", "failed"))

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
