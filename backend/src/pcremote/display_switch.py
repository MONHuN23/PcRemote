"""Guarded display switching (M5.3, M8.2): try a change, undo it unless it is kept in time.

``DisplayChangeGuard`` owns the one change that may be under way:

1. ``start`` snapshots the layout, applies the change and reads the displays back. Only a
   change that is really on screen gets a countdown (15 s, on the PC's clock).
2. ``confirm(True)`` saves the layout, ``confirm(False)`` or the end of the countdown goes back.
3. ``abort`` (disconnect, takeover ``4002``, server stop) goes back too, so a phone that drops
   out after "TV only" never leaves the PC on a screen nobody sees.

``on_outcome`` is told what came of it, which is what the displays show afterwards
(``display_trial.py``). All Windows calls run one after the other on a single worker thread. A call
that takes too long is waited for in the background, so nothing else changes the displays in the
meantime.
"""
from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, replace
from typing import Any

from .display_backend import DisplayProvider, Layout, layout_of
from .display_profiles import Arrangement
from .display_trial import Outcome, Trial, look
from .protocol import DISPLAY_REVERT_SECONDS

log = logging.getLogger("pcremote.display")

APPLY_TIMEOUT_S = 20.0  # SetDisplayConfig can block a few seconds on HDMI hot-plug
REPORT_TIMEOUT_S = 10.0  # an undo or a save takes longer: say so
STOP_TIMEOUT_S = 20.0
RECHECK_TIMEOUT_S = 3.0

# One for the whole process: a restarted server must not overlap a call of the previous one.
_lane = ThreadPoolExecutor(1, thread_name_prefix="pcremote-display-change")


@dataclass(frozen=True)
class _Note:
    """Something about the PC's displays that stays true after the change is over."""

    detail: str  # temporary, not_restored, unverified
    seen: Layout | None  # what was on then; None if it could not be read
    wanted: Layout | None = None  # all is well again once this is on
    undoing: bool = False

    def after(self, now: Layout) -> _Note | None:
        if now == self.wanted or (self.seen is not None and now != self.seen):
            return None
        if self.seen is None:  # readable at last, and it is not what we wanted
            return replace(self, detail="not_restored" if self.undoing else self.detail, seen=now)
        return self


class _Asked(Trial):
    """A change and what its phone said about it (event-loop thread)."""

    def __init__(self, *args: Any, owner: object) -> None:
        super().__init__(*args)
        # The connection that made the change: only it (or the PC) may answer, and the change is
        # undone when it is gone. None: made in the PC's own window.
        self.owner = owner
        self.answer: bool | None = None
        self.wake = asyncio.Event()  # there is an answer, or the phone is gone
        self.abandoned = False  # its phone is gone
        self.late = False  # Windows hasn't finished in time


