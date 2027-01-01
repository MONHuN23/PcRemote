"""Media control under load: merged seek taps, slow apps, slider bursts, hung windows, window scans."""
from __future__ import annotations

import asyncio
import threading
import time
from collections.abc import Iterator
from dataclasses import replace
from types import SimpleNamespace
from typing import Any

import pytest

from pcremote import win32_video
from pcremote.media import MediaController
from pcremote.protocol import MediaSession, MediaSessionMessage, MediaStateMessage
from pcremote.win32_tabs import UIA_TAB_ITEM_CONTROL_TYPE_ID, Win32TabFinder
from pcremote.win32_video import (
    MatchedVideoWindow,
    activate_window,
    find_jump_target,
    find_video_window,
    locate_media,
)
from test_media import FakeOp, FakeProvider, FakeWinSession, fake_winrt  # noqa: F401 - fixture
from test_media_polish import _FakeWindowApi

CHROME = MediaSession(id="chrome.exe", app="Chrome", title="Cat video", status="playing",
                      position=10.0, duration=1000.0, can_play_pause=True, can_seek=True, can_next=True)
EDGE = replace(CHROME, id="MSEdge", app="Edge", title="Lofi beats")


class Player(FakeProvider):
    """Applies seeks, counts look-ups and can be held up at any point."""

    def __init__(self, *sessions: MediaSession) -> None:
        super().__init__(list(sessions))
        self.listed = 0
        self.volumes: list[tuple[str, int]] = []
        self.hold_control: threading.Event | None = None
        self.hold_after_control: threading.Event | None = None

    def sessions(self) -> list[MediaSession]:
        self.listed += 1
        if self.calls and self.hold_after_control is not None:
            self.hold_after_control.wait(5)
        return super().sessions()

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        if self.hold_control is not None:
            self.hold_control.wait(5)
        return super().control(session_id, action, offset)

    def app_volume(self, session: MediaSession, value: int | None = None) -> int | None:
        if value is not None:
            self.volumes.append((session.id, value))
        return 50


@pytest.fixture
def make() -> Iterator[Any]:
    made: list[MediaController] = []

    def build(provider: Any, **kw: Any) -> MediaController:
        kw.setdefault("settle_delay", 0)
        made.append(MediaController(lambda: provider, **kw))
        return made[-1]

    yield build
    for controller in made:
        controller.close()


def seek(offset: float, session: str | None = None) -> MediaSessionMessage:
    return MediaSessionMessage("seek", session=session, offset=offset)


async def start(controller: MediaController, *messages: MediaSessionMessage) -> list[asyncio.Task[Any]]:
    tasks = []
    for msg in messages:
        tasks.append(asyncio.create_task(controller.handle(msg)))
        await asyncio.sleep(0.02)  # let the worker reach the held call
    return tasks


# ---- seek taps ----------------------------------------------------------------------

async def test_waiting_seeks_are_added_up(make: Any) -> None:
    player = Player(CHROME)
    player.hold_control = threading.Event()
    controller = make(player)
    tasks = await start(controller, *[seek(15)] * 6)
    player.hold_control.set()
    replies = await asyncio.gather(*tasks)
    assert [c[2] for c in player.calls] == [15, 75]
    assert [r.result for r in replies if r] == ["ok", "ok"]
    assert controller._seeks == {}


async def test_more_taps_than_the_queue_limit_are_not_lost(make: Any) -> None:
    player = Player(CHROME)
    player.hold_control = threading.Event()
    tasks = await start(make(player), *[seek(5)] * 20)
    player.hold_control.set()
    await asyncio.gather(*tasks)
    assert sum(c[2] for c in player.calls) == 100


async def test_seeks_for_different_sessions_stay_apart(make: Any) -> None:
    player = Player(CHROME, EDGE)
    player.hold_control = threading.Event()
    tasks = await start(make(player), seek(1, "chrome.exe"), seek(15, "chrome.exe"), seek(-15, "MSEdge"))
    player.hold_control.set()
    await asyncio.gather(*tasks)
    assert [(c[0], c[2]) for c in player.calls] == [("chrome.exe", 1), ("chrome.exe", 15), ("MSEdge", -15)]


