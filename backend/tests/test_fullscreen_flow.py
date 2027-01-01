"""The steps to fullscreen over a real WebSocket: each step wins once, and every stop rule."""
from __future__ import annotations

import asyncio
import json
import threading
from dataclasses import replace
from typing import Any

import pytest
from test_jump_tabs import BRAVE, LIST, TV, Desk, FakeWindow, jump, start, steps
from test_media import _session_frames
from websockets.asyncio.client import connect

from pcremote import fullscreen_flow as flow
from pcremote.browser_tabs import RawTab
from pcremote.display_backend import display_center
from pcremote.focus_rules import FocusInfo
from pcremote.protocol import MediaSession

AREA = (4000, 200, 4800, 650)
MIDDLE = (4400, 425)
TOGGLE = {"type": "media_session", "action": "toggle_fullscreen", "session": BRAVE.id}
F = ("key", "f", ())


@pytest.fixture(autouse=True)
def short_waits(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in ("PRESS_WAIT_S", "KEY_WAIT_S", "HOVER_WAIT_S"):
        monkeypatch.setattr(flow, name, 0.05)


async def run(desk_setup: Any, *, toggle: bool = False) -> tuple[str, list[Any]]:
    """(result, log from the flow on) of one fullscreen request."""
    srv, desk, log = await start()
    desk.foreground = 20
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
    desk_setup(desk)
    try:
        if toggle:
            (reply,) = await _session_frames(srv, TOGGLE)
            return reply["result"], log
        *_, reply = await _session_frames(srv, LIST, jump("1-2", fullscreen=True), replies=3)
        after = max(i for i, e in enumerate(log) if e == ("activate", 20)) + 2  # and its page focus
        return reply["result"], log[after:]
    finally:
        await srv.stop()


@pytest.mark.parametrize(("setup", "wins", "expected"), [
    ({"buttons": 1}, ("press", 0), [("press", 0)]),
    ({"buttons": 3}, ("press", 1), [("press", 0), ("press", 1)]),
    ({"buttons": 3, "area": AREA}, F, [("press", 0), ("press", 1), ("focus", 20), F]),  # at most two
    ({"frame": True}, F, [("frame", 20), F]),
    ({}, F, [("focus", 20), F]),
    ({"area": AREA}, F, [("warp", *MIDDLE), ("move", 4, 4), ("focus", 20), F]),
])
async def test_each_step_can_win(setup: dict[str, Any], wins: Any, expected: list[Any]) -> None:
    def prepare(desk: Desk) -> None:
        desk.wins = wins
        for name, value in setup.items():
            setattr(desk, name, value)

    result, log = await run(prepare)
    assert result == "fullscreen_ok" and log == expected


async def test_pointer_brings_the_button() -> None:
    def prepare(desk: Desk) -> None:
        desk.area, desk.wins = AREA, ("press", 0)
        desk.before_press = lambda: setattr(desk, "buttons", int(("move", 4, 4) in desk.log))

    result, log = await run(prepare)
    assert result == "fullscreen_ok" and log == [("warp", *MIDDLE), ("move", 4, 4), ("press", 0)]


@pytest.mark.parametrize("moved", [False, True])
async def test_quick_button_puts_the_pointer_back_unless_it_was_moved(moved: bool) -> None:
    srv, desk, log = await start()
    srv.input.cursor = (10, 10)
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
    desk.area = AREA
    if moved:
        desk.focus_page = lambda _h: setattr(srv.input, "cursor", (50, 50)) or True
    try:
        (reply,) = await _session_frames(srv, TOGGLE)
        assert reply["result"] == "fullscreen_ok"
        assert srv.input.cursor == ((50, 50) if moved else (10, 10))
    finally:
        await srv.stop()


async def test_failed_hover_never_nudges_the_old_cursor(monkeypatch: pytest.MonkeyPatch) -> None:
    srv, desk, log = await start()
    srv.input.cursor = (10, 10)
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
    desk.area = AREA
    monkeypatch.setattr(srv.input, "warp_cursor", lambda *_: False)
    try:
        await _session_frames(srv, TOGGLE)
        assert srv.input.cursor == (10, 10) and ("move", 4, 4) not in log
        assert F in log
    finally:
        await srv.stop()


async def test_locked_pointer_and_held_button_do_not_move() -> None:
    srv, desk, log = await start()
    lock: list[Any] = [(0, 0, 100, 100)]

    def find(_session: Any) -> FakeWindow:
        srv.in_control.lock_rect = lock[0]
        return FakeWindow(desk, 20)

    srv.media._find_video_window = find
    desk.area = AREA
    try:
        await _session_frames(srv, TOGGLE)
        assert "warp" not in steps(log) and F in log
        lock[0] = None
        log.clear()
        desk.before_press = lambda: srv.in_control.holding.add("left")
        await _session_frames(srv, TOGGLE)
        assert "warp" not in steps(log) and F in log
    finally:
        await srv.stop()


async def test_already_fullscreen() -> None:
    def full(desk: Desk) -> None:
        desk.full, desk.buttons = [True], 1
        desk.tabs[2] = replace(desk.tabs[2], selected=True)

    result, log = await run(full)
    assert result == "fullscreen_ok" and log == []
    result, log = await run(full, toggle=True)  # the phone may not know the state: leave it
    assert result == "fullscreen_ok" and log == [("key", "escape", ())]


async def test_slow_site_that_switched_late_gets_no_f() -> None:
    def prepare(desk: Desk) -> None:
        desk.frame, desk.wins = True, ("frame", 20)  # by the time the frame has the focus

    result, log = await run(prepare)
    assert result == "fullscreen_ok" and F not in log


async def test_an_ad_window_or_a_new_caption_stops_everything() -> None:
    def prepare(desk: Desk) -> None:
        desk.buttons, desk.area, desk.wins = 2, AREA, None

        def later() -> None:
            desk.foreground = 0 if ("press", 0) in desk.log else 20

        original = desk.press_fullscreen

        def press(*args: Any) -> Any:
            found = original(*args)
            later()
            return found

        desk.press_fullscreen = press  # type: ignore[method-assign]

    result, log = await run(prepare)
    assert result == "fullscreen_failed" and log == [("press", 0)]


async def test_no_f_into_a_text_field_and_failure_when_nothing_works() -> None:
    result, log = await run(lambda desk: setattr(desk, "wins", None))
    assert result == "fullscreen_failed" and log == [("focus", 20), F]

    srv, desk, log = await start()

    class Focus:
        def query_now(self, _timeout: float) -> FocusInfo:
            return FocusInfo(control_type=50004)  # Edit

        def __getattr__(self, _name: str) -> Any:
            return lambda *_a, **_k: None

    srv.focus = Focus()
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
    try:
        (reply,) = await _session_frames(srv, TOGGLE)
        assert reply["result"] == "fullscreen_failed" and F not in log
    finally:
        await srv.stop()


async def test_time_limit_and_a_late_worker_press_nothing(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(flow, "LIMIT_S", 0.1)
    gate = threading.Event()

    def prepare(desk: Desk) -> None:
        desk.buttons = 1
        desk.before_press = lambda: gate.wait(5)

    srv, desk, log = await start()
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
    prepare(desk)
    try:
        (reply,) = await _session_frames(srv, TOGGLE)
        assert reply["result"] == "fullscreen_failed"
        gate.set()
        await asyncio.sleep(0.1)
        assert "press" not in steps(log) and "key" not in steps(log)
    finally:
        gate.set()
        await srv.stop()


async def test_takeover_and_second_request() -> None:
    srv, desk, log = await start()
    entered, go = threading.Event(), threading.Event()
    desk.buttons = 1
    desk.before_press = lambda: (entered.set(), go.wait(5))
    url = f"ws://127.0.0.1:{srv.port}/ws"
    try:
        async with connect(url, proxy=None) as old:
            await old.recv(), await old.recv()
            for message in (LIST, jump("1-2", fullscreen=True)):
                await old.send(json.dumps(message))
            await old.recv(), await old.recv()
            assert await asyncio.to_thread(entered.wait, 5)
            srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)
            assert await srv._enter_fullscreen(srv.active, FakeWindow(desk, 20), check_text=False,
                                               keep_pointer=True) == "busy"
            async with connect(url, proxy=None) as new:
                await new.recv(), await new.recv()
                go.set()
                await asyncio.sleep(0.2)
                assert "press" not in steps(log) and "key" not in steps(log)
    finally:
        go.set()
        await srv.stop()


async def test_quick_button_finds_a_video_with_another_media_title() -> None:
    """Videa tells Windows another title than the page's: the visible tab with sound is it."""
    bulletin = replace(BRAVE, title="Evening bulletin")

    async def result(*tabs: RawTab, status: str = "playing", action: str = "toggle_fullscreen") -> str:
        srv, desk, _ = await start(replace(bulletin, status=status), find_video_window=lambda _s: None)
        desk.tabs, desk.foreground = list(tabs), 20
        try:
            (reply,) = await _session_frames(srv, {**TOGGLE, "action": action})
            return reply["result"]
        finally:
            await srv.stop()

    loud = RawTab(20, 0, "Videa - Audio playing", True, app="Brave")
    assert await result(loud) == "fullscreen_ok"
    assert await result(loud, action="exit_fullscreen") == "fullscreen_ok"
    missing = "fullscreen_window_not_found"
    assert await result(replace(loud, selected=False)) == missing
    assert await result(loud, replace(loud, hwnd=10)) == missing
    assert await result(loud, status="paused") == missing



@pytest.mark.parametrize(("setup", "fullscreen", "expected"), [
    ({}, True, "fullscreen_ok"),
    ({"full": [True]}, True, "fullscreen_ok"),  # already fullscreen: pressing again would end it
    ({"activates": False}, True, "fullscreen_focus_denied"),
    ({}, False, None),
])
async def test_jump_to_a_player_can_make_its_video_fullscreen(
    setup: dict[str, Any], fullscreen: bool, expected: str | None,
) -> None:
    srv, desk, log = await start(replace(BRAVE, monitor_center=display_center(TV)))
    srv.media._find_video_window = lambda _s: FakeWindow(desk, 20)

    async def activate_jump(_session: MediaSession) -> str:
        return "focused" if desk.activate(20) else "focus_denied"

    srv.media.activate_jump = activate_jump
    for name, value in setup.items():
        setattr(desk, name, value)
    request = {"type": "media_session", "action": "jump", "session": BRAVE.id}
    if fullscreen:
        request["fullscreen"] = True
    try:
        moved, *rest = await _session_frames(srv, request, replies=1 + fullscreen)
        assert moved["type"] == "displays" and moved["result"] == "ok"
        assert [r["result"] for r in rest] == ([expected] if fullscreen else [])
        assert (F in log) is (fullscreen and not setup)
    finally:
        await srv.stop()
