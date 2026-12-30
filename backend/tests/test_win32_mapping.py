"""M2.2/M2.4: Win32 mouse + keyboard mapping tests with a fake user32 (no real input)."""
from __future__ import annotations

import ctypes
import logging
import sys
from types import SimpleNamespace
from typing import Any

import pytest

from pcremote import win32_input as w
from pcremote import win32_keys as k
from pcremote.input_backend import InputBackend, LoggingMockInputController
from pcremote.protocol import KEYS, MODIFIERS

IS_64 = ctypes.sizeof(ctypes.c_void_p) == 8


class FakeUser32:
    """Stands in for user32.dll; records every SendInput batch."""

    def __init__(self, cursor: tuple[int, int] = (100, 100),
                 desktop: tuple[int, int, int, int] = (0, 0, 1920, 1080)) -> None:
        self.cursor = cursor
        self.cursor_ok = True
        self.metrics = dict(zip(
            (w.SM_XVIRTUALSCREEN, w.SM_YVIRTUALSCREEN,
             w.SM_CXVIRTUALSCREEN, w.SM_CYVIRTUALSCREEN), desktop))
        self.batches: list[list[tuple[int, int, int, int, int]]] = []
        self.cb_sizes: list[int] = []
        self.dpi_calls: list[int] = []
        self.cursor_calls = 0
        self.fail_send = False
        self.send_limit: int | None = None  # accept only a prefix of the next batch
        self.key_batches: list[list[tuple[int, int, int, int]]] = []
        self.windows: set[str] = set()

    def FindWindowW(self, class_name: str, _title: None) -> int | None:
        return 1 if class_name in self.windows else None

    def SendInput(self, n: int, arr: Any, cb: int) -> int:
        self.cb_sizes.append(cb)
        self.batches.append([
            (arr[i].type, arr[i].mi.dx, arr[i].mi.dy, arr[i].mi.mouseData, arr[i].mi.dwFlags)
            for i in range(n)
        ])
        self.key_batches.append([
            (arr[i].type, arr[i].ki.wVk, arr[i].ki.wScan, arr[i].ki.dwFlags) for i in range(n)
        ])
        if self.fail_send:
            return 0
        if self.send_limit is not None:
            limit, self.send_limit = self.send_limit, None
            return min(n, limit)
        return n

    def MapVirtualKeyW(self, code: int, map_type: int) -> int:
        assert map_type == w.MAPVK_VK_TO_VSC
        return 0x100 + code  # fake but distinct per VK

    def GetCursorPos(self, ptr: Any) -> int:
        self.cursor_calls += 1
        if not self.cursor_ok:
            return 0
        ptr.contents.x, ptr.contents.y = self.cursor
        return 1

    def GetSystemMetrics(self, idx: int) -> int:
        return self.metrics[idx]

    def SetProcessDpiAwarenessContext(self, ctx: int) -> int:
        self.dpi_calls.append(ctx)
        return 1

    def MonitorFromPoint(self, pt: Any, flags: int) -> int:
        assert flags == w.MONITOR_DEFAULTTONEAREST
        return 0xABC


class FakeShcore:
    def __init__(self, dpi: int) -> None:
        self.dpi = dpi

    def GetDpiForMonitor(self, hmon: int, kind: int, px: Any, py: Any) -> int:
        assert hmon == 0xABC and kind == w.MDT_EFFECTIVE_DPI
        px.contents.value = py.contents.value = self.dpi
        return 0


