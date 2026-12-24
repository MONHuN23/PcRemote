"""Load Windows system DLLs from System32 only, never from the program's own folder."""
from __future__ import annotations

import ctypes
from typing import Any

LOAD_LIBRARY_SEARCH_SYSTEM32 = 0x00000800


def system_dll(name: str, **kwargs: Any) -> Any:
    """``ctypes.WinDLL`` limited to System32. ``name`` includes the ``.dll`` ending."""
    return ctypes.WinDLL(  # type: ignore[attr-defined, unused-ignore]
        name, winmode=LOAD_LIBRARY_SEARCH_SYSTEM32, **kwargs)
