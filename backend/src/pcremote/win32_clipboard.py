"""Worker-thread-only CF_UNICODETEXT access. No resident window or clipboard watcher."""
from __future__ import annotations

import ctypes as c
import time
from contextlib import contextmanager
from typing import Any, Iterator

from .clipboard import Allowed
from .protocol import clipboard_text
from .win32_dll import system_dll

UNICODE = 13
MAX_BYTES = (2 * 4096 + 1) * 2  # surrogate pairs or CRLF, plus terminator


class WindowsClipboard:
    def _apis(self) -> tuple[Any, Any]:
        u, k = system_dll("user32.dll"), system_dll("kernel32.dll")
        ptr, uint, size = c.c_void_p, c.c_uint, c.c_size_t
        for fn, result, args in (
            (u.CreateWindowExW, ptr, [uint, c.c_wchar_p, c.c_wchar_p, uint,
                                       c.c_int, c.c_int, c.c_int, c.c_int, ptr, ptr, ptr, ptr]),
            (u.DestroyWindow, c.c_int, [ptr]),
            (u.OpenClipboard, c.c_int, [ptr]),
            (u.CloseClipboard, c.c_int, []),
            (u.CountClipboardFormats, c.c_int, []),
            (u.EmptyClipboard, c.c_int, []),
            (u.GetClipboardData, ptr, [uint]),
            (u.SetClipboardData, ptr, [uint, ptr]),
            (k.GlobalAlloc, ptr, [uint, size]),
            (k.GlobalFree, ptr, [ptr]),
            (k.GlobalLock, ptr, [ptr]),
            (k.GlobalUnlock, c.c_int, [ptr]),
            (k.GlobalSize, size, [ptr]),
        ):
            fn.restype, fn.argtypes = result, args
        return u, k

    @contextmanager
    def _open(self, u: Any, owner: int | None, allowed: Allowed) -> Iterator[None]:
        for _ in range(5):
            if not allowed():
                raise OSError
            if u.OpenClipboard(owner):
                try:
                    yield
                finally:
                    u.CloseClipboard()
                return
            time.sleep(0.01)
        raise ValueError("busy")

    def read(self, allowed: Allowed) -> str:
        u, k = self._apis()
        with self._open(u, None, allowed):
            handle = u.GetClipboardData(UNICODE)
            if not handle:
                raise ValueError("not_text" if u.CountClipboardFormats() else "empty")
            size = k.GlobalSize(handle)
            addr = k.GlobalLock(handle)
            if not addr:
                raise OSError
            try:
                data = c.string_at(addr, min(size, MAX_BYTES))
                for i in range(0, len(data) - 1, 2):
                    if data[i:i+2] == b"\0\0":
                        try:
                            return clipboard_text(data[:i].decode("utf-16-le"))
                        except UnicodeDecodeError:
                            raise ValueError("not_text") from None
                raise ValueError("too_large" if size >= MAX_BYTES else "not_text")
            finally:
                k.GlobalUnlock(handle)

    def write(self, text: str, allowed: Allowed) -> None:
        data = (clipboard_text(text).replace("\n", "\r\n") + "\0").encode("utf-16-le")
        u, k = self._apis()
        owner = u.CreateWindowExW(0, "STATIC", "", 0, 0, 0, 0, 0, None, None, None, None)
        if not owner:
            raise OSError
        handle = None
        try:
            handle = k.GlobalAlloc(2, len(data))  # GMEM_MOVEABLE
            if not handle:
                raise OSError
            addr = k.GlobalLock(handle)
            if not addr:
                raise OSError
            try:
                c.memmove(addr, data, len(data))
            finally:
                k.GlobalUnlock(handle)
            with self._open(u, owner, allowed):
                if not allowed() or not u.EmptyClipboard():
                    raise OSError
                if not u.SetClipboardData(UNICODE, handle):
                    raise OSError
                handle = None  # Windows owns it
        finally:
            if handle:
                k.GlobalFree(handle)
            u.DestroyWindow(owner)
