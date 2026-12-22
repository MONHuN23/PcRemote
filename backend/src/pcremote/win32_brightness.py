"""DXVA2 high-level DDC/CI. A cloned desktop cannot identify one physical panel."""
from __future__ import annotations

import ctypes
from typing import Any


class PhysicalMonitor(ctypes.Structure):
    _fields_ = [("handle", ctypes.c_void_p), ("description", ctypes.c_wchar * 128)]


def brightness(hmon: int, value: int | None = None, *, api: Any = None) -> int | None:
    try:
        dx = api or ctypes.WinDLL("dxva2")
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
            low, current, high = ctypes.c_uint(), ctypes.c_uint(), ctypes.c_uint()
            if not dx.GetMonitorBrightness(handle, ctypes.byref(low), ctypes.byref(current),
                                           ctypes.byref(high)):
                return None
            span = high.value - low.value
            if span <= 0 or not low.value <= current.value <= high.value:
                return None
            if value is None:
                return round((current.value - low.value) * 100 / span)
            raw = low.value + round(value * span / 100)
            return value if dx.SetMonitorBrightness(handle, ctypes.c_uint(raw)) else None
        finally:
            dx.DestroyPhysicalMonitors(1, ctypes.byref(physical))
    except (AttributeError, OSError):
        return None
