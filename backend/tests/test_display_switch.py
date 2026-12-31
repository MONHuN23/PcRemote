"""M5.3 guarded display switching: protocol, pure CCD planning, guard timing, server flow."""
from __future__ import annotations

import asyncio
import json
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection, connect

from pcremote import win32_display as wd
from pcremote import win32_display_switch as ws_
from pcremote.config import ServerConfig
from pcremote.display_backend import (
    MOCK_DISPLAYS,
    DisplayChangeError,
    MockDisplayController,
    check_change,
    layout_after,
)
from pcremote.input_backend import LoggingMockInputController
from pcremote.protocol import (
    ConfirmDisplayChangeMessage,
    DisplayChangePendingMessage,
    DisplaysMessage,
    ProtocolError,
    SetDisplayConfigMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer

LEFT, MAIN, TV = MOCK_DISPLAYS


# ---- protocol ------------------------------------------------------------------

def test_parse_set_display_config() -> None:
    assert parse_client_message('{"type":"set_display_config","action":"extend_all"}') == \
        SetDisplayConfigMessage("extend_all")
    msg = parse_client_message('{"type":"set_display_config","action":"only","id":"a-1"}')
    assert msg == SetDisplayConfigMessage("only", "a-1")
    assert parse_client_message(serialize_client_message(msg)) == msg
    for bad in ('{"type":"set_display_config","action":"only"}',  # id required
                '{"type":"set_display_config","action":"explode","id":"x"}',
                '{"type":"set_display_config"}'):
        with pytest.raises(ProtocolError):
            parse_client_message(bad)


def test_parse_confirm_and_pending_round_trip() -> None:
    assert parse_client_message('{"type":"confirm_display_change"}') == ConfirmDisplayChangeMessage(True)
    msg = parse_client_message('{"type":"confirm_display_change","keep":false}')
    assert msg == ConfirmDisplayChangeMessage(False)
    assert parse_client_message(serialize_client_message(msg)) == msg
    with pytest.raises(ProtocolError):
        parse_client_message('{"type":"confirm_display_change","keep":"yes"}')
    pending = DisplayChangePendingMessage(15)
    assert json.loads(serialize_server_message(pending)) == {
        "type": "display_change_pending", "seconds": 15}
    assert parse_server_message(serialize_server_message(pending)) == pending
    exact = DisplayChangePendingMessage(15, remaining_ms=14_980)
    assert parse_server_message(serialize_server_message(exact)) == exact


def test_change_detail_is_left_out_unless_there_is_one() -> None:
    plain = DisplaysMessage(True, MOCK_DISPLAYS, None, "reverted")
    assert "change_detail" not in json.loads(serialize_server_message(plain))
    for detail in ("expired", "screens_changed", "temporary", "not_restored", "unverified"):
        msg = DisplaysMessage(True, MOCK_DISPLAYS, None, "failed", change_detail=detail)
        assert parse_server_message(serialize_server_message(msg)) == msg
    with pytest.raises(ProtocolError):
        parse_server_message('{"type":"displays","available":true,"displays":[],"locked":null,'
                             '"result":"failed","change_detail":"fine"}')


# ---- pure rules ----------------------------------------------------------------

def test_check_change_rules() -> None:
    d = list(MOCK_DISPLAYS)
    assert check_change(d, "extend_all", None) is None
    assert check_change(d, "only", "nope") == "not_found"
    assert check_change(d, "only", TV.id) is None
    assert check_change(d, "disable", TV.id) is None
    assert check_change(d, "set_primary", MAIN.id) == "no_change"
    assert check_change(d, "set_primary", TV.id) is None
    assert check_change([MAIN], "disable", MAIN.id) == "last_display"  # never zero displays
    assert check_change([MAIN], "only", MAIN.id) == "no_change"


def test_layout_after_shifts_every_display_to_the_new_primary() -> None:
    out = layout_after(MOCK_DISPLAYS, "set_primary", TV.id)
    pos = {d.id: (d.x, d.y, d.primary) for d in out}
    assert pos == {LEFT.id: (-5120, 0, False), MAIN.id: (-2560, 0, False), TV.id: (0, 0, True)}
    only = layout_after(MOCK_DISPLAYS, "only", TV.id)
    assert [(d.id, d.x, d.y, d.primary) for d in only] == [(TV.id, 0, 0, True)]
    # disabling the primary promotes the top-left-most remaining display to (0, 0)
    out = layout_after(MOCK_DISPLAYS, "disable", MAIN.id)
    assert [(d.id, d.x, d.primary) for d in out] == [(LEFT.id, 0, True), (TV.id, 5120, False)]
    with pytest.raises(DisplayChangeError) as err:
        layout_after([MAIN], "disable", MAIN.id)
    assert err.value.result == "last_display"


# ---- CCD planning (ctypes structs, runs on every platform) ----------------------

def _ccd_desk() -> tuple[list[Any], list[Any]]:
    """3 active paths: sources at -2560 / 0 / +2560, target modes after the source modes."""
    paths, modes = [], []
    for i, x in enumerate((-2560, 0, 2560)):
        src = wd.DISPLAYCONFIG_MODE_INFO()
        src.infoType, src.id = ws_.MODE_INFO_TYPE_SOURCE, i
        src.sourceMode.width, src.sourceMode.height = 2560, 1440
        src.sourceMode.position.x, src.sourceMode.position.y = x, 0
        tgt = wd.DISPLAYCONFIG_MODE_INFO()
        tgt.infoType, tgt.id = 2, 100 + i
        modes += [src, tgt]
        p = wd.DISPLAYCONFIG_PATH_INFO()
        p.sourceInfo.id, p.sourceInfo.modeInfoIdx = i, 2 * i
        p.targetInfo.id, p.targetInfo.modeInfoIdx = 100 + i, 2 * i + 1
        paths.append(p)
    return paths, modes


def _pos(paths: list[Any], modes: list[Any]) -> list[tuple[int, int]]:
    return [(modes[p.sourceInfo.modeInfoIdx].sourceMode.position.x,
             modes[p.sourceInfo.modeInfoIdx].sourceMode.position.y) for p in paths]


def _id(i: int) -> str:
    return wd.path_id(0, 100 + i)


def test_plan_set_primary_shifts_all_three_sources() -> None:
    paths, modes = _ccd_desk()
    new_paths, new_modes = ws_.plan_config(paths, modes, "set_primary", _id(2))
    assert _pos(new_paths, new_modes) == [(-5120, 0), (-2560, 0), (0, 0)]
    assert len(new_paths) == 3 and len(new_modes) == 6
    assert _pos(paths, modes) == [(-2560, 0), (0, 0), (2560, 0)]  # input untouched


def test_plan_only_keeps_one_path_compacts_modes_and_moves_it_to_origin() -> None:
    paths, modes = _ccd_desk()
    new_paths, new_modes = ws_.plan_config(paths, modes, "only", _id(2))
    assert len(new_paths) == 1 and len(new_modes) == 2
    assert (new_paths[0].sourceInfo.modeInfoIdx, new_paths[0].targetInfo.modeInfoIdx) == (0, 1)
    assert _pos(new_paths, new_modes) == [(0, 0)]
    assert new_modes[1].id == 102  # the TV's own target mode came along


def test_plan_disable_primary_and_last_display() -> None:
    paths, modes = _ccd_desk()
    new_paths, new_modes = ws_.plan_config(paths, modes, "disable", _id(1))  # the primary
    assert _pos(new_paths, new_modes) == [(0, 0), (5120, 0)]
    new_paths, new_modes = ws_.plan_config(paths, modes, "disable", _id(2))  # primary stays
    assert _pos(new_paths, new_modes) == [(-2560, 0), (0, 0)]
    one_paths, one_modes = ws_.plan_config(paths, modes, "only", _id(0))
    with pytest.raises(DisplayChangeError) as err:
        ws_.plan_config(one_paths, one_modes, "disable", _id(0))
    assert err.value.result == "last_display"
    with pytest.raises(DisplayChangeError) as err:
        ws_.plan_config(paths, modes, "only", "ffff-ffff")
    assert err.value.result == "not_found"


class FakeUser32:
    """Records SetDisplayConfig calls; ``fail_on`` makes the call with that flag fail."""

    def __init__(self, fail_on: int = 0) -> None:
        self.calls: list[tuple[int, int, int]] = []
        self.fail_on = fail_on
        self.paths, self.modes = _ccd_desk()

    def SetDisplayConfig(self, n_p: Any, _p: Any, n_m: Any, _m: Any, flags: Any) -> int:
        self.calls.append((n_p.value, n_m.value, flags.value))
        return 87 if flags.value & self.fail_on else 0


class FakeProvider:
    def __init__(self, user32: FakeUser32) -> None:
        self.user32 = user32

    def _query_config(self) -> tuple[list[Any], list[Any]]:
        return self.user32.paths, self.user32.modes


def test_apply_validates_before_applying_and_restore_uses_snapshot() -> None:
    u = FakeUser32()
    prov = FakeProvider(u)
    snap = ws_.snapshot(prov)
    ws_.apply_change(prov, "only", _id(2))
    assert [c[2] & (ws_.SDC_VALIDATE | ws_.SDC_APPLY) for c in u.calls] == [ws_.SDC_VALIDATE, ws_.SDC_APPLY]
    assert all(c[2] & ws_.SDC_USE_SUPPLIED_DISPLAY_CONFIG and c[0] == 1 for c in u.calls)
    ws_.restore(prov, snap)
    assert u.calls[-1][:2] == (3, 6) and u.calls[-1][2] & ws_.SDC_APPLY
    ws_.apply_change(prov, "extend_all", None)
    assert u.calls[-1] == (0, 0, ws_.SDC_APPLY | ws_.SDC_TOPOLOGY_EXTEND)


def test_validate_failure_is_rejected_and_never_applied() -> None:
    u = FakeUser32(fail_on=ws_.SDC_VALIDATE)
    with pytest.raises(DisplayChangeError) as err:
        ws_.apply_change(FakeProvider(u), "set_primary", _id(2))
    assert err.value.result == "rejected"
    assert len(u.calls) == 1 and u.calls[0][2] & ws_.SDC_VALIDATE  # no SDC_APPLY call


# ---- server flow -----------------------------------------------------------------

ServerFactory = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def make_server() -> AsyncIterator[ServerFactory]:
    servers: list[PcRemoteServer] = []

    async def factory(provider: Any, revert_after: float | None = None) -> PcRemoteServer:
        cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=False, dry_run=True)
        srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC", displays=provider)
        if revert_after is not None:
            srv.display_guard.revert_after = revert_after
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


