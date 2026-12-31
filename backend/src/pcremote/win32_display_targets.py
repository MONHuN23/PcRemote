"""Connected displays that are off, and switching to a whole layout (M8.7): CCD, pure ``ctypes``.

* ``list_targets`` asks for all possible paths (``QDC_ALL_PATHS``). That is expensive for
  Windows, so it runs only when the user opens the display setup or changes something there.
  Many paths belong to one monitor; they are merged by target, and the active one goes first.
* ``apply_layout`` turns on exactly the wanted displays: with the resolution and refresh rate
  that Windows remembers for this set (``SDC_TOPOLOGY_SUPPLIED``), or else with the modes that
  are on now and Windows' own choice for the new displays. Then it puts them in their places.
  No path or mode is ever kept from earlier: all of it comes from what the driver says now.

Nothing here is saved. The guard (``display_switch.py``) reads the result back and undoes it.
"""
from __future__ import annotations

import ctypes
import logging
import threading
import time
from collections import Counter
from dataclasses import dataclass, field, replace
from typing import Any

from .display_backend import DisplayChangeError, Layout, Source, assign_sources
from .display_geometry import arrange
from .display_profiles import MAX_SCREENS
from .protocol import DisplayTarget
from .win32_display import (
    DISPLAYCONFIG_DEVICE_INFO_HEADER,
    DISPLAYCONFIG_MODE_INFO,
    DISPLAYCONFIG_PATH_INFO,
    DISPLAYCONFIG_TARGET_MODE,
    ERROR_SUCCESS,
    LUID,
    UINT32,
    dedupe_names,
    luid_value,
    number_name,
)
from .win32_display_switch import (
    FLAGS_TRIAL,
    INVALID_IDX,
    SDC_APPLY,
    SDC_VALIDATE,
    ConfigSnapshot,
    check_cancel,
    copy_all,
    keep_paths,
    path_display_id,
    set_config,
    source_mode,
)

log = logging.getLogger("pcremote.display")

QDC_ALL_PATHS = 0x1
SDC_TOPOLOGY_SUPPLIED = 0x10
SDC_ALLOW_PATH_ORDER_CHANGES = 0x2000
# Only the paths are given; Windows takes the modes and positions from its own database.
FLAGS_REMEMBERED = SDC_TOPOLOGY_SUPPLIED | SDC_ALLOW_PATH_ORDER_CHANGES
DISPLAYCONFIG_PATH_ACTIVE = 0x1
DISPLAYCONFIG_PATH_SUPPORT_VIRTUAL_MODE = 0x8
DISPLAYCONFIG_TARGET_IS_HMD = 0x20
DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_PREFERRED_MODE = 3
SETTLE_S = 1.5  # Windows may list a new layout a little later
SETTLE_STEP_S = 0.1

_Config = tuple[list[DISPLAYCONFIG_PATH_INFO], list[DISPLAYCONFIG_MODE_INFO]]


class DISPLAYCONFIG_TARGET_PREFERRED_MODE(ctypes.Structure):
    _fields_ = [("header", DISPLAYCONFIG_DEVICE_INFO_HEADER), ("width", UINT32), ("height", UINT32),
                ("targetMode", DISPLAYCONFIG_TARGET_MODE)]


# ---- what is connected -----------------------------------------------------------

@dataclass
class _Monitor:
    """One connected monitor and the paths that lead to it."""

    id: str
    active: DISPLAYCONFIG_PATH_INFO | None = None
    paths: dict[Source, DISPLAYCONFIG_PATH_INFO] = field(default_factory=dict)

    @property
    def sources(self) -> tuple[Source, ...]:
        """The one in use first."""
        used = None if self.active is None else _source(self.active)
        return tuple(sorted(self.paths, key=lambda s: (s != used, s)))


def _source(path: DISPLAYCONFIG_PATH_INFO) -> Source:
    return luid_value(path.sourceInfo.adapterId), int(path.sourceInfo.id)


def merge_paths(paths: list[DISPLAYCONFIG_PATH_INFO]) -> list[_Monitor]:
    """One entry per connected monitor, the active ones first."""
    found: dict[str, _Monitor] = {}
    for p in paths:
        active = bool(p.flags & DISPLAYCONFIG_PATH_ACTIVE)
        if active and p.flags & DISPLAYCONFIG_PATH_SUPPORT_VIRTUAL_MODE:
            # Never asked for (QDC_VIRTUAL_MODE_AWARE): its mode numbers mean something else.
            raise OSError("QueryDisplayConfig returned virtual-mode paths")
        if not active and (not p.targetInfo.targetAvailable
                           or p.targetInfo.statusFlags & DISPLAYCONFIG_TARGET_IS_HMD):
            continue
        monitor = found.setdefault(path_display_id(p), _Monitor(path_display_id(p)))
        if active and monitor.active is None:
            monitor.active = monitor.paths[_source(p)] = p
        else:
            monitor.paths.setdefault(_source(p), p)
    return sorted(found.values(), key=lambda m: m.active is None)


