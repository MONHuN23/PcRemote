"""Display changes in the PC window (M8.2): the Keep / Revert question and the lasting note.

The question covers the whole window, like the one on the phone. Both can answer it. The
countdown shown here is the server's own.
"""
from __future__ import annotations

import tkinter as tk
from collections.abc import Callable, Sequence
from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from .desktop import DISPLAY_NOTES, DisplayTrial
from .protocol import DisplayInfo

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

MAP_WIDTH, MAP_HEIGHT = 300, 88
SCREEN = "#273145"
HINT = "Check the screens before keeping. If the picture is missing, wait for the previous setup."


def layout_rects(displays: Sequence[DisplayInfo], width: float, height: float,
                 gap: float = 4.0) -> list[tuple[int, int, int, int]]:
    """``(x, y, width, height)`` of each display, scaled into a box (as on the phone)."""
    if not displays:
        return []
    left, top = min(d.x for d in displays), min(d.y for d in displays)
    wide = max(1, max(d.x + d.width for d in displays) - left)
    high = max(1, max(d.y + d.height for d in displays) - top)
    scale = min(width / wide, height / high)
    dx, dy = (width - wide * scale + gap) / 2, (height - high * scale + gap) / 2
    return [(round(dx + (d.x - left) * scale), round(dy + (d.y - top) * scale),
             max(1, round(d.width * scale - gap)), max(1, round(d.height * scale - gap)))
            for d in displays]


def draw_map(window: PcRemoteWindow, frame: Any, displays: Sequence[DisplayInfo]) -> None:
    """The displays as numbered boxes, with a bar on the primary one."""
    from . import gui_window as gw

    for old in frame.winfo_children():
        if isinstance(old, ctk.CTkFrame):
            old.destroy()
    for n, (x, y, w, h) in enumerate(layout_rects(displays, MAP_WIDTH - 16, MAP_HEIGHT), start=1):
        screen = gw._frame(frame, fg_color=SCREEN, corner_radius=4, border_width=1,
                           border_color=gw.EDGE)
        screen.configure(width=w, height=h)
        screen.place(x=x + 8, y=y + 8)
        ctk.CTkLabel(screen, text=str(n), font=window.f_bold, width=1, height=1,
                     text_color=gw.TEXT).place(relx=0.5, rely=0.5, anchor="center")
        if displays[n - 1].primary and h >= 24:
            bar = gw._frame(screen, fg_color=gw.ACCENT, corner_radius=1)
            bar.configure(width=min(20, w // 2), height=3)
            bar.place(relx=0.5, rely=1.0, y=-6, anchor="s")


class DisplayQuestion:
    """"Keep this display setup?" over everything else in the window."""

    def __init__(self, window: PcRemoteWindow, answer: Callable[[bool], None]) -> None:
        from . import gui_window as gw

        self._gw, self._window, self._answer = gw, window, answer
        self._trial: DisplayTrial | None = None
        self._answered: bool | None = None
        self.cover = gw._frame(window.root, fg_color=gw.BG)
        card = gw._frame(self.cover, fg_color=gw.CARD, corner_radius=14, border_width=1,
                         border_color=gw.CARD_BORDER)
        card.place(relx=0.5, rely=0.5, anchor="center")
        content = gw._frame(card)
        content.pack(padx=18, pady=16)

        def line(font: Any, color: str, gap: int) -> Any:
            label = ctk.CTkLabel(content, text="", font=font, height=1, text_color=color,
                                    anchor="w", justify="left", wraplength=MAP_WIDTH)
            label.pack(fill="x", pady=(gap, 0))
            return label

        line(window.f_question, gw.TEXT, 0).configure(text="Keep this display setup?")
        self.map = gw._frame(content, fg_color=gw.BG, corner_radius=10)
        self.map.configure(width=MAP_WIDTH, height=MAP_HEIGHT + 16)
        self.map.pack(pady=(12, 0))
        self.summary = line(window.f_body, gw.MUTED, 10)
        self.countdown = line(window.f_section, gw.LOGO_ICON, 10)
        line(window.f_body, gw.MUTED, 8).configure(text=HINT)
        buttons = gw._frame(content)
        buttons.pack(fill="x", pady=(14, 0))
        buttons.grid_columnconfigure((0, 1), weight=1, uniform="answers")
        self.revert = window._button(buttons, "Revert", lambda: self._say(False), height=36)
        self.revert.grid(row=0, column=0, sticky="ew", padx=(0, 4))
        self.keep = window._button(buttons, "Keep", lambda: self._say(True), primary=True, height=36)
        self.keep.grid(row=0, column=1, sticky="ew", padx=(4, 0))
        self._keys(self.revert, self.keep)
        self._keys(self.keep, self.revert)

    def _keys(self, button: Any, other: Any) -> None:
        def switch(_: Any) -> str:  # Tab stays in the question
            other._canvas.focus_set()
            return "break"

        def escape(_: Any) -> str:
            self._say(False)
            return "break"

        button._canvas.bind("<Escape>", escape)
        for key in ("<Tab>", "<Shift-Tab>", "<ISO_Left_Tab>"):
            try:
                button._canvas.bind(key, switch)
            except tk.TclError:  # ISO_Left_Tab exists on X11 only
                pass

    @property
    def visible(self) -> bool:
        return self._trial is not None

    def show(self, trial: DisplayTrial | None) -> None:
        before, self._trial = self._trial, trial
        if trial is None:
            if before is not None:
                self.cover.place_forget()
            return
        if before is None:
            self._answered = None
            self.cover.place(x=0, y=0, relwidth=1, relheight=1)
            self.cover.lift()
            self.revert._canvas.focus_set()  # the safe answer
        if before is None or before.displays != trial.displays:
            self._draw(trial.displays)
        self._render()

    def _say(self, keep: bool) -> None:
        if self._trial is not None and self._trial.seconds > 0 and self._answered is None:
            self._answered = keep
            self._answer(keep)
            self._render()

    def _render(self) -> None:
        assert self._trial is not None
        waiting = self._trial.seconds > 0 and self._answered is None
        self.countdown.configure(
            text=f"Reverting in {self._trial.seconds} s" if waiting else
            "Saving…" if self._answered else "One moment…" if self._answered is None else "Going back…")
        for button in (self.revert, self.keep):
            self._window._enable(button, waiting)

    def _draw(self, displays: Sequence[DisplayInfo]) -> None:
        draw_map(self._window, self.map, displays)
        primary = next((d.name for d in displays if d.primary), None)
        self.summary.configure(text="\n".join(filter(None, (
            f"Primary · {primary}" if primary else None, f"{len(displays)} active"))))


class DisplayNote:
    """What is still wrong with the display setup, at the top of the window."""

    def __init__(self, window: PcRemoteWindow) -> None:
        from . import gui_window as gw

        self._window = window
        self.card = gw._frame(window.body, fg_color=gw.WARN_BG, corner_radius=10)
        row = gw._frame(self.card)
        row.pack(fill="x", padx=12, pady=10)
        window._icon_label(row, "monitor", gw.WARNING, 16, 18, 18).pack(
            side="left", anchor="n", padx=(0, 9), pady=(1, 0))
        self.text = window._line(row, "", window.f_small, inset=29, color=gw.WARN_TEXT)

    def show(self, note: str | None) -> None:
        text = DISPLAY_NOTES.get(note or "")
        if text is None:
            self.card.pack_forget()
        else:
            self.text.configure(text=text)
            self.card.pack(fill="x", pady=(0, 9), before=self._window.status_card)
