"""``Win32TabList`` against an in-process fake browser window made of real COM vtables.

Checks the exact slots, the SAFEARRAY decoding and that every reference is released.
"""
from __future__ import annotations

import ctypes
from types import SimpleNamespace
from typing import Any

import pytest
from test_win32_focus import E_FAIL, FakeComObject, FakeOle32

from pcremote import win32_focus as wf
from pcremote import win32_tab_list as tl
from pcremote import win32_tabs as wt
from pcremote.browser_tabs import RawTab, sounding_tabs
from pcremote.win32_video import chromium_windows, find_browser_windows

PANE, TAB, DOCUMENT, BUTTON = 50033, wt.UIA_TAB_ITEM_CONTROL_TYPE_ID, wt.UIA_DOCUMENT_CONTROL_TYPE_ID, 50000


class Node:
    def __init__(self, kind: int, name: str = "", *children: Node, selected: bool | None = None,
                 cls: str = "", offscreen: bool = False, rid: tuple[int, ...] = ()) -> None:
        self.kind, self.name, self.children, self.selected = kind, name, children, selected
        self.cls, self.offscreen, self.rid = cls, offscreen, rid
        self.reads = 0
        self.focused = 0


def icon(offscreen: bool = False) -> Node:
    return Node(BUTTON, "", cls=tl.ALERT_ICON_CLASS, offscreen=offscreen)


