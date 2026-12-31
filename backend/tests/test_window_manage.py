"""M9.3 through the real socket, with synthetic windows and fake Win32 functions only."""
from __future__ import annotations

from dataclasses import replace
from typing import Any

import pytest
from test_remote_route import HOME, Factory, serve, ws  # noqa: F401
from test_server import login, recv_json, send_json
from test_window_actions import SECRET, act, brave, config, rows
from test_window_desk import LEFT, MAIN, TV, win32
from test_window_list import ask, desk, pc

from pcremote.window_desk import DeskWindow, Guard


@pytest.mark.parametrize("activate", [True, False])
async def test_size_and_restore_move_read_back_the_second_window(serve: Factory, activate: bool) -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": MAIN}, 2: {"rect": (100, 100, 900, 700)}}
    native = win32(windows, 1)
    api = native._api.user32
    pending = []

    def queue(hwnd: int, cmd: int) -> bool:
        pending.append((hwnd, cmd))
        return True

    def later(seconds: float) -> None:
        if pending:
            hwnd, cmd = pending.pop()
            api._ShowWindowAsync(hwnd, cmd)
            if activate:
                api.front = hwnd if cmd != 6 else 1

    api.ShowWindowAsync._call = queue
    native._sleep = later
    srv = await pc(serve, config(), windows=native)
    async with ws(srv, HOME) as phone:
        await login(phone)
        row = (await rows(phone))[1]
        for op, state in (("maximize", "maximized"), ("minimize", "minimized"),
                          ("restore_move", "maximized"), ("restore", "normal")):
            more = {"display_id": "mock-left"} if op == "restore_move" else {}
            assert op in row["actions"]
            answer = await act(phone, row["ref"], op, op.replace("_", "-"), **more)
            assert answer["result"] == "ok"
            row = answer["window"]
            assert row["state"] == state and row["number"] == 2
            assert bool(row.get("front")) == (activate and state != "minimized")
        assert row["display_id"] == "mock-left" and windows[1] == {"rect": MAIN}
        assert api.calls == ["async 3", "async 6", "async 9", "show 1", "show 3", "async 9"]


@pytest.mark.parametrize("effect, result", [("deny", "denied"), ("slow", "unverified"), ("lie", "unverified")])
async def test_show_refused_or_not_observed(serve: Factory, effect: str, result: str) -> None:
    native = win32({1: {"rect": MAIN}}, 1)
    native._api.user32.ShowWindowAsync._call = lambda *_: effect != "deny"
    if effect == "lie":
        native.show = lambda *_: "ok"  # type: ignore[method-assign]
    srv = await pc(serve, config(), windows=native)
    async with ws(srv, HOME) as phone:
        await login(phone)
        answer = await act(phone, (await rows(phone))[0]["ref"], "maximize")
        assert answer["result"] == result and answer["window"]["state"] == "normal"


@pytest.mark.parametrize("flags, forbidden", [
    ({"hung": True}, "close"), ({"started": 0}, "close"), ({"style": 0xC80000}, "maximize"),
    ({"style": 0xC80000}, "minimize"), ({"style": 0x10000000}, "close"), ({"style": 0x8CF0000}, "close")])
async def test_unavailable_even_if_the_client_asks(serve: Factory, flags: dict[str, Any], forbidden: str) -> None:
    native = win32({1: {"rect": MAIN, **flags}}, 1)
    srv = await pc(serve, config(), windows=native)
    async with ws(srv, HOME) as phone:
        await login(phone)
        row = (await rows(phone))[0]
        assert forbidden not in row.get("actions", ())
        assert (await act(phone, row["ref"], forbidden))["result"] == "unavailable"
        assert not native._api.user32.calls


