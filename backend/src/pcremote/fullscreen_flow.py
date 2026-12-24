"""Make the video of a browser window fullscreen, one careful step at a time (M7.10).

Press the player's own button; if there is none, move the pointer onto the player so that hidden
controls appear, and look again; then send F, first to the player's own frame. After every step
the window must really be fullscreen, or the next step follows.
"""
from __future__ import annotations

import asyncio
from typing import Any, Protocol

from .fullscreen_button import Rect
from .media import VideoWindow

LIMIT_S = 6.0  # the whole flow
PRESS_WAIT_S = 1.2
KEY_WAIT_S = 0.7
HOVER_WAIT_S = 0.25
POLL_S = 0.02
MAX_PRESSES = 2


class PageSteps(Protocol):
    """What the flow needs from the browser and the server; None or False = did not work."""

    def alive(self) -> bool:
        """The phone that asked is still connected. Also called from the media thread."""

    async def on_page(self, step: str, *args: Any) -> Any:
        """Run the ``BrowserTabs`` method ``step`` for the window on the media thread."""

    def hover(self, area: Rect) -> bool:
        """Move the pointer onto ``area``."""

    async def typing(self) -> bool:
        """A text field has the focus: the letter F would be typed there."""

    def send_f(self) -> None: ...


async def enter_fullscreen(window: VideoWindow, steps: PageSteps) -> str:
    """The ``fullscreen_*`` outcome: "ok" only if the window was seen fullscreen."""
    loop = asyncio.get_running_loop()
    end = loop.time() + LIMIT_S

    def usable() -> bool:
        # A changed caption also counts as "not in front": an ad may have opened.
        return loop.time() < end and steps.alive() and window.is_foreground()

    async def reached(seconds: float = 0.0) -> bool:
        deadline = loop.time() + seconds
        while window.fullscreen_state() is not True:
            if loop.time() >= deadline or not steps.alive():
                return False
            await asyncio.sleep(POLL_S)
        return True

    pressed: set[tuple[int, ...]] = set()

    async def press() -> bool:
        waiting = True

        def allowed() -> bool:  # asked right before the press, on the media thread
            return waiting and usable() and window.fullscreen_state() is not True

        try:
            button = await steps.on_page("press_fullscreen", frozenset(pressed), allowed)
        finally:
            waiting = False  # a late worker must not press any more
        if button is not None:
            pressed.add(button)
        return button is not None

    async def run() -> str:
        if await reached():
            return "ok"
        found = await press()
        if not found and usable():
            area = await steps.on_page("player_area")
            if area is not None and usable() and steps.hover(area):
                await asyncio.sleep(HOVER_WAIT_S)
                found = await press()
        while found:
            if await reached(PRESS_WAIT_S):
                return "ok"
            if not usable():
                return "failed"
            found = len(pressed) < MAX_PRESSES and await press()
        for focus in ("focus_player", "focus_page"):
            if not usable():
                break
            if not await steps.on_page(focus) and focus == "focus_player":
                continue  # the player is not in an embedded frame
            if await steps.typing():
                break
            # A slow site may just have switched, and F would switch it back.
            if await reached():
                return "ok"
            if not usable():
                break
            steps.send_f()
            if await reached(KEY_WAIT_S):
                return "ok"
        return "ok" if await reached() else "failed"

    try:
        async with asyncio.timeout_at(end):
            return await run()
    except TimeoutError:
        return "failed"
