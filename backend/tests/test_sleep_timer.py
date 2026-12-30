"""The PC's sleep timer: its rules with a fake clock, and the phone's side over real sockets.

No real power action: ``MockPower`` only takes notes.
"""
from __future__ import annotations

import asyncio
import json
from collections.abc import AsyncIterator, Awaitable, Callable
from pathlib import Path
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection

from pcremote import power as power_mod
from pcremote import sleep_timer as st
from pcremote.config import ConfigError, ServerConfig, config_from_dict, config_to_dict, load_config
from pcremote.input_backend import LoggingMockInputController
from pcremote.power import MockPower, PowerControl
from pcremote.protocol import (
    AuthOkMessage,
    ProtocolError,
    TimerCancelMessage,
    TimerGetMessage,
    TimerInfo,
    TimerOutcome,
    TimerSetMessage,
    TimerStateMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer
from pcremote.sleep_clock import SystemClock
from pcremote.sleep_timer import SleepTimer
from test_server import PIN, login, recv_json, send_json, sync, wait_closed, ws_connect


class FakeClock:
    def __init__(self) -> None:
        self.up, self.asleep, self.day = 1000.0, 0.0, 1_800_000_000.0

    def elapsed(self) -> float:
        return self.up + self.asleep

    def awake(self) -> float:
        return self.up

    def wall(self) -> float:
        return self.day + self.elapsed()

    def run(self, seconds: float) -> None:
        self.up += seconds

    def sleep(self, seconds: float) -> None:
        self.asleep += seconds


class TimedPower(MockPower):
    """Sleeps on the fake clock, like a real PC, unless told otherwise."""

    def __init__(self, clock: FakeClock) -> None:
        super().__init__()
        self.clock, self.sleeps, self.says, self.result = clock, 3600.0, True, "ok"
        self.can = True

    def suspend(self) -> bool:
        super().suspend()
        self.clock.sleep(self.sleeps)
        return self.says

    def can_hibernate(self) -> bool:
        return self.can

    def hibernate(self) -> bool:
        super().hibernate()
        self.clock.sleep(self.sleeps)
        return self.says

    def end(self, restart: bool) -> str:
        super().end(restart)
        return self.result


class Rig:
    """A timer with fake everything. Its own loop looks only once per command: tests call ``check``."""

    def __init__(self, path: Path) -> None:
        self.path, self.clock = path, FakeClock()
        self.provider = TimedPower(self.clock)
        self.power = PowerControl(self.provider)
        self.allowed, self.skip, self.changes = True, None, 0
        self.timer = self.new()

    def new(self) -> SleepTimer:
        def changed() -> None:
            self.changes += 1

        return SleepTimer(self.power, self.path, allowed=lambda: self.allowed, skip=lambda: self.skip,
                          on_change=changed, clock=self.clock)

    def saved(self) -> dict[str, Any]:
        return json.loads(self.path.read_text())["sleep_timer"]

    @property
    def last(self) -> str | None:
        return self.timer.last.result if self.timer.last is not None else None


@pytest.fixture
async def rig(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> AsyncIterator[Rig]:
    monkeypatch.setattr(st, "CHECK_S", 1000.0)
    monkeypatch.setattr(st, "ANNOUNCE_S", 0.0)
    monkeypatch.setattr(st, "SHUTDOWN_PROOF_S", 1000.0)
    path = tmp_path / "config.json"
    path.write_text(json.dumps({"pin": PIN, "ws_port": 9999, "own_key": {"kept": True}}))
    r = Rig(path)
    await r.timer.start()
    yield r
    await r.timer.close()


async def running(rig: Rig, action: str = "sleep", seconds: int = 600) -> TimerInfo:
    assert await rig.timer.set(action, seconds) == "ok"
    info = rig.timer.info()
    assert info is not None
    return info


async def over(rig: Rig) -> None:
    async with asyncio.timeout(3):
        while rig.timer.active:
            await asyncio.sleep(0.01)


# ---- one countdown -----------------------------------------------------------------

@pytest.mark.parametrize(("action", "call"), [
    ("sleep", "sleep"), ("hibernate", "hibernate"), ("shutdown", "shutdown")])
async def test_it_acts_once_when_the_time_is_up(rig: Rig, action: str, call: str) -> None:
    info = await running(rig, action)
    assert (info.state, info.action, info.seconds, info.remaining_ms) == ("running", action, 600, 600_000)
    rig.clock.run(599.9)
    await rig.timer.check()
    assert rig.provider.calls == [] and rig.timer.active
    rig.clock.run(0.2)
    await asyncio.gather(rig.timer.check(), rig.timer.check(), rig.timer.check())
    await over(rig)  # the timer's own loop may have been first
    assert rig.provider.calls == [call]
    assert rig.last == ("accepted" if action == "shutdown" else "done")
    assert not rig.timer.active and rig.timer.info() is None
    await rig.timer.check()
    assert rig.provider.calls == [call]


async def test_its_own_loop_ends_it_without_any_help(rig: Rig, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(st, "CHECK_S", 0.01)
    await running(rig, seconds=1)
    rig.clock.run(1)
    await over(rig)
    assert rig.provider.calls == ["sleep"]
    await running(rig, seconds=1)  # and the loop comes back for the next one
    rig.clock.run(1)
    await over(rig)
    assert rig.provider.calls == ["sleep", "sleep"]


async def test_time_of_day_changes_nothing(rig: Rig) -> None:
    await running(rig)
    for jump in (90_000, -200_000):  # clock set, summer time, another time zone
        rig.clock.day += jump
        await rig.timer.check()
        info = rig.timer.info()
        assert info is not None and info.remaining_ms == 600_000
    assert rig.provider.calls == []


async def test_waking_up_early_goes_on_with_what_is_left(rig: Rig) -> None:
    await running(rig)
    rig.clock.sleep(400)
    await rig.timer.check()
    info = rig.timer.info()
    assert info is not None and info.remaining_ms == 200_000
    rig.clock.run(200)
    await rig.timer.check()
    assert rig.provider.calls == ["sleep"]


@pytest.mark.parametrize("asleep", [601, 599 + 2, 30_000])
async def test_sleeping_through_the_end_is_a_miss(rig: Rig, asleep: int) -> None:
    """Even if the PC wakes up within the grace time: nobody expects it to go off again."""
    await running(rig)
    rig.clock.sleep(asleep)
    await rig.timer.check()
    assert rig.last == "missed" and rig.provider.calls == [] and not rig.timer.active


async def test_a_late_check_runs_within_the_grace_time_only(rig: Rig) -> None:
    await running(rig)
    rig.clock.run(604)
    await rig.timer.check()
    assert rig.provider.calls == ["sleep"]
    await running(rig)
    rig.clock.run(606)
    await rig.timer.check()
    assert rig.last == "missed" and rig.provider.calls == ["sleep"]


async def test_the_pc_falls_asleep_while_the_start_is_saved(rig: Rig, monkeypatch: pytest.MonkeyPatch) -> None:
    await running(rig, "shutdown")
    rig.clock.run(600)
    save = st.update_config_file

    def slow(path: Path, changes: dict[str, Any]) -> None:
        save(path, changes)
        if changes["sleep_timer"].get("state") == "executing":
            rig.clock.sleep(3)

    monkeypatch.setattr(st, "update_config_file", slow)
    await rig.timer.check()
    assert rig.last == "missed" and rig.provider.calls == []


# ---- what may stop it --------------------------------------------------------------

async def test_permission_taken_away(rig: Rig) -> None:
    await running(rig)
    rig.allowed = False
    await rig.timer.check()  # long before the end
    assert rig.last == "revoked" and not rig.timer.active
    assert await rig.timer.set("sleep", 5) == "disabled"
    rig.allowed = True
    await running(rig)
    rig.timer.revoke()  # a new PIN
    await rig.timer.check()
    assert rig.last == "revoked"
    await running(rig)  # one started after the change is fine
    await rig.timer.check()
    assert rig.timer.active


async def test_a_new_pin_while_a_command_waits(rig: Rig) -> None:
    async with rig.timer._lock:
        call = asyncio.create_task(rig.timer.set("sleep", 5))
        await asyncio.sleep(0)
        rig.timer.revoke()
    assert await call == "disabled" and not rig.timer.active


async def test_a_display_question_or_another_command_wins(rig: Rig) -> None:
    await running(rig, "shutdown")
    rig.clock.run(600)
    rig.skip = "display_trial"
    await rig.timer.check()
    assert rig.last == "display_trial"
    rig.skip = None
    await running(rig, "shutdown")
    rig.clock.run(600)
    rig.power._busy = True
    await rig.timer.check()
    assert rig.last == "busy" and rig.provider.calls == []


async def test_permission_ends_while_the_start_is_saved(rig: Rig, monkeypatch: pytest.MonkeyPatch) -> None:
    await running(rig, "shutdown")
    rig.clock.run(600)
    save = st.update_config_file

    def revoking(path: Path, changes: dict[str, Any]) -> None:
        save(path, changes)
        rig.allowed = False

    monkeypatch.setattr(st, "update_config_file", revoking)
    await rig.timer.check()
    assert rig.last == "revoked" and rig.provider.calls == []


# ---- what Windows says -------------------------------------------------------------

@pytest.mark.parametrize("answer", ["failed", "other_users", "locked"])
async def test_a_refused_shutdown(rig: Rig, answer: str) -> None:
    rig.provider.result = answer
    await running(rig, "shutdown", 1)
    rig.clock.run(1)
    await rig.timer.check()
    assert rig.last == answer and rig.provider.calls == ["shutdown"]


async def test_a_shutdown_that_gets_stuck(rig: Rig, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(st, "SHUTDOWN_PROOF_S", 0.05)
    await running(rig, "shutdown", 1)
    rig.clock.run(1)
    await rig.timer.check()
    assert rig.last == "accepted" == rig.saved()["last"]["result"]
    changes = rig.changes
    await asyncio.sleep(0.3)
    assert rig.last == "blocked" == rig.saved()["last"]["result"] and rig.changes == changes + 1


@pytest.mark.parametrize("action", ["sleep", "hibernate"])
async def test_sleep_that_fails_or_leaves_no_trace(rig: Rig, action: str, monkeypatch: pytest.MonkeyPatch) -> None:
    rig.provider.says, rig.provider.sleeps = False, 0
    await running(rig, action, 1)
    rig.clock.run(1)
    await rig.timer.check()
    assert rig.last == "failed"
    monkeypatch.setattr(st, "SLEEP_PROOF_S", 0.0)
    rig.provider.says = True
    await running(rig, action, 1)
    rig.clock.run(1)
    await rig.timer.check()
    assert rig.last == "unverified"
    assert "shutdown" not in rig.provider.calls  # never instead


async def test_hibernation_switched_off_since_the_start(rig: Rig) -> None:
    await running(rig, "hibernate", 1)
    rig.provider.can = False
    rig.clock.run(1)
    await rig.timer.check()
    assert rig.last == "unavailable" and rig.provider.calls == []


async def test_only_what_the_pc_offers(tmp_path: Path) -> None:
    rig = Rig(tmp_path / "config.json")
    rig.provider.can = False
    rig.power = PowerControl(rig.provider)
    rig.timer = rig.new()
    assert rig.timer.actions == ("sleep", "shutdown")
    assert [await rig.timer.set(a, 5) for a in ("hibernate", "restart", "lock", "x")] == ["unavailable"] * 4
    assert not SleepTimer(rig.power, None, allowed=lambda: True).supported  # nowhere to write it down
    assert not SleepTimer(PowerControl(None), rig.path, allowed=lambda: True).supported


# ---- edits -------------------------------------------------------------------------

async def test_replace_and_cancel_need_the_latest_revision(rig: Rig) -> None:
    first = await running(rig)
    assert await rig.timer.set("sleep", 5) == "stale"  # never silently over another one
    assert await rig.timer.set("shutdown", 60, first.id, first.revision) == "ok"
    second = rig.timer.info()
    assert second is not None and (second.id, second.revision) == (first.id, first.revision + 1)
    assert (second.action, second.remaining_ms) == ("shutdown", 60_000)
    assert await rig.timer.set("sleep", 5, first.id, first.revision) == "stale"
    assert await rig.timer.cancel(first.id, first.revision) == "stale"
    assert await rig.timer.cancel("other", second.revision) == "stale"
    assert await rig.timer.cancel(second.id, second.revision) == "ok"
    assert rig.last == "canceled" and await rig.timer.cancel(second.id, second.revision) == "stale"
    assert await rig.timer.set("sleep", 5, second.id, second.revision) == "stale"  # nothing to replace
    third = await running(rig)
    assert third.id != second.id and third.revision > second.revision


async def test_of_two_edits_at_once_one_wins(rig: Rig) -> None:
    info = await running(rig)
    results = await asyncio.gather(*(rig.timer.set("sleep", n, info.id, info.revision) for n in (60, 120)))
    assert results == ["ok", "stale"]
    info = rig.timer.info()
    assert info is not None and info.seconds == 60
    results = await asyncio.gather(rig.timer.cancel(info.id, info.revision),
                                   rig.timer.set("sleep", 9, info.id, info.revision))
    assert results == ["ok", "stale"] and not rig.timer.active


async def test_too_late_to_change(rig: Rig) -> None:
    info = await running(rig)
    rig.clock.run(600)  # the time is up, the check just hasn't come
    assert await rig.timer.cancel(info.id, info.revision) == "too_late"
    assert await rig.timer.set("sleep", 5, info.id, info.revision) == "too_late"
    during: list[Any] = []
    loop = asyncio.get_running_loop()

    def suspend() -> bool:
        during.append(rig.timer.info())
        for call in (rig.timer.cancel(info.id, info.revision), rig.timer.set("sleep", 5, info.id, info.revision)):
            during.append(asyncio.run_coroutine_threadsafe(call, loop).result(3))
        rig.clock.sleep(100)
        return True

    rig.provider.suspend = suspend  # type: ignore[method-assign]
    await rig.timer.check()
    assert (during[0].state, during[0].remaining_ms) == ("executing", 0)
    assert during[1:] == ["too_late", "too_late"] and rig.last == "done"


async def test_a_phone_that_was_replaced_changes_nothing(rig: Rig) -> None:
    assert await rig.timer.set("sleep", 5, still=lambda: False) == "disabled"
    info = await running(rig)
    assert await rig.timer.cancel(info.id, info.revision, still=lambda: False) == "stale"
    assert rig.timer.info() == info


# ---- the record ----------------------------------------------------------------------

async def test_the_record_and_the_other_settings(rig: Rig) -> None:
    info = await running(rig)
    assert rig.saved() == {"revision": 1, "id": info.id, "state": "running", "action": "sleep",
                           "seconds": 600, "ends_at": round(rig.clock.wall() * 1000) + 600_000}
    await rig.timer.cancel(info.id, info.revision)
    data = json.loads(rig.path.read_text())
    assert data["own_key"] == {"kept": True} and data["ws_port"] == 9999
    assert data["sleep_timer"] == {"revision": 1, "last": {"action": "sleep", "result": "canceled",
                                                          "at": round(rig.clock.wall() * 1000)}}
    assert load_config(rig.path).pin == PIN


async def test_nothing_starts_that_could_not_be_saved(rig: Rig, monkeypatch: pytest.MonkeyPatch) -> None:
    def broken(path: Path, changes: dict[str, Any]) -> None:
        raise OSError("disk full")

    save = st.update_config_file
    monkeypatch.setattr(st, "update_config_file", broken)
    assert await rig.timer.set("sleep", 600) == "failed" and not rig.timer.active
    monkeypatch.setattr(st, "update_config_file", save)
    info = await running(rig)
    monkeypatch.setattr(st, "update_config_file", broken)
    assert await rig.timer.set("shutdown", 60, info.id, info.revision) == "failed"
    assert rig.timer.info() == info  # the old one goes on
    rig.clock.run(600)
    await rig.timer.check()
    assert rig.last == "not_saved" and rig.provider.calls == []
    monkeypatch.setattr(st, "update_config_file", save)
    info = await running(rig)
    monkeypatch.setattr(st, "update_config_file", broken)
    assert await rig.timer.cancel(info.id, info.revision) == "ok"  # stopping always works
    assert not rig.timer.active


@pytest.mark.parametrize(("state", "told"), [("running", "interrupted"), ("executing", "unverified")])
async def test_a_crash_is_told_and_never_made_up_for(rig: Rig, state: str, told: str) -> None:
    await running(rig, "shutdown", 60)
    record = {**rig.saved(), "state": state}
    data = json.loads(rig.path.read_text())
    rig.path.write_text(json.dumps({**data, "sleep_timer": record}))
    again = rig.new()
    await again.start()
    assert not again.active and again.last is not None and again.last.result == told
    rig.clock.run(100)
    await again.check()
    assert rig.provider.calls == [] and "state" not in rig.saved()
    assert await again.set("sleep", 5) == "ok"
    info = again.info()
    assert info is not None and info.revision == 2  # goes on counting
    await again.close()


async def test_closing_pcremote_ends_the_timer(rig: Rig) -> None:
    await running(rig)
    await rig.timer.close()
    assert rig.last == "interrupted" == rig.saved()["last"]["result"]
    assert await rig.timer.set("sleep", 5) == "disabled"


@pytest.mark.parametrize("record", [
    5, [], "running", {"state": "running"}, {"state": "running", "action": "restart"},
    {"revision": "7", "last": {"action": "sleep", "result": "exploded", "at": 1}},
    {"revision": True, "last": {"action": "sleep", "result": "done", "at": "now"}, "state": {}},
])
async def test_a_broken_record_is_ignored(rig: Rig, record: Any) -> None:
    rig.path.write_text(json.dumps({"pin": PIN, "sleep_timer": record}))
    timer = rig.new()
    await timer.start()
    assert timer.last is None and not timer.active
    assert await timer.set("sleep", 5) == "ok"
    await timer.close()
    rig.path.write_text("not json")
    timer = rig.new()
    await timer.start()
    assert await timer.set("sleep", 5) == "failed"


def test_config_switch_is_off_by_default() -> None:
    assert not ServerConfig().timer_enabled and not config_from_dict({}).timer_enabled
    assert config_from_dict(config_to_dict(ServerConfig(timer_enabled=True))).timer_enabled
    with pytest.raises(ConfigError):
        config_from_dict({"timer_enabled": 1})


def test_system_clock_moves() -> None:
    clock = SystemClock()
    assert 0 < clock.awake() <= clock.elapsed() + 1 and clock.wall() > 1.7e9


# ---- the wire ------------------------------------------------------------------------

@pytest.mark.parametrize("msg", [
    TimerGetMessage("a1"), TimerSetMessage("a-2", "sleep", 1), TimerSetMessage("a3", "hibernate", 86_400),
    TimerSetMessage("a4", "shutdown", 1800, "9f2c61ab", 7), TimerCancelMessage("a5", "9f2c61ab", 7)])
def test_requests_round_trip(msg: Any) -> None:
    assert parse_client_message(serialize_client_message(msg)) == msg


def test_answers_round_trip() -> None:
    for msg in (TimerStateMessage(()), AuthOkMessage("s", timer=()), AuthOkMessage("s", timer=("sleep",)),
                TimerStateMessage(("sleep",), TimerInfo("a", 2, "running", "sleep", 60, 59_000),
                                  TimerOutcome("shutdown", "blocked", 5), "r1", "ok")):
        assert parse_server_message(serialize_server_message(msg)) == msg
    assert "timer" not in json.loads(serialize_server_message(AuthOkMessage("s")))
    assert set(json.loads(serialize_server_message(TimerStateMessage(())))) == {"type", "actions", "timer", "last"}


GOOD = {"type": "timer_set", "request_id": "r", "action": "sleep", "seconds": 60}


@pytest.mark.parametrize("bad", [
    {"seconds": 0}, {"seconds": 86_401}, {"seconds": -5}, {"seconds": 60.0}, {"seconds": 1.5},
    {"seconds": True}, {"seconds": "60"}, {"seconds": None}, {"seconds": 10**30},
    {"action": "restart"}, {"action": "lock"}, {"action": None}, {"unit": "minutes"},
    {"id": "a"}, {"revision": 1}, {"id": "a", "revision": 0}, {"id": "a", "revision": True},
    {"id": "", "revision": 1}, {"id": "a" * 65, "revision": 1}, {"id": None, "revision": None},
    {"request_id": ""}, {"request_id": "a b"}, {"request_id": "x" * 65}, {"request_id": 5},
    {"type": "timer_get"}, {"type": "timer_cancel"},
    {"type": "timer_cancel", "id": "a", "revision": 1},
])
def test_bad_requests(bad: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps({**GOOD, **bad}))
    assert err.value.code == "INVALID_PAYLOAD"


# ---- phones --------------------------------------------------------------------------

Serve = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def serve(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> AsyncIterator[Serve]:
    monkeypatch.setattr(st, "CHECK_S", 0.02)
    monkeypatch.setattr(st, "ANNOUNCE_S", 0.02)
    monkeypatch.setattr(power_mod, "SLEEP_DELAY_S", 0.02)
    servers: list[PcRemoteServer] = []

    async def factory(**config: Any) -> PcRemoteServer:
        path = tmp_path / "config.json"
        clock = FakeClock()
        cfg = ServerConfig(**{"host": "127.0.0.1", "ws_port": 0, "pin": PIN, "timer_enabled": True,
                              "config_path": path, **config})
        srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC", auth_fail_delay=0.01,
                             power=TimedPower(clock), clock=clock)
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


def clock_of(srv: PcRemoteServer) -> FakeClock:
    assert isinstance(srv.timer._clock, FakeClock)
    return srv.timer._clock


def calls(srv: PcRemoteServer) -> list[str]:
    assert isinstance(srv.power._provider, TimedPower)
    return srv.power._provider.calls


async def answer(ws: ClientConnection, request_id: str | None) -> dict[str, Any]:
    """The answer to one request; news in between is skipped (None: the next news)."""
    while True:
        msg = await recv_json(ws)
        if msg["type"] == "error" or (msg["type"] == "timer_state" and msg.get("request_id") == request_id):
            return msg


async def start_timer(ws: ClientConnection, rid: str = "s1", **changes: Any) -> dict[str, Any]:
    await send_json(ws, **{**GOOD, "request_id": rid, **changes})
    return await answer(ws, rid)


async def test_a_phone_starts_changes_and_cancels_it(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        assert (await login(ws))["timer"] == ["sleep", "shutdown", "hibernate"]
        await send_json(ws, type="timer_get", request_id="g")
        assert await answer(ws, "g") == {
            "type": "timer_state", "request_id": "g", "actions": ["sleep", "shutdown", "hibernate"],
            "timer": None, "last": None}
        reply = await start_timer(ws)
        timer = reply["timer"]
        assert reply["result"] == "ok" and timer == {
            "id": timer["id"], "revision": 1, "state": "running", "action": "sleep", "seconds": 60,
            "remaining_ms": 60_000}
        reply = await start_timer(ws, "s2", action="shutdown", seconds=120, id=timer["id"], revision=1)
        assert (reply["result"], reply["timer"]["revision"], reply["timer"]["action"]) == ("ok", 2, "shutdown")
        await send_json(ws, type="timer_cancel", request_id="c1", id=timer["id"], revision=1)
        reply = await answer(ws, "c1")
        assert reply["result"] == "stale" and reply["timer"]["revision"] == 2  # and what is true now
        await send_json(ws, type="timer_cancel", request_id="c2", id=timer["id"], revision=2)
        reply = await answer(ws, "c2")
        assert (reply["result"], reply["timer"], reply["last"]["result"]) == ("ok", None, "canceled")
    assert calls(srv) == []


async def test_it_goes_on_without_a_phone(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        await start_timer(ws)
    clock_of(srv).run(60)
    async with asyncio.timeout(3):
        while srv.timer.active:
            await asyncio.sleep(0.01)
    assert calls(srv) == ["sleep"]
    async with ws_connect(srv) as ws:  # the phone in the morning
        await login(ws)
        await send_json(ws, type="timer_get", request_id="g")
        assert (await answer(ws, "g"))["last"]["result"] == "done"


async def test_the_phone_hears_that_it_begins(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        await start_timer(ws)
        clock_of(srv).run(60)
        while (news := await answer(ws, None))["timer"] is None or news["timer"]["state"] != "executing":
            pass
        assert (await answer(ws, None))["last"]["result"] == "done"


async def test_the_next_phone_manages_the_same_timer(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as old, ws_connect(srv) as new:
        await login(old)
        timer = (await start_timer(old))["timer"]
        await login(new)
        closed = await wait_closed(old)
        assert closed.rcvd is not None and closed.rcvd.code == 4002
        await send_json(new, type="timer_get", request_id="g")
        assert (await answer(new, "g"))["timer"]["id"] == timer["id"]
        await send_json(new, type="timer_cancel", request_id="c", id=timer["id"], revision=1)
        assert (await answer(new, "c"))["result"] == "ok"


async def test_the_same_request_twice_is_done_once(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        for _ in range(2):
            await send_json(ws, **GOOD)
        first, second = await answer(ws, "r"), await answer(ws, "r")
        assert first["result"] == second["result"] == "ok"
        assert first["timer"]["revision"] == second["timer"]["revision"] == 1
        await send_json(ws, **{**GOOD, "seconds": 61})
        assert (await answer(ws, "r"))["code"] == "INVALID_PAYLOAD"
        assert srv.timer._revision == 1


async def test_hang_up_before_and_after_the_commit(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        async with srv.timer._lock:  # the PC is busy with something else
            await send_json(ws, **GOOD)
            await sync(ws)
            await ws.close()
            async with asyncio.timeout(3):
                while srv.active is not None:
                    await asyncio.sleep(0.01)
        await asyncio.sleep(0.05)
        assert not srv.timer.active  # that phone is gone: nothing starts late
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, **GOOD)
        async with asyncio.timeout(3):
            while not srv.timer.active:
                await asyncio.sleep(0.005)
        ws.transport.abort()  # the answer may be lost: the next connection asks
    async with ws_connect(srv) as ws:
        await login(ws)
        await send_json(ws, type="timer_get", request_id="g")
        assert (await answer(ws, "g"))["timer"]["seconds"] == 60


@pytest.mark.parametrize("config", [{"timer_enabled": False}, {"auth_enabled": False}])
async def test_not_allowed(serve: Serve, config: dict[str, Any]) -> None:
    srv = await serve(**config)
    async with ws_connect(srv) as ws:
        assert (await login(ws))["timer"] == []  # there is one, but the PC must allow it
        reply = await start_timer(ws)
        assert reply == {"type": "timer_state", "request_id": "s1", "result": "disabled", "actions": [],
                         "timer": None, "last": None}
        await send_json(ws, type="timer_cancel", request_id="c", id="a", revision=1)
        assert (await answer(ws, "c"))["result"] == "disabled"
        await send_json(ws, type="timer_get", request_id="g")
        assert (await answer(ws, "g"))["actions"] == []
    assert not srv.timer.active


async def test_no_timer_without_a_config_file(serve: Serve) -> None:
    srv = await serve(config_path=None)
    async with ws_connect(srv) as ws:
        assert "timer" not in await login(ws)


async def test_needs_login(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        assert (await recv_json(ws))["type"] == "hello"
        await send_json(ws, **GOOD)
        assert (await recv_json(ws))["code"] == "UNAUTHORIZED"
    assert not srv.timer.active


async def test_the_switch_works_while_connected(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        await start_timer(ws)
        srv.config.timer_enabled = False
        srv.settings_changed()
        while (await answer(ws, None))["actions"]:
            pass
        assert not srv.timer.active and srv.timer.last is not None and srv.timer.last.result == "revoked"
        srv.config.timer_enabled = True
        srv.settings_changed()
        while not (news := await answer(ws, None))["actions"]:
            pass
        assert news["last"]["result"] == "revoked"


@pytest.mark.parametrize("change", ["pin", "auth"])
async def test_a_new_pin_or_no_pin_ends_it(serve: Serve, change: str) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        await start_timer(ws)
        if change == "pin":
            srv.config.pin = "1111"
            srv.pin_changed()
            await wait_closed(ws)
        else:
            srv.config.auth_enabled = False
            srv.settings_changed()
        async with asyncio.timeout(3):
            while srv.timer.active:
                await asyncio.sleep(0.01)
    assert srv.timer.last is not None and srv.timer.last.result == "revoked" and calls(srv) == []


async def test_an_older_phone_never_hears_about_it(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        assert await srv.timer.set("sleep", 60) == "ok"
        srv.settings_changed()
        await asyncio.sleep(0.05)
        await sync(ws)  # the pong is the next message


async def test_power_menu_and_timer_do_not_mix(serve: Serve) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        timer = (await start_timer(ws))["timer"]
        for action in ("sleep", "restart", "shutdown"):
            await send_json(ws, type="power", action=action)
            while (reply := await recv_json(ws))["type"] != "power_result":
                pass
            assert reply == {"type": "power_result", "action": action, "result": "timer_active"}
        assert calls(srv) == []
        await send_json(ws, type="timer_cancel", request_id="c", id=timer["id"], revision=1)
        await answer(ws, "c")
        await send_json(ws, type="power", action="shutdown")
        while (reply := await recv_json(ws))["type"] != "power_result":
            pass
        assert reply["result"] == "ok" and calls(srv) == ["shutdown"]


async def test_stopping_the_server_ends_the_timer(serve: Serve, tmp_path: Path) -> None:
    srv = await serve()
    async with ws_connect(srv) as ws:
        await login(ws)
        await start_timer(ws)
        await srv.stop()
    record = json.loads((tmp_path / "config.json").read_text())["sleep_timer"]
    assert record["last"]["result"] == "interrupted" and "state" not in record
