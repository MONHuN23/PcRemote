"""Read-only file checks for the approved apps (M8.6), and which known apps are installed."""
from __future__ import annotations

import ctypes
import logging
import ntpath
import os
import sys
from collections.abc import Callable
from typing import Any

from .apps import SOUND_SETTINGS, AppEntry, PcFiles
from .win32_dll import system_dll

log = logging.getLogger("pcremote.apps")

DRIVE_FIXED = 3
FILE_VER_GET_NEUTRAL = 0x2  # not the translated copy of the names
APP_PATHS = r"Software\Microsoft\Windows\CurrentVersion\App Paths"
KNOWN_APPS = (  # name, program, places to look if Windows has no App Paths entry
    ("Brave", "brave.exe", ()),
    ("Chrome", "chrome.exe", ()),
    ("Edge", "msedge.exe", ()),
    ("Firefox", "firefox.exe", ()),
    ("VLC", "vlc.exe", (r"%ProgramFiles%\VideoLAN\VLC\vlc.exe",)),
    ("Spotify", "spotify.exe", (r"%APPDATA%\Spotify\Spotify.exe",)),
    ("Visual Studio Code", "code.exe", (r"%LOCALAPPDATA%\Programs\Microsoft VS Code\Code.exe",
                                        r"%ProgramFiles%\Microsoft VS Code\Code.exe")),
    ("Calculator", "calc.exe", (r"%SystemRoot%\System32\calc.exe",)),
)


class Win32Files:
    """``apps.PcFiles``. ``dlls`` replaces the system DLLs in tests."""

    def __init__(self, dlls: dict[str, Any] | None = None) -> None:
        def dll(name: str) -> Any:
            return dlls[name] if dlls is not None else system_dll(f"{name}.dll", use_last_error=True)

        self._kernel, self._version = dll("kernel32"), dll("version")
        dword, pointer = ctypes.c_uint32, ctypes.c_void_p
        self._kernel.GetDriveTypeW.argtypes = [ctypes.c_wchar_p]
        self._version.GetFileVersionInfoSizeExW.argtypes = [dword, ctypes.c_wchar_p, ctypes.POINTER(dword)]
        self._version.GetFileVersionInfoSizeExW.restype = dword
        self._version.GetFileVersionInfoExW.argtypes = [dword, ctypes.c_wchar_p, dword, dword, pointer]
        self._version.VerQueryValueW.argtypes = [
            pointer, ctypes.c_wchar_p, ctypes.POINTER(pointer), ctypes.POINTER(dword)]

    def real_path(self, path: str) -> str:
        return os.path.realpath(path, strict=True)

    def is_fixed_drive(self, path: str) -> bool:
        return bool(self._kernel.GetDriveTypeW(ntpath.splitdrive(path)[0] + "\\") == DRIVE_FIXED)

    def is_file(self, path: str) -> bool:
        return os.path.isfile(path)

    def is_folder(self, path: str) -> bool:
        return os.path.isdir(path)

    def identity(self, path: str) -> str:
        """Who made it and what it calls itself: that stays the same when it updates itself.

        This tells programs apart, it is no proof of origin. A program that doesn't say who it is
        counts as another one as soon as its file changes.
        """
        names = self._names(path)
        if names:
            return "|".join(names)
        info = os.stat(path)
        return f"{info.st_size}:{info.st_mtime_ns}"

    def description(self, path: str) -> str:
        """What the program calls itself, as Task Manager shows it. "": it doesn't say."""
        return next(filter(None, self._names(path, ("FileDescription", "ProductName"))), "")

    def _names(self, path: str, keys: tuple[str, ...] = ("CompanyName", "ProductName", "OriginalFilename"),
               ) -> tuple[str, ...]:
        size = self._version.GetFileVersionInfoSizeExW(FILE_VER_GET_NEUTRAL, path, None)
        if not size:
            return ()
        data = ctypes.create_string_buffer(size)
        if not self._version.GetFileVersionInfoExW(FILE_VER_GET_NEUTRAL, path, 0, size, data):
            return ()
        pairs = self._value(data, "\\VarFileInfo\\Translation")
        if pairs is None or pairs[1] < 4:
            return ()
        language, codepage = (ctypes.c_uint16 * 2).from_address(pairs[0])
        found = []
        for key in keys:
            value = self._value(data, f"\\StringFileInfo\\{language:04x}{codepage:04x}\\{key}")
            found.append(ctypes.wstring_at(value[0]).strip() if value is not None else "")
        return tuple(found) if any(found) else ()

    def _value(self, data: Any, key: str) -> tuple[int, int] | None:
        address, length = ctypes.c_void_p(), ctypes.c_uint32()
        if not self._version.VerQueryValueW(data, key, ctypes.byref(address), ctypes.byref(length)):
            return None
        return (address.value, length.value) if address.value and length.value else None


class AnyFiles:
    """``apps.PcFiles`` where there is no Windows (``--dry-run``): every well-formed path exists."""

    def real_path(self, path: str) -> str:
        return path

    def is_fixed_drive(self, path: str) -> bool:
        return True

    def is_file(self, path: str) -> bool:
        return True

    def is_folder(self, path: str) -> bool:
        return True

    def identity(self, path: str) -> str:
        return "dry run"


def pc_files(dry_run: bool) -> PcFiles | None:
    """None: this PC can't open apps for the phone. The checks only read, so ``--dry-run`` on
    Windows has the real ones."""
    if sys.platform != "win32":
        return AnyFiles() if dry_run else None
    try:
        return Win32Files()
    except (AttributeError, OSError) as exc:
        log.warning("approved apps unavailable: %s", exc)
        return None


def registered_path(program: str) -> str | None:
    """Where Windows says ``program`` is installed (App Paths)."""
    if sys.platform != "win32":
        return None
    import winreg

    for root in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
        try:
            value, kind = winreg.QueryValueEx(winreg.OpenKey(root, f"{APP_PATHS}\\{program}"), "")
        except OSError:
            continue
        if isinstance(value, str) and kind in (winreg.REG_SZ, winreg.REG_EXPAND_SZ):
            return os.path.expandvars(value).strip().strip('"')
    return None


def suggested_apps(files: PcFiles, look_up: Callable[[str], str | None] = registered_path,
                   ) -> list[AppEntry]:
    """Installed apps that are worth offering. They are only drafts: nothing is approved here."""
    found = []
    for name, program, places in KNOWN_APPS:
        for path in filter(None, (look_up(program), *map(ntpath.expandvars, places))):
            if "%" in path:
                continue  # that folder isn't known here
            try:
                real = files.real_path(path)
            except OSError:
                continue
            if files.is_file(real) and ntpath.basename(real).casefold() == program:
                found.append(AppEntry("draft", name, real))
                break
    return [*found, AppEntry("draft", "Sound settings", SOUND_SETTINGS)]
