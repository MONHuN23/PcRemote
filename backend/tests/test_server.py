"""End-to-end tests: real websockets clients against PcRemoteServer + LoggingMockInputController."""
from __future__ import annotations

import asyncio
import json
import socket
import threading
import time
from collections.abc import AsyncIterator, Awaitable, Callable
from dataclasses import replace
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection, connect
from websockets.exceptions import ConnectionClosed, InvalidStatus

from pcremote import server as server_mod
from pcremote.auth_throttle import AuthThrottle
from pcremote.ballistics import PointerBallistics
from pcremote.config import ServerConfig
from pcremote.focus import UIA_DOCUMENT, UIA_EDIT, FocusInfo
from pcremote.input_backend import LoggingMockInputController
from pcremote.server import PcRemoteServer, set_tcp_nodelay

PIN = "4829"


class CountingBallistics(PointerBallistics):
    def __init__(self) -> None:
        self.resets = 0
        super().__init__()

    def reset(self) -> None:
        self.resets = getattr(self, "resets", 0) + 1
        super().reset()


ServerFactory = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def make_server() -> AsyncIterator[ServerFactory]:
    servers: list[PcRemoteServer] = []

    async def factory(*, auth: bool = True, **kw: Any) -> PcRemoteServer:
        cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=auth, pin=PIN)
        kw.setdefault("auth_fail_delay", 0.01)
        srv = PcRemoteServer(cfg, LoggingMockInputController(), CountingBallistics(),
                             hostname="TEST-PC", **kw)
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


def mock(srv: PcRemoteServer) -> LoggingMockInputController:
    assert isinstance(srv.input, LoggingMockInputController)
    return srv.input


def ws_connect(srv: PcRemoteServer, **kw: Any) -> Any:
    return connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5, **kw)


async def recv_json(ws: ClientConnection) -> dict[str, Any]:
    return json.loads(await asyncio.wait_for(ws.recv(), 5))


async def send_json(ws: ClientConnection, **msg: Any) -> None:
    await ws.send(json.dumps(msg))


async def login(ws: ClientConnection, pin: str = PIN) -> dict[str, Any]:
    hello = await recv_json(ws)
    assert hello["type"] == "hello"
    if hello["auth_required"]:
        await send_json(ws, type="auth", pin=pin, client_name="Pixel 9")
    ok = await recv_json(ws)
    assert ok["type"] == "auth_ok"
    return ok


async def sync(ws: ClientConnection, ts: int = 1) -> None:
    """Round-trip a ping: every earlier frame has been dispatched once the pong arrives."""
    await send_json(ws, type="ping", ts=ts)
    assert await recv_json(ws) == {"type": "pong", "ts": ts}


async def wait_closed(ws: ClientConnection) -> ConnectionClosed:
    with pytest.raises(ConnectionClosed) as info:
        while True:
            await asyncio.wait_for(ws.recv(), 5)
    return info.value


async def test_context_query_and_shortcut_only_reach_the_same_foreground(make_server: ServerFactory) -> None:
    srv = await make_server()
    front = (123, 10, 20, 30)
    srv.browser_probe = lambda: front
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="media_session", action="query")
        assert "browser_ref" not in await recv_json(ws)
        await send_json(ws, type="media_session", action="query", browser=True)
        ref = (await recv_json(ws))["browser_ref"]
        assert len(ref) == 16
        await send_json(ws, type="browser_action", action="address", browser_ref=ref)
        for _ in range(50):
            if ("key", "l", ("ctrl",)) in mock(srv).events:
                break
            await asyncio.sleep(.01)
        front = (234, 10, 20, 30)  # second window in the same process, on another screen
        await send_json(ws, type="browser_action", action="close_tab", browser_ref=ref)
        assert (await recv_json(ws))["code"] == "BROWSER_UNAVAILABLE"
        assert [e for e in mock(srv).events if e[0] == "key"] == [("key", "l", ("ctrl",))]


async def http_get(port: int, path: str, extra: str = "") -> tuple[str, dict[str, str], str]:
    reader, writer = await asyncio.open_connection("127.0.0.1", port)
    writer.write(f"GET {path} HTTP/1.1\r\nHost: 127.0.0.1\r\n{extra}\r\n".encode())
    await writer.drain()
    raw = (await asyncio.wait_for(reader.read(), 5)).decode()
    writer.close()
    head, _, body = raw.partition("\r\n\r\n")
    status, *lines = head.split("\r\n")
    headers = {k.lower(): v.strip() for k, v in (ln.split(":", 1) for ln in lines)}
    return status, headers, body


# ---- HTTP layer --------------------------------------------------------------

