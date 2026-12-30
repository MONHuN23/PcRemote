"""Display profiles (M8.7): what is saved, and where it goes on today's desk. Pure.

A profile remembers which monitors it uses (by the stable key that nicknames use, too), their
positions and the primary one. It never holds a display id, an adapter LUID or anything else
that Windows only gives out until the next restart. ``resolve`` looks the monitors up again
every time; one that is missing or can't be told apart makes the profile unusable, and no other
monitor ever takes its place.

``all`` ("All displays") is worked out from what is connected. Only its name, primary display
and, if the owner saved them, positions are stored.
"""
from __future__ import annotations

import logging
import re
import secrets
from collections import Counter
from collections.abc import Collection, Sequence
from dataclasses import asdict, dataclass, replace
from typing import Any

from .display_backend import Layout, Source, assign_sources
from .protocol import MAX_PROFILE_NAME_LEN, DisplayTarget, profile_name

log = logging.getLogger("pcremote.display")

MAX_PROFILES = 12
MAX_SCREENS = 16
MAX_KEY_LEN = 512
MAX_POSITION = 1_000_000
MAX_SIZE = 65_535
DEFAULT_SIZE = (1920, 1080)  # for the map, when a monitor doesn't say
ALL = "all"
ALL_NAME = "All displays"
NAMED = {"desktop": "desktop", "cinema": "cinema"}  # a new profile with this name gets this id


@dataclass(frozen=True)
class SavedScreen:
    key: str
    name: str  # to say what is missing
    x: int
    y: int
    width: int
    height: int


@dataclass(frozen=True)
class DisplayProfile:
    id: str
    name: str
    screens: tuple[SavedScreen, ...]
    primary: str = ""  # a screen's key; only ``all`` may have none


@dataclass(frozen=True)
class Arrangement:
    """The displays that should be on, and where. The one at (0, 0) is the primary display."""

    layout: Layout
    exact: bool = True  # False: a position is a guess, so what Windows remembers goes first

    @property
    def primary(self) -> str:
        return next(d[0] for d in self.layout if d[1:3] == (0, 0))


@dataclass(frozen=True)
class Resolved:
    state: str  # ready | missing | ambiguous | busy
    arrangement: Arrangement | None = None
    missing: tuple[tuple[str | None, str], ...] = ()  # key and name of displays it can't use


class ProfileError(Exception):
    """A profile can't be saved like this; ``result`` is the wire result."""

    def __init__(self, result: str) -> None:
        super().__init__(result)
        self.result = result


# ---- config.json -----------------------------------------------------------------

def read_profiles(value: Any) -> tuple[DisplayProfile, ...]:
    """The valid profiles of a config file. A broken one is left out, never repaired."""
    if not isinstance(value, list):
        log.warning("Ignoring display_profiles: expected a list")
        return ()
    out: list[DisplayProfile] = []
    for item in value:
        try:
            profile = _read_profile(item)
        except (KeyError, TypeError, ValueError):
            continue
        if (len(out) < MAX_PROFILES + 1 and find_profile(out, profile.id) is None
                and not name_taken(out, profile.name)):
            out.append(profile)
    if len(out) != len(value):
        log.warning("Ignoring invalid or excess display_profiles entries")
    return tuple(out)


def _read_profile(item: Any) -> DisplayProfile:
    profile_id, primary = item["id"], item.get("primary", "")
    if not isinstance(profile_id, str) or not re.fullmatch(r"[a-z0-9]{1,32}", profile_id):
        raise ValueError("id")
    if not isinstance(item["name"], str) or not isinstance(primary, str) or len(primary) > MAX_KEY_LEN:
        raise ValueError("name or primary")
    screens = tuple(_read_screen(s) for s in item["screens"])
    keys = [s.key for s in screens]
    if len(screens) > MAX_SCREENS or len(set(keys)) != len(keys):
        raise ValueError("screens")
    if profile_id != ALL and primary not in keys:  # also: no screens at all
        raise ValueError("primary")
    return DisplayProfile(profile_id, profile_name(item["name"]), screens, primary)


def _read_screen(item: Any) -> SavedScreen:
    numbers = [item[n] for n in ("x", "y", "width", "height")]
    x, y, width, height = numbers
    if (any(type(n) is not int for n in numbers) or max(abs(x), abs(y)) > MAX_POSITION
            or not 1 <= min(width, height) <= max(width, height) <= MAX_SIZE):
        raise ValueError("position")
    key, name = item["key"], item.get("name", "")
    if not isinstance(key, str) or not 1 <= len(key) <= MAX_KEY_LEN or not isinstance(name, str):
        raise ValueError("key")
    return SavedScreen(key, name[:128], x, y, width, height)


