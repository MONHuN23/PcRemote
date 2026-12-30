"""Multi-monitor seam: list the PC's displays, jump the cursor to one, lock it there.

The Windows side (CCD + ``GetMonitorInfoW``) lives in ``win32_display.py``; this
module holds the OS-independent parts so they are unit-tested on Linux:

* blocking display enumeration and brightness writes on workers,
* pure geometry helpers (centre, rect, which display holds a point, clamping),
* ``MockDisplayController``: a fixed 3-display mixed-DPI desk for tests and ``--dry-run``.

The cursor itself is moved by the ``InputBackend`` (``warp_cursor`` /
``set_cursor_lock``), so the lock clamp runs inside the input layer with a cached
rectangle and no per-move display query.
"""
from __future__ import annotations

import threading
from collections.abc import Sequence
from dataclasses import replace
from typing import Any, Protocol

from .protocol import DisplayInfo

Rect = tuple[int, int, int, int]  # left, top, right, bottom (right/bottom exclusive, like RECT)
# The displays that are on, sorted by id: (id, x, y, width, height); None = Windows didn't say.
Layout = tuple[tuple[str, int | None, int | None, int | None, int | None], ...]


class DisplayProvider(Protocol):
    """Blocking access to the active displays (called from a worker thread)."""

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]: ...

    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]: ...

    # M5.3 display switching (providers without these simply don't offer it):
    def snapshot_config(self) -> Any: ...

    def apply_change(self, action: str, display_id: str | None,
                     cancel: threading.Event | None = None) -> None: ...  # only on trial

    def restore_config(self, snapshot: Any) -> None: ...

    def commit_config(self, snapshot: Any) -> None: ...  # save this layout (after "Keep")


# ---- pure helpers -------------------------------------------------------------

def display_rect(d: DisplayInfo) -> Rect:
    return (d.x, d.y, d.x + d.width, d.y + d.height)


