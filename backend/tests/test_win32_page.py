"""``Win32Page`` against a fake browser window made of real COM vtables.

Checks the exact slots, that the search never leaves the page and that nothing leaks.
"""
from __future__ import annotations

import ctypes
from types import SimpleNamespace
from typing import Any

import pytest
from test_win32_focus import E_FAIL, FakeComObject, FakeOle32
from test_win32_tab_list import BUTTON, DOCUMENT, PANE, FakeBrowser, Node

from pcremote import win32_focus as wf
from pcremote import win32_page as wp
from pcremote import win32_tab_list as tl
from pcremote import win32_tabs as wt
from pcremote.fullscreen_button import GROUP, PAGE_ID

INVOKE, TOGGLE, LEGACY = 10000, 10015, 10018
SCREEN = (0, 0, 1500, 900)
PLAYER = (100, 100, 900, 550)


class PageNode(Node):
    def __init__(self, kind: int, name: str = "", *children: Node, ident: str = "", patterns: tuple[int, ...] = (),
                 rect: tuple[int, int, int, int] = SCREEN, raw: bool = False, **kwargs: Any) -> None:
        super().__init__(kind, name, *children, **kwargs)
        self.ident, self.patterns, self.rect, self.raw = ident, patterns, rect, raw
        self.pressed: list[int] = []


class FakePage(FakeBrowser):
    """Adds the cached searches and the press patterns."""

    def __init__(self, windows: dict[int, Node]) -> None:
        super().__init__(windows)
        out = ctypes.POINTER(ctypes.c_void_p)
        self.raw_view = 0
        self.filters: dict[int, int] = {}  # cache request -> view condition

        def made(slots: dict[int, Any]) -> int:
            obj = FakeComObject(slots)
            self.objects.append(obj)
            return obj.ptr

        def condition(raw: bool) -> Any:
            def get(_this: int, result: Any) -> int:
                result[0] = made({})
                if raw:
                    self.raw_view = result[0]
                return 0
            return self._fn(get, out)

        def put_filter(this: int, view: int) -> int:
            self.filters[this] = view
            return 0

        def request(_this: int, result: Any) -> int:
            self.wanted: list[int] = []
            result[0] = made({
                wp.SLOT_ADD_PROPERTY: self._fn(lambda _t, prop: self.wanted.append(prop) or 0, ctypes.c_int32),
                wp.SLOT_PUT_TREE_FILTER: self._fn(put_filter, ctypes.c_void_p)})
            return 0

        for slot, function in ((wp.SLOT_RAW_VIEW_CONDITION, condition(True)),
                               (wp.SLOT_CONTROL_VIEW_CONDITION, condition(False)),
                               (wp.SLOT_CREATE_TRUE_CONDITION, condition(False)),
                               (wp.SLOT_CREATE_CACHE_REQUEST, self._fn(request, out))):
            self.uia._set(slot, function)

    def _element(self, node: Node, parent: Node | None) -> int:
        ptr = super()._element(node, parent)
        obj = self.objects[-1]
        void, out = ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)

        def find_all(_this: int, scope: int, _condition: int, request: int, result: Any) -> int:
            assert scope == wp.TREE_SCOPE_DESCENDANTS
            raw = self.filters[request] == self.raw_view
            found: list[PageNode] = []

            def add(children: tuple[Node, ...]) -> None:
                for child in children:
                    assert isinstance(child, PageNode)
                    if raw or not child.raw:
                        found.append(child)
                    add(child.children)

            add(node.children)

            def length(_array: int, count: Any) -> int:
                count[0] = len(found)
                return 0

            def get(_array: int, index: int, item: Any) -> int:
                item[0] = self._element(found[index], node)
                return 0

            array = FakeComObject({
                wp.SLOT_LENGTH: self._fn(length, ctypes.POINTER(ctypes.c_int32)),
                wp.SLOT_GET_ELEMENT: self._fn(get, ctypes.c_int32, out)})
            self.objects.append(array)
            result[0] = array.ptr
            return 0

        def cached(_this: int, prop: int, result: Any) -> int:
            assert isinstance(node, PageNode) and prop in self.wanted
            var = result.contents
            if prop == wf.UIA_CONTROL_TYPE_PROPERTY_ID:
                var.vt, var.u.lVal = wf.VT_I4, node.kind
            elif prop == tl.UIA_IS_OFFSCREEN_PROPERTY_ID:
                var.vt, var.u.boolVal = wf.VT_BOOL, -1 if node.offscreen else 0
            elif prop == wf.UIA_BOUNDING_RECTANGLE_PROPERTY_ID:
                left, top, right, bottom = node.rect
                data = (ctypes.c_double * 4)(left, top, right - left, bottom - top)
                array = wf.SAFEARRAY(cDims=1, cbElements=8, pvData=ctypes.addressof(data))
                array.rgsabound[0].cElements = 4
                self.keep += [data, array]
                var.vt, var.u.ptrs[0] = wf.VT_ARRAY | wf.VT_R8, ctypes.addressof(array)
            else:
                text = {wt.UIA_NAME_PROPERTY_ID: node.name, tl.UIA_CLASS_NAME_PROPERTY_ID: node.cls,
                        wp.UIA_AUTOMATION_ID_PROPERTY_ID: node.ident}.get(prop)
                if text is not None:
                    buffer = ctypes.create_unicode_buffer(text)
                    self.keep.append(buffer)
                    var.vt, var.u.ptrs[0] = wf.VT_BSTR, ctypes.addressof(buffer)
            return 0

        def pattern(_this: int, pattern_id: int, result: Any) -> int:
            result[0] = None
            if not isinstance(node, PageNode) or pattern_id not in node.patterns:
                return 0  # UI Automation says S_OK with no object
            press = self._fn(lambda _p: node.pressed.append(pattern_id) or 0)
            made = FakeComObject({4 if pattern_id == LEGACY else 3: press})
            self.objects.append(made)
            result[0] = made.ptr
            return 0

        obj._set(wp.SLOT_FIND_ALL_BUILD_CACHE, self._fn(find_all, ctypes.c_int32, void, void, out))
        obj._set(wp.SLOT_GET_CACHED_PROPERTY_VALUE, self._fn(cached, ctypes.c_int32, ctypes.POINTER(wf.VARIANT)))
        obj._set(wt.SLOT_GET_CURRENT_PATTERN, self._fn(pattern, ctypes.c_int32, out))
        return ptr

    def page(self) -> wp.Win32Page:
        def sleep(seconds: float) -> None:
            self.now += seconds

        return wp.Win32Page(
            FakeOle32(self.uia), SimpleNamespace(VariantClear=lambda _v: 0, SafeArrayDestroy=self._array_destroy),
            clock=lambda: self.now, sleep=sleep)


