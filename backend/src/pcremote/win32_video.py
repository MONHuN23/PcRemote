"""Resolve the browser window showing a media session's video."""
from __future__ import annotations

import ctypes
import ntpath
import re
import unicodedata
from ctypes import wintypes
from dataclasses import dataclass, replace
from functools import cache
from typing import Any

from .protocol import MediaSession
from .win32_display import MONITORINFOEXW, RECT

BROWSER_EXES = {
    "Brave": "brave.exe",
    "Chrome": "chrome.exe",
    "Edge": "msedge.exe",
    "Firefox": "firefox.exe",
    "Opera": "opera.exe",
    "Vivaldi": "vivaldi.exe",
}
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
GW_OWNER = 4
GWL_STYLE = -16
WS_CAPTION = 0x00C00000
WS_THICKFRAME = 0x00040000
MONITOR_DEFAULTTONULL = 0


def _normalized(title: str) -> str:
    return " ".join(unicodedata.normalize("NFC", title).casefold().split())


def _title_matches(window_title: str, media_title: str) -> bool:
    caption, title = _normalized(window_title), _normalized(media_title)
    if not title:
        return False

    def matches(value: str) -> bool:
        return (value == title or value == title + " -- brave"
                or value.startswith((title + " - ", title + " — ", title + " – ")))

    # YouTube may prefix a tab caption with an unread notification count.
    return matches(caption) or matches(re.sub(r"^\(\d+\+?\) ", "", caption))


@dataclass(frozen=True)
class MatchedVideoWindow:
    api: _WindowApi
    hwnd: int
    pid: int
    title: str

    def _still_matches(self) -> bool:
        return self.api.pid(self.hwnd) == self.pid and _title_matches(self.api.title(self.hwnd), self.title)

    def activate(self) -> bool:
        return self._still_matches() and bool(self.api.user32.SetForegroundWindow(self.hwnd))

    def is_foreground(self) -> bool:
        return self.api.user32.GetForegroundWindow() == self.hwnd and self._still_matches()

    def fullscreen_state(self) -> bool | None:
        user32 = self.api.user32
        if not self._still_matches() or not user32.IsWindowVisible(self.hwnd) or user32.IsIconic(self.hwnd):
            return None

        style = user32.GetWindowLongW(self.hwnd, GWL_STYLE)
        if not style:
            return None
        if style & (WS_CAPTION | WS_THICKFRAME):
            return False

        bounds = RECT()
        monitor = user32.MonitorFromWindow(self.hwnd, MONITOR_DEFAULTTONULL)
        info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
        if not monitor or not user32.GetWindowRect(self.hwnd, ctypes.byref(bounds)):
            return None
        if not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
            return None
        screen = info.rcMonitor
        return (
            bounds.left == screen.left and bounds.top == screen.top
            and bounds.right == screen.right and bounds.bottom == screen.bottom
        )


