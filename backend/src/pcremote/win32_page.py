"""Search inside a web page and press a button there, through UI Automation.

Runs only after the user asked for fullscreen, never while polling. Names from the page are
neither logged nor sent to the phone. More vtable slots from ``UIAutomationClient.idl``:
* ``IUIAutomation``: ``get_RawViewCondition`` 17, ``get_ControlViewCondition`` 18,
  ``CreateCacheRequest`` 20, ``CreateTrueCondition`` 21
* ``IUIAutomationElement``: ``FindAllBuildCache`` 8, ``GetCachedPropertyValue`` 12
* ``IUIAutomationCacheRequest``: ``AddProperty`` 3, ``put_TreeFilter`` 9
* ``IUIAutomationElementArray``: ``get_Length`` 3, ``GetElement`` 4
"""
from __future__ import annotations

import ctypes
from collections.abc import Callable, Container
from typing import Any

from .fullscreen_button import Element, Rect, fullscreen_buttons, player_area, player_frame
from .win32_focus import (
    UIA_BOUNDING_RECTANGLE_PROPERTY_ID,
    UIA_CONTROL_TYPE_PROPERTY_ID,
    VARIANT,
    com_method,
    com_release,
    rect_from_bounds,
    variant_value,
)
from .win32_tab_list import (
    SLOT_SET_FOCUS,
    UIA_CLASS_NAME_PROPERTY_ID,
    UIA_IS_OFFSCREEN_PROPERTY_ID,
    Win32TabList,
)
from .win32_tabs import SLOT_GET_CURRENT_PATTERN, UIA_NAME_PROPERTY_ID

SLOT_RAW_VIEW_CONDITION, SLOT_CONTROL_VIEW_CONDITION = 17, 18
SLOT_CREATE_CACHE_REQUEST, SLOT_CREATE_TRUE_CONDITION = 20, 21
SLOT_FIND_ALL_BUILD_CACHE, SLOT_GET_CACHED_PROPERTY_VALUE = 8, 12
SLOT_ADD_PROPERTY, SLOT_PUT_TREE_FILTER = 3, 9
SLOT_LENGTH, SLOT_GET_ELEMENT = 3, 4
TREE_SCOPE_DESCENDANTS = 4
UIA_AUTOMATION_ID_PROPERTY_ID = 30011
UIA_HELP_TEXT_PROPERTY_ID = 30013
UIA_FULL_DESCRIPTION_PROPERTY_ID = 30159
PROPERTIES = (UIA_CONTROL_TYPE_PROPERTY_ID, UIA_NAME_PROPERTY_ID, UIA_CLASS_NAME_PROPERTY_ID,
              UIA_AUTOMATION_ID_PROPERTY_ID, UIA_HELP_TEXT_PROPERTY_ID,
              UIA_FULL_DESCRIPTION_PROPERTY_ID, UIA_BOUNDING_RECTANGLE_PROPERTY_ID,
              UIA_IS_OFFSCREEN_PROPERTY_ID)
# (pattern, slot of its method): Invoke, Toggle, LegacyIAccessible::DoDefaultAction. Toggle
# buttons, such as Dailymotion's, have no Invoke.
PRESS = ((10000, 3), (10015, 3), (10018, 4))
TREE_WAIT_S = 2.0  # the page tree can be empty just after a tab change


