"""The PcRemote icon from ``icon.png`` (tray, window and the exe's .ico share it).

Pillow is optional: :func:`make_icon` raises ImportError without it and callers
fall back (no tray / default window icon).
"""
from __future__ import annotations

import base64
import io
from pathlib import Path
from typing import Any

TILE = (15, 28, 43)            # background of icon.png #0F1C2B
CONNECTED = (74, 222, 128)     # StatusConnectedColor #4ADE80
ICO_SIZES = (16, 24, 32, 48, 64, 128, 256)


def make_icon(size: int = 64, connected: bool = False) -> Any:
    """RGBA ``PIL.Image``: the app icon; green dot when connected."""
    from PIL import Image, ImageDraw  # type: ignore[import-not-found, import-untyped, unused-ignore]

    img = Image.open(Path(__file__).with_name("icon.png")).convert("RGBA")
    s = img.width  # 256
    if connected:
        d = ImageDraw.Draw(img)
        d.ellipse((168, 168, 248, 248), fill=TILE)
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
    "timer",
    "keyboard",
    "shield",
    "paste",
    "info",
    "chevdown",
    "route",
    "back",
    "chevright",
    "chevup",
    "plus",
    "search",
    "app",
    "apps",
    "browser",
    "player",
    "calculator",
    "sound",
    "editor",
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
    elif name == "timer":
        poly([(9.6, 2.6), (14.4, 2.6)])
        d.ellipse((*pt(4.2, 5.6), *pt(19.8, 21.2)), outline=ink, width=w)
        poly([(12.0, 9.2), (12.0, 13.4), (14.6, 15.4)])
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
    elif name == "route":
        d.ellipse((*pt(2.8, 15.2), *pt(8.8, 21.2)), outline=ink, width=w)
        d.ellipse((*pt(15.2, 2.8), *pt(21.2, 8.8)), outline=ink, width=w)
        poly([(8.8, 18.2), (17.0, 18.2)])
        arc(17.0, 15.1, 3.1, 3.1, 270, 90)
        poly([(17.0, 12.0), (7.0, 12.0)])
        arc(7.0, 8.9, 3.1, 3.1, 90, 270)
        poly([(7.0, 5.8), (15.2, 5.8)])
    elif name == "back":
        poly([(14.8, 6.0), (8.8, 12.0), (14.8, 18.0)])
    elif name == "chevright":
        poly([(9.2, 6.0), (15.2, 12.0), (9.2, 18.0)])
    elif name == "chevdown":
        poly([(6.0, 9.2), (12.0, 15.2), (18.0, 9.2)])
    elif name == "chevup":
        poly([(6.0, 14.8), (12.0, 8.8), (18.0, 14.8)])
    elif name == "plus":
        poly([(12.0, 5.0), (12.0, 19.0)])
        poly([(5.0, 12.0), (19.0, 12.0)])
    elif name == "search":
        d.ellipse((*pt(3.5, 3.5), *pt(17.5, 17.5)), outline=ink, width=w)
        poly([(15.6, 15.6), (20.8, 20.8)])
    elif name == "app":
        rrect(3.0, 4.0, 21.0, 20.0, 2.2)
        poly([(3.6, 9.0), (20.4, 9.0)])
    elif name == "apps":
        for x, y in ((3.6, 3.6), (13.6, 3.6), (3.6, 13.6), (13.6, 13.6)):
            rrect(x, y, x + 6.8, y + 6.8, 1.6)
    elif name == "browser":
        d.ellipse((*pt(3.0, 3.0), *pt(21.0, 21.0)), outline=ink, width=w)
        d.ellipse((*pt(8.2, 3.0), *pt(15.8, 21.0)), outline=ink, width=w)
        poly([(3.6, 12.0), (20.4, 12.0)])
    elif name == "player":
        rrect(3.0, 4.5, 21.0, 19.5, 2.4)
        poly([(10.0, 8.8), (15.2, 12.0), (10.0, 15.2)], closed=True)
    elif name == "calculator":
        rrect(5.0, 2.8, 19.0, 21.2, 2.2)
        poly([(8.6, 7.4), (15.4, 7.4)])
        for x in (8.8, 12.0, 15.2):
            dot(x, 12.4, 1.05)
            dot(x, 16.6, 1.05)
    elif name == "sound":
        poly([(3.6, 9.4), (7.2, 9.4), (11.6, 5.4), (11.6, 18.6), (7.2, 14.6), (3.6, 14.6)], closed=True)
        arc(12.6, 12.0, 3.4, 3.6, 300, 60)
        arc(12.6, 12.0, 7.0, 7.4, 305, 55)
    elif name == "editor":
        poly([(8.0, 6.4), (2.8, 12.0), (8.0, 17.6)])
        poly([(16.0, 6.4), (21.2, 12.0), (16.0, 17.6)])
        poly([(13.6, 4.6), (10.4, 19.4)])

    return img.resize((size, size), Image.Resampling.LANCZOS) if size != s else img
