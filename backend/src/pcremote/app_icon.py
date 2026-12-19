"""The PcRemote icon, drawn with Pillow (tray, window and the exe's .ico share it).

Pillow is optional: :func:`make_icon` raises ImportError without it and callers
fall back (no tray / default window icon).
"""
from __future__ import annotations

import base64
import io
from pathlib import Path
from typing import Any

ACCENT = (92, 169, 255)        # Android AccentBlue #5CA9FF
ACCENT_DARK = (26, 53, 87)     # primaryContainer #1A3557
CONNECTED = (74, 222, 128)     # StatusConnectedColor #4ADE80
ICO_SIZES = (16, 24, 32, 48, 64, 128, 256)


def make_icon(size: int = 64, connected: bool = False) -> Any:
    """RGBA ``PIL.Image``: blue rounded tile with a touchpad; green dot when connected."""
    from PIL import Image, ImageDraw  # type: ignore[import-not-found, import-untyped, unused-ignore]

    s = 256  # draw large, downsample for smooth edges
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((8, 8, s - 8, s - 8), radius=56, fill=ACCENT_DARK)
    d.rounded_rectangle((8, 8, s - 8, s - 8), radius=56, outline=ACCENT, width=10)
    # touchpad surface + two buttons
    d.rounded_rectangle((52, 50, 204, 150), radius=18, outline=(230, 234, 242), width=12)
    d.rounded_rectangle((52, 166, 122, 204), radius=12, fill=(230, 234, 242))
    d.rounded_rectangle((134, 166, 204, 204), radius=12, fill=(230, 234, 242))
    d.ellipse((112, 82, 144, 114), fill=ACCENT)  # fingertip
    if connected:
        d.ellipse((168, 168, 248, 248), fill=ACCENT_DARK)
        d.ellipse((180, 180, 236, 236), fill=CONNECTED)
    return img.resize((size, size), Image.Resampling.LANCZOS) if size != s else img


def icon_png_base64(size: int = 64, connected: bool = False) -> str:
    """PNG as base64 text (what ``tkinter.PhotoImage(data=...)`` accepts)."""
    buf = io.BytesIO()
    make_icon(size, connected).save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode("ascii")


def write_ico(path: Path) -> None:
    """Multi-size Windows .ico for PyInstaller's ``--icon``."""
    make_icon(256).save(path, format="ICO", sizes=[(n, n) for n in ICO_SIZES])
