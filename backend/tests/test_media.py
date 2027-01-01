"""Media-session control: protocol, pure helpers, controller, server wiring, WinRT provider (faked)."""
from __future__ import annotations

import asyncio
import json
import sys
import threading
import types
from collections.abc import Iterator
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from typing import Any, ClassVar

import pytest
from websockets.asyncio.client import connect

from pcremote.config import ServerConfig, config_from_dict
from pcremote.input_backend import LoggingMockInputController
from pcremote.media import (
    DemoMediaProvider,
    MediaController,
    extrapolate_position,
    friendly_app_name,
    order_sessions,
    pick_target,
    seek_target,
)
from pcremote.protocol import (
    MediaSession,
    MediaSessionMessage,
    MediaStateMessage,
    ProtocolError,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer
from pcremote.win32_video import MatchedVideoWindow, WS_CAPTION, WS_THICKFRAME, find_video_window
from pcremote.win32_display import RECT

CHROME = MediaSession(id="chrome.exe", app="Chrome", title="Cat video", status="playing",
                      position=10.0, duration=100.0, can_play_pause=True, can_seek=True)
SPOTIFY = MediaSession(id="Spotify.exe", app="Spotify", title="Song", status="paused",
                       can_play_pause=True, can_next=True, can_previous=True, current=True)


# ---- protocol --------------------------------------------------------------------

def test_parse_media_session_messages() -> None:
    assert parse_client_message('{"type":"media_session","action":"query"}') == \
        MediaSessionMessage("query")
    assert parse_client_message(
        '{"type":"media_session","action":"seek","offset":-15,"session":"chrome.exe"}'
    ) == MediaSessionMessage("seek", "chrome.exe", -15.0)
    # offset is ignored for non-seek actions, a null session means "server picks"
    assert parse_client_message(
        '{"type":"media_session","action":"play_pause","offset":3,"session":null}'
    ) == MediaSessionMessage("play_pause")


@pytest.mark.parametrize("raw", [
    '{"type":"media_session"}',
    '{"type":"media_session","action":"volume_up"}',
    '{"type":"media_session","action":"seek"}',
    '{"type":"media_session","action":"seek","offset":0}',
    '{"type":"media_session","action":"seek","offset":86401}',
    '{"type":"media_session","action":"seek","offset":"15"}',
    '{"type":"media_session","action":"query","session":5}',
    '{"type":"media_session","action":"query","session":""}',
    '{"type":"media_session","action":"toggle_fullscreen"}',
    '{"type":"media_session","action":"exit_fullscreen","session":null}',
])
def test_parse_media_session_rejects(raw: str) -> None:
    with pytest.raises(ProtocolError) as exc:
        parse_client_message(raw)
    assert exc.value.code == "INVALID_PAYLOAD"


@pytest.mark.parametrize("msg", [
    MediaSessionMessage("query"),
    MediaSessionMessage("next", "Spotify.exe"),
    MediaSessionMessage("seek", None, 15.0),
    MediaSessionMessage("toggle_fullscreen", "chrome.exe"),
    MediaSessionMessage("exit_fullscreen", "chrome.exe"),
])
def test_media_session_round_trip(msg: MediaSessionMessage) -> None:
    assert parse_client_message(serialize_client_message(msg)) == msg


def test_media_state_serialization() -> None:
    state = MediaStateMessage(available=True, sessions=(replace(CHROME, position=12.345),),
                              target="chrome.exe", result="ok")
    d = json.loads(serialize_server_message(state))
    assert d == {
        "type": "media_state", "available": True, "target": "chrome.exe", "result": "ok",
        "sessions": [{
            "id": "chrome.exe", "app": "Chrome", "title": "Cat video", "artist": "",
            "status": "playing", "position": 12.3, "duration": 100.0,
            "can_play_pause": True, "can_seek": True, "can_next": False,
            "can_previous": False, "current": False,
        }],
    }
    assert parse_server_message(serialize_server_message(state)) == replace(
        state, sessions=(replace(CHROME, position=12.3),))
    empty = json.loads(serialize_server_message(MediaStateMessage(available=False)))
    assert empty == {"type": "media_state", "available": False, "sessions": [],
                     "target": None, "result": None}
    for fullscreen in (True, False):
        observed = replace(state, sessions=(CHROME,), video_fullscreen=fullscreen)
        assert parse_server_message(serialize_server_message(observed)) == observed


def test_media_control_config_key() -> None:
    assert ServerConfig().media_control_enabled is True
    assert config_from_dict({"media_control_enabled": False}).media_control_enabled is False
    with pytest.raises(ValueError):
        config_from_dict({"media_control_enabled": "no"})


# ---- pure helpers ------------------------------------------------------------------

@pytest.mark.parametrize("app_id, name", [
    ("chrome.exe", "Chrome"),
    ("Chrome", "Chrome"),
    ("MSEdge", "Edge"),
    ("msedge.exe", "Edge"),
    ("308046B0AF4A39CB", "Firefox"),
    ("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify", "Spotify"),
    ("C:\\Tools\\mpv.exe", "mpv"),
    ("Microsoft.ZuneVideo_8wekyb3d8bbwe!Microsoft.ZuneVideo", "Movies & TV"),
    ("", "Unknown app"),
])
def test_friendly_app_name(app_id: str, name: str) -> None:
    assert friendly_app_name(app_id) == name


def test_pick_target_prefers_the_only_playing_session() -> None:
    assert pick_target([SPOTIFY, CHROME], None) is CHROME


def test_pick_target_explicit_choice_wins_while_it_exists() -> None:
    assert pick_target([SPOTIFY, CHROME], "Spotify.exe") is SPOTIFY
    assert pick_target([SPOTIFY, CHROME], "gone.exe") is CHROME  # falls back to auto


def test_pick_target_several_playing_uses_windows_current() -> None:
    firefox = MediaSession(id="firefox", app="Firefox", status="playing", current=True)
    assert pick_target([CHROME, firefox], None) is firefox
    firefox_paused = replace(firefox, status="paused")
    other = replace(CHROME, id="msedge.exe")
    assert pick_target([CHROME, other, firefox_paused], None) is CHROME  # current not playing


def test_pick_target_nothing_playing() -> None:
    assert pick_target([replace(CHROME, status="paused"), SPOTIFY], None) is SPOTIFY  # current
    paused = replace(CHROME, status="paused")
    assert pick_target([paused], None) is paused
    assert pick_target([], None) is None
    assert pick_target([], "chrome.exe") is None


def test_order_sessions_playing_then_current() -> None:
    idle = MediaSession(id="vlc", app="VLC", status="stopped")
    assert order_sessions([idle, SPOTIFY, CHROME]) == [CHROME, SPOTIFY, idle]


def test_extrapolate_position() -> None:
    now = datetime(2026, 12, 19, 12, 0, 10, tzinfo=UTC)
    then = now - timedelta(seconds=10)
    assert extrapolate_position(5.0, then, now, playing=True) == 15.0
    assert extrapolate_position(5.0, then, now, playing=True, rate=2.0) == 25.0
    assert extrapolate_position(5.0, then, now, playing=False) == 5.0
    assert extrapolate_position(5.0, then, now, playing=True, duration=12.0) == 12.0
    assert extrapolate_position(5.0, then.replace(tzinfo=None), now, playing=True) == 15.0
    # never-set timestamp (WinRT default is year 1601) or clock skew: no guessing
    assert extrapolate_position(5.0, datetime(1601, 1, 1, tzinfo=UTC), now,
                                playing=True) == 5.0
    assert extrapolate_position(5.0, now + timedelta(seconds=5), now, playing=True) == 5.0
    assert extrapolate_position(5.0, None, now, playing=True) == 5.0


def test_seek_target_clamps() -> None:
    assert seek_target(30.0, -15.0, 0.0, 100.0) == 15.0
    assert seek_target(10.0, -15.0, 0.0, 100.0) == 0.0
    assert seek_target(95.0, 15.0, 0.0, 100.0) == 100.0
    assert seek_target(95.0, 15.0, 0.0, 0.0) == 110.0  # no known upper bound


def test_demo_provider() -> None:
    t = [100.0]
    demo = DemoMediaProvider(clock=lambda: t[0])
    s = demo.sessions()[0]
    assert (s.status, s.position, s.can_previous) == ("playing", 42.0, False)
    t[0] += 3
    assert demo.sessions()[0].position == 45.0
    assert demo.control(s.id, "seek", -15.0)
    assert demo.sessions()[0].position == 30.0
    assert demo.control(s.id, "play_pause")
    t[0] += 50
    assert demo.sessions()[0].status == "paused" and demo.sessions()[0].position == 30.0
    assert demo.control(s.id, "next")
    s2 = demo.sessions()[0]
    assert (s2.title, s2.position, s2.status, s2.can_previous) == ("Demo video 2", 0.0, "playing", True)
    assert not demo.control("other", "next")
    assert not demo.control(s.id, "record")


# ---- controller --------------------------------------------------------------------

class FakeProvider:
    def __init__(self, sessions: list[MediaSession], ok: bool = True) -> None:
        self.items = sessions
        self.ok = ok
        self.calls: list[tuple[str, str, float]] = []
        self.closed = False
        self.block: threading.Event | None = None
        self.raise_on_list = False

    def sessions(self) -> list[MediaSession]:
        if self.block is not None:
            self.block.wait(5)
        if self.raise_on_list:
            raise OSError("RPC server unavailable")
        return list(self.items)

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        self.calls.append((session_id, action, offset))
        if action == "play_pause" and self.ok:
            self.items = [replace(s, status="paused") if s.id == session_id else s
                          for s in self.items]
        return self.ok

    def close(self) -> None:
        self.closed = True


@pytest.fixture
def controllers() -> Iterator[list[MediaController]]:
    made: list[MediaController] = []
    yield made
    for c in made:
        c.close()


def make_controller(made: list[MediaController], provider: Any, **kw: Any) -> MediaController:
    kw.setdefault("settle_delay", 0)
    c = MediaController(provider if callable(provider) else (lambda: provider), **kw)
    made.append(c)
    return c


async def test_controller_query(controllers: list[MediaController]) -> None:
    c = make_controller(controllers, FakeProvider([SPOTIFY, CHROME]))
    state = await c.handle(MediaSessionMessage("query"))
    assert state == MediaStateMessage(available=True, sessions=(CHROME, SPOTIFY),
                                      target="chrome.exe", result=None)


async def test_controller_command_goes_to_target(controllers: list[MediaController]) -> None:
    p = FakeProvider([SPOTIFY, CHROME])
    c = make_controller(controllers, p)
    state = await c.handle(MediaSessionMessage("play_pause"))
    assert p.calls == [("chrome.exe", "play_pause", 0.0)]
    assert state is not None and state.result == "ok" and state.target == "chrome.exe"
    # the target sticks to the session just commanded although nothing plays now
    assert {s.id: s.status for s in state.sessions}["chrome.exe"] == "paused"
    state = await c.handle(MediaSessionMessage("seek", "chrome.exe", 15.0))
    assert p.calls[-1] == ("chrome.exe", "seek", 15.0)


async def test_controller_unsupported_and_no_session(controllers: list[MediaController]) -> None:
    p = FakeProvider([CHROME])
    c = make_controller(controllers, p)
    state = await c.handle(MediaSessionMessage("next"))
    assert state is not None and state.result == "unsupported" and p.calls == []
    p.items = []
    state = await c.handle(MediaSessionMessage("play_pause"))
    assert state == MediaStateMessage(available=True, result="no_session")


@pytest.mark.parametrize("action", ["pause", "play_pause", "seek", "next"])
async def test_missing_explicit_player_never_controls_the_replacement(
    controllers: list[MediaController], action: str,
) -> None:
    provider = FakeProvider([replace(CHROME, can_next=True)])
    controller = make_controller(controllers, provider)
    state = await controller.handle(MediaSessionMessage(action, SPOTIFY.id, 15 if action == "seek" else 0))
    assert provider.calls == []
    assert state and state.result == "no_session" and state.target == CHROME.id
    # Queries still refresh the choice. Automatic commands may follow another player.
    await controller.handle(MediaSessionMessage("pause", SPOTIFY.id, follow_cursor=True))
    assert provider.calls == [(CHROME.id, "pause", 0)]


async def test_auto_jump_uses_requested_fallback_only_when_no_player_is_local(
    controllers: list[MediaController],
) -> None:
    remote = replace(CHROME, monitor_center=(-1280, 720))
    fallback = replace(SPOTIFY, monitor_center=(4480, 1080))
    provider = FakeProvider([remote, fallback])
    controller = make_controller(controllers, provider)
    jump = MediaSessionMessage("jump", SPOTIFY.id, follow_cursor=True)
    state = await controller.handle(jump)
    assert state and state.target == SPOTIFY.id
    provider.items = [remote]
    stale = await controller.handle(jump)
    assert stale and stale.result == "jump_failed"
    provider.items = [replace(remote, under_cursor=True), fallback]
    local = await controller.handle(jump)
    assert local and local.target == CHROME.id


async def test_controller_failed_command(controllers: list[MediaController]) -> None:
    c = make_controller(controllers, FakeProvider([CHROME], ok=False))
    state = await c.handle(MediaSessionMessage("play_pause"))
    assert state is not None and state.result == "failed" and state.sessions == (CHROME,)


async def test_controller_disabled() -> None:
    c = MediaController(None)
    assert not c.enabled
    assert await c.handle(MediaSessionMessage("query")) == MediaStateMessage(available=False)
    assert await c.handle(MediaSessionMessage("play_pause")) == \
        MediaStateMessage(available=False, result="unavailable")
    c.close()


async def test_controller_provider_start_failure_is_retried_later(
        controllers: list[MediaController]) -> None:
    t = [0.0]
    attempts: list[int] = []
    provider = FakeProvider([CHROME])

    def factory() -> FakeProvider:
        attempts.append(1)
        if len(attempts) == 1:
            raise ModuleNotFoundError("No module named 'winrt'")
        return provider

    c = make_controller(controllers, factory, retry_after=30, clock=lambda: t[0])
    assert await c.handle(MediaSessionMessage("query")) == MediaStateMessage(available=False)
    assert await c.handle(MediaSessionMessage("query")) == MediaStateMessage(available=False)
    assert len(attempts) == 1  # not hammered on every poll
    t[0] = 31
    state = await c.handle(MediaSessionMessage("query"))
    assert state is not None and state.available and len(attempts) == 2


async def test_controller_provider_error_restarts_provider(
        controllers: list[MediaController]) -> None:
    providers: list[FakeProvider] = []

    def factory() -> FakeProvider:
        providers.append(FakeProvider([CHROME]))
        return providers[-1]

    c = make_controller(controllers, factory)
    await c.handle(MediaSessionMessage("query"))
    providers[0].raise_on_list = True
    assert await c.handle(MediaSessionMessage("query")) == \
        MediaStateMessage(available=True, result="failed")
    assert providers[0].closed
    state = await c.handle(MediaSessionMessage("query"))
    assert state is not None and state.sessions == (CHROME,) and len(providers) == 2


async def test_controller_timeout_and_query_coalescing(controllers: list[MediaController]) -> None:
    p = FakeProvider([CHROME])
    p.block = threading.Event()
    c = make_controller(controllers, p, timeout=0.2)
    first = asyncio.create_task(c.handle(MediaSessionMessage("query")))
    await asyncio.sleep(0.05)
    assert await c.handle(MediaSessionMessage("query")) is None  # one already running
    assert await first == MediaStateMessage(available=True, result="failed")
    p.block.set()
    p.block = None
    state = await c.handle(MediaSessionMessage("query"))
    assert state is not None and state.sessions == (CHROME,)


# ---- server wiring -----------------------------------------------------------------

async def _server(media: MediaController | None, **kwargs: Any) -> PcRemoteServer:
    cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=False)
    srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC", media=media, **kwargs)
    await srv.start()
    return srv


