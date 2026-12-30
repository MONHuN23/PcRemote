"""Temporary, see test_aaa_diag.py. Not collected by itself."""
import ctypes

from pcremote import win32_launcher as wl
from pcremote.apps import AppEntry


def test_app_id() -> None:
    shell = ctypes.windll.user32.GetShellWindow()
    wl.window_app_id(shell)
    wl.window_app_id(0)


def test_app_id_shell_only() -> None:
    wl.window_app_id(ctypes.windll.user32.GetShellWindow())


def test_app_id_zero_only() -> None:
    wl.window_app_id(0)


def test_init_uninit() -> None:
    ole = ctypes.windll.ole32
    if ole.CoInitializeEx(None, 0) >= 0:
        ole.CoUninitialize()


def test_app_id_mta_kept() -> None:
    cookie = ctypes.c_void_p()
    assert ctypes.windll.ole32.CoIncrementMTAUsage(ctypes.byref(cookie)) == 0
    test_app_id()


def test_desk() -> None:
    from pcremote.win32_power import Win32Power

    desk = wl.Win32Desk(Win32Power().is_locked)
    desk.usable(), desk.elevated(), desk.windows(AppEntry("x", "X", r"C:\x\y.exe"))
