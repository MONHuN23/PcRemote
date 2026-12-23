"""Windows ``FocusProbe``: UI Automation via raw COM (``ctypes``) + system caret fallback.

No extra dependency (no comtypes/pywinauto): ``CUIAutomation`` is created with
``CoCreateInstance`` and the two methods we need are called through their
vtable slots, checked against ``UIAutomationClient.idl``:

* ``IUIAutomation::GetFocusedElement``           -> slot 8
* ``IUIAutomationElement::GetCurrentPropertyValue`` -> slot 10

For the M5.1 smart keyboard a *detailed* query also reads ``BoundingRectangle``
(a SAFEARRAY of 4 doubles: left, top, width, height in physical pixels, the
same space as ``GetCursorPos`` in our Per-Monitor-V2 process) and
``FrameworkId`` (a BSTR such as ``"Chrome"`` or ``"Win32"``).

Chromium-based browsers (Chrome, Edge) switch on their accessibility tree when
a UI Automation client asks, so web text fields are reported as Edit/ComboBox.
``GetGUIThreadInfo`` (is there a system caret in the foreground thread?) covers
classic Win32 apps when UI Automation is unavailable or inconclusive.

Every OS handle is injectable so tests can drive the code with a fake COM
object on any platform.
"""
from __future__ import annotations

import ctypes
import logging
import math
import uuid
from typing import Any

from .focus_rules import FocusInfo, Rect

log = logging.getLogger("pcremote.win32_focus")

HRESULT = ctypes.c_int32
_FUNCTYPE = getattr(ctypes, "WINFUNCTYPE", ctypes.CFUNCTYPE)  # stdcall on x86 Windows

CLSID_CUIAUTOMATION = "ff48dba4-60ef-4201-aa87-54103eef594e"
IID_IUIAUTOMATION = "30cbe57d-d9d0-452a-ab13-7ac5ac4825ee"
CLSCTX_INPROC_SERVER = 0x1
COINIT_MULTITHREADED = 0x0

SLOT_RELEASE = 2
SLOT_GET_FOCUSED_ELEMENT = 8  # IUIAutomation (IUnknown 0-2, then 5 methods before it)
SLOT_GET_CURRENT_PROPERTY_VALUE = 10  # IUIAutomationElement

UIA_BOUNDING_RECTANGLE_PROPERTY_ID = 30001
UIA_CONTROL_TYPE_PROPERTY_ID = 30003
UIA_IS_ENABLED_PROPERTY_ID = 30010
UIA_FRAMEWORK_ID_PROPERTY_ID = 30024
UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID = 30043
UIA_VALUE_IS_READ_ONLY_PROPERTY_ID = 30046

VT_EMPTY, VT_I4, VT_R8, VT_BSTR, VT_BOOL = 0, 3, 5, 8, 11
VT_ARRAY = 0x2000


class GUID(ctypes.Structure):
    _fields_ = [("Data1", ctypes.c_uint32), ("Data2", ctypes.c_uint16),
                ("Data3", ctypes.c_uint16), ("Data4", ctypes.c_ubyte * 8)]


def make_guid(text: str) -> GUID:
    return GUID.from_buffer_copy(uuid.UUID(text).bytes_le)


class _VARIANT_DATA(ctypes.Union):
    _fields_ = [("llVal", ctypes.c_int64), ("lVal", ctypes.c_int32),
                ("boolVal", ctypes.c_int16), ("ptrs", ctypes.c_void_p * 2)]


class VARIANT(ctypes.Structure):
    """24 bytes on x64 (16 on x86), like oaidl.h."""

    _fields_ = [("vt", ctypes.c_uint16), ("wReserved1", ctypes.c_uint16),
                ("wReserved2", ctypes.c_uint16), ("wReserved3", ctypes.c_uint16),
                ("u", _VARIANT_DATA)]


class SAFEARRAYBOUND(ctypes.Structure):
    _fields_ = [("cElements", ctypes.c_uint32), ("lLbound", ctypes.c_int32)]


class SAFEARRAY(ctypes.Structure):
    """One-dimensional view of oaidl.h's SAFEARRAY (32 bytes on x64)."""

    _fields_ = [("cDims", ctypes.c_uint16), ("fFeatures", ctypes.c_uint16),
                ("cbElements", ctypes.c_uint32), ("cLocks", ctypes.c_uint32),
                ("pvData", ctypes.c_void_p), ("rgsabound", SAFEARRAYBOUND * 1)]


class RECT(ctypes.Structure):
    _fields_ = [("left", ctypes.c_int32), ("top", ctypes.c_int32),
                ("right", ctypes.c_int32), ("bottom", ctypes.c_int32)]


class GUITHREADINFO(ctypes.Structure):
    _fields_ = [("cbSize", ctypes.c_uint32), ("flags", ctypes.c_uint32),
                ("hwndActive", ctypes.c_void_p), ("hwndFocus", ctypes.c_void_p),
                ("hwndCapture", ctypes.c_void_p), ("hwndMenuOwner", ctypes.c_void_p),
                ("hwndMoveSize", ctypes.c_void_p), ("hwndCaret", ctypes.c_void_p),
                ("rcCaret", RECT)]


VariantValue = int | bool | str | tuple[float, ...] | None


def _double_array(ptr: int | None) -> tuple[float, ...] | None:
    if not ptr:
        return None
    arr = ctypes.cast(ctypes.c_void_p(ptr), ctypes.POINTER(SAFEARRAY)).contents
    if arr.cDims != 1 or arr.cbElements != ctypes.sizeof(ctypes.c_double) or not arr.pvData:
        return None
    n = min(int(arr.rgsabound[0].cElements), 16)
    data = ctypes.cast(ctypes.c_void_p(arr.pvData), ctypes.POINTER(ctypes.c_double))
    return tuple(float(data[i]) for i in range(n))


