"""Active displays on Windows: CCD names/ids + ``GetMonitorInfoW`` rects, pure ``ctypes``.

* CCD (``GetDisplayConfigBufferSizes`` / ``QueryDisplayConfig`` /
  ``DisplayConfigGetDeviceInfo``) gives each active path's EDID friendly name
  ("TCL TV"), refresh rate, GDI source name (``\\\\.\\DISPLAY3``), the current
  id ``(adapter LUID, target id)``, and a separate key for persistent nicknames.
  ``\\\\.\\DISPLAYn`` numbers can change when a display is plugged in, so the
  provider uses them only when CCD is unavailable.
* ``EnumDisplayMonitors`` + ``GetMonitorInfoW`` + ``GetDpiForMonitor`` give the
  rectangle (physical pixels under Per-Monitor DPI Awareness V2), primary flag
  and scale, matched to the CCD path by GDI device name.

Brightness uses DXVA2 without changing display topology. Strings are
read from ``c_uint16`` arrays (not ``c_wchar``, which is 4 bytes on Linux) so the
struct sizes are checked on every platform.
"""
from __future__ import annotations

import ctypes
import logging
import re
import sys
import threading
import time
from collections import Counter
from collections.abc import Callable, Sequence
from dataclasses import dataclass, replace
from typing import Any, TypeVar

from .display_backend import Layout, Rect, sort_displays
from .protocol import DisplayInfo, DisplayTarget
from .win32_brightness import brightness, forget_ranges, panel_brightness, panel_instance

log = logging.getLogger("pcremote.display")

LONG = ctypes.c_int32
UINT32 = ctypes.c_uint32
UINT16 = ctypes.c_uint16

QDC_ONLY_ACTIVE_PATHS = 0x2
DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME = 1
DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME = 2
DISPLAYCONFIG_EDID_IDS_VALID = 0x4
ERROR_SUCCESS = 0
ERROR_INSUFFICIENT_BUFFER = 122
MONITORINFOF_PRIMARY = 0x1
MDT_EFFECTIVE_DPI = 0
BASE_DPI = 96
MAX_CONFIG_ITEMS = 4096  # sources x targets of every graphics card; real ones stay far below
SLOW_READ_S = 0.5  # a failed brightness read that took this long is not repeated...
SLOW_RETRY_S = 60.0  # ...for this long: one bad monitor must not delay every list


class LUID(ctypes.Structure):
    _fields_ = [("LowPart", UINT32), ("HighPart", LONG)]


class DISPLAYCONFIG_RATIONAL(ctypes.Structure):
    _fields_ = [("Numerator", UINT32), ("Denominator", UINT32)]


class DISPLAYCONFIG_PATH_SOURCE_INFO(ctypes.Structure):
    _fields_ = [("adapterId", LUID), ("id", UINT32), ("modeInfoIdx", UINT32),
                ("statusFlags", UINT32)]


class DISPLAYCONFIG_PATH_TARGET_INFO(ctypes.Structure):
    _fields_ = [
        ("adapterId", LUID), ("id", UINT32), ("modeInfoIdx", UINT32),
        ("outputTechnology", UINT32), ("rotation", UINT32), ("scaling", UINT32),
        ("refreshRate", DISPLAYCONFIG_RATIONAL), ("scanLineOrdering", UINT32),
        ("targetAvailable", LONG), ("statusFlags", UINT32),
    ]


class DISPLAYCONFIG_PATH_INFO(ctypes.Structure):
    _fields_ = [("sourceInfo", DISPLAYCONFIG_PATH_SOURCE_INFO),
                ("targetInfo", DISPLAYCONFIG_PATH_TARGET_INFO), ("flags", UINT32)]


class DISPLAYCONFIG_2DREGION(ctypes.Structure):
    _fields_ = [("cx", UINT32), ("cy", UINT32)]