def list_targets(provider: Any) -> list[DisplayTarget]:
    paths, modes = provider._query_config(QDC_ALL_PATHS)
    monitors = merge_paths(paths)[:MAX_SCREENS]
    places = {d[0]: d for d in _layout([m.active for m in monitors if m.active is not None], modes)}
    used = {_source(m.active) for m in monitors if m.active is not None}
    on, off = [], []
    for m in monitors:
        info = next(iter(m.paths.values())).targetInfo
        name, key = provider._target_name(info.adapterId, int(info.id))
        name = name.strip() or "Display"
        if m.active is not None:
            if name == "Display":  # many laptop panels: called like in the list of displays
                source = m.active.sourceInfo
                name = number_name(provider._source_name(source.adapterId, int(source.id)))
            _, x, y, width, height = places[m.id]
            on.append(DisplayTarget(m.id, name, "active", (x, y) == (0, 0), x, y, width, height,
                                    stable_key=key, sources=m.sources))
        else:
            width, height = _preferred_size(provider, info.adapterId, int(info.id))
            off.append(DisplayTarget(m.id, name, "available" if set(m.sources) - used else "busy",
                                     width=width, height=height, stable_key=key, sources=m.sources))
    on.sort(key=lambda t: (t.x or 0, t.y or 0, t.id))  # numbered like in the list of displays
    off.sort(key=lambda t: (t.name, t.id))
    keys = Counter(t.stable_key for t in (*on, *off))
    off = [replace(t, state="ambiguous") if t.stable_key is None or keys[t.stable_key] > 1 else t
           for t in off]
    return dedupe_names([*on, *off])


def _preferred_size(provider: Any, adapter: LUID, target_id: int) -> tuple[int | None, int | None]:
    packet = DISPLAYCONFIG_TARGET_PREFERRED_MODE()
    if (provider._device_info(packet, DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_PREFERRED_MODE,
                              adapter, target_id) and packet.width and packet.height):
        return int(packet.width), int(packet.height)
    return None, None


def _layout(paths: list[DISPLAYCONFIG_PATH_INFO], modes: list[DISPLAYCONFIG_MODE_INFO]) -> Layout:
    return ConfigSnapshot(tuple(paths), tuple(modes)).layout()


# ---- switching to a layout ---------------------------------------------------------

def apply_layout(provider: Any, layout: Layout, exact: bool = True,
                 cancel: threading.Event | None = None) -> None:
    """Exactly these displays on. ``exact=False``: the positions are a guess, so those that
    Windows remembers for this set of displays go first."""
    ids = [d[0] for d in layout]
    primary = next(d[0] for d in layout if d[1:3] == (0, 0))
    places = {d[0]: (d[1] or 0, d[2] or 0) for d in layout}
    paths, modes = provider._query_config(QDC_ALL_PATHS)
    chosen = choose_paths(paths, ids)
    active = sum(bool(p.flags & DISPLAYCONFIG_PATH_ACTIVE) for p in paths)
    if all(p.flags & DISPLAYCONFIG_PATH_ACTIVE for p in chosen):  # nothing comes on: one step
        _place(provider, keep_paths(chosen, modes), places, primary, cancel, always=active > len(chosen))
        return
    remembered = _turn_on(provider, chosen, modes, cancel)
    now = _wait_for(provider, ids, cancel)
    if now is None:
        return  # the guard looks, too, and undoes what wasn't asked for
    if remembered and not exact:
        places = {d[0]: (d[1] or 0, d[2] or 0) for d in _layout(*now)}
    try:
        _place(provider, now, places, primary, cancel)
    except DisplayChangeError as exc:
        # The right displays are on. The guard still goes back if the primary one is wrong.
        log.warning("could not move the displays to their places: %s", exc)


