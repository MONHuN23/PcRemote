"""App icons, the foreground window and the watched cursor (M8.9), with a fake PC over real sockets."""
from __future__ import annotations

import asyncio
import base64
import ctypes
import json
import struct
import subprocess
import sys
import threading
import time
import zlib
from pathlib import Path
from typing import Any

import pytest

from pcremote import app_icons
from pcremote.app_icons import IconStore, png, rgba_from_bgra, sample_icon
from pcremote.display_backend import MockDisplayController
from pcremote.launcher import AppLauncher, MockDesk
from pcremote.protocol import (
    CursorMessage,
    CursorWatchMessage,
    IconGetMessage,
    IconMessage,
    ProtocolError,
    WindowInfo,
    WindowMoveMessage,
    WindowsGetMessage,
    WindowsStateMessage,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.win32_files import AnyFiles
from pcremote.win32_window_scan import store_app_name
from pcremote.win32_windows import Win32Windows, moved
from pcremote.window_desk import DeskWindow, MockWindows
from test_launcher import VLC, config
from test_remote_route import HOME, Factory, mock, serve, ws  # noqa: F401
from test_server import login, recv_json, send_json, sync

LEFT, MAIN, TV = (-2560, 0, 0, 1440), (0, 0, 2560, 1440), (2560, 0, 6400, 2160)


def decoded(data: bytes) -> tuple[int, int, bytes]:
    assert data.startswith(b"\x89PNG\r\n\x1a\n")
    width, height = struct.unpack(">II", data[16:24])
    size = struct.unpack(">I", data[33:37])[0]
    lines = zlib.decompress(data[41:41 + size])
    row = width * 4 + 1
    return width, height, b"".join(lines[i + 1:i + row] for i in range(0, len(lines), row))


# -- messages ----------------------------------------------------------------------


def test_messages_round_trip() -> None:
    for message in (CursorWatchMessage(True), WindowsGetMessage("a"), WindowMoveMessage("a", "d1"),
                    WindowMoveMessage("a", "d1", "d2"), IconGetMessage("a", "0f")):
        assert parse_client_message(serialize_client_message(message)) == message
    for reply in (CursorMessage(-5, 7), WindowsStateMessage("a"),
                  WindowsStateMessage("a", WindowInfo("Brave", "d1", "0f"), "ok"),
                  WindowsStateMessage("a", WindowInfo("Film")), IconMessage("a", "0f", b"\x89PNG"),
                  IconMessage("a", "0f")):
        assert parse_server_message(serialize_server_message(reply)) == reply


@pytest.mark.parametrize("message", [
    {"type": "cursor_watch"}, {"type": "cursor_watch", "on": 1}, {"type": "windows_get"},
    {"type": "windows_get", "request_id": "a", "title": True},
    {"type": "window_move", "request_id": "a"},
    {"type": "window_move", "request_id": "a", "display_id": "d", "hwnd": 5},
    {"type": "window_move", "request_id": "a", "display_id": "d", "from_display_id": None},
    {"type": "icon_get", "request_id": "a", "key": "C:\\Windows\\explorer.exe"},
    {"type": "icon_get", "request_id": "a"},
])
def test_the_phone_names_only_displays_and_keys(message: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps(message))
    assert err.value.code == "INVALID_PAYLOAD"


# -- icons ---------------------------------------------------------------------------


def test_png_and_pixels() -> None:
    rgba = bytes(range(16))
    assert decoded(png(2, 2, rgba)) == (2, 2, rgba)
    with pytest.raises(ValueError):
        png(2, 2, b"\0")
    assert rgba_from_bgra(bytes([1, 2, 3, 128])) == bytes([3, 2, 1, 128])
    old = bytes([1, 2, 3, 0]) * 2  # an icon without alpha: the mask decides
    assert rgba_from_bgra(old, bytes([0] * 4 + [255] * 4)) == bytes([3, 2, 1, 255, 3, 2, 1, 0])
    assert rgba_from_bgra(old) == bytes([3, 2, 1, 255]) * 2


async def test_a_file_is_read_again_only_when_it_changed(tmp_path: Path) -> None:
    program, reads = tmp_path / "a.exe", []
    program.write_bytes(b"1")

    def read(path: str) -> bytes | None:
        reads.append(path)
        return program.read_bytes()

    store = IconStore(read)
    first = await store.keys([str(program), str(program)])
    assert reads == []  # nobody waits for a picture to get a key
    for _ in range(2):
        assert await store.get(first[str(program)]) == b"1" and await store.keys([str(program)]) == first
    assert len(reads) == 1
    program.write_bytes(b"22")
    second = await store.keys([str(program)])
    assert second != first and await store.get(second[str(program)]) == b"22"
    other = IconStore(read)  # after a restart: a key can't be guessed from the file
    assert await other.keys([str(program)]) != second and await other.get(second[str(program)]) is None


async def test_a_program_without_an_icon_is_no_error() -> None:
    def fail(path: str) -> bytes | None:
        raise OSError(path)

    for read in (fail, lambda path: None, lambda path: b"x" * 100_000):  # the last one is too large to send
        store = IconStore(read)
        key = (await store.keys(["x"]))["x"]
        assert await store.get(key) is None and await store.keys(["x"]) == {}  # known by now
    assert await IconStore(fail).get("00") is None


async def test_a_program_that_changes_while_it_is_read(tmp_path: Path) -> None:
    program = tmp_path / "a.exe"
    program.write_bytes(b"1")

    def read(path: str) -> bytes | None:
        program.write_bytes(b"an update")
        return b"half of it"

    store = IconStore(read)
    key = (await store.keys([str(program)]))[str(program)]
    assert await store.get(key) is None and (await store.keys([str(program)]))[str(program)] != key


async def test_a_stuck_disk_keeps_no_name_waiting(monkeypatch: pytest.MonkeyPatch) -> None:
    gate = threading.Event()
    monkeypatch.setattr(app_icons, "READ_TIMEOUT_S", 0.05)
    monkeypatch.setattr(app_icons, "LOOK_TIMEOUT_S", 0.05)
    store = IconStore(lambda path: b"icon" if gate.wait(5) else None)
    keys = await store.keys(["a", "b"])
    assert await store.get(keys["a"]) is None and await store.get(keys["b"]) is None  # one stuck thread, not two
    assert await store.keys(["a", "b"]) == keys
    monkeypatch.setattr(app_icons, "_stamp", lambda path: gate.wait(5) and None)
    assert await store.keys(["a", "c"]) == await store.keys(["a"]) == {"a": keys["a"]}  # what was known
    gate.set()
    for _ in range(100):
        if not store._reading.locked():
            break
        await asyncio.sleep(0.01)
    monkeypatch.undo()
    assert await store.get(keys["b"]) == b"icon"


async def test_the_phone_gets_icons_by_key(serve: Factory) -> None:  # noqa: F811
    desk = MockDesk()
    desk.open[VLC.id] = [1]
    srv = await serve(config(), launcher=AppLauncher(desk, AnyFiles()), icons=IconStore(sample_icon),
                      displays=MockDisplayController())
    async with ws(srv, HOME) as phone:
        await login(phone)
        await send_json(phone, type="apps_get", request_id="a")
        brave, vlc = (await recv_json(phone))["apps"]
        assert "display_id" not in brave and vlc["display_id"] == "mock-main"
        assert brave["icon_key"] != vlc["icon_key"] and "exe" not in json.dumps([brave, vlc])
        await send_json(phone, type="icon_get", request_id="b", key=brave["icon_key"])
        reply = await recv_json(phone)
        assert (reply["type"], reply["request_id"], reply["key"]) == ("icon", "b", brave["icon_key"])
        assert decoded(base64.b64decode(reply["png"]))[:2] == (48, 48)
        await send_json(phone, type="icon_get", request_id="c", key="ffff")
        assert (await recv_json(phone))["png"] is None
        assert srv.icons is not None  # another program's picture, which nobody told this phone of
        await send_json(phone, type="icon_get", request_id="d", key=(await srv.icons.keys(["secret.exe"]))["secret.exe"])
        assert (await recv_json(phone))["png"] is None
    async with ws(srv) as phone:  # away from home, where only VLC is allowed
        await login(phone)
        await send_json(phone, type="apps_get", request_id="a")
        assert (await recv_json(phone))["apps"] == []


# -- windows ---------------------------------------------------------------------------


async def move(phone: Any, **fields: Any) -> tuple[str, dict[str, Any] | None]:
    await send_json(phone, type="window_move", request_id="m", **fields)
    reply = await recv_json(phone)
    assert reply["type"] == "windows_state" and reply["request_id"] == "m", reply
    return reply["result"], reply["window"]


async def test_the_foreground_window_moves(serve: Factory) -> None:  # noqa: F811
    windows = MockWindows()
    srv = await serve(displays=MockDisplayController(), windows=windows, icons=IconStore(sample_icon))
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["windows"] is True
        await send_json(phone, type="windows_get", request_id="a")
        reply = await recv_json(phone)
        key = reply["window"].pop("icon_key")
        assert reply == {"type": "windows_state", "request_id": "a",
                         "window": {"name": "Brave", "display_id": "mock-main"}}
        assert key and "exe" not in json.dumps(reply)
        result, window = await move(phone, display_id="mock-left")
        assert result == "ok" and window is not None and window["display_id"] == "mock-left"
        # The window on the TV comes to the main display and in front.
        result, window = await move(phone, display_id="mock-main", from_display_id="mock-tv")
        assert result == "ok" and window is not None
        assert (window["name"], window["display_id"]) == ("VLC media player", "mock-main")
        assert (await move(phone, display_id="mock-main", from_display_id="mock-tv"))[0] == "no_window"
        assert (await move(phone, display_id="gone"))[0] == "not_found"
        assert (await move(phone, display_id="mock-main", from_display_id="gone"))[0] == "not_found"
        windows.windows.clear()
        assert await move(phone, display_id="mock-tv") == ("no_window", None)
        windows.windows.append(DeskWindow(1, "", "Film", (1, 2, 3, 4)))
        await send_json(phone, type="windows_get", request_id="a")
        assert (await recv_json(phone))["window"] == {"name": "Film"}


async def test_windows_that_stay_and_other_changes(serve: Factory, monkeypatch: pytest.MonkeyPatch) -> None:  # noqa: F811
    windows = MockWindows()
    srv = await serve(displays=MockDisplayController(), windows=windows)
    async with ws(srv, HOME) as phone:
        await login(phone)
        monkeypatch.setattr(windows, "move", lambda window, screen: False)
        assert (await move(phone, display_id="mock-tv"))[0] == "failed"
        monkeypatch.setattr(windows, "move", lambda window, screen: 1 / 0)
        assert (await move(phone, display_id="mock-tv"))[0] == "failed"
        srv._entering_fullscreen = True
        assert (await move(phone, display_id="mock-tv"))[0] == "busy"


async def test_windows_and_cursor_are_for_home_only(serve: Factory) -> None:  # noqa: F811
    srv = await serve(displays=MockDisplayController(), windows=MockWindows())
    async with ws(srv) as phone:
        hello = await login(phone)
        assert "windows" not in hello and "cursor" not in hello
        for msg in ({"type": "windows_get", "request_id": "a"}, {"type": "cursor_watch", "on": True},
                    {"type": "window_move", "request_id": "a", "display_id": "mock-tv"}):
            await send_json(phone, **msg)
            assert (await recv_json(phone))["code"] == "UNAUTHORIZED"
        await sync(phone)
    old = await serve()
    async with ws(old, HOME) as phone:  # a PC without these
        hello = await login(phone)
        assert "windows" not in hello and "cursor" not in hello


# -- cursor ---------------------------------------------------------------------------


async def test_the_cursor_is_reported_only_while_watched(serve: Factory) -> None:  # noqa: F811
    srv = await serve(displays=MockDisplayController())
    mock(srv).cursor = (10, 20)
    async with ws(srv, HOME) as phone:
        assert (await login(phone))["cursor"] is True
        await sync(phone)
        assert srv.in_control is not None
        watch = srv.in_control.watch
        assert not watch.on
        await send_json(phone, type="cursor_watch", on=True)
        assert await recv_json(phone) == {"type": "cursor", "x": 10, "y": 20}
        await sync(phone)  # at rest: nothing more
        mock(srv).warp_cursor(-300, 40)
        assert await recv_json(phone) == {"type": "cursor", "x": -300, "y": 40}
        await send_json(phone, type="cursor_watch", on=True)  # again: the place, though it is the same
        assert await recv_json(phone) == {"type": "cursor", "x": -300, "y": 40}
        await send_json(phone, type="cursor_watch", on=False)
        await sync(phone)
        mock(srv).warp_cursor(1, 1)
        await sync(phone)
        assert not watch.on
        await send_json(phone, type="cursor_watch", on=True)
        await recv_json(phone)
    for _ in range(100):
        if not watch.on:
            break
        await __import__("asyncio").sleep(0.02)
    assert not watch.on  # ends with the session


# -- Win32, with fake DLLs --------------------------------------------------------------


class FakeUser32:
    """Windows with a place, a state and a class name; moving them works unless ``stuck``."""

    def __init__(self, windows: dict[int, dict[str, Any]], foreground: int = 0) -> None:
        self.all, self.front, self.stuck, self.calls = windows, foreground, False, []
        for name in ("GetForegroundWindow", "GetAncestor", "GetClassNameW", "SetWindowPos", "SetWindowPlacement",
                     "MonitorFromPoint", "MonitorFromWindow", "GetMonitorInfoW", "GetWindowRect",
                     "GetWindowPlacement", "GetWindow", "GetWindowLongW", "IsWindowVisible", "IsIconic",
                     "IsHungAppWindow", "EnumWindows", "GetCursorPos", "IsZoomed", "IsWindow",
                     "PostMessageW", "ShowWindowAsync"):
            method = getattr(self, "_" + name)
            setattr(self, name, _Function(method))

    def _GetForegroundWindow(self) -> int:
        return self.front

    def _GetAncestor(self, hwnd: int, kind: int) -> int:
        return self.all[hwnd].get("root", hwnd)

    def _GetClassNameW(self, hwnd: int, buffer: Any, size: int) -> int:
        buffer.value = self.all[hwnd].get("class", "App")
        return len(buffer.value)

    def _GetWindow(self, hwnd: int, kind: int) -> int:
        return self.all[hwnd].get("owner", 0)

    def _GetWindowLongW(self, hwnd: int, index: int) -> int:
        return self.all[hwnd].get("exstyle", 0) if index == -20 else self.all[hwnd].get("style", 0xCF0000)

    def _IsWindowVisible(self, hwnd: int) -> bool:
        return hwnd in self.all and self.all[hwnd].get("visible", True)

    def _IsWindow(self, hwnd: int) -> bool:
        return hwnd in self.all

    def _PostMessageW(self, hwnd: int, msg: int, wparam: int, lparam: int) -> bool:
        assert (msg, wparam, lparam) == (0x10, 0, 0)
        self.calls.append(f"close {hwnd}")
        return not self.stuck

    def _ShowWindowAsync(self, hwnd: int, cmd: int) -> bool:
        self.calls.append(f"async {cmd}")
        if not self.stuck:
            window = self.all[hwnd]
            if cmd == 6:
                window["before"] = window.get("maximized", False)
            window.update(minimized=cmd == 6, maximized=cmd == 3 or (cmd == 9 and window.pop("before", False)))
        return not self.stuck

    def _IsIconic(self, hwnd: int) -> bool:
        return self.all[hwnd].get("minimized", False)

    def _IsZoomed(self, hwnd: int) -> bool:
        return self.all[hwnd].get("maximized", False)

    def _IsHungAppWindow(self, hwnd: int) -> bool:
        return self.all[hwnd].get("hung", False)

    def _EnumWindows(self, callback: Any, _param: int) -> bool:
        return all(callback(hwnd, 0) for hwnd in self.all)

    def _GetCursorPos(self, point: Any) -> bool:
        return False

    def _screen(self, x: int, y: int) -> int:
        return next((i + 1 for i, (a, b, c, d) in enumerate((LEFT, MAIN, TV)) if a <= x < c and b <= y < d), 0)

    def _MonitorFromPoint(self, point: Any, flag: int) -> int:
        return self._screen(point.x, point.y)

    def _MonitorFromWindow(self, hwnd: int, flag: int) -> int:
        window = self.all[hwnd]  # a minimized one is at (-32000, -32000); Windows uses the place it had
        left, top, right, bottom = window["normal" if window.get("minimized") and "normal" in window else "rect"]
        return self._screen((left + right) // 2, (top + bottom) // 2)

    def _GetMonitorInfoW(self, monitor: int, info: Any) -> bool:
        left, top, right, bottom = (LEFT, MAIN, TV)[monitor - 1]
        info = info._obj
        info.rcMonitor.left, info.rcMonitor.top, info.rcMonitor.right, info.rcMonitor.bottom = left, top, right, bottom
        info.rcWork.left, info.rcWork.top, info.rcWork.right, info.rcWork.bottom = left, top, right, bottom - 48
        return True

    def _GetWindowRect(self, hwnd: int, rect: Any) -> bool:
        rect = rect._obj
        rect.left, rect.top, rect.right, rect.bottom = self.all[hwnd]["rect"]
        return True

    def _GetWindowPlacement(self, hwnd: int, place: Any) -> bool:
        place._obj.showCmd = 3 if self.all[hwnd].get("maximized") else 1
        normal = place._obj.rcNormalPosition
        normal.left, normal.top, normal.right, normal.bottom = self.all[hwnd].get("normal", self.all[hwnd]["rect"])
        return True

    def _SetWindowPos(self, hwnd: int, after: Any, x: int, y: int, w: int, h: int, flags: int) -> bool:
        self.calls.append("pos")
        if not self.stuck:
            self.all[hwnd]["rect"] = (x, y, x + w, y + h)
        return not self.stuck

    def _SetWindowPlacement(self, hwnd: int, place: Any) -> bool:
        normal = place._obj.rcNormalPosition
        rect = (normal.left, normal.top, normal.right, normal.bottom)
        self.calls.append(f"show {place._obj.showCmd}")
        if not self.stuck:
            self.all[hwnd].update(rect=rect, normal=rect, maximized=place._obj.showCmd == 3)
        return not self.stuck


class _Function:
    argtypes: Any = None
    restype: Any = None

    def __init__(self, call: Any) -> None:
        self._call = call

    def __call__(self, *args: Any) -> Any:
        return self._call(*args)


class FakeApi:
    callback_type = staticmethod(lambda function: function)

    def __init__(self, windows: dict[int, dict[str, Any]], foreground: int = 0) -> None:
        self.user32 = FakeUser32(windows, foreground)
        self.paths_read: list[int] = []

    def thread(self, hwnd: int) -> tuple[int, int]:
        found = self.user32.all.get(hwnd)
        return (0, 0) if found is None else (found.get("thread", hwnd + 1000), found.get("pid", hwnd))

    def started(self, pid: int) -> int:
        return self._of(pid).get("started", 7)

    def image_path(self, pid: int) -> str:
        self.paths_read.append(pid)
        return self._of(pid).get("path", r"C:\Apps\Player.exe")

    def _of(self, pid: int) -> dict[str, Any]:
        return next(w for hwnd, w in self.user32.all.items() if w.get("pid", hwnd) == pid)

    def title(self, hwnd: int) -> str:
        return self.user32.all[hwnd].get("title", "A secret title")


class FakeDwm:
    def __init__(self, hidden: set[int] = frozenset()) -> None:  # type: ignore[assignment]
        def attribute(hwnd: int, kind: int, value: Any, size: int) -> int:
            value._obj.value = 2 if hwnd in hidden else 0
            return 0

        self.DwmGetWindowAttribute = _Function(attribute)


FILMS = "Contoso.Films_8wekyb3d8bbwe!App"


def registered(app_id: str) -> str:
    """What Windows calls a Store app."""
    if app_id != FILMS:
        raise OSError("unknown")
    return "Films"


def win32(windows: dict[int, dict[str, Any]], foreground: int = 0, describe: Any = lambda path: "A player",
          hidden: set[int] = frozenset()) -> Win32Windows:  # type: ignore[assignment]
    return Win32Windows(describe, api=FakeApi(windows, foreground), dwm=FakeDwm(hidden), sleep=lambda s: None,
                        app_id=lambda hwnd: windows[hwnd].get("app_id"), store_name=registered)


def test_what_is_in_front() -> None:
    windows: dict[int, dict[str, Any]] = {
        1: {"rect": (100, 100, 900, 700)},
        2: {"rect": (200, 200, 300, 300), "root": 1},  # its dialog
        3: {"rect": (0, 0, 9, 9), "class": "Progman"},
        4: {"rect": (3000, 0, 3100, 90), "path": r"C:\Windows\System32\ApplicationFrameHost.exe",
            "app_id": FILMS},
        5: {"rect": (0, 0, 9, 9), "path": ""},
        6: {"rect": (0, 0, 9, 9), "title": ""}}

    def front(number: int, **kwargs: Any) -> DeskWindow | None:
        return win32(windows, number, **kwargs).foreground()

    player = DeskWindow(1, r"C:\Apps\Player.exe", "A player", MAIN)
    assert front(1) == front(2) == player and front(0) is front(3) is front(6) is None
    assert front(4) == DeskWindow(4, "", "Films", TV)
    assert front(5) == DeskWindow(5, "", "Unknown app", MAIN)

    def unreadable(path: str) -> str:
        raise OSError

    assert front(1, describe=unreadable).name == front(1, describe=lambda path: "").name == "Player"  # type: ignore[union-attr]


def test_the_topmost_window_of_a_display() -> None:
    on_tv = {"rect": (3000, 100, 3900, 700)}
    windows = {1: {"rect": (0, 0, 90, 90)}, 2: {**on_tv, "minimized": True}, 3: {**on_tv, "exstyle": 0x80},
               4: {**on_tv, "owner": 1}, 5: {**on_tv, "class": "WorkerW"}, 6: on_tv, 7: on_tv, 8: on_tv}
    desk = win32(windows, hidden={6})
    assert desk.topmost(TV).handle == 7 and desk.topmost(LEFT) is None  # type: ignore[union-attr]


def test_moving_keeps_what_the_window_is() -> None:
    normal, large = {"rect": (100, 100, 900, 700)}, {"rect": (-8, -8, 2568, 1400), "maximized": True,
                                                    "normal": (100, 100, 900, 700)}
    video = {"rect": MAIN, "style": 0x10000000}
    windows = {1: normal, 2: large, 3: video}
    desk = win32(windows, 1)
    assert desk.move(desk.foreground(), TV)  # type: ignore[arg-type]
    left, top, right, bottom = windows[1]["rect"]
    assert (right - left, bottom - top) == (800, 600) and 2560 < left and bottom < 2160 - 48
    desk = win32(windows, 2)
    assert desk.move(desk.foreground(), TV)  # type: ignore[arg-type]
    assert desk._api.user32.calls == ["show 1", "show 3"] and windows[2]["normal"][0] > 2560
    desk = win32(windows, 3)
    assert not desk.move(desk.foreground(), TV) and windows[3]["rect"] == MAIN  # type: ignore[arg-type]


def test_a_window_that_does_not_move_is_said() -> None:
    windows: dict[int, dict[str, Any]] = {1: {"rect": (100, 100, 900, 700)}}
    desk = win32(windows, 1)
    desk._api.user32.stuck = True  # a program with administrator rights
    window = desk.foreground()
    assert window is not None and not desk.move(window, TV)
    windows[1]["hung"] = True
    desk._api.user32.calls.clear()
    assert not desk.move(window, TV) and desk._api.user32.calls == []


def test_the_place_on_the_other_display() -> None:
    assert moved((0, 0, 800, 600), MAIN, LEFT) == (-2560, 0, -1760, 600)
    assert moved((1760, 840, 2560, 1440), MAIN, TV) == (5600, 1560, 6400, 2160)  # stays in the corner
    assert moved(MAIN, MAIN, (0, 0, 1000, 500)) == (0, 0, 1000, 500)  # never larger than the display


# -- the real thing (Windows CI) ----------------------------------------------------------


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_real_icons_and_names() -> None:
    from pcremote.win32_files import Win32Files
    from pcremote.win32_icons import icon_reader

    read, root = icon_reader(), Path(r"C:\Windows")
    before = ctypes.windll.user32.GetGuiResources(ctypes.windll.kernel32.GetCurrentProcess(), 0)  # type: ignore[attr-defined]
    for _ in range(20):
        width, height, rgba = decoded(read(str(root / "explorer.exe")) or b"")
    alpha = rgba[3::4]
    assert (width, height) == (96, 96) and 0 in alpha and max(alpha) == 255 and len(set(rgba)) > 20
    assert ctypes.windll.user32.GetGuiResources(ctypes.windll.kernel32.GetCurrentProcess(), 0) <= before + 5  # type: ignore[attr-defined]
    assert read(r"C:\nothing\here.exe") is None
    assert Win32Files().description(str(root / "explorer.exe"))


@pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
def test_real_window_is_found() -> None:
    """Only looks, except for its own Notepad-like test window, which it moves on its display."""
    from pcremote.win32_files import Win32Files

    desk = Win32Windows(Win32Files().description)
    desk.foreground()  # whatever is there: no error
    code = "import tkinter as t; r=t.Tk(); r.title('PcRemote CI window'); r.geometry('300x200+50+50'); r.mainloop()"
    child = subprocess.Popen([sys.executable, "-c", code])
    try:
        found: list[int] = []

        @desk._api.callback_type
        def inspect(hwnd: int, _param: int) -> bool:
            if desk._api.title(hwnd) == "PcRemote CI window":
                found.append(hwnd)
            return True

        end = time.monotonic() + 15
        while not found and time.monotonic() < end:
            desk._api.user32.EnumWindows(inspect, 0)
            time.sleep(0.2)
        if not found:
            pytest.skip("no window appeared")
        assert desk._is_app(found[0])
        window = desk._describe_window(found[0])
        assert window.path.casefold().endswith(".exe") and window.name and window.screen is not None
        assert desk.move(window, window.screen)

        def listed() -> DeskWindow:
            return next(w for w in desk.scan(5).windows if w.handle == found[0])

        seen = listed()
        assert (seen.path, seen.title, seen.state, seen.screen) == (window.path, "PcRemote CI window", "normal", window.screen)
        looked = desk.look(found[0])
        assert looked == seen and looked is not None and looked.id == seen.id
        desk._api.user32.ShowWindowAsync(found[0], 3)  # SW_MAXIMIZE
        end = time.monotonic() + 5
        while listed().state != "maximized" and time.monotonic() < end:
            time.sleep(0.1)
        large = listed()
        assert (large.state, large.id) == ("maximized", seen.id) and large.screen is not None
        assert desk.move(large, large.screen) and listed().state == "maximized"  # restored and maximized again
        desk._api.user32.ShowWindowAsync(found[0], 6)  # SW_MINIMIZE
        end = time.monotonic() + 5
        while listed().state != "minimized" and time.monotonic() < end:
            time.sleep(0.1)
        away = listed()
        assert (away.state, away.screen, away.id) == ("minimized", window.screen, seen.id)
    finally:
        child.kill()
    child.wait()
    end = time.monotonic() + 5
    while (left := desk.look(found[0])) is not None and time.monotonic() < end:
        time.sleep(0.1)
    assert left is None  # gone, and nothing else is taken for it
    with pytest.raises(OSError):
        store_app_name("Not.Installed_0123456789abc!App")
