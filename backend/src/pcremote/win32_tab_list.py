"""Windows side of ``browser_tabs.BrowserTabs``: list, select and focus Chromium tabs.

Runs only when the user opens the phone's Jump list or jumps, never while polling.
Uses the COM helpers of ``win32_tabs.py``. More slots and ids from ``UIAutomationClient.idl``
/ ``UIAutomationClient.h``:
* ``IUIAutomationElement::SetFocus``     -> slot 3
* ``IUIAutomationElement::GetRuntimeId`` -> slot 4 (a ``SAFEARRAY`` of ``VT_I4``)
"""
from __future__ import annotations

import ctypes
import logging
import time
from collections import deque
from collections.abc import Callable, Container, Sequence
from typing import TYPE_CHECKING, Any

from .browser_tabs import RawTab, TabScan, parse_tab_name, refind
from .media import VideoWindow
from .win32_focus import SAFEARRAY, UIA_CONTROL_TYPE_PROPERTY_ID, com_method, com_release
from .win32_tabs import (
    UIA_DOCUMENT_CONTROL_TYPE_ID,
    UIA_NAME_PROPERTY_ID,
    UIA_TAB_ITEM_CONTROL_TYPE_ID,
    Win32TabFinder,
)
from .win32_video import (
    CHROMIUM_APPS,
    MatchedVideoWindow,
    _window_api,
    _window_monitor_info,
    activate_window,
    chromium_windows,
    is_fullscreen,
    send_alt_key,
)

if TYPE_CHECKING:
    from .win32_page import Win32Page

log = logging.getLogger("pcremote.win32_tab_list")

SLOT_SET_FOCUS = 3
SLOT_GET_RUNTIME_ID = 4
UIA_PANE_CONTROL_TYPE_ID = 50033
UIA_CLASS_NAME_PROPERTY_ID = 30012
UIA_IS_OFFSCREEN_PROPERTY_ID = 30022
UIA_SELECTION_ITEM_IS_SELECTED_PROPERTY_ID = 30079
ALERT_ICON_CLASS = "AlertIndicatorButton"
# Browsers leave the tab strip out of minimized (seen in Brave and Chrome) and fullscreen windows
# (seen in Chrome) and of web app windows. But the view with this class, just inside the window, is
# named like the visible tab, sound marker included. The window's own name has no marker.
ROOT_VIEW_CLASS = "BrowserRootView"  # the end of it: Brave puts its name before some classes

MAX_DEPTH = 16  # vertical tabs sit deeper than horizontal ones
MAX_NODES = 1500  # per window; the browser itself has about 270, plus 3 for each tab
WINDOW_DEADLINE_S = 0.8
TOTAL_DEADLINE_S = 2.0
EMPTY_RETRY_S = 0.15  # a browser can show its tab strip only after the first question
PAGE_WAIT_S = 0.8  # a window that was covered or minimized shows its page a moment later


def _int_array(ptr: int) -> tuple[int, ...]:
    arr = ctypes.cast(ctypes.c_void_p(ptr), ctypes.POINTER(SAFEARRAY)).contents
    if arr.cDims != 1 or arr.cbElements != ctypes.sizeof(ctypes.c_int32) or not arr.pvData:
        return ()
    n = min(int(arr.rgsabound[0].cElements), 32)
    data = ctypes.cast(ctypes.c_void_p(arr.pvData), ctypes.POINTER(ctypes.c_int32))
    return tuple(int(data[i]) for i in range(n))


