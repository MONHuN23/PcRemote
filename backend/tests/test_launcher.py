"""Opening approved apps (M8.6): one window or one start, over real sockets with a fake PC.

Nothing is ever started here: every start goes to ``FakeDesk``, ``MockDesk`` or a fake ``Popen``.
"""
from __future__ import annotations

import asyncio
import ctypes
import json
import subprocess
import sys
import threading
from collections.abc import Callable
from dataclasses import replace
from typing import Any

import pytest

from pcremote import launcher as launcher_mod
from pcremote import win32_launcher as wl
from pcremote.__main__ import build_launcher
from pcremote.apps import SOUND_SETTINGS, AppEntry
from pcremote.config import ServerConfig
from pcremote.launcher import AppLauncher, MockDesk
from pcremote.power import MockPower
from pcremote.protocol import (
    AppInfo,
    AppLaunchMessage,
    AppResultMessage,
    AppsGetMessage,
    AppsStateMessage,
    AuthOkMessage,
    ProtocolError,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.win32_files import AnyFiles
from test_remote_route import AWAY, HOME, Factory, allowed, close_code, serve, ws  # noqa: F401
from test_server import login, recv_json, send_json, sync

BRAVE = AppEntry("brave1", "Brave", r"C:\Apps\Brave\brave.exe", identity="dry run", allowed=True)
VLC = AppEntry("vlc1", "VLC", r"C:\Apps\VLC\vlc.exe", identity="dry run", allowed=True, remote=True,
               preset="fullscreen")
HIDDEN = AppEntry("spot1", "Spotify", r"C:\Apps\Spotify\Spotify.exe", identity="dry run")
SOUND = AppEntry("sound1", "Sound settings", SOUND_SETTINGS, allowed=True)
CODE = AppEntry("code1", "Projekt", r"C:\Apps\Code\Code.exe", identity="dry run", allowed=True,
                preset="project", project=r"D:\Két szó\proj")


# -- messages ----------------------------------------------------------------------


def test_messages_round_trip() -> None:
    for message in (AppsGetMessage("a1"), AppLaunchMessage("a2", "brave1")):
        assert parse_client_message(serialize_client_message(message)) == message
    for reply in (AppsStateMessage(True, (AppInfo("x", "Brave", "browser", True, False),
                                          AppInfo("y", "Zene", "player", False)), "a1"),
                  AppsStateMessage(False), AppResultMessage("a2", "x", "focused"),
                  AuthOkMessage("s", apps=True), AuthOkMessage("s", apps=False), AuthOkMessage("s")):
        assert parse_server_message(serialize_server_message(reply)) == reply
    assert "apps" not in json.loads(serialize_server_message(AuthOkMessage("s")))


@pytest.mark.parametrize("message", [
    {"type": "app_launch", "request_id": "a"},
    {"type": "app_launch", "id": "x"},
    {"type": "app_launch", "request_id": "a", "id": r"C:\Windows\System32\calc.exe"},
    {"type": "app_launch", "request_id": "a", "id": ["x"]},
    {"type": "app_launch", "request_id": "a", "id": ""},
    {"type": "app_launch", "request_id": "a", "id": "x", "args": ["--x"]},
    {"type": "app_launch", "request_id": "a", "id": "x", "cwd": "C:\\"},
    {"type": "app_launch", "request_id": "a", "id": "x", "display": "\\\\.\\DISPLAY1"},
    {"type": "apps_get", "request_id": "a", "all": True},
    {"type": "apps_get"},
])
def test_the_phone_cannot_add_anything(message: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps(message))
    assert err.value.code == "INVALID_PAYLOAD"


# -- the steps of one launch -----------------------------------------------------------


class FakeDesk(MockDesk):
    """A PC whose answers the test sets. ``appear``: windows that a start brings up."""

    def __init__(self) -> None:
        super().__init__()
        self.now = 0.0
        self.usable_now = True
        self.admin = False
        self.focus = True
        self.start_result = "ok"
        self.appear: list[int] = [7]
        self.unclear = False
        self.on_start: Callable[[], None] = lambda: None

    def usable(self) -> bool:
        return self.usable_now

    def elevated(self) -> bool:
        return self.admin

    def windows(self, entry: AppEntry) -> list[int] | None:
        return None if self.unclear else super().windows(entry)

    def bring_forward(self, window: int, entry: AppEntry) -> bool:
        super().bring_forward(window, entry)
        return self.focus

    def start(self, entry: AppEntry) -> str:
        self._note("start", entry)
        self.on_start()
        if self.start_result == "ok" and self.appear:
            self.open[entry.id] = self.appear
        return self.start_result

    def wait(self, seconds: float) -> None:
        self.now += seconds


@pytest.fixture
def desk() -> FakeDesk:
    return FakeDesk()


def launcher(desk: FakeDesk, files: Any = None) -> AppLauncher:
    return AppLauncher(desk, files or AnyFiles(), clock=lambda: desk.now, sleep=desk.wait)


async def run(desk: FakeDesk, entry: AppEntry = BRAVE, ok: Callable[[], bool] = lambda: True,
              files: Any = None) -> str:
    return await launcher(desk, files).launch(entry, ok)


async def test_an_open_app_comes_forward_and_nothing_starts(desk: FakeDesk) -> None:
    desk.open[BRAVE.id] = [5]
    assert await run(desk) == "focused"
    desk.focus = False
    assert await run(desk) == "focus_denied"
    assert [call for call, _ in desk.calls] == ["forward", "forward"]


async def test_an_absent_app_starts_once_and_is_shown(desk: FakeDesk) -> None:
    assert await run(desk) == "opened"
    assert desk.calls == [("start", "brave1"), ("forward", "brave1")]
    desk.focus = False
    assert await run(desk, VLC) == "started"


@pytest.mark.parametrize("several", [True, False])
async def test_ambiguity_does_nothing(desk: FakeDesk, several: bool) -> None:
    desk.open[BRAVE.id] = [5, 6]
    desk.unclear = not several
    assert await run(desk) == "multiple"
    assert desk.calls == []


async def test_only_if_it_is_open(desk: FakeDesk) -> None:
    """``start=False``: from a row that says "Running"."""
    placed: list[int] = []

    async def tap(entry: AppEntry) -> str:
        return await launcher(desk).launch(entry, lambda: True, start=False, then=placed.append)

    assert await tap(BRAVE) == "closed" and desk.calls == [] and placed == []
    desk.open[BRAVE.id] = [3]
    assert await tap(BRAVE) == "focused" and placed == [3]
    desk.focus = False
    assert await tap(BRAVE) == "focus_denied" and placed == [3]
    desk.open[BRAVE.id] = [3, 4]
    assert await tap(BRAVE) == "multiple"
    desk.unclear = True
    assert await tap(BRAVE) == "multiple"
    # Nobody can say whether these run: they always decide themselves, so not here.
    desk.unclear, before = False, len(desk.calls)
    assert await tap(SOUND) == await tap(CODE) == "multiple" and len(desk.calls) == before
    assert ("start", BRAVE.id) not in desk.calls


async def test_closed_at_the_very_moment_it_comes_forward(desk: FakeDesk) -> None:
    desk.open[BRAVE.id], desk.focus = [3], False
    forward = desk.bring_forward

    def gone(window: int, entry: AppEntry) -> bool:
        desk.open.clear()
        return forward(window, entry)

    desk.bring_forward = gone  # type: ignore[method-assign]
    assert await launcher(desk).launch(BRAVE, lambda: True, start=False) == "closed"


async def test_what_is_placed_is_the_window_that_came_up(desk: FakeDesk) -> None:
    placed: list[int] = []
    assert await launcher(desk).launch(BRAVE, lambda: True, then=placed.append) == "opened" and placed == [7]
    desk.focus = False
    desk.open.clear()
    assert await launcher(desk).launch(BRAVE, lambda: True, then=placed.append) == "started" and placed == [7]


async def test_no_second_start_while_the_first_shows_no_window(desk: FakeDesk) -> None:
    desk.appear = []
    one = launcher(desk)
    assert await one.launch(BRAVE, lambda: True) == "started"
    assert await one.launch(BRAVE, lambda: True) == "started"
    assert desk.calls == [("start", "brave1")]
    assert await one.launch(VLC, lambda: True) == "started"  # another app is another matter
    desk.now += launcher_mod.START_AGAIN_S
    assert await one.launch(BRAVE, lambda: True) == "started"
    assert desk.calls.count(("start", "brave1")) == 2


async def test_an_app_that_was_closed_again_can_start_at_once(desk: FakeDesk) -> None:
    one = launcher(desk)
    assert await one.launch(BRAVE, lambda: True) == "opened"
    desk.open.clear()
    assert await one.launch(BRAVE, lambda: True) == "opened"


@pytest.mark.parametrize("state,result", [
    ({"usable_now": False}, "locked"), ({"admin": True}, "admin"), ({"start_result": "admin"}, "admin"),
    ({"start_result": "failed"}, "failed"), ({"start_result": "missing"}, "missing"),
])
async def test_reasons_not_to_start(desk: FakeDesk, state: dict[str, Any], result: str) -> None:
    for name, value in state.items():
        setattr(desk, name, value)
    assert await run(desk) == result
    assert desk.calls == ([("start", "brave1")] if "start_result" in state else [])


async def test_an_administrator_pcremote_still_brings_windows_forward(desk: FakeDesk) -> None:
    desk.admin, desk.open[BRAVE.id] = True, [5]
    assert await run(desk) == "focused"


async def test_a_replaced_or_missing_program_is_not_started(desk: FakeDesk) -> None:
    class Files(AnyFiles):
        def __init__(self, **answers: Any) -> None:
            self.__dict__.update(answers)

    def gone(path: str) -> str:
        raise FileNotFoundError(path)

    for files, result in ((Files(identity=lambda path: "another program"), "changed"),
                          (Files(real_path=lambda path: r"C:\Other\brave.exe"), "changed"),
                          (Files(real_path=gone), "missing"), (Files(is_file=lambda path: False), "missing")):
        assert await run(desk, files=files) == result
    assert desk.calls == []


async def test_permission_taken_back_at_the_last_moment(desk: FakeDesk) -> None:
    assert await run(desk, ok=lambda: False) == "disabled"
    desk.open[BRAVE.id] = [5]
    assert await run(desk, ok=lambda: False) == "disabled"
    assert desk.calls == []
    state = {"ok": True}
    desk.open.clear()
    desk.on_start = lambda: state.update(ok=False)  # the phone went away right after the start
    assert await run(desk, ok=lambda: state["ok"]) == "started"
    assert desk.calls == [("start", "brave1")]


async def test_a_pc_locked_after_the_start_keeps_its_windows(desk: FakeDesk) -> None:
    desk.on_start = lambda: setattr(desk, "usable_now", False)
    assert await run(desk) == "started"
    assert desk.calls == [("start", "brave1")]


@pytest.mark.parametrize("interruption", ["lock", "revoke"])
@pytest.mark.parametrize("running", [False, True])
async def test_change_during_window_scan_prevents_focus(
    desk: FakeDesk, interruption: str, running: bool, monkeypatch: pytest.MonkeyPatch,
) -> None:
    if running:
        desk.open[BRAVE.id] = [7]
    allowed = True
    scan = desk.windows

    def interrupted(entry: AppEntry) -> list[int] | None:
        nonlocal allowed
        windows = scan(entry)
        if windows:
            if interruption == "lock":
                desk.usable_now = False
            else:
                allowed = False
        return windows

    monkeypatch.setattr(desk, "windows", interrupted)
    result = await run(desk, ok=lambda: allowed)
    if running:
        assert result == ("locked" if interruption == "lock" else "disabled")
        assert desk.calls == []
    else:
        assert (result, desk.calls) == ("started", [("start", BRAVE.id)])


async def test_settings_and_projects_decide_themselves(desk: FakeDesk) -> None:
    for app in (SOUND, CODE):  # always asked, also with a window open: they don't open twice
        desk.open[app.id] = [3]
        assert await run(desk, app) == "opened"
    assert [call for call, _ in desk.calls] == ["start", "forward"] * 2
    desk.appear = [3, 4]  # two folders with the same name: VS Code knows, we don't
    assert await run(desk, CODE) == "started"


async def test_a_stuck_windows_call_is_unverified_and_never_acts_late(desk: FakeDesk) -> None:
    gate, entered = threading.Event(), threading.Event()

    def stuck() -> bool:
        entered.set()
        gate.wait(5)
        return True

    desk.usable = stuck  # type: ignore[method-assign]
    one = launcher(desk)
    one.timeout = 0.1
    assert await one.launch(BRAVE, lambda: True) == "unverified"
    assert entered.is_set() and await one.launch(VLC, lambda: True) == "busy"
    gate.set()
    for _ in range(100):
        if not one._busy.locked():
            break
        await asyncio.sleep(0.02)
    assert desk.calls == [] and await one.launch(BRAVE, lambda: True) == "opened"


async def test_an_unexpected_error_names_no_path(desk: FakeDesk, caplog: pytest.LogCaptureFixture) -> None:
    def fail() -> None:
        raise OSError(5, "denied", BRAVE.target)

    desk.on_start = fail
    caplog.set_level("DEBUG")
    assert await run(desk) == "failed"
    assert "brave1" in caplog.text and "Apps" not in caplog.text


# -- the server ------------------------------------------------------------------------


def config(**changes: Any) -> ServerConfig:
    return allowed(**{"launcher_enabled": True, "apps": (BRAVE, VLC, HIDDEN), **changes})


async def ask(phone: Any, rid: str = "g1") -> dict[str, Any]:
    await send_json(phone, type="apps_get", request_id=rid)
    return await recv_json(phone)


async def open_app(phone: Any, app_id: str, rid: str) -> str:
    await send_json(phone, type="app_launch", request_id=rid, id=app_id)
    reply = await recv_json(phone)
    assert (reply["type"], reply["request_id"], reply["id"]) == ("app_result", rid, app_id), reply
    return str(reply["result"])


async def test_the_phone_gets_names_only_and_opens_one(serve: Factory, desk: FakeDesk,  # noqa: F811
                                                       caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level("DEBUG")
    srv = await serve(config(), launcher=launcher(desk))
    desk.open[VLC.id] = [1]
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["apps"] is True
        assert await ask(phone) == {
            "type": "apps_state", "request_id": "g1", "allowed": True, "apps": [
                {"id": "brave1", "name": "Brave", "icon": "browser", "pin": True, "running": False,
                 "can_switch": True},
                {"id": "vlc1", "name": "VLC", "icon": "player", "pin": True, "running": True,
                 "can_switch": True}]}
        assert await open_app(phone, "vlc1", "r1") == "focused"
        assert await open_app(phone, "brave1", "r2") == "opened"
        assert await open_app(phone, "brave1", "r2") == "opened"  # the same request: not again
        assert await open_app(phone, "spot1", "r3") == "stale"  # not allowed is not there
        assert await open_app(phone, "nope", "r4") == "stale"
        await send_json(phone, type="app_launch", request_id="r2", id="vlc1")
        assert (await recv_json(phone))["code"] == "INVALID_PAYLOAD"
    async with ws(srv, HOME) as phone:  # replayed over a new connection
        await login(phone)
        assert await open_app(phone, "brave1", "r2") == "opened"
    assert [call for call in desk.calls if call[0] == "start"] == [("start", "brave1")]
    ours = "\n".join(r.getMessage() for r in caplog.records if r.name.startswith("pcremote"))
    assert "C:\\" not in ours and "--fullscreen" not in ours


@pytest.mark.parametrize("change", [{"launcher_enabled": False}, {"auth_enabled": False}])
async def test_off_or_without_the_pin(serve: Factory, desk: FakeDesk, change: dict[str, Any]) -> None:  # noqa: F811
    srv = await serve(config(**change), launcher=launcher(desk))
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["apps"] is False
        assert await ask(phone) == {"type": "apps_state", "request_id": "g1", "allowed": False, "apps": []}
        assert await open_app(phone, "brave1", "r1") == "disabled"
        await sync(phone)
    assert desk.calls == []


async def test_a_pc_without_the_feature_says_nothing(serve: Factory) -> None:  # noqa: F811
    srv = await serve(config())
    async with ws(srv, HOME) as phone:
        assert "apps" not in await login(phone)
        assert await open_app(phone, "brave1", "r1") == "disabled"


async def test_changes_on_the_pc_reach_a_phone_that_asked(serve: Factory, desk: FakeDesk) -> None:  # noqa: F811
    srv = await serve(config(), launcher=launcher(desk))
    async with ws(srv, HOME) as phone:
        await login(phone)
        srv.settings_changed()
        await sync(phone)  # an app from before M8.6 hears nothing about it
        await ask(phone)
        srv.config.apps = (replace(BRAVE, name="Böngésző"), replace(VLC, allowed=False))
        srv.settings_changed()
        news = await recv_json(phone)
        assert "request_id" not in news and [app["name"] for app in news["apps"]] == ["Böngésző"]
        assert await open_app(phone, "vlc1", "r1") == "stale"
        srv.config.launcher_enabled = False
        srv.settings_changed()
        assert await recv_json(phone) == {"type": "apps_state", "allowed": False, "apps": []}
    assert desk.calls == []


async def test_tailscale_needs_two_more_permissions(serve: Factory, desk: FakeDesk) -> None:  # noqa: F811
    srv = await serve(config(), launcher=launcher(desk))
    async with ws(srv, AWAY) as phone:
        assert "apps" not in await login(phone)
        assert (await ask(phone))["allowed"] is False
        assert await open_app(phone, "vlc1", "r1") == "disabled"
        srv.config.remote_launcher_enabled = True
        srv.settings_changed()  # the app learns about it while it connects
        assert await close_code(phone) == (1001, "SETTINGS_CHANGED")
    async with ws(srv, AWAY) as phone:
        assert (await login(phone))["apps"] is True
        assert [app["id"] for app in (await ask(phone))["apps"]] == ["vlc1"]  # the only one allowed there
        assert await open_app(phone, "brave1", "r2") == "stale"
        assert await open_app(phone, "vlc1", "r3") == "opened"
        srv.config.apps = (BRAVE, replace(VLC, remote=False))
        assert await open_app(phone, "vlc1", "r4") == "stale"
        srv.settings_changed()
        assert (await recv_json(phone))["apps"] == []
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert len((await ask(phone))["apps"]) == 2
    assert [call for call, _ in desk.calls] == ["start", "forward"]


@pytest.mark.parametrize("end", ["taken over", "gone", "switched off", "new PIN"])
async def test_a_phone_that_lost_its_session_starts_nothing(serve: Factory, desk: FakeDesk,  # noqa: F811
                                                            end: str) -> None:
    srv = await serve(config(), launcher=launcher(desk))
    gate, entered = threading.Event(), threading.Event()

    def slow() -> bool:
        entered.set()
        gate.wait(5)
        return True

    desk.usable = slow  # type: ignore[method-assign]
    other: Any = None
    async with ws(srv, HOME) as conn:
        await login(conn)
        await send_json(conn, type="app_launch", request_id="r1", id="brave1")
        assert await asyncio.to_thread(entered.wait, 5)
        if end == "taken over":
            other = await ws(srv, HOME)
            await login(other)
        elif end == "gone":
            await conn.close()
            while srv.active is not None:
                await asyncio.sleep(0.01)
        elif end == "switched off":
            srv.config.launcher_enabled = False
        else:
            srv.pin_changed()
        gate.set()
        for _ in range(200):
            if not AppLauncher._busy.locked():
                break
            await asyncio.sleep(0.01)
    if other is not None:
        await other.close()
    assert desk.calls == []


async def test_not_while_the_displays_change(serve: Factory, desk: FakeDesk,  # noqa: F811
                                             monkeypatch: pytest.MonkeyPatch) -> None:
    srv = await serve(config(), launcher=launcher(desk))
    srv._entering_fullscreen = True
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert await open_app(phone, "brave1", "r1") == "busy"
        srv._entering_fullscreen = False
        assert await open_app(phone, "brave1", "r2") == "opened"
        monkeypatch.setattr(type(srv.display_guard), "pending", property(lambda self: True))
        assert await open_app(phone, "brave1", "r3") == "busy"


async def test_moving_goes_on_while_an_app_opens(serve: Factory, desk: FakeDesk) -> None:  # noqa: F811
    srv = await serve(config(), launcher=launcher(desk))
    gate = threading.Event()
    desk.usable = lambda: gate.wait(5)  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="app_launch", request_id="r1", id="brave1")
        await sync(phone)  # answered at once
        assert await open_app(phone, "vlc1", "r2") == "busy"
        gate.set()
        assert (await recv_json(phone))["result"] == "opened"


async def test_the_owner_edits_the_app_while_it_is_about_to_start(serve: Factory, desk: FakeDesk) -> None:  # noqa: F811
    srv = await serve(config(), launcher=launcher(desk))
    entered = threading.Event()

    def edited() -> bool:
        srv.config.apps = (replace(BRAVE, id="brave2", target=r"C:\Apps\Other\brave.exe"),)
        entered.set()
        return True

    desk.usable = edited  # type: ignore[method-assign]
    async with ws(srv, HOME) as phone:
        await login(phone)
        assert await open_app(phone, "brave1", "r1") == "disabled"
    assert desk.calls == []


async def test_dry_run_and_other_systems(monkeypatch: pytest.MonkeyPatch) -> None:
    dry = build_launcher(ServerConfig(dry_run=True), MockPower())
    assert dry is not None and isinstance(dry.desk, MockDesk)
    monkeypatch.setattr(sys, "platform", "linux")
    assert build_launcher(ServerConfig(), None) is None


# -- Win32, with fake DLLs ----------------------------------------------------------------


class FakeUser32:
    def __init__(self, windows: dict[int, dict[str, Any]]) -> None:
        self.all = windows
        self.complete = True

    def EnumWindows(self, callback: Any, _: int) -> bool:
        return all([callback(hwnd, 0) for hwnd in list(self.all)]) and self.complete

    def IsWindowVisible(self, hwnd: int) -> bool:
        return self.all[hwnd].get("visible", True)

    def IsIconic(self, hwnd: int) -> bool:
        return self.all[hwnd].get("minimized", False)

    def GetWindow(self, hwnd: int, _: int) -> int:
        return self.all[hwnd].get("owner", 0)

    def GetWindowLongW(self, hwnd: int, _: int) -> int:
        return self.all[hwnd].get("style", 0)

    def GetWindowRect(self, hwnd: int, rect: Any) -> bool:
        rect._obj.right = rect._obj.bottom = self.all[hwnd].get("size", 100)
        return True


class FakeApi:
    callback_type = staticmethod(lambda function: function)

    def __init__(self, windows: dict[int, dict[str, Any]]) -> None:
        self.user32 = FakeUser32(windows)

    def pid(self, hwnd: int) -> int:
        return hwnd

    def title(self, hwnd: int) -> str:
        return str(self.user32.all[hwnd].get("title", "A window"))

    def image_path(self, pid: int) -> str:
        return str(self.user32.all[pid]["path"])


class FakeSystem:
    """kernel32, shell32 and dwmapi in one."""

    class _Call:
        def __init__(self, run: Callable[..., Any]) -> None:
            self.run = run
            self.calls: list[Any] = []

        def __call__(self, *args: Any) -> Any:
            self.calls.append(args)
            return self.run(*args)

    def __init__(self, session: int = 1, console: int = 1, admin: bool = False) -> None:
        def session_of(_pid: int, out: Any) -> int:
            out._obj.value = session
            return 1

        def cloaked(hwnd: int, _what: int, out: Any, _size: int) -> int:
            out._obj.value = int(hwnd >= 90)
            return 0

        self.GetCurrentProcessId = self._Call(lambda: 42)
        self.ProcessIdToSessionId = self._Call(session_of)
        self.WTSGetActiveConsoleSessionId = self._Call(lambda: console)
        self.SetDllDirectoryW = self._Call(lambda path: 1)
        self.IsUserAnAdmin = self._Call(lambda: int(admin))
        self.DwmGetWindowAttribute = self._Call(cloaked)


def win32(windows: dict[int, dict[str, Any]] | None = None, *, locked: bool | None = False,
          system: FakeSystem | None = None, **kwargs: Any) -> wl.Win32Desk:
    dlls = dict.fromkeys(("kernel32", "shell32", "dwmapi"), system or FakeSystem())
    return wl.Win32Desk(lambda: locked, api=FakeApi(windows or {}), dlls=dlls,
                        **{"open_link": lambda link: None, "app_id": lambda hwnd: "", **kwargs})


def test_only_the_unlocked_screen_of_this_user_counts() -> None:
    assert win32().usable()
    assert not win32(locked=True).usable() and not win32(locked=None).usable()
    assert not win32(system=FakeSystem(session=2, console=1)).usable()  # remote desktop, another user
    assert win32(system=FakeSystem(admin=True)).elevated() and not win32().elevated()


def test_windows_belong_to_exactly_this_program() -> None:
    desk = win32({
        1: {"path": r"C:\APPS\Brave\Brave.exe", "minimized": True, "size": 0},
        2: {"path": r"D:\Copy\brave.exe"},                               # same name, another program
        3: {"path": BRAVE.target, "visible": False},                     # in the background
        4: {"path": BRAVE.target, "owner": 1},
        5: {"path": BRAVE.target, "style": wl.WS_EX_TOOLWINDOW},
        6: {"path": BRAVE.target, "size": 0},
        7: {"path": BRAVE.target, "title": ""},
        8: {"path": ""},                                                 # Windows doesn't say
    })
    assert desk.windows(BRAVE) == [1]
    desk._api.user32.all[2]["path"] = BRAVE.target
    assert desk.windows(BRAVE) == [1, 2]
    desk._api.user32.complete = False
    assert desk.windows(BRAVE) is None


def test_a_reused_window_number_is_not_brought_forward(monkeypatch: pytest.MonkeyPatch) -> None:
    shown: list[int] = []
    monkeypatch.setattr(wl, "activate_window", lambda hwnd, api, **kw: shown.append(hwnd) or True)
    desk = win32({1: {"path": BRAVE.target}})
    assert desk.bring_forward(1, BRAVE) and shown == [1]
    desk._api.user32.all[1]["path"] = r"C:\Windows\System32\notepad.exe"
    assert not desk.bring_forward(1, BRAVE) and shown == [1]


def test_store_apps_live_in_a_frame() -> None:
    calc = AppEntry("calc1", "Calculator", r"C:\Windows\System32\calc.exe", identity="x", allowed=True)
    frame = r"C:\Windows\System32\ApplicationFrameHost.exe"
    ids: dict[int, str | None] = {1: "Microsoft.WindowsCalculator_8wekyb3d8bbwe!App", 2: "Other!App",
                                  3: wl.STORE_APPS[SOUND_SETTINGS]}
    windows = {number: {"path": frame} for number in (1, 2, 3)}
    desk = win32({**windows, 91: {"path": frame}}, app_id=lambda hwnd: ids[hwnd])  # 91: closed before
    assert desk.windows(calc) == [1] and desk.windows(SOUND) == [3] and desk.windows(BRAVE) == []
    ids[2] = None  # it could be a second calculator
    assert desk.windows(calc) is None and desk.windows(BRAVE) == []


@pytest.mark.parametrize("title,ours", [
    ("proj - Visual Studio Code", True), ("main.py - proj - Visual Studio Code", True),
    ("● a - b.py - proj - Visual Studio Code", True), ("proj.py - other - Visual Studio Code", False),
    ("my-proj - Visual Studio Code", False), ("Visual Studio Code", False), ("proj - Notepad", False),
])
def test_project_window_by_its_title(title: str, ours: bool) -> None:
    assert win32({1: {"path": CODE.target, "title": title}}).windows(CODE) == ([1] if ours else [])


def started(entry: AppEntry, error: OSError | None = None, **kwargs: Any) -> tuple[str, list[Any]]:
    calls: list[Any] = []

    def popen(argv: list[str], **options: Any) -> None:
        calls.append((argv, options))
        if error is not None:
            raise error

    return win32(popen=popen, **kwargs).start(entry), calls


def test_package_activation_has_no_command_line(monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import win32_launcher

    calls: list[str] = []
    package = "Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"
    monkeypatch.setattr(win32_launcher, "activate_package", lambda target: calls.append(target) or "ok")
    assert started(replace(SOUND, target=package)) == ("ok", [])
    assert calls == [package]


def test_start_is_exactly_the_approved_program() -> None:
    result, [(argv, options)] = started(CODE)
    assert result == "ok" and argv == [CODE.target, r"D:\Két szó\proj"]
    assert options["shell"] is False and options["executable"] == CODE.target
    assert options["cwd"] == r"C:\Apps\Code"
    assert subprocess.list2cmdline(argv) == r'C:\Apps\Code\Code.exe "D:\Két szó\proj"'
    _, [(argv, options)] = started(replace(VLC, folder=r"D:\Filmek"))
    assert argv == [VLC.target, "--fullscreen"] and options["cwd"] == r"D:\Filmek"

    links: list[str] = []
    assert started(SOUND, open_link=links.append) == ("ok", []) and links == ["ms-settings:sound"]


@pytest.mark.parametrize("code,result", [(740, "admin"), (2, "missing"), (3, "missing"), (5, "failed"),
                                         (193, "failed")])
def test_windows_errors(code: int, result: str, caplog: pytest.LogCaptureFixture) -> None:
    error = OSError(22, "text with C:\\path")
    error.winerror = code  # type: ignore[attr-defined, unused-ignore]
    assert started(BRAVE, error)[0] == result
    assert "path" not in caplog.text


def test_the_app_gets_nothing_of_the_unpacked_exe(monkeypatch: pytest.MonkeyPatch) -> None:
    bundle = "/tmp/_MEI123"
    monkeypatch.setattr(sys, "_MEIPASS", bundle, raising=False)
    monkeypatch.setattr(wl.os, "environ", {
        "PATH": wl.os.pathsep.join([bundle, "/usr/bin"]), "TCL_LIBRARY": bundle + "/tcl", "HOME": "/h",
        "_PYI_ARCHIVE_FILE": "x", "_MEIPASS2": "y"})
    system = FakeSystem()
    _, [(_, options)] = started(BRAVE, system=system)
    assert options["env"] == {"PATH": "/usr/bin", "HOME": "/h"}
    assert system.SetDllDirectoryW.calls == [(None,), (bundle,)]
    started(BRAVE, OSError("no"), system=system)
    assert system.SetDllDirectoryW.calls[-1] == (bundle,)


@pytest.mark.skipif(sys.platform != "win32", reason="reads the real windows")
def test_real_windows_only_reading() -> None:
    from pcremote.win32_power import Win32Power
    from pcremote.win32_video import _window_api

    desk = wl.Win32Desk(Win32Power().is_locked)
    assert isinstance(desk.usable(), bool) and isinstance(desk.elevated(), bool)
    assert desk.windows(BRAVE) == []
    assert _window_api().image_path(ctypes.windll.kernel32.GetCurrentProcessId()).casefold().endswith(".exe")
    shell = ctypes.windll.user32.GetShellWindow()
    if shell:
        assert isinstance(wl.window_app_id(shell), (str, type(None)))
    assert wl.window_app_id(0) is None
