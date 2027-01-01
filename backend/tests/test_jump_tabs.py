"""Jump to a browser tab with sound: wire format, media worker and server order of steps."""
from __future__ import annotations

import asyncio
import json
import threading
from dataclasses import replace
from typing import Any

import pytest
from test_media import FakeProvider, _server, _session_frames
from websockets.asyncio.client import connect

from pcremote import server as server_mod
from pcremote.browser_tabs import DemoBrowserTabs, RawTab, TabJump, TabScan, refind
from pcremote.display_backend import MOCK_DISPLAYS, MockDisplayController, display_center, display_rect
from pcremote.focus_rules import FocusInfo
from pcremote.media import DemoMediaProvider, MediaController
from pcremote.protocol import (
    BrowserTab,
    MediaSession,
    MediaSessionMessage,
    MediaStateMessage,
    MediaTabsMessage,
    ProtocolError,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)

LEFT, MAIN, TV = MOCK_DISPLAYS
BRAVE = MediaSession("Brave", "Brave", title="Mix", status="playing", can_play_pause=True, can_seek=True)


# ---- wire --------------------------------------------------------------------------

@pytest.mark.parametrize("msg", [
    MediaSessionMessage("list_tabs"),
    MediaSessionMessage("jump_tab", tab="3-1"),
    MediaSessionMessage("jump_tab", tab="x" * 64, fullscreen=True),
])
def test_client_round_trip(msg: MediaSessionMessage) -> None:
    raw = serialize_client_message(msg)
    assert parse_client_message(raw) == msg
    assert ("fullscreen" in json.loads(raw)) is msg.fullscreen


@pytest.mark.parametrize("fields", [{}, {"tab": ""}, {"tab": "x" * 65}, {"tab": 3}, {"tab": None},
                                    {"tab": "3-1", "fullscreen": "yes"}])
