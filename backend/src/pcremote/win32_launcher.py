"""Find, bring forward and start approved apps with Win32 (M8.6). See ``launcher.py`` for the rules."""
from __future__ import annotations

import ctypes
import logging
import ntpath
import os
import subprocess
import sys
from collections.abc import Callable, Iterator, Mapping
from contextlib import contextmanager
from typing import Any
from uuid import UUID

from .apps import EDITORS, SOUND_SETTINGS, AppEntry
from .win32_display import RECT
from .win32_dll import system_dll
from .win32_video import GW_OWNER, _window_api, _window_monitor_info, activate_window, send_alt_key

log = logging.getLogger("pcremote.launcher")

GWL_EXSTYLE = -20
WS_EX_TOOLWINDOW = 0x80
DWMWA_CLOAKED = 14
DETACHED_PROCESS, CREATE_NEW_PROCESS_GROUP = 0x8, 0x200
ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND = 2, 3
ERROR_ELEVATION_REQUIRED = 740
VT_LPWSTR = 31

# Store apps have no window of their own: Windows shows them in a frame that names the app.
FRAME_HOST = "applicationframehost.exe"
STORE_APPS = {
    "calc.exe": "microsoft.windowscalculator_8wekyb3d8bbwe!app",
    SOUND_SETTINGS: "windows.immersivecontrolpanel_cw5n1h2txyewy!microsoft.windows.immersivecontrolpanel",
}


class Win32Desk:
    """``launcher.AppDesk`` for the signed-in user. The arguments replace Windows in tests."""

    def __init__(self, is_locked: Callable[[], bool | None], *, api: Any = None,
                 dlls: dict[str, Any] | None = None, app_id: Callable[[int], str | None] | None = None,
                 popen: Callable[..., Any] = subprocess.Popen,
                 open_link: Callable[[str], None] | None = None) -> None:
        def dll(name: str) -> Any:
            return dlls[name] if dlls is not None else system_dll(f"{name}.dll", use_last_error=True)

        self._is_locked = is_locked
        self._api = api if api is not None else _window_api()
        self._kernel, self._shell, self._dwm = dll("kernel32"), dll("shell32"), dll("dwmapi")
        self._app_id = app_id or window_app_id
        self._popen = popen
        self._open_link = open_link or getattr(os, "startfile")
        dword, pointer = ctypes.c_uint32, ctypes.c_void_p
        self._kernel.WTSGetActiveConsoleSessionId.restype = dword
        self._kernel.GetCurrentProcessId.restype = dword
        self._kernel.ProcessIdToSessionId.argtypes = [dword, ctypes.POINTER(dword)]
        self._kernel.SetDllDirectoryW.argtypes = [ctypes.c_wchar_p]
        self._dwm.DwmGetWindowAttribute.argtypes = [pointer, dword, pointer, dword]

    def usable(self) -> bool:
        session = ctypes.c_uint32()
        return (bool(self._kernel.ProcessIdToSessionId(self._kernel.GetCurrentProcessId(), ctypes.byref(session)))
                and session.value == self._kernel.WTSGetActiveConsoleSessionId()
                and self._is_locked() is False)

    def elevated(self) -> bool:
        return bool(self._shell.IsUserAnAdmin())

    # -- windows -----------------------------------------------------------------

    def windows(self, entry: AppEntry) -> list[int] | None:
        user32 = self._api.user32
        found: list[int] = []
        unclear = False

        @self._api.callback_type  # type: ignore[untyped-decorator, unused-ignore]
        def inspect(hwnd: int, _lparam: int) -> bool:
            nonlocal unclear
            if user32.IsWindowVisible(hwnd) and not user32.GetWindow(hwnd, GW_OWNER):
                match = self._belongs(hwnd, entry)
                if match:
                    found.append(hwnd)
                unclear = unclear or match is None
            return True

        completed = user32.EnumWindows(inspect, 0)
        return found if completed and not unclear else None

    def _belongs(self, hwnd: int, entry: AppEntry) -> bool | None:
        """Is it a normal window of ``entry``'s own program? None: can't tell."""
        path = self._api.image_path(self._api.pid(hwnd)).casefold()
        store_app = STORE_APPS.get(entry.program if entry.is_program else entry.target)
        if store_app is not None and ntpath.basename(path) == FRAME_HOST:
            if self._cloaked(hwnd):
                return False  # left over from an app that was closed
            app_id = self._app_id(hwnd)
            return None if app_id is None else app_id.casefold() == store_app
        if not entry.is_program or path != entry.target.casefold() or not self._is_main(hwnd):
            return False
        return not entry.project or shows_project(self._api.title(hwnd), entry)

    def _is_main(self, hwnd: int) -> bool:
        """Leave out what a program only has for itself: tool windows, empty or nameless ones."""
        user32, bounds = self._api.user32, RECT()
        return (not user32.GetWindowLongW(hwnd, GWL_EXSTYLE) & WS_EX_TOOLWINDOW
                and bool(self._api.title(hwnd))
                and (bool(user32.IsIconic(hwnd))
                     or (bool(user32.GetWindowRect(hwnd, ctypes.byref(bounds)))
                         and bounds.right > bounds.left and bounds.bottom > bounds.top)))

    def _cloaked(self, hwnd: int) -> bool:
        value = ctypes.c_uint32()
        return (self._dwm.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ctypes.byref(value), 4) == 0
                and value.value != 0)

    def screen(self, window: int) -> tuple[int, int, int, int] | None:
        info = _window_monitor_info(window, self._api)
        return info[1] if info is not None else None

    def bring_forward(self, window: int, entry: AppEntry) -> bool:
        # Asked again, because Windows reuses window and process numbers.
        return (self._belongs(window, entry) is True
                and activate_window(window, self._api, alt_key_event=send_alt_key))

    # -- start -------------------------------------------------------------------

    def start(self, entry: AppEntry) -> str:
        try:
            if not entry.is_program:
                self._open_link(SOUND_SETTINGS)
                return "ok"
            with self._own_dlls_only():
                self._popen(
                    [entry.target, *entry.arguments], executable=entry.target, shell=False,
                    cwd=entry.folder or ntpath.dirname(entry.target), env=clean_environment(os.environ),
                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                    close_fds=True, creationflags=DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP)
            return "ok"
        except OSError as exc:
            code = getattr(exc, "winerror", None)
            log.warning("app %s: Windows error %s", entry.id, code)
            if code == ERROR_ELEVATION_REQUIRED:
                return "admin"  # never asked for: nobody may be there to answer Windows
            return "missing" if code in (ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND) else "failed"

    @contextmanager
    def _own_dlls_only(self) -> Iterator[None]:
        """PcRemote.exe unpacks its DLLs into a folder that every program it starts would search too."""
        bundle = getattr(sys, "_MEIPASS", None)
        if bundle is None:
            yield
            return
        self._kernel.SetDllDirectoryW(None)
        try:
            yield
        finally:
            self._kernel.SetDllDirectoryW(bundle)


