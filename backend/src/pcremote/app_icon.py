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


UI_ICON_NAMES = (
    "device",
    "phone",
    "monitor",
    "link",
    "copy",
    "lock",
    "refresh",
    "settings",
    "power",
    "keyboard",
    "shield",
    "paste",
    "info",
    "chevdown",
)


def _rgba(color: str | tuple[int, int, int] | tuple[int, int, int, int]) -> tuple[int, int, int, int]:
    if isinstance(color, str):
        raw = color.lstrip("#")
        if len(raw) != 6:
            raise ValueError(f"Expected #RRGGBB hex color, got {color!r}")
        return int(raw[0:2], 16), int(raw[2:4], 16), int(raw[4:6], 16), 255
    if len(color) == 3:
        return color[0], color[1], color[2], 255
    return color


def make_ui_icon(name: str, color: str | tuple[int, int, int] | tuple[int, int, int, int] = "#E6EAF2",
                 size: int = 16) -> Any:
    """Draw a crisp monochrome stroke icon on a transparent RGBA canvas via Pillow."""
    import math

    from PIL import Image, ImageDraw  # type: ignore[import-not-found, import-untyped, unused-ignore]

    if name not in UI_ICON_NAMES:
        raise ValueError(f"Unknown UI icon: {name!r}")

    scale = 4.0  # 24x24 virtual grid -> 96x96 supersampled canvas
    s = round(24 * scale)
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    ink = _rgba(color)
    w = max(6, round((2.0 if size <= 16 else 1.8) * scale))
    cap_r = w / 2.0

    def pt(x: float, y: float) -> tuple[float, float]:
        return x * scale, y * scale

    def dot(x: float, y: float, r: float | None = None) -> None:
        rad = cap_r if r is None else r * scale
        cx, cy = pt(x, y)
        d.ellipse((cx - rad, cy - rad, cx + rad, cy + rad), fill=ink)

    def poly(points: list[tuple[float, float]], closed: bool = False, width: int = w) -> None:
        scaled = [pt(x, y) for x, y in points]
        if closed:
            scaled.append(scaled[0])
        d.line(scaled, fill=ink, width=width, joint="curve")
        if not closed:
            for px, py in (points[0], points[-1]):
                dot(px, py, (width / 2.0) / scale)
        else:
            for px, py in points:
                dot(px, py, (width / 2.0) / scale)

    def rrect(x0: float, y0: float, x1: float, y1: float, r: float, width: int = w) -> None:
        d.rounded_rectangle((*pt(x0, y0), *pt(x1, y1)), radius=r * scale, outline=ink, width=width)

    def arc(cx: float, cy: float, rx: float, ry: float, start: float, end: float,
            width: int = w) -> None:
        d.arc((*pt(cx - rx, cy - ry), *pt(cx + rx, cy + ry)), start=start, end=end,
              fill=ink, width=width)
        for deg in (start, end):
            rad = math.radians(deg)
            dot(cx + rx * math.cos(rad), cy + ry * math.sin(rad), (width / 2.0) / scale)

    if name == "device":
        rrect(2.5, 3.5, 21.5, 16.5, 2.4)
        poly([(12, 16.5), (12, 20.5)])
        poly([(7.5, 20.5), (16.5, 20.5)])
        rrect(9.8, 7.6, 14.2, 11.4, 0.9, width=max(5, round(1.6 * scale)))
    elif name == "phone":
        rrect(6.2, 2.5, 17.8, 21.5, 2.4)
        poly([(10.4, 18.0), (13.6, 18.0)])
    elif name == "monitor":
        rrect(3.0, 4.0, 21.0, 16.5, 2.0)
        poly([(12, 16.5), (12, 20.5)])
        poly([(8.0, 20.5), (16.0, 20.5)])
    elif name == "link":
        ang = -math.pi / 4.0
        ca, sa = math.cos(ang), math.sin(ang)

        def rot(x: float, y: float) -> tuple[float, float]:
            return 12.0 + x * ca - y * sa, 12.0 + x * sa + y * ca

        def link_half(sign: float) -> None:
            pts: list[tuple[float, float]] = [rot(sign * 1.4, -3.4)]
            steps = 10
            for i in range(steps + 1):
                theta = (-math.pi / 2.0) + (math.pi * i / steps)
                lx = sign * (4.4 + 3.4 * math.cos(theta))
                ly = 3.4 * math.sin(theta)
                pts.append(rot(lx, ly))
            pts.append(rot(sign * 1.4, 3.4))
            poly(pts)

        link_half(-1.0)
        link_half(1.0)
        poly([rot(-2.6, 0.0), rot(2.6, 0.0)])
    elif name == "copy":
        rrect(4.2, 4.2, 15.8, 16.2, 2.0)
        d.rectangle((*pt(7.2, 7.2), *pt(17.5, 18.0)), fill=(0, 0, 0, 0))
        rrect(8.2, 8.2, 19.8, 20.4, 2.0)
    elif name == "lock":
        rrect(5.2, 10.2, 18.8, 20.8, 2.0)
        arc(12.0, 7.4, 3.8, 3.6, 180, 360)
        poly([(8.2, 7.4), (8.2, 10.2)])
        poly([(15.8, 7.4), (15.8, 10.2)])
        poly([(12.0, 14.3), (12.0, 16.9)])
    elif name == "refresh":
        arc(12.0, 12.0, 7.4, 7.4, 210, 344)
        poly([(19.6, 4.9), (19.3, 9.8), (14.5, 9.5)])
        arc(12.0, 12.0, 7.4, 7.4, 30, 164)
        poly([(4.4, 19.1), (4.7, 14.2), (9.5, 14.5)])
    elif name == "settings":
        # 8-tooth gear ring with inner axle circle
        r_outer = 8.6
        r_inner = 6.1
        for i in range(8):
            ang = math.radians(i * 45)
            p0 = (12.0 + r_inner * math.cos(ang), 12.0 + r_inner * math.sin(ang))
            p1 = (12.0 + r_outer * math.cos(ang), 12.0 + r_outer * math.sin(ang))
            poly([p0, p1], width=max(10, round(3.0 * scale)))
        d.ellipse((*pt(4.8, 4.8), *pt(19.2, 19.2)), outline=ink, width=max(8, round(2.3 * scale)), fill=(0, 0, 0, 0))
        d.ellipse((*pt(9.0, 9.0), *pt(15.0, 15.0)), outline=ink, width=w)
    elif name == "power":
        poly([(12.0, 3.0), (12.0, 11.4)])
        arc(12.0, 12.6, 7.2, 7.2, 310, 230)
    elif name == "keyboard":
        rrect(2.5, 5.2, 21.5, 18.8, 2.1)
        for kx in (6.4, 10.1, 13.9, 17.6):
            dot(kx, 9.4, 0.95)
            dot(kx, 12.6, 0.95)
        poly([(7.4, 15.8), (16.6, 15.8)])
    elif name == "shield":
        poly([
            (12.0, 2.6), (19.6, 5.9), (19.2, 12.2), (16.4, 17.5),
            (12.0, 21.2), (7.6, 17.5), (4.8, 12.2), (4.4, 5.9),
        ], closed=True)
        poly([(12.0, 7.9), (12.0, 12.7)])
        dot(12.0, 16.0, 1.05)
    elif name == "paste":
        rrect(5.2, 5.0, 18.8, 20.8, 2.0)
        d.rounded_rectangle((*pt(8.6, 2.6), *pt(15.4, 7.0)), radius=1.2 * scale, fill=(0, 0, 0, 0))
        rrect(8.6, 2.6, 15.4, 7.0, 1.2)
        poly([(8.8, 11.8), (15.2, 11.8)])
        poly([(8.8, 15.6), (13.4, 15.6)])
    elif name == "info":
        d.ellipse((*pt(3.0, 3.0), *pt(21.0, 21.0)), outline=ink, width=w)
        poly([(12.0, 11.0), (12.0, 16.3)])
        dot(12.0, 7.6, 1.05)
    elif name == "chevdown":
        poly([(6.0, 9.2), (12.0, 15.2), (18.0, 9.2)])

    return img.resize((size, size), Image.Resampling.LANCZOS) if size != s else img
