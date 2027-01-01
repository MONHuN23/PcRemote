"""Resolve the browser window showing a media session's video."""
from __future__ import annotations

import ctypes
import ntpath
import re
import time
from collections.abc import Callable
from ctypes import wintypes
from dataclasses import dataclass, replace
from functools import cache
from typing import Any

from .browser_tabs import normalized_title
from .protocol import MediaSession
from .win32_display import MONITORINFOEXW, RECT
from .win32_dll import system_dll

BROWSER_EXES = {
    "Brave": "brave.exe",
    "Chrome": "chrome.exe",
    "Edge": "msedge.exe",
    "Firefox": "firefox.exe",
    "Opera": "opera.exe",
    "Vivaldi": "vivaldi.exe",
}
CHROMIUM_APPS = frozenset(BROWSER_EXES) - {"Firefox"}  # tabs named as in browser_tabs.py
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
GW_OWNER = 4
GWL_STYLE = -16
WS_CAPTION = 0x00C00000
WS_THICKFRAME = 0x00040000
MONITOR_DEFAULTTONULL = 0
MONITOR_DEFAULTTONEAREST = 2
SW_RESTORE = 9
VK_MENU = 0x12
KEYEVENTF_KEYUP = 0x0002
PID_CACHE_S = 5.0  # short: Windows reuses process ids
RESTORE_WAIT_S = 0.15


class WINDOWPLACEMENT(ctypes.Structure):
    _fields_ = [
        ("length", wintypes.UINT),
        ("flags", wintypes.UINT),
        ("showCmd", wintypes.UINT),
        ("ptMinPosition", wintypes.POINT),
        ("ptMaxPosition", wintypes.POINT),
        ("rcNormalPosition", RECT),
    ]


def _title_matches(window_title: str, media_title: str) -> bool:
    caption, title = normalized_title(window_title), normalized_title(media_title)
    if not title:
        return False

    def matches(value: str) -> bool:
        return (value == title or value == title + " -- brave"
                or value.startswith((title + " - ", title + " — ", title + " – ")))

    # YouTube may prefix a tab caption with an unread notification count.
    return matches(caption) or matches(re.sub(r"^\(\d+\+?\) ", "", caption))


def _edge_title_matches(window_title: str, media_title: str) -> bool:
    """Edge with several tabs: ``<title> and 3 more pages - Personal - Microsoft Edge``.

    The words are translated, so only their shape is checked: words, a number, words,
    then at most a profile name before the browser name.
    """
    caption, title = normalized_title(window_title), normalized_title(media_title)
    caption = caption if caption.startswith(title) else re.sub(r"^\(\d+\+?\) ", "", caption)
    return bool(title) and caption.startswith(title) and re.fullmatch(
        r" [^\d-]{1,20}\d+ [^\d-]{1,30} - (?:(?! - ).)*(?: - )?microsoft\W*edge",
        caption[len(title):]) is not None


@dataclass(frozen=True)
class MatchedVideoWindow:
    api: _WindowApi
    hwnd: int
    pid: int
    title: str
    app: str = ""

    @property
    def page(self) -> int | None:
        return self.hwnd if self.app in CHROMIUM_APPS else None

    def _still_matches(self) -> bool:
        caption = self.api.title(self.hwnd)
        return self.api.pid(self.hwnd) == self.pid and (
            _title_matches(caption, self.title)
            # "and 3 more pages"
            or (self.app == "Edge" and _edge_title_matches(caption, self.title)))

    def activate(self) -> bool:
        """Same focus fallbacks as Jump. Can wait ~0.5 s: don't call it on the event loop."""
        return self._still_matches() and activate_window(self.hwnd, self.api, alt_key_event=send_alt_key)

    def is_foreground(self) -> bool:
        return self.api.user32.GetForegroundWindow() == self.hwnd and self._still_matches()

    def fullscreen_state(self) -> bool | None:
        return is_fullscreen(self.hwnd, self.api) if self._still_matches() else None


def is_fullscreen(hwnd: int, api: _WindowApi) -> bool | None:
    """A borderless window that covers its monitor; None = can't tell (or hidden / minimized)."""
    user32 = api.user32
    if not user32.IsWindowVisible(hwnd) or user32.IsIconic(hwnd):
        return None

    style = user32.GetWindowLongW(hwnd, GWL_STYLE)
    if not style:
        return None
    if style & (WS_CAPTION | WS_THICKFRAME):
        return False

    bounds = RECT()
    monitor = user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONULL)
    info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
    if not monitor or not user32.GetWindowRect(hwnd, ctypes.byref(bounds)):
        return None
    if not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        return None
    screen = info.rcMonitor
    return (
        bounds.left == screen.left and bounds.top == screen.top
        and bounds.right == screen.right
        # Brave makes it 1 px shorter while another window on that display is active.
        and bounds.bottom in (screen.bottom, screen.bottom - 1)
    )


