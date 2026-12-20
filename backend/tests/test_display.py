"""M5.2 multi-monitor: protocol, geometry, cursor jump/lock (mock + fake Win32), server, CCD structs."""
from __future__ import annotations

import asyncio
import ctypes
import json
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection, connect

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
    ProtocolError,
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
                FocusDisplayMessage(None, lock=False, jump=False)):
        assert parse_client_message(serialize_client_message(msg)) == msg


def test_displays_message_wire_format() -> None:
    msg = DisplaysMessage(True, (DisplayInfo("1a2-4", "TCL TV", 2560, 0, 3840, 2160, 2.0,
                                             59.9401, False, True),), "1a2-4", "ok")
    data = json.loads(serialize_server_message(msg))
    assert data == {
        "type": "displays", "available": True, "locked": "1a2-4", "result": "ok",
        "displays": [{"id": "1a2-4", "name": "TCL TV", "x": 2560, "y": 0, "width": 3840,
                      "height": 2160, "scale": 2.0, "refresh_hz": 59.94, "primary": False,
                      "cursor": True}],
    }
    back = parse_server_message(serialize_server_message(msg))
    assert isinstance(back, DisplaysMessage) and back.locked == "1a2-4"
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

    async def factory(displays: Any = "mock") -> PcRemoteServer:
        cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=False, pin="1234")
        provider = MockDisplayController() if displays == "mock" else displays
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


async def test_get_displays_lists_and_marks_cursor(make_server: ServerFactory) -> None:
    srv = await make_server()
    mock(srv).cursor = (3000, 100)
    async with await session(srv) as ws:
        reply = await ask(ws, type="get_displays")
    assert reply["available"] is True and reply["result"] is None and reply["locked"] is None
    assert [d["name"] for d in reply["displays"]] == ["DELL U2719D", "LG 27GL850", "TCL TV"]
    assert [d["cursor"] for d in reply["displays"]] == [False, False, True]
    assert reply["displays"][2]["scale"] == 2.0 and reply["displays"][1]["primary"] is True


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
        def list_displays(self) -> list[DisplayInfo]:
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


def test_build_displays_joins_by_gdi_name() -> None:
    monitors = [
        wd.MonitorRecord(r"\\.\DISPLAY3", (2560, 0, 6400, 2160), False, 2.0),
        wd.MonitorRecord(r"\\.\DISPLAY1", (0, 0, 2560, 1440), True, 1.25),
        wd.MonitorRecord(r"\\.\DISPLAY2", (-2560, 0, 0, 1440), False, 1.0),
        wd.MonitorRecord(r"\\.\DISPLAY7", (0, 1440, 1920, 2520), False, 1.0),  # no CCD path
    ]
    paths = [
        wd.PathRecord(0x1A2, 0x1100, r"\\.\DISPLAY1", "DELL U2720Q", 60.0),
        wd.PathRecord(0x1A2, 0x1101, r"\\.\display2", "DELL U2720Q", 59.95),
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
