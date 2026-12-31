"""Tell the phone where the cursor is, while it shows it (touchpad arrow, display map)."""
from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable

from .protocol import CursorMessage

INTERVAL_S = 1 / 30


class CursorWatch:
    """Asks Windows about 30 times a second, only while the phone wants to know, and sends only
    changes. A slow connection gets the newest place, not every one before it."""

    def __init__(self, position: Callable[[], tuple[int, int] | None], *, interval: float = INTERVAL_S) -> None:
        self._position, self._interval = position, interval
        self._task: asyncio.Task[None] | None = None

    @property
    def on(self) -> bool:
        return self._task is not None and not self._task.done()

    def start(self, send: Callable[[CursorMessage], Awaitable[None]]) -> None:
        """Again from the start if it is on already: the phone hears the place at once."""
        self.stop()
        self._task = asyncio.create_task(self._run(send))

    def stop(self) -> None:
        if self._task is not None:
            self._task.cancel()
            self._task = None

    async def _run(self, send: Callable[[CursorMessage], Awaitable[None]]) -> None:
        last = None
        while True:
            place = self._position()
            if place is not None and place != last:
                last = place
                await send(CursorMessage(*place))
            await asyncio.sleep(self._interval)