async def _session_frames(srv: PcRemoteServer, *frames: dict[str, Any], replies: int = 0) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    async with connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5) as ws:
        for _ in range(2):  # hello + auth_ok
            await asyncio.wait_for(ws.recv(), 5)
        for frame in frames:
            await ws.send(json.dumps(frame))
            out.append(json.loads(await asyncio.wait_for(ws.recv(), 5)))
        while len(out) < replies:  # a request can have more than one reply
            out.append(json.loads(await asyncio.wait_for(ws.recv(), 5)))
    return out


async def test_server_media_session_round_trip() -> None:
    clock = [0.0]
    srv = await _server(MediaController(lambda: DemoMediaProvider(clock=lambda: clock[0]),
                                        settle_delay=0))
    try:
        q, cmd, bad = await _session_frames(
            srv,
            {"type": "media_session", "action": "query"},
            {"type": "media_session", "action": "seek", "offset": 15},
            {"type": "media_session", "action": "seek"},
        )
        assert q["type"] == "media_state" and q["available"] and q["target"] == "pcremote.demo"
        assert q["sessions"][0]["position"] == 42.0 and q["result"] is None
        assert cmd["result"] == "ok" and cmd["sessions"][0]["position"] == 57.0
        assert bad["type"] == "error" and bad["code"] == "INVALID_PAYLOAD"
    finally:
        await srv.stop()


