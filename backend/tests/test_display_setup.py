"""M8.7 between phone and PC: the display setup, saved profiles, Enable, and the trial around them.

Most tests run the real provider and the real guard on the fake desk of ``fake_ccd.py``.
"""
from __future__ import annotations

import asyncio
import json
import threading
from collections.abc import AsyncIterator, Awaitable, Callable
from pathlib import Path
from typing import Any

import pytest
from fake_ccd import LEFT, MAIN, TV, Desk, On
from websockets.asyncio.client import ClientConnection, connect

from pcremote import display_setup, display_trial
from pcremote import win32_display_switch as ws_
from pcremote import win32_display_targets as wt
from pcremote.config import ServerConfig, load_config
from pcremote.display_backend import MockDisplayController
from pcremote.input_backend import LoggingMockInputController
from pcremote.protocol import (
    DisplayProfileDeleteMessage,
    DisplayProfileSaveMessage,
    DisplaySetupGetMessage,
    DisplaySetupMessage,
    DisplayTarget,
    ProfileInfo,
    ProfilePlace,
    ProtocolError,
    SetDisplayConfigMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer

ServerFactory = Callable[..., Awaitable[PcRemoteServer]]
TV_ONLY = {TV.target: On(2, 0, 0, 3840, 2160)}


@pytest.fixture(autouse=True)
def quick(monkeypatch: pytest.MonkeyPatch) -> None:
    for module in (wt, display_trial):
        monkeypatch.setattr(module, "SETTLE_S", 0.05)
        monkeypatch.setattr(module, "SETTLE_STEP_S", 0.01)


@pytest.fixture
async def make_server(tmp_path: Path) -> AsyncIterator[ServerFactory]:
    servers: list[PcRemoteServer] = []

    async def factory(provider: Any, revert_after: float = 10.0) -> PcRemoteServer:
        cfg = ServerConfig(host="127.0.0.1", ws_port=0, auth_enabled=False, dry_run=True,
                           config_path=tmp_path / "config.json")
        srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC", displays=provider)
        srv.display_guard.revert_after = revert_after
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


class Phone:
    def __init__(self, ws: ClientConnection, auth_ok: dict[str, Any]) -> None:
        self.ws, self.auth_ok, self.n = ws, auth_ok, 0
        self.setup: dict[str, Any] = {}

    async def recv(self, *types: str) -> dict[str, Any]:
        while True:
            msg = json.loads(await asyncio.wait_for(self.ws.recv(), 5))
            if msg["type"] in types:
                return msg

    async def ask(self, kind: str = "display_setup_get", **fields: Any) -> dict[str, Any]:
        self.n += 1
        await self.ws.send(json.dumps({"type": kind, "request_id": f"r{self.n}", **fields}))
        self.setup = await self.recv("display_setup")
        assert self.setup["request_id"] == f"r{self.n}"
        return self.setup

    async def save(self, name: str, **fields: Any) -> str | None:
        """Save what is on, as the phone does after it has shown it."""
        await self.ask()
        fields = {"capture": True, "revision": self.setup["revision"], **fields}
        return (await self.ask("display_profile_save", name=name, **fields))["result"]

    def profile(self, profile_id: str) -> dict[str, Any]:
        return next(p for p in self.setup["profiles"] if p["id"] == profile_id)

    async def change(self, action: str, item: str, **fields: Any) -> dict[str, Any]:
        """The next ``displays`` with a result."""
        await self.ask()
        await self.ws.send(json.dumps({"type": "set_display_config", "action": action, "id": item,
                                       "revision": self.setup["revision"], **fields}))
        return await self.result()

    async def confirm(self, keep: bool) -> dict[str, Any]:
        await self.ws.send(json.dumps({"type": "confirm_display_change", "keep": keep}))
        return await self.result()

    async def result(self) -> dict[str, Any]:
        while (msg := await self.recv("displays"))["result"] is None:
            pass
        return msg


async def phone(srv: PcRemoteServer) -> Phone:
    ws = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    assert json.loads(await ws.recv())["type"] == "hello"
    return Phone(ws, json.loads(await ws.recv()))


def on(desk: Desk) -> dict[str, tuple[int, int]]:
    return desk.layout


DESKTOP_ON = {LEFT.id: (-2560, 0), MAIN.id: (0, 0)}


# ---- messages ------------------------------------------------------------------------------------

@pytest.mark.parametrize("msg", [
    DisplaySetupGetMessage("a1"),
    DisplayProfileSaveMessage("a1", "00ff", "Desktop", None, "1a2b3-1100", True),
    DisplayProfileSaveMessage("a1", "00ff", "Desk", "desktop"),
    DisplayProfileDeleteMessage("a1", "desktop"),
    SetDisplayConfigMessage("enable", "1a2b3-1102", "00ff"),
    SetDisplayConfigMessage("profile", "desktop", "00ff", "1a2b3-1100"),
])
def test_client_round_trip(msg: Any) -> None:
    assert parse_client_message(serialize_client_message(msg)) == msg


def test_server_round_trip_leaves_keys_on_the_pc() -> None:
    msg = DisplaySetupMessage(
        "a1", True, "ok", "00ff",
        (DisplayTarget("1a2b3-1102", "TCL TV", "available", width=3840, height=2160, nickname="TV",
                       stable_key=TV.path, sources=((1, 2),)),),
        (ProfileInfo("desktop", "Desktop", "ready", True, "1a2b3-1100",
                     (ProfilePlace("1a2b3-1100", 0, 0, 10, 10),), ()),
         ProfileInfo("cinema", "Cinema", "missing", missing=("TV",))))
    text = serialize_server_message(msg)
    assert "DISPLAY#" not in text and "sources" not in text and "stable" not in text
    assert parse_server_message(text) == msg


@pytest.mark.parametrize("bad", [
    {"type": "display_setup_get"},
    {"type": "display_setup_get", "request_id": "a1", "all": True},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "X"},  # new, nothing to save
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "", "capture": True},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "x" * 31, "capture": True},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "a\nb", "capture": True},
    {"type": "display_profile_save", "request_id": "a1", "name": "X", "capture": True},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "X", "capture": "yes"},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "X", "id": "../x"},
    {"type": "display_profile_save", "request_id": "a1", "revision": "00ff", "name": "X", "capture": True, "key": "k"},
    {"type": "display_profile_delete", "request_id": "a1"},
    {"type": "set_display_config", "action": "enable", "id": "1a2b3-1102"},  # without a revision
    {"type": "set_display_config", "action": "profile", "id": "desktop", "revision": "no spaces"},
    {"type": "set_display_config", "action": "profile", "id": "desktop", "revision": "00ff", "primary": 7},
])
def test_malformed_requests(bad: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps(bad))
    assert err.value.code == "INVALID_PAYLOAD"


