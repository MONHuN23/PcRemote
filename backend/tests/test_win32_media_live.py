"""Live WinRT media-session tests: Windows only (run by the Windows CI job).

The first test only reads the session list. The browser test (opt-in with
``PCREMOTE_LIVE_BROWSER=1``) starts Edge/Chrome on a local page that plays a
generated tone, then pauses it and seeks it through Windows' media sessions,
exactly as the phone's media card does. The tab test (same opt-in) opens two tabs
and switches to the one in the background. They never touch mouse or keyboard.
"""
from __future__ import annotations

import math
import os
import shutil
import struct
import subprocess
import sys
import time
import wave
from pathlib import Path

import pytest

pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="Windows media sessions only")

TITLE = "PcRemote CI tone"


def _provider():  # type: ignore[no-untyped-def]
    try:
        from pcremote.win32_media import WinRtMediaProvider

        return WinRtMediaProvider()
    except OSError as exc:
        pytest.skip(f"WinRT media sessions not available: {exc}")


def test_list_sessions_read_only() -> None:
    sessions = _provider().sessions()
    assert isinstance(sessions, list)
    for s in sessions:
        print("session:", s)


def _write_tone(path: Path, seconds: int = 120, rate: int = 8000) -> None:
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        frame = b"".join(struct.pack("<h", int(800 * math.sin(2 * math.pi * 440 * i / rate)))
                         for i in range(rate))
        w.writeframes(frame * seconds)


def _browsers() -> list[str]:
    candidates = [
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    ]
    return [c for c in candidates if Path(c).is_file()]


@pytest.mark.skipif(os.environ.get("PCREMOTE_LIVE_BROWSER") != "1",
                    reason="opt-in: starts a real browser (set PCREMOTE_LIVE_BROWSER=1)")
@pytest.mark.parametrize("exe", _browsers() or ["missing"])
def test_browser_tab_play_pause_and_seek(exe: str, tmp_path: Path) -> None:
    if exe == "missing":
        pytest.skip("no Edge/Chrome installed")
    _write_tone(tmp_path / "tone.wav")
    (tmp_path / "page.html").write_text(f"""<!doctype html><title>{TITLE}</title>
<audio id="a" src="tone.wav" autoplay loop></audio>
<script>
navigator.mediaSession.metadata = new MediaMetadata({{title: "{TITLE}", artist: "PcRemote"}});
</script>""", encoding="utf-8")
    profile = tmp_path / "profile"
    browser = subprocess.Popen([
        exe, f"--user-data-dir={profile}", "--no-first-run", "--no-default-browser-check",
        "--autoplay-policy=no-user-gesture-required", "--new-window",
        (tmp_path / "page.html").as_uri(),
    ])
    try:
        provider = _provider()

        def find():  # type: ignore[no-untyped-def]
            return next((s for s in provider.sessions() if s.title == TITLE), None)

        session = None
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            session = find()
            if session is not None and session.status == "playing":
                break
            time.sleep(1)
        print("browser session:", session)
        assert session is not None, f"{Path(exe).name} registered no media session for the tab"
        assert session.status == "playing"

        assert provider.control(session.id, "play_pause")
        time.sleep(1.5)
        paused = find()
        print("after play_pause:", paused)
        assert paused is not None and paused.status == "paused"

        if paused.can_seek and paused.position is not None:
            before = paused.position
            assert provider.control(session.id, "seek", 15.0)
            time.sleep(1.5)
            moved = find()
            print("after seek +15:", moved)
            assert moved is not None and moved.position is not None
            assert abs(moved.position - (before + 15.0)) < 3.0
        else:
            print("this browser does not offer seeking for the tab:", paused)

        assert provider.control(session.id, "play_pause")
        time.sleep(1.5)
        resumed = find()
        print("after second play_pause:", resumed)
        assert resumed is not None and resumed.status == "playing"
    finally:  # the browser spawns child processes: end the whole tree
        subprocess.run(["taskkill", "/PID", str(browser.pid), "/T", "/F"],
                       capture_output=True, check=False)
        try:
            browser.wait(10)
        except subprocess.TimeoutExpired:
            browser.kill()
        time.sleep(1)
        shutil.rmtree(profile, ignore_errors=True)


@pytest.mark.skipif(os.environ.get("PCREMOTE_LIVE_BROWSER") != "1",
                    reason="opt-in: starts a real browser (set PCREMOTE_LIVE_BROWSER=1)")
@pytest.mark.parametrize("exe", _browsers() or ["missing"])
def test_background_tab_is_selected(exe: str, tmp_path: Path) -> None:
    if exe == "missing":
        pytest.skip("no Edge/Chrome installed")
    from pcremote.protocol import MediaSession
    from pcremote.win32_tabs import find_and_activate_tab
    from pcremote.win32_video import find_browser_windows, find_jump_target

    first, second = "PcRemote first tab", "PcRemote second tab"
    pages = []
    for name, title in (("one", first), ("two", second)):
        page = tmp_path / f"{name}.html"
        page.write_text(f"<!doctype html><title>{title}</title>", encoding="utf-8")
        pages.append(page.as_uri())
    profile = tmp_path / "profile"
    browser = subprocess.Popen([exe, f"--user-data-dir={profile}", "--no-first-run",
                                "--no-default-browser-check", "--new-window", *pages])
    app = "Edge" if "msedge" in exe else "Chrome"

    def showing(title: str) -> bool:
        return find_jump_target(MediaSession(app, app, title=title)) is not None

    try:
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline and not (showing(first) or showing(second)):
            time.sleep(1)
        assert showing(first) or showing(second), "no browser window with a test page"
        hidden = second if showing(first) else first
        windows = find_browser_windows(MediaSession(app, app, title=hidden))
        activated = None
        while time.monotonic() < deadline and activated is None:  # the tab strip can appear late
            activated = find_and_activate_tab(windows, hidden)
            time.sleep(1)
        print("windows:", windows, "activated:", activated)
        assert activated in windows
        assert showing(hidden)
    finally:
        subprocess.run(["taskkill", "/PID", str(browser.pid), "/T", "/F"],
                       capture_output=True, check=False)
        time.sleep(1)
        shutil.rmtree(profile, ignore_errors=True)