def variant_value(var: VARIANT) -> VariantValue:
    """Decode the VARIANTs UI Automation returns for the properties we read; None otherwise."""
    if var.vt == VT_I4:
        return int(var.u.lVal)
    if var.vt == VT_BOOL:
        return var.u.boolVal != 0  # VARIANT_TRUE is -1
    if var.vt == VT_BSTR:
        ptr = var.u.ptrs[0]
        return ctypes.wstring_at(ptr) if ptr else ""
    if var.vt == VT_ARRAY | VT_R8:
        return _double_array(var.u.ptrs[0])
    return None


def rect_from_bounds(bounds: VariantValue) -> Rect | None:
    """UIA ``[left, top, width, height]`` -> ``(left, top, right, bottom)``; None if unusable."""
    if not isinstance(bounds, tuple) or len(bounds) < 4:
        return None
    left, top, width, height = bounds[:4]
    if not all(map(math.isfinite, (left, top, width, height))) or width <= 0 or height <= 0:
        return None
    return (round(left), round(top), round(left + width), round(top + height))


def com_method(obj: int, slot: int, *argtypes: Any) -> Any:
    """Bind vtable entry ``slot`` of COM object ``obj`` (an interface pointer)."""
    vtbl = ctypes.cast(ctypes.c_void_p(obj), ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
    return _FUNCTYPE(HRESULT, ctypes.c_void_p, *argtypes)(vtbl[slot])


def com_release(obj: int) -> None:
    vtbl = ctypes.cast(ctypes.c_void_p(obj), ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
    _FUNCTYPE(ctypes.c_uint32, ctypes.c_void_p)(vtbl[SLOT_RELEASE])(obj)


class Win32FocusProbe:
    """Must be created, used and closed on one thread (the focus watcher's)."""

    def __init__(self, ole32: Any = None, oleaut32: Any = None, user32: Any = None) -> None:
        if ole32 is None or oleaut32 is None or user32 is None:
            windll = ctypes.windll  # type: ignore[attr-defined]  # AttributeError off Windows
            ole32 = ole32 or windll.ole32
            oleaut32 = oleaut32 or windll.oleaut32
            user32 = user32 or windll.user32
        self._ole32, self._oleaut32, self._user32 = ole32, oleaut32, user32
        hr = int(ole32.CoInitializeEx(None, COINIT_MULTITHREADED))
        self._com_initialized = hr >= 0
        self._uia: int | None = None
        clsid, iid = make_guid(CLSID_CUIAUTOMATION), make_guid(IID_IUIAUTOMATION)
        ptr = ctypes.c_void_p()
        hr = int(ole32.CoCreateInstance(ctypes.byref(clsid), None, CLSCTX_INPROC_SERVER,
                                        ctypes.byref(iid), ctypes.byref(ptr)))
        if hr >= 0 and ptr.value:
            self._uia = ptr.value
        else:
            log.warning("UI Automation unavailable (0x%08X); using caret detection only",
                        hr & 0xFFFFFFFF)

    def close(self) -> None:
        if self._uia is not None:
            com_release(self._uia)
            self._uia = None
        if self._com_initialized:
            self._ole32.CoUninitialize()
            self._com_initialized = False

    @property
    def degraded(self) -> bool:
        """True without UI Automation (it may not be ready right after sign-in)."""
        return self._uia is None

    def caret_present(self) -> bool | None:
        info = GUITHREADINFO(cbSize=ctypes.sizeof(GUITHREADINFO))
        if not self._user32.GetGUIThreadInfo(0, ctypes.byref(info)):  # 0 = foreground thread
            return None
        return bool(info.hwndCaret)

    def _focused_element(self) -> int | None:
        if self._uia is None:
            return None
        elem = ctypes.c_void_p()
        get = com_method(self._uia, SLOT_GET_FOCUSED_ELEMENT, ctypes.POINTER(ctypes.c_void_p))
        if get(self._uia, ctypes.byref(elem)) < 0 or not elem.value:
            return None
        return int(elem.value)

    def _property(self, elem: int, prop_id: int) -> VariantValue:
        var = VARIANT()
        get = com_method(elem, SLOT_GET_CURRENT_PROPERTY_VALUE,
                         ctypes.c_int32, ctypes.POINTER(VARIANT))
        if get(elem, prop_id, ctypes.byref(var)) < 0:
            return None
        try:
            return variant_value(var)
        finally:
            self._oleaut32.VariantClear(ctypes.byref(var))

    def query(self, detailed: bool = False) -> FocusInfo | None:
        caret = self.caret_present()
        elem = self._focused_element()
        if elem is None:
            return None if caret is None else FocusInfo(has_caret=caret)
        try:
            ctype = self._property(elem, UIA_CONTROL_TYPE_PROPERTY_ID)
            enabled = self._property(elem, UIA_IS_ENABLED_PROPERTY_ID)
            has_value = self._property(elem, UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID) is True
            read_only = (self._property(elem, UIA_VALUE_IS_READ_ONLY_PROPERTY_ID)
                         if has_value else True)
            rect: Rect | None = None
            framework: VariantValue = None
            if detailed:
                rect = rect_from_bounds(self._property(elem, UIA_BOUNDING_RECTANGLE_PROPERTY_ID))
                framework = self._property(elem, UIA_FRAMEWORK_ID_PROPERTY_ID)
        finally:
            com_release(elem)
        return FocusInfo(
            control_type=ctype if type(ctype) is int else None,
            is_enabled=enabled is not False,
            value_pattern=has_value,
            value_read_only=read_only is not False,
            has_caret=bool(caret),
            rect=rect,
            framework_id=framework if isinstance(framework, str) and framework else None,
        )