def button(name: str = "", *, patterns: tuple[int, ...] = (INVOKE,), **kwargs: Any) -> PageNode:
    return PageNode(BUTTON, name, patterns=patterns, **{"rect": (860, 510, 890, 540), **kwargs})


def browser(*page: Node) -> tuple[FakePage, PageNode]:
    """Window 10: its own button outside the page, and the page."""
    own = button("Full screen", rid=(1,))
    return FakePage({10: Node(PANE, "", own, Node(PANE, "", PageNode(DOCUMENT, "Page", *page)))}), own


@pytest.mark.parametrize(("patterns", "used"), [
    ((INVOKE, LEGACY), INVOKE), ((TOGGLE, LEGACY), TOGGLE), ((LEGACY,), LEGACY)])
def test_press_uses_the_best_pattern_and_stays_in_the_page(patterns: tuple[int, ...], used: int) -> None:
    play, full = button("Play", rid=(2,)), button(cls="videa-toolbar-fullscreen", patterns=patterns, rid=(3,))
    fake, own = browser(PageNode(GROUP, "", play, full))
    client = fake.page()
    assert client.press_fullscreen(10, (), lambda: True) == (3,)
    assert full.pressed == [used] and not play.pressed and not own.pressed
    assert client.press_fullscreen(10, {(3,)}, lambda: True) is None
    assert full.pressed == [used]
    fake.assert_no_leaks()
    client.close()
    assert fake.uia.refs == 0


def test_press_asks_first_and_skips_a_button_that_can_not_be_pressed() -> None:
    dead, full = button("Full screen", patterns=(), rid=(2,)), button("Full screen", rid=(3,))
    fake, _ = browser(dead, full)
    assert fake.page().press_fullscreen(10, (), lambda: False) is None and not full.pressed
    assert fake.page().press_fullscreen(10, (), lambda: True) == (3,)
    assert full.pressed == [INVOKE]
    fake.assert_no_leaks()


def test_weak_class_needs_the_player_from_the_raw_view() -> None:
    subscribe = button("Subscribe", cls="btn-full", rect=(1200, 100, 1300, 140), rid=(2,))
    full = button(cls="fulls_button", rid=(3,))
    player = PageNode(GROUP, "", full, cls="video-js", rect=PLAYER, raw=True)
    fake, _ = browser(subscribe, player)
    assert fake.page().press_fullscreen(10, (), lambda: True) == (3,)
    assert not subscribe.pressed
    fake.assert_no_leaks()


def test_an_empty_page_is_awaited_but_hidden_controls_are_not() -> None:
    fake, _ = browser()
    assert fake.page().press_fullscreen(10, (), lambda: True) is None
    assert wp.TREE_WAIT_S <= fake.now < wp.TREE_WAIT_S + 0.1
    fake.assert_no_leaks()
    fake, _ = browser(PageNode(GROUP, raw=True))
    assert fake.page().press_fullscreen(10, (), lambda: True) is None and fake.now == 0
    fake.assert_no_leaks()


def test_player_area_and_focus_of_its_frame() -> None:
    advert = PageNode(DOCUMENT, "Advert", ident=PAGE_ID, rect=(950, 100, 1250, 350))
    video = PageNode(GROUP, "", cls="player", rect=PLAYER, raw=True)
    frame = PageNode(DOCUMENT, "Embed", video, ident=PAGE_ID, rect=PLAYER)
    fake, _ = browser(advert, frame)
    assert fake.page().player_area(10) == PLAYER
    assert fake.page().focus_player(10)
    assert (advert.focused, frame.focused) == (0, 1)
    fake.assert_no_leaks()
    fake, _ = browser(video)
    assert fake.page().focus_player(10) is False  # the player is in the main page
    fake.assert_no_leaks()


def test_no_window_or_a_refused_search() -> None:
    fake, _ = browser(button("Full screen"))
    client = fake.page()
    assert client.press_fullscreen(99, (), lambda: True) is None
    assert client.player_area(99) is None and client.focus_player(99) is False
    refuse = fake._fn(lambda _this, _result: E_FAIL, ctypes.POINTER(ctypes.c_void_p))
    fake.uia._set(wp.SLOT_CREATE_CACHE_REQUEST, refuse)
    with pytest.raises(OSError):
        client.player_area(10)
    fake.assert_no_leaks()
