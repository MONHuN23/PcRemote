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

from collections.abc import Sequence
from dataclasses import replace
from typing import Protocol

from .protocol import DisplayInfo

Rect = tuple[int, int, int, int]  # left, top, right, bottom (right/bottom exclusive, like RECT)


class DisplayProvider(Protocol):
    """Blocking access to the active displays (called from a worker thread)."""

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]: ...

    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]: ...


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
        self.calls = 0

    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]:
        for i, display in enumerate(self.displays):
            if display.id == display_id and display.brightness is not None:
                self.displays[i] = replace(display, brightness=value)
        return list(self.displays)

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
        self.calls += 1
        return list(self.displays)
