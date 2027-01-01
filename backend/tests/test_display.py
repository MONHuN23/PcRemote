"""M5.2 multi-monitor: protocol, geometry, cursor jump/lock (mock + fake Win32), server, CCD structs."""
from __future__ import annotations

import asyncio
import ctypes
import json
import threading
from collections.abc import AsyncIterator, Awaitable, Callable
from dataclasses import replace
from pathlib import Path
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection, connect

from pcremote import config as cfgmod
from pcremote import server as server_mod
from pcremote import win32_display as wd
from pcremote import win32_input as w
from pcremote.__main__ import build_display_provider
from pcremote.config import ServerConfig
from pcremote.display_backend import (
    MOCK_DISPLAYS,
    MockDisplayController,
    clamp_point,
    display_at,
    display_center,
    display_rect,
    sort_displays,
)
from pcremote.input_backend import LoggingMockInputController
from pcremote.protocol import (
    DisplayInfo,
    DisplaysMessage,
    FocusDisplayMessage,
    GetDisplaysMessage,
    MediaSession,
    MediaStateMessage,
    ProtocolError,
    RenameDisplayMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer

LEFT, MAIN, TV = MOCK_DISPLAYS  # -2560 / 0 / +2560, scales 1.0 / 1.25 / 2.0


# ---- protocol ------------------------------------------------------------------

def test_parse_get_and_focus_display() -> None:
    assert parse_client_message('{"type":"get_displays"}') == GetDisplaysMessage()
    assert parse_client_message('{"type":"focus_display","id":"tv"}') == FocusDisplayMessage(
        "tv", lock=False, jump=True)
    assert parse_client_message(
        '{"type":"focus_display","id":"tv","lock":true,"jump":false}'
    ) == FocusDisplayMessage("tv", lock=True, jump=False)
    # id null = "unlock"; jump is forced off (there is nowhere to jump to)
    assert parse_client_message(
        '{"type":"focus_display","id":null,"lock":false}'
    ) == FocusDisplayMessage(None, lock=False, jump=False)


@pytest.mark.parametrize("raw", [
    '{"type":"focus_display","id":null,"lock":true}',
    '{"type":"focus_display","lock":true}',
    '{"type":"focus_display","id":"","lock":false}',
    '{"type":"focus_display","id":"' + "x" * 129 + '"}',
    '{"type":"focus_display","id":5}',
    '{"type":"focus_display","id":"tv","lock":"yes"}',
    '{"type":"focus_display","id":"tv","jump":1}',
])
def test_bad_focus_display_rejected(raw: str) -> None:
    with pytest.raises(ProtocolError) as info:
        parse_client_message(raw)
    assert info.value.code == "INVALID_PAYLOAD"


def test_client_messages_round_trip() -> None:
    for msg in (GetDisplaysMessage(), FocusDisplayMessage("a-1", lock=True, jump=False),
                FocusDisplayMessage(None, lock=False, jump=False),
                RenameDisplayMessage("a-1", "TV"), RenameDisplayMessage("a-1", None)):
        assert parse_client_message(serialize_client_message(msg)) == msg


@pytest.mark.parametrize(("name", "expected"), [
    ("  Movie Room  ", "Movie Room"), ("", None), (" \t ", None), (None, None),
    ("  " + "📺" * 32 + "  ", "📺" * 32),
])
def test_rename_display_normalizes_name(name: str | None, expected: str | None) -> None:
    raw = json.dumps({"type": "rename_display", "id": "tv", "name": name})
    assert parse_client_message(raw) == RenameDisplayMessage("tv", expected)


@pytest.mark.parametrize("fields", [
    {"id": "tv"}, {"id": "tv", "name": "a" * 33}, {"id": "tv", "name": False},
    {"id": "tv", "name": "\ud800"}, {"id": "", "name": None},
    {"id": "x" * 129, "name": None}, {"id": None, "name": "TV"}, {"name": None},
])
def test_bad_rename_display_rejected(fields: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as info:
        parse_client_message(json.dumps({"type": "rename_display", **fields}))
    assert info.value.code == "INVALID_PAYLOAD"


def test_displays_message_wire_format() -> None:
    msg = DisplaysMessage(True, (
        DisplayInfo("1a2-4", "TCL TV", 2560, 0, 3840, 2160, 2.0, 59.9401,
                    cursor=True, nickname="TV", can_rename=True, stable_key="private"),
    ), "1a2-4", "ok")
    data = json.loads(serialize_server_message(msg))
    assert data == {
        "type": "displays", "available": True, "locked": "1a2-4", "result": "ok",
        "displays": [{"id": "1a2-4", "name": "TCL TV", "x": 2560, "y": 0, "width": 3840,
                      "height": 2160, "scale": 2.0, "refresh_hz": 59.94, "primary": False,
                      "cursor": True, "nickname": "TV", "can_rename": True}],
    }
    back = parse_server_message(serialize_server_message(msg))
    assert isinstance(back, DisplaysMessage) and back.locked == "1a2-4"
    assert back.displays[0].nickname == "TV" and back.displays[0].stable_key is None
    legacy_row = data["displays"][0]
    del legacy_row["nickname"], legacy_row["can_rename"]
    legacy = parse_server_message(json.dumps(data))
    assert isinstance(legacy, DisplaysMessage)
    assert legacy.displays[0].nickname is None and legacy.displays[0].can_rename is False
    empty = json.loads(serialize_server_message(DisplaysMessage(False)))
    assert empty == {"type": "displays", "available": False, "displays": [], "locked": None,
                     "result": None}


# ---- geometry -------------------------------------------------------------------

def test_geometry_helpers() -> None:
    assert display_rect(TV) == (2560, 0, 6400, 2160)
    assert display_center(TV) == (4480, 1080)
    assert display_center(LEFT) == (-1280, 720)
    assert display_at(MOCK_DISPLAYS, (-1, 0)) is LEFT
    assert display_at(MOCK_DISPLAYS, (0, 0)) is MAIN
    assert display_at(MOCK_DISPLAYS, (2560, 2000)) is TV
    assert display_at(MOCK_DISPLAYS, (100, 1500)) is None  # below the 1440-high main display
    assert display_at(MOCK_DISPLAYS, None) is None
    assert clamp_point(9999, -50, display_rect(TV)) == (6399, 0)
    assert clamp_point(100, 100, display_rect(TV)) == (2560, 100)
    assert sort_displays([TV, MAIN, LEFT]) == [LEFT, MAIN, TV]


def test_mock_controller_lists_a_copy() -> None:
    m = MockDisplayController()
    a = m.list_displays()
    a.clear()
    assert m.list_displays() == list(MOCK_DISPLAYS) and m.calls == 2
    assert sum(d.primary for d in MOCK_DISPLAYS) == 1


# ---- mock input: warp, clamp, unlock ----------------------------------------------

def test_mock_input_lock_clamps_and_release_all_unlocks() -> None:
    inp = LoggingMockInputController()
    inp.warp_cursor(*display_center(TV))
    inp.set_cursor_lock(display_rect(TV))
    inp.move_cursor_pixels(-5000, 0)  # a hard flick to the left
    assert inp.cursor == (2560, 1080)
    inp.move_cursor_pixels(0, 99999)
    assert inp.cursor == (2560, 2159)
    inp.release_all()
    assert inp.lock is None and inp.events[-1] == ("lock", None)
    inp.move_cursor_pixels(-10, 0)
    assert inp.cursor == (2550, 2159)  # free again


def test_lock_rect_needs_area() -> None:
    with pytest.raises(ValueError):
        LoggingMockInputController().set_cursor_lock((10, 10, 10, 20))


# ---- Win32 controller with a fake user32 (the real cursor never moves) -----------------

class FakeUser32:
    def __init__(self, cursor: tuple[int, int], desktop: tuple[int, int, int, int]) -> None:
        self.cursor = cursor
        self.metrics = dict(zip((w.SM_XVIRTUALSCREEN, w.SM_YVIRTUALSCREEN,
                                 w.SM_CXVIRTUALSCREEN, w.SM_CYVIRTUALSCREEN), desktop))
        self.moves: list[tuple[int, int, int]] = []
        self.cursor_calls = 0

    def SendInput(self, n: int, arr: Any, cb: int) -> int:
        assert cb == ctypes.sizeof(w.INPUT)
        self.moves += [(arr[i].mi.dx, arr[i].mi.dy, arr[i].mi.dwFlags) for i in range(n)]
        return n

    def GetCursorPos(self, ptr: Any) -> int:
        self.cursor_calls += 1
        ptr.contents.x, ptr.contents.y = self.cursor
        return 1

    def GetSystemMetrics(self, idx: int) -> int:
        return self.metrics[idx]

    def MapVirtualKeyW(self, code: int, map_type: int) -> int:
        return 0


DESK = (-2560, 0, 2560 + 2560 + 3840, 2160)  # the mock 3-display virtual desktop


def denormalize(nx: int, ny: int) -> tuple[int, int]:
    """What Windows does with an absolute VIRTUALDESK coordinate."""
    left, top, width, height = DESK
    return left + nx * width // 65536, top + ny * height // 65536


def win32(mode: str = "absolute_delta", cursor: tuple[int, int] = (100, 100)) -> tuple[
        w.Win32InputController, FakeUser32]:
    u = FakeUser32(cursor, DESK)
    return w.Win32InputController(mode, user32=u, shcore=None, init_dpi=False), u


@pytest.mark.parametrize("target", MOCK_DISPLAYS, ids=lambda d: d.name)
def test_warp_lands_on_display_center_mixed_dpi(target: DisplayInfo) -> None:
    c, u = win32()
    c.warp_cursor(*display_center(target))
    nx, ny, flags = u.moves[-1]
    assert flags == w.ABSOLUTE_MOVE_FLAGS
    assert denormalize(nx, ny) == display_center(target)


@pytest.mark.parametrize("mode", w.MOUSE_MODES)
def test_locked_flicks_never_leave_the_tv(mode: str) -> None:
    c, u = win32(mode, cursor=(2600, 1000))
    c.set_cursor_lock(display_rect(TV))
    for dx, dy, expected in [(-5000, 0, (2560, 1000)), (99999, 99999, (6399, 2159)),
                             (0, -99999, (6399, 0))]:
        c.move_cursor_pixels(dx, dy)
        nx, ny, flags = u.moves[-1]
        assert flags == w.ABSOLUTE_MOVE_FLAGS  # exact edge, also in relative_raw mode
        assert denormalize(nx, ny) == expected
        u.cursor = expected


def test_windows_reports_refused_jump(monkeypatch: pytest.MonkeyPatch) -> None:
    controller, api = win32()
    monkeypatch.setattr(api, "SendInput", lambda *_: 0)
    assert controller.warp_cursor(*display_center(TV)) is False


def test_locked_move_at_the_edge_sends_nothing() -> None:
    c, u = win32(cursor=(2560, 500))
    c.set_cursor_lock(display_rect(TV))
    c.move_cursor_pixels(-30, 0)
    assert u.moves == []


def test_desk_mouse_escape_is_pulled_back_on_next_phone_move() -> None:
    c, u = win32(cursor=(500, 500))  # the desk mouse moved it onto the main display
    c.set_cursor_lock(display_rect(TV))
    c.move_cursor_pixels(3, 0)
    assert denormalize(*u.moves[-1][:2]) == (2560, 500)


def test_unlocked_move_path_unchanged_and_release_all_unlocks() -> None:
    c, u = win32(cursor=(100, 100))
    c.set_cursor_lock(display_rect(TV))
    c.release_all()
    c.move_cursor_pixels(-500, 0)
    assert denormalize(*u.moves[-1][:2]) == (-400, 100)  # crossed onto the left display
    assert u.cursor_calls == 1  # one GetCursorPos per move, no display queries
    r, ur = win32("relative_raw")
    r.move_cursor_pixels(-7, 12)
    assert ur.moves == [(-7, 12, w.MOUSEEVENTF_MOVE)] and ur.cursor_calls == 0


# ---- server round trips -------------------------------------------------------------

ServerFactory = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def make_server() -> AsyncIterator[ServerFactory]:
    servers: list[PcRemoteServer] = []

    async def factory(displays: Any = "mock", config_path: Path | None = None) -> PcRemoteServer:
        cfg = cfgmod.load_config(config_path) if config_path else ServerConfig()
        cfg.host, cfg.ws_port, cfg.auth_enabled, cfg.dry_run = "127.0.0.1", 0, False, True
        provider = build_display_provider(cfg) if displays == "mock" else displays
        srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC",
                             displays=provider)
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


def mock(srv: PcRemoteServer) -> LoggingMockInputController:
    assert isinstance(srv.input, LoggingMockInputController)
    return srv.input


async def session(srv: PcRemoteServer) -> ClientConnection:
    ws = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    assert json.loads(await ws.recv())["type"] == "hello"
    assert json.loads(await ws.recv())["type"] == "auth_ok"
    return ws


async def ask(ws: ClientConnection, **msg: Any) -> dict[str, Any]:
    await ws.send(json.dumps(msg))
    while True:
        reply = json.loads(await asyncio.wait_for(ws.recv(), 5))
        if reply["type"] in ("displays", "error"):
            return reply


async def test_slow_brightness_coalesces_without_delaying_ping(make_server: ServerFactory) -> None:
    started, release = threading.Event(), threading.Event()
    writes = []

    class SlowPanel(MockDisplayController):
        def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]:
            writes.append(value)
            started.set()
            release.wait(5)
            return super().set_brightness(display_id, value)

    srv = await make_server(SlowPanel())
    async with await session(srv) as ws:
        async def change(value: int) -> None:
            await ws.send(json.dumps(dict(type="set_brightness", id="mock-main", brightness=value)))

        try:
            await change(1)
            assert await asyncio.to_thread(started.wait, 2)
            for value in range(2, 20):
                await change(value)
            await ws.send(json.dumps(dict(type="ping", ts=7)))
            assert json.loads(await asyncio.wait_for(ws.recv(), 1))["type"] == "pong"
        finally:
            release.set()
        for value in (1, 19):
            reply = json.loads(await asyncio.wait_for(ws.recv(), 2))
            assert reply["displays"][1]["brightness"] == value
            assert "brightness" not in reply["displays"][2]
        assert writes == [1, 19]


