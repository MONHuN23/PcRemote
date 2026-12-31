"""The remote route (Tailscale, M8.3): who gets in, what ends it, and what it may do.

Real sockets on loopback; the addresses are what each client says in ``X-Test-Route``. Only
these tests read that header: the server itself takes addresses from the socket.
"""
from __future__ import annotations

import asyncio
import json
import urllib.error
import urllib.request
from collections.abc import AsyncIterator, Awaitable, Callable
from pathlib import Path
from typing import Any

import pytest
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed, InvalidStatus

from pcremote import server as server_mod
from pcremote.clipboard import MemoryClipboard
from pcremote.config import ConfigError, ServerConfig, config_from_dict, config_to_dict
from pcremote.display_backend import MockDisplayController
from pcremote.discovery import DiscoveryProtocol
from pcremote.input_backend import LoggingMockInputController
from pcremote.net_policy import client_route
from pcremote.power import MockPower
from pcremote.protocol import SetDisplayConfigMessage
from pcremote.server import PcRemoteServer
from test_server import PIN, login, mock, recv_json, send_json, sync

PHONE, PC = "100.84.0.17", "100.84.0.10"
HOME = "192.168.1.5>192.168.1.2"
AWAY = f"{PHONE}>{PC}"


def allowed(**changes: Any) -> ServerConfig:
    cfg = ServerConfig(host="127.0.0.1", ws_port=0, pin=PIN, remote_enabled=True,
                       remote_phone=PHONE, remote_address=PC)
    for name, value in changes.items():
        setattr(cfg, name, value)
    return cfg


# -- the policy itself -----------------------------------------------------------


@pytest.mark.parametrize("peer,local,route", [
    (PHONE, PC, "remote"),
    (f"::ffff:{PHONE}", f"::ffff:{PC}", "remote"),
    ("100.84.0.18", PC, None),                # another device on the same network
    (PHONE, "100.84.0.11", None),             # not the address the owner saw
    (PHONE, "192.168.1.2", None),             # wrong interface
    ("192.168.1.5", PC, None),
    (PC, PC, None),                           # this PC itself
    ("fd7a:115c:a1e0::1", "fd7a:115c:a1e0::2", None),
    ("fd00::5", "fd7a:115c:a1e0::2", None),
    ("fd7a:115c:a1e0::1", "fd00::2", None),
    ("2002:6454:11::1", "fd00::2", None),     # 6to4 of 100.84.0.17
    ("2001:0:6454:11::1", "fd00::2", None),   # Teredo
    ("8.8.8.8", PC, None),
    ("192.168.1.5", "192.168.1.2", "lan"),
    ("fd00::5", "fd00::2", "lan"),
    ("fe80::5%eth0", "fe80::2%eth0", "lan"),
    ("127.0.0.1", "127.0.0.1", "lan"),
    ("8.8.8.8", "192.168.1.2", None),
    ("192.168.1.5", "?", None),
    ("?", PC, None),
])
def test_route_of_an_address_pair(peer: str, local: str, route: str | None) -> None:
    assert client_route(peer, local, allowed()) == route
    if route == "remote":  # each condition is needed
        for change in ({"remote_enabled": False}, {"auth_enabled": False}, {"pin": ""},
                       {"remote_phone": ""}, {"remote_address": ""}):
            assert client_route(peer, local, allowed(**change)) is None
        assert client_route(peer, local, ServerConfig(pin=PIN)) is None
    elif route == "lan":  # the home network needs none of them
        assert client_route(peer, local, ServerConfig(auth_enabled=False)) == "lan"


def test_config_is_off_by_default_and_checked() -> None:
    assert not ServerConfig().remote_enabled and not config_from_dict({}).remote_enabled
    cfg = allowed(remote_clipboard_enabled=True, ws_port=9876)
    again = config_from_dict(config_to_dict(cfg))
    assert (again.remote_enabled, again.remote_phone, again.remote_address,
            again.remote_clipboard_enabled, again.remote_rename_enabled) == (True, PHONE, PC, True, False)
    for bad in ("192.168.1.5", "100.128.0.1", "100.84.0.017", " 100.84.0.17", f"::ffff:{PHONE}",
                "100.84.0.17%1", "100.84.0.0/16", "phone", 5, None):
        with pytest.raises(ConfigError):
            config_from_dict({"remote_phone": bad})
    with pytest.raises(ConfigError):
        config_from_dict({"remote_enabled": 1})


def test_discovery_never_answers_the_shared_range() -> None:
    sent: list[Any] = []

    class Out:
        def sendto(self, data: bytes, addr: Any) -> None:
            sent.append(addr)

    proto = DiscoveryProtocol(9876, lambda: True, "TEST-PC")
    proto.connection_made(Out())  # type: ignore[arg-type]
    probe = b'{"type":"discover","app":"pcremote","version":1}'
    for ip in (PHONE, f"::ffff:{PHONE}", "fd7a:115c:a1e0::1"):
        proto.datagram_received(probe, (ip, 1))
    assert sent == []
    proto.datagram_received(probe, ("192.168.1.5", 1))
    assert len(sent) == 1