async def test_server_without_media_answers_unavailable() -> None:
    srv = await _server(None)
    try:
        (state,) = await _session_frames(srv, {"type": "media_session", "action": "play_pause"})
        assert state == {"type": "media_state", "available": False, "sessions": [],
                         "target": None, "result": "unavailable"}
    finally:
        await srv.stop()


@pytest.mark.parametrize("caption,expected", [
    ("Cat video -- Brave", True),
    ("(12) Cat video - YouTube -- Brave", True),
    ("(99+) Cat video -- Brave", True),
    ("Other Cat video -- Brave", False),
    ("Cat video sequel -- Brave", False),
    ("Cat video -- Brave extra", False),
])
def test_brave_window_title(caption: str, expected: bool) -> None:
    from pcremote.win32_video import _title_matches

    assert _title_matches(caption, "Cat video") is expected


def test_video_window_uses_browser_and_title_instead_of_foreground_or_z_order() -> None:
    windows = {
        1: ("Cat video - YouTube - Google Chrome", "notepad.exe"),
        2: ("Other video - Google Chrome", "chrome.exe"),
        3: ("Cat video - YouTube - Google Chrome", "chrome.exe"),
    }

    def enum_windows(callback: Any, param: int) -> bool:
        return all(callback(hwnd, param) for hwnd in windows)

    api = types.SimpleNamespace(
        callback_type=lambda callback: callback,
        pid=lambda hwnd: hwnd,
        title=lambda hwnd: windows[hwnd][0],
        executable=lambda pid: windows[pid][1],
        user32=types.SimpleNamespace(
            EnumWindows=enum_windows,
            IsWindowVisible=lambda _hwnd: True,
            IsIconic=lambda _hwnd: False,
            GetWindow=lambda _hwnd, _kind: None,
            GetForegroundWindow=lambda: 2,
        ),
    )
    from pcremote.win32_video import locate_media

    def monitor(handle: int, info: Any) -> bool:
        info._obj.rcMonitor = RECT(-1920, 0, 0, 1080)
        return True

    api.user32.MonitorFromWindow = lambda hwnd, flags: 1
    api.user32.GetMonitorInfoW = monitor
    api.user32.GetCursorPos = lambda point: setattr(point._obj, "x", -1) or True
    located = locate_media(CHROME, api=api)
    assert located.under_cursor and located.monitor_center == (-960, 540)
    match = find_video_window(CHROME, api=api)
    assert match is not None and match.hwnd == 3 and not match.is_foreground()
    windows[5] = ("Artist - Song", "spotify.exe")
    assert locate_media(SPOTIFY, api=api).under_cursor
    assert find_video_window(SPOTIFY, api=api) is None
    windows[4] = windows[3]
    assert find_video_window(CHROME, api=api) is None
    windows.pop(4)
    api.user32.GetForegroundWindow = lambda: 3
    assert match.is_foreground()
    windows[3] = ("Different tab - Google Chrome", "chrome.exe")
    assert not match.is_foreground()
    assert find_video_window(CHROME, api=api) is None