class DISPLAYCONFIG_VIDEO_SIGNAL_INFO(ctypes.Structure):
    _fields_ = [
        ("pixelRate", ctypes.c_uint64), ("hSyncFreq", DISPLAYCONFIG_RATIONAL),
        ("vSyncFreq", DISPLAYCONFIG_RATIONAL), ("activeSize", DISPLAYCONFIG_2DREGION),
        ("totalSize", DISPLAYCONFIG_2DREGION), ("videoStandard", UINT32),
        ("scanLineOrdering", UINT32),
    ]


class DISPLAYCONFIG_TARGET_MODE(ctypes.Structure):
    _fields_ = [("targetVideoSignalInfo", DISPLAYCONFIG_VIDEO_SIGNAL_INFO)]


class POINTL(ctypes.Structure):
    _fields_ = [("x", LONG), ("y", LONG)]


class RECTL(ctypes.Structure):
    _fields_ = [("left", LONG), ("top", LONG), ("right", LONG), ("bottom", LONG)]


class DISPLAYCONFIG_SOURCE_MODE(ctypes.Structure):
    _fields_ = [("width", UINT32), ("height", UINT32), ("pixelFormat", UINT32),
                ("position", POINTL)]


class DISPLAYCONFIG_DESKTOP_IMAGE_INFO(ctypes.Structure):
    _fields_ = [("PathSourceSize", POINTL), ("DesktopImageRegion", RECTL),
                ("DesktopImageClip", RECTL)]


class _MODE_UNION(ctypes.Union):
    _fields_ = [("targetMode", DISPLAYCONFIG_TARGET_MODE),
                ("sourceMode", DISPLAYCONFIG_SOURCE_MODE),
                ("desktopImageInfo", DISPLAYCONFIG_DESKTOP_IMAGE_INFO)]


class DISPLAYCONFIG_MODE_INFO(ctypes.Structure):
    _anonymous_ = ("u",)
    _fields_ = [("infoType", UINT32), ("id", UINT32), ("adapterId", LUID), ("u", _MODE_UNION)]


class DISPLAYCONFIG_DEVICE_INFO_HEADER(ctypes.Structure):
    _fields_ = [("type", UINT32), ("size", UINT32), ("adapterId", LUID), ("id", UINT32)]


class DISPLAYCONFIG_TARGET_DEVICE_NAME(ctypes.Structure):
    _fields_ = [
        ("header", DISPLAYCONFIG_DEVICE_INFO_HEADER), ("flags", UINT32),
        ("outputTechnology", UINT32), ("edidManufactureId", UINT16),
        ("edidProductCodeId", UINT16), ("connectorInstance", UINT32),
        ("monitorFriendlyDeviceName", UINT16 * 64), ("monitorDevicePath", UINT16 * 128),
    ]


class DISPLAYCONFIG_SOURCE_DEVICE_NAME(ctypes.Structure):
    _fields_ = [("header", DISPLAYCONFIG_DEVICE_INFO_HEADER),
                ("viewGdiDeviceName", UINT16 * 32)]


class RECT(ctypes.Structure):
    _fields_ = [("left", LONG), ("top", LONG), ("right", LONG), ("bottom", LONG)]


class MONITORINFOEXW(ctypes.Structure):
    _fields_ = [("cbSize", UINT32), ("rcMonitor", RECT), ("rcWork", RECT),
                ("dwFlags", UINT32), ("szDevice", UINT16 * 32)]


# x64 sizes from the Windows SDK headers (asserted in tests on every platform).
EXPECTED_SIZES: dict[type, int] = {
    LUID: 8, DISPLAYCONFIG_RATIONAL: 8, DISPLAYCONFIG_PATH_SOURCE_INFO: 20,
    DISPLAYCONFIG_PATH_TARGET_INFO: 48, DISPLAYCONFIG_PATH_INFO: 72,
    DISPLAYCONFIG_VIDEO_SIGNAL_INFO: 48, DISPLAYCONFIG_SOURCE_MODE: 20,
    DISPLAYCONFIG_DESKTOP_IMAGE_INFO: 40, DISPLAYCONFIG_MODE_INFO: 64,
    DISPLAYCONFIG_DEVICE_INFO_HEADER: 20, DISPLAYCONFIG_TARGET_DEVICE_NAME: 420,
    DISPLAYCONFIG_SOURCE_DEVICE_NAME: 84, MONITORINFOEXW: 104,
}


