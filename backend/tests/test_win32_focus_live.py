"""Windows-only: the real UI Automation probe against a real (own-process) EDIT control.

Read-only: it creates a small text box, focuses it, and asks UI Automation what
is focused. The cursor is never moved and no input is injected. Skipped on
other platforms and when the desktop refuses to give the test window focus.
"""
from __future__ import annotations

import ctypes
import sys
import threading
import time

import pytest

pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="needs a Windows desktop")


def _run_probe_while_pumping(timeout: float = 15.0, detailed: bool = False) -> dict[str, object]:
    """Query the probe on a worker thread while this (UI) thread pumps messages."""
    from pcremote.win32_focus import Win32FocusProbe

    user32 = ctypes.windll.user32  # type: ignore[attr-defined]
    result: dict[str, object] = {}

    def worker() -> None:
        try:
            probe = Win32FocusProbe()
            try:
                result["uia"] = probe._uia is not None
                result["info"] = probe.query(detailed)
            finally:
                probe.close()
        except BaseException as exc:  # surfaced by the assertion below
            result["error"] = exc

    t = threading.Thread(target=worker)
    t.start()
    msg = ctypes.create_string_buffer(64)  # MSG is 48 bytes on x64
    deadline = time.monotonic() + timeout
    while t.is_alive() and time.monotonic() < deadline:
        while user32.PeekMessageW(msg, None, 0, 0, 1):  # PM_REMOVE
            user32.TranslateMessage(msg)
            user32.DispatchMessageW(msg)
        time.sleep(0.01)
    t.join(1)
    assert not t.is_alive(), "UI Automation query hung"
    assert "error" not in result, result.get("error")
    return result


def test_live_probe_smoke() -> None:
    result = _run_probe_while_pumping()
    assert result["uia"] is True  # CUIAutomation created through the raw vtable path


def test_live_probe_detects_focused_edit_control() -> None:
    from pcremote.focus import UIA_EDIT, is_text_input

    user32 = ctypes.windll.user32  # type: ignore[attr-defined]
    user32.CreateWindowExW.restype = ctypes.c_void_p
    user32.CreateWindowExW.argtypes = [
        ctypes.c_uint32, ctypes.c_wchar_p, ctypes.c_wchar_p, ctypes.c_uint32,
        ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
    ]
    for name in ("SetForegroundWindow", "SetFocus", "DestroyWindow", "ShowWindow"):
        getattr(user32, name).argtypes = [ctypes.c_void_p] + ([ctypes.c_int] if name == "ShowWindow" else [])
    user32.GetForegroundWindow.restype = ctypes.c_void_p

    ws_overlappedwindow, ws_visible = 0x00CF0000, 0x10000000
    hwnd = user32.CreateWindowExW(0, "EDIT", "PcRemote focus test", ws_overlappedwindow | ws_visible,
                                  100, 100, 400, 120, None, None, None, None)
    assert hwnd, "CreateWindowExW failed"
    try:
        user32.ShowWindow(hwnd, 5)  # SW_SHOW
        user32.SetForegroundWindow(hwnd)
        user32.SetFocus(hwnd)
        if user32.GetForegroundWindow() != hwnd:
            pytest.skip("desktop did not give the test window the foreground")
        info = _run_probe_while_pumping()["info"]
        assert info is not None
        assert info.control_type == UIA_EDIT, info  # type: ignore[attr-defined]
        assert is_text_input(info)  # type: ignore[arg-type]
        assert info.rect is None  # type: ignore[attr-defined]  # plain queries skip it

        # M5.1: the real BoundingRectangle (SAFEARRAY) + FrameworkId (BSTR) decoding
        from pcremote.focus_rules import Trigger, popup_intent, rect_contains

        info = _run_probe_while_pumping(detailed=True)["info"]
        assert info is not None and info.rect is not None, info  # type: ignore[attr-defined]
        left, top, right, bottom = info.rect  # type: ignore[attr-defined]
        assert right - left >= 100 and bottom - top >= 30, info
        assert info.framework_id == "Win32", info  # type: ignore[attr-defined]
        centre = ((left + right) // 2, (top + bottom) // 2)
        assert rect_contains(info.rect, centre, slop=0)  # type: ignore[attr-defined]
        assert popup_intent(info, Trigger("click", centre)) == "open"  # type: ignore[arg-type]
    finally:
        user32.DestroyWindow(hwnd)