def display_center(d: DisplayInfo) -> tuple[int, int]:
    return (d.x + d.width // 2, d.y + d.height // 2)


def contains(rect: Rect, x: int, y: int) -> bool:
    left, top, right, bottom = rect
    return left <= x < right and top <= y < bottom


def clamp_point(x: int, y: int, rect: Rect) -> tuple[int, int]:
    """Nearest pixel inside ``rect`` (right/bottom exclusive)."""
    left, top, right, bottom = rect
    return (min(max(x, left), right - 1), min(max(y, top), bottom - 1))


def display_at(displays: Sequence[DisplayInfo], point: tuple[int, int] | None) -> DisplayInfo | None:
    """The display that holds ``point`` (None if no point or it is off every display)."""
    if point is None:
        return None
    for d in displays:
        if contains(display_rect(d), point[0], point[1]):
            return d
    return None


def find_display(displays: Sequence[DisplayInfo], display_id: str) -> DisplayInfo | None:
    return next((d for d in displays if d.id == display_id), None)


def sort_displays(displays: Sequence[DisplayInfo]) -> list[DisplayInfo]:
    """Left to right, then top to bottom: the order the phone lists them in."""
    return sorted(displays, key=lambda d: (d.x, d.y, d.id))


# ---- display switching (M5.3) -------------------------------------------------

class DisplayChangeError(Exception):
    """A display change was refused; ``result`` is the wire result string."""

    def __init__(self, result: str, message: str = "") -> None:
        super().__init__(message or result)
        self.result = result


def check_change(displays: Sequence[DisplayInfo], action: str, display_id: str | None) -> str | None:
    """Wire result that rejects the change, or None when it may go ahead.

    Invariant: at least one display stays active (``last_display``).
    """
    if action == "extend_all":
        return None
    target = find_display(displays, display_id) if display_id else None
    if target is None:
        return "not_found"
    if action == "disable" and len(displays) <= 1:
        return "last_display"
    if action == "only" and len(displays) == 1:
        return "no_change"
    if action == "set_primary" and target.primary:
        return "no_change"
    return None


def layout_after(displays: Sequence[DisplayInfo], action: str, display_id: str | None) -> list[DisplayInfo]:
    """The desk after ``only`` / ``disable`` / ``set_primary`` (mock and tests).

    The primary display always sits at (0, 0): every remaining display shifts by the
    same amount, so relative positions stay intact.
    """
    reason = check_change(displays, action, display_id)
    if reason is not None and reason != "no_change":
        raise DisplayChangeError(reason)
    kept = list(displays)
    pivot: DisplayInfo | None = find_display(displays, display_id) if display_id else None
    if action == "only" and pivot is not None:
        kept = [pivot]
    elif action == "disable" and pivot is not None:
        kept = [d for d in displays if d.id != pivot.id]
        pivot = next((d for d in kept if (d.x, d.y) == (0, 0)), None) or sort_displays(kept)[0]
    if pivot is None:
        return kept
    return [replace(d, x=d.x - pivot.x, y=d.y - pivot.y, primary=d.id == pivot.id) for d in kept]


def layout_of(snapshot: Any) -> Layout:
    """What a ``snapshot_config`` result says is on (equal = nothing changed)."""
    if isinstance(snapshot, list):  # the mock's
        return tuple(sorted((d.id, d.x, d.y, d.width, d.height) for d in snapshot))
    layout: Layout = snapshot.layout()
    return layout


def same_displays(a: Layout, b: Layout) -> bool:
    """The same displays are on with the same one as primary, which sits at (0, 0)."""
    return [(d[0], d[1:3] == (0, 0)) for d in a] == [(d[0], d[1:3] == (0, 0)) for d in b]


# ---- mock ---------------------------------------------------------------------

# Two desk monitors (left 100 %, middle primary 125 %) and a 4K TV on the right at 200 %.
MOCK_DISPLAYS: tuple[DisplayInfo, ...] = (
    DisplayInfo("mock-left", "DELL U2719D", -2560, 0, 2560, 1440, 1.0, 60.0,
                can_rename=True, brightness=40, stable_key="mock:left"),
    DisplayInfo("mock-main", "LG 27GL850", 0, 0, 2560, 1440, 1.25, 144.0, primary=True,
                can_rename=True, brightness=65, stable_key="mock:main"),
    DisplayInfo("mock-tv", "TCL TV", 2560, 0, 3840, 2160, 2.0, 60.0,
                can_rename=True, stable_key="mock:tv"),
)


class MockDisplayController:
    """``DisplayProvider`` with a fixed desk (tests and ``--dry-run``; touches no OS API)."""

    def __init__(self, displays: Sequence[DisplayInfo] = MOCK_DISPLAYS) -> None:
        self.displays = list(displays)
        self.all_displays = list(displays)  # what "extend all" brings back
        self.calls = 0
        self.applied: list[tuple[str, str | None]] = []
        self.restored = 0
        self.committed = 0
        self.fail_apply: str | None = None  # set to a wire result to make apply_change refuse

    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]:
        for i, display in enumerate(self.displays):
            if display.id == display_id and display.brightness is not None:
                self.displays[i] = replace(display, brightness=value)
        return list(self.displays)

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
        self.calls += 1
        return list(self.displays)

    def snapshot_config(self) -> list[DisplayInfo]:
        return list(self.displays)

    def commit_config(self, snapshot: list[DisplayInfo]) -> None:
        self.committed += 1

    def apply_change(self, action: str, display_id: str | None,
                     cancel: threading.Event | None = None) -> None:
        if self.fail_apply is not None:
            raise DisplayChangeError(self.fail_apply)
        if action == "extend_all":
            self.displays = list(self.all_displays)
        else:
            self.displays = layout_after(self.displays, action, display_id)
        self.applied.append((action, display_id))

    def restore_config(self, snapshot: list[DisplayInfo]) -> None:
        self.displays = list(snapshot)
        self.restored += 1