class FakeBrowser:
    """UI Automation over ``{hwnd: root node}``; counts references and arrays."""

    def __init__(self, windows: dict[int, Node]) -> None:
        self.windows = windows
        self.node_of: dict[int, tuple[Node, Node | None]] = {}  # pointer -> node, parent
        self.objects: list[FakeComObject] = []
        self.keep: list[Any] = []
        self.arrays = 0
        self.now = 0.0
        self.step = 0.0
        self.empty_first = False
        self.walker = self._make_walker()
        void, out = ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)

        def from_handle(_this: int, hwnd: int, result: Any) -> int:
            if hwnd not in self.windows:
                return E_FAIL
            result[0] = self._element(self.windows[hwnd], None)
            return 0

        def get_walker(_this: int, result: Any) -> int:
            self.walker.refs += 1
            result[0] = self.walker.ptr
            return 0

        self.uia = FakeComObject({
            wt.SLOT_ELEMENT_FROM_HANDLE: self._fn(from_handle, void, out),
            wt.SLOT_GET_CONTROL_VIEW_WALKER: self._fn(get_walker, out),
        }, size=24)

    @staticmethod
    def _fn(func: Any, *args: Any) -> Any:
        return wf._FUNCTYPE(wf.HRESULT, ctypes.c_void_p, *args)(func)

    def _make_walker(self) -> FakeComObject:
        void, out = ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)

        def first(_this: int, elem: int, result: Any) -> int:
            node, _ = self.node_of[elem]
            if self.empty_first and node in self.windows.values():
                self.empty_first = False
                result[0] = None
                return 0
            result[0] = self._element(node.children[0], node) if node.children else None
            return 0

        def following(_this: int, elem: int, result: Any) -> int:
            node, parent = self.node_of[elem]
            siblings = parent.children if parent else (node,)
            place = siblings.index(node) + 1
            result[0] = self._element(siblings[place], parent) if place < len(siblings) else None
            return 0

        return FakeComObject({wt.SLOT_GET_FIRST_CHILD_ELEMENT: self._fn(first, void, out),
                              wt.SLOT_GET_NEXT_SIBLING_ELEMENT: self._fn(following, void, out)})

    def _element(self, node: Node, parent: Node | None) -> int:
        obj: FakeComObject

        def prop(_this: int, prop_id: int, result: Any) -> int:
            node.reads += 1
            self.now += self.step
            value = {wf.UIA_CONTROL_TYPE_PROPERTY_ID: node.kind, wt.UIA_NAME_PROPERTY_ID: node.name,
                     tl.UIA_CLASS_NAME_PROPERTY_ID: node.cls, tl.UIA_IS_OFFSCREEN_PROPERTY_ID: node.offscreen,
                     tl.UIA_SELECTION_ITEM_IS_SELECTED_PROPERTY_ID: node.selected}[prop_id]
            if isinstance(value, bool):
                result.contents.vt, result.contents.u.boolVal = wf.VT_BOOL, -1 if value else 0
            elif isinstance(value, int):
                result.contents.vt, result.contents.u.lVal = wf.VT_I4, value
            elif value is not None:
                text = ctypes.create_unicode_buffer(value)
                self.keep.append(text)
                result.contents.vt, result.contents.u.ptrs[0] = wf.VT_BSTR, ctypes.addressof(text)
            return 0

        def runtime_id(_this: int, result: Any) -> int:
            if not node.rid:
                return E_FAIL
            data = (ctypes.c_int32 * len(node.rid))(*node.rid)
            array = wf.SAFEARRAY(cDims=1, cbElements=4, pvData=ctypes.addressof(data))
            array.rgsabound[0].cElements = len(node.rid)
            self.keep += [data, array]
            self.arrays += 1
            result[0] = ctypes.addressof(array)
            return 0

        def add_ref(_this: int) -> int:
            obj.refs += 1
            return obj.refs

        def set_focus(_this: int) -> int:
            node.focused += 1
            return 0

        def pattern(_this: int, pattern_id: int, result: Any) -> int:
            assert pattern_id == wt.UIA_SELECTION_ITEM_PATTERN_ID

            def select(_pattern: int) -> int:
                assert parent is not None
                for sibling in parent.children:
                    sibling.selected = sibling is node
                return 0

            made = FakeComObject({wt.SLOT_SELECTION_ITEM_SELECT: self._fn(select)})
            self.objects.append(made)
            result[0] = made.ptr
            return 0

        out = ctypes.POINTER(ctypes.c_void_p)
        obj = FakeComObject({
            1: self._fn(add_ref), tl.SLOT_SET_FOCUS: self._fn(set_focus),
            tl.SLOT_GET_RUNTIME_ID: self._fn(runtime_id, out),
            wf.SLOT_GET_CURRENT_PROPERTY_VALUE: self._fn(prop, ctypes.c_int32, ctypes.POINTER(wf.VARIANT)),
            wt.SLOT_GET_CURRENT_PATTERN: self._fn(pattern, ctypes.c_int32, out),
        }, size=20)
        self.objects.append(obj)
        self.node_of[obj.ptr] = (node, parent)
        return obj.ptr

    def _array_destroy(self, _array: Any) -> int:
        self.arrays -= 1
        return 0

    def client(self) -> tl.Win32TabList:
        return tl.Win32TabList(
            FakeOle32(self.uia), SimpleNamespace(VariantClear=lambda _v: 0, SafeArrayDestroy=self._array_destroy),
            clock=lambda: self.now, sleep=lambda _s: None)

    def assert_no_leaks(self) -> None:
        assert [o.refs for o in self.objects] == [0] * len(self.objects)
        assert self.walker.refs == 1 and self.arrays == 0


@pytest.mark.parametrize("states,expected", [
    ([True], False), ([True, False], True), ([False, False], False), ([True, None], False),
])
def test_close_needs_real_sibling_and_selected_tab(states: list[bool | None], expected: bool) -> None:
    strip = Node(50018, "", *(Node(TAB, selected=s) for s in states), cls="TabStrip")
    page = Node(DOCUMENT, "", Node(50018, "", Node(TAB, selected=True), Node(TAB, selected=False), cls="TabStrip"))
    browser = FakeBrowser({11: Node(PANE, "", page, strip)})
    client = browser.client()
    try:
        assert client.can_close_tab(11) is expected
    finally:
        client.close()
    browser.assert_no_leaks()


