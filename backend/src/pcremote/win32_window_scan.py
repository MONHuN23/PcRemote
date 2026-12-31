"""One pass over all windows with Win32, for the phone's list (M9.1). It only reads.

``win32_windows.py`` uses the same rules for the window in front. Nothing here asks a program for
an answer, so a hung one can't hold the pass up: Windows itself knows all of this.
"""
from __future__ import annotations

import ctypes
import logging
import ntpath
import os
import re
import time
from collections.abc import Callable
from ctypes import wintypes
from typing import Any
from uuid import UUID

from .app_match import is_frame
from .display_backend import Rect
from .win32_display import MONITORINFOEXW, RECT
from .win32_dll import system_dll
from .win32_launcher import DWMWA_CLOAKED, GWL_EXSTYLE, WS_EX_TOOLWINDOW
from .win32_video import GWL_STYLE, GW_OWNER, MONITOR_DEFAULTTONULL, WS_THICKFRAME, is_fullscreen
from .window_desk import DeskWindow, Scan, WindowId

log = logging.getLogger("pcremote.windows")

GA_ROOTOWNER = 3
WS_MAXIMIZEBOX, WS_MINIMIZEBOX, WS_SYSMENU, WS_DISABLED = 0x10000, 0x20000, 0x80000, 0x8000000
WS_EX_APPWINDOW, WS_EX_NOACTIVATE = 0x40000, 0x8000000
SHELL_CLASSES = frozenset({  # the desktop, taskbars, Start, the Alt+Tab view
    "Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "XamlExplorerHostIslandWindow",
    "MultitaskingViewFrame", "ForegroundStaging"})
# Also not in the list: search and other panels of Windows (an app's own one is inside its frame),
# and the stand-in that Windows draws over a hung window, which is there itself.
NOT_LISTED = SHELL_CLASSES | {"Windows.UI.Core.CoreWindow", "Ghost"}
STORE_ID = re.compile(r"[\w.-]{1,128}_[0-9a-z]{13}![\w.-]{1,128}", re.ASCII | re.IGNORECASE)
STORE_NAME = "Windows app"  # when Windows doesn't say which one


def class_name(hwnd: int, api: Any) -> str:
    name = ctypes.create_unicode_buffer(256)
    api.user32.GetClassNameW(hwnd, name, len(name))
    return name.value


def is_app_window(hwnd: int, api: Any, dwm: Any) -> bool:
    """A normal window of a program, as Alt+Tab would show it."""
    user32 = api.user32
    if (not user32.IsWindowVisible(hwnd) or user32.GetWindow(hwnd, GW_OWNER)
            or user32.GetWindowLongW(hwnd, GWL_EXSTYLE) & WS_EX_TOOLWINDOW
            or not api.title(hwnd)):
        return False
    cloaked = ctypes.c_uint32()
    if dwm.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ctypes.byref(cloaked), 4) == 0 and cloaked.value:
        return False
    return class_name(hwnd, api) not in SHELL_CLASSES


class Programs:
    """What the programs behind windows are called."""

    def __init__(self, describe: Callable[[str], str], app_id: Callable[[int], str | None],
                 store_name: Callable[[str], str]) -> None:
        self._describe, self.app_id, self._store_name = describe, app_id, store_name
        self._store_names: dict[str, str] = {}

    def name(self, path: str) -> str:
        name = ""
        if path:
            try:
                name = self._describe(path)
            except OSError:
                pass
        return name[:64] or ntpath.splitext(ntpath.basename(path))[0] or "Unknown app"

    def store_name(self, app_id: str | None) -> str:
        """What the app is registered as. Never the frame's caption, which can name a document."""
        if app_id is None or not STORE_ID.fullmatch(app_id):
            return STORE_NAME
        if app_id not in self._store_names:
            try:
                self._store_names[app_id] = self._store_name(app_id)[:64]
            except OSError:
                return STORE_NAME
        return self._store_names[app_id] or STORE_NAME


Known = dict[int, tuple[str, str, int]]  # path, name and start time of a process


