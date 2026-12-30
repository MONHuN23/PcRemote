"""Temporary: where WinRT breaks on Windows, by its native stack. Removed in the next commit."""
from __future__ import annotations

import os
import subprocess
import sys
import time
from pathlib import Path

import pytest

LIVE = "tests/test_win32_media_live.py::test_list_sessions_read_only"
FILES = ["tests/test_desktop.py", "tests/test_gui_window.py", "tests/test_win32_tab_list.py", LIVE]


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_diag(capfd: pytest.CaptureFixture[str]) -> None:
    def say(text: str) -> None:
        with capfd.disabled():
            print("\nDIAG " + text.replace("\n", "\nDIAG "), flush=True)

    def run(what: str, args: list[str], cwd: str = ".", before: tuple[str, ...] = (), show: int = 0, **env: str) -> None:
        begun = time.monotonic()
        done = subprocess.run([*before, sys.executable, "-m", "pytest", "-q", "-s", "-p", "diag_plugin", *args], capture_output=True, timeout=400,
                              cwd=cwd, env={**os.environ, "PYTHONPATH": str(Path("tests").resolve()), **env})
        out = (done.stdout + done.stderr).decode(errors="replace").replace("\r", "")
        lines = [line for line in out.splitlines() if "APARTMENT" in line or " passed" in line or " failed" in line]
        say(f"{what}: {done.returncode & 0xFFFFFFFF:#x} in {time.monotonic() - begun:.0f} s {lines}")
        if show:
            say(out[-show:])

    run("as it is", FILES)
    run("no gc", FILES, DIAG_GC="off")
    run("without gui", [FILES[0], *FILES[2:]])
    base = Path("../../base").resolve()
    subprocess.run(["git", "fetch", "-q", "--depth", "1", "origin", "claude/project-thread-hlxkx2"], check=False)
    subprocess.run(["git", "worktree", "add", "-f", str(base), "FETCH_HEAD"], check=False)
    there = base / "backend"
    path = os.pathsep.join([str(there / "src"), str(Path("tests").resolve())])
    run("base", FILES, cwd=str(there), PYTHONPATH=path)
    run("base, all", ["tests"], cwd=str(there), PYTHONPATH=path)
    cdb = Path(r"C:\Program Files (x86)\Windows Kits\10\Debuggers\x64\cdb.exe")
    say(f"cdb {cdb.exists()}")
    if cdb.exists():
        run("debugger", FILES, before=(str(cdb), "-o", "-G", "-g", "-c", "sxd av;g;.lastevent;r;kc 60;~*kc 25;q"), show=14000,
            _NT_SYMBOL_PATH=r"srv*C:\sym*https://msdl.microsoft.com/download/symbols")
    pytest.exit("diag", 1)