# -- the server --------------------------------------------------------------------

Factory = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def serve(monkeypatch: pytest.MonkeyPatch) -> AsyncIterator[Factory]:
    def side(n: int) -> Callable[[Any], str]:
        return lambda conn: conn.request.headers.get("X-Test-Route", HOME).split(">")[n]

    monkeypatch.setattr(server_mod, "peer_ip", side(0))
    monkeypatch.setattr(server_mod, "local_ip", side(1))
    servers: list[PcRemoteServer] = []

    async def factory(cfg: ServerConfig | None = None, **kw: Any) -> PcRemoteServer:
        srv = PcRemoteServer(cfg or allowed(), LoggingMockInputController(), hostname="TEST-PC",
                             auth_fail_delay=0.01, **kw)
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


def ws(srv: PcRemoteServer, route: str = AWAY, **headers: str) -> Any:
    return connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5,
                   additional_headers={"X-Test-Route": route, **headers})


async def refused(srv: PcRemoteServer, route: str = AWAY, **headers: str) -> bool:
    try:
        async with ws(srv, route, **headers):
            return False
    except InvalidStatus as exc:
        return exc.response.status_code == 403


async def close_code(conn: Any) -> tuple[int | None, str]:
    try:
        while True:
            await asyncio.wait_for(conn.recv(), 5)
    except ConnectionClosed as exc:
        return (exc.rcvd.code, exc.rcvd.reason) if exc.rcvd else (None, "")


async def health(srv: PcRemoteServer, route: str) -> int:
    def get() -> int:
        req = urllib.request.Request(f"http://127.0.0.1:{srv.port}/health",
                                     headers={"X-Test-Route": route})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            with opener.open(req, timeout=5) as response:
                return int(response.status)
        except urllib.error.HTTPError as exc:
            return exc.code

    return await asyncio.to_thread(get)


async def test_the_allowed_phone_controls_the_pc_with_the_pin(serve: Factory) -> None:
    srv = await serve()
    async with ws(srv) as phone:  # an old app: nothing in the exchange is new
        assert set(await login(phone)) == {"type", "session_id"}
        await send_json(phone, type="click", button="left")
        await sync(phone)
        assert ("click", "left", 1) in mock(srv).events
        assert srv.remote
    assert await health(srv, AWAY) == 200


@pytest.mark.parametrize("cfg", [
    ServerConfig(host="127.0.0.1", ws_port=0, pin=PIN),
    allowed(remote_enabled=False), allowed(auth_enabled=False), allowed(remote_phone="100.84.0.18"),
])
async def test_closed_without_every_permission(serve: Factory, cfg: ServerConfig) -> None:
    srv = await serve(cfg)
    assert await refused(srv) and await health(srv, AWAY) == 403
    assert srv.refused_remote == PHONE
    assert await health(srv, HOME) == 200
    async with ws(srv, HOME) as phone:  # home works in both PIN modes
        await login(phone)
        assert not srv.remote


async def test_origin_and_a_claimed_route_change_nothing(serve: Factory) -> None:
    srv = await serve()
    assert await refused(srv, Origin="http://evil.example")
    srv.config.remote_enabled = False
    assert await refused(srv, **{"X-Forwarded-For": "192.168.1.5"})
    async with ws(srv, HOME) as phone:
        await recv_json(phone)
        await send_json(phone, type="auth", pin=PIN, client_name="x", route="lan", remote=False)
        assert (await recv_json(phone))["type"] == "auth_ok"


async def test_wrong_pins_are_counted_on_the_remote_route_too(serve: Factory) -> None:
    srv = await serve()
    async with ws(srv) as phone:
        await recv_json(phone)
        for _ in range(3):
            await send_json(phone, type="auth", pin="0000", client_name="x")
        assert (await close_code(phone))[0] == 4001
    async with ws(srv) as phone:
        await recv_json(phone)
        await send_json(phone, type="auth", pin=PIN, client_name="x")
        assert (await close_code(phone)) == (4001, "AUTH_THROTTLED")
    async with ws(srv, HOME) as phone:
        await login(phone)


@pytest.mark.parametrize("change", [
    {"remote_enabled": False}, {"auth_enabled": False}, {"remote_phone": "100.84.0.18"},
    {"remote_address": "100.84.0.11"},
])
async def test_taking_the_permission_back_ends_the_session(serve: Factory, change: dict[str, Any]) -> None:
    srv = await serve()
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="mouse_button", button="left", action="down")
        await sync(phone)
        for name, value in change.items():
            setattr(srv.config, name, value)
        srv.settings_changed()
        assert srv.active is None and not mock(srv).held_buttons
        assert await close_code(phone) == (1001, "REMOTE_ACCESS_OFF")
    assert await refused(srv)


