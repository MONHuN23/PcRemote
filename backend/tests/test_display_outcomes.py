"""M8.2: a display change reports what really happened.

``Desk`` is a PC whose display driver misbehaves on demand. Its ``displays`` are what is really
on, so every test compares what the phone was told with that. Nothing here touches a real screen.
"""
from __future__ import annotations

import asyncio
import threading
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection

from pcremote import display_switch
from pcremote.display_backend import MOCK_DISPLAYS, DisplayChangeError, MockDisplayController
from pcremote.server import PcRemoteServer
from test_display_switch import ServerFactory, make_server, recv, send, session  # noqa: F401

LEFT, MAIN, TV = MOCK_DISPLAYS
ALL = [LEFT.id, MAIN.id, TV.id]
# M8.2a: every one of these really fails on the M5.3 guard; M8.2b removes the marker.
reproduced = pytest.mark.xfail(strict=True, reason="M8.2a: the old guard reports this wrongly")


class Desk(MockDisplayController):
    def __init__(self) -> None:
        super().__init__()
        self.restore_error: Exception | None = None
        self.restore_ignored = False  # Windows says OK and changes nothing
        self.save_error: Exception | None = None
        self.half_applied = False  # the change happens, then Windows reports an error
        self.gates: dict[str, threading.Event] = {}  # this call waits until its gate opens
        self.log: list[str] = []
        self.list_delay = 0.0
        self.lag_s = 0.0  # Windows lists the new layout only this long after the change
        self._old: tuple[float, list[Any]] = (0.0, [])
        self.after_apply: Callable[[], None] = lambda: None  # what Windows makes of the change
        self.changing = self.most_changing = 0
        self._count = threading.Lock()

    @property
    def on(self) -> list[str]:
        return [d.id for d in self.displays]

    @contextmanager
    def _call(self, name: str, changes: bool = True) -> Iterator[None]:
        with self._count:
            self.log.append(name)
            self.changing += changes
            self.most_changing = max(self.most_changing, self.changing)
        try:
            gate = self.gates.get(name)
            assert gate is None or gate.wait(10)
            yield
        finally:
            with self._count:
                self.changing -= changes

    def list_displays(self, *, refresh_brightness: bool = True) -> list[Any]:
        time.sleep(self.list_delay)
        return self._listed()

    def _listed(self) -> list[Any]:
        until, old = self._old
        return list(old if time.monotonic() < until else self.displays)

    def snapshot_config(self) -> list[Any]:
        with self._call("read", changes=False):
            return self._listed()

    def apply_change(self, action: str, display_id: str | None, cancel: Any = None) -> None:
        with self._call("apply"):
            old = list(self.displays)
            super().apply_change(action, display_id, cancel)
            self.after_apply()
            self._old = (time.monotonic() + self.lag_s, old)
            if self.half_applied:
                raise DisplayChangeError("failed", "SetDisplayConfig(apply) failed (31)")

    def restore_config(self, snapshot: Any) -> None:
        with self._call("restore"):
            if self.restore_error is not None:
                raise self.restore_error
            if not self.restore_ignored:
                super().restore_config(snapshot)

    def commit_config(self, *args: Any) -> None:
        with self._call("save"):
            if self.save_error is not None:
                raise self.save_error
            super().commit_config(*args)


