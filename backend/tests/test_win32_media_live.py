"""Live WinRT media-session tests: Windows only (run by the Windows CI job).

The first test only reads the session list. The browser test (opt-in with
``PCREMOTE_LIVE_BROWSER=1``) starts Edge/Chrome on a local page that plays a
generated tone, then pauses it and seeks it through Windows' media sessions,
exactly as the phone's media card does. The tab test (same opt-in) opens two tabs
and switches to the one in the background. The sound test opens two windows with two
playing tabs each and lists, selects and focuses them. Those never touch mouse or keyboard.
The fullscreen test moves the pointer and sends F, so it only runs on a CI machine.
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
from concurrent.futures import ThreadPoolExecutor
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
    with ThreadPoolExecutor(max_workers=1) as worker:  # a thread of its own, like the app's
        sessions = worker.submit(lambda: _provider().sessions()).result()
    assert isinstance(sessions, list)
    for s in sessions:
        print("session:", s)


# Two server runs in one program: the first one's media thread gives COM back before it ends.
RESTART = """
import ctypes, gc, threading
from pcremote.win32_media import WinRtMediaProvider

def run():
    try:
        WinRtMediaProvider().sessions()
    except OSError as exc:
        print("not available:", exc)
    gc.collect()
    ctypes.WinDLL("ole32").CoUninitialize()

for _ in range(3):
    thread = threading.Thread(target=run)
    thread.start()
    thread.join()