def wstr(arr: Any) -> str:
    """UTF-16 ``c_uint16`` array -> str, up to the first NUL."""
    return bytes(arr).decode("utf-16-le", errors="replace").split("\0", 1)[0]


# ---- pure assembly -------------------------------------------------------------

@dataclass(frozen=True)
class PathRecord:
    """One active CCD path (what QueryDisplayConfig + DisplayConfigGetDeviceInfo said)."""

    adapter: int  # adapter LUID as one 64-bit number
    target_id: int
    gdi_name: str  # \\.\DISPLAY3: the source this target shows
    friendly_name: str  # EDID name, "" for many laptop panels
    refresh_hz: float | None = None
    stable_key: str | None = None
    output_technology: int = -1


@dataclass(frozen=True)
class MonitorRecord:
    """One HMONITOR (EnumDisplayMonitors + GetMonitorInfoW + GetDpiForMonitor)."""

    gdi_name: str
    rect: Rect
    primary: bool = False
    scale: float = 1.0
    handle: int = 0


def luid_value(luid: LUID) -> int:
    return ((int(luid.HighPart) & 0xFFFFFFFF) << 32) | int(luid.LowPart)


def path_id(adapter: int, target_id: int) -> str:
    return f"{adapter:x}-{target_id:x}"


def monitor_key(target: DISPLAYCONFIG_TARGET_DEVICE_NAME) -> str | None:
    device_path = wstr(target.monitorDevicePath)
    if device_path:
        return device_path
    if target.flags & DISPLAYCONFIG_EDID_IDS_VALID:
        return (f"edid:{target.edidManufactureId:04x}:{target.edidProductCodeId:04x}:"
                f"{target.connectorInstance}")
    return None


def number_name(gdi_name: str) -> str:
    m = re.search(r"DISPLAY(\d+)$", gdi_name, re.IGNORECASE)
    return f"Display {m.group(1)}" if m else (gdi_name or "Display")


def refresh_hz(rate: DISPLAYCONFIG_RATIONAL) -> float | None:
    if not rate.Denominator or not rate.Numerator:
        return None
    return round(rate.Numerator / rate.Denominator, 2)


def build_displays(paths: Sequence[PathRecord], monitors: Sequence[MonitorRecord]) -> list[DisplayInfo]:
    """Join CCD paths and monitors by GDI name; sorted left to right.

    A monitor with no CCD path (CCD failed, e.g. some remote sessions) is still
    listed, with its GDI name as id. Clones (two targets on one source) share a rect.
    Duplicate names ("DELL U2720Q" twice) get " 2", " 3" appended.
    """
    by_gdi = {m.gdi_name.upper(): m for m in monitors}
    out: list[DisplayInfo] = []
    used: set[str] = set()
    for p in paths:
        mon = by_gdi.get(p.gdi_name.upper())
        if mon is None:
            continue  # path without a desktop (shouldn't happen for active paths)
        used.add(mon.gdi_name.upper())
        out.append(_info(path_id(p.adapter, p.target_id), p.friendly_name.strip()
                         or number_name(p.gdi_name), mon, p.refresh_hz, p.stable_key))
    for m in monitors:
        if m.gdi_name.upper() not in used:
            out.append(_info(m.gdi_name, number_name(m.gdi_name), m, None))
    # The EDID fallback can collide when identical monitors share a connector
    # instance across adapters. Suppress ambiguous keys for the whole list.
    counts = Counter(d.stable_key for d in out if d.stable_key is not None)
    for i, d in enumerate(out):
        if d.stable_key is not None and counts[d.stable_key] > 1:
            out[i] = replace(d, stable_key=None, can_rename=False)
    return dedupe_names(sort_displays(out))


def _info(display_id: str, name: str, mon: MonitorRecord, hz: float | None,
          stable_key: str | None = None) -> DisplayInfo:
    left, top, right, bottom = mon.rect
    return DisplayInfo(display_id, name, left, top, right - left, bottom - top,
                       mon.scale, hz, mon.primary, can_rename=stable_key is not None,
                       stable_key=stable_key)


