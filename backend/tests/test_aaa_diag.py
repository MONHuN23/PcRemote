"""Temporary: where WinRT breaks on Windows, by its native stack. Removed in the next commit."""
from __future__ import annotations

import subprocess
import sys
import time
from pathlib import Path

import pytest

OLD = Path("tests/diag_old_live.py")
FILES = ["tests/test_desktop.py", "tests/test_gui_window.py", "tests/test_win32_tab_list.py"]
OLD_TEST = '''
def test_list_sessions_read_only():
    from pcremote.win32_media import WinRtMediaProvider
    assert isinstance(WinRtMediaProvider().sessions(), list)
'''


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_diag(capfd: pytest.CaptureFixture[str]) -> None:
    OLD.write_text(OLD_TEST)
    end = time.monotonic() + 14 * 60

    def say(text: str) -> None:
        with capfd.disabled():
            print("\nDIAG " + text.replace("\n", "\nDIAG "), flush=True)

    def run(what: str, last: str, before: tuple[str, ...] = ()) -> bool:
        if time.monotonic() > end:
            return False
        begun = time.monotonic()
        done = subprocess.run([*before, sys.executable, "-m", "pytest", "-q", "-x", *FILES, last],
                              capture_output=True, timeout=400)
        out = (done.stdout + done.stderr).decode(errors="replace").replace("\r", "")
        crashed = "access violation" in out.lower()
        say(f"{what}: {done.returncode & 0xFFFFFFFF:#x} crashed {crashed} in {time.monotonic() - begun:.0f} s")
        return crashed

    old, new = str(OLD), "tests/test_win32_media_live.py::test_list_sessions_read_only"
    for _ in range(4):
        run("old", old)
        run("new", new)
    log = Path("cdb.log").resolve()
    cdb = r"C:\Program Files (x86)\Windows Kits\10\Debuggers\x64\cdb.exe"
    for _ in range(4):
        run("debugger", old, (cdb, "-o", "-G", "-g", "-logo", str(log), "-y",
                              r"srv*C:\sym*https://msdl.microsoft.com/download/symbols", "-c",
                              "sxd av;.lastevent;r;kc 60;g;.lastevent;r;kc 60;q"))
        text = log.read_text(errors="replace") if log.exists() else ""
        if "c0000005" in text.lower():
            at = text.lower().index("c0000005")
            say(text[max(0, at - 500):at + 9000])
            break
    OLD.unlink()
    pytest.exit("diag", 1)
