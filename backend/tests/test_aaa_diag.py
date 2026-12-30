"""Temporary: the WinRT crash on Windows with and without the fix. Removed in the next commit."""
from __future__ import annotations

import os
import subprocess
import sys
import time
from pathlib import Path

import pytest


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_diag(capfd: pytest.CaptureFixture[str]) -> None:
    sys.path.insert(0, "tests")
    from test_win32_media_live import RESTART

    env = {**os.environ, "PYTHONPATH": str(Path("tests").resolve())}

    def run(what: str, args: list[str]) -> None:
        begun = time.monotonic()
        done = subprocess.run([sys.executable, *args], capture_output=True, timeout=400, env=env)
        out = (done.stdout + done.stderr).decode(errors="replace").replace("\r", "")
        last = [line for line in out.splitlines() if "passed" in line or "FAILED" in line
                or "violation" in line or "survived" in line or "available" in line]
        with capfd.disabled():
            print(f"\nDIAG {what}: {done.returncode & 0xFFFFFFFF:#x} in {time.monotonic() - begun:.0f} s {last}", flush=True)

    for _ in range(3):
        run("restart, old", ["-X", "faulthandler", "-c", "import diag_plugin\n" + RESTART])
        run("restart, new", ["-X", "faulthandler", "-c", RESTART])
    suite = ["-m", "pytest", "-q", "--ignore", "tests/test_aaa_diag.py"]
    for _ in range(3):
        run("suite, old", [*suite, "-p", "diag_plugin"])
        run("suite, new", suite)
    pytest.exit("diag", 1)