class DisplayChangeGuard:
    def __init__(
        self,
        provider: DisplayProvider | None,
        *,
        revert_after: float = float(DISPLAY_REVERT_SECONDS),
        on_outcome: Callable[[Outcome], None] | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.provider = provider
        self.revert_after = revert_after
        self.clock = clock
        self._on_outcome = on_outcome
        self._trial: _Asked | None = None
        self._task: asyncio.Task[None] | None = None
        self._note: _Note | None = None
        self.owner: object = None  # who made the last change, see ``_Asked.owner``

    @property
    def supported(self) -> bool:
        return self.provider is not None and all(
            hasattr(self.provider, n)
            for n in ("snapshot_config", "apply_change", "commit_config", "restore_config"))

    @property
    def pending(self) -> bool:
        """A change is being tried or undone (quitting must wait, another change is refused)."""
        return self._trial is not None

    @property
    def remaining(self) -> float | None:
        """Seconds until the PC goes back by itself; None while nothing waits for an answer."""
        trial = self._trial
        if trial is None or trial.deadline is None or trial.answer is not None or trial.cancel.is_set():
            return None
        left = trial.deadline - self.clock()
        return left if left > 0 else None

    @property
    def asking(self) -> Layout | None:
        """The new layout, from the start of the countdown until it is saved or undone."""
        trial = self._trial
        return None if trial is None or trial.deadline is None else trial.wanted

    @property
    def detail(self) -> str | None:
        """The lasting note about the displays (none while the user looks at a new layout)."""
        if self._trial is not None and self._trial.late:
            return "unverified"
        return None if self._note is None or self.remaining is not None else self._note.detail

    def held_by(self, owner: object) -> bool:
        """Does this connection still have a change under way? (Not while Windows is stuck.)"""
        trial = self._trial
        return trial is not None and trial.owner is owner and not trial.abandoned and not trial.late

    # -- requests (event-loop thread) ----------------------------------------------

    def start(self, action: str, display_id: str | None, owner: object = None,
              arrangement: Arrangement | None = None) -> bool:
        """Try a change; ``on_outcome`` tells how it goes. False if another one isn't over.

        ``arrangement`` says what should be on for ``enable`` and ``profile`` (M8.7)."""
        if self._trial is not None or self.provider is None:
            return False
        self._trial = trial = _Asked(self.provider, action, display_id, lambda: self.clock(),
                                     arrangement, owner=owner)
        self.owner = owner
        self._task = asyncio.create_task(self._run(trial))
        return True

    def confirm(self, keep: bool, owner: object = None) -> bool:
        """Answer the countdown (``owner=None``: the PC itself). False if there is none;
        otherwise ``on_outcome`` tells what came of it. Any phone may answer for the PC."""
        trial = self._trial
        if trial is None or trial.deadline is None:
            return False
        if owner is not None and trial.owner is not None and owner is not trial.owner:
            return False
        if trial.answer is None:
            trial.answer = keep
            trial.wake.set()
        return True

    def abort(self, owner: object = None) -> None:
        """This phone is gone (None: the server stops): go back as soon as Windows lets us."""
        if self._trial is not None and (owner is None or owner is self._trial.owner):
            self._trial.abandoned = True
            self._trial.cancel.set()
            self._trial.wake.set()

    async def settled(self) -> None:
        """Wait (not forever) for the undo of a phone that is gone."""
        if self._trial is not None and self._trial.abandoned:
            await self.idle(REPORT_TIMEOUT_S)

    async def idle(self, timeout: float = STOP_TIMEOUT_S) -> None:
        if self._trial is not None and self._task is not None:
            await asyncio.wait({self._task}, timeout=timeout)

    async def recheck(self) -> None:
        """Drop the lasting note if it no longer fits what is on."""
        note = self._note
        if note is None or self._trial is not None or self.provider is None:
            return
        call = asyncio.wrap_future(_lane.submit(look, self.provider))
        done, _ = await asyncio.wait({call}, timeout=RECHECK_TIMEOUT_S)
        if done and self._note is note and call.result() is not None:
            self._note = note.after(layout_of(call.result()))

    # -- one change from start to end ----------------------------------------------

    async def _run(self, trial: _Asked) -> None:
        outcome = Outcome("failed", "unverified")
        try:
            outcome = await self._call(trial, trial.change, APPLY_TIMEOUT_S)
            if outcome.result == "pending":
                await self._countdown(trial, outcome)
                keep = trial.answer is True and not trial.cancel.is_set()
                outcome = await self._call(trial, trial.keep if keep else trial.go_back, REPORT_TIMEOUT_S)
                if outcome == Outcome("reverted") and trial.answer and not trial.cancel.is_set():
                    outcome = Outcome("reverted", "expired")  # Keep came while we were going back
        except Exception:
            log.exception("display change failed")
        finally:
            self._trial = None
        if outcome.detail in ("temporary", "not_restored", "unverified"):
            self._note = _Note(outcome.detail, trial.seen,
                               None if outcome.detail == "temporary" else trial.goal,
                               undoing=trial.goal is trial.before)
        elif outcome.result == "confirmed":
            self._note = None
        log.log(logging.WARNING if outcome.result == "failed" or outcome.detail else logging.INFO,
                "display change (%s %s): %s%s", trial.action, trial.display_id or "", outcome.result,
                f" ({outcome.detail})" if outcome.detail else "")
        if trial.touched or not trial.abandoned:
            self._tell(outcome)

    async def _call(self, trial: _Asked, work: Callable[[], Outcome], timeout: float) -> Outcome:
        call = asyncio.wrap_future(_lane.submit(work))
        done, _ = await asyncio.wait({call}, timeout=timeout)
        if not done:
            log.warning("Windows still hasn't finished the display change after %.0f s", timeout)
            if trial.deadline is None:
                trial.cancel.set()  # nobody was asked about this layout: undo it when it comes
            trial.late = True
            self._tell(Outcome("failed", "unverified"))
        return await call

    async def _countdown(self, trial: _Asked, pending: Outcome) -> None:
        trial.deadline = self.clock() + self.revert_after
        if not trial.cancel.is_set():
            self._tell(pending)
        while (trial.answer is None and not trial.cancel.is_set()
               and (left := trial.deadline - self.clock()) > 0):
            try:
                await asyncio.wait_for(trial.wake.wait(), left)
            except TimeoutError:
                pass

    def _tell(self, outcome: Outcome) -> None:
        if self._on_outcome is not None:
            try:
                self._on_outcome(outcome)
            except Exception:
                log.exception("reporting a display change failed")
