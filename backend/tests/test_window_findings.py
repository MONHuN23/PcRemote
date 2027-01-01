"""W1 to W6 from ``research/OPEN_QUESTIONS.md#r9-issues``, each as a small fixed scene (M9.1, A1).

W3 and W5 are repaired by M9.1, W1, W2 and W6 by M9.2. W4 also covers minimized and
fullscreen windows, and the size.
"""
from __future__ import annotations

from pathlib import Path
from typing import Any

import pytest

from pcremote.app_icons import IconStore
from pcremote.display_backend import MockDisplayController
from pcremote.launcher import AppLauncher, MockDesk
from pcremote.protocol import WindowMoveMessage, WindowsGetMessage, WindowsStateMessage
from pcremote.win32_files import AnyFiles
from pcremote.window_desk import DeskWindow, MockWindows, WindowService
from test_launcher import BRAVE
from test_remote_route import HOME, Factory, serve, ws  # noqa: F401
from test_server import login, recv_json, send_json
from test_window_desk import LEFT, MAIN, TV, win32
from test_window_list import ask, config, desk, pc

PRIVATE = "Felmondás – Kovács Anna.docx"  # made up: what a caption could give away


def service(desk: Any, icons: IconStore | None = None) -> WindowService:
    async def displays() -> Any:
        return MockDisplayController().list_displays()

    return WindowService(desk, icons, displays, dict, lambda: False)


async def test_w1_the_window_that_the_phone_saw_is_the_one_that_moves(serve: Factory) -> None:  # noqa: F811
    """``window_move`` still means the window in front, whichever it is by then. What the phone shows
    in a list is moved by its ref (M9.2)."""
    srv = await pc(serve, config(window_actions_enabled=True))
    async with ws(srv, HOME) as phone:
        await login(phone)
        seen = next(row for row in (await ask(phone))["windows"] if row["front"])
        desk(srv).windows.reverse()  # something else comes to the front between the look and the move
        await send_json(phone, type="window_action", request_id="a", ref=seen["ref"], action="move",
                        display_id="mock-left")
        reply = await recv_json(phone)
    assert reply["result"] == "ok" and reply["window"]["name"] == seen["name"] == "Brave"
    assert {w.name: w.screen for w in desk(srv).windows} == {"Brave": LEFT, "VLC media player": TV}


async def test_w2_nothing_comes_forward_for_a_phone_that_is_gone() -> None:
    here, forward = [True], []

    class Desk(MockWindows):
        def move(self, window: DeskWindow, screen: Any, **kwargs: Any) -> bool:
            here[0] = False  # the phone goes away while Windows works
            return super().move(window, screen)

        def bring_forward(self, window: DeskWindow, **kwargs: Any) -> bool:
            forward.append(window.handle)
            return False

    await service(Desk()).answer(WindowMoveMessage("a", "mock-main", "mock-tv"), lambda: here[0])
    assert forward == []


async def test_w3_a_store_apps_caption_is_never_its_name() -> None:
    frame = {"rect": (100, 100, 900, 700), "title": PRIVATE,
             "path": r"C:\Windows\System32\ApplicationFrameHost.exe"}
    reply = await service(win32({1: frame}, 1)).answer(WindowsGetMessage("a"), lambda: True)
    assert isinstance(reply, WindowsStateMessage) and reply.window is not None
    assert reply.window.name and "Kovács" not in repr(reply)


@pytest.mark.parametrize("maximized", [False, True])
async def test_front_move_and_recovery_keep_logical_size(maximized: bool, monkeypatch: pytest.MonkeyPatch) -> None:
    # 800 x 600 physical at 125% is 640 x 480 logical on either display.
    bounds = (100, 100, 900, 700)
    window: dict[str, Any] = {"rect": MAIN if maximized else bounds, "normal": bounds,
                              "maximized": maximized}
    desk = win32({1: window}, 1)
    client = service(desk)

    def size() -> tuple[int, int]:
        left, top, right, bottom = window["normal" if maximized else "rect"]
        return right - left, bottom - top

    out = await client.answer(WindowMoveMessage("out", "mock-tv"), lambda: True)
    assert out.result == "ok" and size() == (1280, 960)  # 200%
    # Keep recovery focus entirely inside the fake.
    monkeypatch.setattr(desk, "bring_forward", lambda *args, **kwargs: True)
    back = await client.answer(WindowMoveMessage("back", "mock-main", "mock-tv"), lambda: True)
    assert back.result == "ok" and size() == (800, 600)
    assert window["maximized"] is maximized


def test_w4_a_maximized_window_keeps_its_place_beside_a_taskbar_on_the_left() -> None:
    """``rcNormalPosition`` starts at the corner of the work area, not of the screen."""
    windows: dict[int, dict[str, Any]] = {
        1: {"rect": (-8, -8, 2568, 1400), "maximized": True, "normal": (0, 0, 800, 600)}}
    desk = win32(windows, 1)
    user32, info = desk._api.user32, desk._api.user32._GetMonitorInfoW

    def with_taskbar(monitor: int, value: Any) -> bool:
        info(monitor, value)
        value._obj.rcWork.left += 60  # on every display
        return True

    user32.GetMonitorInfoW._call = with_taskbar
    assert desk.move(desk.foreground(), TV)  # type: ignore[arg-type]
    # In the corner of one work area, so in the corner of the other: (2560, 0) for Windows.
    assert windows[1]["normal"][:2] == (2560, 0)


def test_w4_a_window_that_was_not_maximized_again_is_no_success() -> None:
    windows: dict[int, dict[str, Any]] = {
        1: {"rect": MAIN, "maximized": True, "normal": (100, 100, 900, 700)}}
    desk = win32(windows, 1)
    user32, place = desk._api.user32, desk._api.user32._SetWindowPlacement

    def second_one_fails(hwnd: int, value: Any) -> bool:
        if value._obj.showCmd == 3:
            return False
        windows[hwnd]["maximized"] = False
        return bool(place(hwnd, value))

    user32.SetWindowPlacement._call = second_one_fails
    assert not desk.move(desk.foreground(), TV)  # type: ignore[arg-type]


async def test_w5_an_icon_that_is_offered_can_be_fetched(tmp_path: Path) -> None:
    programs = [tmp_path / f"{i}.exe" for i in range(65)]
    for i, program in enumerate(programs):
        program.write_bytes(b"icon %d" % i)
    icons = IconStore(lambda path: Path(path).read_bytes())
    for program in programs:
        await icons.get((await icons.keys([str(program)]))[str(program)])
    first = str(programs[0])
    key = (await icons.keys([first]))[first]
    assert await icons.get(key) == b"icon 0"


async def test_w6_an_app_that_was_running_a_moment_ago_is_not_started_again() -> None:
    """Without ``start``, for a phone that shows "Running" (M9.2). With it, a favorite takes one tap."""
    desk = MockDesk()
    desk.open[BRAVE.id] = [1]
    apps = AppLauncher(desk, AnyFiles())
    assert (await apps.running([BRAVE]))[BRAVE.id][0] is True
    desk.open.clear()  # closed since the phone looked
    assert await apps.launch(BRAVE, lambda: True, start=False) == "closed" and desk.calls == []
    assert await apps.launch(BRAVE, lambda: True) == "opened"
    assert [call for call, _ in desk.calls] == ["start", "forward"]
