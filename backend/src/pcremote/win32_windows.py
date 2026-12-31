"""The foreground window and moving windows between displays, with Win32. See ``window_desk.py``."""
from __future__ import annotations

import ctypes
import logging
import os
import time
from collections.abc import Callable
from ctypes import wintypes
from typing import Any

from .app_match import is_frame
from .display_backend import Rect
from .win32_display import MONITORINFOEXW, RECT
from .win32_launcher import window_app_id
from .win32_video import (
    MONITOR_DEFAULTTONEAREST,
    WINDOWPLACEMENT,
    _window_api,
    _window_monitor_info,
    activate_window,
    is_fullscreen,
    send_alt_key,
)
from .win32_window_scan import GA_ROOTOWNER, Programs, class_name, is_app_window, look, scan, store_app_name
from .window_desk import DeskWindow, Scan, WindowId

log = logging.getLogger("pcremote.windows")

SW_SHOWNORMAL, SW_SHOWMAXIMIZED = 1, 3
WPF_ASYNCWINDOWPLACEMENT = 0x4
SWP_NOZORDER, SWP_NOACTIVATE, SWP_ASYNCWINDOWPOS = 0x4, 0x10, 0x4000
ARRIVE_WAIT_S = 1.2


class Win32Windows:
    """``window_desk.WindowDesk``. The arguments replace Windows in tests."""

    def __init__(self, describe: Callable[[str], str], *, api: Any = None, dwm: Any = None,
                 sleep: Callable[[float], None] = time.sleep, app_id: Callable[[int], str | None] = window_app_id,
                 store_name: Callable[[str], str] = store_app_name) -> None:
        from .win32_dll import system_dll

        self._programs = Programs(describe, app_id, store_name)  # describe: a path -> what the program calls itself
        self._api = api if api is not None else _window_api()
        self._dwm = dwm if dwm is not None else system_dll("dwmapi.dll")
        self._sleep = sleep
        user32, hwnd, integer = self._api.user32, wintypes.HWND, ctypes.c_int
        for function, args, result in (
            (user32.GetAncestor, [hwnd, wintypes.UINT], hwnd),
            (user32.GetClassNameW, [hwnd, wintypes.LPWSTR, integer], integer),
            (user32.SetWindowPos, [hwnd, hwnd, integer, integer, integer, integer, wintypes.UINT], wintypes.BOOL),
            (user32.SetWindowPlacement, [hwnd, ctypes.POINTER(WINDOWPLACEMENT)], wintypes.BOOL),
            (user32.MonitorFromPoint, [wintypes.POINT, wintypes.DWORD], wintypes.HMONITOR),
            (self._dwm.DwmGetWindowAttribute,
             [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p, ctypes.c_uint32], ctypes.c_int32),
        ):
            function.argtypes, function.restype = args, result

    # -- looking -------------------------------------------------------------------

    def foreground(self) -> DeskWindow | None:
        user32 = self._api.user32
        hwnd = user32.GetForegroundWindow()
        if not hwnd:
            return None
        hwnd = user32.GetAncestor(hwnd, GA_ROOTOWNER) or hwnd  # a dialog moves with its program's window
        return self._describe_window(hwnd) if self._is_app(hwnd) else None

    def topmost(self, screen: Rect) -> DeskWindow | None:
        found: list[int] = []

        @self._api.callback_type  # type: ignore[untyped-decorator, unused-ignore]
        def inspect(hwnd: int, _lparam: int) -> bool:  # front to back
            if (not found and self._is_app(hwnd) and not self._api.user32.IsIconic(hwnd)
                    and self._screen(hwnd) == screen):
                found.append(hwnd)
            return True

        self._api.user32.EnumWindows(inspect, 0)
        return self._describe_window(found[0]) if found else None

    def scan(self, seconds: float) -> Scan:
        return scan(self._api, self._dwm, self._programs, seconds)

    def look(self, handle: int) -> DeskWindow | None:
        return look(handle, self._api, self._dwm, self._programs, {}, os.getpid())

    def _is_app(self, hwnd: int) -> bool:
        return is_app_window(hwnd, self._api, self._dwm)

    def _describe_window(self, hwnd: int) -> DeskWindow:
        thread, pid = self._api.thread(hwnd)
        path, window = self._api.image_path(pid), WindowId(hwnd, pid, thread, self._api.started(pid), class_name(hwnd, self._api))
        if is_frame(path):  # a Store app: the frame is no program that could be shown
            return DeskWindow(hwnd, "", self._programs.store_name(self._programs.app_id(hwnd)), self._screen(hwnd), window)
        return DeskWindow(hwnd, path, self._programs.name(path), self._screen(hwnd), window)

    def _screen(self, hwnd: int) -> Rect | None:
        info = _window_monitor_info(hwnd, self._api)
        return info[1] if info is not None else None

    # -- moving --------------------------------------------------------------------

    def move(self, window: DeskWindow, screen: Rect) -> bool:
        user32, hwnd = self._api.user32, window.handle
        if user32.IsHungAppWindow(hwnd) or window.screen is None:
            return False
        source, target = self._work(window.screen), self._work(screen)
        if source is None or target is None:
            return False  # the displays changed since they were listed
        place = WINDOWPLACEMENT(length=ctypes.sizeof(WINDOWPLACEMENT))
        bounds = RECT()
        if (not user32.GetWindowPlacement(hwnd, ctypes.byref(place))
                or not user32.GetWindowRect(hwnd, ctypes.byref(bounds))):
            return False
        flags = SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS  # never wait for the other program
        maximized = place.showCmd == SW_SHOWMAXIMIZED
        if maximized:
            place.rcNormalPosition = RECT(*moved(
                _rect(place.rcNormalPosition), _workspace(window.screen, source), _workspace(screen, target)))
            place.flags, place.showCmd = WPF_ASYNCWINDOWPLACEMENT, SW_SHOWNORMAL
            user32.SetWindowPlacement(hwnd, ctypes.byref(place))
            place.showCmd = SW_SHOWMAXIMIZED
            user32.SetWindowPlacement(hwnd, ctypes.byref(place))
        else:
            full = is_fullscreen(hwnd, self._api) is True
            left, top, right, bottom = screen if full else moved(_rect(bounds), source, target)
            user32.SetWindowPos(hwnd, None, left, top, right - left, bottom - top, flags)
        for _ in range(int(ARRIVE_WAIT_S / 0.05)):
            if self._screen(hwnd) == screen and (not maximized or user32.IsZoomed(hwnd)):
                return True
            self._sleep(0.05)
        return False

    def _work(self, screen: Rect) -> Rect | None:
        """The display without its taskbar. None: no display has exactly this place now."""
        center = wintypes.POINT((screen[0] + screen[2]) // 2, (screen[1] + screen[3]) // 2)
        info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
        monitor = self._api.user32.MonitorFromPoint(center, MONITOR_DEFAULTTONEAREST)
        if (monitor and self._api.user32.GetMonitorInfoW(monitor, ctypes.byref(info))
                and _rect(info.rcMonitor) == screen):
            return _rect(info.rcWork)
        return None

    def bring_forward(self, window: DeskWindow) -> bool:
        return activate_window(window.handle, self._api, alt_key_event=send_alt_key)


def _rect(value: Any) -> Rect:
    return value.left, value.top, value.right, value.bottom


def _workspace(screen: Rect, work: Rect) -> Rect:
    """The work area as ``rcNormalPosition`` counts: from its own corner, not from the screen's."""
    return screen[0], screen[1], screen[0] + work[2] - work[0], screen[1] + work[3] - work[1]


def moved(window: Rect, source: Rect, target: Rect) -> Rect:
    """The same relative place on ``target``, never larger than it. The size stays: a program that
    knows about scaling adapts it by itself when it arrives."""
    width, height = min(window[2] - window[0], target[2] - target[0]), min(window[3] - window[1], target[3] - target[1])

    def place(start: int, size: int, low: int, high: int, to_low: int, to_high: int, new: int) -> int:
        room = high - low - size
        share = min(max((start - low) / room, 0.0), 1.0) if room > 0 else 0.5
        return to_low + round(share * (to_high - to_low - new))

    left = place(window[0], window[2] - window[0], source[0], source[2], target[0], target[2], width)
    top = place(window[1], window[3] - window[1], source[1], source[3], target[1], target[3], height)
    return left, top, left + width, top + height
