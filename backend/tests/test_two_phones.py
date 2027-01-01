"""Two phones on one PC (M9.8): who may stay, and whose turn it is. Real loopback sockets, no
real cursor. The pause between turns is made to pass, never waited for."""
from __future__ import annotations

import asyncio
import json
import threading
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Any

import pytest
from websockets.exceptions import ConnectionClosed

from pcremote import server as server_mod
from pcremote.clipboard import MemoryClipboard
from pcremote.config import ConfigError, ServerConfig, config_from_dict, config_to_dict
from pcremote.focus import FocusInfo
from pcremote.launcher import AppLauncher
from pcremote.power import MockPower
from pcremote.protocol import SetDisplayConfigMessage
from pcremote.server import PcRemoteServer
from test_display_outcomes import Desk
from test_focus import FakeProbe
from test_launcher import BRAVE, FakeDesk, launcher
from test_remote_route import AWAY, HOME, Factory, allowed, serve, ws  # noqa: F401  (fixture)
from test_server import PIN, login, mock

EDIT = FocusInfo(50004)
OTHER = "192.168.1.6>192.168.1.2"


def sharing(**changes: Any) -> ServerConfig:
    return allowed(**{"two_phones_enabled": True, **changes})


class Phone:
    """An app that knows about turns. ``deaf``: it hasn't got round to the news yet."""

    def __init__(self, conn: Any, share_id: str | None, pin: str = PIN) -> None:
        self.conn, self.share_id, self.pin = conn, share_id, pin
        self.ok: dict[str, Any] = {}
        self.heard: list[dict[str, Any]] = []
        self.closed: tuple[int, str] | None = None
        self.deaf = False
        self._pings = 0
        self._news = asyncio.Event()
        self.reader = asyncio.create_task(self._read())

    async def _read(self) -> None:
        try:
            while True:
                msg = json.loads(await self.conn.recv())
                if msg["type"] == "hello" and msg["auth_required"]:
                    extra = {} if self.share_id is None else {"share_id": self.share_id}
                    await self.send(type="auth", pin=self.pin, client_name="Pixel", **extra)
                elif msg["type"] == "auth_ok":
                    self.ok = msg
                elif msg["type"] == "control" and not self.deaf:
                    await self.send(type="turn_ack", turn=msg["turn"])
                self.heard.append(msg)
                self._news.set()
        except ConnectionClosed as exc:
            self.closed = (exc.rcvd.code, exc.rcvd.reason) if exc.rcvd else (0, "")
            self._news.set()

    async def send(self, **msg: Any) -> None:
        await self.conn.send(json.dumps(msg))

    async def until(self, check: Callable[[], Any]) -> Any:
        async with asyncio.timeout(5):
            while not (found := check()):
                self._news.clear()
                await self._news.wait()
        return found

    async def sync(self) -> None:
        """Everything sent before has been handled, and its immediate answers are here."""
        self._pings += 1
        ts = self._pings
        await self.send(type="ping", ts=ts)
        await self.until(lambda: {"type": "pong", "ts": ts} in self.heard or self.closed)

    def got(self, kind: str) -> list[dict[str, Any]]:
        return [m for m in self.heard if m["type"] == kind]

    async def reply(self, kind: str) -> dict[str, Any]:
        return (await self.until(lambda: self.got(kind)))[-1]

    async def ended(self) -> tuple[int, str]:
        return await self.until(lambda: self.closed)

    @property
    def state(self) -> str:
        news = self.got("control")
        return (news[-1] if news else self.ok["turns"])["state"]


Join = Callable[..., Awaitable[Phone]]


@pytest.fixture
async def join() -> AsyncIterator[Join]:
    """Connect a phone; ``name`` None: an app from before M9.8."""
    phones: list[Phone] = []

    async def connect(srv: PcRemoteServer, name: str | None, route: str = HOME, pin: str = PIN) -> Phone:
        conn = await ws(srv, route)
        phone = Phone(conn, None if name is None else f"share-id-{name}", pin)
        phones.append(phone)
        await phone.until(lambda: phone.ok or phone.closed)
        return phone

    yield connect
    for phone in phones:
        await phone.conn.close()
        await phone.reader