@pytest.mark.parametrize("change", [{"remote_enabled": False}, {"auth_enabled": False}])
async def test_taking_the_permission_back_during_login(serve: Factory, change: dict[str, Any]) -> None:
    srv = await serve()
    async with ws(srv) as phone:
        await recv_json(phone)  # hello
        for name, value in change.items():
            setattr(srv.config, name, value)
        srv.settings_changed()
        await send_json(phone, type="auth", pin=PIN, client_name="x")
        assert await close_code(phone) == (1001, "REMOTE_ACCESS_OFF")
        assert srv.active is None


async def test_a_new_pin_ends_the_remote_session(serve: Factory) -> None:
    srv = await serve()
    async with ws(srv) as phone:
        await login(phone)
        srv.config.pin = "1111"
        srv.pin_changed()
        assert await close_code(phone) == (4001, "PIN_CHANGED")


async def test_unrelated_switches_keep_both_sessions(serve: Factory) -> None:
    srv = await serve(clipboard=MemoryClipboard())
    for route in (AWAY, HOME):
        async with ws(srv, route) as phone:
            await login(phone)
            if route == HOME:
                srv.config.remote_enabled = False
            else:  # text transfer at home only: nothing new for this phone
                srv.config.clipboard_enabled = False
                srv.settings_changed()
            srv.settings_changed()
            await sync(phone)
            assert srv.remote == (route == AWAY)


# -- 3d: what the remote route may not do ----------------------------------------------


async def clip(phone: Any, text: str, rid: str) -> dict[str, Any]:
    await send_json(phone, type="clipboard_set", request_id=rid, text=text)
    return await recv_json(phone)


async def test_clipboard_needs_its_own_permission(serve: Factory) -> None:
    board = MemoryClipboard()
    srv = await serve(allowed(clipboard_enabled=True), clipboard=board)
    async with ws(srv) as phone:
        assert "clipboard_text" not in await login(phone)
        assert (await clip(phone, "a", "r1"))["result"] == "disabled"
        await send_json(phone, type="clipboard_get", request_id="r2")
        assert await recv_json(phone) == {"type": "clipboard_result", "request_id": "r2",
                                          "result": "disabled"}
        srv.config.remote_clipboard_enabled = True
        srv.settings_changed()  # the app learns about it while it connects
        assert await close_code(phone) == (1001, "SETTINGS_CHANGED")
    async with ws(srv) as phone:
        assert (await login(phone))["clipboard_text"] is True
        assert (await clip(phone, "b", "r1"))["result"] == "ok"
        srv.config.remote_clipboard_enabled = False
        assert (await clip(phone, "c", "r2"))["result"] == "disabled"
    async with ws(srv, HOME) as phone:  # unchanged at home
        assert (await login(phone))["clipboard_text"] is True
        assert (await clip(phone, "d", "r1"))["result"] == "ok"


async def test_permission_taken_back_while_the_clipboard_is_busy(serve: Factory) -> None:
    started, go = asyncio.Event(), asyncio.Event()
    srv = await serve(allowed(clipboard_enabled=True, remote_clipboard_enabled=True),
                      clipboard=MemoryClipboard())
    assert srv.clipboard is not None
    real = srv.clipboard.execute

    async def slow(msg: Any, permitted: Any) -> Any:
        result = await real(msg, permitted)
        started.set()
        await go.wait()
        return result

    srv.clipboard.execute = slow  # type: ignore[method-assign]
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="clipboard_get", request_id="r1")
        await asyncio.wait_for(started.wait(), 5)
        srv.config.remote_clipboard_enabled = False
        go.set()
        assert await recv_json(phone) == {"type": "clipboard_result", "request_id": "r1",
                                          "result": "disabled"}


async def test_display_setup_is_for_home_only(serve: Factory, tmp_path: Any) -> None:
    displays = MockDisplayController()
    path = tmp_path / "config.json"
    path.write_text("{}")
    srv = await serve(allowed(config_path=path), displays=displays)
    before = displays.list_displays()
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="get_displays")
        listing = await recv_json(phone)
        assert listing["can_switch"] is False
        assert not any(d.get("can_rename") for d in listing["displays"])
        target = listing["displays"][0]["id"]
        for msg in ({"type": "set_display_config", "action": "only", "id": target},
                    {"type": "set_display_config", "action": "extend_all"},
                    {"type": "confirm_display_change", "keep": True},
                    {"type": "rename_display", "id": target, "name": "TV"}):
            await send_json(phone, **msg)
            assert (await recv_json(phone))["result"] == "not_allowed"
        assert not srv.display_guard.pending and srv.config.display_names == {}
        assert displays.list_displays() == before and json.loads(path.read_text()) == {}

        srv.config.remote_rename_enabled = True
        await send_json(phone, type="rename_display", id=target, name="TV")
        assert (await recv_json(phone))["result"] == "ok"
        await send_json(phone, type="focus_display", id=target)  # moving the pointer is control
        assert (await recv_json(phone))["result"] == "ok"
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="get_displays")
        assert "can_switch" not in await recv_json(phone)
        await send_json(phone, type="set_display_config", action="only", id=target)
        assert (await recv_json(phone))["type"] == "display_change_pending"