def two_windows() -> tuple[FakeBrowser, dict[str, Node]]:
    n = {
        "dom": Node(DOCUMENT, "page", Node(TAB, "Fake tab in a page - Audio playing")),
        "mail": Node(TAB, "Mail", icon(offscreen=True), selected=True, rid=(42, 1)),
        "song": Node(TAB, "Song - YouTube - Audio playing", icon(), selected=False, rid=(42, 2)),
        "film": Node(TAB, "Film – Hanglejátszás", icon(), selected=True, rid=(42, 3)),
    }
    first = Node(PANE, "", Node(PANE, "", n["mail"], n["song"]), n["dom"])
    second = Node(PANE, "", Node(PANE, "", n["film"]))
    return FakeBrowser({10: first, 20: second}), n


def test_list_reads_names_state_and_ids_without_walking_pages_or_leaking() -> None:
    browser, nodes = two_windows()
    client = browser.client()
    tabs, complete, _ = client.list_tabs([(10, "Brave"), (20, "Edge")])
    assert complete
    assert tabs == [
        RawTab(10, 0, "Mail", True, False, (42, 1), "Brave"),
        RawTab(10, 1, "Song - YouTube - Audio playing", False, False, (42, 2), "Brave"),
        RawTab(20, 0, "Film – Hanglejátszás", True, False, (42, 3), "Edge"),
    ]
    assert nodes["dom"].children[0].reads == 0
    browser.assert_no_leaks()
    client.close()
    assert browser.uia.refs == 0


def test_icon_is_read_when_the_browser_language_is_unknown() -> None:
    strip = Node(PANE, "", Node(TAB, "Elokuva - Toistaa ääntä", Node(BUTTON, "", cls="TabCloseButton"), icon()),
                 Node(TAB, "Uutiset", icon(offscreen=True)))
    browser = FakeBrowser({10: Node(PANE, "", strip)})
    tabs, _, _ = browser.client().list_tabs([(10, "Brave")])
    assert [t.icon_visible for t in tabs] == [True, False]
    assert [t.name for t, *_ in sounding_tabs(tabs)] == ["Elokuva - Toistaa ääntä"]
    browser.assert_no_leaks()


@pytest.mark.parametrize("limit", ["time", "nodes"])
def test_cut_short_search_says_so_and_releases_everything(limit: str, monkeypatch: pytest.MonkeyPatch) -> None:
    browser, _ = two_windows()
    if limit == "time":
        browser.step = 0.3
    else:
        monkeypatch.setattr(tl, "MAX_NODES", 3)
    _tabs, complete, _ = browser.client().list_tabs([(10, "Brave"), (20, "Brave")])
    assert not complete
    browser.assert_no_leaks()


def test_closed_window_is_incomplete_and_a_late_tab_strip_is_asked_again() -> None:
    browser, _ = two_windows()
    tabs, complete, _ = browser.client().list_tabs([(99, "Brave"), (20, "Brave")])
    assert len(tabs) == 1 and not complete
    browser.empty_first = True
    tabs, complete, _ = browser.client().list_tabs([(20, "Brave")])
    assert len(tabs) == 1 and complete
    browser.assert_no_leaks()


def test_fullscreen_root_view_cannot_confirm_background_tabs(monkeypatch: pytest.MonkeyPatch) -> None:
    song = Node(PANE, "Song - YouTube - Audio playing -- Brave", cls=tl.ROOT_VIEW_CLASS)
    browser = FakeBrowser({10: Node(PANE, "", song)})
    finder = browser.client()
    monkeypatch.setattr(tl, "Win32TabList", lambda: finder)
    monkeypatch.setattr(tl, "chromium_windows", lambda: (True, [(10, "Brave")]))
    monkeypatch.setattr(tl, "_window_api", lambda: SimpleNamespace(user32=SimpleNamespace(
        IsHungAppWindow=lambda h: False, IsIconic=lambda h: False)))
    monkeypatch.setattr(tl, "is_fullscreen", lambda h, api: True)
    scan = tl.Win32BrowserTabs().scan()
    assert [title for _, title, _ in sounding_tabs(scan.tabs)] == ["Song - YouTube"]
    assert scan.hidden and not scan.searched
    browser.assert_no_leaks()


