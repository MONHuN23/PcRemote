"""DXVA2 high-level DDC/CI. A cloned desktop cannot identify one physical panel."""
from __future__ import annotations

import ctypes
from typing import Any

from .win32_dll import system_dll

# hmon -> (low, high) raw range, so a slider step needs no slow read first.
_ranges: dict[int, tuple[int, int]] = {}


class PhysicalMonitor(ctypes.Structure):
    _fields_ = [("handle", ctypes.c_void_p), ("description", ctypes.c_wchar * 128)]


def forget_ranges() -> None:
    """Call when the monitors may have changed: Windows can reuse monitor handles."""
    _ranges.clear()


def brightness(hmon: int, value: int | None = None, *, api: Any = None) -> int | None:
    try:
        dx = api or system_dll("dxva2.dll")
        monitor = ctypes.c_void_p(hmon)
        count = ctypes.c_uint()
        if not dx.GetNumberOfPhysicalMonitorsFromHMONITOR(monitor, ctypes.byref(count)):
            return None
        if count.value != 1:
            return None
        physical = PhysicalMonitor()
        if not dx.GetPhysicalMonitorsFromHMONITOR(monitor, 1, ctypes.byref(physical)):
            return None
        try:
            handle = ctypes.c_void_p(physical.handle)
            known = _ranges.get(hmon)
            if value is not None and known is not None:
                raw = known[0] + round(value * (known[1] - known[0]) / 100)
                if dx.SetMonitorBrightness(handle, ctypes.c_uint(raw)):
                    return value
                del _ranges[hmon]
                return None
            low, current, high = ctypes.c_uint(), ctypes.c_uint(), ctypes.c_uint()
            if not dx.GetMonitorBrightness(handle, ctypes.byref(low), ctypes.byref(current),
                                           ctypes.byref(high)):
                return None
            span = high.value - low.value
            if span <= 0 or not low.value <= current.value <= high.value:
                return None
            _ranges[hmon] = low.value, high.value
            if value is None:
                return round((current.value - low.value) * 100 / span)
            raw = low.value + round(value * span / 100)
            if dx.SetMonitorBrightness(handle, ctypes.c_uint(raw)):
                return value
            del _ranges[hmon]
            return None
        finally:
            dx.DestroyPhysicalMonitors(1, ctypes.byref(physical))
    except (AttributeError, OSError):
        return None