@pytest.fixture(autouse=True)
def frozen(monkeypatch: pytest.MonkeyPatch) -> list[float]:
    """The clock of the turns stands still until ``pause`` moves it."""
    now = [100.0]
    real = server_mod.Turns

    def frozen_turns(*args: Any, **kw: Any) -> Any:
        return real(*args, clock=lambda: now[0], **kw)

    monkeypatch.setattr(server_mod, "Turns", frozen_turns)
    return now


@pytest.fixture
def pause(frozen: list[float]) -> Callable[..., Awaitable[None]]:
    async def wait(srv: PcRemoteServer, *phones: Phone, seconds: float = 1.6) -> None:
        frozen[0] += seconds
        srv.turns.recheck()
        for phone in phones:
            await phone.sync()

    return wait


Pause = Callable[..., Awaitable[None]]


def clicks(srv: PcRemoteServer) -> list[str]:
    return [e[1] for e in mock(srv).events if e[0] == "click"]


async def click(phone: Phone, button: str = "left") -> None:
    await phone.send(type="click", button=button)
    await phone.sync()


# -- I1: who may stay ------------------------------------------------------------------


def test_the_switch_is_off_by_default_and_checked() -> None:
    assert not ServerConfig().two_phones_enabled and not config_from_dict({}).two_phones_enabled
    assert config_from_dict(config_to_dict(ServerConfig(two_phones_enabled=True))).two_phones_enabled
    with pytest.raises(ConfigError, match="two_phones_enabled"):
        config_from_dict({"two_phones_enabled": 1})


