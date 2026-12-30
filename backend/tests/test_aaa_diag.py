"""Temporary: finds out which call breaks WinRT on Windows. Removed in the next commit."""
from __future__ import annotations

import subprocess
import sys

import pytest

HEAD = """
import ctypes, faulthandler, sys, threading
faulthandler.enable()
sys.path.insert(0, 'src')
from pcremote import win32_launcher as wl
from pcremote.win32_media import WinRtMediaProvider
shell = ctypes.windll.user32.GetShellWindow()
print('shell', bool(shell))
def on_thread(f):
    t = threading.Thread(target=f); t.start(); t.join()
def init_uninit():
    ole = ctypes.windll.ole32; print(ole.CoInitializeEx(None, 0)); ole.CoUninitialize()
def keep_mta():
    cookie = ctypes.c_void_p(); print('mta', ctypes.windll.ole32.CoIncrementMTAUsage(ctypes.byref(cookie)))
def provider():
    p = WinRtMediaProvider(); print('sessions', len(p.sessions())); return p
def focus():
    from pcremote.win32_focus import Win32FocusProbe
    Win32FocusProbe().close()
def desk():
    from pcremote.win32_power import Win32Power
    d = wl.Win32Desk(Win32Power().is_locked); print(d.usable(), d.elevated(), d.windows(__import__('pcremote.apps').apps.AppEntry('x', 'X', r'C:\\\\x\\\\y.exe')))
def app_id():
    print('app id', repr(wl.window_app_id(shell)), repr(wl.window_app_id(0)))
"""
VARIANTS = {
    "provider alone": "provider()",
    "app id, provider": "app_id(); provider()",
    "app id 0, provider": "wl.window_app_id(0); provider()",
    "init, provider": "init_uninit(); provider()",
    "focus, provider": "focus(); provider()",
    "app id, focus, provider": "app_id(); focus(); provider()",
    "desk, provider": "desk(); provider()",
    "mta kept, app id, provider": "keep_mta(); app_id(); provider()",
    "app id on thread, provider": "on_thread(app_id); provider()",
    "both on threads": "on_thread(app_id); on_thread(provider)",
    "provider, app id on threads, provider": "p = provider(); on_thread(app_id); on_thread(app_id); print(len(p.sessions())); provider()",
    "provider on ended thread, app id, provider": "on_thread(provider); app_id(); provider()",
    "provider on ended thread, init, provider": "on_thread(provider); init_uninit(); provider()",
}
LIVE = "tests/test_win32_media_live.py::test_list_sessions_read_only"
SUITES = {
    "apps + live": ["tests/test_apps.py", LIVE],
    "launcher + live": ["tests/test_launcher.py", LIVE],
    "launcher reading + live": ["tests/test_launcher.py::test_real_windows_only_reading", LIVE],
    "all without reading": ["tests", "--deselect", "tests/test_launcher.py::test_real_windows_only_reading",
                            "--ignore", "tests/test_aaa_diag.py"],
}


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_diag(capfd: pytest.CaptureFixture[str]) -> None:
    lines = []
    running = {name: subprocess.Popen([sys.executable, "-c", HEAD + code], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
               for name, code in VARIANTS.items()}
    for name, process in running.items():
        out = process.communicate(timeout=120)[0].decode(errors="replace")
        lines.append(f"DIAG {name}: exit {process.returncode & 0xFFFFFFFF:#x} | {' / '.join(out.splitlines()[:9])}")
    for name, args in SUITES.items():
        done = subprocess.run([sys.executable, "-m", "pytest", "-q", *args], capture_output=True, timeout=400)
        tail = [line for line in done.stdout.decode(errors="replace").splitlines() if line.startswith(("FAILED", "ERROR", "E  "))
                or " passed" in line or "fatal" in line]
        lines.append(f"DIAG {name}: exit {done.returncode & 0xFFFFFFFF:#x} | {' / '.join(tail[-8:])} | {done.stderr.decode(errors='replace')[:300]!r}")
    with capfd.disabled():
        print("\n" + "\n".join(lines))
