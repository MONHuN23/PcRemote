"""The Windows side of one display change (M8.2): apply, check, save, go back.

``change``, ``keep`` and ``go_back`` run on the guard's worker thread (``display_switch.py``).
An answer from Windows is never taken as the outcome: each of them ends with a look at the
displays and says what they show.
"""
from __future__ import annotations

import logging
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

from .display_backend import DisplayChangeError, DisplayProvider, Layout, layout_of, same_displays
from .display_profiles import Arrangement

log = logging.getLogger("pcremote.display")

SETTLE_S = 1.5  # Windows may list a new layout a little later
SETTLE_STEP_S = 0.1


@dataclass(frozen=True)
class Outcome:
    result: str  # wire ``result``
    detail: str | None = None  # wire ``change_detail``


class Trial:
    def __init__(self, provider: DisplayProvider, action: str, display_id: str | None,
                 clock: Callable[[], float], arrangement: Arrangement | None = None) -> None:
        self.provider, self.clock = provider, clock
        self.action, self.display_id = action, display_id
        self.arrangement = arrangement  # ``enable`` and ``profile``: all that should be on (M8.7)
        self.cancel = threading.Event()  # go back, whatever is running
        self.deadline: float | None = None  # on ``clock``; set once the user is asked
        self.touched = False  # the displays may have changed
        self.before: Layout = ()
        self.wanted: Layout = ()  # the new layout the user is asked about
        self.goal: Layout = ()  # which of the two should be on now
        self.seen: Layout | None = None  # the last look
        self._snapshot: Any = None  # what to go back to

    def change(self) -> Outcome:
        """``pending`` once the change is really on; anything else has been undone."""
        self._snapshot = look(self.provider)
        if self._snapshot is None:
            return Outcome("failed")
        self.before = layout_of(self._snapshot)
        if self.cancel.is_set():
            return Outcome("reverted")
        self.touched = True
        try:
            if self.arrangement is not None:
                self.provider.apply_layout(self.arrangement.layout, self.arrangement.exact, self.cancel)
            else:
                self.provider.apply_change(self.action, self.display_id, self.cancel)
        except DisplayChangeError as exc:
            if exc.result != "failed":  # refused before anything changed
                self.touched = False
                return Outcome(exc.result)
            log.warning("display change failed: %s", exc)
        except Exception as exc:
            log.warning("display change failed: %r", exc)
        else:
            self._look_until(self._carried_out)
            if self.seen is not None and self._carried_out(self.seen):
                self.wanted = self.seen
                if not self.cancel.is_set():
                    return Outcome("pending", self._adjusted())
            elif self.action == "extend_all" and self.seen == self.before:
                self.touched = False
                return Outcome("no_change")
            else:
                log.warning("Windows did not carry out the display change: %s", self.seen)
        back = self.go_back()
        return Outcome("failed") if back.result == "reverted" and not self.cancel.is_set() else back

    def keep(self) -> Outcome:
        """Save the new layout, unless it is too late or something else is on by now."""
        assert self.deadline is not None
        self.goal = self.wanted
        snapshot = self._look_until(self._as_wanted)
        # The last moment to say no. What is saved is exactly what was just read.
        if self.cancel.is_set():
            return self.go_back()
        if self.clock() >= self.deadline:
            return self.go_back("expired")
        if self.seen is None or not self._as_wanted(self.seen):
            return self.go_back("screens_changed")
        saved = True
        try:
            self.provider.commit_config(snapshot)
        except Exception as exc:
            saved = False
            log.warning("could not save the display layout: %r", exc)
        self._look_until(self._as_wanted)
        if self.seen is not None and self._as_wanted(self.seen):
            return Outcome("confirmed", None if saved else "temporary")
        if saved:  # going back now would only last until the next restart
            return Outcome("failed", "unverified")
        return self.go_back("screens_changed")

    def go_back(self, why: str | None = None) -> Outcome:
        self.goal = self.before
        try:
            self.provider.restore_config(self._snapshot)
        except Exception as exc:
            log.warning("restoring the display layout failed: %r", exc)
        self._look_until(lambda layout: layout == self.before)
        if self.seen == self.before:
            return Outcome("reverted", why)
        return Outcome("failed", "unverified" if self.seen is None else "not_restored")

    def _adjusted(self) -> str | None:
        """Did Windows choose other sizes or positions than the profile has?"""
        wanted = self.arrangement
        return "adjusted" if wanted is not None and wanted.exact and self.wanted != wanted.layout else None

    def _carried_out(self, now: Layout) -> bool:
        """Do the displays show what was asked for? Windows may adjust positions and modes."""
        if self.arrangement is not None:
            return same_displays(now, self.arrangement.layout)
        if self.action == "extend_all":
            return now != self.before
        before, after = {d[0] for d in self.before}, {d[0] for d in now}
        if self.action == "only":
            return after == {self.display_id}
        if self.action == "disable":
            return after == before - {self.display_id}
        return after == before and any(d[:3] == (self.display_id, 0, 0) for d in now)

    def _as_wanted(self, now: Layout) -> bool:
        return same_displays(now, self.wanted)

    def _look_until(self, fits: Callable[[Layout], bool]) -> Any:
        """Look (``seen``) until the displays fit or ``SETTLE_S`` is over; the last snapshot."""
        end = time.monotonic() + SETTLE_S
        while True:
            snapshot = look(self.provider)
            self.seen = None if snapshot is None else layout_of(snapshot)
            if (self.seen is not None and fits(self.seen)) or time.monotonic() >= end:
                return snapshot
            time.sleep(SETTLE_STEP_S)


def look(provider: DisplayProvider) -> Any:
    """A snapshot of the displays that are on, or None if Windows doesn't say."""
    try:
        return provider.snapshot_config()
    except Exception as exc:
        log.warning("reading the display layout failed: %r", exc)
        return None