# ---- the setup --------------------------------------------------------------------------------------

async def test_setup_is_offered_and_read_only_when_asked(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert p.auth_ok["display_setup"] is True
    await p.ws.send(json.dumps({"type": "get_displays"}))
    listing = await p.recv("displays")
    assert [d["id"] for d in listing["displays"]] == [LEFT.id, MAIN.id]
    assert wt.QDC_ALL_PATHS not in desk.queries  # nobody opened the setup
    setup = await p.ask()
    assert desk.queries.count(wt.QDC_ALL_PATHS) == 1
    assert [(t["name"], t["state"]) for t in setup["targets"]] == [
        (LEFT.name, "active"), (MAIN.name, "active"), (TV.name, "available")]
    assert [(x["id"], x["state"], x["active"]) for x in setup["profiles"]] == [("all", "ready", False)]
    assert setup["result"] is None and len(setup["revision"]) == 16


async def test_a_pc_that_cannot_do_it_does_not_offer_it(make_server: ServerFactory) -> None:
    class Older:
        """A provider from before M8.7."""

        def __init__(self) -> None:
            desk = MockDisplayController()
            for name in ("list_displays", "snapshot_config", "apply_change", "restore_config", "commit_config"):
                setattr(self, name, getattr(desk, name))

    for provider in (None, Older()):
        p = await phone(await make_server(provider))
        assert "display_setup" not in p.auth_ok
        assert (await p.ask()) == {"type": "display_setup", "request_id": "r1", "available": False,
                                   "result": None, "revision": "", "targets": [], "profiles": []}


async def test_unreadable_setup_is_unavailable_and_changes_nothing(make_server: ServerFactory) -> None:
    desk = Desk(grow=3)
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert (await p.ask())["available"] is False
    desk.grow = 99
    setup = await p.ask("display_profile_save", name="X", capture=True, revision="00ff")
    assert (setup["available"], setup["result"]) == (False, "unavailable")
    await p.ws.send(json.dumps({"type": "set_display_config", "action": "enable", "id": TV.id, "revision": "0"}))
    desk.grow = 3
    assert (await p.result())["result"] == "unavailable"
    assert desk.calls == []


async def test_a_stuck_driver_is_asked_once_and_does_not_block_the_pointer(
        make_server: ServerFactory, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(display_setup, "READ_TIMEOUT_S", 0.1)
    gate = threading.Event()

    class Stuck(MockDisplayController):
        def list_targets(self) -> list[DisplayTarget]:
            gate.wait(5)
            return super().list_targets()

    provider = Stuck()
    srv = await make_server(provider)
    p = await phone(srv)
    try:
        assert (await p.ask())["available"] is False
        assert (await p.ask())["available"] is False
        await p.ws.send(json.dumps({"type": "ping", "ts": 1}))
        assert (await p.recv("pong"))["ts"] == 1
        assert provider.target_reads == 0  # the first call is still in there, no second one was made
    finally:
        gate.set()


async def test_repeated_request_id_is_refused(make_server: ServerFactory) -> None:
    srv = await make_server(Desk().provider())
    p = await phone(srv)
    await p.ask()
    p.n = 0
    await p.ws.send(json.dumps({"type": "display_profile_delete", "request_id": "r1", "id": "desktop"}))
    assert (await p.recv("error"))["code"] == "INVALID_PAYLOAD"


# ---- profiles ----------------------------------------------------------------------------------------

async def test_save_rename_choose_primary_and_delete(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("  Desktop ") == "ok"
    assert p.profile("desktop") == {
        "id": "desktop", "name": "Desktop", "state": "ready", "active": True, "primary": MAIN.id, "missing": [],
        "displays": [{"id": LEFT.id, "x": -2560, "y": 0, "width": 2560, "height": 1440},
                     {"id": MAIN.id, "x": 0, "y": 0, "width": 2560, "height": 1440}]}
    assert await p.save("DESKTOP") == "name_taken"
    assert await p.save("Desk", id="desktop", capture=False, primary=LEFT.id) == "ok"
    desktop = p.profile("desktop")
    assert (desktop["name"], desktop["primary"], desktop["active"]) == ("Desk", LEFT.id, False)
    assert on(desk) == DESKTOP_ON  # saving never changes the displays
    assert await p.save("Desk", id="desktop", capture=False, primary=TV.id) == "not_found"
    assert await p.save("Mine", id="nothing") == "not_found"
    saved = load_config(srv.config.config_path).display_profiles
    assert [(x.id, x.name, x.primary) for x in saved] == [("desktop", "Desk", LEFT.path)]
    assert (await p.ask("display_profile_delete", id="all"))["result"] == "not_found"
    assert (await p.ask("display_profile_delete", id="desktop"))["result"] == "ok"
    assert [x["id"] for x in p.setup["profiles"]] == ["all"]
    assert desk.calls == []


async def test_missing_display_is_named_by_its_nickname(make_server: ServerFactory) -> None:
    desk = Desk(on=dict(TV_ONLY))
    srv = await make_server(desk.provider())
    srv.config.display_names = {TV.path: "Big one"}
    p = await phone(srv)
    assert await p.save("Cinema") == "ok"
    desk.monitors[2].connected = False
    desk.on = {MAIN.target: On(1, 0, 0, 2560, 1440)}
    await p.ask()
    cinema = p.profile("cinema")
    assert (cinema["state"], cinema["missing"], cinema["displays"], cinema["primary"]) == (
        "missing", ["Big one"], [], None)
    assert (await p.change("profile", "cinema"))["result"] == "not_found"
    assert desk.calls == []


async def test_settings_that_cannot_be_written(make_server: ServerFactory, tmp_path: Path) -> None:
    srv = await make_server(Desk().provider())
    p = await phone(srv)
    (tmp_path / "config.json").write_text("{ broken")
    assert await p.save("Desktop") == "failed"
    assert srv.config.display_profiles == ()
    assert (tmp_path / "config.json").read_text() == "{ broken"


async def test_stale_when_anything_changed_since_the_phone_looked(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    revision = p.setup["revision"]
    desk.monitors[2].connected = False  # the TV fell asleep
    fields = {"revision": revision}
    assert (await p.ask("display_profile_save", name="X", capture=True, **fields))["result"] == "stale"
    for action, item in (("enable", TV.id), ("profile", "all")):
        await p.ws.send(json.dumps({"type": "set_display_config", "action": action, "id": item, **fields}))
        assert (await p.result())["result"] == "stale"
    assert desk.calls == []
    assert await p.save("X") == "ok"  # after another look


# ---- trying it -----------------------------------------------------------------------------------------

async def test_enable_turns_on_one_display_only(make_server: ServerFactory) -> None:
    desk = Desk()
    desk.monitors.append(type(TV)(0x1200, "Projector", r"\\?\DISPLAY#PRJ"))
    srv = await make_server(desk.provider())
    p = await phone(srv)
    reply = await p.change("enable", TV.id)
    assert reply["result"] == "pending" and "change_detail" not in reply
    assert {d["id"] for d in reply["displays"]} == {LEFT.id, MAIN.id, TV.id} == set(on(desk))
    assert (await p.confirm(True))["result"] == "confirmed"
    assert desk.saved == 1
    assert (await p.change("enable", LEFT.id))["result"] == "rejected"  # on already


async def test_profile_and_back(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    desk.on = dict(TV_ONLY)
    assert await p.save("Cinema") == "ok"
    assert (await p.change("profile", "desktop"))["result"] == "pending"
    assert on(desk) == DESKTOP_ON
    assert (await p.confirm(False))["result"] == "reverted"
    assert on(desk) == {TV.id: (0, 0)} and desk.saved == 0
    assert (await p.change("profile", "cinema"))["result"] == "no_change"
    assert (await p.change("profile", "desktop"))["result"] == "pending"
    assert (await p.confirm(True))["result"] == "confirmed"
    assert (await p.ask()) and p.profile("desktop")["active"]
    assert (await p.change("profile", "all"))["result"] == "pending"
    assert set(on(desk)) == {LEFT.id, MAIN.id, TV.id}


async def test_keep_saves_the_chosen_primary_but_revert_does_not(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    for keep, primary in ((False, MAIN.id), (True, LEFT.id)):
        assert (await p.change("profile", "desktop", primary=LEFT.id))["result"] == "pending"
        assert on(desk) == {LEFT.id: (0, 0), MAIN.id: (2560, 0)}
        await p.confirm(keep)
        await p.ask()
        assert p.profile("desktop")["primary"] == primary
    assert p.profile("desktop")["active"]
    # The chosen display is primary already: only the profile changes.
    assert await p.save("Desktop", id="desktop", capture=False, primary=MAIN.id) == "ok"
    calls = len(desk.calls)
    assert (await p.change("profile", "desktop", primary=LEFT.id))["result"] == "ok"
    assert len(desk.calls) == calls
    assert (await p.change("profile", "desktop", primary=TV.id))["result"] == "not_found"


async def test_moved_monitors_are_put_back(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    desk.on[LEFT.target] = On(0, 2560, 0, 2560, 1440)  # moved to the right in Windows' settings
    assert (await p.change("profile", "desktop"))["result"] == "pending"
    assert on(desk) == DESKTOP_ON


async def test_another_size_than_saved_is_reported(make_server: ServerFactory) -> None:
    desk = Desk(resize={TV.target: (1920, 1080)}, on=dict(TV_ONLY))
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Cinema") == "ok"
    desk.on = {MAIN.target: On(1, 0, 0, 2560, 1440)}
    reply = await p.change("profile", "cinema")
    assert (reply["result"], reply["change_detail"]) == ("pending", "adjusted")
    reply = await p.confirm(True)
    assert reply["result"] == "confirmed" and "change_detail" not in reply


@pytest.mark.parametrize(("desk", "result"), [
    (Desk(most=2), "rejected"),  # not enough bandwidth
    (Desk(refuse=ws_.SDC_APPLY), "failed"),
    (Desk(ignore=True), "failed"),
])
async def test_refused_changes_leave_the_layout(make_server: ServerFactory, desk: Desk, result: str) -> None:
    srv = await make_server(desk.provider())
    p = await phone(srv)
    reply = await p.change("enable", TV.id)
    assert reply["result"] == result and on(desk) == DESKTOP_ON
    assert {d["id"] for d in reply["displays"]} == {LEFT.id, MAIN.id}
    assert not srv.display_guard.pending


async def test_wrong_primary_is_undone_and_failed(make_server: ServerFactory) -> None:
    """Windows turns the right displays on, but refuses to move them."""
    both = {LEFT.target: On(0, 0, 0, 2560, 1440), MAIN.target: On(1, 2560, 0, 2560, 1440)}
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    desk.on, desk.memory = dict(TV_ONLY), {frozenset(both): both}
    desk.refuse, desk.refuse_from = ws_.SDC_VALIDATE, 2
    assert (await p.change("profile", "desktop"))["result"] == "failed"
    assert on(desk) == {TV.id: (0, 0)}


async def test_failed_undo_is_said(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert (await p.change("enable", TV.id))["result"] == "pending"
    desk.ignore = True
    reply = await p.confirm(False)
    assert (reply["result"], reply["change_detail"]) == ("failed", "not_restored")
    assert {d["id"] for d in reply["displays"]} == set(on(desk)) == {LEFT.id, MAIN.id, TV.id}


async def test_one_change_at_a_time_and_no_saving_meanwhile(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert (await p.change("enable", TV.id))["result"] == "pending"
    assert (await p.change("profile", "all"))["result"] == "busy"
    assert await p.save("Desktop") == "busy"
    assert (await p.ask("display_profile_delete", id="desktop"))["result"] == "busy"
    assert (await p.confirm(False))["result"] == "reverted"


async def test_two_requests_at_once_start_one_change(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    await p.ask()
    for _ in range(2):
        await p.ws.send(json.dumps({"type": "set_display_config", "action": "enable", "id": TV.id,
                                    "revision": p.setup["revision"]}))
    assert {(await p.result())["result"] for _ in range(2)} <= {"pending", "busy", "stale"}
    assert sum(f == ws_.SDC_APPLY | ws_.FLAGS_TRIAL for f in desk.calls) == 1


@pytest.mark.parametrize("how", ["timeout", "disconnect", "takeover"])
async def test_nobody_keeps_it(make_server: ServerFactory, how: str) -> None:
    desk = Desk(on=dict(TV_ONLY))
    srv = await make_server(desk.provider(), revert_after=0.2 if how == "timeout" else 10.0)
    p = await phone(srv)
    assert await p.save("Cinema") == "ok"
    assert (await p.change("profile", "all"))["result"] == "pending"
    if how == "timeout":
        assert (await p.result())["result"] == "reverted"
    elif how == "disconnect":
        await p.ws.close()
    else:
        await phone(srv)
    async with asyncio.timeout(5):
        while srv.display_guard.pending or on(desk) != {TV.id: (0, 0)}:
            await asyncio.sleep(0.01)
    assert desk.saved == 0


async def test_cursor_lock_ends_with_the_change(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    await p.ws.send(json.dumps({"type": "focus_display", "id": LEFT.id, "lock": True}))
    assert (await p.result())["locked"] == LEFT.id
    reply = await p.change("enable", TV.id)
    assert reply["result"] == "pending" and reply["locked"] is None


async def test_old_actions_still_mean_the_same(make_server: ServerFactory) -> None:
    """Extend still recalls Windows' own last setup, even if the TV isn't part of it."""
    desk = MockDisplayController()
    srv = await make_server(desk)
    p = await phone(srv)
    tv = desk.displays[2].id
    desk.all_displays = desk.all_displays[:2]
    await p.ws.send(json.dumps({"type": "set_display_config", "action": "disable", "id": tv}))
    assert (await p.result())["result"] == "pending"
    assert (await p.confirm(True))["result"] == "confirmed"
    await p.ws.send(json.dumps({"type": "set_display_config", "action": "extend_all"}))
    assert (await p.result())["result"] == "no_change"
    assert desk.applied == [("disable", tv), ("extend_all", None)]


# ---- from the PC's own window --------------------------------------------------------------------------

async def test_pc_can_try_a_profile_and_the_phone_may_answer(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    assert await p.save("Desktop") == "ok"
    desk.on = dict(TV_ONLY)
    await p.ask()
    assert await srv.try_on_pc(SetDisplayConfigMessage("profile", "desktop", "0000")) == "stale"
    assert await srv.try_on_pc(SetDisplayConfigMessage("profile", "desktop", p.setup["revision"])) == "pending"
    assert (await p.recv("display_change_pending"))["seconds"] > 0
    assert (await p.result())["result"] == "pending"
    assert (await p.confirm(True))["result"] == "confirmed"
    assert on(desk) == DESKTOP_ON


async def test_pc_hears_why_nothing_happened(make_server: ServerFactory) -> None:
    desk = Desk(ignore=True)
    srv = await make_server(desk.provider())
    setup = await srv.display_setup.look()
    assert setup is not None
    assert await srv.try_on_pc(SetDisplayConfigMessage("profile", "all", setup.revision)) == "failed"
    assert await srv.try_on_pc(SetDisplayConfigMessage("set_primary", MAIN.id)) == "no_change"
    assert await srv.try_on_pc(SetDisplayConfigMessage("set_primary", TV.id)) == "not_found"
    desk.ignore = False
    assert await srv.try_on_pc(SetDisplayConfigMessage("set_primary", LEFT.id)) == "pending"
    assert await srv.try_on_pc(SetDisplayConfigMessage("set_primary", MAIN.id)) == "busy"
    assert srv.display_guard.confirm(False)
    await srv.display_guard.idle()
    assert on(desk) == DESKTOP_ON


async def test_a_phone_that_leaves_does_not_undo_what_the_pc_tries(make_server: ServerFactory) -> None:
    desk = Desk()
    srv = await make_server(desk.provider())
    p = await phone(srv)
    await p.ask()
    assert await srv.try_on_pc(SetDisplayConfigMessage("profile", "all", p.setup["revision"])) == "pending"
    assert (await p.result())["result"] == "pending"
    await p.ws.close()
    async with asyncio.timeout(5):
        while srv.active is not None:
            await asyncio.sleep(0.01)
    await asyncio.sleep(0.05)
    assert srv.display_guard.remaining is not None and TV.id in on(desk)
    assert srv.display_guard.confirm(True)
    await srv.display_guard.idle()
    assert desk.saved == 1