async def test_get_displays_lists_and_marks_cursor(make_server: ServerFactory) -> None:
    srv = await make_server()
    mock(srv).cursor = (3000, 100)
    async with await session(srv) as ws:
        reply = await ask(ws, type="get_displays")
    assert reply["available"] is True and reply["result"] is None and reply["locked"] is None
    assert [d["name"] for d in reply["displays"]] == ["DELL U2719D", "LG 27GL850", "TCL TV"]
    assert [d["cursor"] for d in reply["displays"]] == [False, False, True]
    assert reply["displays"][2]["scale"] == 2.0 and reply["displays"][1]["primary"] is True


async def test_dry_run_renames_survive_new_session_and_server(
    make_server: ServerFactory, tmp_path: Path,
) -> None:
    config_path = tmp_path / "config.json"
    config_path.write_text('{"pin":"1234","future_setting":true}', encoding="utf-8")
    srv = await make_server(config_path=config_path)
    async with await session(srv) as ws:
        reply = await ask(ws, type="rename_display", id=TV.id, name="  TV  ")
        tv = reply["displays"][2]
        assert reply["result"] == "ok" and tv["name"] == "TCL TV"
        assert tv["nickname"] == "TV" and tv["can_rename"] is True
        assert "stable_key" not in tv
        assert (await ask(ws, type="get_displays"))["displays"][2]["nickname"] == "TV"
        reply = await ask(ws, type="rename_display", id=MAIN.id, name="TV")
        assert [d["nickname"] for d in reply["displays"]] == [None, "TV", "TV"]
    async with await session(srv) as ws:
        assert (await ask(ws, type="get_displays"))["displays"][2]["nickname"] == "TV"

    saved = json.loads(config_path.read_text(encoding="utf-8"))
    assert saved == {
        "pin": "1234", "future_setting": True, "display_names": {"mock:tv": "TV", "mock:main": "TV"},
    }
    new_tv = replace(TV, id="tv-new-id")
    restarted = await make_server(MockDisplayController([LEFT, MAIN, new_tv]), config_path)
    async with await session(restarted) as ws:
        assert (await ask(ws, type="get_displays"))["displays"][2]["nickname"] == "TV"
        reply = await ask(ws, type="rename_display", id=new_tv.id, name=None)
        assert reply["result"] == "ok" and reply["displays"][2]["nickname"] is None
    assert cfgmod.load_config(config_path).display_names == {"mock:main": "TV"}