@pytest.fixture(autouse=True)
def reset_dpi_flag(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(w, "_dpi_initialized", False)


def make(mode: str = "absolute_delta", **kw: Any) -> tuple[w.Win32InputController, FakeUser32]:
    u = FakeUser32(**kw)
    return w.Win32InputController(mode, user32=u, shcore=None), u


def flags(u: FakeUser32) -> list[list[int]]:
    return [[ev[4] for ev in batch] for batch in u.batches]


# ---- struct layout -----------------------------------------------------------

def test_struct_sizes_match_win32_abi() -> None:
    assert ctypes.sizeof(w.INPUT) == (40 if IS_64 else 28)
    assert ctypes.sizeof(w.MOUSEINPUT) == (32 if IS_64 else 24)
    assert ctypes.sizeof(w.KEYBDINPUT) == (24 if IS_64 else 16)
    assert ctypes.sizeof(w.HARDWAREINPUT) == 8
    assert ctypes.sizeof(w.POINT) == 8
    assert w.INPUT.u.offset == (8 if IS_64 else 4)
    assert w.MOUSEINPUT.dwExtraInfo.offset == (24 if IS_64 else 20)


def test_send_input_passes_cbsize_and_verifies_count(caplog: pytest.LogCaptureFixture) -> None:
    c, u = make()
    c.mouse_click("left")
    assert u.cb_sizes == [ctypes.sizeof(w.INPUT)]
    u.fail_send = True
    with caplog.at_level(logging.WARNING, logger="pcremote.win32"):
        assert c._send([w.mouse_input(w.MOUSEEVENTF_LEFTUP)]) is False
    assert "0/1" in caplog.text


# ---- DPI awareness -----------------------------------------------------------

def test_dpi_awareness_set_once_per_process() -> None:
    _, u = make()
    w.Win32InputController(user32=u)
    assert u.dpi_calls == [-4]


def test_dpi_awareness_skippable_and_missing_api_tolerated() -> None:
    u = FakeUser32()
    w.Win32InputController(user32=u, init_dpi=False)
    assert u.dpi_calls == []
    assert w.init_dpi_awareness(object()) is False  # no such function -> no crash


def test_get_dpi_scale_uses_monitor_under_cursor() -> None:
    u = FakeUser32()
    assert w.Win32InputController(user32=u, shcore=FakeShcore(144)).get_dpi_scale() == 1.5
    assert w.Win32InputController(user32=u, shcore=FakeShcore(192)).get_dpi_scale() == 2.0
    assert w.Win32InputController(user32=u, shcore=None).get_dpi_scale() == 1.0
    u.cursor_ok = False
    assert w.Win32InputController(user32=u, shcore=FakeShcore(144)).get_dpi_scale() == 1.0


# ---- absolute_delta normalization ---------------------------------------------

def test_absolute_delta_single_monitor() -> None:
    c, u = make(cursor=(100, 100))
    c.move_cursor_pixels(10, -5)
    assert u.batches == [[(w.INPUT_MOUSE, 3771, 5795, 0, w.ABSOLUTE_MOVE_FLAGS)]]
    assert w.ABSOLUTE_MOVE_FLAGS == 0x0001 | 0x8000 | 0x4000


def test_absolute_delta_negative_secondary_monitor() -> None:
    # Secondary monitor left of primary: virtual desktop spans x in [-1920, 1919].
    c, u = make(cursor=(-1000, 500), desktop=(-1920, 0, 3840, 1080))
    c.move_cursor_pixels(-20, 0)
    (_, nx, ny, _, f), = u.batches[0]
    assert (nx, ny) == ((900 * 65536 + 32768) // 3840, (500 * 65536 + 32768) // 1080)
    assert (nx, ny) == (15368, 30371)
    assert f == w.ABSOLUTE_MOVE_FLAGS


def test_absolute_delta_clamps_to_virtual_desktop() -> None:
    c, u = make(cursor=(-1915, 10), desktop=(-1920, 0, 3840, 1080))
    c.move_cursor_pixels(-500, -500)
    assert u.batches[-1][0][1:3] == (8, 30)  # pixel (-1920, 0) center
    u.cursor = (1915, 1075)
    c.move_cursor_pixels(500, 500)
    assert u.batches[-1][0][1:3] == (65527, 65505)  # pixel (1919, 1079) center


@pytest.mark.parametrize("v_left,v_width", [(0, 1920), (-1920, 3840), (-2560, 4480), (0, 1366)])
def test_normalized_pixel_center_maps_back_to_same_pixel(v_left: int, v_width: int) -> None:
    # Windows maps an absolute coordinate back with floor(norm * width / 65536).
    for x in range(v_left, v_left + v_width):
        nx, _ = w.normalize_absolute(x, 0, v_left, 0, v_width, 1080)
        assert 0 <= nx <= 65535
        assert v_left + (nx * v_width) // 65536 == x


def test_zero_move_and_cursor_failure_send_nothing() -> None:
    c, u = make()
    c.move_cursor_pixels(0, 0)
    assert u.batches == [] and u.cursor_calls == 0
    u.cursor_ok = False
    c.move_cursor_pixels(5, 5)
    assert u.batches == []


def test_relative_raw_mode_sends_plain_relative_move() -> None:
    c, u = make("relative_raw")
    c.move_cursor_pixels(-7, 12)
    assert u.batches == [[(w.INPUT_MOUSE, -7, 12, 0, w.MOUSEEVENTF_MOVE)]]
    assert u.cursor_calls == 0


def test_invalid_mouse_mode_rejected() -> None:
    with pytest.raises(ValueError):
        w.Win32InputController("warp", user32=FakeUser32())


# ---- clicks ------------------------------------------------------------------

@pytest.mark.parametrize("button,down,up", [
    ("left", 0x0002, 0x0004), ("right", 0x0008, 0x0010), ("middle", 0x0020, 0x0040)])
def test_single_click_flag_sequence(button: str, down: int, up: int) -> None:
    c, u = make()
    c.mouse_click(button)
    assert flags(u) == [[down, up]]
    assert all(ev[0] == w.INPUT_MOUSE and ev[1:4] == (0, 0, 0) for ev in u.batches[0])


def test_double_click_is_one_atomic_batch() -> None:
    c, u = make()
    c.mouse_click("left", 2)
    assert flags(u) == [[0x0002, 0x0004, 0x0002, 0x0004]]


@pytest.mark.parametrize("call", [
    lambda c: c.mouse_click("x1"), lambda c: c.mouse_click("left", 3),
    lambda c: c.mouse_button("left", "press"), lambda c: c.mouse_button("back", "down")])
def test_invalid_button_args_raise_without_sending(call: Any) -> None:
    c, u = make()
    with pytest.raises(ValueError):
        call(c)
    assert u.batches == []


# ---- drag state & release_all ---------------------------------------------------

def test_drag_down_up_tracking() -> None:
    c, u = make()
    c.mouse_button("left", "down")
    assert c.held_buttons == {"left"}
    c.move_cursor_pixels(3, 3)
    c.mouse_button("left", "up")
    assert c.held_buttons == set()
    assert flags(u) == [[0x0002], [w.ABSOLUTE_MOVE_FLAGS], [0x0004]]


def test_release_all_only_releases_held_and_is_idempotent() -> None:
    c, u = make()
    c.release_all()
    assert u.batches == []  # nothing held -> no SendInput at all
    c.mouse_button("left", "down")
    c.mouse_button("middle", "down")
    c.mouse_button("middle", "up")
    c.mouse_button("right", "down")
    u.batches.clear()
    c.release_all()
    assert flags(u) == [[0x0004, 0x0010]]  # left + right up, one batch, no middle
    assert c.held_buttons == set()
    c.release_all()
    assert len(u.batches) == 1


def test_click_while_held_clears_held_state() -> None:
    c, u = make()
    c.mouse_button("left", "down")
    c.mouse_click("left")
    assert c.held_buttons == set()
    u.batches.clear()
    c.release_all()
    assert u.batches == []


def test_failed_down_is_not_tracked() -> None:
    c, u = make()
    u.fail_send = True
    c.mouse_button("left", "down")
    assert c.held_buttons == set()


# ---- platform guard & mock backend ------------------------------------------------

@pytest.mark.skipif(sys.platform == "win32", reason="non-Windows guard only")
def test_real_controller_refuses_non_windows() -> None:
    with pytest.raises(OSError):
        w.Win32InputController()


def test_controllers_satisfy_input_backend_protocol() -> None:
    assert isinstance(LoggingMockInputController(), InputBackend)
    assert isinstance(make()[0], InputBackend)


def test_mock_records_events_and_releases_only_held() -> None:
    m = LoggingMockInputController(dpi_scale=1.5)
    m.move_cursor_pixels(4, -2)
    m.mouse_click("right", 2)
    m.mouse_button("left", "down")
    m.mouse_button("middle", "down")
    m.mouse_button("middle", "up")
    assert m.held_buttons == {"left"}
    m.release_all()
    m.release_all()
    assert m.events == [
        ("move", 4, -2), ("click", "right", 2),
        ("mouse_button", "left", "down"), ("mouse_button", "middle", "down"),
        ("mouse_button", "middle", "up"), ("mouse_button", "left", "up"),
    ]
    assert m.held_buttons == set() and m.get_dpi_scale() == 1.5
    with pytest.raises(ValueError):
        m.mouse_button("left", "hold")


# ---- M2.4 keyboard: Unicode text ------------------------------------------------

U, UP = k.KEYEVENTF_UNICODE, k.KEYEVENTF_KEYUP
EXT = k.KEYEVENTF_EXTENDEDKEY


def unicode_events(*units: int) -> list[tuple[int, int, int, int]]:
    out = []
    for unit in units:
        out += [(w.INPUT_KEYBOARD, 0, unit, U), (w.INPUT_KEYBOARD, 0, unit, U | UP)]
    return out


def vk(code: int, up: bool = False, ext: bool = False) -> tuple[int, int, int, int]:
    return (w.INPUT_KEYBOARD, code, 0x100 + code, (EXT if ext else 0) | (UP if up else 0))


@pytest.mark.parametrize("text", ["sci-fi movies 4k", "café Łódź", "日本語の映画", "Ünïcödé ß"])
def test_send_text_bmp_one_unit_per_char_single_batch(text: str) -> None:
    c, u = make()
    c.send_text(text)
    assert len(u.key_batches) == 1
    assert u.key_batches[0] == unicode_events(*(ord(ch) for ch in text))


def test_send_text_accented_latin_exact_units() -> None:
    c, u = make()
    c.send_text("café Łódź")
    units = [0x63, 0x61, 0x66, 0xE9, 0x20, 0x141, 0xF3, 0x64, 0x17A]
    assert u.key_batches == [unicode_events(*units)]


def test_send_text_emoji_surrogate_pairs() -> None:
    c, u = make()
    c.send_text("🎬🍿")
    # U+1F3AC -> D83C DFAC, U+1F37F -> D83C DF7F: high then low, each down+up.
    assert u.key_batches == [unicode_events(0xD83C, 0xDFAC, 0xD83C, 0xDF7F)]
    c.send_text("a😀b")
    assert u.key_batches[1] == unicode_events(0x61, 0xD83D, 0xDE00, 0x62)


def test_send_text_unicode_events_use_wvk_zero_and_no_scan_lookup() -> None:
    c, u = make()
    c.send_text("x€")
    for typ, wvk, _, f in u.key_batches[0]:
        assert typ == w.INPUT_KEYBOARD and wvk == 0 and f & U
        assert not f & EXT


def test_send_text_line_breaks_and_tabs_become_real_keys() -> None:
    c, u = make()
    c.send_text("a\r\nb\nc\td")
    assert u.key_batches == [
        unicode_events(0x61) + [vk(k.VK_RETURN), vk(k.VK_RETURN, up=True)]
        + unicode_events(0x62) + [vk(k.VK_RETURN), vk(k.VK_RETURN, up=True)]
        + unicode_events(0x63) + [vk(k.VK_TAB), vk(k.VK_TAB, up=True)]
        + unicode_events(0x64)
    ]


def test_send_text_empty_sends_nothing_and_rejects_non_str() -> None:
    c, u = make()
    c.send_text("")
    assert u.batches == []
    with pytest.raises(ValueError):
        c.send_text(b"bytes")  # type: ignore[arg-type]
    assert u.batches == []


def test_send_text_max_length_is_one_batch() -> None:
    c, u = make()
    c.send_text("😀" * 1024)  # protocol max: 1024 chars -> 2048 units -> 4096 events
    assert len(u.key_batches) == 1 and len(u.key_batches[0]) == 4096


# ---- M2.4 keyboard: VK mapping ---------------------------------------------------

def test_every_canonical_key_and_modifier_is_mapped() -> None:
    assert set(k.KEY_VK) == set(KEYS)
    assert set(k.MODIFIER_VK) == set(MODIFIERS)


@pytest.mark.parametrize("key,code", [
    ("enter", 0x0D), ("escape", 0x1B), ("backspace", 0x08), ("delete", 0x2E),
    ("tab", 0x09), ("space", 0x20), ("up", 0x26), ("down", 0x28), ("left", 0x25),
    ("right", 0x27), ("home", 0x24), ("end", 0x23), ("page_up", 0x21),
    ("page_down", 0x22), ("browser_back", 0xA6), ("browser_forward", 0xA7),
    ("win", 0x5B), ("plus", 0xBB), ("minus", 0xBD), ("f1", 0x70), ("f12", 0x7B),
    ("a", 0x41), ("t", 0x54), ("z", 0x5A), ("0", 0x30), ("9", 0x39),
])
def test_exact_virtual_key_codes(key: str, code: int) -> None:
    assert k.KEY_VK[key] == code


def test_modifier_virtual_key_codes() -> None:
    assert k.MODIFIER_VK == {"ctrl": 0x11, "shift": 0x10, "alt": 0x12, "win": 0x5B}


@pytest.mark.parametrize("key", [
    "up", "down", "left", "right", "home", "end", "page_up", "page_down", "delete",
    "win", "browser_back", "browser_forward"])
def test_extended_keys_carry_extendedkey_flag(key: str) -> None:
    c, u = make()
    c.send_key(key)
    code = k.KEY_VK[key]
    assert u.key_batches == [[vk(code, ext=True), vk(code, up=True, ext=True)]]


@pytest.mark.parametrize("key", ["enter", "escape", "backspace", "tab", "space", "a", "5",
                                 "f5", "plus", "minus"])
def test_non_extended_keys_have_no_extendedkey_flag(key: str) -> None:
    c, u = make()
    c.send_key(key)
    code = k.KEY_VK[key]
    assert u.key_batches == [[vk(code), vk(code, up=True)]]


# ---- M2.4 keyboard: atomic shortcuts ------------------------------------------------

def test_ctrl_t_atomic_sequence() -> None:
    c, u = make()
    c.send_key("t", ["ctrl"])
    assert u.key_batches == [[vk(0x11), vk(0x54), vk(0x54, up=True), vk(0x11, up=True)]]


@pytest.mark.parametrize("key,mods,is_open,levels", [
    ("plus", ["win"], False, [200]),  # starts the Magnifier: it must open zoomed in
    ("plus", ["win"], True, []),  # already open: one step closer, from its own level
    ("plus", ["ctrl"], False, []),  # browser zoom
    ("escape", ["win"], False, []),
])
def test_win_plus_opens_the_magnifier_at_200_percent(
        monkeypatch: pytest.MonkeyPatch, key: str, mods: list[str], is_open: bool, levels: list[int]) -> None:
    written: list[int] = []
    monkeypatch.setattr(w, "set_magnifier_level", written.append)
    c, u = make()
    if is_open:
        u.windows.add("MagUIClass")
    c.send_key(key, mods)
    assert written == levels
    assert len(u.key_batches) == 1


def test_magnifier_level_is_set_for_every_monitor(monkeypatch: pytest.MonkeyPatch) -> None:
    root = w.MAGNIFIER_KEY
    reg: dict[str, dict[str, int]] = {root: {}, root + r"\PerMonitorZoom": {"{a}": 100, "{a}_Previous": 300, "{b}": 100}}

    class Key:
        def __init__(self, _root: int, path: str, *_args: Any) -> None:
            if path not in reg:
                raise FileNotFoundError(path)
            self.values = reg[path]

        def __enter__(self) -> Key:
            return self

        def __exit__(self, *_exc: Any) -> None:
            pass

    monkeypatch.setitem(sys.modules, "winreg", SimpleNamespace(
        HKEY_CURRENT_USER=1, KEY_SET_VALUE=2, KEY_QUERY_VALUE=1, REG_DWORD=4, CreateKeyEx=Key, OpenKey=Key,
        QueryInfoKey=lambda key: (0, len(key.values), 0),
        EnumValue=lambda key, i: (list(key.values)[i], 0, 4),
        SetValueEx=lambda key, name, _res, _kind, value: key.values.update({name: value})))
    w.set_magnifier_level(200)
    assert reg == {root: {"Magnification": 200},
                   root + r"\PerMonitorZoom": {"{a}": 200, "{a}_Previous": 300, "{b}": 200}}
    del reg[root + r"\PerMonitorZoom"]  # older Windows
    w.set_magnifier_level(200)


def test_win_plus_is_sent_even_if_the_magnifier_level_cannot_be_set(monkeypatch: pytest.MonkeyPatch) -> None:
    def refuse(_percent: int) -> None:
        raise PermissionError

    monkeypatch.setattr(w, "set_magnifier_level", refuse)
    c, u = make()
    c.send_key("plus", ["win"])
    assert u.key_batches == [[vk(0x5B, ext=True), vk(0xBB), vk(0xBB, up=True), vk(0x5B, up=True, ext=True)]]


def test_ctrl_shift_t_reverse_modifier_release() -> None:
    c, u = make()
    c.send_key("t", ["ctrl", "shift"])
    assert u.key_batches == [[
        vk(0x11), vk(0x10), vk(0x54), vk(0x54, up=True), vk(0x10, up=True), vk(0x11, up=True),
    ]]


def test_alt_left_and_browser_back() -> None:
    c, u = make()
    c.send_key("left", ["alt"])
    c.send_key("browser_back")
    assert u.key_batches == [
        [vk(0x12), vk(0x25, ext=True), vk(0x25, up=True, ext=True), vk(0x12, up=True)],
        [vk(0xA6, ext=True), vk(0xA6, up=True, ext=True)],
    ]


def test_win_modifier_is_extended_lwin() -> None:
    c, u = make()
    c.send_key("d", ["win"])
    assert u.key_batches == [[vk(0x5B, ext=True), vk(0x44), vk(0x44, up=True),
                              vk(0x5B, up=True, ext=True)]]


@pytest.mark.parametrize("key,modifiers,expected", [
    # Previous app
    ("tab", ["alt"], [vk(0x12), vk(0x09), vk(0x09, up=True), vk(0x12, up=True)]),
    # Move window left / right
    ("left", ["win", "shift"], [vk(0x5B, ext=True), vk(0x10), vk(0x25, ext=True),
                                vk(0x25, up=True, ext=True), vk(0x10, up=True),
                                vk(0x5B, up=True, ext=True)]),
    ("right", ["win", "shift"], [vk(0x5B, ext=True), vk(0x10), vk(0x27, ext=True),
                                 vk(0x27, up=True, ext=True), vk(0x10, up=True),
                                 vk(0x5B, up=True, ext=True)]),
])
def test_window_recovery_shortcuts_release_in_reverse(key, modifiers, expected) -> None:
    c, u = make()
    c.send_key(key, modifiers)
    assert u.key_batches == [expected]


@pytest.mark.parametrize("key,code", [("enter", 0x0D), ("backspace", 0x08)])
def test_plain_enter_and_backspace(key: str, code: int) -> None:
    c, u = make()
    c.send_key(key, [])
    c.send_key(key)
    assert u.key_batches == [[vk(code), vk(code, up=True)]] * 2


def test_duplicate_modifiers_are_collapsed() -> None:
    c, u = make()
    c.send_key("t", ["ctrl", "ctrl"])
    assert u.key_batches == [[vk(0x11), vk(0x54), vk(0x54, up=True), vk(0x11, up=True)]]


@pytest.mark.parametrize("call", [
    lambda c: c.send_key("F5"), lambda c: c.send_key("capslock"),
    lambda c: c.send_key("t", ["meta"]), lambda c: c.send_key("t", ["Ctrl"])])
def test_invalid_key_args_raise_without_sending(call: Any) -> None:
    c, u = make()
    with pytest.raises(ValueError):
        call(c)
    assert u.batches == []


@pytest.mark.parametrize("accepted,released", [
    (1, [0x11]),              # only ctrl down got in -> release ctrl
    (2, [0x10, 0x11]),        # ctrl+shift down -> release shift then ctrl
    (3, [0x54, 0x10, 0x11]),  # T down too -> release T, shift, ctrl
    (4, [0x10, 0x11]),        # T tapped -> release shift, ctrl
    (5, [0x11]),              # shift released already -> release ctrl
])
def test_partial_send_never_leaves_modifiers_stuck(accepted: int, released: list[int]) -> None:
    c, u = make()
    u.send_limit = accepted
    c.send_key("t", ["ctrl", "shift"])
    assert len(u.key_batches) == 2
    assert u.key_batches[1] == [vk(code, up=True) for code in released]


def test_fully_blocked_send_needs_no_release() -> None:
    c, u = make()
    u.fail_send = True
    c.send_key("t", ["ctrl"])
    assert len(u.key_batches) == 1  # nothing went down, nothing to release


def test_scan_code_falls_back_to_zero_without_mapvirtualkey() -> None:
    class NoMap(FakeUser32):
        MapVirtualKeyW = None  # type: ignore[assignment]

    u = NoMap()
    c = w.Win32InputController(user32=u)
    c.send_key("a")
    assert u.key_batches == [[(w.INPUT_KEYBOARD, 0x41, 0, 0), (w.INPUT_KEYBOARD, 0x41, 0, UP)]]


def test_mock_keyboard_events_and_validation() -> None:
    m = LoggingMockInputController()
    m.send_text("café 🎬")
    m.send_key("t", ["ctrl", "shift", "ctrl"])
    m.send_key("enter")
    assert m.events == [("text", "café 🎬"), ("key", "t", ("ctrl", "shift")),
                        ("key", "enter", ())]
    for bad in (lambda: m.send_key("capslock"), lambda: m.send_key("a", ["hyper"]),
                lambda: m.send_text(123)):  # type: ignore[arg-type]
        with pytest.raises(ValueError):
            bad()
    assert len(m.events) == 3


# ---- scroll + media (M2.5) -----------------------------------------------------

def signed(v: int) -> int:
    return v - (1 << 32) if v >= 1 << 31 else v


def wheel_events(u: FakeUser32) -> list[tuple[int, int]]:
    """``(dwFlags, signed mouseData)`` of every event sent."""
    return [(ev[4], signed(ev[3])) for b in u.batches for ev in b]


@pytest.mark.parametrize("dy,expected", [(1.0, 120), (-0.25, -30), (-1.0, -120), (0.5, 60)])
def test_vertical_scroll_sign_and_units(dy: float, expected: int) -> None:
    c, u = make()
    c.scroll(0, dy)
    assert wheel_events(u) == [(w.MOUSEEVENTF_WHEEL, expected)]


@pytest.mark.parametrize("dx,expected", [(1.0, 120), (-0.25, -30)])
def test_horizontal_scroll_sign_and_units(dx: float, expected: int) -> None:
    c, u = make()
    c.scroll(dx, 0)
    assert wheel_events(u) == [(w.MOUSEEVENTF_HWHEEL, expected)]


def test_negative_wheel_data_is_unsigned_twos_complement_dword() -> None:
    c, u = make()
    c.scroll(0, -1.0)
    raw = u.batches[0][0][3]
    assert raw == 0xFFFFFF88 == (1 << 32) - 120
    assert w.mouse_input(w.MOUSEEVENTF_WHEEL, data=-120).mi.mouseData == 0xFFFFFF88


def test_both_axes_in_one_batch_and_zero_sends_nothing() -> None:
    c, u = make()
    c.scroll(1.0, -1.0)
    assert len(u.batches) == 1
    assert wheel_events(u) == [(w.MOUSEEVENTF_WHEEL, -120), (w.MOUSEEVENTF_HWHEEL, 120)]
    u.batches.clear()
    c.scroll(0, 0)
    assert u.batches == []


def test_fractional_remainder_accumulates_ten_times_005() -> None:
    c, u = make()
    for _ in range(10):
        c.scroll(0, 0.05)
    total = sum(d for _, d in wheel_events(u))
    assert total == 60  # 10 * 0.05 * 120, nothing lost


def test_sub_unit_scroll_waits_then_emits() -> None:
    c, u = make()
    for _ in range(3):
        c.scroll(0, 0.004)  # 0.48 units each
    assert wheel_events(u) == [(w.MOUSEEVENTF_WHEEL, 1)]
    assert abs(c._wheel_rem[1] - 0.44) < 1e-9


def test_negative_remainder_accumulates_toward_zero() -> None:
    c, u = make()
    for _ in range(10):
        c.scroll(-0.05, 0)
    assert sum(d for _, d in wheel_events(u)) == -60


def test_axes_accumulate_independently_and_release_all_resets() -> None:
    c, u = make()
    c.scroll(0.004, 0)
    c.scroll(0, 0.004)
    assert u.batches == []
    c.release_all()
    assert c._wheel_rem == [0.0, 0.0]


@pytest.mark.parametrize("bad", [float("nan"), float("inf"), "1", None, True])
def test_invalid_scroll_values_raise_without_sending(bad: Any) -> None:
    c, u = make()
    with pytest.raises(ValueError):
        c.scroll(0, bad)
    with pytest.raises(ValueError):
        LoggingMockInputController().scroll(bad, 0)
    assert u.batches == []


MEDIA_CODES = [("volume_up", 0xAF), ("volume_down", 0xAE), ("volume_mute", 0xAD),
               ("play_pause", 0xB3), ("next_track", 0xB0), ("prev_track", 0xB1)]


@pytest.mark.parametrize("action,code", MEDIA_CODES)
def test_media_action_vk_codes(action: str, code: int) -> None:
    c, u = make()
    c.media_action(action)
    assert u.key_batches == [[vk(code, False, True), vk(code, True, True)]]


def test_media_actions_cover_protocol_and_reject_unknown() -> None:
    from pcremote.protocol import MEDIA_ACTIONS
    assert {a for a, _ in MEDIA_CODES} == set(MEDIA_ACTIONS) == set(k.MEDIA_VK)
    c, u = make()
    for target in (c, LoggingMockInputController()):
        with pytest.raises(ValueError):
            target.media_action("eject")
    assert u.batches == []


def test_mock_scroll_and_media_record() -> None:
    m = LoggingMockInputController()
    m.scroll(0.5, -1.0)
    m.media_action("play_pause")
    assert m.events == [("scroll", 0.5, -1.0), ("media", "play_pause")]


@pytest.mark.parametrize("count,prefix", [(n, p) for n in (1, 2) for p in range(n*2 + 1)])
def test_click_partial_prefix(count: int, prefix: int) -> None:
    c, u = make()
    u.send_limit = prefix
    c.mouse_click("left", count)
    assert len(u.batches) == 1 + prefix % 2
    if prefix % 2:
        assert [x[-1] for x in u.batches[-1]] == [w.BUTTON_FLAGS["left"][1]]
    assert not c.held_buttons


def test_recover_partial_and_persistent_release() -> None:
    c, u = make()
    c.mouse_button("left", "down")
    u.send_limit = 0
    c.mouse_button("left", "up")
    assert len(u.batches) == 3 and not c.held_buttons
    u.batches.clear()
    c.mouse_button("left", "down")
    u.fail_send = True
    c.mouse_button("left", "up")
    assert len(u.batches) == 3 and c.held_buttons == {"left"}
    c.release_all()
    assert c.held_buttons == {"left"}
    u.fail_send = False
    c.mouse_button("right", "down")
    u.send_limit = 1
    c.release_all()
    assert [x[-1] for x in u.batches[-1]] == [w.BUTTON_FLAGS["right"][1]]
    assert not c.held_buttons
    n = len(u.batches)
    c.release_all()
    assert len(u.batches) == n
