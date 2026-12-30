"""The foreground window and moving windows between displays, with Win32. See ``window_desk.py``."""
from __future__ import annotations

import ctypes
import logging
import ntpath
import time
from collections.abc import Callable
from ctypes import wintypes
from typing import Any

from .display_backend import Rect
from .win32_display import MONITORINFOEXW, RECT
from .win32_launcher import FRAME_HOST, GWL_EXSTYLE, WS_EX_TOOLWINDOW
from .win32_video import (
    GW_OWNER,
    MONITOR_DEFAULTTONEAREST,
    WINDOWPLACEMENT,
    _window_api,
    _window_monitor_info,
    activate_window,
    is_fullscreen,
    send_alt_key,
)
from .window_desk import DeskWindow

log = logging.getLogger("pcremote.windows")

GA_ROOTOWNER = 3
SW_SHOWNORMAL, SW_SHOWMAXIMIZED = 1, 3
WPF_ASYNCWINDOWPLACEMENT = 0x4
SWP_NOZORDER, SWP_NOACTIVATE, SWP_ASYNCWINDOWPOS = 0x4, 0x10, 0x4000
DWMWA_CLOAKED = 14
ARRIVE_WAIT_S = 1.2
SHELL_CLASSES = frozenset({  # the desktop, taskbars, Start, the Alt+Tab view
    "Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "XamlExplorerHostIslandWindow",
    "MultitaskingViewFrame", "ForegroundStaging"})


class Win32Windows:
    """``window_desk.WindowDesk``. The arguments replace Windows in tests."""

    def __init__(self, describe: Callable[[str], str], *, api: Any = None, dwm: Any = None,
                 sleep: Callable[[float], None] = time.sleep) -> None:
        from .win32_dll import system_dll

        self._describe = describe  # a program's path -> what it calls itself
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

    def _is_app(self, hwnd: int) -> bool:
        """A normal window of a program, as Alt+Tab would show it."""
        user32 = self._api.user32
        if (not user32.IsWindowVisible(hwnd) or user32.GetWindow(hwnd, GW_OWNER)
                or user32.GetWindowLongW(hwnd, GWL_EXSTYLE) & WS_EX_TOOLWINDOW
                or not self._api.title(hwnd)):
            return False
        cloaked = ctypes.c_uint32()
        if self._dwm.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ctypes.byref(cloaked), 4) == 0 and cloaked.value:
            return False
        name = ctypes.create_unicode_buffer(256)
        user32.GetClassNameW(hwnd, name, len(name))
        return name.value not in SHELL_CLASSES

    def _describe_window(self, hwnd: int) -> DeskWindow:
        path = self._api.image_path(self._api.pid(hwnd))
        if ntpath.basename(path).casefold() == FRAME_HOST:  # a Store app: its frame says only its name
            return DeskWindow(hwnd, "", self._api.title(hwnd)[:64], self._screen(hwnd))
        name = ""
        if path:
            try:
                name = self._describe(path)
            except OSError:
                pass
        return DeskWindow(hwnd, path, name[:64] or ntpath.splitext(ntpath.basename(path))[0] or "Unknown app",
                          self._screen(hwnd))

    def _screen(self, hwnd: int) -> Rect | None:
        info = _window_monitor_info(hwnd, self._api)
        return info[1] if info is not None else None

    # -- moving --------------------------------------------------------------------

    def move(self, window: DeskWindow, screen: Rect) -> bool:
        user32, hwnd = self._api.user32, window.handle
        if user32.IsHungAppWindow(hwnd) or window.screen is None:
            return False
        place = WINDOWPLACEMENT(length=ctypes.sizeof(WINDOWPLACEMENT))
        bounds = RECT()
        if (not user32.GetWindowPlacement(hwnd, ctypes.byref(place))
                or not user32.GetWindowRect(hwnd, ctypes.byref(bounds))):
            return False
        flags = SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS  # never wait for the other program
        if place.showCmd == SW_SHOWMAXIMIZED:
            place.rcNormalPosition = RECT(*moved(_rect(place.rcNormalPosition), window.screen, self._work(screen)))
            place.flags, place.showCmd = WPF_ASYNCWINDOWPLACEMENT, SW_SHOWNORMAL
            user32.SetWindowPlacement(hwnd, ctypes.byref(place))
            place.showCmd = SW_SHOWMAXIMIZED
            user32.SetWindowPlacement(hwnd, ctypes.byref(place))
        else:
            full = is_fullscreen(hwnd, self._api) is True
            left, top, right, bottom = screen if full else moved(_rect(bounds), window.screen, self._work(screen))
            user32.SetWindowPos(hwnd, None, left, top, right - left, bottom - top, flags)
        for _ in range(int(ARRIVE_WAIT_S / 0.05)):
            if self._screen(hwnd) == screen:
                return True
            self._sleep(0.05)
        return False

    def _work(self, screen: Rect) -> Rect:
        """The display without its taskbar."""
        center = wintypes.POINT((screen[0] + screen[2]) // 2, (screen[1] + screen[3]) // 2)
        info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
        monitor = self._api.user32.MonitorFromPoint(center, MONITOR_DEFAULTTONEAREST)
        if monitor and self._api.user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
            return _rect(info.rcWork)
        return screen

    def bring_forward(self, window: DeskWindow) -> bool:
        return activate_window(window.handle, self._api, alt_key_event=send_alt_key)


def _rect(value: Any) -> Rect:
    return value.left, value.top, value.right, value.bottom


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