def test_fullscreen_window_covers_its_own_monitor_without_a_normal_frame() -> None:
    # The TV is left of the primary display in physical desktop coordinates.
    screen = RECT(-3840, 0, 0, 2160)
    window = RECT(-3840, 0, 0, 2160)
    style = 0x10000000  # WS_VISIBLE

    def get_window_rect(hwnd: int, rect: Any) -> bool:
        assert hwnd == 7
        rect._obj.left, rect._obj.top = window.left, window.top
        rect._obj.right, rect._obj.bottom = window.right, window.bottom
        return True

    def get_monitor_info(monitor: int, info: Any) -> bool:
        assert monitor == 2
        info._obj.rcMonitor = screen
        return True

    user32 = types.SimpleNamespace(
        IsWindowVisible=lambda _hwnd: True,
        IsIconic=lambda _hwnd: False,
        GetWindowLongW=lambda _hwnd, _index: style,
        MonitorFromWindow=lambda _hwnd, _flags: 2,
        GetWindowRect=get_window_rect,
        GetMonitorInfoW=get_monitor_info,
    )
    api = types.SimpleNamespace(user32=user32, pid=lambda _hwnd: 123, title=lambda _hwnd: CHROME.title)
    matched = MatchedVideoWindow(api, hwnd=7, pid=123, title=CHROME.title)
    assert matched.fullscreen_state() is True
    style |= WS_CAPTION | WS_THICKFRAME
    assert matched.fullscreen_state() is False
    style &= ~(WS_CAPTION | WS_THICKFRAME)
    window.bottom -= 1  # Brave, while another window on the same display is active
    assert matched.fullscreen_state() is True
    window.bottom -= 47
    assert matched.fullscreen_state() is False
    user32.GetMonitorInfoW = lambda *_args: False
    assert matched.fullscreen_state() is None


