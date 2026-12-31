"""W1 to W6 from ``research/OPEN_QUESTIONS.md#r9-issues``, each as a small fixed scene (M9.1, A1).

Written before anything was changed. W3 and W5 are repaired by M9.1. The others belong to M9.2 and
M9.3: they are strict ``xfail``s, so the suite says so as soon as one of them is repaired.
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
from test_window_desk import MAIN, TV, win32

PRIVATE = "Felmondás – Kovács Anna.docx"  # made up: what a caption could give away


def service(desk: Any, icons: IconStore | None = None) -> WindowService:
    async def displays() -> Any:
        return MockDisplayController().list_displays()

    return WindowService(desk, icons, displays, dict, lambda: False)


@pytest.mark.xfail(strict=True, reason="W1, for B1: window_move means whatever is in front by then")
async def test_w1_the_window_that_the_phone_saw_is_the_one_that_moves() -> None:
    desk = MockWindows()
    windows = service(desk)
    seen = await windows.answer(WindowsGetMessage("a"), lambda: True)
    assert isinstance(seen, WindowsStateMessage) and seen.window is not None and seen.window.name == "Brave"
    desk.windows.reverse()  # something else comes to the front between the look and the move
    await windows.answer(WindowMoveMessage("b", "mock-left"), lambda: True)
    assert next(w for w in desk.windows if w.name == "VLC media player").screen == TV


@pytest.mark.xfail(strict=True, reason="W2, for B1: the session is not checked again before the focus")
async def test_w2_nothing_comes_forward_for_a_phone_that_is_gone() -> None:
    here, forward = [True], []

    class Desk(MockWindows):
        def move(self, window: DeskWindow, screen: Any) -> bool:
            here[0] = False  # the phone goes away while Windows works
            return super().move(window, screen)

        def bring_forward(self, window: DeskWindow) -> bool:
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


@pytest.mark.xfail(strict=True, reason="W4, for B2 and C2: workspace coordinates are used as screen ones")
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


@pytest.mark.xfail(strict=True, reason="W4, for C2: only the display is read back")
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


async def test_w6_an_app_that_was_running_a_moment_ago_is_started_again() -> None:
    """What ``app_launch`` is for, and stays: a favorite takes one tap. But a phone that shows
    "Running" has no way to ask for the window only. B gives it one (B2 to B4)."""
    desk = MockDesk()
    desk.open[BRAVE.id] = [1]
    apps = AppLauncher(desk, AnyFiles())
    assert (await apps.running([BRAVE]))[BRAVE.id][0] is True
    desk.open.clear()  # closed since the phone looked
    assert await apps.launch(BRAVE, lambda: True) == "opened"
    assert [call for call, _ in desk.calls] == ["start", "forward"]