async def test_two_phones_stay_connected(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b", OTHER)
    assert a.ok["turns"] == b.ok["turns"] == {"state": "free", "turn": 0}
    await a.sync()
    await b.sync()
    assert a.closed is None and b.closed is None and len(srv.sessions) == 2
    assert a.got("control") == b.got("control") == []  # connecting is no action


@pytest.mark.parametrize("config", [
    {"two_phones_enabled": False}, {"auth_enabled": False},
])
async def test_without_the_switch_or_the_pin_the_newest_phone_wins(
        serve: Factory, join: Join, config: dict[str, Any]) -> None:  # noqa: F811
    srv = await serve(sharing(**config))
    a = await join(srv, "a")
    b = await join(srv, "b")
    assert await a.ended() == (4002, "REPLACED_BY_NEW_SESSION")
    assert "turns" not in a.ok and "turns" not in b.ok
    await click(b)
    assert clicks(srv) == ["left"] and b.got("control") == []


@pytest.mark.parametrize(("first", "second"), [
    (("a", HOME), (None, OTHER)), ((None, HOME), ("b", OTHER)), ((None, HOME), (None, OTHER)),
    (("a", HOME), ("b", AWAY)), (("a", AWAY), ("b", HOME)), (("a", HOME), ("a", AWAY)),
])
async def test_a_pair_with_an_old_or_remote_client_keeps_the_takeover(
        serve: Factory, join: Join, first: Any, second: Any) -> None:  # noqa: F811
    srv = await serve(sharing())
    a = await join(srv, *first)
    b = await join(srv, *second)
    assert await a.ended() == (4002, "REPLACED_BY_NEW_SESSION")
    await click(b)
    assert b.closed is None and clicks(srv) == ["left"]


@pytest.mark.parametrize(("third", "code"), [
    (("c", HOME), 4003), ((None, HOME), 4002), (("c", AWAY), 4003), (("a", AWAY), 4003),
])
async def test_nobody_gets_past_two_phones(serve: Factory, join: Join, third: Any,  # noqa: F811
                                           code: int) -> None:
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    for _ in range(3):  # stubborn
        c = await join(srv, *third)
        assert await c.ended() == (code, "TWO_PHONES") and not c.ok
    await b.sync()
    assert a.closed is None and b.closed is None and mock(srv).held_buttons == {"left"}
    assert ("release_all",) not in mock(srv).events[1:]


async def test_a_wrong_pin_disturbs_nobody(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    for name in ("a", "c", None):  # even with a stolen share ID
        guess = await join_and_fail(srv, name)
        assert guess == 4001
    await a.sync()
    await b.sync()
    assert a.closed is None and b.closed is None


async def join_and_fail(srv: PcRemoteServer, name: str | None) -> int:
    srv.throttle.reset()
    async with ws(srv, HOME) as conn:
        phone = Phone(conn, None if name is None else f"share-id-{name}", "0000")
        for _ in range(2):
            await phone.until(lambda: phone.got("error"))
            await phone.send(type="auth", pin="0000", share_id="share-id-a")
        code, _ = await phone.ended()
        return code


async def test_a_phone_that_comes_back_replaces_only_itself(serve: Factory, join: Join,  # noqa: F811
                                                            pause: Pause) -> None:
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    await b.sync()
    assert b.state == "busy"
    again = await join(srv, "a")
    assert await a.ended() == (4002, "REPLACED_BY_NEW_SESSION")
    assert mock(srv).held_buttons == set() and len(srv.sessions) == 2
    await b.until(lambda: b.state == "free")
    assert b.closed is None and again.ok["turns"] == {"state": "free", "turn": 1}
    await click(again, "right")
    await b.sync()
    assert clicks(srv) == ["right"] and b.state == "busy"
    # The other one comes back while this one is in control.
    b2 = await join(srv, "b")
    assert (await b.ended())[0] == 4002 and b2.ok["turns"] == {"state": "busy", "turn": 2}
    await click(b2)
    assert clicks(srv) == ["right"] and again.closed is None


async def test_the_log_names_no_secret(serve: Factory, join: Join,  # noqa: F811
                                       caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level("DEBUG", "pcremote")
    srv = await serve(sharing())
    a = await join(srv, "a")
    await a.send(type="text", text="s3cret words")
    await a.sync()
    assert "takes turns" in caplog.text
    assert "s3cret" not in caplog.text and PIN not in caplog.text and "share-id" not in caplog.text


# -- I2: one turn at a time --------------------------------------------------------------


async def test_the_first_input_wins_and_the_other_is_dropped(serve: Factory, join: Join,  # noqa: F811
                                                             pause: Pause) -> None:
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await click(a)
    await b.sync()
    assert (a.state, b.state) == ("yours", "busy")
    await click(b, "right")
    await b.send(type="text", text="no")
    await b.send(type="key", key="a")
    await b.send(type="scroll", dx=0, dy=1)
    await b.send(type="media", action="volume_up")
    await b.send(type="move", dx=3, dy=3, dt=8)
    await b.sync()
    before = list(mock(srv).events)
    assert clicks(srv) == ["left"] and not {"text", "key", "scroll", "media", "move"} & {e[0] for e in before}
    assert b.got("error") == []  # nothing to explain: the phone knows

    await pause(srv, a, b)
    assert (a.state, b.state) == ("free", "free") and mock(srv).events == before  # nothing was kept
    await click(b, "right")
    await a.sync()
    assert clicks(srv) == ["left", "right"] and (a.state, b.state) == ("busy", "yours")


async def test_both_start_at_the_same_moment(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")

    async def swipe(phone: Phone, dx: float) -> None:
        for _ in range(120):
            await phone.send(type="move", dx=dx, dy=0, dt=8)
        await phone.sync()

    await asyncio.gather(swipe(a, 2.0), swipe(b, -2.0))
    moves = [e[1] for e in mock(srv).events if e[0] == "move"]
    assert moves and len({x > 0 for x in moves}) == 1  # one of them only
    assert sorted((a.state, b.state)) == ["busy", "yours"]
    assert len(a.got("control")) == len(b.got("control")) == 1  # not one per message


async def test_the_pause_counts_from_the_last_input_and_only_real_input(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    srv = await serve(sharing(), displays=Desk())
    a, b = await join(srv, "a"), await join(srv, "b")
    await click(a)
    await pause(srv, seconds=1.4)
    await click(a)
    await pause(srv, b, seconds=1.4)
    assert b.state == "busy"
    for msg in ({"type": "config", "sensitivity": 2}, {"type": "get_displays"}, {"type": "cursor_watch", "on": True},
                {"type": "media_session", "action": "query"}, {"type": "move", "dx": 0, "dy": 0, "dt": 8},
                {"type": "mouse_button", "button": "left", "action": "up"}):
        await a.send(**msg)
    await a.reply("displays")
    await click(b)  # refused, and it doesn't count for the other one either
    await pause(srv, a, b, seconds=0.2)
    assert b.state == "free" and clicks(srv) == ["left", "left"]


async def test_a_message_from_before_the_other_turn_is_never_carried_out(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    b.deaf = True  # its messages are still on the way
    await click(a)
    await pause(srv, a, b)
    await click(b, "right")
    assert clicks(srv) == ["left"] and srv.turns.owner is None
    b.deaf = False
    await b.send(type="turn_ack", turn=1)
    await click(b, "right")
    await pause(srv, a, b)
    await click(a, "middle")  # A, B, A: it has heard of B's turn
    assert clicks(srv) == ["left", "right", "middle"]


async def test_the_same_phone_goes_on_after_the_pause_without_losing_a_tap(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    a.deaf = True
    for _ in range(5):
        await click(a)
        await pause(srv)
    assert clicks(srv) == ["left"] * 5 and b.closed is None


async def test_long_input_keeps_the_turn_and_costs_nothing_extra(
        serve: Factory, join: Join, frozen: list[float]) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    for _ in range(600):  # 5 s at 120 Hz
        frozen[0] += 1 / 120
        await a.send(type="move", dx=1.0, dy=0, dt=8)
    await a.sync()
    srv.turns.recheck()
    await b.sync()
    assert srv.turns.number == 1 and len(b.got("control")) == 1 and b.state == "busy"
    assert sum(e[0] == "move" for e in mock(srv).events) > 500


async def test_idle_observer_cannot_reset_another_phones_subpixel_motion(
        serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    for _ in range(2):
        await a.send(type="move", dx=0.5, dy=0, dt=50)  # 0.6 px per move
        await a.sync()
        await b.send(type="move", dx=0, dy=0, dt=80)
        await b.sync()
    assert b.state == "busy"
    assert [e for e in mock(srv).events if e[0] == "move"] == [("move", 1, 0)]


async def test_slow_requests_of_one_phone_do_not_hold_up_the_other(
        serve: Factory, join: Join) -> None:  # noqa: F811
    gate = threading.Event()

    class Stuck(Desk):
        def list_displays(self, *, refresh_brightness: bool = True) -> list[Any]:
            gate.wait(10)
            return super().list_displays()

    srv = await serve(sharing(), displays=Stuck())
    try:
        a, b = await join(srv, "a"), await join(srv, "b")
        for _ in range(80):
            await b.send(type="get_displays")
        await b.sync()
        assert len(b.got("error")) == 80 - server_mod.MAX_BACKGROUND
        await a.send(type="get_displays")
        await click(a)
        assert a.got("error") == [] and clicks(srv) == ["left"]
    finally:
        gate.set()


# -- I3: held input and everything that belongs to one phone --------------------------------


async def test_a_drag_keeps_the_turn_however_long_the_finger_rests(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    await pause(srv, a, b, seconds=60)
    await b.send(type="mouse_button", button="left", action="down")
    await b.send(type="mouse_button", button="left", action="up")
    await click(b)
    assert b.state == "busy" and mock(srv).held_buttons == {"left"} and clicks(srv) == []
    await a.send(type="mouse_button", button="left", action="up")  # always gets through
    await a.sync()
    assert mock(srv).held_buttons == set()
    await pause(srv, a, b)
    assert b.state == "free"


async def test_the_phone_is_gone_while_dragging(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing(), displays=Desk())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="focus_display", id="mock-tv", lock=True)
    await a.reply("displays")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    assert mock(srv).lock is not None and b.state == "busy"
    a.conn.transport.abort()  # Wi-Fi is gone
    await b.until(lambda: b.state == "free")
    assert mock(srv).held_buttons == set() and mock(srv).lock is None  # before the news, not after
    await click(b)
    assert clicks(srv) == ["left"] and b.closed is None and srv.active is not None


async def test_a_silent_phone_loses_its_button_and_its_turn(
        serve: Factory, join: Join, pause: Pause, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr(server_mod, "HOLD_PING_S", 0.02)
    monkeypatch.setattr(server_mod, "HOLD_PONG_S", 0.2)
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    await pause(srv, b, seconds=5)
    a.conn.transport.pause_reading()
    await b.until(lambda: b.state == "free")
    assert mock(srv).held_buttons == set()
    await b.send(type="mouse_button", button="left", action="down")
    await b.sync()
    a.conn.transport.resume_reading()
    await a.send(type="mouse_button", button="left", action="up")  # too late: that is b's drag now
    await a.sync()
    assert mock(srv).held_buttons == {"left"} and a.closed is None


async def test_the_waiting_phone_leaves_without_a_trace(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing(), displays=Desk())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="config", sensitivity=2.5)
    await a.send(type="focus_display", id="mock-tv", lock=True)
    await a.reply("displays")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    before = list(mock(srv).events)
    await b.conn.close()
    while len(srv.sessions) == 2:
        await asyncio.sleep(0.01)
    await a.sync()
    assert mock(srv).events == before and mock(srv).held_buttons == {"left"}
    assert srv.sensitivity == 2.5 and srv.locked_display == "mock-tv" and mock(srv).lock is not None


async def test_speed_and_cursor_lock_belong_to_one_phone(serve: Factory, join: Join,  # noqa: F811
                                                         pause: Pause) -> None:
    srv = await serve(sharing(), displays=Desk())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="config", sensitivity=2.0)
    await a.send(type="focus_display", id="mock-tv", lock=True)
    assert (await a.reply("displays"))["locked"] == "mock-tv"
    locked = mock(srv).lock
    await b.send(type="config", sensitivity=0.5)
    await b.send(type="get_displays")
    assert (await b.reply("displays"))["locked"] is None and mock(srv).lock == locked
    await pause(srv, a, b)
    await click(b)
    assert mock(srv).lock is None and srv.sensitivity == 0.5
    await pause(srv, a, b)
    await click(a)
    assert mock(srv).lock == locked and srv.sensitivity == 2.0
    assert srv.locked_display == "mock-tv"


async def test_a_text_field_opens_only_one_keyboard(serve: Factory, join: Join,  # noqa: F811
                                                    pause: Pause) -> None:
    probe = FakeProbe(EDIT)
    srv = await serve(sharing(), focus_probe_factory=lambda: probe, focus_check_delays=(0.0, 0.03, 0.06))
    a, b = await join(srv, "a"), await join(srv, "b")
    await click(a)
    assert (await a.reply("focus"))["text_input"] is True
    await b.sync()
    assert b.got("focus") == []
    await pause(srv, a, b)
    await b.send(type="config", keyboard_popup_mode="disabled")
    await click(b)
    await asyncio.sleep(0.1)
    await b.sync()
    assert b.got("focus") == [] and len(a.got("focus")) == 1


async def test_the_clipboard_answers_only_the_one_in_control(serve: Factory, join: Join) -> None:  # noqa: F811
    board = MemoryClipboard()
    srv = await serve(sharing(clipboard_enabled=True), clipboard=board)
    a, b = await join(srv, "a"), await join(srv, "b")
    assert a.ok["clipboard_text"] and b.ok["clipboard_text"]
    board.text = "private"
    await a.send(type="clipboard_get", request_id="r1")
    assert (await a.reply("clipboard_result"))["text"] == "private"
    await b.send(type="clipboard_get", request_id="r1")
    await b.send(type="clipboard_set", request_id="r2", text="mine")
    await b.sync()
    assert b.got("clipboard_result") == [] and board.text == "private"


async def test_a_running_launch_keeps_the_turn_and_answers_only_its_phone(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    desk, gate, entered = FakeDesk(), threading.Event(), threading.Event()

    def slow() -> bool:
        entered.set()
        gate.wait(5)
        return True

    desk.usable = slow  # type: ignore[method-assign]
    srv = await serve(sharing(launcher_enabled=True, apps=(BRAVE,)), launcher=launcher(desk))
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="app_launch", request_id="same", id=BRAVE.id)
    assert await asyncio.to_thread(entered.wait, 5)
    await pause(srv, a, b, seconds=10)
    await click(b)
    assert b.state == "busy" and clicks(srv) == []
    gate.set()
    assert (await a.reply("app_result"))["result"] == "opened"
    await b.sync()
    assert b.state == "busy" and b.got("app_result") == []  # the pause starts after the work
    await pause(srv, a, b)
    # The same request ID from another phone is another request.
    desk.usable = lambda: True  # type: ignore[method-assign]
    await b.send(type="app_launch", request_id="same", id=BRAVE.id)
    assert (await b.reply("app_result"))["result"] == "focused" and len(a.got("app_result")) == 1


async def test_a_launch_ends_with_its_phone_not_with_the_other_one(
        serve: Factory, join: Join) -> None:  # noqa: F811
    desk, gate, entered = FakeDesk(), threading.Event(), threading.Event()

    def slow() -> bool:
        entered.set()
        gate.wait(5)
        return True

    desk.usable = slow  # type: ignore[method-assign]
    srv = await serve(sharing(launcher_enabled=True, apps=(BRAVE,)), launcher=launcher(desk))
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="app_launch", request_id="r1", id=BRAVE.id)
    assert await asyncio.to_thread(entered.wait, 5)
    await a.conn.close()
    await b.until(lambda: b.state == "free")
    gate.set()
    while AppLauncher._busy.locked():
        await asyncio.sleep(0.01)
    assert desk.calls == [] and b.closed is None


async def test_only_the_phone_that_tried_a_display_setup_is_asked(
        serve: Factory, join: Join, pause: Pause) -> None:  # noqa: F811
    desk = Desk()
    srv = await serve(sharing(), displays=desk)
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="set_display_config", action="only", id="mock-tv")
    await a.reply("display_change_pending")
    await pause(srv, a, b, seconds=10)
    assert b.state == "busy" and b.got("display_change_pending") == [] and desk.on == ["mock-tv"]
    await b.send(type="confirm_display_change", keep=True)
    assert (await b.reply("displays"))["result"] == "no_change" and "save" not in desk.log
    b.heard.clear()
    await a.send(type="confirm_display_change", keep=True)
    await a.until(lambda: [d for d in a.got("displays") if d["result"] == "confirmed"])
    news = await b.reply("displays")
    assert news["result"] is None and [d["id"] for d in news["displays"]] == ["mock-tv"]


@pytest.mark.parametrize("leaves", ["a", "b"])
async def test_a_display_trial_ends_only_with_its_own_phone(serve: Factory, join: Join,  # noqa: F811
                                                            leaves: str) -> None:
    desk = Desk()
    before = desk.on
    srv = await serve(sharing(), displays=desk)
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="set_display_config", action="only", id="mock-tv")
    await a.reply("display_change_pending")
    if leaves == "b":
        await b.conn.close()
        while len(srv.sessions) == 2:
            await asyncio.sleep(0.01)
        await a.sync()
        assert desk.on == ["mock-tv"] and srv.display_guard.pending
        return
    await a.conn.close()
    news = await b.until(lambda: [d for d in b.got("displays") if d["result"] == "reverted"])
    assert desk.on == before and len(news[-1]["displays"]) == len(before)


async def test_both_can_answer_a_trial_from_the_pc_window(serve: Factory, join: Join,  # noqa: F811
                                                          pause: Pause) -> None:
    desk = Desk()
    srv = await serve(sharing(), displays=desk)
    a, b = await join(srv, "a"), await join(srv, "b")
    await click(a)
    assert await srv.try_on_pc(SetDisplayConfigMessage("only", "mock-tv")) == "pending"
    await a.reply("display_change_pending")
    await b.reply("display_change_pending")
    await b.send(type="confirm_display_change", keep=False)  # it needs no turn for that
    for phone in (a, b):
        await phone.until(lambda p=phone: [d for d in p.got("displays") if d["result"] == "reverted"])
    assert len(desk.on) > 1


async def test_the_timer_belongs_to_the_pc(serve: Factory, join: Join, pause: Pause,  # noqa: F811
                                           tmp_path: Any) -> None:
    srv = await serve(sharing(timer_enabled=True, config_path=tmp_path / "config.json"), power=MockPower())
    a, b = await join(srv, "a"), await join(srv, "b")
    for n, phone in enumerate((a, b)):
        await phone.send(type="timer_get", request_id=f"g{n}")
        await phone.reply("timer_state")
    await a.send(type="timer_set", request_id="s1", action="sleep", seconds=600)
    timer = (await b.until(lambda: [t for t in b.got("timer_state") if t.get("timer")]))[-1]
    assert "request_id" not in timer or timer["request_id"] is None  # the news, not a's answer
    await a.until(lambda: [t for t in a.got("timer_state") if t.get("request_id") == "s1"])
    await a.conn.close()
    await b.until(lambda: b.state == "free")
    assert srv.timer.active
    info = timer["timer"]
    await b.send(type="timer_cancel", request_id="c1", id=info["id"], revision=info["revision"])
    done = await b.until(lambda: [t for t in b.got("timer_state") if t.get("request_id") == "c1"])
    assert done[-1]["result"] == "ok" and not srv.timer.active


# -- settings, PIN, end -----------------------------------------------------------------------


async def test_a_new_pin_ends_both(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await a.send(type="mouse_button", button="left", action="down")
    await a.sync()
    srv.pin_changed()
    assert await a.ended() == await b.ended() == (4001, "PIN_CHANGED")
    assert srv.sessions == {} and mock(srv).held_buttons == set()


@pytest.mark.parametrize("setting", ["two_phones_enabled", "auth_enabled"])
async def test_switched_off_only_the_last_one_in_control_stays(
        serve: Factory, join: Join, pause: Pause, setting: str) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await click(b)
    await pause(srv, a, b)
    setattr(srv.config, setting, False)
    srv.settings_changed()
    assert await a.ended() == (4002, "TWO_PHONES_OFF")
    await click(b)
    assert clicks(srv) == ["left", "left"] and b.closed is None
    c = await join(srv, "c")  # as it was before M9.8
    assert (await b.ended())[0] == 4002 and "turns" not in c.ok


async def test_switched_on_the_phone_connects_again_and_learns_of_it(
        serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing(two_phones_enabled=False))
    a, old = await join(srv, "a"), None
    srv.config.two_phones_enabled = True
    srv.settings_changed()
    assert await a.ended() == (1001, "SETTINGS_CHANGED")
    a = await join(srv, "a")
    assert a.ok["turns"]["state"] == "free"
    srv.settings_changed()  # another switch: nothing to learn
    await a.sync()
    assert a.closed is None
    old = await join(srv, None)
    srv.settings_changed()
    await old.sync()
    assert old.closed is None  # it couldn't take turns anyway


async def test_the_server_stops(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await serve(sharing())
    a, b = await join(srv, "a"), await join(srv, "b")
    await b.send(type="mouse_button", button="right", action="down")
    await b.sync()
    await srv.stop()
    assert (await a.ended())[0] == (await b.ended())[0] == 1001
    assert mock(srv).held_buttons == set() and srv.sessions == {} and srv.active is None


async def test_an_older_client_sees_nothing_new(serve: Factory) -> None:  # noqa: F811
    srv = await serve(sharing())
    async with ws(srv, HOME) as conn:
        assert "turns" not in await login(conn)
