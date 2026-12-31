"""The PC's one sleep timer. It belongs to the PC: no phone has to stay connected for it.

All methods run on the event loop. A timer acts once or not at all: it is written down as
``executing`` before Windows is asked, and nothing that was missed is made up for later.
"""
from __future__ import annotations

import asyncio
import logging
import secrets
from collections.abc import Callable
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from typing import Any

from .config import ConfigError, read_config_value, update_config_file
from .power import PowerControl
from .protocol import MAX_REVISION, TIMER_ACTIONS, TIMER_OUTCOMES, TimerInfo, TimerOutcome
from .sleep_clock import Clock, SystemClock

log = logging.getLogger("pcremote.timer")

CONFIG_KEY = "sleep_timer"
CHECK_S = 0.5
GRACE_S = 5.0  # later than this is a missed timer, not a late one
SLEPT_S = 1.0  # the two clocks came apart by more than this: the PC slept
ANNOUNCE_S = 0.5  # lets the news reach the phone before the network goes down
SLEEP_PROOF_S = 10.0  # Windows may say yes a moment before the PC really sleeps
SHUTDOWN_PROOF_S = 60.0  # still running then: something holds the shutdown up


@dataclass(frozen=True)
class _Timer:
    id: str
    revision: int
    action: str
    seconds: int
    deadline: float  # on ``Clock.elapsed``
    ends_at: int  # ms since 1970, for display only
    grant: int  # the permission it was started with
    executing: bool = False


