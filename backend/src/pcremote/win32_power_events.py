"""Hidden top-level Win32 message window for OS shutdown and sleep notifications.

Windows delivers ``WM_QUERYENDSESSION``, ``WM_ENDSESSION`` and ``WM_POWERBROADCAST``
to top-level windows (not ``HWND_MESSAGE`` message-only windows). Registering with
``RegisterSuspendResumeNotification`` ensures ``PBT_APMSUSPEND`` is also delivered
on Modern Standby (S0ix) systems.

Runs on its own daemon thread blocked in ``GetMessageW`` (zero polling / 0% idle CPU).
Never vetoes Windows shutdown or blocks OS power transitions beyond a short flush bound.
"""
from __future__ import annotations

import ctypes
from ctypes import wintypes
import logging
import threading
from collections.abc import Callable
from typing import Any

from .win32_dll import system_dll

log = logging.getLogger("pcremote.power")

WM_DESTROY = 0x0002
WM_CLOSE = 0x0010
WM_QUERYENDSESSION = 0x0011
WM_ENDSESSION = 0x0016
WM_POWERBROADCAST = 0x0218

ENDSESSION_LOGOFF = 0x80000000
PBT_APMSUSPEND = 0x0004
DEVICE_NOTIFY_WINDOW_HANDLE = 0x00000000
WS_OVERLAPPED = 0x00000000

LRESULT = ctypes.c_ssize_t
WPARAM = ctypes.c_size_t
LPARAM = ctypes.c_ssize_t
_FUNCTYPE = getattr(ctypes, "WINFUNCTYPE", ctypes.CFUNCTYPE)
WNDPROC = _FUNCTYPE(LRESULT, wintypes.HWND, wintypes.UINT, WPARAM, LPARAM)


class WNDCLASSEXW(ctypes.Structure):
    _fields_ = [
        ("cbSize", wintypes.UINT),
        ("style", wintypes.UINT),
        ("lpfnWndProc", WNDPROC),
        ("cbClsExtra", ctypes.c_int),
        ("cbWndExtra", ctypes.c_int),
        ("hInstance", wintypes.HINSTANCE),
        ("hIcon", wintypes.HICON),
        ("hCursor", wintypes.HANDLE),
        ("hbrBackground", wintypes.HBRUSH),
        ("lpszMenuName", wintypes.LPCWSTR),
        ("lpszClassName", wintypes.LPCWSTR),
        ("hIconSm", wintypes.HICON),
    ]


def classify_window_message(msg: int, wparam: int, lparam: int) -> tuple[str | None, int | None]:
    """Map a Win32 message to ``(power_event, wndproc_return)``.

    Returns ``(None, None)`` when ``DefWindowProcW`` should handle the message.
    ``WM_QUERYENDSESSION`` always allows shutdown and emits no event yet so a
    shutdown cancelled by another app never causes a false disconnect.
    ``ENDSESSION_LOGOFF`` emits no event because signing out is not a PC power-off.
    """
    if msg == WM_QUERYENDSESSION:
        return None, 1
    if msg == WM_ENDSESSION:
        if lparam & ENDSESSION_LOGOFF:
            return None, 0
        return ("shutdown" if wparam else "shutdown_canceled"), 0
    if msg == WM_POWERBROADCAST and wparam == PBT_APMSUSPEND:
        return "sleep", 1
    return None, None