def profiles_to_json(profiles: Sequence[DisplayProfile]) -> list[dict[str, Any]]:
    return [{"id": p.id, "name": p.name, "primary": p.primary, "screens": [asdict(s) for s in p.screens]}
            for p in profiles]


def find_profile(profiles: Sequence[DisplayProfile], profile_id: str) -> DisplayProfile | None:
    return next((p for p in profiles if p.id == profile_id), None)


def name_taken(profiles: Sequence[DisplayProfile], name: str, but: str | None = None) -> bool:
    return any(p.name.casefold() == name.casefold() for p in profiles if p.id != but)


def with_all(profiles: Sequence[DisplayProfile]) -> tuple[DisplayProfile, ...]:
    """The saved profiles in their order, then ``all``, which always exists."""
    saved = [p for p in profiles if p.id != ALL]
    name = ALL_NAME
    if name_taken(saved, name):  # only by hand in config.json
        name = f"{ALL_NAME} 2"[:MAX_PROFILE_NAME_LEN]
    return (*saved, find_profile(profiles, ALL) or DisplayProfile(ALL, name, ()))


def store(profiles: Sequence[DisplayProfile], profile: DisplayProfile) -> tuple[DisplayProfile, ...]:
    """``profiles`` with ``profile`` in its old place, or at the end."""
    if name_taken(with_all(profiles), profile.name, but=profile.id):
        raise ProfileError("name_taken")
    if find_profile(profiles, profile.id) is not None:
        return tuple(profile if p.id == profile.id else p for p in profiles)
    if profile.id != ALL and sum(p.id != ALL for p in profiles) >= MAX_PROFILES:
        raise ProfileError("limit")
    return (*profiles, profile)


def new_id(profiles: Sequence[DisplayProfile], name: str) -> str:
    wanted = NAMED.get(name.casefold())
    if wanted is not None and find_profile(profiles, wanted) is None:
        return wanted
    return secrets.token_hex(8)


# ---- saving the layout that is on --------------------------------------------------

def capture(targets: Sequence[DisplayTarget], profile: DisplayProfile) -> DisplayProfile:
    """``profile`` with the displays that are on now; the current primary unless it fits still."""
    counts = Counter(t.stable_key for t in targets)
    on = [t for t in targets if t.state == "active"]
    screens = []
    for t in on:
        if (t.stable_key is None or counts[t.stable_key] > 1 or None in (t.x, t.y, t.width, t.height)
                or sum((o.x, o.y) == (t.x, t.y) for o in on) > 1):  # mirrored
            raise ProfileError("ambiguous")
        screens.append(SavedScreen(t.stable_key, t.name[:128], t.x or 0, t.y or 0,
                                   t.width or 1, t.height or 1))
    if not screens or len(screens) > MAX_SCREENS:
        raise ProfileError("ambiguous")
    primary = next((t.stable_key for t in on if t.primary), None) or screens[0].key
    keep = profile.primary if any(s.key == profile.primary for s in screens) else primary
    return replace(profile, screens=tuple(screens), primary=keep)


# ---- today's desk ------------------------------------------------------------------

def resolve(profile: DisplayProfile, profiles: Sequence[DisplayProfile],
            targets: Sequence[DisplayTarget]) -> Resolved:
    """What ``profile`` means for the displays that are connected now."""
    if profile.id == ALL:
        return _all_displays(profile, profiles, targets)
    found: list[DisplayTarget] = []
    missing, unclear = [], []
    for screen in profile.screens:
        match = [t for t in targets if t.stable_key == screen.key]
        if not match:
            missing.append(screen)
        elif len(match) > 1 or match[0].state == "ambiguous":
            unclear.append(screen)
        else:
            found.append(match[0])
    if missing or unclear:
        return Resolved("missing" if missing else "ambiguous", None,
                        tuple((s.key, s.name) for s in missing or unclear))
    if len(usable_together(found)) < len(found):
        return Resolved("busy")
    places = {s.key: s for s in profile.screens}
    boxes = []
    for t in found:
        s = places[t.stable_key or ""]
        width, height = _size(t, (s.width, s.height))
        boxes.append((t.id, s.x, s.y, width, height))
    primary = next(t.id for t in found if t.stable_key == profile.primary)
    return Resolved("ready", Arrangement(arrange(boxes, primary)))


