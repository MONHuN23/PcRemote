"""Lazy, DOM-pruned browser tab activation via raw UI Automation COM (``ctypes``).

Called **only** on an explicit ``media_session`` ``jump`` request when active-tab
title matching did not already locate the playing video — never during polling.

Reuses COM/VARIANT helpers from ``win32_focus.py``. Standard vtable slots from
``UIAutomationClient.idl`` (verify against Windows SDK header during live smoke):
* ``IUIAutomation::ElementFromHandle``           -> slot 6
* ``IUIAutomation::get_ControlViewWalker``       -> slot 14
* ``IUIAutomationTreeWalker::GetFirstChildElement`` -> slot 4
* ``IUIAutomationTreeWalker::GetNextSiblingElement`` -> slot 6
* ``IUIAutomationElement::GetCurrentPropertyValue``  -> slot 10
* ``IUIAutomationElement::GetCurrentPattern``        -> slot 16
* ``IUIAutomationSelectionItemPattern::Select``      -> slot 3
"""
from __future__ import annotations

import ctypes
import logging
import re
import time
from collections import deque
from collections.abc import Callable, Sequence
from typing import Any

from .win32_focus import (
    CLSID_CUIAUTOMATION,
    CLSCTX_INPROC_SERVER,
    COINIT_MULTITHREADED,
    IID_IUIAUTOMATION,
    UIA_CONTROL_TYPE_PROPERTY_ID,
    VARIANT,
    com_method,
    com_release,
    make_guid,
    variant_value,
)
from .win32_video import normalized_title

log = logging.getLogger("pcremote.win32_tabs")

SLOT_ELEMENT_FROM_HANDLE = 6
SLOT_GET_CONTROL_VIEW_WALKER = 14
SLOT_GET_FIRST_CHILD_ELEMENT = 4
SLOT_GET_NEXT_SIBLING_ELEMENT = 6
SLOT_GET_CURRENT_PATTERN = 16
SLOT_SELECTION_ITEM_SELECT = 3

UIA_NAME_PROPERTY_ID = 30005
UIA_TAB_ITEM_CONTROL_TYPE_ID = 50019
UIA_DOCUMENT_CONTROL_TYPE_ID = 50030
UIA_SELECTION_ITEM_PATTERN_ID = 10010

DEFAULT_MAX_DEPTH = 10
DEFAULT_MAX_NODES = 500
DEFAULT_WINDOW_DEADLINE_S = 0.8
DEFAULT_TOTAL_DEADLINE_S = 1.2


def tab_title_matches(tab_name: str, media_title: str) -> bool:
    """Locale-agnostic tab-title matcher stripping leading ``(N+) `` counters."""
    raw, title = normalized_title(tab_name), normalized_title(media_title)
    if not raw or not title:
        return False

    def matches(value: str) -> bool:
        return (
            value == title
            or value.startswith((title + " - ", title + " — ", title + " – "))
        )

    return matches(raw) or matches(re.sub(r"^\(\d+\+?\) ", "", raw))


def _exact_title(tab_name: str, media_title: str) -> bool:
    raw, title = normalized_title(tab_name), normalized_title(media_title)
    return title in (raw, re.sub(r"^\(\d+\+?\) ", "", raw))


