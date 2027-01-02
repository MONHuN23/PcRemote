"""DXVA2 high-level DDC/CI and a WMI fallback for a uniquely identified internal panel."""
from __future__ import annotations

import ctypes
import os
import re
import subprocess
from pathlib import Path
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


def panel_instance(device_path: str | None, technology: int) -> str | None:
    """Only embedded CCD targets with a full PnP identity. Never match by model or order."""
    if technology not in (6, 11, 13, 0x80000000):  # LVDS, embedded DisplayPort/UDI, internal
        return None
    match = re.fullmatch(r"\\\\\?\\DISPLAY#([\w&-]+)#([\w&-]+)#\{[0-9a-f-]{36}\}",
                         device_path or "", re.IGNORECASE | re.ASCII)
    if not match:
        return None
    return rf"DISPLAY\{match[1]}\{match[2]}_0"


# Fixed command, following installed_apps.shell_rows. Both values are data, never script text.
# One local process per coalesced request on the display worker, no polling or power plan changes.
_PANEL = r"""
$ErrorActionPreference = 'Stop'
function Read-Panel {
    $rows = @(Get-CimInstance -Namespace root/wmi -ClassName WmiMonitorBrightness |
        Where-Object { $_.Active -and $_.InstanceName -eq $env:PCREMOTE_PANEL })
    if ($rows.Count -ne 1) { throw 'No unique active panel' }
    return $rows[0]
}
$panel = Read-Panel
$methods = @(Get-CimInstance -Namespace root/wmi -ClassName WmiMonitorBrightnessMethods |
    Where-Object { $_.Active -and $_.InstanceName -eq $panel.InstanceName })
$levels = @($panel.Level | Sort-Object -Unique)
if ($methods.Count -ne 1 -or $levels.Count -lt 2 -or $levels.Count -ne $panel.Levels -or
    $levels[-1] -gt 100 -or $levels -notcontains $panel.CurrentBrightness) { exit 1 }
if ($env:PCREMOTE_LEVEL) {
    $desired = [int]$env:PCREMOTE_LEVEL
    $target = $levels | Sort-Object { [Math]::Abs([int]$_ - $desired) } | Select-Object -First 1
    if ($target -ne $panel.CurrentBrightness) {
        $result = Invoke-CimMethod -InputObject $methods[0] -MethodName WmiSetBrightness -Arguments @{
            Timeout = [uint32]0
            Brightness = [byte]$target
        }
        if ($null -eq $result.ReturnValue -or $result.ReturnValue -ne 0) { exit 1 }
        $panel = Read-Panel
        if ($panel.CurrentBrightness -ne $target) { exit 1 }
    }
}
[int]$panel.CurrentBrightness
"""


def panel_brightness(instance: str, value: int | None = None) -> int | None:
    if value is not None and (type(value) is not int or not 0 <= value <= 100):
        return None
    try:
        system = Path(os.environ["SystemRoot"]) / "System32"
        ps = system / "WindowsPowerShell" / "v1.0" / "powershell.exe"
        env = dict(os.environ, PCREMOTE_PANEL=instance, PCREMOTE_LEVEL="" if value is None else str(value))
        out = subprocess.run([str(ps), "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", _PANEL],
                             env=env, cwd=system, stdin=subprocess.DEVNULL, capture_output=True,
                             check=True, timeout=2, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        level = int(out.stdout.strip())
        return level if 0 <= level <= 100 else None
    except (KeyError, OSError, subprocess.SubprocessError, ValueError):
        return None
