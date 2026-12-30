"""What the PC says about its sleep timer: window, tray menu and notifications."""
from __future__ import annotations

import time
from dataclasses import dataclass

from .protocol import TimerOutcome

ACTION_NAMES = {"sleep": "Sleep", "shutdown": "Shut down", "hibernate": "Hibernate"}
_WILL = {"sleep": "goes to sleep", "shutdown": "shuts down", "hibernate": "hibernates"}
WARN_S = 60
_ENDED = {
    "accepted": "Windows accepted the shutdown.",
    "blocked": "something held the shutdown up, probably an app with unsaved work.",
    "unverified": "it started, but what came of it is unknown.",
    "failed": "Windows refused.",
    "other_users": "Windows refused, because someone else is signed in.",
    "locked": "Windows refused, because the PC was locked.",
    "canceled": "canceled.",
    "interrupted": "it ended when PcRemote was closed.",
    "missed": "skipped, because the PC was asleep or too busy at that time.",
    "revoked": "canceled by a change of its permission or the PIN.",
    "display_trial": "skipped, because a display change was waiting for an answer.",
    "busy": "skipped, because another power command was running.",
    "not_saved": "skipped, because PcRemote could not save its settings.",
    "unavailable": "skipped, because this PC no longer offers it.",
}
_FINE = ("done", "accepted", "canceled")


@dataclass(frozen=True)
class TimerStatus:
    """The active timer as the window shows it; changes once a second."""

    id: str
    revision: int
    action: str
    seconds_left: int
    ends: str  # local time of day, "23:41"
    executing: bool = False

    @property
    def name(self) -> str:
        return ACTION_NAMES[self.action]

    @property
    def urgent(self) -> bool:
        return self.executing or self.seconds_left <= WARN_S

    @property
    def headline(self) -> str:
        if self.executing:
            return f"{self.name}: starting now"
        minutes, seconds = divmod(self.seconds_left, 60)
        hours, minutes = divmod(minutes, 60)
        left = f"{hours}:{minutes:02}:{seconds:02}" if hours else f"{minutes}:{seconds:02}"
        return f"{self.name} in {left}"

    @property
    def detail(self) -> str:
        return f"The PC {_WILL[self.action]} at {self.ends}. Save your work before that."

    @property
    def warning(self) -> str:
        return (f"The PC {_WILL[self.action]} in less than a minute. "
                "Save your work, or right-click this icon to cancel the timer.")

    @property
    def tray(self) -> str:
        return f"Sleep timer: {self.name} at {self.ends}"


def time_of_day(ms: int) -> str:
    return time.strftime("%H:%M", time.localtime(ms / 1000))


def ended(outcome: TimerOutcome) -> tuple[str, bool]:
    """(what became of the last timer, whether that is a problem)."""
    try:
        then = time.localtime(outcome.at / 1000)
        same_day = then[:3] == time.localtime()[:3]
        when = time.strftime("%H:%M" if same_day else "%d %b, %H:%M", then)
    except (OverflowError, OSError, ValueError):  # a record someone edited
        when = "earlier"
    what = (f"the PC {'hibernated' if outcome.action == 'hibernate' else 'went to sleep'}."
            if outcome.result == "done" else _ENDED.get(outcome.result, "it did not run."))
    return f"Last timer ({ACTION_NAMES[outcome.action]}, {when}): {what}", outcome.result not in _FINE