class Win32TabList(Win32TabFinder):
    """Short-lived UI Automation client. Create, use and close it on one thread."""

    def __init__(self, ole32: Any = None, oleaut32: Any = None, *,
                 clock: Callable[[], float] = time.monotonic,
                 sleep: Callable[[float], None] = time.sleep) -> None:
        super().__init__(ole32, oleaut32, clock=clock, max_depth=MAX_DEPTH, max_nodes=MAX_NODES,
                         window_deadline_s=WINDOW_DEADLINE_S, total_deadline_s=TOTAL_DEADLINE_S)
        self._sleep = sleep

    def _runtime_id(self, elem: int) -> tuple[int, ...]:
        array = ctypes.c_void_p()
        get = com_method(elem, SLOT_GET_RUNTIME_ID, ctypes.POINTER(ctypes.c_void_p))
        if get(elem, ctypes.byref(array)) < 0 or not array.value:
            return ()
        try:
            return _int_array(int(array.value))
        finally:
            self._oleaut32.SafeArrayDestroy(array)

    def _icon_visible(self, walker: int, tab: int) -> bool:
        child = self._first_child(walker, tab)
        while child is not None:
            following = None
            try:
                if self._property(child, UIA_CLASS_NAME_PROPERTY_ID) == ALERT_ICON_CLASS:
                    return self._property(child, UIA_IS_OFFSCREEN_PROPERTY_ID) is False
                following = self._next_sibling(walker, child)
            finally:
                com_release(child)
            child = following
        return False

    def _walk(self, walker: int, root: int, deadline: float,
              visit: Callable[[int, Any], bool | None]) -> bool:
        """Breadth-first over the browser's own UI; takes over ``root``. False if cut short.

        ``visit(elem, control type)``: True = keep the element (the caller releases it) and stop,
        False = don't look inside, None = go on.
        """
        queue: deque[tuple[int, int]] = deque([(root, 0)])
        seen = 1
        try:
            while queue:
                if self._clock() >= deadline:
                    return False
                elem, depth = queue.popleft()
                keep: bool | None = None
                try:
                    keep = visit(elem, self._property(elem, UIA_CONTROL_TYPE_PROPERTY_ID))
                    if keep:
                        return True
                    if keep is None and depth < self._max_depth:
                        child = self._first_child(walker, elem)
                        while child is not None:
                            queue.append((child, depth + 1))
                            seen += 1
                            if seen > self._max_nodes or self._clock() >= deadline:
                                return False
                            child = self._next_sibling(walker, child)
                finally:
                    if not keep:
                        com_release(elem)
            return True
        finally:
            for elem, _ in queue:
                com_release(elem)

    def _window_tabs(self, uia: int, walker: int, hwnd: int, app: str, deadline: float,
                     keep: list[int] | None = None) -> tuple[list[RawTab], bool, list[RawTab]]:
        """(tabs in the tab strip, whether all was searched, the visible tab by the window's name).

        With ``keep``, also the elements of the tabs in the strip (the caller releases them).
        The visible tab is only given if it has a sound marker.
        """
        root = self._element_from_handle(uia, hwnd)
        if root is None:
            return [], False, []
        tabs: list[RawTab] = []
        visible: list[RawTab] = []
        named = False

        def visit(elem: int, control_type: Any) -> bool | None:
            if control_type == UIA_DOCUMENT_CONTROL_TYPE_ID:
                return False  # never walk web page DOM
            nonlocal named
            if (not named and control_type == UIA_PANE_CONTROL_TYPE_ID
                    and str(self._property(elem, UIA_CLASS_NAME_PROPERTY_ID) or "").endswith(ROOT_VIEW_CLASS)):
                named = True
                name = str(self._property(elem, UIA_NAME_PROPERTY_ID) or "")
                if parse_tab_name(name)[1] is not None:
                    visible.append(RawTab(hwnd, 0, name, True, app=app))
            if control_type != UIA_TAB_ITEM_CONTROL_TYPE_ID:
                return None
            name = str(self._property(elem, UIA_NAME_PROPERTY_ID) or "")
            marked = parse_tab_name(name)[1] is not None
            tabs.append(RawTab(
                hwnd, len(tabs), name,
                self._property(elem, UIA_SELECTION_ITEM_IS_SELECTED_PROPERTY_ID) is True,
                icon_visible=not marked and self._icon_visible(walker, elem),
                runtime_id=self._runtime_id(elem), app=app))
            if keep is not None:
                _add_ref(elem)
                keep.append(elem)
            return False

        return tabs, self._walk(walker, root, deadline, visit), visible

    def can_close_tab(self, hwnd: int) -> bool:
        """Only count siblings in the browser's own tab strip, never page or side-panel tabs."""
        uia = self._ensure_uia()
        walker = self._control_walker(uia) if uia else None
        if not walker or not uia:
            return False
        deadline = self._clock() + self._window_deadline_s
        strip: int | None = None

        def visit(elem: int, kind: Any) -> bool | None:
            nonlocal strip
            if kind == UIA_DOCUMENT_CONTROL_TYPE_ID:
                return False
            if kind == 50018:  # UIA_TabControlTypeId
                name = str(self._property(elem, UIA_CLASS_NAME_PROPERTY_ID) or "")
                if name in {"TabStrip", "TabContainer", "BraveTabContainer", "EdgeTabContainerImpl"}:
                    strip = elem
                    return True
            return None

        try:
            root = self._element_from_handle(uia, hwnd)
            if not root or not self._walk(walker, root, deadline, visit) or not strip:
                return False
            child = self._first_child(walker, strip)
            selected = others = 0
            while child is not None:
                try:
                    if self._clock() >= deadline:
                        return False
                    if self._property(child, UIA_CONTROL_TYPE_PROPERTY_ID) == UIA_TAB_ITEM_CONTROL_TYPE_ID:
                        active = self._property(child, UIA_SELECTION_ITEM_IS_SELECTED_PROPERTY_ID)
                        selected += active is True
                        others += active is False
                    sibling = self._next_sibling(walker, child)
                finally:
                    com_release(child)
                child = sibling
            return selected == 1 and others > 0
        finally:
            if strip:
                com_release(strip)
            com_release(walker)

    def list_tabs(self, windows: Sequence[tuple[int, str]],
                  no_strip: Container[int] = (), *, fullscreen: Container[int] = ()) -> TabScan:
        """The tabs of all ``(hwnd, app)`` windows; ``no_strip`` = the minimized and fullscreen ones."""
        uia = self._ensure_uia() if windows else None
        walker = self._control_walker(uia) if uia is not None else None
        if uia is None or walker is None:
            return TabScan([], not windows)
        end = self._clock() + self._total_deadline_s
        found: dict[int, list[RawTab]] = {}
        visible: dict[int, list[RawTab]] = {}
        done: dict[int, bool] = {}
        hidden = False
        try:
            for attempt in range(2):
                again = [w for w in windows if not found.get(w[0]) and (not attempt or w[0] not in no_strip)]
                if attempt and again:
                    self._sleep(EMPTY_RETRY_S)
                for hwnd, app in again:
                    now = self._clock()
                    if now >= end:
                        done.setdefault(hwnd, False)
                        continue
                    found[hwnd], done[hwnd], visible[hwnd] = self._window_tabs(
                        uia, walker, hwnd, app, min(end, now + self._window_deadline_s))
            for hwnd, _ in windows:
                if not found.get(hwnd):  # no tab strip: at least the visible tab
                    found[hwnd] = visible.get(hwnd, [])
                    hidden = hidden or hwnd in no_strip
                    # The root can match the browser's only media session even with
                    # several playing tabs. It cannot certify a complete search.
                    if hwnd in fullscreen:
                        done[hwnd] = False
        finally:
            com_release(walker)
        return TabScan([t for tabs in found.values() for t in tabs], all(done.values()), hidden)

    def select_tab(self, wanted: RawTab) -> RawTab | None:
        """Find ``wanted`` in its window again and show it. Returns it as it was before that."""
        uia = self._ensure_uia()
        walker = self._control_walker(uia) if uia is not None else None
        if uia is None or walker is None:
            return None
        elems: list[int] = []
        try:
            tabs, complete, visible = self._window_tabs(uia, walker, wanted.hwnd, wanted.app,
                                                        self._clock() + self._window_deadline_s, elems)
            if not tabs:  # no tab strip: only its visible tab was listed, and that needs no select
                return refind(wanted, visible)
            tab = refind(wanted, tabs)
            if tab is None or (not complete and tab.runtime_id != wanted.runtime_id):
                return None  # gone, or a second match may be in the part we didn't see
            return tab if tab.selected or self._select_tab(elems[tab.index]) else None
        finally:
            for elem in elems:
                com_release(elem)
            com_release(walker)

    def visible_page(self, hwnd: int) -> int | None:
        """The document of the visible tab (the caller releases it); waits a moment for it."""
        uia = self._ensure_uia()
        walker = self._control_walker(uia) if uia is not None else None
        if uia is None or walker is None:
            return None
        pages: list[int] = []

        def visit(elem: int, control_type: Any) -> bool | None:
            if control_type == UIA_TAB_ITEM_CONTROL_TYPE_ID:
                return False
            if control_type != UIA_DOCUMENT_CONTROL_TYPE_ID:
                return None
            if self._property(elem, UIA_IS_OFFSCREEN_PROPERTY_ID) is True:
                return False
            pages.append(elem)
            return True

        try:
            end = self._clock() + PAGE_WAIT_S
            while not pages and self._clock() < end:
                root = self._element_from_handle(uia, hwnd)
                if root is None:
                    break
                self._walk(walker, root, end, visit)
                if not pages:
                    self._sleep(0.05)
            return pages[0] if pages else None
        finally:
            com_release(walker)

    def focus_page(self, hwnd: int) -> bool:
        """Give the visible page the keyboard focus. Only for a window in the foreground."""
        page = self.visible_page(hwnd)
        if page is None:
            return False
        try:
            return com_method(page, SLOT_SET_FOCUS)(page) >= 0
        finally:
            com_release(page)