async def session(srv: PcRemoteServer) -> ClientConnection:
    ws = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    assert json.loads(await ws.recv())["type"] == "hello"
    assert json.loads(await ws.recv())["type"] == "auth_ok"
    return ws


async def recv(ws: ClientConnection) -> dict[str, Any]:
    return json.loads(await asyncio.wait_for(ws.recv(), 5))


async def send(ws: ClientConnection, **msg: Any) -> None:
    await ws.send(json.dumps(msg))


async def test_tv_only_then_confirm_keeps_it(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        pending = await recv(ws)
        assert 14_000 < pending.pop("remaining_ms") <= 15_000
        assert pending == {"type": "display_change_pending", "seconds": 15}
        reply = await recv(ws)
        assert reply["type"] == "displays" and reply["result"] == "pending"
        assert [(d["id"], d["x"], d["primary"]) for d in reply["displays"]] == [(TV.id, 0, True)]
        await send(ws, type="confirm_display_change")
        reply = await recv(ws)
        assert reply["result"] == "confirmed" and len(reply["displays"]) == 1
        assert not srv.display_guard.pending
    assert provider.restored == 0 and [d.id for d in provider.displays] == [TV.id]


async def test_unconfirmed_change_reverts_after_the_timeout(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider, revert_after=0.15)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        assert (await recv(ws))["type"] == "display_change_pending"
        assert (await recv(ws))["result"] == "pending"
        reply = await recv(ws)  # the timer fires: layout restored, phone told
        assert reply["result"] == "reverted" and len(reply["displays"]) == 3
    assert provider.restored == 1 and [d.id for d in provider.displays] == [LEFT.id, MAIN.id, TV.id]


async def test_explicit_revert_and_second_change_while_pending(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="set_primary", id=TV.id)
        await recv(ws), await recv(ws)
        await send(ws, type="set_display_config", action="disable", id=LEFT.id)
        reply = await recv(ws)
        assert reply["result"] == "busy" and len(provider.applied) == 1
        await send(ws, type="confirm_display_change", keep=False)
        reply = await recv(ws)
        assert reply["result"] == "reverted"
        assert next(d for d in reply["displays"] if d["id"] == MAIN.id)["primary"] is True
        await send(ws, type="confirm_display_change")  # nothing pending any more
        assert (await recv(ws))["result"] == "no_change"


async def test_disconnect_and_takeover_revert_a_pending_change(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    a = await session(srv)
    await send(a, type="set_display_config", action="only", id=TV.id)
    await recv(a), await recv(a)
    await a.close()
    for _ in range(100):
        if provider.restored:
            break
        await asyncio.sleep(0.02)
    assert provider.restored == 1 and len(provider.displays) == 3

    b = await session(srv)
    await send(b, type="set_display_config", action="disable", id=LEFT.id)
    await recv(b), await recv(b)
    c = await session(srv)  # takeover (4002) must also undo b's unconfirmed change
    for _ in range(100):  # the undo runs in the background, the new phone is not kept waiting
        if provider.restored == 2:
            break
        await asyncio.sleep(0.02)
    assert provider.restored == 2 and len(provider.displays) == 3
    await b.close()
    await c.close()


async def test_rejections_and_unsupported_provider(make_server: ServerFactory) -> None:
    provider = MockDisplayController([MAIN])
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="disable", id=MAIN.id)
        assert (await recv(ws))["result"] == "last_display"
        await send(ws, type="set_display_config", action="only", id="ghost")
        assert (await recv(ws))["result"] == "not_found"
        provider.fail_apply = "rejected"
        await send(ws, type="set_display_config", action="extend_all")
        reply = await recv(ws)
        assert reply["result"] == "rejected" and not srv.display_guard.pending
    assert provider.applied == [] and provider.restored == 0

    class ReadOnly:
        def list_displays(self, *, refresh_brightness: bool = True) -> list[Any]:
            return list(MOCK_DISPLAYS)

    srv2 = await make_server(ReadOnly())
    async with await session(srv2) as ws:
        await send(ws, type="set_display_config", action="extend_all")
        assert (await recv(ws))["result"] == "unavailable"


# ---- audit fixes (BE-31..34, SEC-19) ---------------------------------------------

class SlowHalf(MockDisplayController):
    """Changes the layout and then reports an error; restore can be slow."""

    def __init__(self, *, half: bool = False, restore_s: float = 0.0) -> None:
        super().__init__()
        self.half, self.restore_s = half, restore_s

    def apply_change(self, action: str, display_id: str | None, cancel: Any = None) -> None:
        super().apply_change(action, display_id, cancel)
        if self.half:
            raise DisplayChangeError("failed", "SetDisplayConfig(apply) failed")

    def restore_config(self, snapshot: Any) -> None:
        import time

        time.sleep(self.restore_s)
        super().restore_config(snapshot)


async def test_failed_apply_is_restored_but_a_rejection_is_not(make_server: ServerFactory) -> None:
    provider = SlowHalf(half=True)
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        reply = await recv(ws)
        assert reply["result"] == "failed" and not srv.display_guard.pending
    assert provider.restored == 1 and len(provider.displays) == 3

    refused = MockDisplayController()
    refused.fail_apply = "rejected"
    srv = await make_server(refused)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        assert (await recv(ws))["result"] == "rejected"
    assert refused.restored == 0


async def test_takeover_does_not_wait_for_a_slow_restore(make_server: ServerFactory) -> None:
    provider = SlowHalf(restore_s=1.0)
    srv = await make_server(provider)
    a = await session(srv)
    await send(a, type="set_display_config", action="only", id=TV.id)
    await recv(a), await recv(a)
    loop = asyncio.get_running_loop()
    t0 = loop.time()
    b = await session(srv)  # auth_ok must not wait for the 1 s restore
    assert loop.time() - t0 < 0.5
    # the new phone is told when the layout is back, and a change right after sees it
    reply = await recv(b)
    assert reply["type"] == "displays" and reply["result"] == "reverted" and len(reply["displays"]) == 3
    assert provider.restored == 1
    await send(b, type="set_display_config", action="only", id=LEFT.id)
    assert (await recv(b))["type"] == "display_change_pending"
    await a.close()
    await b.close()


async def test_stop_waits_for_the_display_restore(make_server: ServerFactory) -> None:
    provider = SlowHalf(restore_s=1.0)
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        await recv(ws), await recv(ws)
        assert srv.display_guard.pending
        await srv.stop()
    assert provider.restored == 1 and not srv.display_guard.pending


async def test_extend_all_with_nothing_to_change_has_no_countdown(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="extend_all")
        reply = await recv(ws)
        assert reply["type"] == "displays" and reply["result"] == "no_change"
        assert not srv.display_guard.pending
        await send(ws, type="set_display_config", action="only", id=TV.id)  # then it does count
        assert (await recv(ws))["type"] == "display_change_pending"
        await recv(ws)
        await send(ws, type="set_display_config", action="extend_all")
        assert (await recv(ws))["result"] == "busy"


async def test_lock_made_during_the_countdown_follows_the_reverted_layout(
        make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider, revert_after=0.4)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="set_primary", id=TV.id)
        await recv(ws), await recv(ws)
        await send(ws, type="focus_display", id=TV.id, lock=True)
        while (reply := await recv(ws))["type"] != "displays" or reply["result"] != "ok":
            pass
        reply = await recv(ws)  # timer: reverted
        assert reply["result"] == "reverted"
        tv = next(d for d in reply["displays"] if d["id"] == TV.id)
        lock = srv.input.lock  # type: ignore[attr-defined]
        assert lock is None or lock[0] == tv["x"]