async def test_server_fullscreen_requires_matching_session_and_confirmed_focus() -> None:
    window = types.SimpleNamespace(focused=False, allow=True, page=None)

    def activate() -> bool:
        window.focused = window.allow
        return window.allow

    window.activate = activate
    window.is_foreground = lambda: window.focused
    window.fullscreen_state = lambda: False
    resolved = []

    def find(session: MediaSession) -> Any:
        resolved.append(session.id)
        return window if session.id == CHROME.id else None

    srv = await _server(MediaController(lambda: FakeProvider([CHROME, SPOTIFY]), find_video_window=find))
    try:
        snapshot, success, exit_reply, missing, unmatched = await _session_frames(
            srv,
            {"type": "media_session", "action": "query"},
            {"type": "media_session", "action": "toggle_fullscreen", "session": CHROME.id},
            {"type": "media_session", "action": "exit_fullscreen", "session": SPOTIFY.id, "follow_cursor": True},
            {"type": "media_session", "action": "toggle_fullscreen", "session": "stale.exe"},
            {"type": "media_session", "action": "exit_fullscreen", "session": SPOTIFY.id},
        )
        assert snapshot["can_target_fullscreen"] is True
        assert snapshot["video_fullscreen"] is False
        assert [reply["result"] for reply in (success, exit_reply, missing, unmatched)] == [
            "fullscreen_ok", "fullscreen_ok", "fullscreen_no_session", "fullscreen_window_not_found",
        ]
        assert resolved == [CHROME.id, CHROME.id, CHROME.id, SPOTIFY.id]
        window.focused = window.allow = False
        denied, = await _session_frames(
            srv, {"type": "media_session", "action": "toggle_fullscreen", "session": CHROME.id},
        )
        assert denied["result"] == "fullscreen_focus_denied"
        window.fullscreen_state = lambda: True
        updated, = await _session_frames(srv, {"type": "media_session", "action": "query"})
        assert updated["video_fullscreen"] is True
        assert not window.focused
        assert isinstance(srv.input, LoggingMockInputController)
        assert [e for e in srv.input.events if e[0] in ("key", "warp", "click")] == [
            ("key", "f", ()), ("key", "escape", ()),
        ]
    finally:
        await srv.stop()


