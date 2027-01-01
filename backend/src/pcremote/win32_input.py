"""Win32 ``SendInput`` mouse + keyboard injection via stdlib ``ctypes`` (64-bit safe).

All OS access goes through the ``user32``/``shcore`` objects handed to
``Win32InputController``; tests pass fakes so the real cursor never moves.
Field types use fixed-width ctypes (not ``ctypes.wintypes``) so struct layout
matches Windows even when the module is imported on Linux CI.
"""
from __future__ import annotations

import ctypes
import logging
import sys
import time
from collections.abc import Iterable, Sequence
from typing import Any

from .autostart import _winreg
from .display_backend import Rect, clamp_point
from .input_backend import (
    check_action, check_button, check_count, check_key, check_media_action, check_rect,
    check_scroll, check_text,
)
from .win32_dll import system_dll
from .win32_keys import (
    KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, MEDIA_VK, key_flags, shortcut_sequence, text_units,
)

log = logging.getLogger("pcremote.win32")

# ---- Win32 ABI types (fixed width, LLP64) --------------------------------
LONG = ctypes.c_int32
DWORD = ctypes.c_uint32
WORD = ctypes.c_uint16
ULONG_PTR = ctypes.c_size_t  # pointer-sized unsigned: 8 bytes on x64, 4 on x86

INPUT_MOUSE, INPUT_KEYBOARD, INPUT_HARDWARE = 0, 1, 2

MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x1000
MOUSEEVENTF_VIRTUALDESK = 0x4000
MOUSEEVENTF_ABSOLUTE = 0x8000
ABSOLUTE_MOVE_FLAGS = MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK

