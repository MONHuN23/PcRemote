"""Win32 Virtual-Key tables for the canonical wire key names (CONTEXT.md §6.4).

Pure data + helpers (no ctypes) so the mapping is testable on any OS.
"""
from __future__ import annotations

from typing import Iterator

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_UNICODE = 0x0004

VK_BACK, VK_TAB, VK_RETURN = 0x08, 0x09, 0x0D
VK_SHIFT, VK_CONTROL, VK_MENU = 0x10, 0x11, 0x12
VK_ESCAPE, VK_SPACE = 0x1B, 0x20
VK_PRIOR, VK_NEXT, VK_END, VK_HOME = 0x21, 0x22, 0x23, 0x24
VK_LEFT, VK_UP, VK_RIGHT, VK_DOWN = 0x25, 0x26, 0x27, 0x28
VK_DELETE = 0x2E
VK_LWIN = 0x5B
VK_F1 = 0x70
VK_BROWSER_BACK, VK_BROWSER_FORWARD = 0xA6, 0xA7
VK_OEM_PLUS, VK_OEM_MINUS = 0xBB, 0xBD
VK_VOLUME_MUTE, VK_VOLUME_DOWN, VK_VOLUME_UP = 0xAD, 0xAE, 0xAF
VK_MEDIA_NEXT_TRACK, VK_MEDIA_PREV_TRACK, VK_MEDIA_PLAY_PAUSE = 0xB0, 0xB1, 0xB3

MEDIA_VK: dict[str, int] = {  # wire ``media.action`` -> virtual key
    "volume_up": VK_VOLUME_UP, "volume_down": VK_VOLUME_DOWN,
    "volume_mute": VK_VOLUME_MUTE, "play_pause": VK_MEDIA_PLAY_PAUSE,
    "next_track": VK_MEDIA_NEXT_TRACK, "prev_track": VK_MEDIA_PREV_TRACK,
}

MODIFIER_VK: dict[str, int] = {
    "ctrl": VK_CONTROL,
    "shift": VK_SHIFT,
    "alt": VK_MENU,
    "win": VK_LWIN,
}

KEY_VK: dict[str, int] = {
    "enter": VK_RETURN, "escape": VK_ESCAPE, "backspace": VK_BACK,
    "delete": VK_DELETE, "tab": VK_TAB, "space": VK_SPACE,
    "up": VK_UP, "down": VK_DOWN, "left": VK_LEFT, "right": VK_RIGHT,
    "home": VK_HOME, "end": VK_END, "page_up": VK_PRIOR, "page_down": VK_NEXT,
    "browser_back": VK_BROWSER_BACK, "browser_forward": VK_BROWSER_FORWARD,
    "win": VK_LWIN, "plus": VK_OEM_PLUS, "minus": VK_OEM_MINUS,
    **{f"f{i}": VK_F1 + i - 1 for i in range(1, 13)},
    **{c: ord(c.upper()) for c in "abcdefghijklmnopqrstuvwxyz"},  # VK_A..VK_Z
    **{c: ord(c) for c in "0123456789"},  # VK_0..VK_9
}

# Keys whose hardware scan code carries the 0xE0 prefix: arrows, the nav
# cluster (Ins/Del/Home/End/PgUp/PgDn), the Windows key and browser keys.
# Without KEYEVENTF_EXTENDEDKEY, Windows may treat arrows as numpad keys.
EXTENDED_VKS = frozenset({
    VK_UP, VK_DOWN, VK_LEFT, VK_RIGHT, VK_HOME, VK_END, VK_PRIOR, VK_NEXT,
    VK_DELETE, VK_LWIN, VK_BROWSER_BACK, VK_BROWSER_FORWARD,
    *MEDIA_VK.values(),
})


def key_flags(vk: int, up: bool) -> int:
    """``dwFlags`` for a virtual-key event (extended bit where Win32 needs it)."""
    return (KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0) | (KEYEVENTF_KEYUP if up else 0)


def shortcut_sequence(key: str, modifiers: tuple[str, ...]) -> list[tuple[int, bool]]:
    """``[(vk, is_up), ...]`` = mods down, key down, key up, mods up (reversed)."""
    mods = [MODIFIER_VK[m] for m in modifiers]
    vk = KEY_VK[key]
    return ([(m, False) for m in mods] + [(vk, False), (vk, True)]
            + [(m, True) for m in reversed(mods)])


def text_units(text: str) -> Iterator[tuple[str, int]]:
    """Yield ``("vk", VK_RETURN/VK_TAB)`` for line breaks/tabs, else ``("unicode", unit)``.

    Every other character is split into UTF-16LE code units, so characters
    outside the BMP (emoji) yield a high then a low surrogate. ``\\r\\n``
    collapses into a single Enter.
    """
    prev_cr = False
    for ch in text:
        if ch == "\n" and prev_cr:
            prev_cr = False
            continue
        prev_cr = ch == "\r"
        if ch in "\r\n":
            yield ("vk", VK_RETURN)
        elif ch == "\t":
            yield ("vk", VK_TAB)
        else:
            data = ch.encode("utf-16-le", "surrogatepass")
            for i in range(0, len(data), 2):
                yield ("unicode", int.from_bytes(data[i:i + 2], "little"))
