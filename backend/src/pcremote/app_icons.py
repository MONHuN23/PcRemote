"""The approved apps' own icons for the phone: read from the program file, kept as small PNGs.

The phone never names a file. It gets an opaque key with each app and asks for that key.
"""
from __future__ import annotations

import hashlib
import logging
import os
import struct
import threading
import zlib
from collections.abc import Callable, Iterable

from .launcher import on_thread
from .protocol import MAX_ICON_BYTES

log = logging.getLogger("pcremote.icons")

ICON_PX = 96  # 29 dp on a phone with the densest screen
MAX_ICONS = 64
READ_TIMEOUT_S = 1.5

Reader = Callable[[str], bytes | None]  # a program's path -> PNG; may block


def png(width: int, height: int, rgba: bytes) -> bytes:
    """8-bit RGBA, no filtering: icons are small and flat enough."""
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    if len(rgba) != width * height * 4:
        raise ValueError("wrong number of pixels")
    row = width * 4
    lines = b"".join(b"\0" + rgba[i:i + row] for i in range(0, len(rgba), row))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(lines, 9)) + chunk(b"IEND", b""))


def rgba_from_bgra(pixels: bytes, mask: bytes | None = None) -> bytes:
    """What Windows draws (BGRA, straight alpha) as RGBA. Icons from before Windows XP have no
    alpha: for them ``mask`` (also 32 bit, white = see-through) says where the icon is."""
    out = bytearray(pixels)
    out[0::4], out[2::4] = pixels[2::4], pixels[0::4]
    if not any(pixels[3::4]):
        out[3::4] = bytes(0 if see_through else 255 for see_through in mask[0::4]) if mask else b"\xff" * (
            len(pixels) // 4)
    return bytes(out)


class IconStore:
    """Icons by key. A file is read once, and again only when it changed (an update)."""

    def __init__(self, read: Reader) -> None:
        self._read = read
        self._keys: dict[str, tuple[tuple[int, int] | None, str | None]] = {}  # by path
        self._icons: dict[str, bytes] = {}
        self._reading = threading.Lock()

    def get(self, key: str) -> bytes | None:
        return self._icons.get(key)

    async def keys(self, paths: Iterable[str]) -> dict[str, str]:
        """The key for each path that has an icon. What takes too long is there the next time."""
        wanted = list(dict.fromkeys(paths))
        if wanted:
            try:
                await on_thread(lambda: self._look(wanted), self._reading, READ_TIMEOUT_S)
            except (OSError, TimeoutError):
                log.debug("reading icons failed or takes long")
        known = {path: self._keys.get(path, (None, None))[1] for path in wanted}
        return {path: key for path, key in known.items() if key is not None}

    def _look(self, paths: list[str]) -> None:
        for path in paths:
            stamp = _stamp(path)
            known = self._keys.get(path)
            if known is not None and known[0] == stamp:
                continue
            try:
                icon = self._read(path)
            except Exception as exc:  # noqa: BLE001 - an app without its icon still works
                log.debug("no icon: %s", type(exc).__name__)
                icon = None
            key = None
            if icon is not None and len(icon) <= MAX_ICON_BYTES:
                key = hashlib.sha256(icon).hexdigest()[:16]
                self._icons[key] = icon
                while len(self._icons) > MAX_ICONS:
                    del self._icons[next(iter(self._icons))]
            if len(self._keys) >= MAX_ICONS * 2:
                self._keys.clear()
            self._keys[path] = stamp, key


def _stamp(path: str) -> tuple[int, int] | None:
    try:
        info = os.stat(path)
    except OSError:
        return None
    return info.st_size, info.st_mtime_ns


def sample_icon(path: str) -> bytes | None:
    """``--dry-run``: a coloured disc on a rounded square, another colour for every program."""
    hue = hashlib.sha256(path.casefold().encode()).digest()
    back, front = (bytes((90 + c % 140 for c in hue[:3])) + b"\xff"), b"\xff\xff\xff\xff"
    size, corner = 48, 10
    pixels = bytearray()
    for y in range(size):
        for x in range(size):
            dx, dy = max(corner - x, x - (size - 1 - corner), 0), max(corner - y, y - (size - 1 - corner), 0)
            inside = dx * dx + dy * dy <= corner * corner
            disc = (2 * x - size + 1) ** 2 + (2 * y - size + 1) ** 2 <= (size // 2) ** 2
            pixels += front if disc else back if inside else b"\0\0\0\0"
    return png(size, size, bytes(pixels))
