"""Win32 lock, sleep, hibernate, restart and shut down. Nothing is forced: Windows asks about unsaved work."""
from __future__ import annotations

import ctypes
import logging
from collections.abc import Callable
from typing import Any

from .win32_dll import system_dll

log = logging.getLogger("pcremote.power")

TOKEN_ADJUST_PRIVILEGES, TOKEN_QUERY = 0x20, 0x8
SE_PRIVILEGE_ENABLED = 0x2
SHUTDOWN_RESTART, SHUTDOWN_POWEROFF = 0x4, 0x8
SHUTDOWN_HYBRID = 0x200  # a normal shutdown with Fast Startup, if that is on
REASON_PLANNED_OTHER = 0x80000000
ERROR_SHUTDOWN_IN_PROGRESS = 1115
ERROR_NOT_ALL_ASSIGNED = 1300
ERROR_SHUTDOWN_USERS_LOGGED_ON = 1191
ERROR_MACHINE_LOCKED = 1271
END_ERRORS = {ERROR_SHUTDOWN_USERS_LOGGED_ON: "other_users", ERROR_MACHINE_LOCKED: "locked"}
WTS_CURRENT_SESSION = 0xFFFFFFFF
WTS_SESSION_INFO_EX = 25
SESSION_LOCKED, SESSION_UNLOCKED = 0, 1


class Luid(ctypes.Structure):
    _fields_ = [("low", ctypes.c_uint32), ("high", ctypes.c_int32)]


class TokenPrivileges(ctypes.Structure):
    """TOKEN_PRIVILEGES with room for one privilege."""

    _fields_ = [("count", ctypes.c_uint32), ("luid", Luid), ("attributes", ctypes.c_uint32)]


class SessionInfoEx(ctypes.Structure):
    """The start of WTSINFOEXW. The union after ``level`` is aligned to 8 bytes."""

    _fields_ = [("level", ctypes.c_uint32), ("_pad", ctypes.c_uint32), ("session_id", ctypes.c_uint32),
                ("state", ctypes.c_int32), ("flags", ctypes.c_int32)]


class Win32Power:
    """``power.PowerProvider`` for the signed-in user. ``dlls`` replaces the system DLLs in tests."""

    def __init__(self, dlls: dict[str, Any] | None = None) -> None:
        def dll(name: str) -> Any:
            return dlls[name] if dlls is not None else system_dll(f"{name}.dll", use_last_error=True)

        self._last_error: Callable[[], int] = (
            dlls["kernel32"].GetLastError if dlls is not None else getattr(ctypes, "get_last_error"))

        self._user, self._kernel, self._advapi = dll("user32"), dll("kernel32"), dll("advapi32")
        self._powr, self._wts = dll("powrprof"), dll("wtsapi32")
        handle, dword, boolean = ctypes.c_void_p, ctypes.c_uint32, ctypes.c_ubyte
        self._kernel.GetCurrentProcess.restype = handle
        self._kernel.CloseHandle.argtypes = [handle]
        self._advapi.OpenProcessToken.argtypes = [handle, dword, ctypes.POINTER(handle)]
        self._advapi.LookupPrivilegeValueW.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.POINTER(Luid)]
        self._advapi.AdjustTokenPrivileges.argtypes = [
            handle, ctypes.c_int, ctypes.POINTER(TokenPrivileges), dword, handle, handle]
        self._advapi.InitiateShutdownW.argtypes = [ctypes.c_wchar_p, ctypes.c_wchar_p, dword, dword, dword]
        self._advapi.InitiateShutdownW.restype = dword
        self._powr.IsPwrSuspendAllowed.restype = boolean
        self._powr.IsPwrHibernateAllowed.restype = boolean
        self._powr.SetSuspendState.argtypes = [boolean, boolean, boolean]
        self._powr.SetSuspendState.restype = boolean
        self._wts.WTSQuerySessionInformationW.argtypes = [
            handle, dword, ctypes.c_int, ctypes.POINTER(handle), ctypes.POINTER(dword)]
        self._wts.WTSFreeMemory.argtypes = [handle]
        self._wts.WTSFreeMemory.restype = None

    def actions(self) -> tuple[str, ...]:
        # False on PCs with Modern Standby (S0), where SetSuspendState isn't documented to work.
        sleep = ("sleep",) if self._powr.IsPwrSuspendAllowed() else ()
        return "lock", *sleep, "restart", "shutdown"

    def is_locked(self) -> bool | None:
        buffer, size = ctypes.c_void_p(), ctypes.c_uint32()
        if not self._wts.WTSQuerySessionInformationW(None, WTS_CURRENT_SESSION, WTS_SESSION_INFO_EX,
                                                     ctypes.byref(buffer), ctypes.byref(size)):
            return None
        try:
            if not buffer.value or size.value < ctypes.sizeof(SessionInfoEx):
                return None
            info = SessionInfoEx.from_address(buffer.value)
            if info.level != 1 or info.flags not in (SESSION_LOCKED, SESSION_UNLOCKED):
                return None
            return info.flags == SESSION_LOCKED
        finally:
            self._wts.WTSFreeMemory(buffer)

    def lock(self) -> bool:
        return bool(self._user.LockWorkStation())

    def suspend(self) -> bool:
        self._allow_shutdown()
        return bool(self._powr.SetSuspendState(0, 0, 0))

    def can_hibernate(self) -> bool:
        return bool(self._powr.IsPwrHibernateAllowed()) and self._allow_shutdown()

    def hibernate(self) -> bool:
        self._allow_shutdown()
        return bool(self._powr.SetSuspendState(1, 0, 0))

    def end(self, restart: bool) -> str:
        self._allow_shutdown()
        flags = SHUTDOWN_RESTART if restart else SHUTDOWN_POWEROFF | SHUTDOWN_HYBRID
        error = self._advapi.InitiateShutdownW(None, None, 0, flags, REASON_PLANNED_OTHER)
        if error in (0, ERROR_SHUTDOWN_IN_PROGRESS):
            return "ok"
        log.warning("InitiateShutdown error %d", error)
        return END_ERRORS.get(error, "failed")

    def _allow_shutdown(self) -> bool:
        """Switch on this process's right to shut down, which sleep and hibernate need too.

        False if it doesn't have it; the call after it then says so.
        """
        token = ctypes.c_void_p()
        if not self._advapi.OpenProcessToken(self._kernel.GetCurrentProcess(),
                                             TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, ctypes.byref(token)):
            return False
        try:
            wanted = TokenPrivileges(count=1, attributes=SE_PRIVILEGE_ENABLED)
            if not self._advapi.LookupPrivilegeValueW(None, "SeShutdownPrivilege", ctypes.byref(wanted.luid)):
                return False
            # Windows says yes even when the right is missing; only the last error tells.
            return bool(self._advapi.AdjustTokenPrivileges(token, 0, ctypes.byref(wanted), 0, None, None)
                        and self._last_error() != ERROR_NOT_ALL_ASSIGNED)
        finally:
            self._kernel.CloseHandle(token)
