"""Clocks for the sleep timer. The time of day only ever shows when a timer ends: it can jump."""
from __future__ import annotations

import ctypes
import sys
import time
from typing import Protocol


class Clock(Protocol):
    """Seconds from any fixed start, except ``wall``."""

    def elapsed(self) -> float:
        """Goes on while the PC sleeps."""

    def awake(self) -> float:
        """Stands still while the PC sleeps or hibernates."""

    def wall(self) -> float:
        """The time of day, since 1970."""


class SystemClock:
    def __init__(self) -> None:
        self._kernel = None
        if sys.platform == "win32":
            from .win32_dll import system_dll

            self._kernel = system_dll("kernel32.dll")
            self._kernel.GetTickCount64.restype = ctypes.c_uint64
            self._kernel.QueryUnbiasedInterruptTime.argtypes = [ctypes.POINTER(ctypes.c_uint64)]

    def elapsed(self) -> float:
        if self._kernel is not None:
            return float(self._kernel.GetTickCount64()) / 1000
        return time.clock_gettime(getattr(time, "CLOCK_BOOTTIME", time.CLOCK_MONOTONIC))

    def awake(self) -> float:
        if self._kernel is not None:
            ticks = ctypes.c_uint64()  # 100 ns each
            self._kernel.QueryUnbiasedInterruptTime(ctypes.byref(ticks))
            return ticks.value / 10_000_000
        return time.monotonic()

    def wall(self) -> float:
        return time.time()