async def test_seek_after_next_is_not_merged_into_an_earlier_seek(make: Any) -> None:
    player = Player(CHROME)
    player.hold_control = threading.Event()
    tasks = await start(make(player), seek(1), seek(15), MediaSessionMessage("next"), seek(30))
    player.hold_control.set()
    await asyncio.gather(*tasks)
    assert [(c[1], c[2]) for c in player.calls] == [("seek", 1), ("seek", 15), ("next", 0), ("seek", 30)]


async def test_forward_and_back_cancel_out(make: Any) -> None:
    player = Player(CHROME)
    player.hold_control = threading.Event()
    tasks = await start(make(player), seek(1), seek(15), seek(-15))
    player.hold_control.set()
    replies = await asyncio.gather(*tasks)
    assert [c[2] for c in player.calls] == [1]
    assert replies[1].result == "ok"


async def test_timed_out_seek_leaves_nothing_behind(make: Any) -> None:
    player = Player(CHROME)
    player.hold_control = threading.Event()
    controller = make(player, timeout=0.15)
    replies = await asyncio.gather(*await start(controller, seek(1), seek(15)))
    assert [r.result for r in replies] == ["failed", "failed"]
    assert controller._seeks == {}
    player.hold_control.set()


# ---- slow apps ----------------------------------------------------------------------

async def test_command_done_before_the_timeout_is_not_reported_as_failed(make: Any) -> None:
    player = Player(CHROME)
    controller = make(player, timeout=0.15)
    before = await controller.handle(MediaSessionMessage("query"))
    player.hold_after_control = threading.Event()
    reply = await controller.handle(MediaSessionMessage("pause"))
    assert reply == replace(before, result="ok")  # the phone keeps its player list
    # The next request is stuck behind it and was never carried out.
    assert (await controller.handle(MediaSessionMessage("next"))).result == "failed"
    player.hold_after_control.set()


async def test_timed_out_lookup_cannot_send_a_late_pause(make: Any) -> None:
    player = Player(CHROME)
    player.block = threading.Event()
    controller = make(player, timeout=0.15)
    try:
        assert (await controller.handle(MediaSessionMessage("pause"))).result == "failed"
        assert player.listed == 1
    finally:
        player.block.set()
    # The next query runs on the same thread, after the old lookup has returned.
    await controller.handle(MediaSessionMessage("query"))
    assert player.calls == []


async def test_first_pass_of_a_command_skips_volume_and_fullscreen(make: Any) -> None:
    order: list[str] = []

    class Recorder(Player):
        def app_levels(self, session: MediaSession) -> tuple[int, bool]:
            order.append("volume")
            return 50, False

        def control(self, *args: Any) -> bool:
            order.append("control")
            return True

    controller = make(Recorder(CHROME), find_video_window=lambda _s: order.append("window"))
    assert (await controller.handle(MediaSessionMessage("pause"))).result == "ok"
    assert order == ["control", "volume", "window"]


def test_app_that_hangs_on_its_title_is_asked_only_once(
    fake_winrt: Any, monkeypatch: pytest.MonkeyPatch,  # noqa: F811
) -> None:
    from pcremote import win32_media

    now = [100.0]
    monkeypatch.setattr(win32_media, "time", SimpleNamespace(monotonic=lambda: now[0]))
    asked: list[float] = []

    class Hung(FakeWinSession):
        def try_get_media_properties_async(self) -> FakeOp:
            asked.append(now[0])
            return FakeOp(None, finishes=False)

    fake_winrt.sessions = [Hung("vlc.exe", ""), FakeWinSession("chrome.exe", "Video")]
    provider = win32_media.WinRtMediaProvider()
    for _ in range(3):
        assert [(s.id, s.title) for s in provider.sessions()] == [("vlc.exe", ""), ("chrome.exe", "Video")]
    assert len(asked) == 1
    assert provider.control("vlc.exe", "play_pause")
    now[0] += win32_media.SLOW_APP_RETRY_S
    provider.sessions()
    assert len(asked) == 2


# ---- volume slider ------------------------------------------------------------------

