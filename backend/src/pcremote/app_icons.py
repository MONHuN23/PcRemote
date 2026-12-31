"""The approved apps' own icons for the phone: read from the program file, kept as small PNGs.

The phone never names a file. It gets an opaque key with each app and asks for that key.
"""
from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import secrets
import struct
import threading
import zlib
from collections import OrderedDict
from collections.abc import Callable, Iterable

from .launcher import on_thread
from .protocol import MAX_ICON_BYTES

log = logging.getLogger("pcremote.icons")

ICON_PX = 96  # 29 dp on a phone with the densest screen
MAX_ICONS = 64  # pictures kept
MAX_KEYS = 512  # programs known; a dropped picture is read again
LOOK_TIMEOUT_S = 0.5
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
    """Icons by key. A key stands for one state of one program file and says nothing about it.

    Making a key only looks at the file, so nobody waits for a picture to learn a name. The picture
    is read when it is asked for, and again if it was dropped meanwhile.
    """

    def __init__(self, read: Reader) -> None:
        self._read = read
        self._salt = secrets.token_bytes(16)
        self._paths: OrderedDict[str, str] = OrderedDict()  # by key, the latest last
        self._icons: OrderedDict[str, bytes | None] = OrderedDict()  # None: this file has none
        self._looking, self._reading = threading.Lock(), threading.Lock()  # a stuck call keeps its own
        self._look_turn, self._read_turn = asyncio.Lock(), asyncio.Lock()

    async def keys(self, paths: Iterable[str]) -> dict[str, str]:
        """The key for each path that may have an icon."""
        wanted = list(dict.fromkeys(paths))
        if not wanted:
            return {}
        async with self._look_turn:
            try:
                found = await on_thread(lambda: {path: self._key(path) for path in wanted},
                                        self._looking, LOOK_TIMEOUT_S)
            except (OSError, TimeoutError):
                log.debug("looking at the programs takes long")
                found = None
        if found is None:  # what was known so far
            found = {path: key for key, path in self._paths.items() if path in wanted}
        for path, key in found.items():
            self._paths[key] = path
            self._paths.move_to_end(key)
        while len(self._paths) > MAX_KEYS:
            self._icons.pop(self._paths.popitem(last=False)[0], None)
        return {path: key for path, key in found.items() if self._icons.get(key, b"") is not None}

    async def get(self, key: str) -> bytes | None:
        """One picture at a time, however many phones ask. None: unknown, changed or none at all."""
        async with self._read_turn:
            path = self._paths.get(key)
            if path is None:
                return None
            if key in self._icons:
                self._icons.move_to_end(key)
                return self._icons[key]
            try:
                same, icon = (await on_thread(lambda: self._load(path, key), self._reading, READ_TIMEOUT_S)
                              or (False, None))
            except (OSError, TimeoutError):
                log.debug("reading an icon takes long")
                return None
            if same:  # else another file by now, with another key
                self._icons[key] = icon
                while len(self._icons) > MAX_ICONS:
                    self._icons.popitem(last=False)
            return icon

    def _key(self, path: str) -> str:
        state = repr((path.casefold(), _stamp(path))).encode("utf-8", "replace")
        return hashlib.sha256(self._salt + state).hexdigest()[:16]

    def _load(self, path: str, key: str) -> tuple[bool, bytes | None]:
        try:
            icon = self._read(path)
        except Exception as exc:  # noqa: BLE001 - an app without its icon still works
            log.debug("no icon: %s", type(exc).__name__)
            icon = None
        if self._key(path) != key:
            return False, None
        return True, icon if icon is not None and len(icon) <= MAX_ICON_BYTES else None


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