_Named = TypeVar("_Named", DisplayInfo, DisplayTarget)


def dedupe_names(displays: list[_Named]) -> list[_Named]:
    seen: dict[str, int] = {}
    out = []
    for d in displays:
        n = seen.get(d.name, 0) + 1
        seen[d.name] = n
        out.append(d if n == 1 else replace(d, name=f"{d.name} {n}"))
    return out


# ---- Win32 calls ---------------------------------------------------------------

def load_display_libs() -> tuple[Any, Any]:
    """``user32`` (+ ``shcore`` or None) with typed prototypes. Windows only."""
    from .win32_input import load_win32_libs

    user32, shcore = load_win32_libs()  # also has SetProcessDpiAwarenessContext typed
    u = user32
    u.GetDisplayConfigBufferSizes.argtypes = (UINT32, ctypes.POINTER(UINT32), ctypes.POINTER(UINT32))
    u.GetDisplayConfigBufferSizes.restype = LONG
    u.QueryDisplayConfig.argtypes = (
        UINT32, ctypes.POINTER(UINT32), ctypes.POINTER(DISPLAYCONFIG_PATH_INFO),
        ctypes.POINTER(UINT32), ctypes.POINTER(DISPLAYCONFIG_MODE_INFO), ctypes.c_void_p,
    )
    u.QueryDisplayConfig.restype = LONG
    u.DisplayConfigGetDeviceInfo.argtypes = (ctypes.POINTER(DISPLAYCONFIG_DEVICE_INFO_HEADER),)
    u.DisplayConfigGetDeviceInfo.restype = LONG
    u.SetDisplayConfig.argtypes = (
        UINT32, ctypes.POINTER(DISPLAYCONFIG_PATH_INFO), UINT32,
        ctypes.POINTER(DISPLAYCONFIG_MODE_INFO), UINT32,
    )
    u.SetDisplayConfig.restype = LONG
    u.EnumDisplayMonitors.argtypes = (ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
                                      ctypes.c_ssize_t)
    u.EnumDisplayMonitors.restype = ctypes.c_int
    u.GetMonitorInfoW.argtypes = (ctypes.c_void_p, ctypes.POINTER(MONITORINFOEXW))
    u.GetMonitorInfoW.restype = ctypes.c_int
    return user32, shcore