BUTTON_FLAGS: dict[str, tuple[int, int]] = {  # button -> (down, up)
    "left": (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
    "right": (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
    "middle": (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
}

SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN = 76, 77
SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN = 78, 79
DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4
MONITOR_DEFAULTTONEAREST = 2
MDT_EFFECTIVE_DPI = 0
BASE_DPI = 96

MAPVK_VK_TO_VSC = 0

WHEEL_DELTA = 120
_MAX_WHEEL_DATA = 0x7FFFFFFF  # mouseData is a signed 32-bit quantity

MOUSE_MODES = ("absolute_delta", "relative_raw")
REFUSED_LOG_EVERY_S = 5.0

MAGNIFIER_KEY = r"Software\Microsoft\ScreenMagnifier"
MAGNIFIER_WINDOW = "MagUIClass"
MAGNIFIER_PERCENT = 200  # the phone's button says 2x


class POINT(ctypes.Structure):
    _fields_ = [("x", LONG), ("y", LONG)]


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", LONG), ("dy", LONG), ("mouseData", DWORD), ("dwFlags", DWORD),
        ("time", DWORD), ("dwExtraInfo", ULONG_PTR),
    ]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", WORD), ("wScan", WORD), ("dwFlags", DWORD), ("time", DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [("uMsg", DWORD), ("wParamL", WORD), ("wParamH", WORD)]


class _INPUTUNION(ctypes.Union):
    _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]


class INPUT(ctypes.Structure):
    _anonymous_ = ("u",)
    _fields_ = [("type", DWORD), ("u", _INPUTUNION)]


def mouse_input(flags: int, dx: int = 0, dy: int = 0, data: int = 0) -> INPUT:
    inp = INPUT(type=INPUT_MOUSE)
    inp.mi = MOUSEINPUT(dx, dy, data & 0xFFFFFFFF, flags, 0, 0)
    return inp


def keybd_input(vk: int, scan: int, flags: int) -> INPUT:
    inp = INPUT(type=INPUT_KEYBOARD)
    inp.ki = KEYBDINPUT(vk, scan, flags, 0, 0)
    return inp


def normalize_absolute(x: int, y: int, v_left: int, v_top: int, v_width: int,
                       v_height: int) -> tuple[int, int]:
    """Clamp a virtual-desktop pixel and map its *center* into ``[0, 65535]``."""
    x = min(max(x, v_left), v_left + v_width - 1)
    y = min(max(y, v_top), v_top + v_height - 1)
    return (
        ((x - v_left) * 65536 + 32768) // v_width,
        ((y - v_top) * 65536 + 32768) // v_height,
    )


# ---- library loading / DPI -------------------------------------------------

def load_win32_libs() -> tuple[Any, Any]:
    """Load real ``user32``/``shcore`` with typed prototypes (Windows only)."""
    if sys.platform != "win32":
        raise OSError("Win32InputController requires Windows; use --dry-run elsewhere")
    user32 = system_dll("user32.dll", use_last_error=True)
    user32.SendInput.argtypes = (ctypes.c_uint, ctypes.POINTER(INPUT), ctypes.c_int)
    user32.SendInput.restype = ctypes.c_uint
    user32.GetCursorPos.argtypes = (ctypes.POINTER(POINT),)
    user32.GetCursorPos.restype = ctypes.c_int
    user32.GetSystemMetrics.argtypes = (ctypes.c_int,)
    user32.GetSystemMetrics.restype = ctypes.c_int
    user32.MonitorFromPoint.argtypes = (POINT, DWORD)
    user32.MonitorFromPoint.restype = ctypes.c_void_p
    user32.FindWindowW.argtypes = (ctypes.c_wchar_p, ctypes.c_wchar_p)
    user32.FindWindowW.restype = ctypes.c_void_p
    user32.MapVirtualKeyW.argtypes = (ctypes.c_uint, ctypes.c_uint)
    user32.MapVirtualKeyW.restype = ctypes.c_uint
    if hasattr(user32, "SetProcessDpiAwarenessContext"):  # Win10 1703+
        user32.SetProcessDpiAwarenessContext.argtypes = (ctypes.c_ssize_t,)
        user32.SetProcessDpiAwarenessContext.restype = ctypes.c_int
    shcore: Any = None
    try:
        shcore = system_dll("shcore.dll", use_last_error=True)
        shcore.GetDpiForMonitor.argtypes = (
            ctypes.c_void_p, ctypes.c_int, ctypes.POINTER(ctypes.c_uint),
            ctypes.POINTER(ctypes.c_uint),
        )
        shcore.GetDpiForMonitor.restype = ctypes.c_long
    except OSError:
        log.warning("shcore.dll unavailable; DPI scale will fall back to 1.0")
    return user32, shcore


_dpi_initialized = False


def init_dpi_awareness(user32: Any) -> bool:
    """Set Per-Monitor DPI Awareness V2 once per process. Returns success."""
    global _dpi_initialized
    if _dpi_initialized:
        return True
    _dpi_initialized = True
    fn = getattr(user32, "SetProcessDpiAwarenessContext", None)
    if fn is None:
        log.warning("SetProcessDpiAwarenessContext unavailable (Windows < 10 1703)")
        return False
    if not fn(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2):
        # Usually ERROR_ACCESS_DENIED: awareness already set (manifest/earlier call).
        log.debug("SetProcessDpiAwarenessContext(-4) failed; awareness already set?")
        return False
    return True


def _last_error() -> int:
    get = getattr(ctypes, "get_last_error", None)
    return get() if get else 0


def set_magnifier_level(percent: int) -> None:
    """The level the Windows Magnifier opens at. It reads this only when it starts."""
    winreg = _winreg()
    with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, MAGNIFIER_KEY, 0, winreg.KEY_SET_VALUE) as key:
        winreg.SetValueEx(key, "Magnification", 0, winreg.REG_DWORD, percent)
    # Newer Windows 11 builds remember a level for each monitor and open at that one.
    access = winreg.KEY_QUERY_VALUE | winreg.KEY_SET_VALUE
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, MAGNIFIER_KEY + r"\PerMonitorZoom", 0, access) as key:
            names = [winreg.EnumValue(key, i)[0] for i in range(winreg.QueryInfoKey(key)[1])]
            for name in names:
                if not name.endswith("_Previous"):
                    winreg.SetValueEx(key, name, 0, winreg.REG_DWORD, percent)
    except FileNotFoundError:
        pass  # older Windows: one level for all