async def test_fullscreen_pending_lookup_does_not_activate_after_session_takeover() -> None:
    loop = asyncio.get_running_loop()
    started = asyncio.Event()
    release = threading.Event()
    activated = []

    def find(_session: MediaSession) -> Any:
        loop.call_soon_threadsafe(started.set)
        release.wait(2)
        return types.SimpleNamespace(
            is_foreground=lambda: False,
            activate=lambda: activated.append(True) or True,
            fullscreen_state=lambda: False,
        )

    srv = await _server(MediaController(lambda: FakeProvider([CHROME]), find_video_window=find))
    url = f"ws://127.0.0.1:{srv.port}/ws"
    try:
        async with connect(url, proxy=None) as old:
            await old.recv()
            await old.recv()
            await old.send(json.dumps({"type": "media_session", "action": "toggle_fullscreen", "session": CHROME.id}))
            await asyncio.wait_for(started.wait(), 1)
            async with connect(url, proxy=None) as new:
                await new.recv()
                await new.recv()
                release.set()
                await new.send(json.dumps({"type": "media_session", "action": "query"}))
                assert json.loads(await asyncio.wait_for(new.recv(), 1))["target"] == CHROME.id
        assert not activated
        assert isinstance(srv.input, LoggingMockInputController)
        assert not any(e[0] == "key" for e in srv.input.events)
    finally:
        release.set()
        await srv.stop()


async def test_takeover_during_media_lookup_drops_old_seek_and_queued_volume() -> None:
    started, release = threading.Event(), threading.Event()
    writes: list[int] = []

    class SlowPlayer(FakeProvider):
        def sessions(self) -> list[MediaSession]:
            started.set()
            release.wait(5)
            return super().sessions()

        def app_volume(self, session: MediaSession, value: int | None = None) -> int | None:
            if value is not None:
                writes.append(value)
            return value

    player = SlowPlayer([CHROME])
    srv = await _server(MediaController(lambda: player, settle_delay=0))
    url = f"ws://127.0.0.1:{srv.port}/ws"

    async def seek(ws: Any, seconds: int, *, volume: int | None = None) -> None:
        await ws.recv()  # hello
        await ws.recv()  # auth_ok
        await ws.send(json.dumps({"type": "media_session", "action": "seek", "offset": seconds}))
        if volume is not None:
            await ws.send(json.dumps({"type": "set_app_volume", "session": CHROME.id, "app_volume": volume}))
        await ws.send(json.dumps({"type": "ping", "ts": 7}))
        assert json.loads(await asyncio.wait_for(ws.recv(), 1))["type"] == "pong"

    try:
        async with connect(url, proxy=None) as old:
            await seek(old, 15, volume=35)
            assert await asyncio.to_thread(started.wait, 1)
            async with connect(url, proxy=None) as new:
                await seek(new, -5)
                await new.send(json.dumps({"type": "media_session", "action": "query"}))
                release.set()
                state = json.loads(await asyncio.wait_for(new.recv(), 2))
                assert (player.calls, writes) == ([(CHROME.id, "seek", -5)], [])
                assert state["result"] == "ok"
    finally:
        release.set()
        await srv.stop()


async def test_slow_media_app_does_not_block_input() -> None:
    p = FakeProvider([CHROME])
    p.block = threading.Event()
    srv = await _server(MediaController(lambda: p, settle_delay=0, timeout=2))
    try:
        async with connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5) as ws:
            for _ in range(2):
                await asyncio.wait_for(ws.recv(), 5)
            await ws.send(json.dumps({"type": "media_session", "action": "query"}))
            await ws.send(json.dumps({"type": "ping", "ts": 7}))
            assert json.loads(await asyncio.wait_for(ws.recv(), 1)) == {"type": "pong", "ts": 7}
            p.block.set()
            state = json.loads(await asyncio.wait_for(ws.recv(), 5))
            assert state["type"] == "media_state" and state["target"] == "chrome.exe"
    finally:
        await srv.stop()


# ---- WinRT provider against fake winrt modules ---------------------------------------

class FakeOp:
    def __init__(self, result: Any, finishes: bool = True) -> None:
        self.result = result
        self.finishes = finishes
        self.cancelled = False

    def wait(self, timeout: float) -> int:
        return 1 if self.finishes else 0  # AsyncStatus.COMPLETED / STARTED

    def get_results(self) -> Any:
        return self.result

    def cancel(self) -> None:
        self.cancelled = True


class FakeWinSession:
    def __init__(self, app: str, title: str, status: int = 4, pos_s: float = 10.0,
                 end_s: float = 100.0, updated: datetime | None = None,
                 seekable: bool = True) -> None:
        self.source_app_user_model_id = app
        self._title = title
        self.status = status
        self.pos_s = pos_s
        self.end_s = end_s
        self.updated = updated or datetime(1601, 1, 1, tzinfo=UTC)
        self.seekable = seekable
        self.requests: list[tuple[str, Any]] = []

    def try_get_media_properties_async(self) -> FakeOp:
        return FakeOp(types.SimpleNamespace(title=self._title, artist="", album_artist="Ch"))

    def get_playback_info(self) -> Any:
        controls = types.SimpleNamespace(
            is_play_pause_toggle_enabled=True, is_play_enabled=False, is_pause_enabled=True,
            is_playback_position_enabled=self.seekable, is_next_enabled=False,
            is_previous_enabled=True)
        return types.SimpleNamespace(playback_status=self.status, playback_rate=1.0,
                                     controls=controls)

    def get_timeline_properties(self) -> Any:
        return types.SimpleNamespace(
            start_time=timedelta(0), end_time=timedelta(seconds=self.end_s),
            position=timedelta(seconds=self.pos_s), last_updated_time=self.updated,
            min_seek_time=timedelta(0), max_seek_time=timedelta(seconds=self.end_s))

    def _op(self, name: str, arg: Any = None) -> FakeOp:
        self.requests.append((name, arg))
        return FakeOp(True)

    def try_toggle_play_pause_async(self) -> FakeOp:
        return self._op("toggle")

    def try_skip_previous_async(self) -> FakeOp:
        return self._op("previous")

    def try_change_playback_position_async(self, ticks: int) -> FakeOp:
        return self._op("position", ticks)