async def test_rename_display_looks_up_fresh_list(
    make_server: ServerFactory, tmp_path: Path,
) -> None:
    no_ccd = replace(TV, stable_key=None, can_rename=False)
    provider = MockDisplayController([MAIN, no_ccd])
    srv = await make_server(provider, tmp_path / "config.json")
    async with await session(srv) as ws:
        assert (await ask(ws, type="get_displays"))["displays"][1]["can_rename"] is False
        reply = await ask(ws, type="rename_display", id=no_ccd.id, name="TV")
        assert reply["result"] == "unsupported"
        provider.displays = [no_ccd]
        reply = await ask(ws, type="rename_display", id=MAIN.id, name="Desk")
        assert reply["result"] == "not_found"
    assert not srv.config.display_names


async def test_rename_failure_preserves_existing_display_names(
    make_server: ServerFactory, tmp_path: Path, monkeypatch: pytest.MonkeyPatch,
) -> None:
    config_path = tmp_path / "config.json"
    srv = await make_server(config_path=config_path)
    async with await session(srv) as ws:
        await ask(ws, type="rename_display", id=TV.id, name="TV")
        previous = config_path.read_bytes()

        def cannot_replace(self: Path, target: Path) -> Path:
            assert target == config_path
            raise OSError("permission denied")

        monkeypatch.setattr(Path, "replace", cannot_replace)
        reply = await ask(ws, type="rename_display", id=TV.id, name="New name")
        assert reply["result"] == "failed"
        assert reply["displays"][2]["nickname"] == "TV"
        assert config_path.read_bytes() == previous
        assert list(tmp_path.iterdir()) == [config_path]