# ---- controller ------------------------------------------------------------

class Win32InputController:
    """``InputBackend`` that injects real mouse input with ``SendInput``."""

    def __init__(self, mouse_mode: str = "absolute_delta", *, user32: Any = None,
                 shcore: Any = None, init_dpi: bool = True) -> None:
        if mouse_mode not in MOUSE_MODES:
            raise ValueError(f"mouse_mode must be one of {MOUSE_MODES}")
        if user32 is None:
            user32, shcore = load_win32_libs()
        self.user32 = user32
        self.shcore = shcore
        self.mouse_mode = mouse_mode
        self.held_buttons: set[str] = set()
        self._stuck_vks: list[int] = []  # keys whose release Windows refused
        self._refused = 0  # SendInput refusals since the last log line
        self._next_refused_log = 0.0
        self._wheel_rem = [0.0, 0.0]  # sub-WHEEL_DELTA remainder: [horizontal, vertical]
        self._lock: Rect | None = None  # cursor lock (display rect), cached: no per-move query
        if init_dpi:
            init_dpi_awareness(user32)

    def _send_count(self, inputs: Sequence[INPUT]) -> int:
        """One ``SendInput`` call; returns how many events Windows accepted."""
        n = len(inputs)
        if n == 0:
            return 0
        arr = (INPUT * n)(*inputs)
        sent = int(self.user32.SendInput(n, arr, ctypes.sizeof(INPUT)))
        if sent != n:
            # 0 typically means UIPI blocked injection into an elevated window.
            error = _last_error()
            self._refused += 1
            now = time.monotonic()
            if now >= self._next_refused_log:  # a blocked drag would log ~100 lines/s
                log.warning("SendInput refused %d call(s); last one injected %d/%d events (error %d)",
                            self._refused, sent, n, error)
                self._refused, self._next_refused_log = 0, now + REFUSED_LOG_EVERY_S
        return sent

    def _send(self, inputs: Sequence[INPUT]) -> bool:
        return self._send_count(inputs) == len(inputs)

    def _scan_code(self, vk: int) -> int:
        """Hardware scan code for ``vk`` (informational for apps reading lParam)."""
        fn = getattr(self.user32, "MapVirtualKeyW", None)
        return int(fn(vk, MAPVK_VK_TO_VSC)) & 0xFFFF if fn is not None else 0

    def _vk_input(self, vk: int, up: bool) -> INPUT:
        return keybd_input(vk, self._scan_code(vk), key_flags(vk, up))

    def _virtual_desktop(self) -> tuple[int, int, int, int]:
        m = self.user32.GetSystemMetrics
        return (m(SM_XVIRTUALSCREEN), m(SM_YVIRTUALSCREEN),
                m(SM_CXVIRTUALSCREEN), m(SM_CYVIRTUALSCREEN))

    def _cursor_pos(self) -> POINT | None:
        pt = POINT()
        if not self.user32.GetCursorPos(ctypes.pointer(pt)):
            return None
        return pt

    def cursor_position(self) -> tuple[int, int] | None:
        pt = self._cursor_pos()
        return None if pt is None else (int(pt.x), int(pt.y))

    # -- mouse ---------------------------------------------------------------

    def move_cursor_pixels(self, dx_px: int, dy_px: int) -> None:
        dx_px, dy_px = int(dx_px), int(dy_px)
        if dx_px == 0 and dy_px == 0:
            return
        if self._lock is not None:
            self._move_locked(dx_px, dy_px, self._lock)
            return
        if self.mouse_mode == "relative_raw":
            self._send([mouse_input(MOUSEEVENTF_MOVE, dx_px, dy_px)])
            return
        pt = self._cursor_pos()
        if pt is None:  # e.g. secure desktop / workstation locked
            log.debug("GetCursorPos failed; dropping move")
            return
        self._move_absolute(pt.x + dx_px, pt.y + dy_px)

    def _move_absolute(self, x: int, y: int) -> bool:
        """One absolute move to virtual-desktop pixel ``(x, y)`` (pixel-centre normalized)."""
        v_left, v_top, v_width, v_height = self._virtual_desktop()
        if v_width <= 0 or v_height <= 0:
            log.debug("virtual desktop has no area; dropping move")
            return False
        nx, ny = normalize_absolute(x, y, v_left, v_top, v_width, v_height)
        return self._send([mouse_input(ABSOLUTE_MOVE_FLAGS, nx, ny)])

    def _move_locked(self, dx_px: int, dy_px: int, lock: Rect) -> None:
        """Software clamp (not ``ClipCursor``: the desk mouse stays free, nothing leaks).

        Always absolute, also in ``relative_raw`` mode, so the edge is exact. A cursor
        that the desk mouse moved off the display comes back on the first phone move.
        """
        pt = self._cursor_pos()
        if pt is None:
            log.debug("GetCursorPos failed; dropping move")
            return
        x, y = clamp_point(pt.x + dx_px, pt.y + dy_px, lock)
        if (x, y) != (pt.x, pt.y):
            self._move_absolute(x, y)

    def warp_cursor(self, x: int, y: int) -> bool:
        """Jump to a pixel (display centre) through the same absolute ``SendInput`` path."""
        return self._move_absolute(int(x), int(y))

    def set_cursor_lock(self, rect: Rect | None) -> None:
        self._lock = check_rect(rect)
        log.info("cursor lock %s", "off" if self._lock is None else f"on {self._lock}")

    def mouse_click(self, button: str, count: int = 1) -> None:
        check_button(button)
        check_count(count)
        down, up = BUTTON_FLAGS[button]
        sent = self._send_count([mouse_input(f) for _ in range(count) for f in (down, up)])
        if sent % 2:
            self.held_buttons.add(button)
            self._release([button], attempts=1)
        elif sent:
            self.held_buttons.discard(button)

    def mouse_button(self, button: str, action: str) -> None:
        check_button(button)
        check_action(action)
        down, up = BUTTON_FLAGS[button]
        if action == "down":
            if self._send([mouse_input(down)]):
                self.held_buttons.add(button)
        else:
            self._release([button])

    def _release(self, buttons: list[str], attempts: int = 2) -> None:
        for _ in range(attempts):
            sent = self._send_count([mouse_input(BUTTON_FLAGS[b][1]) for b in buttons])
            self.held_buttons.difference_update(buttons[:sent])
            buttons = buttons[sent:]
            if not buttons:
                return
        self.held_buttons.update(buttons)
        log.warning("Mouse release pending for %d button(s)", len(buttons))

    def release_all(self) -> None:
        self._wheel_rem = [0.0, 0.0]  # drop leftover scroll fractions with the session
        if self._lock is not None:
            self.set_cursor_lock(None)
        self._release_keys()
        if not self.held_buttons:
            return
        self._release(sorted(self.held_buttons))

    def get_dpi_scale(self) -> float:
        """DPI scale of the monitor under the cursor (1.0 = 96 DPI)."""
        pt = self._cursor_pos()
        if pt is None or self.shcore is None:
            return 1.0
        hmon = self.user32.MonitorFromPoint(pt, MONITOR_DEFAULTTONEAREST)
        dpi_x, dpi_y = ctypes.c_uint(0), ctypes.c_uint(0)
        hr = self.shcore.GetDpiForMonitor(hmon, MDT_EFFECTIVE_DPI,
                                          ctypes.pointer(dpi_x), ctypes.pointer(dpi_y))
        if hr != 0 or dpi_x.value == 0:
            return 1.0
        return dpi_x.value / BASE_DPI

    # -- keyboard --------------------------------------------------------------

    def send_text(self, text: str) -> None:
        """Type ``text`` as Unicode code units in one ``SendInput`` batch.

        Line breaks and tabs go out as real Enter/Tab key taps (apps ignore a
        Unicode ``\n``); everything else uses ``KEYEVENTF_UNICODE``.
        """
        check_text(text)
        self._release_keys()
        inputs: list[INPUT] = []
        for kind, value in text_units(text):
            if kind == "vk":
                inputs += [self._vk_input(value, False), self._vk_input(value, True)]
            else:
                inputs += [keybd_input(0, value, KEYEVENTF_UNICODE),
                           keybd_input(0, value, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)]
        self._send(inputs)

    def send_key(self, key: str, modifiers: list[str] | None = None) -> None:
        """Atomic tap: ``[mods_down..., key_down, key_up, reversed_mods_up...]``.

        The whole sequence is one ``SendInput`` array so nothing can interleave.
        If Windows accepts only a prefix, every key whose *down* got through but
        whose *up* did not is released in a follow-up batch, so a modifier can
        never stay stuck. Releases that are refused too are retried before the next
        key press and in ``release_all()``.
        """
        mods = check_key(key, modifiers)
        self._release_keys()
        if key == "plus" and mods == ("win",):
            self._prepare_magnifier()
        self._send_keys(shortcut_sequence(key, mods))

    def _prepare_magnifier(self) -> None:
        """Win+Plus only opens a closed Magnifier, at its last level: 100 % would show no zoom."""
        if self.user32.FindWindowW(MAGNIFIER_WINDOW, None):
            return  # already open: Win+Plus zooms one step closer
        try:
            set_magnifier_level(MAGNIFIER_PERCENT)
        except OSError:
            log.warning("Could not set the Magnifier level", exc_info=True)

    def _send_keys(self, seq: Sequence[tuple[int, bool]]) -> None:
        """Send ``(vk, up)`` events; release whatever a partial send left pressed."""
        sent = self._send_count([self._vk_input(vk, up) for vk, up in seq])
        if sent >= len(seq):
            return
        stuck: list[int] = []
        for vk, up in seq[:sent]:
            if up:
                stuck.remove(vk)
            else:
                stuck.append(vk)
        if stuck:
            self._release_keys(reversed(stuck))

    def _release_keys(self, vks: Iterable[int] = ()) -> None:
        """Release ``vks`` and earlier refused releases; keep what Windows refuses again."""
        pending = list(dict.fromkeys([*vks, *self._stuck_vks]))
        if pending:
            sent = self._send_count([self._vk_input(vk, True) for vk in pending])
            self._stuck_vks = pending[sent:]

    # -- wheel + media ---------------------------------------------------------

    def _take_wheel(self, axis: int, notches: float) -> int:
        """Add ``notches`` to the axis remainder; return whole WHEEL_DELTA units to emit."""
        acc = self._wheel_rem[axis] + notches * WHEEL_DELTA
        near = round(acc)
        whole = near if abs(acc - near) < 1e-6 else int(acc)  # absorb float error (0.05*120)
        whole = max(-_MAX_WHEEL_DATA, min(_MAX_WHEEL_DATA, whole))
        self._wheel_rem[axis] = acc - whole
        return whole

    def scroll(self, dx: float, dy: float) -> None:
        """Wheel notches (``1.0`` = 120). ``dy > 0`` up, ``dx > 0`` right.

        Fractions below one ``WHEEL_DELTA`` accumulate until they add up to a
        whole unit, so slow drags still scroll smoothly. Negative values are
        packed as unsigned two's-complement DWORDs by ``mouse_input``.
        """
        check_scroll(dx, dy)
        events: list[INPUT] = []
        h = self._take_wheel(0, dx)
        v = self._take_wheel(1, dy)
        if v:
            events.append(mouse_input(MOUSEEVENTF_WHEEL, data=v))
        if h:
            events.append(mouse_input(MOUSEEVENTF_HWHEEL, data=h))
        self._send(events)

    def media_action(self, action: str) -> None:
        check_media_action(action)
        vk = MEDIA_VK[action]
        self._release_keys()
        self._send_keys([(vk, False), (vk, True)])