class FakeManager:
    sessions: ClassVar[list[FakeWinSession]] = []
    current: ClassVar[FakeWinSession | None] = None
    request_finishes: ClassVar[bool] = True

    @classmethod
    def request_async(cls) -> FakeOp:
        return FakeOp(cls(), finishes=cls.request_finishes)

    def get_current_session(self) -> FakeWinSession | None:
        return FakeManager.current

    def get_sessions(self) -> list[FakeWinSession]:
        return FakeManager.sessions


@pytest.fixture
def fake_winrt(monkeypatch: pytest.MonkeyPatch) -> type[FakeManager]:
    apartments: list[int] = []
    runtime = types.ModuleType("winrt.runtime")
    runtime.ApartmentType = types.SimpleNamespace(MULTI_THREADED=1)  # type: ignore[attr-defined]
    runtime.init_apartment = apartments.append  # type: ignore[attr-defined]
    foundation = types.ModuleType("winrt.windows.foundation")
    foundation.AsyncStatus = types.SimpleNamespace(STARTED=0, COMPLETED=1)  # type: ignore[attr-defined]
    control = types.ModuleType("winrt.windows.media.control")
    control.GlobalSystemMediaTransportControlsSessionManager = FakeManager  # type: ignore[attr-defined]
    for name, mod in {"winrt": types.ModuleType("winrt"), "winrt.runtime": runtime,
                      "winrt.windows": types.ModuleType("winrt.windows"),
                      "winrt.windows.foundation": foundation,
                      "winrt.windows.media": types.ModuleType("winrt.windows.media"),
                      "winrt.windows.media.control": control}.items():
        monkeypatch.setitem(sys.modules, name, mod)
    FakeManager.sessions, FakeManager.current, FakeManager.request_finishes = [], None, True
    return FakeManager


def test_winrt_provider_lists_sessions(fake_winrt: type[FakeManager]) -> None:
    from pcremote.win32_media import WinRtMediaProvider

    yt = FakeWinSession("chrome.exe", "Lofi beats", status=5, pos_s=61.0)
    yt2 = FakeWinSession("chrome.exe", "Second profile", status=4,
                         updated=datetime.now(UTC) - timedelta(seconds=2))
    live = FakeWinSession("Spotify.exe", "Radio", end_s=0, seekable=True)
    fake_winrt.sessions = [yt, yt2, live]
    fake_winrt.current = yt2
    got = WinRtMediaProvider().sessions()
    assert [s.id for s in got] == ["chrome.exe", "chrome.exe#2", "Spotify.exe"]
    first, second, spotify = got
    assert (first.app, first.title, first.artist, first.status, first.position) == \
        ("Chrome", "Lofi beats", "Ch", "paused", 61.0)
    assert first.current  # same app id as Windows' current session (first match)
    assert not second.current
    assert second.position is not None and 11.5 < second.position < 13.0  # extrapolated
    assert (first.can_play_pause, first.can_seek, first.can_next, first.can_previous) == \
        (True, True, False, True)
    assert (spotify.duration, spotify.position, spotify.can_seek) == (None, None, False)


def test_winrt_provider_commands(fake_winrt: type[FakeManager]) -> None:
    from pcremote.win32_media import WinRtMediaProvider

    yt = FakeWinSession("chrome.exe", "Video", status=5, pos_s=95.0)
    fake_winrt.sessions = [yt]
    p = WinRtMediaProvider()
    p.sessions()
    assert p.control("chrome.exe", "play_pause")
    assert p.control("chrome.exe", "seek", -15.0)
    assert p.control("chrome.exe", "seek", 15.0)  # clamped to the end
    assert p.control("chrome.exe", "previous")
    assert yt.requests == [("toggle", None), ("position", 800_000_000),
                           ("position", 1_000_000_000), ("previous", None)]
    assert not p.control("missing", "play_pause")
    assert not p.control("chrome.exe", "record")


def test_winrt_provider_timeout(fake_winrt: type[FakeManager]) -> None:
    from pcremote.win32_media import WinRtMediaProvider

    fake_winrt.request_finishes = False
    with pytest.raises(TimeoutError):
        WinRtMediaProvider()


def test_winrt_provider_keeps_com_loaded_before_it_uses_winrt(
    fake_winrt: type[FakeManager], monkeypatch: pytest.MonkeyPatch,
) -> None:
    from pcremote import win32_media

    order: list[str] = []
    monkeypatch.setattr(win32_media, "_keep_com_loaded", lambda: order.append("keep"))
    monkeypatch.setattr(sys.modules["winrt.runtime"], "init_apartment", lambda _: order.append("apartment"))
    win32_media.WinRtMediaProvider()
    assert order == ["keep", "apartment"]


