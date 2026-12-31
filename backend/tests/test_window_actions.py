"""Bring forward and move one listed window (M9.2). Only fake windows: nothing on this PC moves."""
from __future__ import annotations

import asyncio
import json
import threading
from dataclasses import replace
from typing import Any

import pytest
from test_launcher import VLC, FakeDesk, launcher
from test_remote_route import HOME, Factory, serve, ws  # noqa: F401
from test_server import login, recv_json, send_json
from test_two_phones import OTHER, Join, Pause, click, frozen, join, pause, sharing  # noqa: F401
from test_window_desk import LEFT, MAIN, TV, win32
from test_window_list import BRAVE_HERE, ask, desk, pc, until, window
from test_window_list import config as list_config

from pcremote import window_actions as wa
from pcremote.config import ConfigError, ServerConfig, config_from_dict, config_to_dict
from pcremote.launcher import WINDOW_CHANGES, MockDesk
from pcremote.power import MockPower
from pcremote.protocol import (
    AppInfo,
    AppLaunchMessage,
    AppResultMessage,
    AppsStateMessage,
    AuthOkMessage,
    ListedWindow,
    ProtocolError,
    WindowActionMessage,
    WindowListMessage,
    WindowResultMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer
from pcremote.window_desk import DeskWindow, WindowId
from pcremote.window_list import actions_for

SECRET = "Bérjegyzék 2026 – Kovács Anna"  # made up


def config(**changes: Any) -> ServerConfig:
    return list_config(**{"window_actions_enabled": True, **changes})


def brave(n: int, screen: Any = MAIN, **more: Any) -> DeskWindow:
    """One of several windows of the same program."""
    return DeskWindow(n, BRAVE_HERE.target, "Brave", screen, id=WindowId(n, 40, 41, 7, "Chrome"), **more)


async def act(phone: Any, ref: str, action: str = "focus", rid: str = "a1", **more: Any) -> dict[str, Any]:
    await send_json(phone, type="window_action", request_id=rid, ref=ref, action=action, **more)
    reply = await recv_json(phone)
    assert reply["type"] == "window_result" and reply["request_id"] == rid, reply
    return reply


async def rows(phone: Any, **scope: str) -> list[dict[str, Any]]:
    reply = await ask(phone, **scope)
    assert reply["result"] == "ok", reply
    return list(reply["windows"])


def watched(srv: PcRemoteServer) -> list[tuple[str, int]]:
    """Every step that Windows was asked to take."""
    windows, steps = desk(srv), []
    move, forward = windows.move, windows.bring_forward
    windows.move = lambda w, s, **kw: steps.append(("move", w.handle)) or move(w, s, **kw)  # type: ignore[method-assign, func-returns-value]
    windows.bring_forward = lambda w, **kw: steps.append(("focus", w.handle)) or forward(w, **kw)  # type: ignore[method-assign, func-returns-value]
    return steps


def held(srv: PcRemoteServer) -> tuple[threading.Event, threading.Event]:
    """The next look at one window waits until the second event is set."""
    entered, gate, look = threading.Event(), threading.Event(), desk(srv).look

    def slow(handle: int) -> DeskWindow | None:
        entered.set()
        gate.wait(5)
        return look(handle)

    desk(srv).look = slow  # type: ignore[method-assign]
    return entered, gate


# -- messages --------------------------------------------------------------------------------


def test_messages_round_trip() -> None:
    for message in (WindowActionMessage("a", "Ab-_9", "focus"), WindowActionMessage("a", "r", "move", "d 1"),
                    AppLaunchMessage("a", "x"), AppLaunchMessage("a", "x", False, "d1")):
        assert parse_client_message(serialize_client_message(message)) == message
    row = ListedWindow("r1", "Brave", "maximized", 2, "d1", True, "0f", "Egy cím", ("a",), ("focus", "move"))
    for reply in (WindowResultMessage("a", "ok", row), WindowResultMessage("a", "expired"),
                  WindowListMessage(True, (row,), "a", "ok", can_act=True), WindowListMessage(True, can_act=True),
                  AuthOkMessage("s", window_list=True, window_actions=False),
                  AppResultMessage("a", "x", "closed"), AppResultMessage("a", "x", "focused", "ok")):
        assert parse_server_message(serialize_server_message(reply)) == reply
    # An app from before M9.2 gets exactly what it got before.
    assert json.loads(serialize_server_message(AppResultMessage("a", "x", "focused"))) == {
        "type": "app_result", "request_id": "a", "id": "x", "result": "focused"}
    assert "can_switch" not in serialize_server_message(AppsStateMessage(True, (AppInfo("x", "X", "app", True),)))
    assert json.loads(serialize_client_message(AppLaunchMessage("a", "x"))) == {
        "type": "app_launch", "request_id": "a", "id": "x"}
    assert "cím" not in repr(WindowResultMessage("a", "ok", row))


@pytest.mark.parametrize("action", ["minimize", "maximize", "restore", "restore_move", "close"])
def test_m93_only_moves_take_a_destination(action: str) -> None:
    target = "tv" if action == "restore_move" else None
    msg = WindowActionMessage("a", "r", action, target)
    assert parse_client_message(serialize_client_message(msg)) == msg
    with pytest.raises(ProtocolError):
        parse_client_message(serialize_client_message(replace(msg, display_id=None if target else "tv")))
    requested = WindowResultMessage("a", "requested")
    assert parse_server_message(serialize_server_message(requested)) == requested


@pytest.mark.parametrize("change", [
    {"action": "close"}, {"action": "focus", "display_id": "d"}, {"action": "move"}, {"display_id": None},
    {"display_id": ""}, {"display_id": "x" * 129}, {"ref": ""}, {"ref": 1}, {"ref": None}, {"ref": "a b"},
    {"ref": "x" * 65}, {"hwnd": 5}, {"title": "a"}, {"request_id": "ű"}, {"request_id": None}, {"bounds": [0, 0, 1, 1]},
])
def test_the_command_has_no_room_for_more(change: dict[str, Any]) -> None:
    good = {"type": "window_action", "request_id": "a", "ref": "abc", "action": "move", "display_id": "d"}
    parse_client_message(json.dumps(good))
    with pytest.raises(ProtocolError):
        parse_client_message(json.dumps({**good, **change} if change != {"action": "move"} else
                                        {k: v for k, v in good.items() if k != "display_id"}))


@pytest.mark.parametrize("extra", [{"start": 1}, {"start": None}, {"display_id": ""}, {"display_id": None}, {"ref": "a"}])
def test_an_app_request_has_no_room_for_more(extra: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError):
        parse_client_message(json.dumps({"type": "app_launch", "request_id": "a", "id": "x", **extra}))


def test_off_by_default_and_checked() -> None:
    assert ServerConfig().window_actions_enabled is False
    assert config_from_dict(config_to_dict(ServerConfig(window_actions_enabled=True))).window_actions_enabled
    with pytest.raises(ConfigError):
        config_from_dict({"window_actions_enabled": 1})


def test_what_can_be_done_with_a_window() -> None:
    assert actions_for(brave(1), "d") == ("focus", "move", "minimize", "maximize", "close")
    assert actions_for(brave(1, state="maximized"), "d") == ("focus", "move", "minimize", "restore", "close")
    assert actions_for(brave(1, state="minimized"), "d") == ("focus", "restore_move", "restore", "close")
    assert actions_for(brave(1, state="fullscreen"), "d") == ("focus",)
    assert actions_for(brave(1), None) == ()


# -- who may ---------------------------------------------------------------------------------


@pytest.mark.parametrize("change", [{"window_actions_enabled": False}, {"window_list_enabled": False},
                                    {"auth_enabled": False}])
async def test_not_allowed(serve: Factory, change: dict[str, Any]) -> None:  # noqa: F811
    srv = await pc(serve, config(**change))
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["window_actions"] is False
        reply = await ask(phone)
        assert "can_act" not in reply and all("actions" not in row for row in reply["windows"])
        ref = reply["windows"][0]["ref"] if reply["windows"] else "abc"
        assert await act(phone, ref) == {"type": "window_result", "request_id": "a1", "result": "disabled"}
    assert steps == []


async def test_never_over_the_remote_route(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(remote_launcher_enabled=True))
    steps = watched(srv)
    async with ws(srv) as phone:
        assert "window_actions" not in await login(phone)
        await send_json(phone, type="window_action", request_id="a", ref="abc", action="focus")
        assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
    assert steps == []


async def test_the_switch_is_news_and_ends_what_was_shown(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config())
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        ref = (await rows(phone))[0]["ref"]
        srv.config.window_actions_enabled = False
        srv.settings_changed()
        assert "can_act" not in await recv_json(phone)
        srv.config.window_actions_enabled = True
        srv.settings_changed()
        assert (await recv_json(phone))["can_act"] is True
        assert (await act(phone, ref))["result"] == "expired" and steps == []


async def test_not_while_locked_or_another_change_runs(serve: Factory,  # noqa: F811
                                                       monkeypatch: pytest.MonkeyPatch) -> None:
    at_pc = FakeDesk()
    srv = await pc(serve, config(), launcher=launcher(at_pc))
    steps = watched(srv)

    async def result() -> str:
        ref = (await rows(phone))[0]["ref"]
        before()
        try:
            return str((await act(phone, ref, rid=str(len(tried))))["result"])
        finally:
            tried.append(0)

    tried: list[int] = []
    async with ws(srv, HOME) as phone:
        await login(phone)
        before = lambda: setattr(at_pc, "usable_now", False)
        assert await result() == "locked"
        at_pc.usable_now = True
        before = lambda: setattr(srv, "_entering_fullscreen", True)
        assert await result() == "busy"
        srv._entering_fullscreen = False
        with monkeypatch.context() as m:
            before = lambda: m.setattr(type(srv.display_guard), "pending", property(lambda self: True))
            assert await result() == "busy"
        before = lambda: WINDOW_CHANGES.acquire()  # an app opens, or another window moves
        try:
            assert await result() == "busy"
        finally:
            WINDOW_CHANGES.release()
        assert steps == []
        before = lambda: None
        assert await result() == "ok"


async def test_a_lock_ends_every_ref(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr("pcremote.power.LOCK_POLL_S", 0.01)
    power = MockPower()
    srv = await pc(serve, config(), power=power)
    async with ws(srv, HOME) as phone:
        await login(phone)
        ref = (await rows(phone))[0]["ref"]
        power.lock()
        assert (await recv_json(phone))["type"] == "lock_state"
        assert (await act(phone, ref))["result"] == "expired"


# -- which window ----------------------------------------------------------------------------


async def test_the_second_of_two_brave_windows(serve: Factory, caplog: pytest.LogCaptureFixture) -> None:  # noqa: F811
    """Neither the first one nor what is in front, and moving needs no focus."""
    caplog.set_level("DEBUG", "pcremote")
    srv = await pc(serve, config(window_titles_enabled=True), window(9), brave(1, title=SECRET),
                   brave(2, LEFT, title=SECRET, state="maximized"))
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["window_actions"] is True
        reply = await ask(phone, app_id=BRAVE_HERE.id)
        assert reply["can_act"] is True
        second = reply["windows"][1]
        assert (second["number"], second["actions"][:2], "front" in second) == (2, ["focus", "move"], False)
        moved = await act(phone, second["ref"], "move", display_id="mock-tv")
        row = moved["window"]
        assert (moved["result"], row["number"], row["display_id"], row["state"], "front" in row, row["title"]) == (
            "ok", 2, "mock-tv", "maximized", False, SECRET)
        assert steps == [("move", 2)] and desk(srv).foreground().handle == 9  # type: ignore[union-attr]
        front = await act(phone, row["ref"], rid="a2")
        assert (front["result"], front["window"].get("front"), front["window"]["display_id"]) == ("ok", True, "mock-tv")
        assert steps == [("move", 2), ("focus", 2)]
        # It is there already: said as it is, without a step.
        again = await act(phone, front["window"]["ref"], rid="a3")
        there = await act(phone, again["window"]["ref"], "move", rid="a4", display_id="mock-tv")
        assert (again["result"], there["result"]) == ("ok", "ok") and len(steps) == 2
    assert "Brave" not in caplog.text and SECRET not in "".join(
        r.getMessage() for r in caplog.records if r.name.startswith("pcremote"))


@pytest.mark.parametrize("now", [
    None,  # closed
    WindowId(2, 40, 41, 7, "Dialog"),  # another window of the same program got the number
    WindowId(2, 40, 55, 7, "Chrome"),
    WindowId(2, 90, 91, 7, "Chrome"),  # of another program
    WindowId(2, 40, 41, 8, "Chrome"),  # of a new run that got the process number too
])
async def test_a_number_that_windows_uses_again(serve: Factory, now: WindowId | None) -> None:  # noqa: F811
    srv = await pc(serve, config(), brave(1), brave(2))
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        ref = (await rows(phone))[1]["ref"]
        desk(srv).windows[1:] = [] if now is None else [replace(brave(2), id=now)]
        assert await act(phone, ref, "move", display_id="mock-tv") == {
            "type": "window_result", "request_id": "a1", "result": "gone"}
        assert (await ask(phone, ref=ref))["windows"] == [] and steps == []


async def test_one_ref_is_good_for_one_action_and_one_list(serve: Factory,  # noqa: F811
                                                           monkeypatch: pytest.MonkeyPatch) -> None:
    srv = await pc(serve, config())
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        old = (await rows(phone))[1]["ref"]
        new = (await rows(phone))[1]["ref"]
        assert (await act(phone, old))["result"] == "expired"
        assert (await act(phone, "made-up", rid="a2"))["result"] == "expired" and steps == []
        assert (await act(phone, new, rid="a3"))["result"] == "ok"
        assert (await act(phone, new, rid="a4"))["result"] == "expired" and len(steps) == 1
        # What it is good for afterwards: to look at the same window once more.
        looked = await ask(phone, ref=new)
        assert (looked["result"], looked["can_act"], len(looked["windows"])) == ("ok", True, 1)
        fresh = looked["windows"][0]
        assert fresh["front"] is True and fresh["ref"] != new
        assert (await ask(phone, ref="made-up"))["result"] == "not_found"
        session = srv.in_control
        assert session is not None
        late = session.refs._clock() + 30
        monkeypatch.setattr(session.refs, "_clock", lambda: late)
        assert (await act(phone, fresh["ref"], rid="a5"))["result"] == "expired" and len(steps) == 1
        assert (await ask(phone, ref=fresh["ref"]))["windows"][0]["name"] == fresh["name"]


async def test_the_same_command_twice_is_carried_out_once(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config())
    steps = watched(srv)
    entered, gate = held(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        first, second = (row["ref"] for row in await rows(phone))
        for _ in range(2):  # the second one while the first still runs
            await send_json(phone, type="window_action", request_id="a", ref=second, action="focus")
        assert await asyncio.to_thread(entered.wait, 5)
        gate.set()
        answers = [await recv_json(phone), await recv_json(phone), await act(phone, second, rid="a")]
        assert answers[0]["result"] == "ok" and answers[0] == answers[1] == answers[2] and len(steps) == 1
        await send_json(phone, type="window_action", request_id="a", ref=first, action="focus")
        assert (await recv_json(phone))["code"] == "INVALID_PAYLOAD" and len(steps) == 1


async def test_two_commands_never_overlap(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config())
    steps = watched(srv)
    entered, gate = held(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        first, second = (row["ref"] for row in await rows(phone))
        await send_json(phone, type="window_action", request_id="a", ref=first, action="move", display_id="mock-tv")
        assert await asyncio.to_thread(entered.wait, 5)
        assert (await act(phone, second, rid="b"))["result"] == "busy"
        for message in ({"type": "window_move", "request_id": "c", "display_id": "mock-tv"},
                        {"type": "app_launch", "request_id": "d", "id": BRAVE_HERE.id},
                        {"type": "set_display_config", "action": "only", "id": "mock-tv"}):
            await send_json(phone, **message)
            reply = await recv_json(phone)
            assert (reply.get("move") or reply["result"]) == "busy", reply
        gate.set()
        assert (await recv_json(phone))["result"] == "ok" and steps == [("move", 1)]


# -- what Windows does -----------------------------------------------------------------------


async def test_windows_refuses(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    srv = await pc(serve, config())
    async with ws(srv, HOME) as phone:
        await login(phone)
        _, second = await rows(phone)
        monkeypatch.setattr(desk(srv), "bring_forward", lambda window, **kw: True)  # it says so, but doesn't
        denied = await act(phone, second["ref"])
        assert (denied["result"], "front" in denied["window"]) == ("denied", False)
        first = (await rows(phone))[0]
        monkeypatch.setattr(desk(srv), "move", lambda window, screen, **kw: True)
        failed = await act(phone, first["ref"], "move", rid="a2", display_id="mock-tv")
        assert (failed["result"], failed["window"]["display_id"]) == ("failed", first["display_id"])

        def restored(window: DeskWindow, screen: Any, **kw: Any) -> bool:  # there, but no longer maximized
            desk(srv).windows = [replace(w, screen=screen, state="normal") for w in desk(srv).windows]
            return True

        monkeypatch.setattr(desk(srv), "move", restored)
        failed = await act(phone, failed["window"]["ref"], "move", rid="a3", display_id="mock-tv")
        assert (failed["result"], failed["window"]["state"], failed["window"]["display_id"]) == (
            "failed", "normal", "mock-tv")


async def test_a_window_that_can_only_come_forward(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(), window(1), brave(2, state="minimized"), brave(3, TV, state="fullscreen"),
                   window(4, screen=(9, 9, 99, 99)))
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        _, small, full, nowhere = await rows(phone)
        assert "move" not in small["actions"] and full["actions"] == ["focus"] and "actions" not in nowhere
        assert (await act(phone, small["ref"], "move", "a1", display_id="mock-tv"))["result"] == "unavailable"
        assert (await act(phone, full["ref"], "move", "a2", display_id="mock-main"))["result"] == "unavailable"
        assert (await act(phone, nowhere["ref"], "focus", "a3"))["result"] == "unavailable" and steps == []
        small = (await rows(phone))[1]
        shown = await act(phone, small["ref"], "focus", "a4")
        assert (shown["result"], shown["window"]["state"], shown["window"]["actions"][:2]) == ("ok", "normal", ["focus", "move"])
        # It changed since the phone looked: seen before anything is done.
        desk(srv).windows = [replace(w, state="fullscreen") for w in desk(srv).windows]
        assert (await act(phone, shown["window"]["ref"], "move", "a5", display_id="mock-tv"))["result"] == "unavailable"
        assert steps == [("focus", 2)]


async def test_a_display_that_is_not_there_any_more(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    srv = await pc(serve, config())
    steps = watched(srv)
    async with ws(srv, HOME) as phone:
        await login(phone)
        ref = (await rows(phone))[0]["ref"]
        shown = await srv._list_displays()

        async def fewer() -> Any:
            return [d for d in shown if d.id != "mock-tv"]

        monkeypatch.setattr(srv.window_actions, "_displays", fewer)
        assert (await act(phone, ref, "move", display_id="mock-tv"))["result"] == "not_found" and steps == []


@pytest.mark.parametrize("end", ["left", "replaced", "switch", "trial"])
async def test_what_changed_while_windows_was_asked(serve: Factory, end: str,  # noqa: F811
                                                    monkeypatch: pytest.MonkeyPatch) -> None:
    """The thread was waiting to look at the window. Nothing may be done after that."""
    srv = await pc(serve, config())
    steps = watched(srv)
    at_pc = srv.window_actions._usable
    entered, gate = threading.Event(), threading.Event()

    def slow() -> bool:
        entered.set()
        gate.wait(5)
        return bool(at_pc and at_pc())

    phone = await ws(srv, HOME)
    try:
        await login(phone)
        ref = (await rows(phone))[1]["ref"]
        srv.window_actions._usable = slow
        await send_json(phone, type="window_action", request_id="a", ref=ref, action="focus")
        assert await asyncio.to_thread(entered.wait, 5)
        if end == "left":
            await phone.close()
            await until(lambda: not srv.sessions)
        elif end == "replaced":  # the newest phone wins: 4002
            newer = await ws(srv, HOME)
            await login(newer)
            await newer.close()
        elif end == "switch":
            srv.config.window_actions_enabled = False
        else:
            srv._entering_fullscreen = True
        srv.window_actions._usable = at_pc
        gate.set()
        await until(lambda: not WINDOW_CHANGES.locked())
        if end in ("switch", "trial"):
            assert (await recv_json(phone))["result"] in ("disabled", "busy")
        if end == "left":
            assert steps == []
    finally:
        gate.set()
        await phone.close()


async def test_a_stuck_windows_call_is_unverified_and_never_acts_late(serve: Factory,  # noqa: F811
                                                                     monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(wa, "ACT_TIMEOUT_S", 0.05)
    srv = await pc(serve, config())
    steps = watched(srv)
    entered, gate = threading.Event(), threading.Event()
    front = desk(srv).foreground

    def stuck() -> Any:
        entered.set()
        gate.wait(5)
        return front()

    async with ws(srv, HOME) as phone:
        await login(phone)
        first, second = await rows(phone)
        desk(srv).foreground = stuck  # type: ignore[method-assign]
        assert (await act(phone, second["ref"]))["result"] == "unverified"
        assert (await act(phone, first["ref"], rid="a2"))["result"] == "busy"
        gate.set()
        await until(lambda: not WINDOW_CHANGES.locked())
        assert steps == []
        desk(srv).foreground = front  # type: ignore[method-assign]
        assert (await ask(phone, ref=second["ref"]))["windows"][0].get("front") is None


async def test_an_error_says_nothing_about_the_window(serve: Factory, caplog: pytest.LogCaptureFixture) -> None:  # noqa: F811
    srv = await pc(serve, config())

    def broken(handle: int) -> Any:
        raise OSError(SECRET)

    async with ws(srv, HOME) as phone:
        await login(phone)
        ref = (await rows(phone))[0]["ref"]
        desk(srv).look = broken  # type: ignore[method-assign]
        assert (await act(phone, ref))["result"] == "failed"
    assert "a window action failed: OSError" in caplog.text and SECRET not in caplog.text


# -- two phones ------------------------------------------------------------------------------


async def test_acting_needs_the_turn_and_the_phones_own_ref(serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    srv = await pc(serve, sharing(window_list_enabled=True, window_actions_enabled=True))
    steps = watched(srv)
    a, b = await join(srv, "a"), await join(srv, "b", OTHER)
    refs = []
    for phone in (a, b):
        await phone.send(type="window_list_get", request_id="l")
        refs.append((await phone.reply("window_list"))["windows"][1]["ref"])
    await click(a)
    await b.until(lambda: b.state == "busy")
    await b.send(type="window_action", request_id="x", ref=refs[1], action="focus")
    await b.sync()
    assert b.got("window_result") == [] and steps == []
    await b.send(type="window_list_get", request_id="l2", ref=refs[1])  # looking needs none
    await b.until(lambda: len(b.got("window_list")) == 2)
    await a.send(type="window_action", request_id="x", ref=refs[1], action="focus")
    assert (await a.reply("window_result"))["result"] == "expired"
    await a.send(type="window_action", request_id="y", ref=refs[0], action="focus")
    await a.until(lambda: len(a.got("window_result")) == 2)
    assert a.got("window_result")[1]["result"] == "ok" and b.got("window_result") == [] and steps == [("focus", 2)]


# -- the approved apps -----------------------------------------------------------------------


async def test_an_app_that_shows_as_running(serve: Factory) -> None:  # noqa: F811
    """Tapped as "Running": it comes forward, on the chosen display, or nothing at all happens."""
    async def tap(app_id: str, rid: str, **more: Any) -> tuple[str, str | None]:
        await send_json(phone, type="app_launch", request_id=rid, id=app_id, start=False, **more)
        reply = await recv_json(phone)
        assert reply["type"] == "app_result", reply
        return reply["result"], reply.get("placed")

    srv = await pc(serve, config(), brave(1), window(9))
    apps = MockDesk(shown=desk(srv))
    assert srv.apps._launcher is not None
    srv.apps._launcher.desk = apps
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert await tap(BRAVE_HERE.id, "1") == ("focused", None)
        desk(srv).windows.reverse()
        assert await tap(BRAVE_HERE.id, "2", display_id="mock-tv") == ("focused", "ok")
        front = desk(srv).foreground()
        assert front is not None and (front.handle, front.screen) == (1, TV)
        assert await tap(BRAVE_HERE.id, "3", display_id="nowhere") == ("focused", "not_found")
        assert await tap(VLC.id, "4", display_id="mock-tv") == ("closed", None)  # closed just now
        desk(srv).windows.append(brave(2))
        assert await tap(BRAVE_HERE.id, "5", display_id="mock-main") == ("multiple", None)
        desk(srv).windows[:] = [brave(1, state="minimized"), window(9)]
        assert await tap(BRAVE_HERE.id, "6", display_id="mock-tv") == ("focused", "ok")
        srv.config.window_actions_enabled = False
        assert await tap(BRAVE_HERE.id, "7", display_id="mock-left") == ("focused", "disabled")
    assert ("start", VLC.id) not in apps.calls and [w.screen for w in desk(srv).windows if w.handle == 9] == [MAIN]


# -- Win32, with fake DLLs -------------------------------------------------------------------


@pytest.mark.parametrize("change", [
    {"owner": 2}, {"visible": False}, {"title": ""}, {"exstyle": 0x80}, {"class": "Progman"}])
def test_a_window_that_is_no_longer_one_of_the_list(change: dict[str, Any]) -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": (100, 100, 900, 700)}, 2: {"rect": MAIN}}
    desk_ = win32(windows, 2)
    seen = desk_.look(1)
    assert seen is not None and seen == desk_.scan(5).windows[0] and seen.id == desk_.scan(5).windows[0].id
    windows[1].update(change)
    assert desk_.look(1) is None and desk_.look(77) is None


@pytest.mark.parametrize("change", [{"pid": 5}, {"thread": 6}, {"started": 8}, {"class": "Dialog"}])
def test_every_part_of_the_identity_counts(change: dict[str, Any]) -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": (100, 100, 900, 700)}}
    seen = win32(windows, 1).look(1)
    windows[1].update(change)
    now = win32(windows, 1).look(1)
    assert seen is not None and now is not None and seen.id != now.id


def test_a_display_that_changed_since_it_was_listed() -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": (100, 100, 900, 700)}}
    desk_ = win32(windows, 1)
    seen = desk_.look(1)
    assert seen is not None and not desk_.move(seen, (2560, 0, 4480, 1080)) and desk_._api.user32.calls == []
