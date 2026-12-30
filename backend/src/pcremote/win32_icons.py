"""Read a program's own icon with Win32, as a PNG."""
from __future__ import annotations

import ctypes
from collections.abc import Callable
from typing import Any

from .app_icons import ICON_PX, png, rgba_from_bgra
from .win32_dll import system_dll


class _BitmapInfoHeader(ctypes.Structure):
    _fields_ = [
        ("size", ctypes.c_uint32), ("width", ctypes.c_int32), ("height", ctypes.c_int32),
        ("planes", ctypes.c_uint16), ("bits", ctypes.c_uint16), ("compression", ctypes.c_uint32),
        ("image_size", ctypes.c_uint32), ("x_ppm", ctypes.c_int32), ("y_ppm", ctypes.c_int32),
        ("used", ctypes.c_uint32), ("important", ctypes.c_uint32), ("colors", ctypes.c_uint32 * 3)]


class _IconInfo(ctypes.Structure):
    _fields_ = [("is_icon", ctypes.c_int32), ("x", ctypes.c_uint32), ("y", ctypes.c_uint32),
                ("mask", ctypes.c_void_p), ("color", ctypes.c_void_p)]


def icon_reader() -> Callable[[str], bytes | None]:
    """``app_icons.Reader`` for this PC. Every handle is given back: GDI objects are few."""
    user32, gdi32 = system_dll("user32.dll"), system_dll("gdi32.dll")
    handle, integer, dword = ctypes.c_void_p, ctypes.c_int, ctypes.c_uint32
    for dll, name, args, result in (
        (user32, "PrivateExtractIconsW", [ctypes.c_wchar_p, integer, integer, integer,
                                          ctypes.POINTER(handle), ctypes.POINTER(dword), dword, dword], dword),
        (user32, "GetIconInfo", [handle, ctypes.POINTER(_IconInfo)], integer),
        (user32, "DestroyIcon", [handle], integer),
        (user32, "GetDC", [handle], handle),
        (user32, "ReleaseDC", [handle, handle], integer),
        (gdi32, "GetDIBits", [handle, handle, dword, dword, handle, handle, dword], integer),
        (gdi32, "DeleteObject", [handle], integer),
    ):
        function = getattr(dll, name)
        function.argtypes, function.restype = args, result

    def pixels(dc: Any, bitmap: Any) -> bytes | None:
        info = _BitmapInfoHeader(size=40, width=ICON_PX, height=-ICON_PX, planes=1, bits=32)  # top row first
        data = ctypes.create_string_buffer(ICON_PX * ICON_PX * 4)
        lines = gdi32.GetDIBits(dc, bitmap, 0, ICON_PX, data, ctypes.byref(info), 0)
        return data.raw if lines == ICON_PX else None

    def read(path: str) -> bytes | None:
        icon, number = handle(), dword()
        # The program isn't run or loaded as code; Windows scales the nearest size.
        found = user32.PrivateExtractIconsW(path, 0, ICON_PX, ICON_PX, ctypes.byref(icon),
                                            ctypes.byref(number), 1, 0)
        if found in (0, 0xFFFFFFFF) or not icon.value:
            return None
        info, dc = _IconInfo(), None
        try:
            if not user32.GetIconInfo(icon, ctypes.byref(info)) or not info.color:
                return None
            dc = user32.GetDC(None)
            color, mask = pixels(dc, info.color), pixels(dc, info.mask)
            return None if color is None else png(ICON_PX, ICON_PX, rgba_from_bgra(color, mask))
        finally:
            if dc:
                user32.ReleaseDC(None, dc)
            for bitmap in filter(None, (info.color, info.mask)):
                gdi32.DeleteObject(bitmap)
            user32.DestroyIcon(icon)

    return read