@pytest.fixture(autouse=True)
def quick(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(display_switch, "SETTLE_S", 0.05, raising=False)
    monkeypatch.setattr(display_switch, "SETTLE_STEP_S", 0.01, raising=False)


async def until(check: Callable[[], Any], timeout: float = 5.0) -> None:
    async with asyncio.timeout(timeout):
        while not check():
            await asyncio.sleep(0.01)


async def result(ws: ClientConnection) -> dict[str, Any]:
    """The next ``displays`` message with a result."""
    while True:
        msg = await recv(ws)
        if msg["type"] == "displays" and msg["result"] is not None:
            return msg


async def tv_only(ws: ClientConnection) -> None:
    await send(ws, type="set_display_config", action="only", id=TV.id)
    assert (await result(ws))["result"] == "pending"


def shown(msg: dict[str, Any]) -> list[str]:
    return [d["id"] for d in msg["displays"]]


# ---- a refused or ignored undo (R8 D3) ---------------------------------------------------------

@reproduced
@pytest.mark.parametrize("ignored", [False, True])
async def test_revert_that_failed_is_not_called_reverted(make_server: ServerFactory,  # noqa: F811
                                                         ignored: bool) -> None:
    desk = Desk()
    desk.restore_ignored = ignored
    desk.restore_error = None if ignored else OSError("SetDisplayConfig(restore) failed (31)")
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await tv_only(ws)
        await send(ws, type="confirm_display_change", keep=False)
        reply = await result(ws)
        assert desk.on == [TV.id]
        assert (reply["result"], reply.get("change_detail")) == ("failed", "not_restored")
        assert shown(reply) == desk.on


@reproduced
async def test_timeout_whose_undo_failed_is_not_called_reverted(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.restore_error = OSError("refused")
    srv = await make_server(desk, revert_after=0.1)
    async with await session(srv) as ws:
        await tv_only(ws)
        reply = await result(ws)
        assert (reply["result"], reply.get("change_detail")) == ("failed", "not_restored")
        assert shown(reply) == desk.on == [TV.id]


@reproduced
async def test_takeover_whose_undo_failed_tells_the_new_phone(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.restore_error = OSError("refused")
    srv = await make_server(desk)
    async with await session(srv) as old, await session_after(old, srv) as new:
        reply = await result(new)
        assert (reply["result"], reply.get("change_detail")) == ("failed", "not_restored")
        assert shown(reply) == desk.on == [TV.id]


async def session_after(old: ClientConnection, srv: PcRemoteServer) -> ClientConnection:
    """A second phone that takes over while the first one's change waits for an answer."""
    await tv_only(old)
    return await session(srv)


@reproduced
async def test_failed_change_answers_with_the_real_displays(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.half_applied, desk.restore_error = True, OSError("refused")
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        reply = await result(ws)
        assert (reply["result"], reply.get("change_detail")) == ("failed", "not_restored")
        assert shown(reply) == desk.on == [TV.id]


# ---- Keep: saving, deadline, changed screens, lost phone ----------------------------------------

@reproduced
async def test_keep_that_could_not_be_saved_is_temporary(make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.save_error = OSError("SetDisplayConfig(save) failed (5)")
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await tv_only(ws)
        await send(ws, type="confirm_display_change")
        reply = await result(ws)
        assert (reply["result"], reply.get("change_detail")) == ("confirmed", "temporary")
        assert shown(reply) == desk.on == [TV.id]


@reproduced
async def test_keep_after_the_deadline_is_refused(make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk)
    now = 1000.0
    srv.display_guard.clock = lambda: now  # type: ignore[attr-defined, unused-ignore]
    async with await session(srv) as ws:
        await tv_only(ws)
        now += 15.1  # the PC was too busy to undo it on time
        await send(ws, type="confirm_display_change")
        reply = await result(ws)
        assert desk.committed == 0 and desk.on == ALL
        assert (reply["result"], reply.get("change_detail")) == ("reverted", "expired")


@reproduced
async def test_keep_after_a_hot_plug_goes_back_instead_of_saving(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await tv_only(ws)
        desk.displays = [MAIN]  # the TV went away and Windows picked another screen
        await send(ws, type="confirm_display_change")
        reply = await result(ws)
        assert desk.committed == 0 and desk.on == ALL
        assert (reply["result"], reply.get("change_detail")) == ("reverted", "screens_changed")


@reproduced
async def test_keep_of_a_phone_that_is_gone_is_not_saved(make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk)
    old = await session(srv)
    await tv_only(old)
    gate = desk.gates["read"] = desk.gates["save"] = threading.Event()
    desk.log.clear()
    await send(old, type="confirm_display_change")
    await until(lambda: desk.log)  # the Keep is being worked on
    new = await session(srv)  # 4002 for the old phone
    gate.set()
    assert (await result(new))["result"] == "reverted"
    assert desk.committed == 0 and desk.on == ALL
    await old.close()
    await new.close()


# ---- deadlines and late calls (R8 D4) --------------------------------------------------------------

@reproduced
async def test_countdown_promises_only_time_that_is_left(make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk, revert_after=2.0)
    async with await session(srv) as ws:
        desk.list_delay = 0.8
        await send(ws, type="set_display_config", action="only", id=TV.id)
        while (msg := await recv(ws))["type"] != "display_change_pending":
            pass
        promised, start = msg.get("remaining_ms", msg["seconds"] * 1000) / 1000, time.monotonic()
        await until(lambda: desk.on == ALL)
        assert time.monotonic() - start >= promised - 0.1


@reproduced
async def test_slow_listing_never_asks_about_an_undone_change(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk, revert_after=0.1)
    async with await session(srv) as ws:
        desk.list_delay = 0.4
        await send(ws, type="set_display_config", action="only", id=TV.id)
        assert (await result(ws))["result"] == "reverted"  # no "pending" after the undo
        assert desk.on == ALL


@reproduced
async def test_late_change_is_undone_after_it_finished(
        make_server: ServerFactory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr(display_switch, "APPLY_TIMEOUT_S", 0.1)
    monkeypatch.setattr(display_switch, "REPORT_TIMEOUT_S", 0.1, raising=False)
    desk = Desk()
    gate = desk.gates["apply"] = threading.Event()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        reply = await result(ws)
        assert (reply["result"], reply.get("change_detail")) == ("failed", "unverified")
        await send(ws, type="set_display_config", action="disable", id=LEFT.id)
        assert (await result(ws))["result"] == "busy"  # Windows is still at it
        assert desk.log.count("apply") == 1 and "restore" not in desk.log
        gate.set()
        reply = await result(ws)  # told again once it is really over
        assert (reply["result"], reply.get("change_detail")) == ("reverted", None)
        assert shown(reply) == desk.on == ALL
        assert desk.most_changing == 1


# ---- what Windows made of the change (R8 D2, D3) ----------------------------------------------------

@reproduced
async def test_extend_that_shows_up_late_still_gets_its_countdown(
        make_server: ServerFactory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr(display_switch, "SETTLE_S", 2.0, raising=False)
    desk = Desk()
    desk.displays, desk.lag_s = [MAIN], 0.1
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="extend_all")
        reply = await result(ws)
        assert reply["result"] == "pending" and shown(reply) == desk.on == ALL


async def test_extend_that_recalls_the_same_two_of_three_changes_nothing(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.displays = desk.all_displays = [LEFT, MAIN]  # the TV is connected, but Windows leaves it off
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="extend_all")
        reply = await result(ws)
        assert (reply["result"], shown(reply)) == ("no_change", [LEFT.id, MAIN.id])
        assert not srv.display_guard.pending and "restore" not in desk.log


@reproduced
@pytest.mark.parametrize("ignored", [False, True])
async def test_change_windows_did_not_carry_out_gets_no_countdown(make_server: ServerFactory,  # noqa: F811
                                                                  ignored: bool) -> None:
    desk = Desk()

    def windows_knows_better() -> None:
        desk.displays = list(MOCK_DISPLAYS) if ignored else [LEFT, TV]

    desk.after_apply = windows_knows_better
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        reply = await result(ws)
        assert (reply["result"], reply.get("change_detail")) == ("failed", None)
        assert shown(reply) == desk.on == ALL


# ---- the session and the cursor ----------------------------------------------------------------------

@reproduced
async def test_a_new_pin_undoes_the_change_at_once(make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await tv_only(ws)
        srv.pin_changed()  # 4001: this phone can't answer any more
        await until(lambda: desk.on == ALL, timeout=2)
    assert desk.committed == 0


@reproduced
async def test_failed_change_never_leaves_the_cursor_locked_off_screen(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    desk.half_applied, desk.restore_error = True, OSError("refused")
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="focus_display", id=LEFT.id, lock=True)
        assert (await result(ws))["locked"] == LEFT.id
        await send(ws, type="set_display_config", action="only", id=TV.id)
        reply = await result(ws)
        assert reply["locked"] is None and srv.input.lock is None  # type: ignore[attr-defined]


async def test_the_pointer_keeps_moving_while_windows_is_busy(
        make_server: ServerFactory) -> None:  # noqa: F811
    desk = Desk()
    gate = desk.gates["apply"] = threading.Event()
    srv = await make_server(desk)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        await until(lambda: "apply" in desk.log)
        srv.input.cursor = (100, 100)  # type: ignore[attr-defined]
        for _ in range(20):
            await send(ws, type="move", dx=2.0, dy=0.0, dt=8)
        await until(lambda: srv.input.cursor_position() != (100, 100), timeout=1)
        assert desk.on == ALL
        gate.set()
        assert (await result(ws))["result"] == "pending"
