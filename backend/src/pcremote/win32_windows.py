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
    SW_RESTORE,
    WINDOWPLACEMENT,
    _window_api,
    _window_monitor_info,
    activate_window,
    is_fullscreen,
    send_alt_key,
)
from .win32_window_scan import GA_ROOTOWNER, Programs, class_name, is_app_window, look, scan, store_app_name
from .window_desk import DeskWindow, Guard, Scan, WindowId

log = logging.getLogger("pcremote.windows")

SW_SHOWNORMAL, SW_SHOWMAXIMIZED = 1, 3
SW_MINIMIZE, WM_CLOSE = 6, 0x0010
SHOW = {"minimize": SW_MINIMIZE, "maximize": SW_SHOWMAXIMIZED, "restore": SW_RESTORE}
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
            (user32.IsWindow, [hwnd], wintypes.BOOL),
            (user32.PostMessageW, [hwnd, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM], wintypes.BOOL),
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

    def show(self, window: DeskWindow, action: str, guard: Guard) -> str:
        """One asynchronous request. Its return value only says whether Windows started it."""
        user32, hwnd = self._api.user32, window.handle
        if not guard():
            return "unavailable"
        if not user32.ShowWindowAsync(hwnd, SHOW[action]):
            return "denied"
        for _ in range(24):
            if not user32.IsWindow(hwnd):
                return "gone"
            if user32.IsIconic(hwnd):
                if action == "minimize":
                    return "ok"
            elif action == "maximize" and user32.IsZoomed(hwnd):
                return "ok"
            elif action == "restore" and (window.state == "minimized" or not user32.IsZoomed(hwnd)):
                return "ok"
            self._sleep(0.05)
        return "unverified"

    def close(self, window: DeskWindow, guard: Guard) -> str:
        """Post once. Even a hidden window can still own a document or a save dialog."""
        user32, hwnd = self._api.user32, window.handle
        if not guard():
            return "unavailable"
        if not user32.PostMessageW(hwnd, WM_CLOSE, 0, 0):
            return "denied"
        for _ in range(6):
            self._sleep(0.05)
            if not user32.IsWindow(hwnd):
                return "gone"
        thread, pid = self._api.thread(hwnd)
        if (thread, pid) != (window.id.thread, window.id.pid) or user32.IsHungAppWindow(hwnd):
            return "unverified"
        return "requested"

    # -- moving --------------------------------------------------------------------

    def move(self, window: DeskWindow, screen: Rect, *, guard: Guard = lambda: True, scale: float = 1.0) -> bool:
        user32, hwnd = self._api.user32, window.handle
        if user32.IsHungAppWindow(hwnd) or window.screen is None or is_fullscreen(hwnd, self._api) is not False:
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
            normal = _rect(place.rcNormalPosition)
            if normal[0] >= normal[2] or normal[1] >= normal[3]:
                return False
            expected = moved(normal, _workspace(window.screen, source), _workspace(screen, target), scale)
            place.rcNormalPosition = RECT(*expected)
            place.ptMaxPosition = wintypes.POINT(-1, -1)  # discard a monitor-specific maximum
            place.flags, place.showCmd = WPF_ASYNCWINDOWPLACEMENT, SW_SHOWNORMAL
            if not guard() or not user32.SetWindowPlacement(hwnd, ctypes.byref(place)):
                return False
            if not self._arrived(hwnd, screen, SW_SHOWNORMAL, expected):
                return False
            place.showCmd = SW_SHOWMAXIMIZED
            if self._work(screen) != target or not guard() or not user32.SetWindowPlacement(hwnd, ctypes.byref(place)):
                return False
            return self._arrived(hwnd, screen, SW_SHOWMAXIMIZED, expected)
        if place.showCmd != SW_SHOWNORMAL:
            return False
        left, top, right, bottom = moved(_rect(bounds), source, target, scale)
        if not guard() or not user32.SetWindowPos(hwnd, None, left, top, right - left, bottom - top, flags):
            return False
        return self._arrived(hwnd, screen, SW_SHOWNORMAL)

    def _arrived(self, hwnd: int, screen: Rect, show: int, expected: Rect | None = None) -> bool:
        """Check the saved restore rectangle as well as the visible maximized window."""
        user32 = self._api.user32
        read = WINDOWPLACEMENT(length=ctypes.sizeof(WINDOWPLACEMENT))
        for _ in range(int(ARRIVE_WAIT_S / 0.05)):
            if (self._screen(hwnd) == screen and user32.GetWindowPlacement(hwnd, ctypes.byref(read))
                    and read.showCmd == show and bool(user32.IsZoomed(hwnd)) == (show == SW_SHOWMAXIMIZED)
                    and (expected is None or _rect(read.rcNormalPosition) == expected)):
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

    def bring_forward(self, window: DeskWindow, *, guard: Guard = lambda: True) -> bool:
        return activate_window(window.handle, self._api, alt_key_event=send_alt_key, guard=guard)


def _rect(value: Any) -> Rect:
    return value.left, value.top, value.right, value.bottom


def _workspace(screen: Rect, work: Rect) -> Rect:
    """The work area as ``rcNormalPosition`` counts: from its own corner, not from the screen's."""
    return screen[0], screen[1], screen[0] + work[2] - work[0], screen[1] + work[3] - work[1]


def moved(window: Rect, source: Rect, target: Rect, scale: float = 1.0) -> Rect:
    """Keep the same logical size and relative position, clamped to the target work area."""
    width = min(max(1, round((window[2] - window[0]) * scale)), target[2] - target[0])
    height = min(max(1, round((window[3] - window[1]) * scale)), target[3] - target[1])

    def place(start: int, size: int, low: int, high: int, to_low: int, to_high: int, new: int) -> int:
        room = high - low - size
        share = min(max((start - low) / room, 0.0), 1.0) if room > 0 else 0.5
        return to_low + round(share * (to_high - to_low - new))

    left = place(window[0], window[2] - window[0], source[0], source[2], target[0], target[2], width)
    top = place(window[1], window[3] - window[1], source[1], source[3], target[1], target[3], height)
    return left, top, left + width, top + height