class _WindowApi:
    def __init__(self) -> None:
        self.user32 = system_dll("user32.dll", use_last_error=True)
        self.kernel32 = system_dll("kernel32.dll", use_last_error=True)
        self._exe_cache: dict[int, tuple[float, str]] = {}
        self._app_id_cache: dict[int, tuple[float, str]] = {}
        hwnd, dword, boolean = wintypes.HWND, wintypes.DWORD, wintypes.BOOL
        self.callback_type = ctypes.WINFUNCTYPE(boolean, hwnd, wintypes.LPARAM)
        for dll, name, args, result in (
            (self.user32, "EnumWindows", [self.callback_type, wintypes.LPARAM], boolean),
            (self.user32, "IsWindowVisible", [hwnd], boolean),
            (self.user32, "IsIconic", [hwnd], boolean),
            (self.user32, "IsZoomed", [hwnd], boolean),
            (self.user32, "GetWindow", [hwnd, wintypes.UINT], hwnd),
            (self.user32, "GetWindowTextW", [hwnd, wintypes.LPWSTR, ctypes.c_int], ctypes.c_int),
            (self.user32, "GetWindowThreadProcessId", [hwnd, ctypes.POINTER(dword)], dword),
            (self.user32, "GetWindowLongW", [hwnd, ctypes.c_int], wintypes.LONG),
            (self.user32, "GetWindowRect", [hwnd, ctypes.POINTER(RECT)], boolean),
            (self.user32, "GetWindowPlacement", [hwnd, ctypes.POINTER(WINDOWPLACEMENT)], boolean),
            (self.user32, "GetCursorPos", [ctypes.POINTER(wintypes.POINT)], boolean),
            (self.user32, "MonitorFromWindow", [hwnd, dword], wintypes.HMONITOR),
            (self.user32, "GetMonitorInfoW", [wintypes.HMONITOR, ctypes.POINTER(MONITORINFOEXW)], boolean),
            (self.user32, "SetForegroundWindow", [hwnd], boolean),
            (self.user32, "GetForegroundWindow", [], hwnd),
            (self.user32, "GetClassNameW", [hwnd, wintypes.LPWSTR, ctypes.c_int], ctypes.c_int),
            (self.user32, "GetAsyncKeyState", [ctypes.c_int], ctypes.c_short),
            (self.user32, "ShowWindowAsync", [hwnd, ctypes.c_int], boolean),
            (self.user32, "IsHungAppWindow", [hwnd], boolean),
            (self.user32, "BringWindowToTop", [hwnd], boolean),
            (self.user32, "AttachThreadInput", [dword, dword, boolean], boolean),
            (self.user32, "SendInput", [wintypes.UINT, ctypes.c_void_p, ctypes.c_int], wintypes.UINT),
            (self.kernel32, "GetCurrentThreadId", [], dword),
            (self.kernel32, "OpenProcess", [dword, boolean, dword], wintypes.HANDLE),
            (self.kernel32, "QueryFullProcessImageNameW",
             [wintypes.HANDLE, dword, wintypes.LPWSTR, ctypes.POINTER(dword)], boolean),
            (self.kernel32, "GetApplicationUserModelId",
             [wintypes.HANDLE, ctypes.POINTER(dword), wintypes.LPWSTR], wintypes.LONG),
            (self.kernel32, "GetProcessTimes", [wintypes.HANDLE, *[ctypes.POINTER(wintypes.FILETIME)] * 4], boolean),
            (self.kernel32, "CloseHandle", [wintypes.HANDLE], boolean),
        ):
            function = getattr(dll, name)
            function.argtypes, function.restype = args, result

    def pid(self, hwnd: int) -> int:
        return self.thread(hwnd)[1]

    def thread(self, hwnd: int) -> tuple[int, int]:
        """The window's thread and process."""
        pid = wintypes.DWORD()
        return self.user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid)), pid.value

    def started(self, pid: int) -> int:
        """When this process started, in Windows' own count. 0: Windows doesn't say."""
        process = self.kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not process:
            return 0
        try:
            times = [wintypes.FILETIME() for _ in range(4)]
            if not self.kernel32.GetProcessTimes(process, *map(ctypes.byref, times)):
                return 0
            return times[0].dwHighDateTime << 32 | times[0].dwLowDateTime
        finally:
            self.kernel32.CloseHandle(process)

    def title(self, hwnd: int) -> str:
        title = ctypes.create_unicode_buffer(4096)
        count = self.user32.GetWindowTextW(hwnd, title, len(title))
        return title.value if 0 < count < len(title) - 1 else ""

    @staticmethod
    def _cached(cache: dict[int, tuple[float, str]], pid: int, read: Callable[[int], str]) -> str:
        now = time.monotonic()
        hit = cache.get(pid)
        if hit is not None and now - hit[0] < PID_CACHE_S:
            return hit[1]
        name = read(pid)
        if len(cache) > 512:
            cache.clear()
        cache[pid] = (now, name)
        return name

    def app_id(self, pid: int) -> str:
        return self._cached(self._app_id_cache, pid, self._read_app_id)

    def executable(self, pid: int) -> str:
        return self._cached(self._exe_cache, pid, self._read_executable)

    def _read_app_id(self, pid: int) -> str:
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

    def image_path(self, pid: int) -> str:
        """The full path of a process's program, asked now. "" if Windows doesn't say."""
        process = self.kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not process:
            return ""
        try:
            path = ctypes.create_unicode_buffer(32768)
            count = wintypes.DWORD(len(path))
            if self.kernel32.QueryFullProcessImageNameW(process, 0, path, ctypes.byref(count)):
                return path.value
            return ""
        finally:
            self.kernel32.CloseHandle(process)

    def _read_executable(self, pid: int) -> str:
        return ntpath.basename(self.image_path(pid)).casefold()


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
    edge_matches: list[MatchedVideoWindow] = []  # second choice, only if nothing else matched
    edge = session.app == "Edge"

    @api.callback_type
    def inspect(hwnd: int, _lparam: int) -> bool:
        if (user32.IsWindowVisible(hwnd) and not user32.IsIconic(hwnd)
                and not user32.GetWindow(hwnd, GW_OWNER)):
            caption = api.title(hwnd) if browser else ""
            exact = not browser or _title_matches(caption, session.title)
            if not exact and not (edge and _edge_title_matches(caption, session.title)):
                return True
            pid = api.pid(hwnd)
            # Standalone players often show artist first or only the app name.
            # Accept only a unique visible window of the matching app.
            if pid and ((executable and api.executable(pid) == executable)
                        or (package and api.app_id(pid) == package)):
                (matches if exact else edge_matches).append(
                    MatchedVideoWindow(api, hwnd, pid, session.title, session.app))
        return len(matches) < 2

    completed = user32.EnumWindows(inspect, 0)
    unique = matches or edge_matches
    return unique[0] if completed and len(unique) == 1 else None