async def test_volume_steps_look_up_the_player_once(make: Any) -> None:
    now = [0.0]
    player = Player(CHROME, EDGE)
    controller = make(player, clock=lambda: now[0])
    for value in range(10):
        await controller.set_app_volume("chrome.exe", value)
    assert player.listed == 1
    assert player.volumes == [("chrome.exe", v) for v in range(10)]
    await controller.set_app_volume("MSEdge", 7)  # another app is never served from memory
    assert player.volumes[-1] == ("MSEdge", 7) and player.listed == 2
    now[0] += 1.0
    await controller.set_app_volume("MSEdge", 8)
    assert player.listed == 3
    await controller.handle(MediaSessionMessage("pause"))
    listed = player.listed
    await controller.set_app_volume("MSEdge", 9)
    assert player.listed == listed + 1
    controller.change_owner()
    player.items = [CHROME]
    await controller.set_app_volume("MSEdge", 10)
    assert player.listed == listed + 2
    assert player.volumes[-1] == ("MSEdge", 9)


# ---- windows ------------------------------------------------------------------------

def window(title: str = "X", exe: str = "chrome.exe", pid: int = 1, **kw: Any) -> dict[str, Any]:
    return {"title": title, "exe": exe, "pid": pid, "rect": (0, 0, 1920, 1080), **kw}


def ticking() -> dict[str, Any]:
    now = [0.0]
    return {"clock": lambda: now[0], "sleep": lambda dt: now.__setitem__(0, now[0] + dt)}


def test_hung_target_window_is_left_alone() -> None:
    api = _FakeWindowApi({1: window(iconic=True, hung=True)}, fg_after_direct=1)
    assert activate_window(1, api, **ticking()) is False
    assert api.events == []


def test_hung_foreground_window_skips_the_input_bridge() -> None:
    api = _FakeWindowApi({1: window(), 2: window(pid=2, hung=True)}, foreground=2, fg_after_alt=1)

    def alt(down: bool) -> None:
        api.events.append(("alt", down))

    assert activate_window(1, api, alt_key_event=alt, **ticking()) is True
    assert not any(e[0] == "attach" for e in api.events)


def test_fullscreen_activation_uses_the_input_bridge() -> None:
    api = _FakeWindowApi({1: window("Cat video - Google Chrome"), 2: window(pid=2, exe="other.exe")},
                         foreground=2, fg_after_attach=1)
    match = MatchedVideoWindow(api, 1, 1, "Cat video")
    assert match.activate() is True
    assert match.is_foreground()
    assert ("attach", True) in api.events and ("attach", False) in api.events
    api.windows[1]["title"] = "Other tab - Google Chrome"
    api.events.clear()
    assert match.activate() is False and api.events == []


def test_refused_alt_release_is_repeated(monkeypatch: pytest.MonkeyPatch) -> None:
    results = [1, 0, 1]
    sent: list[int] = []

    def send_input(_n: int, item: Any, _size: int) -> int:
        sent.append(item._obj.ki.dwFlags)
        return results.pop(0)

    monkeypatch.setattr(win32_video, "_window_api",
                        lambda: SimpleNamespace(user32=SimpleNamespace(SendInput=send_input)))
    win32_video.send_alt_key(True)
    win32_video.send_alt_key(False)
    assert sent == [0, 2, 2]


def test_poll_scans_the_windows_at_most_twice() -> None:
    api = _FakeWindowApi({h: window(f"Tab {h} - Google Chrome", pid=7) for h in range(1, 41)})
    scans: list[int] = []
    enum = api.user32.EnumWindows
    api.user32.EnumWindows = lambda *args: scans.append(1) or enum(*args)
    assert locate_media(CHROME, api=api).can_jump
    find_video_window(CHROME, api=api)
    assert len(scans) == 2


def test_process_names_are_remembered_briefly(monkeypatch: pytest.MonkeyPatch) -> None:
    now = [0.0]
    monkeypatch.setattr(win32_video.time, "monotonic", lambda: now[0])
    api = object.__new__(win32_video._WindowApi)
    api._exe_cache, api._app_id_cache = {}, {}
    reads: list[int] = []
    api._read_executable = lambda pid: reads.append(pid) or f"{pid}.exe"  # type: ignore[method-assign]
    assert [api.executable(1), api.executable(1), api.executable(2)] == ["1.exe", "1.exe", "2.exe"]
    assert reads == [1, 2]
    now[0] += win32_video.PID_CACHE_S
    api.executable(1)
    assert reads == [1, 2, 1]


