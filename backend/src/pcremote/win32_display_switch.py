"""Switch the Windows display setup (M5.3): CCD ``SetDisplayConfig``, pure ``ctypes``.

* ``plan_config`` is the pure part (tested on every platform): from the active CCD
  paths/modes it keeps only the wanted paths, compacts the mode array and shifts all
  desktop positions so the primary display sits at (0, 0). The shift moves **every**
  active source, not just the new primary (a classic 2-monitor-only bug).
* Every change is validated first (``SDC_VALIDATE``) and applied with
  ``SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_ALLOW_CHANGES``; only ``commit_config`` saves.
  ``extend_all`` uses ``SDC_TOPOLOGY_EXTEND``: Windows recalls its last extended setup, which
  need not include every connected display.
* The snapshot is the active paths+modes before the change; ``restore`` re-applies it
  (that also re-enables displays the change switched off).
"""
from __future__ import annotations

import logging
import threading
from dataclasses import dataclass
from typing import Any

from .display_backend import DisplayChangeError, Layout
from .win32_display import (
    DISPLAYCONFIG_MODE_INFO,
    DISPLAYCONFIG_PATH_INFO,
    ERROR_SUCCESS,
    UINT32,
    luid_value,
    path_id,
)

log = logging.getLogger("pcremote.display")

SDC_TOPOLOGY_EXTEND = 0x4
SDC_USE_SUPPLIED_DISPLAY_CONFIG = 0x20
SDC_VALIDATE = 0x40
SDC_APPLY = 0x80
SDC_SAVE_TO_DATABASE = 0x200
SDC_ALLOW_CHANGES = 0x400
INVALID_IDX = 0xFFFFFFFF
MODE_INFO_TYPE_SOURCE = 1
# A trial layout is never saved: if PcRemote dies during the 15 s, Windows' own database still
# holds the old layout. ``commit_config`` saves it once the phone said Keep.
FLAGS_TRIAL = SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_ALLOW_CHANGES
FLAGS_SAVE = FLAGS_TRIAL | SDC_SAVE_TO_DATABASE


@dataclass(frozen=True)
class ConfigSnapshot:
    paths: tuple[DISPLAYCONFIG_PATH_INFO, ...]
    modes: tuple[DISPLAYCONFIG_MODE_INFO, ...]

    def layout(self) -> Layout:
        out: list[tuple[str, int | None, int | None, int | None, int | None]] = []
        for p in self.paths:
            i = p.sourceInfo.modeInfoIdx
            if i == INVALID_IDX or i >= len(self.modes):
                out.append((path_display_id(p), None, None, None, None))
                continue
            m = self.modes[i].sourceMode
            out.append((path_display_id(p), int(m.position.x), int(m.position.y),
                        int(m.width), int(m.height)))
        return tuple(sorted(out, key=repr))


def _copy(items: Any) -> list[Any]:
    return [type(x).from_buffer_copy(x) for x in items]


def path_display_id(path: DISPLAYCONFIG_PATH_INFO) -> str:
    t = path.targetInfo
    return path_id(luid_value(t.adapterId), int(t.id))