class Win32DisplayProvider:
    """Windows CCD topology and per-panel DXVA2 brightness."""

    def __init__(self, *, user32: Any = None, shcore: Any = None,
                 clock: Callable[[], float] = time.monotonic) -> None:
        if user32 is None:
            if sys.platform != "win32":
                raise OSError("Win32DisplayProvider requires Windows; use --dry-run elsewhere")
            user32, shcore = load_display_libs()
            from .win32_input import init_dpi_awareness

            init_dpi_awareness(user32)  # physical pixels, same as the input layer
        self.user32 = user32
        self.shcore = shcore
        self._clock = clock
        self._brightness: dict[tuple[str, str | None], int | None] = {}
        self._wmi: dict[str, str] = {}
        self._skip_until: dict[str, float] = {}  # monitors that failed slowly
        self._monitor_lock = threading.Lock()  # one caller at a time talks to the monitors

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
        """``refresh_brightness=False`` never waits for a monitor and changes no stored value."""
        if not refresh_brightness:
            return self._with_brightness(lambda d, _handle, _panel: self._brightness.get((d.id, d.stable_key)))
        with self._monitor_lock:
            forget_ranges()
            self._wmi.clear()
            return self._remember(self._with_brightness(self._read))

    def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]:
        def write(display: DisplayInfo, handle: int, panel: str | None) -> int | None:
            previous = self._brightness.get((display.id, display.stable_key))
            if display.id != display_id:
                return previous
            if display.id in self._wmi:
                if not panel or panel != self._wmi[display.id] or previous is None:
                    return None
                level = panel_brightness(panel, value)
            elif panel and previous is None:
                return None
            else:
                level = brightness(handle, value)
            if level is not None:
                self._skip_until.pop(display.id, None)
            return level

        with self._monitor_lock:
            return self._remember(self._with_brightness(write))

    def _read(self, display: DisplayInfo, handle: int, panel: str | None) -> int | None:
        start = self._clock()
        if start < self._skip_until.get(display.id, start):
            return None
        self._skip_until.pop(display.id, None)
        level = brightness(handle)
        if level is None and panel:
            level = panel_brightness(panel)
            if level is not None:
                self._wmi[display.id] = panel
        now = self._clock()
        if level is None and now - start >= SLOW_READ_S:
            log.info("%s answers brightness requests slowly; not asking again for %.0f s",
                     display.name, SLOW_RETRY_S)
            self._skip_until[display.id] = now + SLOW_RETRY_S
        return level

    def _remember(self, displays: list[DisplayInfo]) -> list[DisplayInfo]:
        self._brightness = {(d.id, d.stable_key): d.brightness for d in displays}
        return displays

    def _with_brightness(self, level: Callable[[DisplayInfo, int, str | None], int | None]) -> list[DisplayInfo]:
        """The current displays, with ``level(display, handle)`` for each unambiguous panel."""
        monitors = self.monitors()
        try:
            paths = self.paths()
        except OSError as exc:
            log.warning("display names unavailable (CCD failed: %s); using Display 1/2/3", exc)
            paths = []
        displays = build_displays(paths, monitors)
        outputs = {path_id(p.adapter, p.target_id): p.output_technology for p in paths}
        counts = Counter((d.x, d.y) for d in displays)
        handles = {m.rect[:2]: m.handle for m in monitors}
        for i, display in enumerate(displays):
            pos = display.x, display.y
            handle = handles.get(pos)
            if handle and counts[pos] == 1:
                panel = panel_instance(display.stable_key, outputs.get(display.id, -1))
                displays[i] = replace(display, brightness=level(display, handle, panel))
        return displays

    # -- CCD -----------------------------------------------------------------------

    def paths(self) -> list[PathRecord]:
        raw = self._query_paths()
        out = []
        for p in raw:
            src, tgt = p.sourceInfo, p.targetInfo
            name, key = self._target_name(tgt.adapterId, int(tgt.id))
            out.append(PathRecord(
                adapter=luid_value(tgt.adapterId), target_id=int(tgt.id),
                gdi_name=self._source_name(src.adapterId, int(src.id)),
                friendly_name=name,
                refresh_hz=refresh_hz(tgt.refreshRate),
                stable_key=key,
                output_technology=int(tgt.outputTechnology),
            ))
        return out

    def _query_paths(self) -> list[DISPLAYCONFIG_PATH_INFO]:
        return self._query_config()[0]

    def _query_config(
        self, flags: int = QDC_ONLY_ACTIVE_PATHS,
    ) -> tuple[list[DISPLAYCONFIG_PATH_INFO], list[DISPLAYCONFIG_MODE_INFO]]:
        """The (active) paths and the modes they reference (copied out of the raw arrays)."""
        u = self.user32
        for _ in range(3):  # the topology can change between the two calls
            n_paths, n_modes = UINT32(0), UINT32(0)
            rc = u.GetDisplayConfigBufferSizes(flags, ctypes.byref(n_paths), ctypes.byref(n_modes))
            if rc != ERROR_SUCCESS:
                raise OSError(f"GetDisplayConfigBufferSizes failed ({rc})")
            if max(n_paths.value, n_modes.value) > MAX_CONFIG_ITEMS:
                raise OSError(f"Windows lists too many display paths ({n_paths.value})")
            paths = (DISPLAYCONFIG_PATH_INFO * max(1, n_paths.value))()
            modes = (DISPLAYCONFIG_MODE_INFO * max(1, n_modes.value))()
            rc = u.QueryDisplayConfig(flags, ctypes.byref(n_paths), paths,
                                      ctypes.byref(n_modes), modes, None)
            if rc == ERROR_INSUFFICIENT_BUFFER:
                continue
            if rc != ERROR_SUCCESS:
                raise OSError(f"QueryDisplayConfig failed ({rc})")
            return list(paths[: n_paths.value]), list(modes[: n_modes.value])
        raise OSError("QueryDisplayConfig kept changing size")

    # -- display switching (M5.3, see win32_display_switch.py) ---------------------

    def snapshot_config(self) -> Any:
        from .win32_display_switch import snapshot

        return snapshot(self)

    def apply_change(self, action: str, display_id: str | None, cancel: Any = None) -> None:
        from .win32_display_switch import apply_change

        apply_change(self, action, display_id, cancel)

    def commit_config(self, snapshot: Any) -> None:
        from .win32_display_switch import commit_config

        commit_config(self, snapshot)

    def restore_config(self, snapshot: Any) -> None:
        from .win32_display_switch import restore

        restore(self, snapshot)

    # -- display setup (M8.7, see win32_display_targets.py) --------------------------

    def list_targets(self) -> list[DisplayTarget]:
        from .win32_display_targets import list_targets

        return list_targets(self)

    def apply_layout(self, layout: Layout, exact: bool = True, cancel: Any = None) -> None:
        from .win32_display_targets import apply_layout

        apply_layout(self, layout, exact, cancel)

    def _device_info(self, packet: Any, kind: int, adapter: LUID, dev_id: int) -> bool:
        h = packet.header
        h.type, h.size, h.adapterId, h.id = kind, ctypes.sizeof(packet), adapter, dev_id
        rc = self.user32.DisplayConfigGetDeviceInfo(ctypes.byref(h))
        if rc != ERROR_SUCCESS:
            log.debug("DisplayConfigGetDeviceInfo(%d) failed (%d)", kind, rc)
        return bool(rc == ERROR_SUCCESS)

    def _source_name(self, adapter: LUID, source_id: int) -> str:
        pkt = DISPLAYCONFIG_SOURCE_DEVICE_NAME()
        if not self._device_info(pkt, DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME, adapter, source_id):
            return ""
        return wstr(pkt.viewGdiDeviceName)

    def _target_name(self, adapter: LUID, target_id: int) -> tuple[str, str | None]:
        pkt = DISPLAYCONFIG_TARGET_DEVICE_NAME()
        if not self._device_info(pkt, DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME, adapter, target_id):
            return "", None
        return wstr(pkt.monitorFriendlyDeviceName), monitor_key(pkt)

    # -- monitors --------------------------------------------------------------------

    def monitors(self) -> list[MonitorRecord]:
        handles: list[int] = []

        def collect(hmon: Any, _hdc: Any, _rect: Any, _data: Any) -> int:
            handles.append(int(hmon or 0))
            return 1

        proto = getattr(ctypes, "WINFUNCTYPE", ctypes.CFUNCTYPE)
        callback = proto(ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
                         ctypes.c_ssize_t)(collect)
        if not self.user32.EnumDisplayMonitors(None, None, callback, 0):
            raise OSError("EnumDisplayMonitors failed")
        out = []
        for hmon in handles:
            info = MONITORINFOEXW()
            info.cbSize = ctypes.sizeof(MONITORINFOEXW)
            if not self.user32.GetMonitorInfoW(hmon, ctypes.byref(info)):
                continue
            r = info.rcMonitor
            out.append(MonitorRecord(wstr(info.szDevice), (r.left, r.top, r.right, r.bottom),
                                     bool(info.dwFlags & MONITORINFOF_PRIMARY), self._scale(hmon), hmon))
        return out

    def _scale(self, hmon: int) -> float:
        if self.shcore is None:
            return 1.0
        dpi_x, dpi_y = ctypes.c_uint(0), ctypes.c_uint(0)
        hr = self.shcore.GetDpiForMonitor(hmon, MDT_EFFECTIVE_DPI, ctypes.byref(dpi_x),
                                          ctypes.byref(dpi_y))
        if hr != 0 or dpi_x.value == 0:
            return 1.0
        return round(dpi_x.value / BASE_DPI, 2)