def _all_displays(profile: DisplayProfile, profiles: Sequence[DisplayProfile],
                  targets: Sequence[DisplayTarget]) -> Resolved:
    clear = [t for t in targets if t.state != "ambiguous"]
    together = usable_together(clear)
    use = [t for t in clear if t.id in together]
    left_out = tuple((t.stable_key, t.name) for t in targets if t.id not in together)
    if not use:
        return Resolved("missing", None, left_out)
    # Start from the arrangement that knows most of them: the saved one, what is on, a profile.
    now = {t.id: (t.x or 0, t.y or 0) for t in use if t.state == "active"}
    maps = [_positions(profile, use), now,
            *(_positions(p, use) for p in profiles if p.id != ALL)]
    base = max(maps, key=len)  # the first of the longest
    primary = (next((t.id for t in use if profile.primary and t.stable_key == profile.primary), None)
               or next((t.id for t in use if t.primary), None) or next(iter(base), use[0].id))
    return Resolved("ready", _fill_in(use, base, primary, profiles), left_out)


def add_display(target: DisplayTarget, profiles: Sequence[DisplayProfile],
                targets: Sequence[DisplayTarget]) -> Arrangement | None:
    """What is on now plus ``target``. None if that can't be."""
    on = [t for t in targets if t.state == "active"]
    primary = next((t.id for t in on if t.primary), None)
    if target.state != "available" or primary is None:
        return None
    return _fill_in([*on, target], {t.id: (t.x or 0, t.y or 0) for t in on}, primary, profiles)


def _fill_in(use: Sequence[DisplayTarget], base: dict[str, tuple[int, int]], primary: str,
             profiles: Sequence[DisplayProfile]) -> Arrangement:
    """``base`` plus the others of ``use``: where a profile has them, else on the right."""
    places = dict(base)
    sizes = {t.id: _size(t) for t in use}
    for t in use:
        if t.id in places:
            continue
        for profile in profiles:
            known = _positions(profile, use)
            anchor = next((i for i in (primary, *places) if i in known and i in places), None)
            if t.id in known and anchor is not None:
                places[t.id] = (places[anchor][0] + known[t.id][0] - known[anchor][0],
                                places[anchor][1] + known[t.id][1] - known[anchor][1])
                break
        else:
            right = max((x + sizes[i][0] for i, (x, _) in places.items()), default=0)
            places[t.id] = (right, places[primary][1] if primary in places else 0)
    boxes = [(t.id, *places[t.id], *sizes[t.id]) for t in use]
    return Arrangement(arrange(boxes, primary), exact=len(base) == len(use))


def _positions(profile: DisplayProfile, use: Sequence[DisplayTarget]) -> dict[str, tuple[int, int]]:
    saved = {s.key: (s.x, s.y) for s in profile.screens}
    return {t.id: saved[t.stable_key] for t in use if t.stable_key in saved}


def _size(target: DisplayTarget, saved: tuple[int, int] | None = None) -> tuple[int, int]:
    """A display that is on keeps its resolution. Otherwise: as saved, or what it prefers."""
    own = (target.width, target.height) if target.width and target.height else None
    if target.state == "active":
        return own or saved or DEFAULT_SIZE
    return saved or own or DEFAULT_SIZE


def usable_together(targets: Sequence[DisplayTarget]) -> Collection[str]:
    """The ids of the displays that can be on at the same time; active ones come first."""
    options: list[tuple[str, tuple[Source, ...]]] = [
        (t.id, t.sources) for t in sorted(targets, key=lambda t: t.state != "active")]
    if any(not sources for _, sources in options):
        return {i for i, _ in options}  # the provider doesn't say (mock)
    return assign_sources(options, {t.id for t in targets if t.state == "active"}).keys()


def is_on(arrangement: Arrangement, targets: Sequence[DisplayTarget], *, positions: bool = False) -> bool:
    """Are exactly these displays on, with this primary one (and at these ``positions``)?"""
    on = [t for t in targets if t.state == "active"]
    if {t.id for t in on} != {d[0] for d in arrangement.layout}:
        return False
    if next((t.id for t in on if t.primary), None) != arrangement.primary:
        return False
    return not positions or not arrangement.exact or tuple(
        sorted((t.id, t.x, t.y, t.width, t.height) for t in on)) == arrangement.layout


# ---- geometry ----------------------------------------------------------------------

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
