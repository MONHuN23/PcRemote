"""Temporary: finds out which tests together break WinRT on Windows. Removed in the next commit."""
from __future__ import annotations

import subprocess
import sys
import time
from pathlib import Path

import pytest

LIVE = "tests/test_win32_media_live.py::test_list_sessions_read_only"
HALF = "tests/diag_halves.py::"
CRASH = 0xC0000005


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_diag(capfd: pytest.CaptureFixture[str]) -> None:
    end = time.monotonic() + 13 * 60

    def say(text: str) -> None:
        with capfd.disabled():
            print("\nDIAG " + text, flush=True)

    def crashes(what: str, args: list[str]) -> bool:
        begun = time.monotonic()
        done = subprocess.run([sys.executable, "-m", "pytest", "-q", "-x", *args], capture_output=True, timeout=300)
        code = done.returncode & 0xFFFFFFFF
        say(f"{what}: {code:#x} in {time.monotonic() - begun:.0f} s")
        return code == CRASH

    files = [p.as_posix() for p in sorted(Path("tests").glob("test_*.py"))]
    files = [f for f in files if not f.endswith(("test_aaa_diag.py", "test_win32_media_live.py"))]
    place = files.index("tests/test_launcher.py")
    before, after = files[:place], files[place + 1:]
    reading = HALF + "test_app_id"

    def reduce(items: list[str], broken) -> list[str]:  # type: ignore[no-untyped-def]
        size = len(items)
        while size >= 1 and items and time.monotonic() < end:
            size = max(1, size // 2) if size > 1 else 0
            if not size:
                break
            at = 0
            while at < len(items) and time.monotonic() < end:
                fewer = items[:at] + items[at + size:]
                if broken(fewer):
                    items = fewer
                else:
                    at += size
        return items

    if not crashes("after files only", [reading, *after, LIVE]):
        say("needs the files before, too")
        head = before
    else:
        head = []
    if not head:
        after = reduce(after, lambda some: crashes(f"after {len(some)}", [reading, *some, LIVE]))
    else:
        if not crashes("everything", [*head, reading, *after, LIVE]):
            say("not reproduced with the app id half")
            crashes("desk half", [*head, HALF + "test_desk", *after, LIVE])
            pytest.exit("diag", 1)
        head = reduce(head, lambda some: crashes(f"before {len(some)}", [*some, reading, *after, LIVE]))
        after = reduce(after, lambda some: crashes(f"after {len(some)}", [*head, reading, *some, LIVE]))
    say(f"left: {head} + {after}")
    listed = subprocess.run([sys.executable, "-m", "pytest", "-q", "--collect-only", *after], capture_output=True, text=True)
    tests = [line for line in listed.stdout.splitlines() if "::" in line and "[" not in line]
    if after and crashes("as single tests", [*head, reading, *tests, LIVE]):
        tests = reduce(tests, lambda some: crashes(f"tests {len(some)}", [*head, reading, *some, LIVE]))
        say(f"tests: {tests}")
        after = tests
    for half in ("test_app_id_shell_only", "test_app_id_zero_only", "test_init_uninit", "test_app_id_mta_kept", "test_desk"):
        crashes(half, [*head, HALF + half, *after, LIVE])
    crashes("none", [*head, *after, LIVE])
    pytest.exit("diag", 1)