def look(hwnd: int, api: Any, dwm: Any, programs: Programs, known: Known, own: int) -> DeskWindow | None:
    """One window as the list shows it. None: it doesn't belong there, or it is gone."""
    user32 = api.user32
    thread, pid = api.thread(hwnd)
    if pid == own or not is_app_window(hwnd, api, dwm):
        return None
    style, minimized = user32.GetWindowLongW(hwnd, GWL_EXSTYLE), bool(user32.IsIconic(hwnd))
    kind = class_name(hwnd, api)
    if kind in NOT_LISTED or (style & WS_EX_NOACTIVATE and not style & WS_EX_APPWINDOW):
        return None
    if not minimized and _is_empty(hwnd, api):
        return None
    if pid not in known:
        path = api.image_path(pid)
        known[pid] = path, STORE_NAME if is_frame(path) else programs.name(path), api.started(pid)
    path, name, started = known[pid]
    app_id: str | None = ""
    if is_frame(path):
        app_id = programs.app_id(hwnd)
        name = programs.store_name(app_id)
    full = is_fullscreen(hwnd, api)
    state = ("minimized" if minimized else "fullscreen" if full
             else "maximized" if user32.IsZoomed(hwnd) else "normal")
    flags = user32.GetWindowLongW(hwnd, GWL_STYLE)
    manageable = bool(thread and pid and started and kind and flags and (minimized or full is not None)
                      and not flags & WS_DISABLED and not user32.IsHungAppWindow(hwnd))
    return DeskWindow(hwnd, path, name, screen_of(hwnd, api), WindowId(hwnd, pid, thread, started, kind),
                      api.title(hwnd), state, app_id, manageable,
                      bool(flags & WS_MINIMIZEBOX), bool(flags & WS_MAXIMIZEBOX and flags & WS_THICKFRAME),
                      bool(flags & WS_SYSMENU))


def scan(api: Any, dwm: Any, programs: Programs, seconds: float, *,
         clock: Callable[[], float] = time.monotonic, own: int | None = None) -> Scan:
    """Every process is looked at once. What fails for one window leaves out only that one."""
    user32, end = api.user32, clock() + seconds
    own_pid = os.getpid() if own is None else own
    known: Known = {}
    found: list[DeskWindow] = []
    complete = True

    @api.callback_type  # type: ignore[untyped-decorator, unused-ignore]
    def inspect(hwnd: int, _lparam: int) -> bool:
        nonlocal complete
        if clock() > end:
            complete = False
            return False
        try:
            window = look(hwnd, api, dwm, programs, known, own_pid)
        except Exception as exc:  # noqa: BLE001 - an error must not leave a callback of Windows
            log.debug("a window can't be read: %s", type(exc).__name__)
            complete, window = False, None
        if window is not None:
            found.append(window)
        return True

    if not user32.EnumWindows(inspect, 0):
        complete = False
    front = user32.GetForegroundWindow()
    front = (user32.GetAncestor(front, GA_ROOTOWNER) or front) if front else 0  # a dialog belongs to its window
    return Scan(tuple(found), front, complete)


def _is_empty(hwnd: int, api: Any) -> bool:
    bounds = RECT()
    return (not api.user32.GetWindowRect(hwnd, ctypes.byref(bounds))
            or bounds.right <= bounds.left or bounds.bottom <= bounds.top)


def screen_of(hwnd: int, api: Any) -> Rect | None:
    """The display with the largest part of it. For a minimized window Windows uses the place it had."""
    monitor = api.user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONULL)
    info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
    if not monitor or not api.user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        return None
    place = info.rcMonitor
    return place.left, place.top, place.right, place.bottom


def store_app_name(app_id: str) -> str:
    """The name that the Start menu shows for a Store app. "": it has none. OSError: can't tell."""
    ole, shell = system_dll("ole32.dll"), system_dll("shell32.dll")
    pointer, hresult = ctypes.c_void_p, ctypes.c_int32
    shell.SHCreateItemFromParsingName.argtypes = [ctypes.c_wchar_p, pointer, pointer, ctypes.POINTER(pointer)]
    shell.SHCreateItemFromParsingName.restype = hresult
    ole.CoInitializeEx.argtypes = [pointer, ctypes.c_uint32]
    ole.CoTaskMemFree.argtypes = [pointer]
    initialized = ole.CoInitializeEx(None, 0) >= 0
    item, text = pointer(), pointer()
    kind = (ctypes.c_byte * 16).from_buffer_copy(UUID("43826d1e-e718-42ee-bc55-a1e261c37bfe").bytes_le)  # IShellItem
    try:
        code = shell.SHCreateItemFromParsingName(f"shell:AppsFolder\\{app_id}", None, ctypes.byref(kind),
                                                 ctypes.byref(item))
        if code < 0 or not item.value:
            raise OSError(code, "no such app")
        table = ctypes.cast(item, ctypes.POINTER(ctypes.POINTER(pointer))).contents
        get_name = ctypes.WINFUNCTYPE(hresult, pointer, wintypes.DWORD, ctypes.POINTER(pointer))(table[5])  # type: ignore[attr-defined, unused-ignore]
        if get_name(item, 0, ctypes.byref(text)) < 0 or not text.value:
            return ""
        return ctypes.wstring_at(text.value)
    finally:
        ole.CoTaskMemFree(text)
        if item.value:
            table = ctypes.cast(item, ctypes.POINTER(ctypes.POINTER(pointer))).contents
            ctypes.WINFUNCTYPE(ctypes.c_uint32, pointer)(table[2])(item)  # type: ignore[attr-defined, unused-ignore]
        if initialized:
            ole.CoUninitialize()