class _WindowApi:
    def __init__(self) -> None:
        self.user32 = ctypes.WinDLL("user32", use_last_error=True)
        self.kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        hwnd, dword, boolean = wintypes.HWND, wintypes.DWORD, wintypes.BOOL
        self.callback_type = ctypes.WINFUNCTYPE(boolean, hwnd, wintypes.LPARAM)
        for dll, name, args, result in (
            (self.user32, "EnumWindows", [self.callback_type, wintypes.LPARAM], boolean),
            (self.user32, "IsWindowVisible", [hwnd], boolean),
            (self.user32, "IsIconic", [hwnd], boolean),
            (self.user32, "GetWindow", [hwnd, wintypes.UINT], hwnd),
            (self.user32, "GetWindowTextW", [hwnd, wintypes.LPWSTR, ctypes.c_int], ctypes.c_int),
            (self.user32, "GetWindowThreadProcessId", [hwnd, ctypes.POINTER(dword)], dword),
            (self.user32, "GetWindowLongW", [hwnd, ctypes.c_int], wintypes.LONG),
            (self.user32, "GetWindowRect", [hwnd, ctypes.POINTER(RECT)], boolean),
            (self.user32, "GetCursorPos", [ctypes.POINTER(wintypes.POINT)], boolean),
            (self.user32, "MonitorFromWindow", [hwnd, dword], wintypes.HMONITOR),
            (self.user32, "GetMonitorInfoW", [wintypes.HMONITOR, ctypes.POINTER(MONITORINFOEXW)], boolean),
            (self.user32, "SetForegroundWindow", [hwnd], boolean),
            (self.user32, "GetForegroundWindow", [], hwnd),
            (self.kernel32, "OpenProcess", [dword, boolean, dword], wintypes.HANDLE),
            (self.kernel32, "QueryFullProcessImageNameW",
             [wintypes.HANDLE, dword, wintypes.LPWSTR, ctypes.POINTER(dword)], boolean),
            (self.kernel32, "GetApplicationUserModelId",
             [wintypes.HANDLE, ctypes.POINTER(dword), wintypes.LPWSTR], wintypes.LONG),
            (self.kernel32, "CloseHandle", [wintypes.HANDLE], boolean),
        ):
            function = getattr(dll, name)
            function.argtypes, function.restype = args, result

    def pid(self, hwnd: int) -> int:
        pid = wintypes.DWORD()
        self.user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        return pid.value

    def title(self, hwnd: int) -> str:
        title = ctypes.create_unicode_buffer(4096)
        count = self.user32.GetWindowTextW(hwnd, title, len(title))
        return title.value if 0 < count < len(title) - 1 else ""

    def app_id(self, pid: int) -> str:
        process = self.kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not process:
            return ""
        try:
            name = ctypes.create_unicode_buffer(257)
            count = wintypes.DWORD(len(name))
            if self.kernel32.GetApplicationUserModelId(process, ctypes.byref(count), name) == 0:
                return name.value.casefold()
            return ""
        finally:
            self.kernel32.CloseHandle(process)

    def executable(self, pid: int) -> str:
        process = self.kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not process:
            return ""
        try:
            path = ctypes.create_unicode_buffer(32768)
            count = wintypes.DWORD(len(path))
            if self.kernel32.QueryFullProcessImageNameW(process, 0, path, ctypes.byref(count)):
                return ntpath.basename(path.value).casefold()
            return ""
        finally:
            self.kernel32.CloseHandle(process)


@cache
def _window_api() -> _WindowApi:
    return _WindowApi()


def find_video_window(session: MediaSession, *, api: Any = None) -> MatchedVideoWindow | None:
    """Find one visible browser window by executable and selected tab title."""
    executable = BROWSER_EXES.get(session.app)
    if executable is None:
        return None
    return _find_window(session, executable, api)


def _find_window(session: MediaSession, executable: str | None, api: Any) -> MatchedVideoWindow | None:
    browser = session.app in BROWSER_EXES
    package = session.id.split("#")[0].casefold() if "!" in session.id else None
    if (not executable and not package) or (browser and not session.title.strip()):
        return None
    api = api if api is not None else _window_api()
    user32 = api.user32
    matches: list[MatchedVideoWindow] = []

    @api.callback_type
    def inspect(hwnd: int, _lparam: int) -> bool:
        if (user32.IsWindowVisible(hwnd) and not user32.IsIconic(hwnd)
                and not user32.GetWindow(hwnd, GW_OWNER)
                and (not browser or _title_matches(api.title(hwnd), session.title))):
            pid = api.pid(hwnd)
            # Standalone players often show artist first or only the app name.
            # Accept only a unique visible window of the matching app.
            if pid and ((executable and api.executable(pid) == executable)
                        or (package and api.app_id(pid) == package)):
                matches.append(MatchedVideoWindow(api, hwnd, pid, session.title))
        return len(matches) < 2

    completed = user32.EnumWindows(inspect, 0)
    return matches[0] if completed and len(matches) == 1 else None


def locate_media(session: MediaSession, *, api: Any = None) -> MediaSession:
    """Resolve visible media on the worker, without expanding fullscreen key permissions."""
    from .win32_audio import audio_executable

    api = api if api is not None else _window_api()
    window = _find_window(session, audio_executable(session), api)
    if window is None:
        return session
    user32 = api.user32
    monitor = user32.MonitorFromWindow(window.hwnd, MONITOR_DEFAULTTONULL)
    info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
    if not monitor or not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        return session
    rect = info.rcMonitor
    cursor = wintypes.POINT()
    here = bool(user32.GetCursorPos(ctypes.byref(cursor))
                and rect.left <= cursor.x < rect.right and rect.top <= cursor.y < rect.bottom)
    center = ((rect.left + rect.right) // 2, (rect.top + rect.bottom) // 2)
    return replace(session, monitor_center=center, under_cursor=here)
