"""Windows-only: list the real displays through CCD + GetMonitorInfoW (read-only).

Nothing is moved or changed: no cursor warp, no lock, no display setting. On a
GitHub runner this is usually one virtual display; on the user's PC it should
show the TV by name.
"""
from __future__ import annotations

import sys

import pytest

pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="needs Windows")


def test_lists_real_displays() -> None:
    from pcremote.win32_display import Win32DisplayProvider

    provider = Win32DisplayProvider()
    monitors = provider.monitors()
    assert monitors, "EnumDisplayMonitors returned nothing"
    displays = provider.list_displays()
    for d in displays:
        print(f"{d.id:>24}  {d.name!r:28} {d.width}x{d.height} @ ({d.x},{d.y}) "
              f"scale {d.scale} {d.refresh_hz} Hz primary={d.primary}")
    assert len(displays) >= len(monitors)
    assert all(d.width > 0 and d.height > 0 and d.name for d in displays)
    primaries = [d for d in displays if d.primary]
    assert primaries and all((d.x, d.y) == (0, 0) for d in primaries)
    assert len({d.id for d in displays}) == len(displays)


def test_ccd_paths_have_gdi_names() -> None:
    from pcremote.win32_display import Win32DisplayProvider

    try:
        paths = Win32DisplayProvider().paths()
    except OSError as exc:  # e.g. a session without a display driver
        pytest.skip(f"CCD unavailable here: {exc}")
    for p in paths:
        print(p)
    assert all(p.gdi_name.upper().startswith("\\\\.\\DISPLAY") for p in paths)