async def test_only_the_changing_session_confirms_and_keep_saves(make_server: ServerFactory) -> None:
    provider = MockDisplayController()
    srv = await make_server(provider)
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        await recv(ws), await recv(ws)
        assert not srv.display_guard.confirm(True, object())  # someone else
        assert provider.committed == 0 and srv.display_guard.pending
        await send(ws, type="confirm_display_change")
        assert (await recv(ws))["result"] == "confirmed"
        assert provider.committed == 1
    # a revert never saves
    provider2 = MockDisplayController()
    srv2 = await make_server(provider2)
    async with await session(srv2) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        await recv(ws), await recv(ws)
        await send(ws, type="confirm_display_change", keep=False)
        assert (await recv(ws))["result"] == "reverted"
    assert provider2.committed == 0


async def test_keep_still_confirms_when_saving_fails(make_server: ServerFactory) -> None:
    class NoSave(MockDisplayController):
        def commit_config(self, snapshot: Any) -> None:
            raise OSError("save refused")

    srv = await make_server(NoSave())
    async with await session(srv) as ws:
        await send(ws, type="set_display_config", action="only", id=TV.id)
        await recv(ws), await recv(ws)
        await send(ws, type="confirm_display_change")
        assert (await recv(ws))["result"] == "confirmed"


def test_trial_layout_is_not_saved_until_commit() -> None:
    u = FakeUser32()
    prov = FakeProvider(u)
    snap = ws_.snapshot(prov)
    ws_.apply_change(prov, "only", _id(2))
    ws_.restore(prov, snap)
    assert all(not c[2] & ws_.SDC_SAVE_TO_DATABASE for c in u.calls)  # validate, apply, restore
    ws_.commit_config(prov, snap)
    assert u.calls[-1][2] & ws_.SDC_SAVE_TO_DATABASE and u.calls[-1][2] & ws_.SDC_APPLY


def test_cancelled_apply_never_reaches_set_display_config() -> None:
    import threading

    u = FakeUser32()
    cancel = threading.Event()
    cancel.set()
    with pytest.raises(DisplayChangeError):
        ws_.apply_change(FakeProvider(u), "only", _id(2), cancel)
    assert all(c[2] & ws_.SDC_VALIDATE for c in u.calls)  # validated at most, never applied