async def test_health_returns_json(make_server: ServerFactory) -> None:
    srv = await make_server()
    status, headers, body = await http_get(srv.port, "/health")
    assert status.startswith("HTTP/1.1 200")
    assert headers["content-type"] == "application/json"
    assert json.loads(body) == {"status": "ok", "app": "pcremote", "version": 1,
                                "hostname": "TEST-PC"}


async def test_origin_header_rejected_403(make_server: ServerFactory) -> None:
    srv = await make_server()
    with pytest.raises(InvalidStatus) as info:
        async with ws_connect(srv, origin="http://evil.example"):
            pass
    assert info.value.response.status_code == 403
    status, _, _ = await http_get(srv.port, "/health", "Origin: http://evil.example\r\n")
    assert status.startswith("HTTP/1.1 403")
    assert mock(srv).events == []


async def test_unknown_path_404(make_server: ServerFactory) -> None:
    srv = await make_server()
    status, _, _ = await http_get(srv.port, "/nope")
    assert status.startswith("HTTP/1.1 404")


# ---- TCP_NODELAY ---------------------------------------------------------------

async def test_tcp_nodelay_on_server_socket(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await login(ws)
        assert srv.active is not None
        sock = srv.active.transport.get_extra_info("socket")
        assert sock.getsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY) != 0


def test_set_tcp_nodelay_calls_setsockopt() -> None:
    calls: list[tuple[int, ...]] = []

    class FakeSock:
        def setsockopt(self, *args: int) -> None:
            calls.append(args)

    class FakeTransport:
        def get_extra_info(self, name: str) -> Any:
            return FakeSock() if name == "socket" else None

    class FakeConn:
        transport = FakeTransport()

    assert set_tcp_nodelay(FakeConn()) is True
    assert calls == [(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)]


# ---- auth state machine ------------------------------------------------------

