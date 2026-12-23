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
import inspect
import logging
import threading
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

from .display_backend import DisplayChangeError, DisplayProvider, layout_signature
from .protocol import DISPLAY_REVERT_SECONDS

log = logging.getLogger("pcremote.display")

APPLY_TIMEOUT_S = 20.0  # SetDisplayConfig can block a few seconds on HDMI hot-plug
RESTORE_TIMEOUT_S = 20.0


@dataclass
class _Pending:
    snapshot: Any
    owner: object = None  # the connection that made the change: only it may confirm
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
        self._restoring = False
        self._lock = asyncio.Lock()

    @property
    def supported(self) -> bool:
        p = self.provider
        return p is not None and all(
            hasattr(p, n) for n in ("snapshot_config", "apply_change", "restore_config"))

    @property
    def pending(self) -> bool:
        """A change waits for confirmation, or its undo is still running (quitting must wait)."""
        return self._pending is not None or self._restoring

    async def settled(self) -> None:
        """Returns once no apply / confirm / restore is running."""
        async with self._lock:
            pass

    async def apply(self, action: str, display_id: str | None, owner: object = None) -> None:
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
            pending = _Pending(snapshot, owner)
            self._pending = pending  # armed before applying: a half-applied change is undone too
            cancel = threading.Event()
            call: Any = provider.apply_change
            if "cancel" in inspect.signature(call).parameters:
                call = lambda a, i: provider.apply_change(a, i, cancel)
            try:
                await asyncio.wait_for(asyncio.to_thread(call, action, display_id), APPLY_TIMEOUT_S)
            except DisplayChangeError as exc:
                if exc.result == "failed":  # Windows may have started applying: undo it
                    cancel.set()
                    await self._restore(pending)
                else:  # refused before anything changed
                    self._pending = None
                raise
            except Exception as exc:
                log.warning("display change failed: %r", exc)
                cancel.set()  # a late worker must not apply after the restore
                await self._restore(pending)
                raise DisplayChangeError("failed") from exc
            if action == "extend_all" and await self._unchanged(pending):
                self._pending = None  # every display was already on: no countdown for nothing
                raise DisplayChangeError("no_change")
            log.info("display change applied (%s %s); reverting in %.0f s unless confirmed",
                     action, display_id or "", self.revert_after)
            pending.timer = asyncio.create_task(self._timeout(pending))

    async def _unchanged(self, pending: _Pending) -> bool:
        assert self.provider is not None
        try:
            after = await asyncio.wait_for(
                asyncio.to_thread(self.provider.snapshot_config), APPLY_TIMEOUT_S)
        except Exception:  # noqa: BLE001
            return False
        before_sig, after_sig = layout_signature(pending.snapshot), layout_signature(after)
        return before_sig is not None and before_sig == after_sig

    async def confirm(self, keep: bool, owner: object = None) -> str:
        """``confirmed`` / ``reverted`` for the pending change, ``no_change`` if none
        (or if ``owner`` isn't the connection that made it)."""
        async with self._lock:
            pending = self._pending
            if pending is None or (pending.owner is not None and pending.owner is not owner):
                return "no_change"
            self._cancel_timer(pending)
            if keep:
                self._pending = None
                log.info("display change confirmed")
                await self._commit()
                return "confirmed"
            await self._restore(pending)
            return "reverted"

    async def abort(self) -> bool:
        """Undo a pending change now (session over). Never raises; True if one was undone."""
        async with self._lock:
            pending = self._pending
            if pending is None:
                return False
            self._cancel_timer(pending)
            await self._restore(pending)
            return True

    # -- internals ---------------------------------------------------------------

    def _cancel_timer(self, pending: _Pending) -> None:
        timer = pending.timer
        if timer is not None and timer is not asyncio.current_task():
            timer.cancel()

    async def _commit(self) -> None:
        """Save the kept layout permanently; a failure keeps it for this session only."""
        commit = getattr(self.provider, "commit_config", None)
        if commit is None:
            return
        try:
            await asyncio.wait_for(asyncio.to_thread(commit), APPLY_TIMEOUT_S)
        except Exception as exc:  # noqa: BLE001
            log.warning("could not save the confirmed display layout: %r", exc)

    async def _restore(self, pending: _Pending) -> None:
        self._pending = None
        self._restoring = True
        assert self.provider is not None
        try:
            await asyncio.wait_for(
                asyncio.to_thread(self.provider.restore_config, pending.snapshot), RESTORE_TIMEOUT_S)
            log.info("display change reverted")
        except Exception:
            log.exception("restoring the display layout failed")
        finally:
            self._restoring = False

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