async def test_rename_write_keeps_input_responsive_and_merges_desktop_changes(
    make_server: ServerFactory, tmp_path: Path, monkeypatch: pytest.MonkeyPatch,
) -> None:
    config_path = tmp_path / "config.json"
    srv = await make_server(config_path=config_path)
    write_started = asyncio.Event()
    release_write = threading.Event()
    loop = asyncio.get_running_loop()
    write_config = cfgmod._write_config

    def wait_on_nickname_write(path: Path, data: dict[str, Any]) -> None:
        if data.get("display_names") and data["keyboard_popup_mode"] == "smart":
            loop.call_soon_threadsafe(write_started.set)
            assert release_write.wait(5)
        write_config(path, data)

    monkeypatch.setattr(cfgmod, "_write_config", wait_on_nickname_write)
    async with await session(srv) as ws:
        await ws.send(json.dumps({"type": "rename_display", "id": TV.id, "name": "TV"}))
        desktop_write: asyncio.Task[None] | None = None
        try:
            await asyncio.wait_for(write_started.wait(), 5)
            desktop_write = asyncio.create_task(asyncio.to_thread(
                cfgmod.update_config_file, config_path, {"keyboard_popup_mode": "manual"}))
            await ws.send(json.dumps({"type": "ping", "ts": 7}))
            assert json.loads(await asyncio.wait_for(ws.recv(), 5)) == {"type": "pong", "ts": 7}
        finally:
            release_write.set()
            if desktop_write is not None:
                await desktop_write
        reply = json.loads(await asyncio.wait_for(ws.recv(), 5))
        assert reply["result"] == "ok"
    saved = cfgmod.load_config(config_path)
    assert saved.keyboard_popup_mode == "manual" and saved.display_names == {"mock:tv": "TV"}