@pytest.mark.parametrize("caption,found", [
    ("Lofi beats and 3 more pages - Personal - Microsoft\u200b Edge", True),
    ("Lofi beats és további 3 lap - Személyes - Microsoft Edge", True),
    ("(2) Lofi beats and 1 more page - Microsoft Edge", True),
    ("Lofi beats and chill - Personal - Microsoft Edge", False),
    ("Lofi beats and chill 2 hours - YouTube and 3 more pages - Personal - Microsoft Edge", False),
    ("Lofi beats and chill - Chrome", False),
])
def test_edge_caption_with_tab_count(caption: str, found: bool) -> None:
    api = _FakeWindowApi({5: window(caption, "msedge.exe")}, foreground=5)
    match = find_video_window(EDGE, api=api)
    assert (match is not None) is found
    assert (find_jump_target(EDGE, api=api) is not None) is found
    if match is not None:
        assert match.is_foreground()
    # Only Edge writes such captions.
    assert find_video_window(replace(EDGE, app="Chrome"), api=_FakeWindowApi({5: window(caption)})) is None


def test_edge_exact_caption_wins_over_a_counted_one() -> None:
    api = _FakeWindowApi({1: window("Lofi beats and 3 more pages - Microsoft Edge", "msedge.exe"),
                          2: window("Lofi beats - Microsoft Edge", "msedge.exe")})
    match = find_video_window(EDGE, api=api)
    assert match is not None and match.hwnd == 2


# ---- tab search cut short -------------------------------------------------------------

@pytest.mark.parametrize("name,complete,windows,selected", [
    ("Lofi beats - YouTube", True, [1], 1),
    ("Lofi beats - YouTube", False, [1], None),  # a second match may be further down
    ("(3) Lofi beats", False, [1], 1),
    ("Lofi beats", False, [1, 2], None),
])
def test_incomplete_tab_search_never_guesses(
    monkeypatch: pytest.MonkeyPatch, name: str, complete: bool, windows: list[int], selected: int | None,
) -> None:
    released: list[int] = []
    monkeypatch.setattr("pcremote.win32_tabs.com_release", released.append)
    finder = Win32TabFinder(SimpleNamespace(), SimpleNamespace())
    finder._uia = 1
    monkeypatch.setattr(finder, "_control_walker", lambda _uia: 99)
    monkeypatch.setattr(finder, "_find_matching_tab_in_window",
                        lambda _u, _w, hwnd, *_: ([10], complete) if hwnd == 1 else ([], complete))
    monkeypatch.setattr(finder, "_property", lambda _elem, _prop: name)
    monkeypatch.setattr(finder, "_select_tab", lambda _elem: True)
    assert finder.find_and_activate_tab(windows, "Lofi beats") == selected
    assert sorted(released) == [10, 99]


def test_node_limit_marks_the_search_incomplete(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("pcremote.win32_tabs.com_release", lambda _ptr: None)
    finder = Win32TabFinder(SimpleNamespace(), SimpleNamespace(), max_nodes=3)
    children = {1: [2, 3, 4, 5]}
    monkeypatch.setattr(finder, "_element_from_handle", lambda _u, _h: 1)
    monkeypatch.setattr(finder, "_first_child", lambda _w, e: children.get(e, [None])[0])
    monkeypatch.setattr(finder, "_next_sibling", lambda _w, e: e + 1 if e < 5 else None)
    monkeypatch.setattr(finder, "_property",
                        lambda e, prop: "Lofi" if prop == 30005 else (0 if e == 1 else UIA_TAB_ITEM_CONTROL_TYPE_ID))
    deadline = time.monotonic() + 60
    matches, complete = finder._find_matching_tab_in_window(1, 9, 55, "Lofi", deadline)
    assert matches == [2, 3] and complete is False
    finder._max_nodes = 100
    matches, complete = finder._find_matching_tab_in_window(1, 9, 55, "Lofi", deadline)
    assert matches == [2, 3, 4, 5] and complete is True


def test_timeout_without_earlier_state_is_still_a_plain_failure() -> None:
    async def run() -> MediaStateMessage | None:
        player = Player(CHROME)
        player.block = threading.Event()
        controller = MediaController(lambda: player, timeout=0.05)
        try:
            return await controller.handle(MediaSessionMessage("query"))
        finally:
            player.block.set()
            controller.close()

    assert asyncio.run(run()) == MediaStateMessage(available=True, result="failed")