def test_window_without_tab_strip_gives_its_visible_tab_by_the_root_view_name() -> None:
    song = Node(PANE, "Song - YouTube - Audio playing - Brave", Node(PANE), cls=tl.ROOT_VIEW_CLASS)
    quiet = Node(PANE, "Mail - Brave", Node(PANE), cls=tl.ROOT_VIEW_CLASS)
    browser = FakeBrowser({10: Node(PANE, "Song - YouTube - Brave", Node(PANE), song), 20: Node(PANE, "", quiet)})
    windows = [(10, "Brave"), (20, "Brave")]
    tabs, searched, hidden = browser.client().list_tabs(windows, no_strip={10, 20})
    assert tabs == [RawTab(10, 0, "Song - YouTube - Audio playing - Brave", True, app="Brave")]
    assert searched and hidden
    assert browser.client().list_tabs(windows) == (tabs, True, False)  # a web app hides nothing
    assert [title for _, title, _ in sounding_tabs(tabs)] == ["Song - YouTube"]
    assert browser.client().select_tab(tabs[0]) == tabs[0]
    song.name = "Mail - Brave"
    assert browser.client().select_tab(tabs[0]) is None
    browser.assert_no_leaks()


def test_select_finds_the_tab_again_by_id_even_with_a_new_title() -> None:
    browser, nodes = two_windows()
    listed = RawTab(10, 1, "Song - YouTube - Audio playing", False, runtime_id=(42, 2), app="Brave")
    nodes["song"].name = "Next song - YouTube - Audio playing"
    found = browser.client().select_tab(listed)
    assert found is not None and found.name.startswith("Next song") and not found.selected
    assert nodes["song"].selected and not nodes["mail"].selected
    again = browser.client().select_tab(listed)
    assert again is not None and again.selected
    browser.assert_no_leaks()


def test_select_refuses_a_closed_tab_and_a_guess_after_a_cut_search() -> None:
    browser, nodes = two_windows()
    client = browser.client()
    assert client.select_tab(RawTab(10, 1, "Gone - Audio playing", False, runtime_id=(42, 9))) is None
    assert client.select_tab(RawTab(99, 0, "Mail", True)) is None
    browser.step = 0.17  # the search ends after the wanted title: a twin could follow
    nodes["song"].rid = ()
    assert client.select_tab(RawTab(10, 1, "Song - YouTube", False)) is None
    assert nodes["mail"].selected and not nodes["song"].selected
    browser.assert_no_leaks()


def test_focus_page_picks_the_visible_document() -> None:
    hidden, page = Node(DOCUMENT, "devtools", offscreen=True), Node(DOCUMENT, "page")
    browser = FakeBrowser({10: Node(PANE, "", Node(PANE, "", hidden), Node(PANE, "", page)), 20: Node(PANE)})
    browser.step = 0.01
    client = browser.client()
    assert client.focus_page(10)
    assert (hidden.focused, page.focused) == (0, 1)
    assert not client.focus_page(20)
    assert not client.focus_page(99)
    browser.assert_no_leaks()


def test_chromium_windows_and_more_than_four_browser_windows() -> None:
    from test_media_polish import _FakeWindowApi

    from pcremote.protocol import MediaSession

    exes = ["brave.exe"] * 6 + ["chrome.exe", "firefox.exe", "notepad.exe"]
    api = _FakeWindowApi({i: {"pid": 100 + i, "exe": exe, "title": f"Page {i}", "iconic": i == 2}
                          for i, exe in enumerate(exes, 1)})
    api.windows[3]["visible"] = False
    api.windows[4]["owner"] = 1
    assert chromium_windows(api) == (True, [(1, "Brave"), (2, "Brave"), (5, "Brave"), (6, "Brave"), (7, "Chrome")])
    api.windows[3]["visible"], api.windows[4]["owner"] = True, 0
    assert find_browser_windows(MediaSession("Brave", "Brave", title="Page 6"), api=api) == [1, 2, 3, 4, 5, 6]