print("survived")
"""


def test_media_works_again_after_a_server_restart() -> None:
    done = subprocess.run([sys.executable, "-X", "faulthandler", "-c", RESTART],
                          capture_output=True, text=True, timeout=60)
    assert done.returncode == 0 and "survived" in done.stdout, done.stdout + done.stderr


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


@pytest.mark.skipif(os.environ.get("PCREMOTE_LIVE_BROWSER") != "1",
                    reason="opt-in: starts a real browser (set PCREMOTE_LIVE_BROWSER=1)")
@pytest.mark.parametrize("exe", _browsers() or ["missing"])
def test_sounding_tabs_are_listed(exe: str, tmp_path: Path) -> None:
    if exe == "missing":
        pytest.skip("no Edge/Chrome installed")
    from pcremote.browser_tabs import RawTab, parse_tab_name
    from pcremote.win32_tab_list import Win32BrowserTabs
    from pcremote.win32_video import _window_api, activate_window

    _write_tone(tmp_path / "tone.wav")
    titles = [f"PcRemote sound {name}" for name in ("one", "two", "three", "four")]
    pages = []
    for i, title in enumerate(titles):
        page = tmp_path / f"{i}.html"
        page.write_text(f'<!doctype html><title>{title}</title><audio src="tone.wav" autoplay loop></audio>'
                        f'<script>navigator.mediaSession.metadata = new MediaMetadata({{title: "{title}"}})</script>',
                        encoding="utf-8")
        pages.append(page.as_uri())
    profile = tmp_path / "profile"
    command = [exe, f"--user-data-dir={profile}", "--no-first-run", "--no-default-browser-check",
               "--autoplay-policy=no-user-gesture-required", "--new-window"]
    browser = subprocess.Popen([*command, *pages[:2]])
    client = Win32BrowserTabs()

    def ours() -> dict[str, RawTab]:
        started = time.monotonic()
        tabs, complete, hidden = client.scan()
        print(f"scan: {len(tabs)} tabs, complete={complete}, hidden={hidden}, {time.monotonic() - started:.3f} s")
        return {title: t for t in tabs for title in titles if title in t.name}

    def wait_for(ready, seconds: float) -> dict[str, RawTab]:  # type: ignore[no-untyped-def]
        deadline = time.monotonic() + seconds
        while not ready(tabs := ours()) and time.monotonic() < deadline:
            time.sleep(1)
        return tabs

    try:
        assert len(wait_for(lambda t: len(t) == 2, 45)) == 2, "the first window's tabs were not found"
        subprocess.Popen([*command, *pages[2:]])
        tabs = wait_for(lambda t: len(t) == 4, 30)
        assert set(tabs) == set(titles)
        for tab in tabs.values():  # a tab that was never shown may not start to play
            assert client.select(tab) is not None
            time.sleep(1)
        tabs = wait_for(lambda t: all(parse_tab_name(x.name)[1] for x in t.values()), 20)
        for tab in tabs.values():
            print("tab:", ascii(tab))
        assert {t: parse_tab_name(tabs[t].name) for t in titles} == {t: (t, "playing") for t in titles}
        assert len({t.hwnd for t in tabs.values()}) == 2
        assert all(t.runtime_id for t in tabs.values())
        assert {t: x.runtime_id for t, x in ours().items()} == {t: x.runtime_id for t, x in tabs.items()}

        api = _window_api()
        for tab in [t for t in tabs.values() if not t.selected]:
            shown = client.select(tab)
            assert shown is not None and not shown.selected
            front = activate_window(tab.hwnd)  # no Alt fallback here: it is a key press
            focused = client.focus_page(tab.hwnd)
            time.sleep(1.5)
            window = client.video_window(tab)
            assert window is not None
            print("jumped to", parse_tab_name(tab.name)[0], "foreground:", front, "page focus:", focused,
                  "caption:", ascii(api.title(tab.hwnd)), "fullscreen:", window.fullscreen_state(),
                  "session:", [(s.title, s.status) for s in _provider().sessions()])
            assert focused
            assert ours()[parse_tab_name(tab.name)[0]].selected
            assert window.fullscreen_state() is False
        # A fullscreen (F11) or minimized window still lists its visible tab.
        title = parse_tab_name(tab.name)[0]
        api.user32.PostMessageW(tab.hwnd, 0x0100, 0x7A, 0x00570001)
        time.sleep(2)
        tabs = ours()
        print("after F11:", window.fullscreen_state(), ascii(list(tabs.values())))
        assert parse_tab_name(tabs[title].name) == (title, "playing")
        assert client.select(tabs[title]) is not None
        other = next(t for t in tabs.values() if t.hwnd != tab.hwnd and t.selected)
        title = parse_tab_name(other.name)[0]
        api.user32.ShowWindow(other.hwnd, 6)  # SW_MINIMIZE
        time.sleep(2)
        tabs = ours()
        print("minimized:", ascii(list(tabs.values())))
        assert parse_tab_name(tabs[title].name) == (title, "playing")
        assert client.select(tabs[title]) is not None
    finally:
        subprocess.run(["taskkill", "/PID", str(browser.pid), "/T", "/F"],
                       capture_output=True, check=False)
        time.sleep(1)
        shutil.rmtree(profile, ignore_errors=True)


PLAYER = """<!doctype html><title>Player</title><style>body{{margin:0}}#p{{width:640px;height:400px;background:#123}}</style>
<div id=p class=player>{0}</div><script>
const go=()=>document.fullscreenElement?document.exitFullscreen():p.requestFullscreen();
{1}</script>"""
PRESS = "document.querySelector('button').onclick=go;"
FULLSCREEN_PAGES = {  # name -> (content of the player, script, in an embedded page, step that wins)
    "unnamed button in a frame": ('<button class="x-toolbar-fullscreen"><svg width=9 height=9></svg></button>',
                                  PRESS, True, "press"),
    "button shown by the pointer": ('<div id=b style="display:none"><button aria-label="Full screen">x</button></div>',
                                    PRESS + "p.onmousemove=()=>{b.style.display='block'}", False, "hover"),
    "F in the frame only": ("", "onkeydown=e=>{if(e.key=='f')go()}", True, "f"),
    "an ad opens first": ('<button class="fullscreen">x</button>',
                          "document.querySelector('button').onclick=()=>window.open('about:blank','_blank');"
                          "onkeydown=go;", False, None),
}


@pytest.mark.skipif(os.environ.get("PCREMOTE_LIVE_BROWSER") != "1" or not os.environ.get("CI"),
                    reason="CI only: starts a real browser, moves the pointer and presses keys")
@pytest.mark.parametrize("page", FULLSCREEN_PAGES)
@pytest.mark.parametrize("exe", _browsers() or ["missing"])
async def test_video_becomes_fullscreen(exe: str, page: str, tmp_path: Path) -> None:
    if exe == "missing":
        pytest.skip("no Edge/Chrome installed")
    from pcremote.fullscreen_button import center
    from pcremote.fullscreen_flow import enter_fullscreen
    from pcremote.win32_input import Win32InputController
    from pcremote.win32_tab_list import Win32BrowserTabs
    from pcremote.win32_video import (
        MatchedVideoWindow,
        _window_api,
        activate_window,
        chromium_windows,
        send_alt_key,
    )

    title = "PcRemote fullscreen page"
    content, script, framed, winner = FULLSCREEN_PAGES[page]
    player = PLAYER.format(content, script)
    (tmp_path / "player.html").write_text(player, encoding="utf-8")
    (tmp_path / "page.html").write_text(
        f"<!doctype html><title>{title}</title><a href='#'>Fullscreen tips</a><br>"
        "<iframe src=player.html allow='fullscreen *' width=700 height=450></iframe>"
        if framed else player.replace("<title>Player", f"<title>{title}"), encoding="utf-8")
    profile = tmp_path / "profile"
    browser = subprocess.Popen([exe, f"--user-data-dir={profile}", "--no-first-run", "--no-default-browser-check",
                                "--new-window", (tmp_path / "page.html").as_uri()])
    api, tabs, inp = _window_api(), Win32BrowserTabs(), Win32InputController()
    used: list[str] = []
    try:
        hwnd = None
        deadline = time.monotonic() + 45
        while hwnd is None and time.monotonic() < deadline:
            time.sleep(0.3)
            hwnd = next((h for h, _ in chromium_windows()[1] if title in api.title(h)), None)
        assert hwnd is not None, "no browser window with the test page"
        window = MatchedVideoWindow(api, hwnd, api.pid(hwnd), title, "Edge" if "msedge" in exe else "Chrome")

        class Steps:
            def alive(self) -> bool:
                return True

            async def on_page(self, step: str, *args):  # type: ignore[no-untyped-def]
                found = getattr(tabs, step)(hwnd, *args)
                if step == "press_fullscreen" and found:
                    used.append("press")
                return found

            def hover(self, area) -> bool:  # type: ignore[no-untyped-def]
                used.append("hover")
                inp.warp_cursor(*center(area))
                inp.move_cursor_pixels(4, 4)
                return True

            async def typing(self) -> bool:
                return False

            def send_f(self) -> None:
                used.append("f")
                inp.send_key("f", [])

        assert activate_window(hwnd, api, alt_key_event=send_alt_key)
        time.sleep(1)
        started = time.monotonic()
        result = await enter_fullscreen(window, Steps())
        print(page, result, used, f"{time.monotonic() - started:.2f} s", ascii(api.title(hwnd)))
        assert result == ("ok" if winner else "failed")
        assert winner in used if winner else used == ["press"]
    finally:
        subprocess.run(["taskkill", "/PID", str(browser.pid), "/T", "/F"], capture_output=True, check=False)
        time.sleep(1)
        shutil.rmtree(profile, ignore_errors=True)