async def test_display_profiles_are_for_home_only(serve: Factory, tmp_path: Any) -> None:
    displays = MockDisplayController()
    displays.displays = displays.displays[:2]
    path = tmp_path / "config.json"
    path.write_text("{}")
    srv = await serve(allowed(config_path=path), displays=displays)
    async with ws(srv) as phone:
        assert "display_setup" not in await login(phone)  # so the phone shows none of it
        for msg in ({"type": "display_setup_get", "request_id": "r1"},
                    {"type": "display_profile_save", "request_id": "r2", "revision": "0", "name": "X",
                     "capture": True},
                    {"type": "display_profile_delete", "request_id": "r3", "id": "desktop"}):
            await send_json(phone, **msg)
            assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        for action, item in (("enable", "mock-tv"), ("profile", "all")):
            await send_json(phone, type="set_display_config", action=action, id=item, revision="0")
            assert (await recv_json(phone))["result"] == "not_allowed"
        assert displays.target_reads == 0 and json.loads(path.read_text()) == {}

        # Started at the PC: this phone isn't asked, and only gets the new list in the end.
        setup = await srv.display_setup.look()
        assert setup is not None and await srv.try_on_pc(
            SetDisplayConfigMessage("profile", "all", setup.revision)) == "pending"
        await send_json(phone, type="confirm_display_change", keep=True)
        assert (await recv_json(phone))["result"] == "not_allowed"
        assert srv.display_guard.confirm(True)
        listing = await recv_json(phone)
        assert listing["result"] is None and len(listing["displays"]) == 3
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["display_setup"] is True
        await send_json(phone, type="display_setup_get", request_id="r1")
        assert (await recv_json(phone))["available"] is True


async def test_power_is_for_home_only(serve: Factory) -> None:
    power = MockPower()
    srv = await serve(power=power)
    async with ws(srv) as phone:
        assert "power" not in await login(phone)  # so the phone shows no Power button
        for action in ("lock", "sleep", "restart", "shutdown"):
            await send_json(phone, type="power", action=action)
            assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        await sync(phone)  # and no lock_state either
        assert power.calls == []
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["power"] == ["lock", "sleep", "restart", "shutdown"]


async def test_the_sleep_timer_is_for_home_only(serve: Factory, tmp_path: Path) -> None:
    power = MockPower()
    srv = await serve(allowed(timer_enabled=True, config_path=tmp_path / "config.json"), power=power)
    timer = {"type": "timer_set", "action": "shutdown", "seconds": 60}
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["timer"] == ["sleep", "shutdown", "hibernate"]
        await send_json(phone, **timer, request_id="a")
        reply = await recv_json(phone)
        while reply.get("request_id") != "a":
            reply = await recv_json(phone)
        running = reply["timer"]
    async with ws(srv) as phone:
        assert "timer" not in await login(phone)  # so the phone shows no timer
        for msg in ({"type": "timer_get"}, timer, {**timer, "id": running["id"], "revision": 1},
                    {"type": "timer_cancel", "id": running["id"], "revision": 1}):
            await send_json(phone, **msg, request_id="b")
            assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        await srv.timer.cancel(running["id"], 1)
        await sync(phone)  # no news of it either
    assert srv.timer.last is not None and srv.timer.last.result == "canceled" and power.calls == []


async def test_message_types_added_later_are_refused(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:
    """Power, timers and the launcher must opt in; until then the remote route has no access."""
    monkeypatch.setattr(server_mod, "REMOTE_MESSAGES", tuple(
        m for m in server_mod.REMOTE_MESSAGES if m.__name__ != "KeyMessage"))
    srv = await serve()
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="key", key="a")
        assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        assert not any(e[0] == "key" for e in mock(srv).events)
        await sync(phone)
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="key", key="a")
        await sync(phone)
        assert any(e[0] == "key" for e in mock(srv).events)


async def test_media_stays_available(serve: Factory) -> None:
    srv = await serve()
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="media", action="volume_up")
        await send_json(phone, type="media_session", action="query")
        assert (await recv_json(phone))["type"] == "media_state"
        assert ("media", "volume_up") in mock(srv).events
