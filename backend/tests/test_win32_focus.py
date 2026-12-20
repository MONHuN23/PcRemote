"""Win32FocusProbe against an in-process fake UI Automation COM object.

The fake objects are real vtables of ctypes callbacks, so these tests exercise
the exact slot numbers, argument marshalling, VARIANT decoding and Release
bookkeeping the probe uses on Windows -- without touching the real desktop.
"""
from __future__ import annotations

import ctypes
import struct
import uuid
from typing import Any

import pytest

from pcremote import win32_focus as wf
from pcremote.focus import UIA_DOCUMENT, UIA_EDIT, FocusInfo, is_text_input

E_FAIL = -2147467259  # 0x80004005 as a signed HRESULT


class FakeComObject:
    """A COM interface pointer whose vtable slots call Python functions."""

    def __init__(self, slots: dict[int, Any], size: int = 16) -> None:
        self.refs = 1
        self._callbacks = []  # keep ctypes callbacks alive
        self._vtbl = (ctypes.c_void_p * size)()
        release = wf._FUNCTYPE(ctypes.c_uint32, ctypes.c_void_p)(self._release)
        self._set(wf.SLOT_RELEASE, release)
        for slot, fn in slots.items():
            self._set(slot, fn)
        self._obj = ctypes.c_void_p(ctypes.addressof(self._vtbl))
        self.ptr = ctypes.addressof(self._obj)

    def _set(self, slot: int, fn: Any) -> None:
        self._callbacks.append(fn)
        self._vtbl[slot] = ctypes.cast(fn, ctypes.c_void_p).value

    def _release(self, _this: int) -> int:
        self.refs -= 1
        return self.refs


def make_element(props: dict[int, tuple[int, Any]]) -> FakeComObject:
    """props: property id -> (vt, value); value is a str for VT_BSTR, a tuple for VT_ARRAY|VT_R8."""
    proto = wf._FUNCTYPE(wf.HRESULT, ctypes.c_void_p, ctypes.c_int32, ctypes.POINTER(wf.VARIANT))
    elem: FakeComObject

    keep: list[Any] = []  # BSTR / SAFEARRAY memory handed out (the fake VariantClear frees nothing)

    def get_prop(this: int, prop_id: int, out: Any) -> int:
        assert this == elem.ptr
        if prop_id not in props:
            return E_FAIL
        vt, value = props[prop_id]
        out.contents.vt = vt
        if vt == wf.VT_BOOL:
            out.contents.u.boolVal = -1 if value else 0
        elif vt == wf.VT_BSTR:
            buf = ctypes.create_unicode_buffer(value)
            keep.append(buf)
            out.contents.u.ptrs[0] = ctypes.addressof(buf)
        elif vt == wf.VT_ARRAY | wf.VT_R8:
            data = (ctypes.c_double * len(value))(*value)
            arr = wf.SAFEARRAY(cDims=1, cbElements=8, pvData=ctypes.addressof(data))
            arr.rgsabound[0].cElements = len(value)
            keep.extend((data, arr))
            out.contents.u.ptrs[0] = ctypes.addressof(arr)
        else:
            out.contents.u.lVal = value
        return 0

    elem = FakeComObject({wf.SLOT_GET_CURRENT_PROPERTY_VALUE: proto(get_prop)})
    return elem


def make_uia(element: FakeComObject | None, hr: int = 0) -> FakeComObject:
    proto = wf._FUNCTYPE(wf.HRESULT, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p))

    def get_focused(_this: int, out: Any) -> int:
        if hr < 0:
            return hr
        out[0] = element.ptr if element is not None else None
        return 0

    return FakeComObject({wf.SLOT_GET_FOCUSED_ELEMENT: proto(get_focused)})


class FakeOle32:
    def __init__(self, uia: FakeComObject | None, create_hr: int = 0) -> None:
        self.uia, self.create_hr = uia, create_hr
        self.initialized = 0

    def CoInitializeEx(self, reserved: Any, mode: int) -> int:
        assert reserved is None and mode == wf.COINIT_MULTITHREADED
        self.initialized += 1
        return 0

    def CoUninitialize(self) -> None:
        self.initialized -= 1

    def CoCreateInstance(self, clsid: Any, outer: Any, ctx: int, iid: Any, out: Any) -> int:
        assert bytes(clsid._obj) == uuid.UUID(wf.CLSID_CUIAUTOMATION).bytes_le
        assert bytes(iid._obj) == uuid.UUID(wf.IID_IUIAUTOMATION).bytes_le
        assert outer is None and ctx == wf.CLSCTX_INPROC_SERVER
        if self.create_hr < 0 or self.uia is None:
            return self.create_hr or E_FAIL
        out._obj.value = self.uia.ptr
        return 0


class FakeOleAut32:
    def __init__(self) -> None:
        self.cleared = 0

    def VariantClear(self, var: Any) -> int:
        self.cleared += 1
        return 0