@pytest.mark.parametrize("change", ["lock", "permission", "window", "fullscreen", "turn", "expired"])
async def test_stop_after_restore(serve: Factory, change: str) -> None:
    srv = await pc(serve, config(), brave(1, state="minimized"), brave(2))
    fake = desk(srv)
    show = fake.show

    def interrupt(window: DeskWindow, action: str, guard: Guard) -> str:
        assert show(window, action, guard) == "ok"
        if change == "permission":
            srv.config.window_actions_enabled = False
        elif change == "lock":
            srv.window_actions._usable = lambda: False
        elif change == "turn":
            srv.window_actions._connected = lambda _: False
        elif change == "expired":
            assert srv.in_control is not None
            srv.in_control.refs.clear()
        elif change == "fullscreen":
            fake.windows[0] = brave(1, state="fullscreen")
        else:
            fake.windows[0] = replace(brave(1), id=brave(3).id)
        return "ok"

    fake.show = interrupt  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        reply = await act(phone, (await rows(phone))[0]["ref"], "restore_move", display_id="mock-tv")
        assert reply["result"] != "ok"
        assert [w.screen for w in fake.windows] == [MAIN, MAIN]


@pytest.mark.parametrize("stop", ["unplug", "revoked", "bad_restore", "none"])
def test_w4_saved_placement_across_dpi_and_workspaces(stop: str) -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": TV, "normal": (2560, 0, 4160, 1200), "maximized": True}}
    native = win32(windows, 1)
    api = native._api.user32

    def info(monitor: int, value: Any) -> bool:
        api._GetMonitorInfoW(monitor, value)
        value._obj.rcWork.left += 80 if monitor == 3 else 40
        value._obj.rcWork.top += 50 if monitor == 3 else 24
        return not (stop == "unplug" and monitor == 1 and api.calls)

    def set_place(hwnd: int, value: Any) -> bool:
        api._SetWindowPlacement(hwnd, value)
        if stop == "bad_restore" and value._obj.showCmd == 3:
            windows[1]["normal"] = (2560, 0, 4160, 1200)
        return True

    api.GetMonitorInfoW._call = info
    api.SetWindowPlacement._call = set_place
    window = native.look(1)
    assert window is not None
    guard = lambda: not (stop == "revoked" and api.calls)
    assert native.move(window, LEFT, guard=guard, scale=0.5) == (stop == "none")
    if stop == "none":
        assert windows[1]["normal"] == (-2560, 0, -1760, 600) and windows[1]["maximized"]
        assert native.show(window, "restore", guard) == "ok"
        assert native.look(1).screen == LEFT and not windows[1]["maximized"]  # type: ignore[union-attr]
    elif stop in ("unplug", "revoked"):
        assert api.calls == ["show 1"]


@pytest.mark.parametrize("response, expected", [
    ("save", "requested"), ("veto", "requested"), ("tray", "requested"), ("destroy", "gone"),
    ("timeout", "unverified"), ("elevated", "denied"), ("changed", "expired")])
async def test_one_close_no_fallback_or_replay(serve: Factory, response: str, expected: str,
                                              caplog: pytest.LogCaptureFixture) -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": MAIN, "title": SECRET}, 2: {"rect": MAIN, "title": SECRET}}
    native = win32(windows, 1)
    api = native._api.user32
    api.stuck = response == "elevated"

    def after(seconds: float) -> None:
        if response == "save":
            windows[3] = {"rect": MAIN, "owner": 2}
            api.front = 3
        if response == "tray":
            windows[2]["visible"] = False
        if response == "destroy":
            del windows[2]
        if response == "timeout":
            windows[2]["hung"] = True

    native._sleep = after
    srv = await pc(serve, config(window_titles_enabled=True), windows=native)
    async with ws(srv, HOME) as phone:
        await login(phone)
        row = (await rows(phone))[1]
        if response == "changed":
            windows[2]["title"] = "Different document"
        reply = await act(phone, row["ref"], "close")
        assert reply["result"] == expected
        assert await act(phone, row["ref"], "close") == reply
        assert (await act(phone, row["ref"], "close", "again"))["result"] == "expired"
        assert (await ask(phone, ref=row["ref"]))["result"] == "ok"
        assert api.calls == ([] if response == "changed" else ["close 2"])
        assert SECRET not in caplog.text


async def test_close_rejected_on_remote_route(serve: Factory) -> None:
    srv = await pc(serve, config(remote_launcher_enabled=True))
    async with ws(srv) as phone:
        await login(phone)
        await send_json(phone, type="window_action", request_id="x", action="close", ref="r")
        assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