async def test_valid_pin_flow(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        hello = await recv_json(ws)
        assert hello == {"type": "hello", "version": 1, "hostname": "TEST-PC",
                         "auth_required": True}
        await send_json(ws, type="auth", pin=PIN, client_name="Pixel 9")
        ok = await recv_json(ws)
        assert ok["type"] == "auth_ok"
        assert len(ok["session_id"]) == 8
        await send_json(ws, type="move", dx=5.0, dy=0.0, dt=8)
        await sync(ws)
        assert mock(srv).events and mock(srv).events[0][0] == "move"


async def test_no_pin_flow_sends_auth_ok_immediately(make_server: ServerFactory) -> None:
    srv = await make_server(auth=False)
    async with ws_connect(srv) as ws:
        hello = await recv_json(ws)
        assert hello["auth_required"] is False
        assert (await recv_json(ws))["type"] == "auth_ok"
        await send_json(ws, type="click", button="left")
        await sync(ws)
        assert mock(srv).events == [("click", "left", 1)]


async def test_wrong_pin_closes_4001_after_three_attempts(make_server: ServerFactory) -> None:
    srv = await make_server(auth_fail_delay=0.05)
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        loop = asyncio.get_running_loop()
        for _ in range(3):
            t0 = loop.time()
            await send_json(ws, type="auth", pin="0000")
            err = await recv_json(ws)
            assert err["type"] == "error" and err["code"] == "AUTH_FAILED"
        closed = await wait_closed(ws)
        # asyncio may wake a timer one clock tick early (about 16 ms on Windows).
        tick = time.get_clock_info("monotonic").resolution
        assert loop.time() - t0 >= 0.05 - tick  # delay applied before the close
        assert closed.rcvd is not None and closed.rcvd.code == 4001
    assert srv.active is None


async def test_correct_pin_after_one_wrong_attempt(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        await send_json(ws, type="auth", pin="1111")
        assert (await recv_json(ws))["code"] == "AUTH_FAILED"
        await send_json(ws, type="auth", pin=PIN)
        assert (await recv_json(ws))["type"] == "auth_ok"


async def test_auth_timeout_closes_4001(make_server: ServerFactory) -> None:
    srv = await make_server(auth_timeout=0.2)
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        err = await recv_json(ws)
        assert err["code"] == "AUTH_FAILED"
        closed = await wait_closed(ws)
        assert closed.rcvd is not None and closed.rcvd.code == 4001


async def test_unauthenticated_move_rejected(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        await send_json(ws, type="move", dx=3.0, dy=1.0, dt=8)
        err = await recv_json(ws)
        assert err["type"] == "error" and err["code"] == "UNAUTHORIZED"
        await send_json(ws, type="ping", ts=5)
        assert (await recv_json(ws))["code"] == "UNAUTHORIZED"
        await ws.send("{not json")
        assert (await recv_json(ws))["code"] == "INVALID_JSON"
        await send_json(ws, type="auth", pin=PIN)  # still allowed to authenticate
        assert (await recv_json(ws))["type"] == "auth_ok"
    assert mock(srv).events == []


def test_auth_enabled_without_pin_refused() -> None:
    with pytest.raises(ValueError):
        PcRemoteServer(ServerConfig(auth_enabled=True, pin=""), LoggingMockInputController())


# ---- takeover & cleanup -------------------------------------------------------

async def test_clean_session_takeover(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with ws_connect(srv) as a:
        await login(a)
        await send_json(a, type="mouse_button", button="left", action="down")
        await send_json(a, type="move", dx=4.0, dy=0.0, dt=8)
        await sync(a)
        assert inp.held_buttons == {"left"}
        resets_before = srv.ballistics.resets  # type: ignore[attr-defined]

        async with ws_connect(srv) as b:
            await login(b)
            closed = await wait_closed(a)
            assert closed.rcvd is not None and closed.rcvd.code == 4002
            assert closed.rcvd.reason == "REPLACED_BY_NEW_SESSION"
            assert inp.held_buttons == set()
            assert ("mouse_button", "left", "up") in inp.events
            assert srv.ballistics.resets > resets_before  # type: ignore[attr-defined]

            n = len(inp.events)
            await send_json(b, type="move", dx=-6.0, dy=2.0, dt=8)
            await sync(b)
            assert inp.events[n][0] == "move" and inp.events[n][1] < 0
            assert srv.active is not None
    await asyncio.sleep(0.05)
    assert srv.active is None


async def test_abrupt_disconnect_mid_drag_releases(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    ws = await ws_connect(srv)
    await login(ws)
    await send_json(ws, type="mouse_button", button="left", action="down")
    await send_json(ws, type="move", dx=0.3, dy=0.1, dt=8)
    await sync(ws)
    assert inp.held_buttons == {"left"}
    resets_before = srv.ballistics.resets  # type: ignore[attr-defined]
    ws.transport.abort()  # no close frame: simulates Wi-Fi drop
    for _ in range(100):
        if srv.active is None:
            break
        await asyncio.sleep(0.02)
    assert srv.active is None
    assert inp.held_buttons == set()
    assert inp.events[-1] == ("mouse_button", "left", "up")
    assert srv.ballistics.resets > resets_before  # type: ignore[attr-defined]
    assert srv.ballistics.rem_x == 0.0 and srv.ballistics.rem_y == 0.0


async def test_pending_unauthenticated_client_does_not_end_active_session(
        make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with ws_connect(srv) as a:
        await login(a)
        await send_json(a, type="mouse_button", button="left", action="down")
        await sync(a)
        async with ws_connect(srv) as b:
            await recv_json(b)  # hello only; never authenticates
        await sync(a, 2)
        assert inp.held_buttons == {"left"}


# ---- dispatch ------------------------------------------------------------------

async def test_locked_strokes_and_edit_commands(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="mouse_button", button="left", action="down")
        for _ in range(3):
            await send_json(ws, type="move", dx=10, dy=0, dt=10)
        await send_json(ws, type="mouse_button", button="left", action="up")
        for key in "cvxz":
            await send_json(ws, type="key", key=key, modifiers=["ctrl"])
        await sync(ws)
        assert mock(srv).events == [
            ("mouse_button", "left", "down"),
            ("move", 140, 0), ("move", 140, 0), ("move", 140, 0),
            ("mouse_button", "left", "up"),
            *(("key", key, ("ctrl",)) for key in "cvxz"),
        ]
        assert not mock(srv).held_buttons


async def test_full_dispatch(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with ws_connect(srv) as ws:
        await login(ws)
        frames: list[dict[str, Any]] = [
            {"type": "move", "dx": 10.0, "dy": 5.0, "dt": 8},
            {"type": "click", "button": "right", "count": 2},
            {"type": "mouse_button", "button": "middle", "action": "down"},
            {"type": "mouse_button", "button": "middle", "action": "up"},
            {"type": "scroll", "dx": 0.0, "dy": -0.35},
            {"type": "text", "text": "sci-fi 🚀"},
            {"type": "key", "key": "t", "modifiers": ["ctrl", "shift"]},
            {"type": "media", "action": "volume_up"},
        ]
        for f in frames:
            await ws.send(json.dumps(f))
        await sync(ws, 1734601234567)
        kinds = [e[0] for e in inp.events]
        assert kinds == ["move", "click", "mouse_button", "mouse_button", "scroll",
                         "text", "key", "media"]
        move = inp.events[0]
        assert move[1] > 0 and move[2] > 0
        assert inp.events[1:] == [
            ("click", "right", 2),
            ("mouse_button", "middle", "down"),
            ("mouse_button", "middle", "up"),
            ("scroll", 0.0, -0.35),
            ("text", "sci-fi 🚀"),
            ("key", "t", ("ctrl", "shift")),
            ("media", "volume_up"),
        ]


async def test_config_scales_move_gain(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="move", dx=10.0, dy=0.0, dt=100)  # dt>=80 resets each time
        await send_json(ws, type="config", sensitivity=2.0)
        await send_json(ws, type="move", dx=10.0, dy=0.0, dt=100)
        await sync(ws)
        assert srv.sensitivity == 2.0
        (_, x1, _), (_, x2, _) = inp.events
        assert x2 == 2 * x1


async def test_malformed_payloads_do_not_disconnect(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await login(ws)
        await ws.send("{oops")
        assert (await recv_json(ws))["code"] == "INVALID_JSON"
        await send_json(ws, type="teleport")
        assert (await recv_json(ws))["code"] == "UNKNOWN_TYPE"
        await send_json(ws, type="key", key="capslock")
        err = await recv_json(ws)
        assert err["code"] == "INVALID_PAYLOAD" and "capslock" in err["message"]
        await send_json(ws, type="config", sensitivity=9.0)
        assert (await recv_json(ws))["code"] == "INVALID_PAYLOAD"
        await sync(ws, 42)  # still connected and authenticated
        assert srv.active is not None


async def test_input_backend_failure_keeps_session(make_server: ServerFactory) -> None:
    srv = await make_server()

    def boom(*_: Any) -> None:
        raise OSError("SendInput blocked")

    mock(srv).send_text = boom  # type: ignore[method-assign,assignment]
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="text", text="hi")
        await sync(ws)
        assert srv.active is not None


async def test_stop_releases_held_buttons(make_server: ServerFactory) -> None:
    srv = await make_server()
    inp = mock(srv)
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="mouse_button", button="right", action="down")
        await sync(ws)
        await srv.stop()
        await wait_closed(ws)
    assert inp.held_buttons == set()


# ---- CLI entry point -----------------------------------------------------------

def test_build_input_backend_dry_run_uses_mock() -> None:
    from pcremote.__main__ import build_input_backend

    cfg = ServerConfig(dry_run=True)
    assert isinstance(build_input_backend(cfg), LoggingMockInputController)


async def test_run_serves_until_cancelled() -> None:
    from pcremote.__main__ import run

    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    inp = LoggingMockInputController()
    cfg = ServerConfig(host="127.0.0.1", ws_port=port, auth_enabled=False,
                       discovery_port=0, dry_run=True)
    ready = asyncio.Event()
    task = asyncio.create_task(run(cfg, inp, on_ready=lambda _: ready.set()))
    await asyncio.wait_for(ready.wait(), 5)
    status, _, _ = await http_get(port, "/health")
    assert status.startswith("HTTP/1.1 200")
    async with connect(f"ws://127.0.0.1:{port}/ws", proxy=None) as ws:
        await login(ws)
        await send_json(ws, type="mouse_button", button="left", action="down")
        await sync(ws)
        task.cancel()  # what asyncio.run does on Ctrl+C
        with pytest.raises(asyncio.CancelledError):
            await task
    assert inp.held_buttons == set()
    with pytest.raises(OSError):
        await http_get(port, "/health")


# ---- text-field focus -> "focus" message ---------------------------------------

FIELD_RECT = (100, 200, 500, 240)  # a web <input>: left, top, right, bottom


class SwitchProbe:
    """Fake FocusProbe: ``text`` says whether a text field is focused right now.

    The field is a Chromium ``<input>`` at ``FIELD_RECT`` (``framework`` changes that).
    Counts queries so tests can assert that ``disabled`` mode makes none.
    """

    def __init__(self, text: bool = True, framework: str = "Chrome") -> None:
        self.text = text
        self.framework = framework
        self.queries = 0
        self.detailed: list[bool] = []

    def query(self, detailed: bool = False) -> FocusInfo:
        self.queries += 1
        self.detailed.append(detailed)
        extra: dict[str, Any] = {}
        if detailed:
            extra = {"rect": FIELD_RECT, "framework_id": self.framework}
        if self.text:
            return FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=False, **extra)
        return FocusInfo(UIA_DOCUMENT, value_pattern=True, value_read_only=True, **extra)

    def close(self) -> None:
        pass


FAST = (0.0, 0.02)
INSIDE, OUTSIDE = (300, 220), (20, 20)  # click into the field / on a far-away button
OPEN = {"type": "focus", "text_input": True, "intent": "open"}
HINT = {"type": "focus", "text_input": True, "intent": "hint"}
GONE = {"type": "focus", "text_input": False}


async def test_click_into_text_field_sends_focus(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    mock(srv).cursor = INSIDE
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == OPEN
        probe.text = False
        await send_json(ws, type="key", key="escape")
        assert await recv_json(ws) == GONE
        await send_json(ws, type="mouse_button", button="left", action="down")
        probe.text = True
        await send_json(ws, type="mouse_button", button="left", action="up")
        assert await recv_json(ws) == OPEN
        # moves, scrolls and typed text never trigger a focus check
        await send_json(ws, type="move", dx=1.0, dy=1.0, dt=8)
        await send_json(ws, type="scroll", dx=0.0, dy=1.0)
        await send_json(ws, type="text", text="hi")
        await asyncio.sleep(0.1)
        await sync(ws)  # the next frame is the pong, not a focus message
    assert True in probe.detailed  # clicks in smart mode read the field's rectangle


async def test_script_focus_after_button_click_is_only_a_hint(make_server: ServerFactory) -> None:
    """ChatGPT in Brave: the sidebar button focuses the prompt box far away from the click."""
    probe = SwitchProbe(False)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    mock(srv).cursor = OUTSIDE
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == GONE
        probe.text = True  # the page script moves focus into the prompt box
        await send_json(ws, type="click", button="left")  # hamburger again (close)
        assert await recv_json(ws) == HINT
        mock(srv).cursor = INSIDE  # now the user really clicks into the box
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == OPEN


async def test_native_edit_click_opens_even_outside_rect(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True, framework="Win32")
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    mock(srv).cursor = OUTSIDE
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == OPEN


async def test_address_bar_shortcuts_open_keyboard(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="key", key="tab")  # plain key: focus moved, no intent to type
        assert await recv_json(ws) == HINT
        await send_json(ws, type="key", key="l", modifiers=["ctrl"])
        assert await recv_json(ws) == OPEN
        await send_json(ws, type="key", key="t", modifiers=["ctrl"])  # re-asserted
        assert await recv_json(ws) == OPEN
        await send_json(ws, type="key", key="w", modifiers=["ctrl"])  # not an address-bar shortcut
        await asyncio.sleep(0.1)
        await sync(ws)
    assert not any(probe.detailed)  # key triggers never read rectangles


async def test_phone_mode_manual_and_disabled(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    mock(srv).cursor = INSIDE
    async with ws_connect(srv) as ws:
        await login(ws)
        assert srv.keyboard_popup_mode == "smart"  # phone hasn't said anything: PC default
        await send_json(ws, type="config", sensitivity=1.0, keyboard_popup_mode="manual")
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == HINT  # manual: badge only, even for a real click
        assert srv.keyboard_popup_mode == "manual"
        assert not any(probe.detailed)

        await send_json(ws, type="config", keyboard_popup_mode="disabled")
        await sync(ws)
        before = probe.queries
        for _ in range(3):
            await send_json(ws, type="click", button="left")
            await send_json(ws, type="key", key="l", modifiers=["ctrl"])
        await asyncio.sleep(0.1)
        await sync(ws)
        assert probe.queries == before  # zero UI Automation calls while disabled
        assert srv.sensitivity == 1.0

        await send_json(ws, type="config", keyboard_popup_mode="smart")
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == OPEN
    # a new session starts from the PC's setting again
    async with ws_connect(srv) as ws2:
        await login(ws2)
        assert srv.client_popup_mode is None and srv.keyboard_popup_mode == "smart"


async def test_pc_mode_is_the_ceiling(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    srv.config.keyboard_popup_mode = "manual"
    mock(srv).cursor = INSIDE
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="config", keyboard_popup_mode="smart")
        await send_json(ws, type="click", button="left")
        assert await recv_json(ws) == HINT


async def test_bad_popup_mode_is_rejected(make_server: ServerFactory) -> None:
    srv = await make_server(auth=False, focus_probe_factory=SwitchProbe, focus_check_delays=FAST)
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="config", keyboard_popup_mode="always")
        err = await recv_json(ws)
        assert err["type"] == "error" and err["code"] == "INVALID_PAYLOAD"
        assert srv.client_popup_mode is None


async def test_focus_detection_disabled_by_config(make_server: ServerFactory) -> None:
    cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=False, keyboard_popup_mode="disabled")
    created: list[SwitchProbe] = []

    def factory() -> SwitchProbe:
        created.append(SwitchProbe())
        return created[-1]

    srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC",
                         focus_probe_factory=factory, focus_check_delays=FAST)
    await srv.start()
    try:
        async with ws_connect(srv) as ws:
            await login(ws)
            await send_json(ws, type="config", keyboard_popup_mode="smart")  # can't override the PC
            await send_json(ws, type="click", button="left")
            await asyncio.sleep(0.1)
            await sync(ws)
            assert srv.keyboard_popup_mode == "disabled"
            assert created == []  # not even a probe: zero UI Automation
            cfg.keyboard_popup_mode = "smart"  # switched on in the window: applies live
            srv.settings_changed()
            mock(srv).cursor = INSIDE
            await send_json(ws, type="config", keyboard_popup_mode="smart")
            await send_json(ws, type="click", button="left")
            assert await recv_json(ws) == OPEN
    finally:
        await srv.stop()


async def test_new_session_hears_current_focus(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    async with ws_connect(srv) as ws1:
        await login(ws1)
        await send_json(ws1, type="key", key="tab")
        assert await recv_json(ws1) == HINT
        async with ws_connect(srv) as ws2:
            await login(ws2)
            await wait_closed(ws1)  # 4002 takeover
            await send_json(ws2, type="key", key="tab")  # unchanged focus, but new phone
            assert await recv_json(ws2) == HINT


async def test_focus_watcher_stopped_with_server(make_server: ServerFactory) -> None:
    srv = await make_server(focus_probe_factory=SwitchProbe, focus_check_delays=FAST)
    watcher = srv.focus
    assert watcher is not None and watcher._thread is not None
    await srv.stop()
    assert watcher._thread is None


@pytest.mark.parametrize("auth,enabled,provider", [
    (True, False, True), (False, True, True), (True, True, False)
])
async def test_clipboard_denied(make_server: ServerFactory, auth: bool, enabled: bool,
                                provider: bool) -> None:
    from pcremote.clipboard import MemoryClipboard

    fake = MemoryClipboard()
    srv = await make_server(auth=auth, clipboard=fake if provider else None)
    srv.config.clipboard_enabled = enabled
    async with ws_connect(srv) as ws:
        assert "clipboard_text" not in await login(ws)
        srv.config.auth_enabled = srv.config.clipboard_enabled = True
        await send_json(ws, type="clipboard_set", request_id="1", text="sample")
        assert (await recv_json(ws))["result"] == "disabled"
        assert not fake.text and not mock(srv).events


async def test_clipboard_permission_and_roundtrip(make_server: ServerFactory) -> None:
    from pcremote.clipboard import MemoryClipboard

    fake = MemoryClipboard()
    srv = await make_server(clipboard=fake)
    srv.config.clipboard_enabled = True
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        await send_json(ws, type="clipboard_set", request_id="1", text="sample")
        assert (await recv_json(ws))["code"] == "UNAUTHORIZED"
        assert not fake.text
    async with ws_connect(srv) as ws:
        assert (await login(ws))["clipboard_text"] is True
        await send_json(ws, type="clipboard_set", request_id="1", text=" a\r\n🎬\r ")
        assert await recv_json(ws) == dict(type="clipboard_result", request_id="1", result="ok")
        await send_json(ws, type="clipboard_set", request_id="1", text="duplicate")
        assert (await recv_json(ws))["code"] == "INVALID_PAYLOAD"
        await send_json(ws, type="clipboard_get", request_id="2")
        assert await recv_json(ws) == dict(type="clipboard_result", request_id="2",
                                           result="ok", text=" a\n🎬\n ")
        srv.config.clipboard_enabled = False
        await send_json(ws, type="clipboard_get", request_id="3")
        assert (await recv_json(ws))["result"] == "disabled"
        assert not mock(srv).events
        await send_json(ws, type="mouse_button", button="left", action="down")
        for _ in range(3):
            await send_json(ws, type="move", dx=10, dy=0, dt=10)
        await send_json(ws, type="mouse_button", button="left", action="up")
        for key in "cvxz":
            await send_json(ws, type="key", key=key, modifiers=["ctrl"])
        await sync(ws)
        assert mock(srv).events == [
            ("mouse_button", "left", "down"), *[("move", 140, 0)] * 3,
            ("mouse_button", "left", "up"), *(("key", key, ("ctrl",)) for key in "cvxz")
        ]


@pytest.mark.parametrize("timeout", [True, False])
async def test_clipboard_stalled_read(make_server: ServerFactory, timeout: bool) -> None:
    from threading import Event
    from pcremote.clipboard import MemoryClipboard, Allowed

    started, release = Event(), Event()

    class Slow(MemoryClipboard):
        def read(self, allowed: Allowed) -> str:
            started.set()
            release.wait(5)
            return "late"

    fake = Slow()
    srv = await make_server(clipboard=fake)
    srv.config.clipboard_enabled = True
    assert srv.clipboard
    if timeout:
        srv.clipboard.timeout = 0.1
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="clipboard_get", request_id="1")
        try:
            assert await asyncio.to_thread(started.wait, 2)
            await send_json(ws, type="move", dx=10, dy=1, dt=10)
            await sync(ws)
            assert mock(srv).events[0][0] == "move"
            if timeout:
                assert (await recv_json(ws))["result"] == "failed"
            async with ws_connect(srv) as other:
                await login(other)
                await send_json(other, type="clipboard_set", request_id="2", text="blocked")
                assert (await recv_json(other))["result"] == "busy"
                release.set()
                await asyncio.sleep(0.05)
                await sync(other)
                assert not fake.text
        finally:
            release.set()


# ---- unusual input ---------------------------------------------------------------

HUGE = "1" + "0" * 400


async def test_unusual_messages_get_an_error_before_and_after_login(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await recv_json(ws)

        async def check() -> None:
            await ws.send('{"type":"move","dx":%s,"dy":0,"dt":8}' % HUGE)
            assert (await recv_json(ws))["code"] == "INVALID_PAYLOAD"
            await ws.send('{"type":"\\ud800"}')
            assert (await recv_json(ws))["code"] == "UNKNOWN_TYPE"
            await send_json(ws, type="x" * 5000)
            assert len((await recv_json(ws))["message"]) < 200

        await check()
        await send_json(ws, type="auth", pin="\ud800")
        assert (await recv_json(ws))["code"] == "AUTH_FAILED"
        await send_json(ws, type="auth", pin=PIN)
        assert (await recv_json(ws))["type"] == "auth_ok"
        await check()
        await send_json(ws, type="clipboard_future")  # the app looks for the name in the text
        assert "clipboard_future" in (await recv_json(ws))["message"]
        await sync(ws)


async def test_broken_emoji_in_media_title_is_sendable(make_server: ServerFactory) -> None:
    from pcremote.media import DemoMediaProvider, MediaController
    from pcremote.protocol import MediaSession

    class Broken(DemoMediaProvider):
        def sessions(self) -> list[MediaSession]:
            return [replace(s, title="Half \ud83c", artist="Whole \U0001f3ac")
                    for s in super().sessions()]

    srv = await make_server(media=MediaController(Broken))
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="media_session", action="query")
        session = (await recv_json(ws))["sessions"][0]
        assert session["title"] == "Half ?" and session["artist"] == "Whole \U0001f3ac"
        await sync(ws)


# ---- login limits ------------------------------------------------------------------

async def try_pin(srv: PcRemoteServer, pin: str) -> dict[str, Any]:
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        await send_json(ws, type="auth", pin=pin)
        return await recv_json(ws)


async def test_wrong_pins_count_across_connections(make_server: ServerFactory) -> None:
    now = 1000.0
    srv = await make_server(throttle=AuthThrottle(lambda: now))
    for _ in range(3):
        assert (await try_pin(srv, "0000"))["message"] == "Wrong PIN"
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        await send_json(ws, type="auth", pin=PIN)  # right, but still blocked
        err = await recv_json(ws)
        assert err["code"] == "AUTH_FAILED" and "Try again in 30 s" in err["message"]
        closed = await wait_closed(ws)
        assert closed.rcvd is not None and closed.rcvd.code == 4001
    now += 30
    assert (await try_pin(srv, PIN))["type"] == "auth_ok"


async def test_parallel_guesses_are_all_counted(make_server: ServerFactory) -> None:
    srv = await make_server(auth_fail_delay=0.1)
    replies = await asyncio.gather(*(try_pin(srv, "0000") for _ in range(4)))
    assert sum(r["message"] == "Wrong PIN" for r in replies) == 3


async def test_connections_without_login_are_limited(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as phone:
        await login(phone)
        waiting = [await ws_connect(srv) for _ in range(4)]
        for ws in waiting:
            await recv_json(ws)
        async with ws_connect(srv) as extra:
            closed = await wait_closed(extra)
            assert closed.rcvd is not None and closed.rcvd.code == 1013
        await sync(phone)
        for ws in waiting:
            await ws.close()
        for _ in range(100):
            if not srv._pending:
                break
            await asyncio.sleep(0.02)
        assert srv._pending == {} and srv.active is not None


async def test_endless_noise_before_login_is_cut_off(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await recv_json(ws)
        for _ in range(server_mod.MAX_AUTH_NOISE):
            await ws.send("nonsense")
        closed = await wait_closed(ws)
        assert closed.rcvd is not None and closed.rcvd.code == 4001


async def test_foreign_address_is_refused(make_server: ServerFactory,
                                          monkeypatch: pytest.MonkeyPatch) -> None:
    srv = await make_server()
    monkeypatch.setattr(server_mod, "peer_ip", lambda _conn: "8.8.8.8")
    status, _, _ = await http_get(srv.port, "/health")
    assert status.startswith("HTTP/1.1 403")


# ---- changes in the window while a phone is connected ---------------------------------

async def test_new_pin_disconnects_the_phone(make_server: ServerFactory) -> None:
    srv = await make_server()
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="mouse_button", button="left", action="down")
        await sync(ws)
        srv.config.pin = "1357"
        srv.pin_changed()
        assert srv.active is None and mock(srv).held_buttons == set()
        closed = await wait_closed(ws)
        assert closed.rcvd is not None and closed.rcvd.code == 4001
    assert (await try_pin(srv, PIN))["code"] == "AUTH_FAILED"
    assert (await try_pin(srv, "1357"))["type"] == "auth_ok"


async def test_pin_switched_on_disconnects_only_unverified_phones(make_server: ServerFactory) -> None:
    srv = await make_server(auth=False)
    async with ws_connect(srv) as ws:
        await login(ws)
        srv.settings_changed()  # e.g. Auto keyboard: nothing to notice
        await sync(ws)
        srv.config.auth_enabled = True
        srv.settings_changed()
        closed = await wait_closed(ws)
        assert closed.rcvd is not None and closed.rcvd.code == 1001
    async with ws_connect(srv) as ws:
        await login(ws)  # with the PIN this time
        async with ws_connect(srv) as other:
            await login(other)
            await wait_closed(ws)  # taken over
            srv.settings_changed()
            await sync(other)
    async with ws_connect(srv) as ws:
        await login(ws)
        srv.config.auth_enabled = False
        srv.settings_changed()
        srv.config.auth_enabled = True
        srv.settings_changed()
        await sync(ws)


# ---- held buttons and drags --------------------------------------------------------------

async def test_drag_is_released_when_the_phone_stops_answering(
        make_server: ServerFactory, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(server_mod, "HOLD_PING_S", 0.02)
    monkeypatch.setattr(server_mod, "HOLD_PONG_S", 0.2)
    srv = await make_server(auth=False)
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="mouse_button", button="left", action="down")
        await sync(ws)
        await asyncio.sleep(0.5)  # a resting finger: the phone still answers pings
        assert mock(srv).held_buttons == {"left"}
        ws.transport.pause_reading()  # Wi-Fi is gone: no more answers
        for _ in range(100):
            if not mock(srv).held_buttons:
                break
            await asyncio.sleep(0.02)
        assert mock(srv).held_buttons == set()
        assert srv.active is not None  # the connection itself may still recover
        ws.transport.resume_reading()
        await send_json(ws, type="mouse_button", button="right", action="down")
        await sync(ws)
        assert mock(srv).held_buttons == {"right"}
    for _ in range(100):
        if srv.active is None:
            break
        await asyncio.sleep(0.02)
    assert srv.in_control is None and mock(srv).held_buttons == set()


async def test_right_click_and_drag_end_do_not_open_the_keyboard(make_server: ServerFactory) -> None:
    probe = SwitchProbe(True)
    srv = await make_server(focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    mock(srv).cursor = INSIDE

    async def drag(dx: float) -> None:
        await send_json(ws, type="mouse_button", button="left", action="down")
        await send_json(ws, type="move", dx=dx, dy=0, dt=10)
        await send_json(ws, type="mouse_button", button="left", action="up")

    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="click", button="right")
        assert await recv_json(ws) == HINT
        await drag(10)
        await asyncio.sleep(0.1)
        await sync(ws)  # still only the hint
        await drag(0.1)  # the finger is never perfectly still
        mock(srv).cursor = INSIDE
        assert await recv_json(ws) == OPEN


# ---- targeted fullscreen -------------------------------------------------------------

async def test_fullscreen_key_is_not_typed_into_a_text_field(make_server: ServerFactory) -> None:
    from pcremote.media import DemoMediaProvider, MediaController

    class Window:
        activated_on: list[threading.Thread] = []
        focused = False
        page = None

        def is_foreground(self) -> bool:
            return self.focused

        def activate(self) -> bool:
            self.activated_on.append(threading.current_thread())
            self.focused = True
            return True

        def fullscreen_state(self) -> bool:
            return False

    window = Window()
    probe = SwitchProbe(True)
    srv = await make_server(media=MediaController(DemoMediaProvider,
                                                  find_video_window=lambda _s: window),
                            focus_probe_factory=lambda: probe, focus_check_delays=FAST)
    async with ws_connect(srv) as ws:
        await login(ws)

        async def request(action: str) -> str:
            await send_json(ws, type="media_session", action=action, session=session)
            return (await recv_json(ws))["result"]

        await send_json(ws, type="media_session", action="query")
        session = (await recv_json(ws))["sessions"][0]["id"]
        assert await request("toggle_fullscreen") == "fullscreen_failed"
        assert window.activated_on[0] is not threading.current_thread()  # may take a moment
        assert mock(srv).events == []
        assert await request("exit_fullscreen") == "fullscreen_ok"  # Escape is never typed
        probe.text = False
        assert await request("toggle_fullscreen") == "fullscreen_ok"
        srv.config.keyboard_popup_mode = "disabled"
        before, probe.text = probe.queries, True
        assert await request("toggle_fullscreen") == "fullscreen_ok"  # can't know: as before
        assert probe.queries == before
