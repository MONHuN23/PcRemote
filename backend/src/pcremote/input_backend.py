"""InputBackend seam + in-memory LoggingMockInputController (never touches the OS)."""
from __future__ import annotations

import logging
import math
from typing import Any, Iterable, Protocol, runtime_checkable

from .display_backend import Rect, clamp_point
from .protocol import KEYS, MEDIA_ACTIONS, MODIFIERS

log = logging.getLogger("pcremote.input")

BUTTONS = frozenset({"left", "right", "middle"})
BUTTON_ACTIONS = frozenset({"down", "up"})
CLICK_COUNTS = frozenset({1, 2})


def check_button(button: str) -> None:
    if button not in BUTTONS:
        raise ValueError(f"unknown mouse button: {button!r}")


def check_action(action: str) -> None:
    if action not in BUTTON_ACTIONS:
        raise ValueError(f"unknown mouse button action: {action!r}")


def check_count(count: int) -> None:
    if count not in CLICK_COUNTS:
        raise ValueError(f"click count must be 1 or 2, got {count!r}")


def check_text(text: str) -> None:
    if not isinstance(text, str):
        raise ValueError(f"text must be a str, got {type(text).__name__}")


def check_scroll(dx: float, dy: float) -> None:
    for name, v in (("dx", dx), ("dy", dy)):
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v):
            raise ValueError(f"scroll {name} must be a finite number, got {v!r}")


def check_media_action(action: str) -> None:
    if action not in MEDIA_ACTIONS:
        raise ValueError(f"unknown media action: {action!r}")


def check_rect(rect: Rect | None) -> Rect | None:
    """Validate a cursor-lock rectangle (left, top, right, bottom; right/bottom exclusive)."""
    if rect is None:
        return None
    left, top, right, bottom = (int(v) for v in rect)
    if right <= left or bottom <= top:
        raise ValueError(f"cursor lock rect has no area: {rect!r}")
    return (left, top, right, bottom)


def check_key(key: str, modifiers: Iterable[str] | None) -> tuple[str, ...]:
    """Validate a canonical key + modifiers; return modifiers de-duplicated in order."""
    if key not in KEYS:
        raise ValueError(f"unknown key: {key!r}")
    mods: list[str] = []
    for m in modifiers or ():
        if m not in MODIFIERS:
            raise ValueError(f"unknown modifier: {m!r}")
        if m not in mods:
            mods.append(m)
    return tuple(mods)


@runtime_checkable
class InputBackend(Protocol):
    """Everything the server needs from the OS input layer."""

    def move_cursor_pixels(self, dx_px: int, dy_px: int) -> None: ...

    def mouse_click(self, button: str, count: int = 1) -> None: ...

    def mouse_button(self, button: str, action: str) -> None: ...

    def scroll(self, dx: float, dy: float) -> None: ...

    def send_text(self, text: str) -> None: ...

    def send_key(self, key: str, modifiers: list[str] | None = None) -> None: ...

    def media_action(self, action: str) -> None: ...

    def warp_cursor(self, x: int, y: int) -> bool:
        """Return whether the system accepted the absolute move to pixel ``(x, y)``."""
        ...

    def set_cursor_lock(self, rect: Rect | None) -> None:
        """Keep every ``move_cursor_pixels`` inside ``rect`` (None = unlocked)."""
        ...

    def release_all(self) -> None:
        """Release every mouse button currently held down (and only those) + the cursor lock."""
        ...

    def get_dpi_scale(self) -> float: ...

    def cursor_position(self) -> tuple[int, int] | None:
        """Cursor position in physical screen pixels (None if unknown)."""
        ...


class LoggingMockInputController:
    """Records every operation as a tuple in ``events``; tracks ``held_buttons``.

    Used by pytest and ``python -m pcremote --dry-run``. Validation mirrors the
    Win32 controller so tests catch the same misuse (bad button/action/count,
    unknown key/modifier, non-str text all raise ``ValueError``).
    """

    def __init__(self, dpi_scale: float = 1.0) -> None:
        self.events: list[tuple[Any, ...]] = []
        self.held_buttons: set[str] = set()
        self.dpi_scale = dpi_scale
        self.cursor: tuple[int, int] | None = None  # what cursor_position() reports
        self.lock: Rect | None = None

    def _record(self, *event: Any) -> None:
        self.events.append(event)
        log.debug("mock input: %r", event[:1] if event[0] == "text" else event)

    def move_cursor_pixels(self, dx_px: int, dy_px: int) -> None:
        self._record("move", int(dx_px), int(dy_px))
        if self.cursor is not None:  # follow the moves once a position is known
            x, y = self.cursor[0] + int(dx_px), self.cursor[1] + int(dy_px)
            self.cursor = clamp_point(x, y, self.lock) if self.lock is not None else (x, y)

    def warp_cursor(self, x: int, y: int) -> bool:
        self._record("warp", int(x), int(y))
        self.cursor = (int(x), int(y))
        return True

    def set_cursor_lock(self, rect: Rect | None) -> None:
        self.lock = check_rect(rect)
        self._record("lock", self.lock)

    def mouse_click(self, button: str, count: int = 1) -> None:
        check_button(button)
        check_count(count)
        self._record("click", button, count)
        self.held_buttons.discard(button)  # a click ends with the button up

    def mouse_button(self, button: str, action: str) -> None:
        check_button(button)
        check_action(action)
        self._record("mouse_button", button, action)
        if action == "down":
            self.held_buttons.add(button)
        else:
            self.held_buttons.discard(button)

    def scroll(self, dx: float, dy: float) -> None:
        check_scroll(dx, dy)
        self._record("scroll", dx, dy)

    def send_text(self, text: str) -> None:
        check_text(text)
        self._record("text", text)

    def send_key(self, key: str, modifiers: list[str] | None = None) -> None:
        self._record("key", key, check_key(key, modifiers))

    def media_action(self, action: str) -> None:
        check_media_action(action)
        self._record("media", action)

    def release_all(self) -> None:
        for button in sorted(self.held_buttons):
            self._record("mouse_button", button, "up")
        self.held_buttons.clear()
        if self.lock is not None:
            self.set_cursor_lock(None)

    def get_dpi_scale(self) -> float:
        return self.dpi_scale

    def cursor_position(self) -> tuple[int, int] | None:
        return self.cursor