class Win32Page(Win32TabList):
    """Short-lived UI Automation client. Create, use and close it on one thread."""

    def _out(self, obj: int, slot: int, *args: tuple[Any, Any]) -> int | None:
        """Call a method whose last argument returns an object (the caller releases it)."""
        result = ctypes.c_void_p()
        call = com_method(obj, slot, *(kind for kind, _ in args), ctypes.POINTER(ctypes.c_void_p))
        if call(obj, *(value for _, value in args), ctypes.byref(result)) < 0 or not result.value:
            return None
        return int(result.value)

    def _cached(self, elem: int, prop_id: int) -> Any:
        var = VARIANT()
        get = com_method(elem, SLOT_GET_CACHED_PROPERTY_VALUE, ctypes.c_int32, ctypes.POINTER(VARIANT))
        if get(elem, prop_id, ctypes.byref(var)) < 0:
            return None
        try:
            return variant_value(var)
        finally:
            self._oleaut32.VariantClear(ctypes.byref(var))

    def _element(self, elem: int) -> Element:
        kind, name, classes, ident, help_text, description, bounds, offscreen = (
            self._cached(elem, p) for p in PROPERTIES)
        return Element(kind if isinstance(kind, int) else 0, str(name or ""), str(classes or ""),
                       str(ident or ""), f"{help_text or ''} {description or ''}".strip(),
                       rect_from_bounds(bounds), offscreen is True)

    def _search(self, uia: int, page: int, raw: bool, keep: list[int]) -> list[Element]:
        """Everything below ``page``; adds the elements to ``keep`` (the caller releases them)."""
        used: list[int] = []

        def own(obj: int | None) -> int:
            if obj is None:
                raise OSError("UI Automation refused the page search")
            used.append(obj)
            return obj

        void = ctypes.c_void_p
        try:
            everything = own(self._out(uia, SLOT_CREATE_TRUE_CONDITION))
            view = own(self._out(uia, SLOT_RAW_VIEW_CONDITION if raw else SLOT_CONTROL_VIEW_CONDITION))
            request = own(self._out(uia, SLOT_CREATE_CACHE_REQUEST))
            for prop in PROPERTIES:
                com_method(request, SLOT_ADD_PROPERTY, ctypes.c_int32)(request, prop)
            com_method(request, SLOT_PUT_TREE_FILTER, void)(request, view)
            found = own(self._out(page, SLOT_FIND_ALL_BUILD_CACHE, (ctypes.c_int32, TREE_SCOPE_DESCENDANTS),
                                  (void, everything), (void, request)))
            count = ctypes.c_int32()
            com_method(found, SLOT_LENGTH, ctypes.POINTER(ctypes.c_int32))(found, ctypes.byref(count))
            elements = []
            for i in range(count.value):
                elem = self._out(found, SLOT_GET_ELEMENT, (ctypes.c_int32, i))
                if elem is not None:
                    keep.append(elem)
                    elements.append(self._element(elem))
            return elements
        finally:
            for obj in used:
                com_release(obj)

    def _on_page(self, hwnd: int, use: Callable[[int, int, list[int]], Any]) -> Any:
        """``use(uia, page, keep)`` with the visible page of the window; None without a page."""
        page = self.visible_page(hwnd)
        if page is None or self._uia is None:
            return None
        keep = [page]
        try:
            return use(self._uia, page, keep)
        finally:
            for elem in keep:
                com_release(elem)

    def _press(self, elem: int) -> bool:
        for pattern_id, slot in PRESS:
            pattern = self._out(elem, SLOT_GET_CURRENT_PATTERN, (ctypes.c_int32, pattern_id))
            if pattern is not None:
                try:
                    if com_method(pattern, slot)(pattern) >= 0:
                        return True
                finally:
                    com_release(pattern)
        return False

    def press_fullscreen(self, hwnd: int, skip: Container[tuple[int, ...]],
                         allowed: Callable[[], bool]) -> tuple[int, ...] | None:
        def use(uia: int, page: int, keep: list[int]) -> tuple[int, ...] | None:
            end = self._clock() + TREE_WAIT_S
            while not (elements := self._search(uia, page, False, keep)):
                # Hidden controls leave only raw elements, and waiting would not bring them.
                if self._search(uia, page, True, keep) or self._clock() >= end:
                    return None
                self._sleep(0.05)
            buttons = keep[1:]
            for i in fullscreen_buttons(elements, lambda: player_area(self._search(uia, page, True, keep))):
                key = self._runtime_id(buttons[i])
                if key not in skip:
                    if not allowed():
                        return None
                    if self._press(buttons[i]):
                        return key
            return None

        found: tuple[int, ...] | None = self._on_page(hwnd, use)
        return found

    def player_area(self, hwnd: int) -> Rect | None:
        area: Rect | None = self._on_page(
            hwnd, lambda uia, page, keep: player_area(self._search(uia, page, True, keep)))
        return area

    def focus_player(self, hwnd: int) -> bool:
        def use(uia: int, page: int, keep: list[int]) -> bool:
            frame = player_frame(self._search(uia, page, True, keep))
            return frame is not None and com_method(keep[1 + frame], SLOT_SET_FOCUS)(keep[1 + frame]) >= 0

        return bool(self._on_page(hwnd, use))