def test_bad_jump_tab_is_rejected(fields: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as error:
        parse_client_message(json.dumps({"type": "media_session", "action": "jump_tab", **fields}))
    assert error.value.code == "INVALID_PAYLOAD"


def test_media_tabs_round_trip_omits_unknown_and_private_fields() -> None:
    bare = BrowserTab("3-1", "Brave", "Mix", "playing")
    located = replace(bare, id="3-2", state="muted", selected=True, under_cursor=True,
                      display_id="d", display_name="TV")
    raw = serialize_server_message(MediaTabsMessage(
        True, (replace(bare, monitor_center=(1, 2), monitor_rect=(0, 0, 2, 4)), located), False))
    assert set(json.loads(raw)["tabs"][0]) == {"id", "app", "title", "state", "selected"}
    assert parse_server_message(raw) == MediaTabsMessage(True, (bare, located), False)
    state = MediaStateMessage(True, can_list_tabs=True)
    assert parse_server_message(serialize_server_message(state)) == state
    assert "can_list_tabs" not in serialize_server_message(MediaStateMessage(True))


# ---- fakes -------------------------------------------------------------------------

class Desk:
    """Two Brave windows; doubles as ``BrowserTabs`` and as the window of the selected tab."""

    apps = frozenset({"Brave"})

    def __init__(self, log: list[Any]) -> None:
        self.log = log
        self.complete = True
        self.hidden = False
        self.activates = True
        self.foreground = 0
        self.full: list[bool | None] = [False]  # states, the last one stays
        self.places = {10: MAIN, 20: TV}
        self.gate: threading.Event | None = None
        self.scans = 0
        self.wins: tuple[Any, ...] | None = ("key", "f", ())  # the step that makes it fullscreen
        self.buttons = 0  # fullscreen buttons in the page
        self.area: tuple[int, int, int, int] | None = None
        self.frame = False
        self.before_press: Any = None
        self.tabs = [
            RawTab(10, 0, "Mail", True, runtime_id=(1,), app="Brave"),
            RawTab(10, 1, "Rain - Audio muted", False, runtime_id=(2,), app="Brave"),
            RawTab(20, 0, "Mix - YouTube - Audio playing", False, runtime_id=(3,), app="Brave"),
            RawTab(20, 1, "Mix - YouTube", True, runtime_id=(4,), app="Brave"),
        ]

    def scan(self) -> TabScan:
        self.scans += 1
        if self.gate is not None:
            self.gate.wait(5)
        return TabScan(list(self.tabs), self.complete, self.hidden)

    def select(self, tab: RawTab) -> RawTab | None:
        found = refind(tab, [t for t in self.tabs if t.hwnd == tab.hwnd])
        if found is not None:
            self.log.append(("select", found.hwnd, found.index))
        return found

    def monitor(self, hwnd: int) -> Any:
        return display_center(self.places[hwnd]), display_rect(self.places[hwnd])

    def activate(self, hwnd: int) -> bool:
        self.log.append(("activate", hwnd))
        self.foreground = hwnd if self.activates else 0
        return self.activates

    def focus_page(self, hwnd: int) -> bool:
        self.log.append(("focus", hwnd))
        return True

    def press_fullscreen(self, hwnd: int, skip: Any, allowed: Any) -> tuple[int, ...] | None:
        if self.before_press is not None:
            self.before_press()
        for n in range(self.buttons):
            if (n,) not in skip:
                if not allowed():
                    return None
                self.log.append(("press", n))
                return (n,)
        return None

    def player_area(self, hwnd: int) -> tuple[int, int, int, int] | None:
        return self.area

    def focus_player(self, hwnd: int) -> bool:
        if self.frame:
            self.log.append(("frame", hwnd))
        return self.frame

    def video_window(self, tab: RawTab) -> Any:
        return FakeWindow(self, tab.hwnd)


class FakeWindow:
    def __init__(self, desk: Desk, hwnd: int) -> None:
        self.desk, self.hwnd = desk, hwnd
        self.page = hwnd

    def activate(self) -> bool:
        return self.desk.activate(self.hwnd)

    def is_foreground(self) -> bool:
        return self.desk.foreground == self.hwnd

    def fullscreen_state(self) -> bool | None:
        if self.desk.wins in self.desk.log:
            return True
        return self.desk.full.pop(0) if len(self.desk.full) > 1 else self.desk.full[0]


async def start(session: MediaSession = BRAVE, **kwargs: Any) -> tuple[Any, Desk, list[Any]]:
    log: list[Any] = []
    desk = Desk(log)
    controller = MediaController(lambda: FakeProvider([session]), tabs=desk, **kwargs)
    srv = await _server(controller, displays=MockDisplayController())
    srv.input.events = log  # one time line: window calls and injected input
    return srv, desk, log


LIST = {"type": "media_session", "action": "list_tabs"}


def jump(tab: str, **fields: Any) -> dict[str, Any]:
    return {"type": "media_session", "action": "jump_tab", "tab": tab, **fields}


def steps(log: list[Any]) -> list[str]:
    return [e[0] for e in log if e[0] in ("select", "warp", "activate", "focus", "press", "frame", "key")]


# ---- list --------------------------------------------------------------------------

async def test_list_has_only_sounding_tabs_with_display_names() -> None:
    srv, desk, _ = await start()
    srv.input.cursor = display_center(TV)
    try:
        state, tabs = await _session_frames(srv, {"type": "media_session", "action": "query"}, LIST)
        assert state["can_list_tabs"] is True
        assert desk.scans == 1  # not for the query
        assert tabs == {"type": "media_tabs", "available": True, "complete": True, "tabs": [
            {"id": "1-1", "app": "Brave", "title": "Rain", "state": "muted", "selected": False,
             "display_id": MAIN.id, "display_name": MAIN.name},
            {"id": "1-2", "app": "Brave", "title": "Mix - YouTube", "state": "playing", "selected": False,
             "under_cursor": True, "display_id": TV.id, "display_name": TV.name},
        ]}
    finally:
        await srv.stop()


async def test_list_is_offered_only_with_a_browser_session_and_tab_support() -> None:
    query = {"type": "media_session", "action": "query"}
    for controller in (MediaController(lambda: FakeProvider([BRAVE])),
                       MediaController(lambda: FakeProvider([replace(BRAVE, app="Spotify")]), tabs=Desk([]))):
        srv = await _server(controller)
        try:
            (state,) = await _session_frames(srv, query)
            assert "can_list_tabs" not in state
        finally:
            await srv.stop()


async def test_list_without_support_failure_and_second_request() -> None:
    assert await MediaController(None).list_tabs() == MediaTabsMessage(False)
    desk = Desk([])
    desk.gate = threading.Event()
    controller = MediaController(lambda: FakeProvider([BRAVE]), tabs=desk)
    first = asyncio.create_task(controller.list_tabs())
    await asyncio.sleep(0.05)
    assert await controller.list_tabs() is None  # dropped, the first one answers
    desk.gate.set()
    listed = await first
    assert listed is not None and len(listed.tabs) == 2
    desk.places = {}  # any error: an incomplete list, not an exception
    assert await controller.list_tabs() == MediaTabsMessage(True, complete=False)
    controller.close()


async def test_list_timeout_is_an_incomplete_list() -> None:
    desk = Desk([])
    desk.gate = threading.Event()
    controller = MediaController(lambda: FakeProvider([BRAVE]), tabs=desk, timeout=0.05)
    assert await controller.list_tabs() == MediaTabsMessage(True, complete=False)
    desk.gate.set()
    controller.close()


# ---- jump --------------------------------------------------------------------------

async def test_jump_tab_order_and_replies() -> None:
    srv, _, log = await start()
    try:
        _, moved, full = await _session_frames(srv, LIST, jump("1-2", fullscreen=True), replies=3)
        assert steps(log) == ["select", "warp", "activate", "focus", "focus", "key"]
        assert ("select", 20, 0) in log and ("warp", *display_center(TV)) in log
        assert log[-1][:2] == ("key", "f")
        assert moved["type"] == "displays" and moved["result"] == "ok"
        assert moved["jump_detail"] == "tab_activated"
        assert full["type"] == "media_state" and full["result"] == "fullscreen_ok"
    finally:
        await srv.stop()


async def test_jump_without_fullscreen_sends_no_key_and_reports_a_visible_tab() -> None:
    srv, desk, log = await start()
    desk.tabs[2], desk.tabs[3] = replace(desk.tabs[2], selected=True), replace(desk.tabs[3], selected=False)
    try:
        _, moved = await _session_frames(srv, LIST, jump("1-2"))
        assert moved["jump_detail"] == "focused"
        assert steps(log) == ["select", "warp", "activate", "focus"]
    finally:
        await srv.stop()


async def test_unknown_old_and_closed_tabs_move_nothing() -> None:
    srv, desk, log = await start()
    try:
        frames = await _session_frames(srv, jump("1-1"), LIST, LIST, jump("1-2"))
        assert frames[0]["result"] == frames[3]["result"] == "jump_failed"
        del desk.tabs[2:]
        (gone,) = await _session_frames(srv, jump("2-2"))
        assert gone == {"type": "media_state", "available": True, "sessions": [], "target": None,
                        "result": "jump_failed"}
        assert steps(log) == []
    finally:
        await srv.stop()


async def test_denied_focus_sends_no_key() -> None:
    srv, desk, log = await start()
    desk.activates = False
    try:
        _, moved, full = await _session_frames(srv, LIST, jump("1-2", fullscreen=True), replies=3)
        assert moved["jump_detail"] == "focus_denied" and full["result"] == "fullscreen_focus_denied"
        assert steps(log) == ["select", "warp", "activate"]
    finally:
        await srv.stop()


@pytest.mark.parametrize(("states", "selected", "result", "key"), [
    ([True], True, "fullscreen_ok", False),  # already fullscreen: F would end it
    ([None, True, True, False], False, "fullscreen_ok", True),  # the old tab's fullscreen is ending
    ([None], False, "fullscreen_window_not_found", False),  # the caption never showed the tab
])
async def test_fullscreen_waits_for_the_new_tab(
    states: list[bool | None], selected: bool, result: str, key: bool, monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(server_mod, "TAB_SHOWN_TIMEOUT_S", 0.2)
    srv, desk, log = await start()
    desk.full = states
    desk.tabs[2] = replace(desk.tabs[2], selected=selected)
    try:
        *_, full = await _session_frames(srv, LIST, jump("1-2", fullscreen=True), replies=3)
        assert full["result"] == result
        assert ("key" in steps(log)) is key
    finally:
        await srv.stop()


async def test_no_key_into_a_text_field_even_with_auto_keyboard_off() -> None:
    srv, _, log = await start()

    class Focus:
        def query_now(self, _timeout: float) -> FocusInfo:
            return FocusInfo(control_type=50004)  # Edit

        def __getattr__(self, _name: str) -> Any:
            return lambda *_a, **_k: None

    srv.focus = Focus()
    srv.config = replace(srv.config, keyboard_popup_mode="disabled")
    try:
        *_, full = await _session_frames(srv, LIST, jump("1-2", fullscreen=True), replies=3)
        assert full["result"] == "fullscreen_failed" and "key" not in steps(log)
    finally:
        await srv.stop()


async def test_cursor_lock_stays_only_on_the_destination() -> None:
    srv, _, _ = await start()
    lock = {"type": "focus_display", "lock": True, "jump": False}
    try:
        *_, moved = await _session_frames(srv, LIST, {**lock, "id": TV.id}, jump("1-2"))
        assert moved["locked"] == TV.id
        *_, moved = await _session_frames(srv, LIST, {**lock, "id": MAIN.id}, jump("2-2"))
        assert moved["locked"] is None
    finally:
        await srv.stop()


@pytest.mark.parametrize("step", ["select", "activate"])
async def test_takeover_stops_the_jump(step: str) -> None:
    srv, desk, log = await start()
    entered, go = threading.Event(), threading.Event()
    original = getattr(desk, step)

    def slow(arg: Any) -> Any:
        result = original(arg)
        entered.set()
        go.wait(5)
        return result

    setattr(desk, step, slow)
    url = f"ws://127.0.0.1:{srv.port}/ws"
    try:
        async with connect(url, proxy=None) as old:
            await old.recv(), await old.recv()
            await old.send(json.dumps(LIST))
            await old.recv()
            await old.send(json.dumps(jump("1-2", fullscreen=True)))
            assert await asyncio.to_thread(entered.wait, 5)
            async with connect(url, proxy=None) as new:
                await new.recv(), await new.recv()  # hello, auth_ok: the old session is over
                go.set()
                await asyncio.sleep(0.2)
                assert "key" not in steps(log)
                assert "focus" not in steps(log)
                if step == "select":
                    assert "warp" not in steps(log) and "activate" not in steps(log)
                with pytest.raises(TimeoutError):  # nothing of the old jump reaches the new phone
                    await asyncio.wait_for(new.recv(), 0.1)
    finally:
        go.set()
        await srv.stop()


# ---- the main Jump button ----------------------------------------------------------

@pytest.mark.parametrize("interruption", ["timeout", "takeover"])
async def test_expired_player_lookup_cannot_activate_a_window(interruption: str) -> None:
    entered, release = threading.Event(), threading.Event()
    desk = Desk([])

    def find(_: MediaSession) -> list[int]:
        entered.set()
        release.wait(5)
        return [20]

    controller = MediaController(lambda: FakeProvider([BRAVE]), timeout=0.2,
                                 find_browser_windows=find, window_activator=desk.activate)
    try:
        task = asyncio.create_task(controller.activate_jump(BRAVE))
        assert await asyncio.to_thread(entered.wait, 2)
        if interruption == "takeover":
            controller.change_owner()
            release.set()
        await task
        release.set()
        await controller.handle(MediaSessionMessage("query"))  # drain the single worker
        assert desk.log == []
    finally:
        release.set()
        controller.close()


async def _main_jump(desk: Desk, session: MediaSession) -> tuple[MediaStateMessage | None, str | None]:
    controller = MediaController(lambda: FakeProvider([session]), tabs=desk,
                                 window_activator=desk.activate)
    try:
        state = await controller.handle(MediaSessionMessage("jump", session.id))
        detail = await controller.activate_jump(state.sessions[0]) if state and state.sessions else None
        return state, detail
    finally:
        controller.close()


async def test_hidden_tabs_are_reported_only_when_a_playing_one_is_missing() -> None:
    for title, complete in (("Mix", True), ("Elsewhere", True), ("Paused", True)):
        desk = Desk([])
        desk.hidden = True
        controller = MediaController(lambda t=title: FakeProvider([replace(
            BRAVE, title=t, status="paused" if t == "Paused" else "playing")]), tabs=desk)
        listed = await controller.list_tabs()
        # "Elsewhere": the only tab with sound must be it, whatever the site calls itself
        assert listed is not None and listed.complete is complete
        desk.tabs = desk.tabs[:1]
        listed = await controller.list_tabs()
        assert listed is not None and listed.complete is (title == "Paused")
        controller.close()


async def test_main_jump_shows_the_playing_one_of_two_equal_tabs() -> None:
    located = replace(BRAVE, monitor_center=display_center(MAIN), can_jump=True)
    log: list[Any] = []
    state, detail = await _main_jump(Desk(log), located)
    assert state is not None and state.sessions[0].monitor_center == display_center(TV)
    assert detail == "tab_activated"
    assert log == [("select", 20, 0), ("activate", 20)]


async def test_overlapping_jumps_keep_their_own_browser_windows() -> None:
    desk = Desk([])
    provider = FakeProvider([replace(BRAVE, can_jump=True)])
    controller = MediaController(lambda: provider, tabs=desk, window_activator=desk.activate)
    try:
        jump = MediaSessionMessage("jump", BRAVE.id)
        first = await controller.handle(jump)
        # Another video in the same browser takes over while the server lists displays.
        provider.items = [replace(BRAVE, can_jump=True, title="Rain")]
        second = await controller.handle(jump)
        assert first and first.sessions[0].monitor_center == display_center(TV)
        assert second and second.sessions[0].monitor_center == display_center(MAIN)
        for state in (first, second):
            assert "jump_window" not in json.loads(serialize_server_message(state))["sessions"][0]
            await controller.activate_jump(state.sessions[0])
        assert [e for e in desk.log if e[0] == "activate"] == [("activate", 20), ("activate", 10)]
    finally:
        controller.close()


async def test_main_jump_keeps_the_older_look_up_when_unsure_or_paused() -> None:
    located = replace(BRAVE, monitor_center=display_center(MAIN), can_jump=True)
    for session, scans in ((replace(located, title="Other title"), 1), (replace(located, status="paused"), 0)):
        log: list[Any] = []
        desk = Desk(log)
        desk.hidden = True
        state, _ = await _main_jump(desk, session)
        assert state is not None and state.sessions[0].monitor_center == display_center(MAIN)
        assert log == [] and desk.scans == scans
    desk = Desk([])
    desk.complete = False
    state, _ = await _main_jump(desk, located)  # title and sound agree: sure enough
    assert state is not None and state.sessions[0].monitor_center == display_center(TV)


async def test_a_seek_after_a_tab_jump_is_not_added_to_an_earlier_one() -> None:
    desk = Desk([])
    controller = MediaController(lambda: FakeProvider([BRAVE]), tabs=desk)
    controller._open_seek(MediaSessionMessage("seek", "Brave", 15.0))
    await controller.select_tab("nope")
    assert not controller._join_waiting_seek(MediaSessionMessage("seek", "Brave", 15.0))
    controller.close()


async def test_dry_run_tabs_can_be_listed_and_jumped_to() -> None:
    controller = MediaController(DemoMediaProvider, tabs=DemoBrowserTabs())
    try:
        state = await controller.handle(MediaSessionMessage("query"))
        assert state is not None and state.can_list_tabs
        tabs = await controller.list_tabs()
        assert tabs is not None and [(t.state, t.selected) for t in tabs.tabs] == [
            ("muted", True), ("playing", True), ("playing", False)]
        shown = await controller.select_tab(tabs.tabs[2].id)
        assert isinstance(shown, TabJump) and shown.center == display_center(TV) and not shown.was_selected
        again = await controller.list_tabs()
        assert again is not None and [t.selected for t in again.tabs] == [True, False, True]
        assert shown.window is not None and shown.window.fullscreen_state() is False
        assert await controller.on_page("press_fullscreen", shown.hwnd, (), lambda: True)
        assert shown.window.fullscreen_state() is True
        assert await controller.select_tab(again.tabs[1].id) is not None  # another tab ends it
        assert shown.window.fullscreen_state() is False
    finally:
        controller.close()
