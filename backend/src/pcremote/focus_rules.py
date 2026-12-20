"""Pure focus rules: is the focused element a text field, and should the phone keyboard pop up?

``is_text_input`` answers "can the user type here?". ``popup_intent`` answers the
M5.1 question "did the user *mean* to type here?": web pages move focus by script
(e.g. the ChatGPT sidebar button focuses the prompt box), so in ``smart`` mode the
phone keyboard opens (``"open"``) only on a causal hint:

1. the trigger was a click and the click point lies inside the focused element's
   UI Automation ``BoundingRectangle``;
2. the trigger was a browser-chrome shortcut sent by PcRemote (``Ctrl+T``,
   ``Ctrl+L``, ``Alt+D``, ``F6``) and focus landed in an editable control;
3. the user clicked and focus is in a native (non-browser) ``Edit`` control.

Every other editable focus change is only a ``"hint"`` (the phone shows a badge).
"""
from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass

from .protocol import FOCUS_INTENT_HINT, FOCUS_INTENT_OPEN, KEYBOARD_POPUP_MODES

# UI Automation control type ids (UIAutomationClient.h)
UIA_COMBOBOX = 50003
UIA_EDIT = 50004
UIA_DOCUMENT = 50030

# UIA FrameworkId of web content: Chromium (Chrome, Edge, Brave, Electron apps) and Firefox.
BROWSER_FRAMEWORKS = frozenset({"Chrome", "Gecko"})

# A click this close (physical pixels) outside the field still counts as "into" it:
# web search boxes often have padding/icons around the real <input>.
CLICK_SLOP_PX = 12

TRIGGER_CLICK = "click"
TRIGGER_SHORTCUT = "shortcut"
TRIGGER_KEY = "key"

# (key, modifiers) that move focus into the browser's address bar.
POPUP_SHORTCUTS: frozenset[tuple[str, frozenset[str]]] = frozenset({
    ("t", frozenset({"ctrl"})),
    ("l", frozenset({"ctrl"})),
    ("d", frozenset({"alt"})),
    ("f6", frozenset()),
})

Rect = tuple[int, int, int, int]  # left, top, right, bottom (physical screen pixels)
Point = tuple[int, int]


@dataclass(frozen=True)
class FocusInfo:
    """What the probe saw. ``control_type`` is None when UI Automation gave nothing.

    ``rect`` and ``framework_id`` are only read for ``detailed`` queries (a click
    in ``smart`` mode); None means "not read" or "not available".
    """

    control_type: int | None = None
    is_enabled: bool = True
    value_pattern: bool = False
    value_read_only: bool = True
    has_caret: bool = False
    rect: Rect | None = None
    framework_id: str | None = None


@dataclass(frozen=True)
class Trigger:
    """The phone input that started a focus check.

    ``smart`` is False in ``manual`` mode: every text field is only a hint, so no
    rectangle/framework queries are needed.
    """

    kind: str = TRIGGER_KEY
    point: Point | None = None
    smart: bool = True

    @property
    def causal(self) -> bool:
        """Click or shortcut: the user may have meant to start typing."""
        return self.kind != TRIGGER_KEY

    @property
    def needs_detail(self) -> bool:
        return self.smart and self.kind == TRIGGER_CLICK


def is_text_input(info: FocusInfo) -> bool:
    """True when the focused element accepts typed text."""
    if not info.is_enabled:
        return False
    ct = info.control_type
    if ct == UIA_EDIT:
        # Plain edit boxes, browser <input>/<textarea>, address bars. A read-only
        # one (e.g. a log viewer) reports ValuePattern.IsReadOnly = true.
        return not (info.value_pattern and info.value_read_only)
    if ct in (UIA_DOCUMENT, UIA_COMBOBOX):
        # Web pages are Documents too, but read-only; search boxes such as
        # Google's are role=combobox with a writable value.
        if info.value_pattern:
            return not info.value_read_only
        return info.has_caret  # e.g. Word: no ValuePattern, but a blinking caret
    # Unknown/other element (or UI Automation unavailable): a system caret in
    # the foreground window is the classic Win32 "text is being edited" signal.
    return info.has_caret


def is_popup_shortcut(key: str, modifiers: Iterable[str]) -> bool:
    return (key, frozenset(modifiers)) in POPUP_SHORTCUTS


def rect_contains(rect: Rect, point: Point, slop: int = CLICK_SLOP_PX) -> bool:
    left, top, right, bottom = rect
    if right <= left or bottom <= top:  # empty/offscreen element
        return False
    x, y = point
    return left - slop <= x < right + slop and top - slop <= y < bottom + slop


def popup_intent(info: FocusInfo, trigger: Trigger) -> str:
    """For a focused text field: ``"open"`` (pop the phone keyboard up) or ``"hint"``."""
    if not trigger.smart or not trigger.causal:
        return FOCUS_INTENT_HINT
    if trigger.kind == TRIGGER_SHORTCUT:
        return FOCUS_INTENT_OPEN  # rule 2
    if info.control_type is None:
        # UI Automation gave nothing (caret-only legacy app): nothing to check against,
        # and such apps don't move focus by script. Trust the click.
        return FOCUS_INTENT_OPEN
    if info.rect is not None and trigger.point is not None and rect_contains(info.rect, trigger.point):
        return FOCUS_INTENT_OPEN  # rule 1
    if (info.control_type == UIA_EDIT and info.framework_id
            and info.framework_id not in BROWSER_FRAMEWORKS):
        return FOCUS_INTENT_OPEN  # rule 3: native edit box (Notepad, Explorer, dialogs)
    return FOCUS_INTENT_HINT


_MODE_RANK = {mode: i for i, mode in enumerate(KEYBOARD_POPUP_MODES)}


def effective_popup_mode(pc_mode: str, client_mode: str | None) -> str:
    """The stricter of the PC's setting and the phone's (phone unset = PC's)."""
    if client_mode is None:
        return pc_mode
    return min(pc_mode, client_mode, key=_MODE_RANK.__getitem__)