class FakeUser32:
    def __init__(self, caret: bool | None) -> None:
        self.caret = caret

    def GetGUIThreadInfo(self, thread_id: int, info: Any) -> int:
        assert thread_id == 0
        assert info._obj.cbSize == ctypes.sizeof(wf.GUITHREADINFO)
        if self.caret is None:
            return 0
        info._obj.hwndCaret = 0x1234 if self.caret else None
        return 1


def probe_for(element: FakeComObject | None, caret: bool | None = False, **kw: Any):
    uia = make_uia(element, **kw)
    ole, aut = FakeOle32(uia), FakeOleAut32()
    return wf.Win32FocusProbe(ole, aut, FakeUser32(caret)), uia, ole, aut


I4, BOOL = wf.VT_I4, wf.VT_BOOL


def test_struct_layouts_match_windows() -> None:
    ptr = struct.calcsize("P")
    assert ctypes.sizeof(wf.GUID) == 16
    assert ctypes.sizeof(wf.VARIANT) == (24 if ptr == 8 else 16)
    assert ctypes.sizeof(wf.GUITHREADINFO) == (72 if ptr == 8 else 48)
    assert wf.GUITHREADINFO.hwndCaret.offset == (48 if ptr == 8 else 28)
    assert ctypes.sizeof(wf.SAFEARRAY) == (32 if ptr == 8 else 24)
    assert wf.SAFEARRAY.pvData.offset == (16 if ptr == 8 else 12)


def test_guid_bytes() -> None:
    g = wf.make_guid(wf.CLSID_CUIAUTOMATION)
    assert (g.Data1, g.Data2, g.Data3) == (0xFF48DBA4, 0x60EF, 0x4201)
    assert bytes(g.Data4) == bytes.fromhex("aa8754103eef594e")


def test_variant_value_decoding() -> None:
    v = wf.VARIANT()
    assert wf.variant_value(v) is None  # VT_EMPTY
    v.vt, v.u.lVal = I4, UIA_EDIT
    assert wf.variant_value(v) == UIA_EDIT
    v.vt, v.u.boolVal = BOOL, -1
    assert wf.variant_value(v) is True
    v.u.boolVal = 0
    assert wf.variant_value(v) is False


def test_query_editable_field() -> None:
    elem = make_element({
        wf.UIA_CONTROL_TYPE_PROPERTY_ID: (I4, UIA_EDIT),
        wf.UIA_IS_ENABLED_PROPERTY_ID: (BOOL, 1),
        wf.UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID: (BOOL, 1),
        wf.UIA_VALUE_IS_READ_ONLY_PROPERTY_ID: (BOOL, 0),
    })
    probe, uia, ole, aut = probe_for(elem)
    info = probe.query()
    assert info == FocusInfo(UIA_EDIT, is_enabled=True, value_pattern=True,
                             value_read_only=False, has_caret=False)
    assert info is not None and is_text_input(info)
    assert elem.refs == 0  # the focused element was released
    assert aut.cleared == 4  # every VARIANT was cleared
    probe.close()
    assert uia.refs == 0 and ole.initialized == 0


def test_query_read_only_web_page() -> None:
    elem = make_element({
        wf.UIA_CONTROL_TYPE_PROPERTY_ID: (I4, UIA_DOCUMENT),
        wf.UIA_IS_ENABLED_PROPERTY_ID: (BOOL, 1),
        wf.UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID: (BOOL, 1),
        wf.UIA_VALUE_IS_READ_ONLY_PROPERTY_ID: (BOOL, 1),
    })
    probe, *_ = probe_for(elem)
    info = probe.query()
    assert info is not None and info.control_type == UIA_DOCUMENT
    assert not is_text_input(info)


def test_read_only_not_queried_without_value_pattern() -> None:
    elem = make_element({
        wf.UIA_CONTROL_TYPE_PROPERTY_ID: (I4, UIA_DOCUMENT),
        wf.UIA_IS_ENABLED_PROPERTY_ID: (BOOL, 1),
        wf.UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID: (BOOL, 0),
    })
    probe, _uia, _ole, aut = probe_for(elem, caret=True)
    info = probe.query()
    assert info == FocusInfo(UIA_DOCUMENT, value_pattern=False, value_read_only=True, has_caret=True)
    assert aut.cleared == 3
    assert info is not None and is_text_input(info)  # Word-style document with a caret


def test_failed_property_reads_are_conservative() -> None:
    elem = make_element({})  # every GetCurrentPropertyValue fails
    probe, *_ = probe_for(elem)
    info = probe.query()
    assert info == FocusInfo(None, is_enabled=True, value_pattern=False, has_caret=False)
    assert elem.refs == 0


def test_no_focused_element_falls_back_to_caret() -> None:
    probe, *_ = probe_for(None, caret=True)
    assert probe.query() == FocusInfo(has_caret=True)
    probe, *_ = probe_for(None, caret=None)
    assert probe.query() is None  # nothing readable at all


