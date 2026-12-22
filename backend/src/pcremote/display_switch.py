"""Guarded display switching (M5.3): apply a change, undo it unless confirmed in time.

``DisplayChangeGuard`` owns the one pending change of the active session:

1. ``apply`` snapshots the current layout, applies the change on a worker thread and
   arms a timer (15 s).
2. ``confirm(keep=True)`` disarms the timer (the new layout stays), ``confirm(False)``
   or the timer restores the snapshot.
3. ``abort`` (disconnect, takeover ``4002``, server stop) restores it too, so a phone
   that drops out after "TV only" never leaves the PC on a screen nobody sees.

All Windows calls go through ``DisplayProvider.snapshot_config / apply_change /
restore_config`` (blocking, run with ``asyncio.to_thread``).
"""
from __future__ import annotations

import asyncio
import logging
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

from .display_backend import DisplayChangeError, DisplayProvider
from .protocol import DISPLAY_REVERT_SECONDS

log = logging.getLogger("pcremote.display")

APPLY_TIMEOUT_S = 20.0  # SetDisplayConfig can block a few seconds on HDMI hot-plug
RESTORE_TIMEOUT_S = 20.0


@dataclass
class _Pending:
    snapshot: Any
    timer: asyncio.Task[None] | None = None


class DisplayChangeGuard:
    def __init__(
        self,
        provider: DisplayProvider | None,
        *,
        revert_after: float = float(DISPLAY_REVERT_SECONDS),
        on_auto_revert: Callable[[], Awaitable[None]] | None = None,
    ) -> None:
        self.provider = provider
        self.revert_after = revert_after
        self._on_auto_revert = on_auto_revert
        self._pending: _Pending | None = None
        self._lock = asyncio.Lock()

    @property
    def supported(self) -> bool:
        p = self.provider
        return p is not None and all(
            hasattr(p, n) for n in ("snapshot_config", "apply_change", "restore_config"))

    @property
    def pending(self) -> bool:
        return self._pending is not None

    async def apply(self, action: str, display_id: str | None) -> None:
        """Apply the change and arm the revert timer; raises ``DisplayChangeError``."""
        assert self.provider is not None
        async with self._lock:
            if self._pending is not None:
                raise DisplayChangeError("busy")
            provider = self.provider
            try:
                snapshot = await asyncio.wait_for(
                    asyncio.to_thread(provider.snapshot_config), APPLY_TIMEOUT_S)
            except Exception as exc:
                log.warning("display snapshot failed: %r", exc)
                raise DisplayChangeError("failed") from exc
            pending = _Pending(snapshot)
            self._pending = pending  # armed before applying: a half-applied change is undone too
            try:
                await asyncio.wait_for(
                    asyncio.to_thread(provider.apply_change, action, display_id), APPLY_TIMEOUT_S)
            except DisplayChangeError:
                self._pending = None  # refused: nothing changed
                raise
            except Exception as exc:
                log.warning("display change failed: %r", exc)
                await self._restore(pending)  # may be half applied (or just slow)
                raise DisplayChangeError("failed") from exc
            log.info("display change applied (%s %s); reverting in %.0f s unless confirmed",
                     action, display_id or "", self.revert_after)
            pending.timer = asyncio.create_task(self._timeout(pending))

    async def confirm(self, keep: bool) -> str:
        """``confirmed`` / ``reverted`` for the pending change, ``no_change`` if none."""
        async with self._lock:
            pending = self._pending
            if pending is None:
                return "no_change"
            self._cancel_timer(pending)
            if keep:
                self._pending = None
                log.info("display change confirmed")
                return "confirmed"
            await self._restore(pending)
            return "reverted"

    async def abort(self) -> None:
        """Undo a pending change now (session over). Never raises."""
        async with self._lock:
            pending = self._pending
            if pending is not None:
                self._cancel_timer(pending)
                await self._restore(pending)

    # -- internals ---------------------------------------------------------------

    def _cancel_timer(self, pending: _Pending) -> None:
        timer = pending.timer
        if timer is not None and timer is not asyncio.current_task():
            timer.cancel()

    async def _restore(self, pending: _Pending) -> None:
        self._pending = None
        assert self.provider is not None
        try:
            await asyncio.wait_for(
                asyncio.to_thread(self.provider.restore_config, pending.snapshot), RESTORE_TIMEOUT_S)
            log.info("display change reverted")
        except Exception:
            log.exception("restoring the display layout failed")

    async def _timeout(self, pending: _Pending) -> None:
        await asyncio.sleep(self.revert_after)
        async with self._lock:
            if self._pending is not pending:
                return  # confirmed or reverted meanwhile
            await self._restore(pending)
        if self._on_auto_revert is not None:
            try:
                await self._on_auto_revert()
            except Exception:
                log.debug("auto-revert notification failed", exc_info=True)