# (enumeration completed, [(hwnd, pid, caption, minimized)])
AppWindows = tuple[bool, list[tuple[int, int, str, bool]]]


@dataclass(frozen=True)
class JumpCandidate:
    hwnd: int
    pid: int
    title: str
    is_browser: bool
    is_minimized: bool
    active_tab_matched: bool


def _enum_app_windows(
    session: MediaSession, executable: str | None, api: Any, *, include_minimized: bool = False,
) -> tuple[bool, list[tuple[int, int, str, bool]]]:
    package = session.id.split("#")[0].casefold() if "!" in session.id else None
    if not executable and not package:
        return True, []
    user32 = api.user32
    found: list[tuple[int, int, str, bool]] = []

    @api.callback_type
    def inspect(hwnd: int, _lparam: int) -> bool:
        iconic = bool(user32.IsIconic(hwnd))
        if (user32.IsWindowVisible(hwnd) and (include_minimized or not iconic)
                and not user32.GetWindow(hwnd, GW_OWNER)):
            pid = api.pid(hwnd)
            if pid and ((executable and api.executable(pid) == executable)
                        or (package and api.app_id(pid) == package)):
                found.append((hwnd, pid, api.title(hwnd), iconic))
        return True

    completed = bool(user32.EnumWindows(inspect, 0))
    return completed, found


def _session_windows(session: MediaSession, api: Any) -> AppWindows:
    """(complete, windows) of the session's app, minimized ones included."""
    from .win32_audio import audio_executable

    executable = BROWSER_EXES.get(session.app) or audio_executable(session)
    return _enum_app_windows(session, executable, api, include_minimized=True)


def find_jump_target(session: MediaSession, *, api: Any = None,
                     windows: AppWindows | None = None) -> JumpCandidate | None:
    """Resolve a unique target window for explicit Jump (includes minimized windows).

    ``windows``: a list the caller already has, to save a second scan.
    """
    return _jump_target(session, *(windows or _session_windows(session, api or _window_api())))