def test_get_focused_element_error() -> None:
    probe, *_ = probe_for(make_element({}), caret=False, hr=E_FAIL)
    assert probe.query() == FocusInfo(has_caret=False)


def test_uia_unavailable_uses_caret_only() -> None:
    ole = FakeOle32(None, create_hr=E_FAIL)
    probe = wf.Win32FocusProbe(ole, FakeOleAut32(), FakeUser32(True))
    info = probe.query()
    assert info == FocusInfo(has_caret=True) and is_text_input(info)
    probe.close()
    assert ole.initialized == 0


@pytest.mark.skipif(hasattr(ctypes, "windll"), reason="checks the non-Windows failure mode")
def test_default_constructor_fails_off_windows() -> None:
    with pytest.raises(AttributeError):
        wf.Win32FocusProbe()


# ---- M5.1: detailed query (BoundingRectangle + FrameworkId) -----------------------

BSTR, R8_ARRAY = wf.VT_BSTR, wf.VT_ARRAY | wf.VT_R8
EDIT_PROPS = {
    wf.UIA_CONTROL_TYPE_PROPERTY_ID: (I4, UIA_EDIT),
    wf.UIA_IS_ENABLED_PROPERTY_ID: (BOOL, 1),
    wf.UIA_IS_VALUE_PATTERN_AVAILABLE_PROPERTY_ID: (BOOL, 1),
    wf.UIA_VALUE_IS_READ_ONLY_PROPERTY_ID: (BOOL, 0),
    wf.UIA_BOUNDING_RECTANGLE_PROPERTY_ID: (R8_ARRAY, (100.0, 200.4, 400.0, 39.6)),
    wf.UIA_FRAMEWORK_ID_PROPERTY_ID: (BSTR, "Chrome"),
}


def test_detailed_query_reads_rect_and_framework() -> None:
    elem = make_element(EDIT_PROPS)
    probe, _uia, _ole, aut = probe_for(elem)
    info = probe.query(detailed=True)
    assert info == FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=False,
                             rect=(100, 200, 500, 240), framework_id="Chrome")
    assert aut.cleared == 6 and elem.refs == 0


def test_plain_query_skips_rect_and_framework() -> None:
    probe, _uia, _ole, aut = probe_for(make_element(EDIT_PROPS))
    info = probe.query()
    assert info is not None and info.rect is None and info.framework_id is None
    assert aut.cleared == 4  # two fewer cross-process property reads


def test_detailed_query_tolerates_missing_or_bad_values() -> None:
    props = dict(EDIT_PROPS)
    props[wf.UIA_BOUNDING_RECTANGLE_PROPERTY_ID] = (R8_ARRAY, (0.0, 0.0, 0.0, 0.0))  # offscreen
    del props[wf.UIA_FRAMEWORK_ID_PROPERTY_ID]
    probe, *_ = probe_for(make_element(props))
    info = probe.query(detailed=True)
    assert info is not None and info.rect is None and info.framework_id is None
    props[wf.UIA_FRAMEWORK_ID_PROPERTY_ID] = (BSTR, "")
    probe, *_ = probe_for(make_element(props))
    info = probe.query(detailed=True)
    assert info is not None and info.framework_id is None


@pytest.mark.parametrize("bounds,expected", [
    ((10.0, 20.0, 30.0, 40.0), (10, 20, 40, 60)),
    ((-2560.0, 0.0, 100.5, 20.0), (-2560, 0, -2460, 20)),  # monitor left of the primary
    ((1.0, 2.0, 0.0, 5.0), None), ((1.0, 2.0, 3.0), None), (None, None), ("x", None),
    ((float("nan"), 0.0, 1.0, 1.0), None),
])
def test_rect_from_bounds(bounds: Any, expected: Any) -> None:
    assert wf.rect_from_bounds(bounds) == expected


def test_variant_bstr_and_array_decoding() -> None:
    v = wf.VARIANT()
    buf = ctypes.create_unicode_buffer("Win32")
    v.vt, v.u.ptrs[0] = BSTR, ctypes.addressof(buf)
    assert wf.variant_value(v) == "Win32"
    v.u.ptrs[0] = None
    assert wf.variant_value(v) == ""
    v.vt = R8_ARRAY
    assert wf.variant_value(v) is None  # NULL SAFEARRAY
    data = (ctypes.c_double * 2)(1.5, 2.5)
    arr = wf.SAFEARRAY(cDims=2, cbElements=8, pvData=ctypes.addressof(data))
    v.u.ptrs[0] = ctypes.addressof(arr)
    assert wf.variant_value(v) is None  # not one-dimensional
    arr.cDims = 1
    arr.rgsabound[0].cElements = 2
    assert wf.variant_value(v) == (1.5, 2.5)