def choose_paths(paths: list[DISPLAYCONFIG_PATH_INFO], ids: list[str]) -> list[DISPLAYCONFIG_PATH_INFO]:
    """One path for each of these displays, every one with an output of its own."""
    monitors = {m.id: m for m in merge_paths(paths)}
    if any(i not in monitors for i in ids):
        raise DisplayChangeError("not_found")
    wanted = sorted((monitors[i] for i in ids), key=lambda m: m.active is None)
    sources = assign_sources([(m.id, m.sources) for m in wanted],
                             {m.id for m in wanted if m.active is not None})
    if len(sources) < len(wanted):
        raise DisplayChangeError("rejected", "the graphics card has no output left for a display")
    return [m.paths[sources[m.id]] for m in wanted]


def _turn_on(provider: Any, chosen: list[DISPLAYCONFIG_PATH_INFO], modes: list[DISPLAYCONFIG_MODE_INFO],
             cancel: threading.Event | None) -> bool:
    """These displays on and no other. True: as Windows remembers them, positions included."""
    bare = copy_all(chosen)
    for p in bare:
        p.flags |= DISPLAYCONFIG_PATH_ACTIVE
        p.sourceInfo.modeInfoIdx = p.targetInfo.modeInfoIdx = INVALID_IDX
    touched = False
    if set_config(provider, bare, [], SDC_VALIDATE | FLAGS_REMEMBERED) == ERROR_SUCCESS:
        check_cancel(cancel)
        touched = True
        rc = set_config(provider, bare, [], SDC_APPLY | FLAGS_REMEMBERED)
        if rc == ERROR_SUCCESS and _wait_for(provider, [path_display_id(p) for p in bare], cancel):
            return True
        log.info("Windows has no usable memory of this set of displays (%d)", rc)
    paths, kept_modes = keep_paths(chosen, modes)  # the new ones have no modes: Windows picks them
    for p in paths:
        p.flags |= DISPLAYCONFIG_PATH_ACTIVE
    known = {p.sourceInfo.modeInfoIdx: m for p in paths if (m := source_mode(p, kept_modes)) is not None}
    if known:  # one of them must be at (0, 0)
        spots = [(m.sourceMode.position.x, m.sourceMode.position.y) for m in known.values()]
        dx, dy = (0, 0) if (0, 0) in spots else min(spots)
        for m in known.values():
            m.sourceMode.position.x -= dx
            m.sourceMode.position.y -= dy
    _set(provider, paths, kept_modes, cancel, "failed" if touched else "rejected")
    return False


def _wait_for(provider: Any, ids: list[str], cancel: threading.Event | None) -> _Config | None:
    """What is on, once it is exactly these displays; None if that doesn't happen soon."""
    end = time.monotonic() + SETTLE_S
    while True:
        try:
            paths, modes = provider._query_config()
        except OSError as exc:
            log.info("Windows doesn't list the displays yet: %s", exc)
        else:
            now = _layout(paths, modes)
            if sorted(d[0] for d in now) == sorted(ids) and all(None not in d for d in now):
                return paths, modes
        check_cancel(cancel)
        if time.monotonic() >= end:
            return None
        time.sleep(SETTLE_STEP_S)


def _place(provider: Any, config: _Config, places: dict[str, tuple[int, int]], primary: str,
           cancel: threading.Event | None, always: bool = False) -> None:
    """Move these displays to their places. They keep their modes, whatever size was saved."""
    paths, modes = keep_paths(*config)
    now = _layout(paths, modes)
    if any(None in d for d in now):
        raise DisplayChangeError("failed", "a display has no source mode")
    goal = arrange([(d[0], *places[d[0]], d[3] or 1, d[4] or 1) for d in now], primary)
    if goal == now and not always:
        return
    spots = {d[0]: d[1:3] for d in goal}
    for p in paths:
        mode = source_mode(p, modes)
        assert mode is not None
        mode.sourceMode.position.x, mode.sourceMode.position.y = spots[path_display_id(p)]
    _set(provider, paths, modes, cancel, "rejected")


def _set(provider: Any, paths: list[Any], modes: list[Any], cancel: threading.Event | None,
         refused: str) -> None:
    rc = set_config(provider, paths, modes, SDC_VALIDATE | FLAGS_TRIAL)
    if rc != ERROR_SUCCESS:
        raise DisplayChangeError(refused, f"SetDisplayConfig(validate) refused ({rc})")
    check_cancel(cancel)
    rc = set_config(provider, paths, modes, SDC_APPLY | FLAGS_TRIAL)
    if rc != ERROR_SUCCESS:
        raise DisplayChangeError("failed", f"SetDisplayConfig(apply) failed ({rc})")