def _jump_target(session: MediaSession, completed: bool,
                 windows: list[tuple[int, int, str, bool]]) -> JumpCandidate | None:
    browser = session.app in BROWSER_EXES
    if not completed or not windows:
        return None
    if browser:
        if not session.title.strip():
            return None
        matches = [w for w in windows if _title_matches(w[2], session.title)]
        if not matches and session.app == "Edge":
            matches = [w for w in windows if _edge_title_matches(w[2], session.title)]
        if len(matches) == 1:
            hwnd, pid, title, iconic = matches[0]
            return JumpCandidate(hwnd, pid, title, True, iconic, True)
        return None
    if len(windows) == 1:
        hwnd, pid, title, iconic = windows[0]
        return JumpCandidate(hwnd, pid, title, False, iconic, False)
    # Multiple standalone windows (e.g. two VLC instances): tie-break by title substring.
    norm_title = normalized_title(session.title)
    if not norm_title:
        return None
    narrowed = [w for w in windows if norm_title in normalized_title(w[2])]
    if len(narrowed) == 1:
        hwnd, pid, title, iconic = narrowed[0]
        return JumpCandidate(hwnd, pid, title, False, iconic, False)
    return None


def find_browser_windows(session: MediaSession, *, api: Any = None,
                         windows: AppWindows | None = None) -> list[int]:
    """All top-level visible/minimized windows for a browser session (the tab search has its
    own time limit)."""
    if session.app not in BROWSER_EXES:
        return []
    completed, found = windows or _session_windows(session, api or _window_api())
    return [w[0] for w in found] if completed else []


def chromium_windows(api: Any = None) -> tuple[bool, list[tuple[int, str]]]:
    """(complete, [(hwnd, app name)]) of every Chromium browser window, minimized ones included."""
    api = api if api is not None else _window_api()
    user32 = api.user32
    names = {exe: app for app, exe in BROWSER_EXES.items() if app in CHROMIUM_APPS}
    found: list[tuple[int, str]] = []

    @api.callback_type
    def inspect(hwnd: int, _lparam: int) -> bool:
        if user32.IsWindowVisible(hwnd) and not user32.GetWindow(hwnd, GW_OWNER):
            app = names.get(api.executable(api.pid(hwnd)))
            if app is not None:
                found.append((hwnd, app))
        return True

    return bool(user32.EnumWindows(inspect, 0)), found


def _wait_for_foreground(
    user32: Any, hwnd: int, deadline: float, *, clock: Callable[[], float], sleep: Callable[[float], None],
) -> bool:
    while True:
        if user32.GetForegroundWindow() == hwnd:
            return True
        if clock() >= deadline:
            return False
        sleep(0.015)