class Win32TabFinder:
    """Minimal pure-``ctypes`` UIA client for finding and selecting a unique tab."""

    def __init__(
        self,
        ole32: Any = None,
        oleaut32: Any = None,
        *,
        clock: Callable[[], float] = time.monotonic,
        max_depth: int = DEFAULT_MAX_DEPTH,
        max_nodes: int = DEFAULT_MAX_NODES,
        window_deadline_s: float = DEFAULT_WINDOW_DEADLINE_S,
        total_deadline_s: float = DEFAULT_TOTAL_DEADLINE_S,
    ) -> None:
        if ole32 is None or oleaut32 is None:
            windll = ctypes.windll  # type: ignore[attr-defined]
            ole32 = ole32 or windll.ole32
            oleaut32 = oleaut32 or windll.oleaut32
        self._ole32 = ole32
        self._oleaut32 = oleaut32
        self._clock = clock
        self._max_depth = max_depth
        self._max_nodes = max_nodes
        self._window_deadline_s = window_deadline_s
        self._total_deadline_s = total_deadline_s
        self._uia: int | None = None
        self._com_initialized = False

    def _ensure_uia(self) -> int | None:
        if self._uia is not None:
            return self._uia
        hr = int(self._ole32.CoInitializeEx(None, COINIT_MULTITHREADED))
        if hr >= 0:
            self._com_initialized = True
        clsid, iid = make_guid(CLSID_CUIAUTOMATION), make_guid(IID_IUIAUTOMATION)
        ptr = ctypes.c_void_p()
        hr = int(self._ole32.CoCreateInstance(
            ctypes.byref(clsid), None, CLSCTX_INPROC_SERVER,
            ctypes.byref(iid), ctypes.byref(ptr),
        ))
        if hr < 0 or not ptr.value:
            log.debug("UIA unavailable for tab activation (0x%08X)", hr & 0xFFFFFFFF)
            return None
        self._uia = int(ptr.value)
        return self._uia

    def close(self) -> None:
        if self._uia is not None:
            com_release(self._uia)
            self._uia = None
        if self._com_initialized:
            self._ole32.CoUninitialize()
            self._com_initialized = False

    def _property(self, elem: int, prop_id: int) -> Any:
        var = VARIANT()
        get = com_method(elem, 10, ctypes.c_int32, ctypes.POINTER(VARIANT))
        if get(elem, prop_id, ctypes.byref(var)) < 0:
            return None
        try:
            return variant_value(var)
        finally:
            self._oleaut32.VariantClear(ctypes.byref(var))

    def _element_from_handle(self, uia: int, hwnd: int) -> int | None:
        elem = ctypes.c_void_p()
        fn = com_method(uia, SLOT_ELEMENT_FROM_HANDLE, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))
        if fn(uia, ctypes.c_void_p(hwnd), ctypes.byref(elem)) < 0 or not elem.value:
            return None
        return int(elem.value)

    def _control_walker(self, uia: int) -> int | None:
        walker = ctypes.c_void_p()
        fn = com_method(uia, SLOT_GET_CONTROL_VIEW_WALKER, ctypes.POINTER(ctypes.c_void_p))
        if fn(uia, ctypes.byref(walker)) < 0 or not walker.value:
            return None
        return int(walker.value)

    def _first_child(self, walker: int, elem: int) -> int | None:
        child = ctypes.c_void_p()
        fn = com_method(walker, SLOT_GET_FIRST_CHILD_ELEMENT,
                        ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))
        if fn(walker, ctypes.c_void_p(elem), ctypes.byref(child)) < 0 or not child.value:
            return None
        return int(child.value)

    def _next_sibling(self, walker: int, elem: int) -> int | None:
        nxt = ctypes.c_void_p()
        fn = com_method(walker, SLOT_GET_NEXT_SIBLING_ELEMENT,
                        ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))
        if fn(walker, ctypes.c_void_p(elem), ctypes.byref(nxt)) < 0 or not nxt.value:
            return None
        return int(nxt.value)

    def _select_tab(self, elem: int) -> bool:
        pattern = ctypes.c_void_p()
        get_pat = com_method(elem, SLOT_GET_CURRENT_PATTERN,
                             ctypes.c_int32, ctypes.POINTER(ctypes.c_void_p))
        if get_pat(elem, UIA_SELECTION_ITEM_PATTERN_ID, ctypes.byref(pattern)) < 0 or not pattern.value:
            return False
        pat_ptr = int(pattern.value)
        try:
            select = com_method(pat_ptr, SLOT_SELECTION_ITEM_SELECT)
            return select(pat_ptr) >= 0
        finally:
            com_release(pat_ptr)

    def _find_matching_tab_in_window(
        self, uia: int, walker: int, hwnd: int, media_title: str, deadline: float,
    ) -> tuple[list[int], bool]:
        """(matching tabs, whether the whole window was searched)."""
        root = self._element_from_handle(uia, hwnd)
        if root is None:
            return [], False
        complete = True
        matches: list[int] = []
        queue: deque[tuple[int, int]] = deque([(root, 0)])
        visited = 0
        try:
            while queue:
                if visited >= self._max_nodes or self._clock() >= deadline:
                    complete = False
                    break
                elem, depth = queue.popleft()
                visited += 1
                keep_elem = False
                try:
                    ctype = self._property(elem, UIA_CONTROL_TYPE_PROPERTY_ID)
                    if ctype == UIA_DOCUMENT_CONTROL_TYPE_ID:
                        continue  # never walk web page DOM
                    if ctype == UIA_TAB_ITEM_CONTROL_TYPE_ID:
                        name = self._property(elem, UIA_NAME_PROPERTY_ID)
                        if isinstance(name, str) and tab_title_matches(name, media_title):
                            matches.append(elem)
                            keep_elem = True
                        continue
                    if depth < self._max_depth:
                        child = self._first_child(walker, elem)
                        while child is not None:
                            if visited + len(queue) >= self._max_nodes or self._clock() >= deadline:
                                com_release(child)
                                complete = False
                                break
                            queue.append((child, depth + 1))
                            child = self._next_sibling(walker, child)
                finally:
                    if not keep_elem:
                        com_release(elem)
        finally:
            while queue:
                rem, _ = queue.popleft()
                com_release(rem)
        return matches, complete

    def find_and_activate_tab(self, candidate_hwnds: Sequence[int], media_title: str) -> int | None:
        """Select a unique matching tab across ``candidate_hwnds``.

        Returns the owning ``hwnd`` if exactly one matching tab was found and
        selected, or ``None`` if absent, ambiguous, or timed out. A search that
        was cut short counts only for a single window with the exact title,
        because an unseen second match may exist.
        """
        if not candidate_hwnds or not media_title.strip():
            return None
        uia = self._ensure_uia()
        if uia is None:
            return None
        walker = self._control_walker(uia)
        if walker is None:
            return None
        total_deadline = self._clock() + self._total_deadline_s
        found: list[tuple[int, int]] = []  # (hwnd, elem)
        complete = True
        try:
            for hwnd in candidate_hwnds:
                now = self._clock()
                if now >= total_deadline:
                    complete = False
                    break
                win_deadline = min(total_deadline, now + self._window_deadline_s)
                tabs, searched = self._find_matching_tab_in_window(uia, walker, hwnd, media_title, win_deadline)
                complete = complete and searched
                for tab_elem in tabs:
                    found.append((hwnd, tab_elem))
                if len(found) > 1:
                    return None  # ambiguous: never guess
            if len(found) != 1:
                return None
            hwnd, tab_elem = found[0]
            if not complete:
                name = self._property(tab_elem, UIA_NAME_PROPERTY_ID)
                if len(candidate_hwnds) > 1 or not _exact_title(str(name or ""), media_title):
                    log.debug("tab search was cut short; not guessing")
                    return None
            return hwnd if self._select_tab(tab_elem) else None
        finally:
            for _, elem in found:
                com_release(elem)
            com_release(walker)


def find_and_activate_tab(candidate_hwnds: Sequence[int], media_title: str) -> int | None:
    """Convenience wrapper creating and closing a short-lived ``Win32TabFinder``."""
    finder = Win32TabFinder()
    try:
        return finder.find_and_activate_tab(candidate_hwnds, media_title)
    finally:
        finder.close()