async def test_jump_lock_flick_and_disconnect_unlocks(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    inp.cursor = (100, 100)
    async with await session(srv) as ws:
        reply = await ask(ws, type="focus_display", id="mock-tv", lock=False, jump=True)
        assert reply["result"] == "ok" and inp.cursor == (4480, 1080)
        assert ("warp", 4480, 1080) in inp.events and reply["displays"][2]["cursor"] is True

        reply = await ask(ws, type="focus_display", id="mock-tv", lock=True, jump=False)
        assert reply["locked"] == "mock-tv" and inp.lock == (2560, 0, 6400, 2160)
        assert inp.events.count(("warp", 4480, 1080)) == 1  # already there: no second jump

        for _ in range(20):  # big flicks to the left
            await ws.send(json.dumps({"type": "move", "dx": -80.0, "dy": 0.0, "dt": 8}))
        await ws.send(json.dumps({"type": "ping", "ts": 1}))
        while json.loads(await ws.recv())["type"] != "pong":
            pass
        assert inp.cursor[0] == 2560  # stopped at the TV's left edge
    for _ in range(100):
        if srv.active is None:
            break
        await asyncio.sleep(0.02)
    assert inp.lock is None and srv.locked_display is None


@pytest.mark.parametrize(("target", "lock", "expected"), [
    ("gone", False, "not_found"), ("mock-main", False, "failed"), ("mock-main", True, "failed"),
])
async def test_failed_jump_keeps_valid_lock(
    make_server: ServerFactory, monkeypatch: pytest.MonkeyPatch, target: str, lock: bool, expected: str,
) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with await session(srv) as ws:
        await ask(ws, type="focus_display", id=TV.id, lock=True)
        monkeypatch.setattr(inp, "warp_cursor", lambda *_: False)
        reply = await ask(ws, type="focus_display", id=target, lock=lock)
        assert (reply["result"], reply["locked"], inp.lock) == (expected, TV.id, display_rect(TV))
        assert inp.cursor == display_center(TV)


async def test_lock_from_another_display_jumps_first(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    inp.cursor = (-100, 100)
    async with await session(srv) as ws:
        reply = await ask(ws, type="focus_display", id="mock-tv", lock=True, jump=False)
        assert reply["locked"] == "mock-tv" and inp.cursor == (4480, 1080)
        reply = await ask(ws, type="focus_display", id=None, lock=False)
        assert reply["locked"] is None and reply["result"] == "ok" and inp.lock is None
        reply = await ask(ws, type="focus_display", id="gone", lock=True)
        assert reply["result"] == "not_found" and reply["locked"] is None


async def test_lock_survives_moves_but_not_a_new_session(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    a = await session(srv)
    await ask(a, type="focus_display", id="mock-main", lock=True)
    assert srv.locked_display == "mock-main"
    async with await session(srv) as b:  # takeover (4002) ends a's session
        reply = await ask(b, type="get_displays")
        assert reply["locked"] is None and inp.lock is None
    await a.close()


async def test_locked_display_that_disappears_is_unlocked(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await ask(ws, type="focus_display", id="mock-tv", lock=True)
        provider.displays = [LEFT, MAIN]  # TV switched off / unplugged
        reply = await ask(ws, type="get_displays")
        assert reply["locked"] is None and mock(srv).lock is None


async def test_no_provider_and_failing_provider(make_server: ServerFactory) -> None:
    srv = await make_server(None)
    async with await session(srv) as ws:
        assert await ask(ws, type="get_displays") == {
            "type": "displays", "available": False, "displays": [], "locked": None,
            "result": None}
        reply = await ask(ws, type="focus_display", id="x", lock=True)
        assert reply["result"] == "unavailable"

    class Broken:
        def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
            raise OSError("driver hiccup")

    srv2 = await make_server(Broken())
    async with await session(srv2) as ws:
        reply = await ask(ws, type="focus_display", id="x")
        assert reply["available"] is False and reply["result"] == "failed"
        reply = await ask(ws, type="focus_display", id=None, lock=True)  # bad payload
        assert reply["type"] == "error" and reply["code"] == "INVALID_PAYLOAD"
        await ws.send(json.dumps({"type": "ping", "ts": 7}))
        assert json.loads(await ws.recv()) == {"type": "pong", "ts": 7}  # still alive


def test_build_display_provider_dry_run_is_mock() -> None:
    assert isinstance(build_display_provider(ServerConfig(dry_run=True)), MockDisplayController)


# ---- CCD / monitor structs + assembly -----------------------------------------------------

@pytest.mark.parametrize("struct,size", list(wd.EXPECTED_SIZES.items()),
                         ids=lambda v: getattr(v, "__name__", str(v)))
def test_ccd_struct_sizes_x64(struct: type, size: int) -> None:
    assert ctypes.sizeof(struct) == size


def test_ccd_field_offsets() -> None:
    assert wd.DISPLAYCONFIG_PATH_INFO.targetInfo.offset == 20
    assert wd.DISPLAYCONFIG_PATH_TARGET_INFO.refreshRate.offset == 28
    assert wd.DISPLAYCONFIG_MODE_INFO.u.offset == 16
    assert wd.DISPLAYCONFIG_TARGET_DEVICE_NAME.monitorFriendlyDeviceName.offset == 36
    assert wd.DISPLAYCONFIG_TARGET_DEVICE_NAME.monitorDevicePath.offset == 164
    assert wd.MONITORINFOEXW.szDevice.offset == 40


def test_string_luid_and_refresh_helpers() -> None:
    arr = (ctypes.c_uint16 * 8)(*[ord(c) for c in "TCL TV"], 0, 0x41)
    assert wd.wstr(arr) == "TCL TV"
    assert wd.luid_value(wd.LUID(0x1234, 1)) == (1 << 32) | 0x1234
    assert wd.luid_value(wd.LUID(5, -1)) == 0xFFFFFFFF00000005
    assert wd.refresh_hz(wd.DISPLAYCONFIG_RATIONAL(60000, 1001)) == 59.94
    assert wd.refresh_hz(wd.DISPLAYCONFIG_RATIONAL(0, 0)) is None


def test_stable_key_prefers_device_path_then_valid_edid() -> None:
    pkt = wd.DISPLAYCONFIG_TARGET_DEVICE_NAME()
    pkt.edidManufactureId = 0x4C2D
    pkt.edidProductCodeId = 0x1234
    assert wd.monitor_key(pkt) is None  # only valid when CCD sets the flag
    pkt.flags = wd.DISPLAYCONFIG_EDID_IDS_VALID
    assert wd.monitor_key(pkt) == "edid:4c2d:1234:0"
    pkt.connectorInstance = 2
    assert wd.monitor_key(pkt) == "edid:4c2d:1234:2"
    path = r"\\?\DISPLAY#SAM1234#UID4352"
    pkt.monitorDevicePath[:len(path)] = list(map(ord, path))
    assert wd.monitor_key(pkt) == path


def test_build_displays_joins_by_gdi_name() -> None:
    monitors = [
        wd.MonitorRecord(r"\\.\DISPLAY3", (2560, 0, 6400, 2160), False, 2.0),
        wd.MonitorRecord(r"\\.\DISPLAY1", (0, 0, 2560, 1440), True, 1.25),
        wd.MonitorRecord(r"\\.\DISPLAY2", (-2560, 0, 0, 1440), False, 1.0),
        wd.MonitorRecord(r"\\.\DISPLAY7", (0, 1440, 1920, 2520), False, 1.0),  # no CCD path
    ]
    paths = [
        wd.PathRecord(0x1A2, 0x1100, r"\\.\DISPLAY1", "DELL U2720Q", 60.0, "port-1"),
        wd.PathRecord(0x1A2, 0x1101, r"\\.\display2", "DELL U2720Q", 59.95, "port-2"),
        wd.PathRecord(0x1A2, 0x1102, r"\\.\DISPLAY3", "TCL TV", 60.0),
        wd.PathRecord(0x1A2, 0x1103, r"\\.\DISPLAY9", "Ghost", None),  # no desktop: skipped
    ]
    out = wd.build_displays(paths, monitors)
    assert [(d.id, d.name) for d in out] == [
        ("1a2-1101", "DELL U2720Q"), ("1a2-1100", "DELL U2720Q 2"),
        (r"\\.\DISPLAY7", "Display 7"), ("1a2-1102", "TCL TV"),
    ]
    tv = out[-1]
    assert (tv.x, tv.y, tv.width, tv.height, tv.scale, tv.primary) == (2560, 0, 3840, 2160, 2.0, False)
    assert out[1].primary is True
    assert [d.stable_key for d in out] == ["port-2", "port-1", None, None]
    assert [d.can_rename for d in out] == [True, True, False, False]


def test_ambiguous_edid_keys_cannot_be_renamed() -> None:
    paths = [
        wd.PathRecord(1, 1, "DISPLAY1", "DELL U2720Q", stable_key="edid:1234:abcd:0"),
        wd.PathRecord(2, 1, "DISPLAY2", "DELL U2720Q", stable_key="edid:1234:abcd:0"),
    ]
    monitors = [
        wd.MonitorRecord("DISPLAY1", (0, 0, 1920, 1080)),
        wd.MonitorRecord("DISPLAY2", (1920, 0, 3840, 1080)),
    ]
    assert all(not d.can_rename and d.stable_key is None for d in wd.build_displays(paths, monitors))


def test_empty_friendly_name_falls_back_to_number() -> None:
    out = wd.build_displays([wd.PathRecord(1, 2, r"\\.\DISPLAY4", "  ")],
                            [wd.MonitorRecord(r"\\.\DISPLAY4", (0, 0, 1920, 1080), True)])
    assert out[0].name == "Display 4" and out[0].id == "1-2"


def test_provider_falls_back_to_monitors_when_ccd_fails() -> None:
    class Provider(wd.Win32DisplayProvider):
        def monitors(self) -> list[wd.MonitorRecord]:
            return [wd.MonitorRecord(r"\\.\DISPLAY1", (0, 0, 1920, 1080), True)]

        def paths(self) -> list[wd.PathRecord]:
            raise OSError("QueryDisplayConfig failed (5)")

    out = Provider(user32=object()).list_displays()
    assert [(d.id, d.name, d.primary) for d in out] == [(r"\\.\DISPLAY1", "Display 1", True)]
    assert out[0].can_rename is False and out[0].stable_key is None


# ---- slow monitors, changing layouts -------------------------------------------------

class ChangingDesk(MockDisplayController):
    def __init__(self) -> None:
        super().__init__()
        self.desk = list(MOCK_DISPLAYS)
        self.lists = 0

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
        self.lists += 1
        return list(self.desk)


async def test_slow_monitor_keeps_the_display_list(make_server: ServerFactory,
                                                   monkeypatch: pytest.MonkeyPatch) -> None:
    release = threading.Event()
    panel_calls: list[str] = []

    class SlowPanel(MockDisplayController):
        def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
            if refresh_brightness:
                panel_calls.append("read")
                release.wait(10)
            return super().list_displays(refresh_brightness=refresh_brightness)

        def set_brightness(self, display_id: str, value: int) -> list[DisplayInfo]:
            panel_calls.append("write")
            return super().set_brightness(display_id, value)

    monkeypatch.setattr(server_mod, "DISPLAY_QUERY_TIMEOUT_S", 0.2)
    srv = await make_server(SlowPanel())
    try:
        async with await session(srv) as ws:
            await ask(ws, type="focus_display", id="mock-tv", lock=True)
            for _ in range(5):  # one stuck monitor never uses up more than one thread
                reply = await ask(ws, type="get_displays")
                assert reply["available"] is True and len(reply["displays"]) == 3
                assert reply["locked"] == "mock-tv" and reply["result"] is None
            reply = await ask(ws, type="set_brightness", id="mock-main", brightness=10)
            assert reply["available"] is True and reply["result"] == "failed"
            assert panel_calls == ["read"]
            release.set()
            await asyncio.sleep(0.05)
            reply = await ask(ws, type="set_brightness", id="mock-main", brightness=10)
            assert reply["result"] is None and panel_calls == ["read", "write"]
    finally:
        release.set()


async def test_failing_list_still_reports_the_lock(make_server: ServerFactory) -> None:
    desk = ChangingDesk()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await ask(ws, type="focus_display", id="mock-tv", lock=True)
        desk.desk = None  # type: ignore[assignment]
        reply = await ask(ws, type="get_displays")
        assert reply["available"] is False and reply["locked"] == "mock-tv"


async def test_lock_follows_and_ends_with_its_display(make_server: ServerFactory,
                                                      monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(server_mod, "LOCK_CHECK_S", 0.05)
    desk = ChangingDesk()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await ask(ws, type="get_displays")
        before = desk.lists
        await asyncio.sleep(0.15)
        assert desk.lists == before  # no lock: nothing is checked
        await ask(ws, type="focus_display", id="mock-tv", lock=True)
        watcher = srv.in_control.lock_task
        assert watcher is not None
        warps = [e for e in mock(srv).events if e[0] == "warp"]

        async def pushed() -> dict[str, Any]:
            reply = json.loads(await asyncio.wait_for(ws.recv(), 5))
            assert reply["type"] == "displays" and reply["result"] is None
            return reply

        desk.desk = [replace(d, width=1920, height=1080) if d.id == "mock-tv" else d
                     for d in desk.desk]
        assert (await pushed())["locked"] == "mock-tv"
        tv = next(d for d in desk.desk if d.id == "mock-tv")
        assert mock(srv).lock == (tv.x, tv.y, tv.x + 1920, tv.y + 1080)
        assert [e for e in mock(srv).events if e[0] == "warp"] == warps  # the cursor isn't moved
        desk.desk = [d for d in desk.desk if d.id != "mock-tv"]
        assert (await pushed())["locked"] is None
        assert mock(srv).lock is None and srv.in_control.lock_task is None
        await asyncio.wait_for(watcher, 1)

        await ask(ws, type="focus_display", id="mock-main", lock=True)
        watcher = srv.in_control.lock_task
        assert watcher is not None
    with pytest.raises(asyncio.CancelledError):  # disconnected
        await asyncio.wait_for(watcher, 5)
    assert srv.in_control is None and mock(srv).lock is None


async def test_flood_of_requests_is_bounded(make_server: ServerFactory) -> None:
    release = threading.Event()

    class Stuck(MockDisplayController):
        def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
            release.wait(10)
            return super().list_displays(refresh_brightness=refresh_brightness)

    srv = await make_server(Stuck())
    try:
        async with await session(srv) as ws:
            for _ in range(100):
                await ws.send('{"type":"get_displays"}')
            await ws.send('{"type":"click","button":"left"}')
            await ws.send('{"type":"ping","ts":1}')
            refused = 0
            while (reply := json.loads(await asyncio.wait_for(ws.recv(), 2)))["type"] != "pong":
                assert reply["type"] == "error"
                refused += 1
            assert refused == 100 - server_mod.MAX_BACKGROUND
            assert srv.in_control.waiting <= server_mod.MAX_BACKGROUND
            assert ("click", "left", 1) in mock(srv).events
    finally:
        release.set()


async def test_old_display_names_are_looked_up_again(make_server: ServerFactory,
                                                     monkeypatch: pytest.MonkeyPatch) -> None:
    desk = ChangingDesk()
    srv = await make_server(desk)
    tv = desk.desk[2]
    playing = MediaSession("chrome.exe", "Chrome", "Video", "", "playing",
                           monitor_rect=display_rect(tv), monitor_center=display_center(tv))
    state = MediaStateMessage(True, (playing,))

    async def name() -> str | None:
        return (await srv._with_display_names(state.sessions))[0].display_name

    assert await name() == tv.name
    desk.desk[2] = replace(tv, id="other", name="Projector")  # same place, another screen
    assert await name() == tv.name and desk.lists == 1
    monkeypatch.setattr(server_mod, "DISPLAY_LABEL_MAX_AGE_S", 0.0)
    assert await name() == "Projector"


async def test_media_label_read_is_shared_and_cannot_replace_newer_listing(make_server: ServerFactory) -> None:
    started, release = threading.Event(), threading.Event()

    class SlowDesk(ChangingDesk):
        def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
            assert not refresh_brightness
            result = super().list_displays(refresh_brightness=False)
            started.set()
            release.wait(5)
            return result

    desk = SlowDesk()
    srv = await make_server(desk)
    item = MediaSession("vlc", "VLC", monitor_rect=display_rect(TV))
    reads = [asyncio.create_task(srv._with_display_names((item,))) for _ in range(8)]
    try:
        assert await asyncio.to_thread(started.wait, 2)
        reads[0].cancel()
        with pytest.raises(asyncio.CancelledError):
            await reads[0]
        srv._update_display_label_cache([replace(TV, name="New screen")])
    finally:
        release.set()
    replies = await asyncio.gather(*reads[1:])
    assert desk.lists == 1
    assert all(items[0].display_name == "New screen" for items in replies)


async def test_timed_out_label_read_holds_only_one_worker(make_server: ServerFactory,
                                                         monkeypatch: pytest.MonkeyPatch) -> None:
    release = threading.Event()

    class HungDesk(ChangingDesk):
        def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
            result = super().list_displays(refresh_brightness=refresh_brightness)
            if not refresh_brightness:
                release.wait(5)
            return result

    desk = HungDesk()
    srv = await make_server(desk)
    monkeypatch.setattr(server_mod, "DISPLAY_QUERY_TIMEOUT_S", 0.1)
    item = MediaSession("vlc", "VLC", monitor_rect=display_rect(TV))
    try:
        for _ in range(5):
            assert await srv._with_display_names((item,)) == (item,)
        assert desk.lists == 1
        # An explicit display request still gets a worker.
        assert await srv._display_call(desk.list_displays) == desk.desk
    finally:
        release.set()
    assert srv._label_refresh is not None
    await srv._label_refresh
    desk.desk[2] = replace(TV, name="After timeout")
    assert (await srv._with_display_names((item,)))[0].display_name == "After timeout"
