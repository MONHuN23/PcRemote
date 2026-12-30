"""Where displays may be: next to each other, without gaps or overlaps (M8.7). Pure."""
from __future__ import annotations

from collections.abc import Sequence

from .display_backend import Layout

_Box = tuple[str, int, int, int, int]  # id, x, y, width, height


def arrange(boxes: Sequence[_Box], primary: str) -> Layout:
    """The boxes with ``primary`` at (0, 0), without gaps or overlaps (Windows allows neither).

    Positions that fit stay as they are. Otherwise each display moves as little as possible,
    starting next to the primary one.
    """
    origin = next(b for b in boxes if b[0] == primary)
    moved = [(i, x - origin[1], y - origin[2], w, h) for i, x, y, w, h in boxes]
    if not _fits(moved):
        def distance(b: _Box) -> tuple[int, str]:
            return (abs(2 * b[1] + b[3] - origin[3]) + abs(2 * b[2] + b[4] - origin[4]), b[0])

        moved.sort(key=lambda b: (b[0] != primary, distance(b)))
        placed: list[_Box] = []
        for box in moved:
            placed.append(_dock(box, placed))
        moved = placed
    return tuple(sorted(moved))


def _overlap(a: _Box, b: _Box) -> bool:
    return a[1] < b[1] + b[3] and b[1] < a[1] + a[3] and a[2] < b[2] + b[4] and b[2] < a[2] + a[4]


def _touch(a: _Box, b: _Box) -> bool:
    return (a[1] <= b[1] + b[3] and b[1] <= a[1] + a[3]
            and a[2] <= b[2] + b[4] and b[2] <= a[2] + a[4])


def _fits(boxes: Sequence[_Box]) -> bool:
    if any(_overlap(a, b) for i, a in enumerate(boxes) for b in boxes[:i]):
        return False
    reached, rest = [boxes[0]], list(boxes[1:])
    for box in reached:  # grows while we go through it
        reached += [b for b in rest if _touch(box, b)]
        rest = [b for b in rest if b not in reached]
    return not rest


def _dock(box: _Box, placed: Sequence[_Box]) -> _Box:
    """``box`` at the nearest spot that touches a placed one and covers none."""
    if not placed:
        return box
    i, x, y, w, h = box
    spots = [(x, y)] if any(_touch(box, p) for p in placed) else []
    for _, px, py, pw, ph in placed:
        beside = min(max(y, py - h + 1), py + ph - 1)
        above = min(max(x, px - w + 1), px + pw - 1)
        spots += [(px + pw, beside), (px - w, beside), (above, py + ph), (above, py - h)]
    # Never empty: nothing is to the right of the rightmost one.
    free = [(i, sx, sy, w, h) for sx, sy in spots
            if not any(_overlap((i, sx, sy, w, h), p) for p in placed)]
    return min(free, key=lambda b: abs(b[1] - x) + abs(b[2] - y))