def plan_config(
    paths: Any, modes: Any, action: str, display_id: str | None,
) -> tuple[list[DISPLAYCONFIG_PATH_INFO], list[DISPLAYCONFIG_MODE_INFO]]:
    """New (paths, modes) for ``only`` / ``disable`` / ``set_primary`` (inputs untouched)."""
    paths, modes = _copy(paths), _copy(modes)
    target = [p for p in paths if path_display_id(p) == display_id]
    if not target:
        raise DisplayChangeError("not_found")
    if action == "only":
        kept = target
    elif action == "disable":
        kept = [p for p in paths if path_display_id(p) != display_id]
    elif action == "set_primary":
        kept = paths
    else:
        raise DisplayChangeError("rejected", f"unsupported action {action!r}")
    if not kept:
        raise DisplayChangeError("last_display")

    new_modes: list[DISPLAYCONFIG_MODE_INFO] = []
    remap: dict[int, int] = {}

    def keep_mode(idx: int) -> int:
        if idx == INVALID_IDX or idx >= len(modes):
            return INVALID_IDX
        if idx not in remap:
            remap[idx] = len(new_modes)
            new_modes.append(modes[idx])
        return remap[idx]

    for p in kept:
        p.sourceInfo.modeInfoIdx = keep_mode(p.sourceInfo.modeInfoIdx)
        p.targetInfo.modeInfoIdx = keep_mode(p.targetInfo.modeInfoIdx)

    def source_mode(path: DISPLAYCONFIG_PATH_INFO) -> DISPLAYCONFIG_MODE_INFO | None:
        i = path.sourceInfo.modeInfoIdx
        return new_modes[i] if i != INVALID_IDX else None

    sources = {id(m): m for p in kept if (m := source_mode(p)) is not None}
    if not sources:
        raise DisplayChangeError("failed", "no source modes to position")
    if action == "disable":
        if any((m.sourceMode.position.x, m.sourceMode.position.y) == (0, 0) for m in sources.values()):
            pivot = (0, 0)
        else:  # the primary went away: the top-left-most remaining display takes (0, 0)
            first = min(sources.values(), key=lambda m: (m.sourceMode.position.x, m.sourceMode.position.y))
            pivot = (first.sourceMode.position.x, first.sourceMode.position.y)
    else:
        mode = source_mode(target[0])
        if mode is None:
            raise DisplayChangeError("failed", "target has no source mode")
        pivot = (mode.sourceMode.position.x, mode.sourceMode.position.y)
    for m in sources.values():
        m.sourceMode.position.x -= pivot[0]
        m.sourceMode.position.y -= pivot[1]
    return kept, new_modes


# ---- Win32 calls ---------------------------------------------------------------

def _set_config(provider: Any, paths: list[Any], modes: list[Any], flags: int) -> int:
    n_p, n_m = len(paths), len(modes)
    p_arr = (DISPLAYCONFIG_PATH_INFO * max(1, n_p))(*paths)
    m_arr = (DISPLAYCONFIG_MODE_INFO * max(1, n_m))(*modes)
    return int(provider.user32.SetDisplayConfig(UINT32(n_p), p_arr, UINT32(n_m), m_arr, UINT32(flags)))


def _check_cancel(cancel: threading.Event | None) -> None:
    if cancel is not None and cancel.is_set():
        raise DisplayChangeError("failed", "cancelled before SDC_APPLY")


def commit_config(provider: Any, snap: ConfigSnapshot) -> None:
    """Save this layout, which is on now, to Windows' database (after the user said Keep)."""
    rc = _set_config(provider, _copy(snap.paths), _copy(snap.modes), SDC_APPLY | FLAGS_SAVE)
    if rc != ERROR_SUCCESS:
        raise OSError(f"SetDisplayConfig(save) failed ({rc})")


def snapshot(provider: Any) -> ConfigSnapshot:
    paths, modes = provider._query_config()
    return ConfigSnapshot(tuple(_copy(paths)), tuple(_copy(modes)))


def apply_change(provider: Any, action: str, display_id: str | None,
                 cancel: threading.Event | None = None) -> None:
    u = provider.user32
    if action == "extend_all":
        _check_cancel(cancel)
        rc = u.SetDisplayConfig(UINT32(0), None, UINT32(0), None, UINT32(SDC_APPLY | SDC_TOPOLOGY_EXTEND))
        if rc != ERROR_SUCCESS:
            raise DisplayChangeError("failed", f"SetDisplayConfig(extend) failed ({rc})")
        return
    paths, modes = provider._query_config()
    new_paths, new_modes = plan_config(paths, modes, action, display_id)
    rc = _set_config(provider, new_paths, new_modes, SDC_VALIDATE | FLAGS_TRIAL)
    if rc != ERROR_SUCCESS:
        raise DisplayChangeError("rejected", f"SetDisplayConfig(validate) refused ({rc})")
    _check_cancel(cancel)  # the guard gave up (timeout) and is restoring: don't apply late
    rc = _set_config(provider, new_paths, new_modes, SDC_APPLY | FLAGS_TRIAL)
    if rc != ERROR_SUCCESS:
        raise DisplayChangeError("failed", f"SetDisplayConfig(apply) failed ({rc})")


def restore(provider: Any, snap: ConfigSnapshot) -> None:
    rc = _set_config(provider, _copy(snap.paths), _copy(snap.modes), SDC_APPLY | FLAGS_TRIAL)
    if rc != ERROR_SUCCESS:
        raise OSError(f"SetDisplayConfig(restore) failed ({rc})")