class Win32PowerEventWatcher:
    """Watches Windows shutdown and sleep broadcasts via a hidden top-level window."""

    def __init__(self, on_event: Callable[[str], None], *, dlls: dict[str, Any] | None = None) -> None:
        self._on_event = on_event
        self._dlls = dlls
        self._thread: threading.Thread | None = None
        self._ready = threading.Event()
        self._hwnd: int | None = None
        self._class_name = f"PcRemotePowerWatch_{id(self)}"
        self._wndproc_ref: Any | None = None
        self._stopped = False

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stopped = False
        self._ready.clear()
        self._thread = threading.Thread(target=self._run, name="pcremote-power-watch", daemon=True)
        self._thread.start()
        self._ready.wait(timeout=1.0)

    def stop(self) -> None:
        self._stopped = True
        hwnd = self._hwnd
        if hwnd:
            try:
                user32 = self._dll("user32")
                user32.PostMessageW(hwnd, WM_CLOSE, 0, 0)
            except Exception:
                log.debug("could not post WM_CLOSE to power watcher", exc_info=True)
        thread = self._thread
        if thread is not None and thread.is_alive() and thread is not threading.current_thread():
            thread.join(timeout=1.5)
        self._thread = None

    def _dll(self, name: str) -> Any:
        return self._dlls[name] if self._dlls is not None else system_dll(f"{name}.dll", use_last_error=True)

    def _configure_dlls(self, user32: Any, kernel32: Any) -> None:
        kernel32.GetModuleHandleW.argtypes = [wintypes.LPCWSTR]
        kernel32.GetModuleHandleW.restype = wintypes.HMODULE

        user32.RegisterClassExW.argtypes = [ctypes.POINTER(WNDCLASSEXW)]
        user32.RegisterClassExW.restype = wintypes.ATOM
        user32.UnregisterClassW.argtypes = [wintypes.LPCWSTR, wintypes.HINSTANCE]
        user32.UnregisterClassW.restype = wintypes.BOOL
        user32.CreateWindowExW.argtypes = [
            wintypes.DWORD, wintypes.LPCWSTR, wintypes.LPCWSTR, wintypes.DWORD,
            ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
            wintypes.HWND, wintypes.HMENU, wintypes.HINSTANCE, wintypes.LPVOID,
        ]
        user32.CreateWindowExW.restype = wintypes.HWND
        user32.DestroyWindow.argtypes = [wintypes.HWND]
        user32.DestroyWindow.restype = wintypes.BOOL
        user32.DefWindowProcW.argtypes = [wintypes.HWND, wintypes.UINT, WPARAM, LPARAM]
        user32.DefWindowProcW.restype = LRESULT
        user32.GetMessageW.argtypes = [ctypes.POINTER(wintypes.MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
        user32.GetMessageW.restype = wintypes.BOOL
        user32.TranslateMessage.argtypes = [ctypes.POINTER(wintypes.MSG)]
        user32.TranslateMessage.restype = wintypes.BOOL
        user32.DispatchMessageW.argtypes = [ctypes.POINTER(wintypes.MSG)]
        user32.DispatchMessageW.restype = LRESULT
        user32.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, WPARAM, LPARAM]
        user32.PostMessageW.restype = wintypes.BOOL
        user32.PostQuitMessage.argtypes = [ctypes.c_int]
        user32.PostQuitMessage.restype = None
        if hasattr(user32, "RegisterSuspendResumeNotification"):
            user32.RegisterSuspendResumeNotification.argtypes = [wintypes.HANDLE, wintypes.DWORD]
            user32.RegisterSuspendResumeNotification.restype = wintypes.HANDLE
        if hasattr(user32, "UnregisterSuspendResumeNotification"):
            user32.UnregisterSuspendResumeNotification.argtypes = [wintypes.HANDLE]
            user32.UnregisterSuspendResumeNotification.restype = wintypes.BOOL

    def _run(self) -> None:
        user32 = kernel32 = None
        hinst = None
        registered = False
        suspend_handle = None
        try:
            user32, kernel32 = self._dll("user32"), self._dll("kernel32")
            self._configure_dlls(user32, kernel32)
            hinst = kernel32.GetModuleHandleW(None)

            def wndproc(hwnd: Any, msg: int, wparam: int, lparam: int) -> int:
                if msg == WM_CLOSE:
                    user32.DestroyWindow(hwnd)
                    return 0
                if msg == WM_DESTROY:
                    user32.PostQuitMessage(0)
                    return 0
                event, result = classify_window_message(msg, wparam, lparam)
                if event is not None and not self._stopped:
                    try:
                        self._on_event(event)
                    except Exception:
                        log.debug("power event callback failed", exc_info=True)
                if result is not None:
                    return result
                return int(user32.DefWindowProcW(hwnd, msg, wparam, lparam))

            self._wndproc_ref = WNDPROC(wndproc)
            wc = WNDCLASSEXW(
                cbSize=ctypes.sizeof(WNDCLASSEXW),
                lpfnWndProc=self._wndproc_ref,
                hInstance=hinst,
                lpszClassName=self._class_name,
            )
            if not user32.RegisterClassExW(ctypes.byref(wc)):
                log.warning("power event watcher: RegisterClassExW failed")
                return
            registered = True

            hwnd = user32.CreateWindowExW(
                0, self._class_name, "PcRemotePowerWatch", WS_OVERLAPPED,
                0, 0, 0, 0, None, None, hinst, None,
            )
            if not hwnd:
                log.warning("power event watcher: CreateWindowExW failed")
                return
            self._hwnd = hwnd

            if hasattr(user32, "RegisterSuspendResumeNotification"):
                suspend_handle = user32.RegisterSuspendResumeNotification(hwnd, DEVICE_NOTIFY_WINDOW_HANDLE)
                if not suspend_handle:
                    log.debug("RegisterSuspendResumeNotification returned null")

            self._ready.set()
            if self._stopped:
                user32.DestroyWindow(hwnd)
                return

            msg = wintypes.MSG()
            while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
                user32.TranslateMessage(ctypes.byref(msg))
                user32.DispatchMessageW(ctypes.byref(msg))
        except Exception as exc:
            log.warning("power event watcher unavailable: %s", exc)
        finally:
            self._hwnd = None
            self._ready.set()
            if suspend_handle and user32 is not None and hasattr(user32, "UnregisterSuspendResumeNotification"):
                try:
                    user32.UnregisterSuspendResumeNotification(suspend_handle)
                except Exception:
                    pass
            if registered and user32 is not None:
                try:
                    user32.UnregisterClassW(self._class_name, hinst)
                except Exception:
                    pass
            self._wndproc_ref = None