def activate_window(
    hwnd: int,
    api: Any = None,
    *,
    alt_key_event: Callable[[bool], None] | None = None,
    guard: Callable[[], bool] = lambda: True,
    timeout_s: float = 0.35,
    sleep: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> bool:
    """Restore (only if minimized) and foreground ``hwnd`` with escalating fallbacks.

    1. ``SW_RESTORE`` only when ``IsIconic(hwnd)`` (never on maximized/fullscreen).
    2. Direct ``SetForegroundWindow``.
    3. ``AttachThreadInput`` bridge (always detached in ``finally``).
    4. Guarded ``VK_MENU`` tap via ``alt_key_event(down)`` (always released in ``finally``).

    Windows that don't respond are left alone: waiting for one could block this thread for good.
    """
    api = api if api is not None else _window_api()
    user32, kernel32 = api.user32, api.kernel32
    if user32.IsHungAppWindow(hwnd):
        return False

    if user32.IsIconic(hwnd):
        if not guard():
            return False
        user32.ShowWindowAsync(hwnd, SW_RESTORE)  # doesn't wait for the other program
        restored_by = clock() + RESTORE_WAIT_S
        while user32.IsIconic(hwnd) and clock() < restored_by:
            sleep(0.015)
    end = clock() + timeout_s

    # Step 1: Direct SetForegroundWindow.
    if not guard():
        return False
    try:
        user32.SetForegroundWindow(hwnd)
    except Exception:
        pass
    if _wait_for_foreground(user32, hwnd, min(end, clock() + 0.15), clock=clock, sleep=sleep):
        return True

    # Step 2: AttachThreadInput bridge.
    fg_hwnd = user32.GetForegroundWindow()
    if fg_hwnd and not user32.IsHungAppWindow(fg_hwnd) and not user32.IsHungAppWindow(hwnd):
        fg_tid = user32.GetWindowThreadProcessId(fg_hwnd, None)
        cur_tid = kernel32.GetCurrentThreadId()
        if fg_tid and cur_tid and fg_tid != cur_tid:
            attached = False
            try:
                if not guard():
                    return False
                attached = bool(user32.AttachThreadInput(cur_tid, fg_tid, True))
                if not guard():
                    return False
                user32.BringWindowToTop(hwnd)
                if not guard():
                    return False
                user32.SetForegroundWindow(hwnd)
            except Exception:
                pass
            finally:
                if attached:
                    user32.AttachThreadInput(cur_tid, fg_tid, False)
            if _wait_for_foreground(user32, hwnd, min(end, clock() + 0.10), clock=clock, sleep=sleep):
                return True

    # Step 3: Guarded Alt (VK_MENU) tap fallback.
    if alt_key_event is not None:
        pressed = False
        try:
            if not guard():
                return False
            alt_key_event(True)
            pressed = True
            if not guard():
                return False
            user32.SetForegroundWindow(hwnd)
        except Exception:
            pass
        finally:
            if pressed:
                alt_key_event(False)
        if _wait_for_foreground(user32, hwnd, end, clock=clock, sleep=sleep):
            return True

    return _wait_for_foreground(user32, hwnd, end, clock=clock, sleep=sleep)


def send_alt_key(down: bool) -> None:
    """Inject a single VK_MENU press or release for guarded foreground fallback."""
    from .win32_input import INPUT, keybd_input

    user32 = _window_api().user32
    item = keybd_input(VK_MENU, 0, 0 if down else KEYEVENTF_KEYUP)
    for _ in range(1 if down else 2):  # a refused release would leave Alt pressed
        if user32.SendInput(1, ctypes.byref(item), ctypes.sizeof(INPUT)) == 1:
            return


def _window_monitor_info(
    hwnd: int, api: Any,
) -> tuple[tuple[int, int], tuple[int, int, int, int], bool] | None:
    user32 = api.user32
    # Windows uses the pre-minimize rectangle. rcNormalPosition is in workspace
    # coordinates and can point across a screen boundary beside a top/left taskbar.
    flag = MONITOR_DEFAULTTONEAREST if user32.IsIconic(hwnd) else MONITOR_DEFAULTTONULL
    monitor = user32.MonitorFromWindow(hwnd, flag)
    info = MONITORINFOEXW(cbSize=ctypes.sizeof(MONITORINFOEXW))
    if not monitor or not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        return None
    rect = info.rcMonitor
    rect_tuple = (rect.left, rect.top, rect.right, rect.bottom)
    cursor = wintypes.POINT()
    here = bool(user32.GetCursorPos(ctypes.byref(cursor))
                and rect.left <= cursor.x < rect.right and rect.top <= cursor.y < rect.bottom)
    center = ((rect.left + rect.right) // 2, (rect.top + rect.bottom) // 2)
    return center, rect_tuple, here


def window_monitor_center(hwnd: int, *, api: Any = None) -> tuple[int, int] | None:
    """Return the monitor center for ``hwnd`` (uses normal placement when minimized)."""
    api = api if api is not None else _window_api()
    info = _window_monitor_info(hwnd, api)
    return info[0] if info is not None else None


def locate_media(session: MediaSession, *, api: Any = None) -> MediaSession:
    """Resolve visible/minimized media on the worker without invoking UIA during polling."""
    api = api if api is not None else _window_api()
    windows = _session_windows(session, api)
    candidate = find_jump_target(session, api=api, windows=windows)
    hwnd: int | None = candidate.hwnd if candidate is not None else None
    multi_browser = False
    if hwnd is None and session.app in BROWSER_EXES:
        # Never guess display when 2+ browser windows exist; keep can_jump=True so
        # explicit jump can locate the exact background tab lazily via UIA.
        browser_hwnds = find_browser_windows(session, api=api, windows=windows)
        if len(browser_hwnds) == 1:
            hwnd = browser_hwnds[0]
        elif len(browser_hwnds) >= 2 and session.title.strip():
            multi_browser = True
    if hwnd is None:
        return replace(session, can_jump=True) if multi_browser else session
    info = _window_monitor_info(hwnd, api)
    if info is None:
        return session
    center, rect_tuple, here = info
    return replace(session, monitor_center=center, monitor_rect=rect_tuple, under_cursor=here, can_jump=True)
