"""M5.1 smart keyboard rules: popup intent from (focused element, trigger), pure functions."""
from __future__ import annotations

import pytest

from pcremote.focus_rules import (
    CLICK_SLOP_PX,
    UIA_DOCUMENT,
    UIA_EDIT,
    FocusInfo,
    Trigger,
    effective_popup_mode,
    is_popup_shortcut,
    popup_intent,
    rect_contains,
)

FIELD = (100, 200, 500, 240)  # left, top, right, bottom


def web(ct: int = UIA_EDIT, rect: tuple[int, int, int, int] | None = FIELD) -> FocusInfo:
    return FocusInfo(ct, value_pattern=True, value_read_only=False, rect=rect, framework_id="Chrome")


def click(x: int, y: int, smart: bool = True) -> Trigger:
    return Trigger("click", (x, y), smart)


SHORTCUT, KEY = Trigger("shortcut"), Trigger("key")
NATIVE_EDIT = FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=False,
                        rect=FIELD, framework_id="Win32")


@pytest.mark.parametrize("info,trigger,intent", [
    # rule 1: the click landed in the focused field (Google/YouTube search, web <input>)
    (web(), click(300, 220), "open"),
    (web(UIA_DOCUMENT), click(300, 220), "open"),             # contenteditable / Word page
    (web(), click(100 - CLICK_SLOP_PX, 220), "open"),         # padding just left of the input
    # ChatGPT sidebar hamburger (top-left) -> page script focuses the prompt box
    (web(), click(20, 20), "hint"),
    (web(), click(100 - CLICK_SLOP_PX - 1, 220), "hint"),
    (web(rect=None), click(300, 220), "hint"),                # rectangle unreadable: be careful
    (web(), Trigger("click", None), "hint"),                  # cursor position unknown
    (web(rect=(0, 0, 0, 0)), click(0, 0), "hint"),             # empty/offscreen element
    # rule 2: Ctrl+T / Ctrl+L / Alt+D / F6 from the phone -> address bar
    (web(), SHORTCUT, "open"),
    # rule 3: native edit box (Notepad, Explorer, dialogs), even if the click was elsewhere
    (NATIVE_EDIT, click(20, 20), "open"),
    (FocusInfo(UIA_EDIT, framework_id="WPF"), click(20, 20), "open"),
    (FocusInfo(UIA_DOCUMENT, has_caret=True, rect=FIELD, framework_id="Win32"), click(20, 20), "hint"),
    (FocusInfo(UIA_EDIT, rect=FIELD, framework_id="Gecko"), click(20, 20), "hint"),  # Firefox page
    (FocusInfo(UIA_EDIT), click(20, 20), "hint"),             # framework unknown: not "native"
    # UI Automation gave nothing (caret-only legacy app): trust the click
    (FocusInfo(None, has_caret=True), click(20, 20), "open"),
    # plain keys (Tab, Enter, arrows) and page autofocus never open the keyboard
    (web(), KEY, "hint"),
    (NATIVE_EDIT, KEY, "hint"),
    # manual mode: everything is a badge
    (web(), click(300, 220, smart=False), "hint"),
    (web(), Trigger("shortcut", smart=False), "hint"),
])
def test_popup_intent(info: FocusInfo, trigger: Trigger, intent: str) -> None:
    assert popup_intent(info, trigger) == intent


@pytest.mark.parametrize("key,mods,expected", [
    ("t", ["ctrl"], True), ("l", ["ctrl"], True), ("d", ["alt"], True), ("f6", [], True),
    ("t", [], False), ("t", ["ctrl", "shift"], False),  # Ctrl+Shift+T reopens a tab
    ("w", ["ctrl"], False), ("l", ["alt"], False), ("enter", [], False),
])
def test_popup_shortcuts(key: str, mods: list[str], expected: bool) -> None:
    assert is_popup_shortcut(key, mods) is expected


def test_rect_contains_edges() -> None:
    assert rect_contains(FIELD, (100, 200), slop=0)
    assert not rect_contains(FIELD, (500, 220), slop=0)  # right/bottom are exclusive
    assert rect_contains(FIELD, (504, 220), slop=5)


def test_trigger_detail_only_for_smart_clicks() -> None:
    assert click(1, 1).needs_detail
    assert not click(1, 1, smart=False).needs_detail
    assert not SHORTCUT.needs_detail and not KEY.needs_detail
    assert click(1, 1).causal and SHORTCUT.causal and not KEY.causal


@pytest.mark.parametrize("pc,phone,effective", [
    ("smart", None, "smart"), ("manual", None, "manual"), ("disabled", None, "disabled"),
    ("smart", "manual", "manual"), ("smart", "disabled", "disabled"),
    ("manual", "smart", "manual"), ("disabled", "smart", "disabled"),
])
def test_effective_mode_is_the_stricter(pc: str, phone: str | None, effective: str) -> None:
    assert effective_popup_mode(pc, phone) == effective