# ---- startup wiring ------------------------------------------------------------------

async def test_build_media_controller_choices(monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote.__main__ import build_media_controller
    from pcremote.config import apply_cli_overrides, build_arg_parser

    dry = build_media_controller(ServerConfig(dry_run=True))
    try:
        state = await dry.handle(MediaSessionMessage("query"))
        assert state is not None and state.target == "pcremote.demo"
    finally:
        dry.close()
    off = apply_cli_overrides(ServerConfig(), build_arg_parser().parse_args(
        ["--dry-run", "--no-media-control"]))
    assert off.media_control_enabled is False
    assert not build_media_controller(off).enabled
    monkeypatch.setattr(sys, "platform", "linux")
    assert not build_media_controller(ServerConfig()).enabled  # no Windows: not offered
    monkeypatch.setattr(sys, "platform", "win32")
    real = build_media_controller(ServerConfig())
    assert real.enabled  # winrt itself is only imported on the worker thread, lazily
    real.close()


@pytest.mark.asyncio
async def test_cursor_routing_rechecks_paused_source_for_each_action() -> None:
    local = CHROME.id
    volumes = []

    class Mixer(FakeProvider):
        def app_volume(self, session: MediaSession, value: int | None = None) -> int:
            if value is not None:
                volumes.append((session.id, value))
            return 50

    provider = Mixer([CHROME, replace(SPOTIFY, can_seek=True)])
    controller = MediaController(lambda: provider, settle_delay=0,
        locate=lambda s: replace(s, under_cursor=s.id == local),
        find_video_window=lambda s: None)
    try:
        state = await controller.handle(MediaSessionMessage("query"))
        assert state and state.target == CHROME.id
        local = SPOTIFY.id
        for action, offset in (("play_pause", 0.0), ("seek", 15.0)):
            command = MediaSessionMessage(action, CHROME.id, offset, follow_cursor=True)
            assert parse_client_message(serialize_client_message(command)) == command
            await controller.handle(command)
            assert provider.calls[-1][0] == SPOTIFY.id
        await controller.set_app_volume(CHROME.id, 35, True)
        assert volumes == [(SPOTIFY.id, 35)]
        await controller.handle(MediaSessionMessage("pause", CHROME.id))
        assert provider.calls[-1][0] == CHROME.id
        provider.items = [CHROME]
        state = await controller.handle(MediaSessionMessage("query"))
        assert state and state.target == CHROME.id
    finally:
        controller.close()


async def test_jump_timeout_never_warps_to_cached_first_player() -> None:
    from pcremote.display_backend import MockDisplayController

    release = threading.Event()

    class Stalled(FakeProvider):
        def sessions(self) -> list[MediaSession]:
            result = super().sessions()
            self.block = release  # allow the initial snapshot, stall the Jump
            return result

    provider = Stalled([replace(CHROME, monitor_center=(-1280, 720)),
                        replace(SPOTIFY, monitor_center=(4480, 1080))])
    srv = await _server(MediaController(lambda: provider, timeout=0.2), displays=MockDisplayController())
    try:
        snapshot, _, reply = await _session_frames(
            srv, {"type": "media_session", "action": "query"},
            {"type": "focus_display", "id": "mock-main", "lock": True},
            {"type": "media_session", "action": "jump", "session": SPOTIFY.id},
        )
        assert snapshot["target"] == CHROME.id
        assert isinstance(srv.input, LoggingMockInputController)
        assert [e for e in srv.input.events if e[0] == "warp"] == [("warp", 1280, 720)]
        assert reply["result"] == "jump_failed"
    finally:
        release.set()
        await srv.stop()


@pytest.mark.asyncio
async def test_media_jump_rechecks_exact_paused_session_and_lock() -> None:
    from pcremote.display_backend import MockDisplayController

    with pytest.raises(ProtocolError):
        parse_client_message('{"type":"media_session","action":"jump"}')
    provider = FakeProvider([CHROME, replace(SPOTIFY, monitor_center=(-1280, 720))])
    srv = await _server(MediaController(lambda: provider))
    srv.displays = MockDisplayController()
    try:
        jump = {"type": "media_session", "action": "jump", "session": SPOTIFY.id}
        snapshot, lock, moved, missing, unknown = await _session_frames(
            srv, {"type": "media_session", "action": "query"},
            {"type": "focus_display", "id": "mock-main", "lock": True, "jump": True},
            jump, dict(jump, session="gone"), dict(jump, session=CHROME.id),
        )
        assert snapshot["sessions"][1]["can_jump"]
        assert lock["locked"] == "mock-main"
        assert moved["type"] == "displays" and moved["locked"] is None
        assert missing["result"] == unknown["result"] == "jump_failed"
        assert isinstance(srv.input, LoggingMockInputController)
        assert [e for e in srv.input.events if e[0] == "warp"] == [
            ("warp", 1280, 720), ("warp", -1280, 720)]
        assert not provider.calls
    finally:
        await srv.stop()