class SleepTimer:
    def __init__(
        self, power: PowerControl, path: Path | None, *,
        allowed: Callable[[], bool], skip: Callable[[], str | None] = lambda: None,
        on_change: Callable[[], None] = lambda: None, clock: Clock | None = None,
    ) -> None:
        """``allowed``: the owner's permission, read again before the action. ``skip``: a reason
        (``TimerOutcome.result``) not to act right now."""
        self._power, self._path = power, path
        self._allowed, self._skip, self._on_change = allowed, skip, on_change
        self._clock: Clock = clock or SystemClock()
        self._lock = asyncio.Lock()
        self._timer: _Timer | None = None
        self._last: TimerOutcome | None = None
        self._revision = 0
        self._grant = 0
        self._slept = 0.0  # total time asleep at the last look
        self._closed = False
        self._watch: asyncio.Task[None] | None = None
        self._follow_up: asyncio.Task[None] | None = None

    # -- what others see (any thread) --------------------------------------------

    @property
    def supported(self) -> bool:
        """Without a config file the timer could not promise to act only once."""
        return self._path is not None and bool(self._power.timed_actions)

    @property
    def actions(self) -> tuple[str, ...]:
        return self._power.timed_actions if self.supported else ()

    @property
    def active(self) -> bool:
        return self._timer is not None

    @property
    def last(self) -> TimerOutcome | None:
        return self._last

    def info(self) -> TimerInfo | None:
        t = self._timer
        if t is None:
            return None
        left = max(0, round((t.deadline - self._clock.elapsed()) * 1000))
        return TimerInfo(t.id, t.revision, "executing" if t.executing else "running",
                         t.action, t.seconds, 0 if t.executing else left)

    # -- lifecycle -----------------------------------------------------------------

    async def start(self) -> None:
        """Nothing is resumed: a timer that ran in an earlier process is only reported."""
        if self._path is None:
            return
        try:
            record = await asyncio.to_thread(read_config_value, self._path, CONFIG_KEY)
        except (OSError, ConfigError) as exc:
            log.warning("can't read the last sleep timer: %s", exc)
            return
        if record is None:
            return
        self._revision, self._last, state, action = _read_record(record)
        if state is not None:
            result = "unverified" if state == "executing" else "interrupted"
            self._last = TimerOutcome(action, result, self._now_ms())
            log.warning("the sleep timer (%s) of the last run ended: %s", action, result)
            await self._save(None)

    async def close(self) -> None:
        """PcRemote stops: so does its timer. An action that has begun stays written down as such."""
        self._closed = True
        async with self._lock:
            t = self._timer
            if t is not None and not t.executing:
                await self._finish(t, "interrupted")
        for task in (self._watch, self._follow_up):
            if task is not None:
                task.cancel()

    # -- commands ------------------------------------------------------------------

    async def set(self, action: str, seconds: int, timer_id: str | None = None,
                  revision: int | None = None, *, still: Callable[[], bool] = lambda: True) -> str:
        """Start or replace; a ``TimerStateMessage`` result. ``still``: the asker is still there."""
        started, grant = self._clock.elapsed(), self._grant
        async with self._lock:
            if self._closed or grant != self._grant or not self._allowed() or not still():
                return "disabled"
            if action not in self.actions:
                return "unavailable"
            t = self._timer
            if (timer_id, revision) != ((t.id, t.revision) if t is not None else (None, None)):
                return "stale"
            if t is not None and self._begun(t):
                return "too_late"
            self._note_sleep()
            new = _Timer(t.id if t is not None else secrets.token_hex(4), self._revision + 1, action, seconds,
                         started + seconds, round((self._clock.wall() + seconds) * 1000), grant)
            if not await self._save(new):
                return "failed"
            self._timer, self._revision = new, new.revision
            log.info("sleep timer: %s in %d s (revision %d)", action, seconds, new.revision)
            if self._watch is None or self._watch.done():
                self._watch = asyncio.create_task(self._run())
        self._on_change()
        return "ok"

    async def cancel(self, timer_id: str, revision: int,
                     *, still: Callable[[], bool] = lambda: True) -> str:
        """Also for the PC's own window, which needs no permission."""
        async with self._lock:
            t = self._timer
            if t is None or (t.id, t.revision) != (timer_id, revision) or not still():
                return "stale"
            if self._begun(t):
                return "too_late"
            await self._finish(t, "canceled")
            return "ok"

    def revoke(self) -> None:
        """The PIN changed: whoever started the timer may not know the new one."""
        self._grant += 1

    # -- the end of the time ---------------------------------------------------------

    async def _run(self) -> None:
        while self._timer is not None:
            try:
                await self.check()
            except Exception:
                log.exception("sleep timer check failed")
            left = self._timer.deadline - self._clock.elapsed() if self._timer is not None else 0
            await asyncio.sleep(min(CHECK_S, max(0.05, left)))

    async def check(self) -> None:
        """End the timer if its time or its permission is over. Runs the action, too."""
        async with self._lock:
            slept = self._note_sleep()
            t = self._timer
            if t is None or t.executing:
                return
            if self._revoked(t):
                await self._finish(t, "revoked")
                return
            if self._clock.elapsed() < t.deadline:
                return
            reason = self._refusal(t, slept)
            if reason is None:
                claimed = replace(t, executing=True)
                if await self._save(claimed):
                    self._timer = t = claimed
                    self._on_change()
                    if t.action != "shutdown":
                        await asyncio.sleep(ANNOUNCE_S)
                    # Saving took time: look at everything once more, right before the action.
                    reason = self._refusal(t, self._note_sleep())
                else:
                    reason = "not_saved"
            if reason is not None:
                await self._finish(t, reason)
                return
        await self._execute(t)

    async def _execute(self, t: _Timer) -> None:
        asleep, at = self._asleep(), self._now_ms()
        try:
            result = await self._power.run_timed(t.action)
        except Exception:
            log.exception("the sleep timer's action failed")
            result = "unverified"
        if result == "ok":
            if t.action == "shutdown":
                result = "accepted"
            else:
                result = "done" if await self._has_slept(asleep) else "unverified"
        async with self._lock:
            await self._finish(t, result, at)
        if result == "accepted":
            self._follow_up = asyncio.create_task(self._watch_shutdown(self._last))

    async def _has_slept(self, before: float) -> bool:
        end = self._clock.awake() + SLEEP_PROOF_S
        while self._asleep() - before <= SLEPT_S:
            if self._clock.awake() >= end:
                return False
            await asyncio.sleep(0.1)
        return True

    async def _watch_shutdown(self, outcome: TimerOutcome | None) -> None:
        await asyncio.sleep(SHUTDOWN_PROOF_S)
        async with self._lock:
            if outcome is None or self._last is not outcome:
                return
            log.warning("the PC is still on: something holds the shutdown up")
            self._last = replace(outcome, result="blocked")
            await self._save(self._timer)
        self._on_change()

    def _begun(self, t: _Timer) -> bool:
        return t.executing or self._clock.elapsed() >= t.deadline

    def _revoked(self, t: _Timer) -> bool:
        return t.grant != self._grant or not self._allowed()

    def _refusal(self, t: _Timer, slept: bool) -> str | None:
        if self._closed:
            return "interrupted"
        if slept or self._clock.elapsed() - t.deadline > GRACE_S:
            return "missed"
        if self._revoked(t):
            return "revoked"
        if t.action not in self.actions:
            return "unavailable"
        return self._skip() or ("busy" if self._power.busy else None)

    def _asleep(self) -> float:
        return self._clock.elapsed() - self._clock.awake()

    def _note_sleep(self) -> bool:
        """Whether the PC slept since the last look."""
        before, self._slept = self._slept, self._asleep()
        return self._slept - before > SLEPT_S

    # -- the record --------------------------------------------------------------------

    def _now_ms(self) -> int:
        return round(self._clock.wall() * 1000)

    async def _finish(self, t: _Timer, result: str, at: int | None = None) -> None:
        """With the lock held. A timer that ends stays ended even if that can't be saved: the
        next start would only report it."""
        level = logging.INFO if result in ("done", "accepted", "canceled") else logging.WARNING
        log.log(level, "sleep timer (%s) ended: %s", t.action, result)
        self._timer = None
        self._last = TimerOutcome(t.action, result, at if at is not None else self._now_ms())
        await self._save(None)
        self._on_change()

    async def _save(self, t: _Timer | None) -> bool:
        if self._path is None:
            return False
        record: dict[str, Any] = {"revision": t.revision if t is not None else self._revision}
        if t is not None:
            record |= {"id": t.id, "state": "executing" if t.executing else "running",
                       "action": t.action, "seconds": t.seconds, "ends_at": t.ends_at}
        if self._last is not None:
            record["last"] = asdict(self._last)
        try:
            await asyncio.to_thread(update_config_file, self._path, {CONFIG_KEY: record})
        except (OSError, ConfigError) as exc:
            log.warning("can't save the sleep timer: %s", exc)
            return False
        return True


def _read_record(record: Any) -> tuple[int, TimerOutcome | None, str | None, str]:
    """(revision, last, state, action) of a saved record. Whatever isn't valid counts as missing."""
    if not isinstance(record, dict):
        return 0, None, None, ""
    revision, last, state, action = (record.get(k) for k in ("revision", "last", "state", "action"))
    if type(revision) is not int or not 0 <= revision < MAX_REVISION:
        revision = 0
    outcome = None
    if (isinstance(last, dict) and last.get("action") in TIMER_ACTIONS
            and last.get("result") in TIMER_OUTCOMES and type(last.get("at")) is int):
        outcome = TimerOutcome(last["action"], last["result"], last["at"])
    if state not in ("running", "executing") or action not in TIMER_ACTIONS:
        return revision, outcome, None, ""
    return revision, outcome, state, action
