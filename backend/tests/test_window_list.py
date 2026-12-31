"""The list of open windows (M9.1): who may see it, what it says and what it never says.

A fake PC over real sockets, and Win32 with fake DLLs. No real window is ever touched.
"""
from __future__ import annotations

import asyncio
import json
import re
import threading
from dataclasses import replace
from typing import Any

import pytest

from pcremote import window_list as wl
from pcremote.app_icons import IconStore, sample_icon
from pcremote.apps import SOUND_SETTINGS, AppEntry
from pcremote.config import ConfigError, ServerConfig, config_from_dict, config_to_dict
from pcremote.display_backend import MockDisplayController
from pcremote.power import MockPower
from pcremote.protocol import (
    AuthOkMessage,
    ListedWindow,
    ProtocolError,
    WindowListGetMessage,
    WindowListMessage,
    listed_window_bytes,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer
from pcremote.window_desk import SAMPLE_WINDOWS, DeskWindow, MockWindows, WindowId
from pcremote.window_list import Numbers, WindowRefs, clean
from test_launcher import BRAVE, CODE, HIDDEN, VLC, FakeDesk, launcher
from test_remote_route import HOME, Factory, allowed, serve, ws  # noqa: F401
from test_server import login, mock, recv_json, send_json, sync
from test_two_phones import OTHER, Join, click, frozen, join, sharing  # noqa: F401
from test_window_desk import FILMS, LEFT, MAIN, TV, win32

SECRET = "Bérjegyzék 2026 – Kovács Anna"  # made up
FRAME = r"C:\Windows\System32\ApplicationFrameHost.exe"
BRAVE_HERE = replace(BRAVE, target=MockWindows().windows[0].path)
MINE = re.compile(r"\.exe|handle|hwnd|pid|\\\\|Apps", re.IGNORECASE)  # what stays on the PC


def config(**changes: Any) -> ServerConfig:
    return allowed(**{"window_list_enabled": True, "launcher_enabled": True, "apps": (BRAVE_HERE, VLC), **changes})


async def pc(serve: Factory, cfg: ServerConfig | None = None, *windows: DeskWindow, **parts: Any) -> PcRemoteServer:  # noqa: F811
    desk = MockWindows()
    if windows:
        desk.windows = list(windows)
    return await serve(cfg or config(), **{"displays": MockDisplayController(), "windows": desk,
                                           "icons": IconStore(sample_icon), "launcher": launcher(FakeDesk()), **parts})


def desk(srv: PcRemoteServer) -> MockWindows:
    found = srv.windows.desk
    assert isinstance(found, MockWindows)
    return found


async def ask(phone: Any, **scope: str) -> dict[str, Any]:
    await send_json(phone, type="window_list_get", request_id="l1", **scope)
    reply = await recv_json(phone)
    assert reply["type"] == "window_list" and reply["request_id"] == "l1", reply
    return reply


def window(n: int, name: str = "Player", screen: Any = MAIN, **more: Any) -> DeskWindow:
    return DeskWindow(n, rf"C:\Programs\{name}.exe", name, screen, **more)


# -- messages ----------------------------------------------------------------------------


def test_messages_round_trip() -> None:
    for message in (WindowListGetMessage("a"), WindowListGetMessage("a", display_id="d 1"),
                    WindowListGetMessage("a", app_id="k3f9a1"), WindowListGetMessage("a", ref="Ab-_9")):
        assert parse_client_message(serialize_client_message(message)) == message
    full = ListedWindow("r1", "Brave", "maximized", 2, "d1", True, "0f", "Egy cím 🎬", ("a", "b"))
    for reply in (WindowListMessage(False), WindowListMessage(True, (), "a", "locked"),
                  WindowListMessage(True, (full, ListedWindow("r2", "VLC")), "a", "ok", True),
                  AuthOkMessage("s", window_list=True), AuthOkMessage("s", window_list=False)):
        assert parse_server_message(serialize_server_message(reply)) == reply
    assert "window_list" not in serialize_server_message(AuthOkMessage("s"))
    assert json.loads(serialize_server_message(WindowListMessage(True, (ListedWindow("r2", "VLC"),), "a", "ok"))) == {
        "type": "window_list", "request_id": "a", "allowed": True, "result": "ok", "partial": False,
        "windows": [{"ref": "r2", "name": "VLC", "state": "normal"}]}
    assert "cím" not in repr(full)  # so that no log line can show it


@pytest.mark.parametrize("extra", [
    {"display_id": "a", "app_id": "b"}, {"display_id": None}, {"display_id": ""}, {"display_id": 1},
    {"display_id": "x" * 129}, {"app_id": "a b"}, {"app_id": None}, {"app_id": ["a"]}, {"app_id": "x" * 65},
    {"titles": True}, {"ref": ""}, {"ref": 1}, {"ref": "a b"}, {"ref": "abc", "app_id": "b"},
    {"ref": "abc", "display_id": "a"}, {"hwnd": 5}, {"action": "close"}, {"request_id": "ű"}, {"request_id": 1},
])
def test_the_question_has_no_room_for_more(extra: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps({"type": "window_list_get", "request_id": "a", **extra}))
    assert err.value.code == "INVALID_PAYLOAD"
    with pytest.raises(ProtocolError):
        parse_client_message('{"type":"window_list_get"}')


def test_off_by_default_and_checked() -> None:
    fresh = ServerConfig()
    assert not fresh.window_list_enabled and not fresh.window_titles_enabled
    assert not config_from_dict({}).window_list_enabled
    both = config_from_dict(config_to_dict(ServerConfig(window_list_enabled=True, window_titles_enabled=True)))
    assert both.window_list_enabled and both.window_titles_enabled
    for name in ("window_list_enabled", "window_titles_enabled"):
        with pytest.raises(ConfigError, match=name):
            config_from_dict({name: 1})


# -- the parts -----------------------------------------------------------------------------


@pytest.mark.parametrize("raw,shown", [
    ("  Két\tszó\r\nés\u2028más ", "Két szó és más"), ("a\u202egnp.exe", "agnp.exe"), ("\u2066x\u2069\u200b\u00ad", "x"),
    ("\ue000\ud800", ""), ("👩\u200d💻 kód", "👩💻 kód"), ("x" * 200, "x" * 96), ("a" * 95 + " b", "a" * 95), ("\0\x07", ""),
])
def test_text_that_can_be_shown(raw: str, shown: str) -> None:
    assert clean(raw, 96) == shown


def test_numbers_and_places_stay() -> None:
    a, b, c, d = (WindowId(n) for n in range(1, 5))
    numbers = Numbers()
    numbers.update([(a, "Brave"), (b, "VLC")], True)
    assert numbers.number(a) is numbers.number(b) is numbers.number(c) is None
    numbers.update([(c, "Brave"), (b, "VLC"), (a, "Brave")], True)  # another one came in front
    assert [numbers.number(w) for w in (a, b, c)] == [1, None, 2]
    assert sorted((a, b, c), key=numbers.places().__getitem__) == [a, b, c]
    numbers.update([(c, "Brave")], False)  # not all of them were seen
    assert numbers.number(a) == 1
    numbers.update([(c, "Brave"), (d, "Brave")], True)
    assert [numbers.number(w) for w in (a, c, d)] == [None, 2, 3]  # never the number of another one
    numbers.update([(c, "Böngésző"), (d, "Brave")], True)  # the owner renamed the app
    assert [numbers.number(w) for w in (c, d)] == [None, 3]
    # The same handle in another process, or later in the same one, is another window.
    assert numbers.number(replace(d, started=9)) is None and numbers.number(replace(d, thread=9)) is None


def test_numbers_do_not_pile_up() -> None:
    numbers = Numbers()
    for start in range(0, 3000, 100):
        numbers.update([(WindowId(n), "x") for n in range(start, start + 100)], False)
    assert len(numbers._known) <= wl.MAX_KNOWN + 100


def test_a_reference_is_short_lived_and_for_one_list() -> None:
    now = [0.0]
    refs, other = (WindowRefs(lambda: now[0]) for _ in range(2))
    a, b = WindowId(1), WindowId(2)
    first = refs.renew([a, b])
    assert [refs.find(ref) for ref in first] == [a, b] and all(re.fullmatch(r"[\w-]{12}", ref) for ref in first)
    other.renew([a])
    assert other.find(first[0]) is None and refs.find("1") is None and refs.find("") is None  # another phone's, made up
    now[0] = 29.9
    assert refs.find(first[1]) == b
    now[0] = 30.0
    assert refs.find(first[1]) is None
    second = refs.renew([a])
    assert refs.find(second[0]) == a and refs.find(first[0]) is None and second[0] != first[0]
    # Only to look once more: a used one, and those of the list before.
    assert refs.again(first[0]) == a and refs.again(first[1]) == b
    assert refs.use(second[0]) == a and refs.use(second[0]) is None and refs.again(second[0]) == a
    newer = refs.add(a, instead_of=second[0])
    assert refs.use(newer) == a and refs.use(second[0]) is None and refs.again(second[0]) == a
    third = refs.renew([b])
    assert refs.again(first[1]) is None and refs.again(third[0]) == b
    refs.clear()
    assert refs.find(third[0]) is refs.again(third[0]) is None


# -- who may see it --------------------------------------------------------------------------


async def test_the_list_without_titles(serve: Factory, caplog: pytest.LogCaptureFixture) -> None:  # noqa: F811
    caplog.set_level("DEBUG")
    srv = await pc(serve)
    desk(srv).windows += [replace(SAMPLE_WINDOWS[0], title=SECRET), SAMPLE_WINDOWS[2]]
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["window_list"] is True
        reply = await ask(phone)
        assert (reply["allowed"], reply["result"], reply["partial"]) == (True, "ok", False)
        rows = [{k: v for k, v in row.items() if k not in ("ref", "icon_key")} for row in reply["windows"]]
        assert rows == [
            {"name": "Brave", "number": 1, "display_id": "mock-main", "state": "maximized", "front": True, "app_ids": ["brave1"]},
            {"name": "VLC media player", "display_id": "mock-tv", "state": "fullscreen"},
            {"name": "Brave", "number": 2, "display_id": "mock-main", "state": "normal", "app_ids": ["brave1"]},
            {"name": "Spotify", "display_id": "mock-left", "state": "minimized"}]
        assert len({row["ref"] for row in reply["windows"]}) == 4 and desk(srv).scans == 1
        text = json.dumps(reply, ensure_ascii=False)
        assert "Kovács" not in text and not MINE.search(text)
        # It gives nothing else: no permission to act, and none to open an app.
        assert "window_actions" not in text
        again = await ask(phone)
        assert [row["name"] for row in again["windows"]] == [row["name"] for row in reply["windows"]]
        assert not {row["ref"] for row in again["windows"]} & {row["ref"] for row in reply["windows"]}
    assert "Kovács" not in caplog.text and "Brave" not in caplog.text


async def test_titles_need_their_own_consent(serve: Factory, caplog: pytest.LogCaptureFixture) -> None:  # noqa: F811
    caplog.set_level("DEBUG")
    srv = await pc(serve, config(window_titles_enabled=True), window(1, title=SECRET + "\u202e" + "x" * 200), window(2, title=" \u200b"))
    async with ws(srv, HOME) as phone:
        await login(phone)
        first, second = (await ask(phone))["windows"]
        assert first["title"].startswith(SECRET) and len(first["title"]) == 96 and "title" not in second
        # Not in the older answer, whatever the list may show.
        await send_json(phone, type="windows_get", request_id="w")
        state = await recv_json(phone)
        assert state["window"] == {"name": "Player", "display_id": "mock-main", "number": 1, "icon_key": first["icon_key"]}
        srv.config.window_list_enabled = False  # titles alone mean nothing
        assert (await ask(phone))["windows"] == []
    assert "Kovács" not in caplog.text


@pytest.mark.parametrize("change", [{"window_list_enabled": False}, {"auth_enabled": False}])
async def test_not_allowed(serve: Factory, change: dict[str, Any]) -> None:  # noqa: F811
    srv = await pc(serve, config(**change))
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["window_list"] is False
        assert await ask(phone) == {"type": "window_list", "request_id": "l1", "allowed": False, "result": "disabled",
                                    "partial": False, "windows": []}
        await send_json(phone, type="windows_get", request_id="w")
        assert "number" not in (await recv_json(phone))["window"]
    assert desk(srv).scans == 0


async def test_never_over_the_remote_route(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(window_titles_enabled=True, remote_launcher_enabled=True))
    async with ws(srv) as phone:
        assert "window_list" not in await login(phone)
        await send_json(phone, type="window_list_get", request_id="l1")
        assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        srv.config.window_titles_enabled = False
        srv.settings_changed()
        await send_json(phone, type="ping", ts=5)
        while (heard := await recv_json(phone))["type"] != "pong":
            assert heard["type"] != "window_list"
    assert desk(srv).scans == 0


@pytest.mark.parametrize("missing", ["windows", "launcher"])
async def test_a_pc_that_cannot_do_it(serve: Factory, missing: str) -> None:  # noqa: F811
    srv = await pc(serve, None, **{missing: None})
    async with ws(srv, HOME) as phone:
        assert "window_list" not in await login(phone)
        assert (await ask(phone))["result"] == "disabled"


async def test_only_at_the_pcs_own_unlocked_screen(serve: Factory) -> None:  # noqa: F811
    at_pc = FakeDesk()
    srv = await pc(serve, None, launcher=launcher(at_pc))
    async with ws(srv, HOME) as phone:
        await login(phone)
        at_pc.usable_now = False
        reply = await ask(phone)
        assert (reply["allowed"], reply["result"], reply["windows"]) == (True, "locked", []) and desk(srv).scans == 0
        at_pc.usable_now = True
        assert (await ask(phone))["result"] == "ok"
        scan = desk(srv).scan

        def locked_meanwhile(seconds: float) -> Any:
            at_pc.usable_now = False
            return scan(seconds)

        desk(srv).scan = locked_meanwhile  # type: ignore[method-assign]
        assert srv.in_control is not None and srv.in_control.refs._windows
        assert (await ask(phone))["result"] == "locked" and not srv.in_control.refs._windows


async def test_a_lock_ends_what_was_shown(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr("pcremote.power.LOCK_POLL_S", 0.01)
    power = MockPower()
    srv = await pc(serve, None, power=power)
    async with ws(srv, HOME) as phone:
        await login(phone)
        row = (await ask(phone))["windows"][0]
        session = srv.in_control
        assert session is not None and session.refs.find(row["ref"]) == WindowId(1)
        power.lock()
        assert await recv_json(phone) == {"type": "lock_state", "locked": True}
        assert session.refs.find(row["ref"]) is None and not session.icon_keys["list"]


async def test_a_later_answer_takes_the_windows_back_but_not_their_pictures(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(launcher_enabled=False))
    async with ws(srv, HOME) as phone:
        await login(phone)
        first = (await ask(phone))["windows"][0]
        assert (await ask(phone, display_id="nowhere"))["result"] == "not_found"
        session = srv.in_control
        assert session is not None and session.refs.find(first["ref"]) is None
        await send_json(phone, type="icon_get", request_id="i", key=first["icon_key"])
        assert (await recv_json(phone))["png"]  # the phone may still be fetching them, one by one


async def test_the_switches_are_news_for_a_phone_that_asked(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(launcher_enabled=False))
    cfg = srv.config
    async with ws(srv, HOME) as phone:
        await login(phone)
        srv.settings_changed()
        await sync(phone)  # it never asked, so it may be an app that doesn't know this message
        key = (await ask(phone))["windows"][0]["icon_key"]
        srv.settings_changed()
        await sync(phone)  # nothing changed for it
        session = srv.in_control
        assert session is not None
        for change, may in (({"window_titles_enabled": True}, True), ({"window_list_enabled": False}, False),
                            ({"window_list_enabled": True}, True)):
            for name, value in change.items():
                setattr(cfg, name, value)
            srv.settings_changed()
            assert await recv_json(phone) == {"type": "window_list", "allowed": may, "result": None, "partial": False,
                                              "windows": []}
            assert not session.refs._windows
        await send_json(phone, type="icon_get", request_id="i", key=key)
        assert (await recv_json(phone))["png"] is None  # it saw this program only in the list
        assert (await ask(phone))["windows"][0]["title"]


async def test_taken_back_while_windows_was_asked(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve, config(window_titles_enabled=True))
    windows, scan = desk(srv), desk(srv).scan
    change = {"window_titles_enabled": False}

    def slow(seconds: float) -> Any:
        for name, value in change.items():
            setattr(srv.config, name, value)
        return scan(seconds)

    windows.scan = slow  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert all("title" not in row for row in (await ask(phone))["windows"])
        change = {"window_list_enabled": False}
        reply = await ask(phone)
        assert (reply["allowed"], reply["result"], reply["windows"]) == (False, "disabled", [])


# -- what it says ----------------------------------------------------------------------------


async def test_one_display_or_one_app(serve: Factory) -> None:  # noqa: F811
    files = replace(BRAVE, id="files1", name="Files", target=r"C:\Programs\Files.exe")
    srv = await pc(serve, config(apps=(BRAVE_HERE, HIDDEN, files)))
    desk(srv).windows += [replace(SAMPLE_WINDOWS[0], screen=TV)]
    async with ws(srv, HOME) as phone:
        await login(phone)
        on_tv = await ask(phone, display_id="mock-tv")
        # Counted before anything is left out: this is still the second one.
        assert [(row["name"], row.get("number")) for row in on_tv["windows"]] == [("VLC media player", None), ("Brave", 2)]
        assert [row.get("number") for row in (await ask(phone, app_id="brave1"))["windows"]] == [1, 2]
        nothing = await ask(phone, app_id="files1")
        assert nothing["result"] == "ok" and nothing["windows"] == [] and nothing["partial"] is False
        for scope in ({"display_id": "gone"}, {"app_id": HIDDEN.id}, {"app_id": "gone"}):
            assert (await ask(phone, **scope))["result"] == "not_found"
        srv.config.launcher_enabled = False  # the list stays, the apps don't
        assert (await ask(phone, app_id="brave1"))["result"] == "not_found"
        assert all("app_ids" not in row for row in (await ask(phone))["windows"])


async def test_an_app_is_told_by_what_it_is(serve: Factory) -> None:  # noqa: F811
    calc = AppEntry("calc1", "Számológép", r"C:\Windows\System32\calc.exe", identity="x", allowed=True)
    sound = AppEntry("sound1", "Sound settings", SOUND_SETTINGS, allowed=True)
    code = window(4, "Code", title="main.py - proj - Visual Studio Code")
    windows = (replace(window(1), path=r"D:\Copy\brave.exe"), replace(window(2), path=FRAME, app_id="Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"),
               replace(window(3), path=FRAME, app_id=FILMS), replace(code, path=CODE.target),
               replace(code, handle=5, path=CODE.target, title="x - other - Visual Studio Code"))
    srv = await pc(serve, config(apps=(BRAVE_HERE, calc, sound, CODE)), *windows)
    async with ws(srv, HOME) as phone:
        await login(phone)
        rows = (await ask(phone))["windows"]
        assert [row.get("app_ids") for row in rows] == [None, ["calc1"], None, ["code1"], None]
        assert [row["name"] for row in rows][3:] == ["Code", "Code"]  # one project isn't the whole program
        assert "icon_key" not in rows[1] and "icon_key" in rows[0]  # the frame's own icon says nothing
        assert (await ask(phone, app_id="sound1"))["partial"] is False
        desk(srv).windows[2] = replace(windows[2], app_id=None)  # Windows doesn't say: it could be one of them
        for app in ("calc1", "sound1"):
            assert (await ask(phone, app_id=app))["partial"] is True
        assert (await ask(phone, app_id="brave1"))["partial"] is False and (await ask(phone))["partial"] is False
        desk(srv).windows[2] = replace(windows[2], path="", name="Unknown app")
        assert (await ask(phone, app_id="brave1"))["partial"] is True


async def test_a_place_that_is_not_certain_is_not_told(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    srv = await pc(serve, None, window(1), window(2, screen=TV), window(3, screen=None), window(4, screen=(1, 2, 3, 4)))
    assert srv.displays is not None
    displays = srv.displays.list_displays()
    mirrored = [*displays, replace(displays[0], id="twin", name="Twin")]
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert [row.get("display_id") for row in (await ask(phone))["windows"]] == ["mock-main", "mock-tv", None, None]
        assert (await ask(phone, display_id="mock-tv"))["partial"] is True  # the last two could be there
        monkeypatch.setattr(srv.displays, "list_displays", lambda **kw: mirrored)
        twins = {d.id for d in mirrored if d.x == displays[0].x and d.y == displays[0].y}
        assert len(twins) == 2 and not twins & {row.get("display_id") for row in (await ask(phone))["windows"]}
        await send_json(phone, type="windows_get", request_id="w")
        front = (await recv_json(phone))["window"]
        assert ("display_id" in front) == (displays[0].id != "mock-main")
        monkeypatch.setattr(srv.displays, "list_displays", lambda **kw: 1 / 0)
        reply = await ask(phone)
        assert reply["partial"] is True and len(reply["windows"]) == 4
        assert (await ask(phone, display_id="mock-tv"))["result"] == "failed"


@pytest.mark.parametrize("count,partial", [(0, False), (1, False), (64, False), (65, True), (300, True)])
async def test_how_many(serve: Factory, count: int, partial: bool) -> None:  # noqa: F811
    srv = await pc(serve)
    desk(srv).windows = [window(n, screen=TV if n % 2 else MAIN) for n in range(1, count + 1)]
    async with ws(srv, HOME) as phone:
        await login(phone)
        reply = await ask(phone)
        assert len(reply["windows"]) == min(count, 64) and reply["partial"] is partial
        on_tv = await ask(phone, display_id="mock-tv")
        assert len(on_tv["windows"]) == min((count + 1) // 2, 64)  # chosen first, cut afterwards
        assert on_tv["partial"] is (count > 128)
        if count:
            desk(srv).windows.reverse()  # the last one comes to the front
            reply = await ask(phone)
            assert [row.get("number", 1) for row in reply["windows"] if row.get("front")] == [count]


async def test_how_large(serve: Factory) -> None:  # noqa: F811
    apps = tuple(replace(BRAVE, id=f"{n:x}" * 16, target=r"C:\Programs\X.exe") for n in range(12))
    srv = await pc(serve, config(window_titles_enabled=True, apps=apps), *(
        replace(window(n, "X"), name="\U0001f3ac" * 80, title="\U0001f39e" * 300) for n in range(64)))
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="window_list_get", request_id="l" * 64)
        raw = await phone.recv()
        size = len(raw.encode() if isinstance(raw, str) else raw)
        reply = json.loads(raw)
        assert 40 * 1024 < size <= 48 * 1024 and reply["partial"] is True
        assert len(reply["windows"][0]["title"]) == 96 and reply["windows"][0]["front"] is True
        assert srv.in_control is not None and len(srv.in_control.refs._windows) == len(reply["windows"])
    assert listed_window_bytes(ListedWindow("r", "ű")) == len('{"ref":"r","name":"ű","state":"normal"},'.encode())


# -- a PC that takes its time ------------------------------------------------------------------


async def until(check: Any) -> None:
    async with asyncio.timeout(5):
        while not check():
            await asyncio.sleep(0.01)


async def test_one_pass_at_a_time(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    monkeypatch.setattr(wl, "SCAN_TIMEOUT_S", 0.3)
    srv = await pc(serve)
    gate, scan = threading.Event(), desk(srv).scan
    desk(srv).scan = lambda seconds: gate.wait(5) and scan(seconds)  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="window_list_get", request_id="l0")
        assert (await ask(phone))["result"] == "busy"  # its own first one isn't answered yet
        first = await recv_json(phone)
        assert (first["request_id"], first["result"], first["allowed"]) == ("l0", "failed", True)
        assert (await ask(phone))["result"] == "busy"  # still stuck in Windows: no second thread
        await sync(phone)
        gate.set()
        await until(lambda: not srv.window_list._busy.locked())
        assert (await ask(phone))["result"] == "ok"


async def test_a_phone_that_reads_slowly_gets_one_list_at_a_time(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    srv = await pc(serve)
    gate, send = asyncio.Event(), srv._send

    async def full(conn: Any, msg: Any) -> None:
        if isinstance(msg, WindowListMessage) and msg.result == "ok":
            await gate.wait()  # as if the phone's buffer was full
        await send(conn, msg)

    monkeypatch.setattr(srv, "_send", full)
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="window_list_get", request_id="l0")
        await until(lambda: desk(srv).scans == 1)
        for _ in range(40):
            assert (await ask(phone))["result"] == "busy"
        await send_json(phone, type="move", dx=5, dy=0, dt=8)
        await sync(phone)
        assert mock(srv).events and desk(srv).scans == 1
        gate.set()
        assert (await recv_json(phone))["request_id"] == "l0"
        assert (await ask(phone))["result"] == "ok"


async def test_an_error_says_nothing_about_the_window(serve: Factory, caplog: pytest.LogCaptureFixture) -> None:  # noqa: F811
    srv = await pc(serve)

    def broken(seconds: float) -> Any:
        raise OSError(SECRET)

    desk(srv).scan = broken  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert (await ask(phone))["result"] == "failed"
    assert "Kovács" not in caplog.text and "OSError" in caplog.text


async def test_a_phone_that_left_gets_nothing(serve: Factory) -> None:  # noqa: F811
    srv = await pc(serve)
    gate, scan = threading.Event(), desk(srv).scan
    desk(srv).scan = lambda seconds: gate.wait(5) and scan(seconds)  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="window_list_get", request_id="l0")
        await sync(phone)
    await until(lambda: not srv.sessions)
    gate.set()
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert (await ask(phone))["result"] == "ok"


async def test_two_phones_look_at_the_same_time(serve: Factory, join: Join) -> None:  # noqa: F811
    srv = await pc(serve, sharing(window_list_enabled=True))
    a, b = await join(srv, "a"), await join(srv, "b", OTHER)
    await click(a)
    await b.until(lambda: b.state == "busy")  # looking needs no turn, and takes none
    for phone in (a, b):
        await phone.send(type="window_list_get", request_id="l")
    first, second = [(await phone.reply("window_list"))["windows"] for phone in (a, b)]
    assert [row["name"] for row in first] == [row["name"] for row in second] and a.state == "yours"
    assert desk(srv).scans == 2
    one, two = srv.sessions.values()
    assert one.refs.find(first[0]["ref"]) == two.refs.find(second[0]["ref"]) == WindowId(1)
    assert one.refs.find(second[0]["ref"]) is None  # each phone has its own


# -- Win32, with fake DLLs ------------------------------------------------------------------------


def test_which_windows_are_listed() -> None:
    here = {"rect": (100, 100, 900, 700), "title": "A title"}
    brave = {**here, "path": r"C:\Apps\brave.exe", "pid": 50}
    windows: dict[int, dict[str, Any]] = {
        1: brave, 2: {**brave, "maximized": True},
        3: {"rect": (-32000, -32000, -31840, -31972), "normal": (3000, 0, 3900, 700), "minimized": True},
        4: {**here, "hung": True}, 5: {"rect": TV, "style": 0x10000000},
        10: {**here, "owner": 1}, 11: {**here, "visible": False}, 12: {**here, "title": ""},
        13: {**here, "exstyle": 0x80}, 14: {**here, "exstyle": 0x8000000}, 15: {**here, "class": "Progman"},
        16: {**here, "class": "Windows.UI.Core.CoreWindow"}, 17: {**here, "class": "Ghost"},
        18: {"rect": (5, 5, 5, 5)}, 19: {**here, "pid": 4242}, 20: here,
        21: {**here, "exstyle": 0x8040000}}  # never gets the focus by itself, but is in the taskbar
    desk = win32(windows, 10, hidden={20})  # 20: closed, or on another virtual desktop
    found = _scan(desk, own=4242)
    assert [w.handle for w in found.windows] == [1, 2, 3, 4, 5, 21] and found.complete
    assert [w.state for w in found.windows] == ["normal", "maximized", "minimized", "normal", "fullscreen", "normal"]
    assert [w.screen for w in found.windows] == [MAIN, MAIN, TV, MAIN, TV, MAIN]
    assert desk._api.paths_read.count(50) == 1  # one process, one look
    first, second = found.windows[:2]
    assert first.id == WindowId(1, 50, 1001, 7, "App") and first.id != second.id and first.title == "A title"
    assert "A title" not in repr(first)


def _scan(desk: Any, **more: Any) -> Any:
    from pcremote.win32_window_scan import scan

    return scan(desk._api, desk._dwm, desk._programs, 1.0, **more)


def test_the_front_window_behind_a_dialog() -> None:
    here = {"rect": (100, 100, 900, 700)}
    windows: dict[int, dict[str, Any]] = {1: here, 2: {**here, "owner": 1, "root": 1}, 3: here}
    assert _scan(win32(windows, 2)).front == 1 and _scan(win32(windows, 0)).front == 0


def test_a_pass_that_does_not_get_far() -> None:
    windows: dict[int, dict[str, Any]] = {n: {"rect": MAIN} for n in range(1, 6)}
    ticks = iter([0.0, 0.1, 0.2, 1.1])
    found = _scan(win32(windows), clock=lambda: next(ticks))
    assert [w.handle for w in found.windows] == [1, 2] and not found.complete
    del windows[3]["rect"]  # it goes away in this moment
    found = _scan(win32(windows))
    assert [w.handle for w in found.windows] == [1, 2, 4, 5] and not found.complete
    desk = win32({1: {"rect": MAIN}})
    desk._api.user32.EnumWindows = lambda callback, _: False
    assert _scan(desk) == type(found)((), 0, False)


def test_store_apps_by_their_registered_name() -> None:
    windows: dict[int, dict[str, Any]] = {
        n: {"rect": MAIN, "path": FRAME, "pid": 9, "title": SECRET, "app_id": app_id}
        for n, app_id in enumerate((FILMS, "Contoso.Other_8wekyb3d8bbwe!App", "..\\evil", "", None), 1)}
    desk = win32(windows, 1)
    found = _scan(desk)
    assert [w.name for w in found.windows] == ["Films"] + ["Windows app"] * 4
    assert [w.app_id for w in found.windows][::4] == [FILMS, None]
    for hwnd in windows:  # and the same for the window in front, which needs no permission
        desk._api.user32.front = hwnd
        front = desk.foreground()
        assert front is not None and front.name in ("Films", "Windows app") and "Kovács" not in repr(front) + front.title


@pytest.mark.parametrize("where", [LEFT, MAIN, TV])
def test_the_display_of_a_minimized_window(where: Any) -> None:
    normal = (where[0] + 10, where[1] + 10, where[0] + 500, where[1] + 400)
    windows = {1: {"rect": (-32000, -32000, -31840, -31972), "normal": normal, "minimized": True}}
    assert _scan(win32(windows)).windows[0].screen == where
