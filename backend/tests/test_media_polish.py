"""Bundle 1 tests: protocol extensions, jump targeting, activation, UIA tabs, display labels."""
from __future__ import annotations

import ctypes
import json
from dataclasses import replace
from types import SimpleNamespace
from typing import Any

import pytest
from websockets.asyncio.client import connect

from pcremote.config import ServerConfig
from pcremote.display_backend import MOCK_DISPLAYS, MockDisplayController
from pcremote.input_backend import LoggingMockInputController
from pcremote.media import MediaController
from pcremote.protocol import (
    JUMP_DETAILS,
    DisplayInfo,
    DisplaysMessage,
    MediaSession,
    MediaSessionMessage,
    MediaStateMessage,
    ProtocolError,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer
from pcremote.win32_focus import (
    UIA_CONTROL_TYPE_PROPERTY_ID,
    VARIANT,
    VT_BSTR,
    VT_I4,
)
from pcremote.win32_tabs import (
    UIA_DOCUMENT_CONTROL_TYPE_ID,
    UIA_NAME_PROPERTY_ID,
    UIA_TAB_ITEM_CONTROL_TYPE_ID,
    Win32TabFinder,
    tab_title_matches,
)
from pcremote.win32_video import (
    SW_RESTORE,
    JumpCandidate,
    activate_window,
    find_browser_windows,
    find_jump_target,
    find_video_window,
    locate_media,
)


# ---- protocol extensions -------------------------------------------------------------


def test_media_session_location_fields_omitted_when_absent_and_round_tripped() -> None:
    bare = MediaSession(id="brave.exe", app="Brave", title="Mix", status="playing")
    bare_raw = json.loads(serialize_server_message(MediaStateMessage(True, (bare,), "brave.exe")))
    sess = bare_raw["sessions"][0]
    assert "under_cursor" not in sess
    assert "display_id" not in sess
    assert "display_name" not in sess

    rich = replace(
        bare, can_jump=True, under_cursor=True,
        display_id="1a2b3-1102", display_name="TCL TV",
        monitor_center=(4480, 1080), monitor_rect=(2560, 0, 6400, 2160),
    )
    rich_json = serialize_server_message(MediaStateMessage(True, (rich,), "brave.exe"))
    rich_raw = json.loads(rich_json)
    rs = rich_raw["sessions"][0]
    assert rs["under_cursor"] is True
    assert rs["display_id"] == "1a2b3-1102"
    assert rs["display_name"] == "TCL TV"
    assert "monitor_center" not in rs
    assert "monitor_rect" not in rs

    parsed = parse_server_message(rich_json)
    assert isinstance(parsed, MediaStateMessage)
    assert parsed.sessions[0].under_cursor is True
    assert parsed.sessions[0].display_id == "1a2b3-1102"
    assert parsed.sessions[0].display_name == "TCL TV"


def test_jump_follow_cursor_and_displays_jump_detail_round_trip() -> None:
    msg = MediaSessionMessage("jump", "brave.exe", follow_cursor=True)
    raw = serialize_client_message(msg)
    assert json.loads(raw)["follow_cursor"] is True
    assert parse_client_message(raw) == msg

    bare = DisplaysMessage(True, (), None, "ok")
    assert "jump_detail" not in json.loads(serialize_server_message(bare))

    for detail in JUMP_DETAILS:
        dmsg = DisplaysMessage(True, (), None, "ok", jump_detail=detail)
        djson = serialize_server_message(dmsg)
        assert json.loads(djson)["jump_detail"] == detail
        assert parse_server_message(djson) == dmsg

    bad = json.dumps({"type": "displays", "available": True, "displays": [],
                      "locked": None, "result": "ok", "jump_detail": "bogus"})
    with pytest.raises(ProtocolError):
        parse_server_message(bad)


# ---- win32_video jump targeting & activation ----------------------------------------


class _FakeWindowApi:
    def __init__(
        self,
        windows: dict[int, dict[str, Any]],
        *,
        foreground: int = 0,
        cursor: tuple[int, int] = (100, 100),
        attach_ok: bool = True,
        fg_after_direct: int | None = None,
        fg_after_attach: int | None = None,
        fg_after_alt: int | None = None,
        raise_on_direct: bool = False,
        raise_on_attach_fg: bool = False,
        raise_on_alt_fg: bool = False,
        cur_tid: int = 10,
    ) -> None:
        self.windows = windows
        self.foreground = foreground
        self.cursor = cursor
        self.events: list[tuple[Any, ...]] = []
        self.callback_type = lambda fn: fn

        def enum_windows(cb: Any, _lparam: int) -> bool:
            for hwnd in self.windows:
                if not cb(hwnd, 0):
                    break
            return True

        def set_fg(hwnd: int) -> bool:
            self.events.append(("set_fg", hwnd))
            if raise_on_direct and not any(e[0] == "attach" for e in self.events):
                raise RuntimeError("direct fail")
            if raise_on_attach_fg and any(e == ("attach", True) for e in self.events) and not any(
                e == ("attach", False) for e in self.events
            ):
                raise RuntimeError("attach fg fail")
            if raise_on_alt_fg and any(e == ("alt", True) for e in self.events):
                raise RuntimeError("alt fg fail")
            in_alt = any(e == ("alt", True) for e in self.events)
            in_attach = any(e == ("attach", True) for e in self.events)
            if in_alt and fg_after_alt is not None:
                self.foreground = fg_after_alt
            elif in_attach and fg_after_attach is not None:
                self.foreground = fg_after_attach
            elif fg_after_direct is not None:
                self.foreground = fg_after_direct
            return self.foreground == hwnd

        def attach_thread(t1: int, t2: int, attach: bool) -> bool:
            self.events.append(("attach", attach))
            return attach_ok if attach else True

        def show_window(hwnd: int, cmd: int) -> bool:
            self.events.append(("show", hwnd, cmd))
            if cmd == SW_RESTORE and hwnd in self.windows:
                self.windows[hwnd]["iconic"] = False
            return True

        def get_monitor_info(_mon: int, info_ptr: Any) -> bool:
            info = info_ptr._obj
            left, top, right, bottom = self.windows[int(_mon)]["rect"]
            info.rcMonitor.left = left
            info.rcMonitor.top = top
            info.rcMonitor.right = right
            info.rcMonitor.bottom = bottom
            return True

        def get_cursor_pos(pt_ptr: Any) -> bool:
            pt_ptr._obj.x, pt_ptr._obj.y = self.cursor
            return True

        self.user32 = SimpleNamespace(
            EnumWindows=enum_windows,
            IsWindowVisible=lambda h: self.windows[h].get("visible", True),
            IsIconic=lambda h: self.windows[h].get("iconic", False),
            GetWindow=lambda h, _cmd: self.windows[h].get("owner", 0),
            MonitorFromWindow=lambda h, _flags: h if h in self.windows and self.windows[h].get("rect") else 0,
            GetMonitorInfoW=get_monitor_info,
            GetCursorPos=get_cursor_pos,
            GetForegroundWindow=lambda: self.foreground,
            SetForegroundWindow=set_fg,
            ShowWindowAsync=show_window,
            IsHungAppWindow=lambda h: self.windows.get(h, {}).get("hung", False),
            BringWindowToTop=lambda h: self.events.append(("bring_top", h)) or True,
            AttachThreadInput=attach_thread,
            GetWindowThreadProcessId=lambda h, _p: self.windows.get(h, {}).get("tid", 99),
        )
        self.kernel32 = SimpleNamespace(GetCurrentThreadId=lambda: cur_tid)

    def pid(self, hwnd: int) -> int:
        return int(self.windows[hwnd]["pid"])

    def title(self, hwnd: int) -> str:
        return str(self.windows[hwnd]["title"])

    def executable(self, pid: int) -> str:
        for w in self.windows.values():
            if w["pid"] == pid:
                return str(w["exe"])
        return ""

    def app_id(self, pid: int) -> str:
        return ""


def test_find_jump_target_supports_minimized_and_standalone_tie_break() -> None:
    api = _FakeWindowApi({
        10: {"pid": 1, "exe": "spotify.exe", "title": "Spotify Free", "iconic": True, "rect": (0, 0, 1920, 1080)},
    })
    spotify = MediaSession("Spotify.exe", "Spotify", title="Focus mix", status="paused")
    assert find_video_window(spotify, api=api) is None  # fullscreen helper stays browser-only
    cand = find_jump_target(spotify, api=api)
    assert cand == JumpCandidate(10, 1, "Spotify Free", False, True, False)

    # Two VLC windows: tie-break by title substring, reject when ambiguous.
    vlc_api = _FakeWindowApi({
        20: {"pid": 2, "exe": "vlc.exe", "title": "Alpha.mkv - VLC media player", "rect": (0, 0, 1920, 1080)},
        21: {"pid": 3, "exe": "vlc.exe", "title": "Beta.mkv - VLC media player", "rect": (1920, 0, 3840, 1080)},
    })
    assert find_jump_target(MediaSession("vlc.exe", "VLC", title="Beta.mkv", status="playing"), api=vlc_api) == \
        JumpCandidate(21, 3, "Beta.mkv - VLC media player", False, False, False)
    assert find_jump_target(MediaSession("vlc.exe", "VLC", title="Gamma.mkv", status="playing"), api=vlc_api) is None


def test_locate_media_single_browser_fallback_vs_multi_window() -> None:
    brave = MediaSession("brave.exe", "Brave", title="Evening playlist", status="playing")
    one_win = _FakeWindowApi({
        1: {"pid": 100, "exe": "brave.exe", "title": "Docs - Brave", "iconic": True, "rect": (2560, 0, 6400, 2160)},
    }, cursor=(3000, 500))
    located = locate_media(brave, api=one_win)
    assert located.monitor_center == (4480, 1080)
    assert located.monitor_rect == (2560, 0, 6400, 2160)
    assert located.under_cursor is True

    two_wins = _FakeWindowApi({
        1: {"pid": 100, "exe": "brave.exe", "title": "Docs - Brave", "rect": (0, 0, 1920, 1080)},
        2: {"pid": 100, "exe": "brave.exe", "title": "Mail - Brave", "rect": (2560, 0, 6400, 2160)},
    })
    multi_located = locate_media(brave, api=two_wins)
    assert multi_located.monitor_center is None
    assert multi_located.can_jump is True
    assert find_browser_windows(brave, api=two_wins) == [1, 2]
    # find_video_window remains strict (returns None when title doesn't match or iconic).
    assert find_video_window(brave, api=one_win) is None


def test_locate_media_minimized_uses_window_placement_normal_rect() -> None:
    api = _FakeWindowApi({
        10: {"pid": 1, "exe": "spotify.exe", "title": "Spotify Free", "iconic": True, "rect": (2560, 0, 6400, 2160)},
    })
    # Simulate Windows moving iconic windows off-screen so MonitorFromWindow returns primary
    # while GetWindowPlacement + MonitorFromRect returns the real TV monitor.
    api.user32.MonitorFromWindow = lambda _h, _f: 0

    def get_placement(hwnd: int, wp_ptr: Any) -> bool:
        wp = wp_ptr._obj
        wp.rcNormalPosition.left, wp.rcNormalPosition.top = 2700, 100
        wp.rcNormalPosition.right, wp.rcNormalPosition.bottom = 4200, 1200
        return hwnd == 10

    api.user32.GetWindowPlacement = get_placement
    api.user32.MonitorFromRect = lambda rc_ptr, _f: 10 if rc_ptr._obj.left >= 2560 else 0

    spotify = MediaSession("Spotify.exe", "Spotify", title="Focus mix", status="paused")
    located = locate_media(spotify, api=api)
    assert located.monitor_center == (4480, 1080)
    assert located.monitor_rect == (2560, 0, 6400, 2160)
    assert located.can_jump is True


def test_activate_window_escalation_and_guaranteed_cleanup() -> None:
    now = [0.0]

    def clock() -> float:
        return now[0]

    def sleep(dt: float) -> None:
        now[0] += dt

    # Direct success on iconic window restores once and skips AttachThreadInput / Alt.
    api1 = _FakeWindowApi({1: {"pid": 1, "exe": "brave.exe", "title": "X", "iconic": True}}, fg_after_direct=1)
    assert activate_window(1, api1, sleep=sleep, clock=clock) is True
    assert ("show", 1, SW_RESTORE) in api1.events
    assert not any(e[0] == "attach" for e in api1.events)

    # Non-iconic (maximized/fullscreen) window never receives SW_RESTORE.
    api_max = _FakeWindowApi({1: {"pid": 1, "exe": "brave.exe", "title": "X", "iconic": False}}, fg_after_direct=1)
    assert activate_window(1, api_max, sleep=sleep, clock=clock) is True
    assert not any(e[0] == "show" for e in api_max.events)

    # Direct failure escalates to AttachThreadInput and detaches even on exception.
    now[0] = 0.0
    api2 = _FakeWindowApi(
        {1: {"pid": 1, "exe": "brave.exe", "title": "X"}, 2: {"pid": 2, "exe": "other.exe", "title": "FG", "tid": 77}},
        foreground=2, raise_on_attach_fg=True,
    )
    alt_events: list[bool] = []
    assert activate_window(1, api2, alt_key_event=alt_events.append, sleep=sleep, clock=clock) is False
    assert ("attach", True) in api2.events and ("attach", False) in api2.events
    assert alt_events == [True, False]

    # Alt fallback releases key even if SetForegroundWindow raises.
    now[0] = 0.0
    api3 = _FakeWindowApi(
        {1: {"pid": 1, "exe": "brave.exe", "title": "X"}, 2: {"pid": 2, "exe": "other.exe", "title": "FG", "tid": 77}},
        foreground=2, raise_on_alt_fg=True,
    )
    alt_events3: list[bool] = []
    assert activate_window(1, api3, alt_key_event=alt_events3.append, sleep=sleep, clock=clock) is False
    assert alt_events3 == [True, False]


# ---- win32_tabs locale-agnostic matcher & fake COM lifecycle -------------------------


def test_tab_title_matches_locale_agnostic_and_unread_prefix() -> None:
    assert tab_title_matches("Evening playlist - Hang lejátszása - Brave", "Evening playlist")
    assert tab_title_matches("(3) Evening playlist — YouTube", "Evening playlist")
    assert tab_title_matches("Evening playlist", "Evening playlist")
    assert not tab_title_matches("Evening playlist Extended", "Evening playlist")
    assert not tab_title_matches("Something else", "")


def test_tab_finder_skips_document_enforces_uniqueness_and_releases_com(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    class _FakeNode:
        def __init__(self, ctype: int, name: str = "", children: list[_FakeNode] | None = None) -> None:
            self.ctype = ctype
            self.name = name
            self.children = children or []
            self.selected = False

    def run_tree(root: _FakeNode, title: str, *, max_nodes: int = 500) -> tuple[int | None, list[_FakeNode], int, int]:
        nodes: list[_FakeNode] = []
        refs = 0
        variants = 0
        # Build flat pointer table 1..N.
        node_by_id: dict[int, _FakeNode] = {}
        parent_map: dict[int, list[int]] = {}

        def register(n: _FakeNode) -> int:
            nid = len(node_by_id) + 1
            node_by_id[nid] = n
            nodes.append(n)
            child_ids = [register(c) for c in n.children]
            parent_map[nid] = child_ids
            return nid

        root_id = register(root)
        next_handle = 1000
        handle_to_node: dict[int, int] = {}

        def alloc(nid: int) -> int:
            nonlocal next_handle, refs
            h = next_handle
            next_handle += 1
            handle_to_node[h] = nid
            refs += 1
            return h

        def release(ptr: int) -> None:
            nonlocal refs
            refs -= 1

        def var_clear(_v: Any) -> int:
            nonlocal variants
            variants -= 1
            return 0

        fake_ole32 = SimpleNamespace(CoInitializeEx=lambda *_: 0, CoUninitialize=lambda: None,
                                     CoCreateInstance=lambda *args: (setattr(args[4]._obj, "value", 1) or 0))
        fake_oleaut32 = SimpleNamespace(VariantClear=var_clear)

        finder = Win32TabFinder(fake_ole32, fake_oleaut32, max_nodes=max_nodes)
        finder._uia = 1
        monkeypatch.setattr("pcremote.win32_tabs.com_release", release)
        monkeypatch.setattr(finder, "_control_walker", lambda _uia: alloc(0))
        monkeypatch.setattr(finder, "_element_from_handle", lambda _uia, _hwnd: alloc(root_id))

        def first_child(_w: int, elem: int) -> int | None:
            nid = handle_to_node[elem]
            kids = parent_map.get(nid, [])
            return alloc(kids[0]) if kids else None

        def next_sibling(_w: int, elem: int) -> int | None:
            nid = handle_to_node[elem]
            for kids in parent_map.values():
                if nid in kids:
                    idx = kids.index(nid)
                    return alloc(kids[idx + 1]) if idx + 1 < len(kids) else None
            return None

        def prop(elem: int, pid: int) -> Any:
            nonlocal variants
            n = node_by_id[handle_to_node[elem]]
            variants += 1
            try:
                if pid == UIA_CONTROL_TYPE_PROPERTY_ID:
                    return n.ctype
                if pid == UIA_NAME_PROPERTY_ID:
                    return n.name
                return None
            finally:
                var_clear(None)

        def select(elem: int) -> bool:
            node_by_id[handle_to_node[elem]].selected = True
            return True

        monkeypatch.setattr(finder, "_first_child", first_child)
        monkeypatch.setattr(finder, "_next_sibling", next_sibling)
        monkeypatch.setattr(finder, "_property", prop)
        monkeypatch.setattr(finder, "_select_tab", select)
        result = finder.find_and_activate_tab([55], title)
        return result, nodes, refs, variants

    # 1. Unique tab matched, UIA_Document subtree skipped, zero COM/VARIANT leaks.
    doc_tab = _FakeNode(UIA_TAB_ITEM_CONTROL_TYPE_ID, "Target Video - DOM Fake")
    real_tab = _FakeNode(UIA_TAB_ITEM_CONTROL_TYPE_ID, "(2) Target Video - Hang - Brave")
    root = _FakeNode(50032, children=[
        _FakeNode(UIA_DOCUMENT_CONTROL_TYPE_ID, children=[doc_tab]),
        _FakeNode(50018, children=[real_tab]),
    ])
    res, _nodes, refs, variants = run_tree(root, "Target Video")
    assert res == 55
    assert real_tab.selected is True
    assert doc_tab.selected is False
    assert refs == 0 and variants == 0

    # 2. Ambiguous duplicate tabs: never guesses, still zero leaks.
    dup1 = _FakeNode(UIA_TAB_ITEM_CONTROL_TYPE_ID, "Target Video - Brave")
    dup2 = _FakeNode(UIA_TAB_ITEM_CONTROL_TYPE_ID, "Target Video - Brave")
    dup_root = _FakeNode(50032, children=[dup1, dup2])
    res2, _, refs2, variants2 = run_tree(dup_root, "Target Video")
    assert res2 is None
    assert not dup1.selected and not dup2.selected
    assert refs2 == 0 and variants2 == 0


# ---- server integration: display enrichment & follow_cursor jump --------------------


class _CountingDisplayProvider(MockDisplayController):
    def __init__(self) -> None:
        super().__init__()
        self.refresh_flags: list[bool] = []

    def list_displays(self, *, refresh_brightness: bool = False) -> list[DisplayInfo]:
        self.refresh_flags.append(refresh_brightness)
        return super().list_displays(refresh_brightness=refresh_brightness)


class _SimpleProvider:
    def __init__(self, items: list[MediaSession]) -> None:
        self.items = items

    def sessions(self) -> list[MediaSession]:
        return list(self.items)

    def app_volume(self, session: MediaSession, value: int | None = None) -> int | None:
        return None

    def control(self, session_id: str, action: str, offset: float = 0.0) -> bool:
        return True

    def close(self) -> None:
        pass


@pytest.mark.asyncio
async def test_server_enriches_display_nickname_without_brightness_refresh_and_jump_follow_cursor() -> None:
    tv = MOCK_DISPLAYS[2]
    main = MOCK_DISPLAYS[1]
    assert tv.stable_key is not None
    cfg = ServerConfig(ws_port=0, auth_enabled=False, display_names={tv.stable_key: "Living TV"})
    provider = _SimpleProvider([
        MediaSession("brave.exe", "Brave", title="TV Video", status="playing",
                     monitor_center=(tv.x + tv.width // 2, tv.y + tv.height // 2),
                     monitor_rect=(tv.x, tv.y, tv.x + tv.width, tv.y + tv.height),
                     under_cursor=True),
        MediaSession("spotify.exe", "Spotify", title="Main Mix", status="playing",
                     monitor_center=(main.x + main.width // 2, main.y + main.height // 2),
                     monitor_rect=(main.x, main.y, main.x + main.width, main.y + main.height),
                     under_cursor=False),
    ])
    activated: list[int] = []
    media = MediaController(
        lambda: provider,
        find_jump_target=lambda s: JumpCandidate(101 if s.id == "brave.exe" else 202, 1, s.title, s.id == "brave.exe", False, True),
        window_activator=lambda hwnd: activated.append(hwnd) or True,
    )
    displays = _CountingDisplayProvider()
    srv = PcRemoteServer(cfg, LoggingMockInputController(), media=media, displays=displays)
    await srv.start()
    try:
        async with connect(f"ws://127.0.0.1:{srv.port}/ws") as ws:
            await ws.recv()  # hello
            await ws.send(json.dumps({"type": "auth", "pin": ""}))
            await ws.recv()  # auth_ok

            await ws.send(json.dumps({"type": "media_session", "action": "query"}))
            state = json.loads(await ws.recv())
            by_id = {s["id"]: s for s in state["sessions"]}
            assert by_id["brave.exe"]["display_name"] == "Living TV"
            assert by_id["brave.exe"]["display_id"] == tv.id
            assert by_id["brave.exe"]["under_cursor"] is True
            assert by_id["spotify.exe"]["display_name"] == main.name
            # Poll only refreshed without brightness queries.
            assert displays.refresh_flags == [False]

            # Primary Jump with follow_cursor=True picks cursor-display Brave even when request says spotify.exe.
            await ws.send(json.dumps({
                "type": "media_session", "action": "jump", "session": "spotify.exe", "follow_cursor": True,
            }))
            jumped = json.loads(await ws.recv())
            assert jumped["type"] == "displays"
            assert jumped["result"] == "ok"
            assert jumped["jump_detail"] == "focused"
            assert activated == [101]

            # Explicit Jump with follow_cursor=False never substitutes when session vanished.
            await ws.send(json.dumps({
                "type": "media_session", "action": "jump", "session": "gone.exe", "follow_cursor": False,
            }))
            failed = json.loads(await ws.recv())
            assert failed["type"] == "media_state"
            assert failed["result"] == "jump_failed"
    finally:
        await srv.stop()


@pytest.mark.asyncio
async def test_multi_window_background_tab_jump_resolves_lazily_via_uia() -> None:
    tv = MOCK_DISPLAYS[2]
    tv_center = (tv.x + tv.width // 2, tv.y + tv.height // 2)
    cfg = ServerConfig(ws_port=0, auth_enabled=False)
    # Multi-window browser background tab: can_jump=True, monitor_center=None on poll.
    provider = _SimpleProvider([
        MediaSession("Brave", "Brave", title="Statisztika 1", status="paused", can_jump=True),
    ])
    tab_calls: list[tuple[tuple[int, ...], str]] = []
    activated: list[int] = []

    def fake_tab_activator(hwnds: Any, title: str) -> int | None:
        tab_calls.append((tuple(hwnds), title))
        return 202 if title == "Statisztika 1" else None

    media = MediaController(
        lambda: provider,
        find_browser_windows=lambda _s: [101, 202, 303],
        tab_activator=fake_tab_activator,
        window_monitor_center=lambda hwnd: tv_center if hwnd == 202 else None,
        window_activator=lambda hwnd: activated.append(hwnd) or True,
    )
    srv = PcRemoteServer(cfg, LoggingMockInputController(), media=media, displays=MockDisplayController())
    await srv.start()
    try:
        async with connect(f"ws://127.0.0.1:{srv.port}/ws") as ws:
            await ws.recv()  # hello
            await ws.send(json.dumps({"type": "auth", "pin": ""}))
            await ws.recv()  # auth_ok

            # Poll never invokes UIA tab_activator.
            await ws.send(json.dumps({"type": "media_session", "action": "query"}))
            polled = json.loads(await ws.recv())
            assert polled["sessions"][0]["can_jump"] is True
            assert tab_calls == []

            # Explicit jump invokes UIA once, resolves TV monitor center, warps cursor, and focuses window.
            await ws.send(json.dumps({"type": "media_session", "action": "jump", "session": "Brave"}))
            jumped = json.loads(await ws.recv())
            assert jumped["type"] == "displays"
            assert jumped["result"] == "ok"
            assert jumped["jump_detail"] == "tab_activated"
            assert tab_calls == [((101, 202, 303), "Statisztika 1")]
            assert activated == [202]
            assert ("warp", tv_center[0], tv_center[1]) in srv.input.events
    finally:
        await srv.stop()