def _add_ref(obj: int) -> None:
    com_method(obj, 1)(obj)  # IUnknown::AddRef; its result is a count, not an HRESULT


def _with_page(use: Callable[[Win32Page], Any]) -> Any:
    from .win32_page import Win32Page

    page = Win32Page()
    try:
        return use(page)
    finally:
        page.close()


class Win32BrowserTabs:
    """``BrowserTabs`` for the media worker thread."""

    apps = CHROMIUM_APPS

    def scan(self) -> TabScan:
        complete, windows = chromium_windows()
        api = _window_api()
        user32 = api.user32
        responding = [w for w in windows if not user32.IsHungAppWindow(w[0])]
        complete = complete and len(responding) == len(windows)
        finder = Win32TabList()
        try:
            minimized = {h for h, _ in responding if user32.IsIconic(h)}
            fullscreen = {h for h, _ in responding if h not in minimized and is_fullscreen(h, api)}
            tabs, searched, hidden = finder.list_tabs(
                responding, no_strip=minimized | fullscreen, fullscreen=fullscreen)
        finally:
            finder.close()
        return TabScan(tabs, complete and searched, hidden)

    def select(self, tab: RawTab) -> RawTab | None:
        if (tab.hwnd, tab.app) not in chromium_windows()[1]:
            return None  # closed; Windows may reuse the handle for another program
        finder = Win32TabList()
        try:
            return finder.select_tab(tab)
        finally:
            finder.close()

    def monitor(self, hwnd: int) -> tuple[tuple[int, int], tuple[int, int, int, int]] | None:
        info = _window_monitor_info(hwnd, _window_api())
        return info[:2] if info is not None else None

    def activate(self, hwnd: int) -> bool:
        return activate_window(hwnd, alt_key_event=send_alt_key)

    def focus_page(self, hwnd: int) -> bool:
        finder = Win32TabList()
        try:
            return finder.focus_page(hwnd)
        finally:
            finder.close()

    def press_fullscreen(self, hwnd: int, skip: Container[tuple[int, ...]],
                         allowed: Callable[[], bool]) -> tuple[int, ...] | None:
        return _with_page(lambda page: page.press_fullscreen(hwnd, skip, allowed))

    def player_area(self, hwnd: int) -> tuple[int, int, int, int] | None:
        return _with_page(lambda page: page.player_area(hwnd))

    def focus_player(self, hwnd: int) -> bool:
        return _with_page(lambda page: page.focus_player(hwnd))

    def video_window(self, tab: RawTab) -> VideoWindow | None:
        api = _window_api()
        title = parse_tab_name(tab.name)[0]
        return MatchedVideoWindow(api, tab.hwnd, api.pid(tab.hwnd), title, tab.app)