def clean_environment(environment: Mapping[str, str]) -> dict[str, str]:
    """Without what PcRemote.exe set for itself."""
    bundle = getattr(sys, "_MEIPASS", None)
    if bundle is None:
        return dict(environment)
    inside = bundle.casefold()
    result = {}
    for name, value in environment.items():
        if name.upper().startswith(("_PYI", "_MEI")):
            continue
        if inside in value.casefold():
            value = os.pathsep.join(part for part in value.split(os.pathsep) if inside not in part.casefold())
            if not value:
                continue
        result[name] = value
    return result


def shows_project(title: str, entry: AppEntry) -> bool:
    """VS Code's own title form: ``<file> - <folder> - Visual Studio Code``. Only a hint: another
    folder may have the same name."""
    folder = ntpath.basename(entry.project.rstrip("\\"))
    ending = f"{folder} - {EDITORS[entry.program]}"
    return bool(folder) and (title == ending or title.endswith(f" - {ending}"))


class _PropertyKey(ctypes.Structure):
    _fields_ = [("format", ctypes.c_byte * 16), ("id", ctypes.c_uint32)]


class _PropVariant(ctypes.Structure):
    _fields_ = [("type", ctypes.c_uint16), ("_reserved", ctypes.c_uint16 * 3),
                ("text", ctypes.c_void_p), ("_rest", ctypes.c_void_p)]


def window_app_id(hwnd: int) -> str | None:
    """The app's ID on a window (System.AppUserModel.ID). "": it has none. None: can't tell."""
    def guid(value: str) -> Any:
        return (ctypes.c_byte * 16).from_buffer_copy(UUID(value).bytes_le)

    ole, shell = system_dll("ole32.dll"), system_dll("shell32.dll")
    pointer, hresult = ctypes.c_void_p, ctypes.c_int32
    shell.SHGetPropertyStoreForWindow.argtypes = [pointer, pointer, ctypes.POINTER(pointer)]
    ole.CoInitializeEx.argtypes = [pointer, ctypes.c_uint32]
    ole.PropVariantClear.argtypes = [pointer]
    initialized = ole.CoInitializeEx(None, 0) >= 0
    store, value = pointer(), _PropVariant()
    try:
        if shell.SHGetPropertyStoreForWindow(
                hwnd, ctypes.byref(guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99")), ctypes.byref(store)) < 0:
            return None
        table = ctypes.cast(store, ctypes.POINTER(ctypes.POINTER(pointer))).contents
        key = _PropertyKey(guid("9f4c2855-9f79-4b39-a8d0-e1d42de1d5f3"), 5)
        get_value = ctypes.WINFUNCTYPE(hresult, pointer, pointer, pointer)(table[5])  # type: ignore[attr-defined, unused-ignore]
        if get_value(store, ctypes.byref(key), ctypes.byref(value)) < 0:
            return None
        return ctypes.wstring_at(value.text) if value.type == VT_LPWSTR and value.text else ""
    finally:
        ole.PropVariantClear(ctypes.byref(value))
        if store.value:
            table = ctypes.cast(store, ctypes.POINTER(ctypes.POINTER(pointer))).contents
            ctypes.WINFUNCTYPE(ctypes.c_uint32, pointer)(table[2])(store)  # type: ignore[attr-defined, unused-ignore]
        if initialized:
            ole.CoUninitialize()
