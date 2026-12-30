"""The sleep timer in the PC window (M8.5): the running one, and its switch.

It works without a phone. The countdown is the server's own.
"""
from __future__ import annotations

from tkinter import messagebox
from typing import TYPE_CHECKING, Any

from .protocol import TimerOutcome
from .timer_text import TimerStatus, ended

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

SWITCH = ("A phone with the PIN can put this PC to sleep or shut it down later. "
          "Turning this off cancels a running timer.")
PIN_OFF = "Require PIN is off. The sleep timer is unavailable."


class TimerCard:
    """At the top of the window while a timer runs."""

    def __init__(self, window: PcRemoteWindow) -> None:
        from . import gui_window as gw

        self._gw, self._window = gw, window
        self._timer: TimerStatus | None = None
        self.card = gw._frame(window.body, fg_color=gw.CARD, corner_radius=10, border_width=1,
                              border_color=gw.CARD_BORDER)
        row = gw._frame(self.card)
        row.pack(fill="x", padx=12, pady=10)
        self.icon = window._icon_label(row, "timer", gw.ACCENT, 18, 20, 20)
        self.icon.pack(side="left", anchor="n", padx=(0, 9), pady=(1, 0))
        self.cancel = window._button(row, "Cancel timer", self._ask_cancel, width=108, height=32)
        self.cancel.pack(side="right", padx=(10, 0))
        texts = gw._frame(row)
        texts.pack(side="left", fill="x", expand=True)
        self.headline = window._line(texts, "", window.f_section, inset=148)
        self.detail = window._line(texts, "", gap=2, inset=148)

    @property
    def timer(self) -> TimerStatus | None:
        return self._timer

    def show(self, timer: TimerStatus | None) -> None:
        gw, before = self._gw, self._timer
        self._timer = timer
        if timer is None:
            if before is not None:
                self.card.pack_forget()
            return
        self.headline.configure(text=timer.headline)
        self.detail.configure(text=timer.detail)
        if before is None or (before.urgent, before.executing) != (timer.urgent, timer.executing):
            tint = gw.WARNING if timer.urgent else gw.ACCENT
            self.card.configure(fg_color=gw.WARN_BG if timer.urgent else gw.CARD,
                                border_color=gw.WARNING if timer.urgent else gw.CARD_BORDER)
            self.icon.configure(image=self._window._ui_image("timer", tint, 18))
            self.headline.configure(text_color=gw.WARNING if timer.urgent else gw.TEXT)
            self.detail.configure(text_color=gw.WARN_TEXT if timer.urgent else gw.MUTED)
            self._window._enable(self.cancel, not timer.executing)
        if before is None:
            self.card.pack(fill="x", pady=(0, 9), before=self._window.status_card)

    def _ask_cancel(self) -> None:
        timer = self._timer
        if timer is not None and self._yes(f"Cancel the sleep timer?\n\n{timer.name} at {timer.ends}"):
            # Names what was asked about: one that a phone changed meanwhile stays.
            self._window.actions.cancel_timer(timer.id, timer.revision)

    def allows_quit(self) -> bool:
        timer = self._timer
        return timer is None or self._yes(
            f"Quit PcRemote?\n\nThe sleep timer ({timer.name} at {timer.ends}) will be canceled.")

    def allows_new_pin(self) -> bool:
        return self._timer is None or self._yes(
            "Make a new PIN?\n\nThis disconnects the phone and cancels the running sleep timer.")

    def _yes(self, question: str) -> bool:
        return bool(messagebox.askyesno("PcRemote", question, icon="warning", default="no",
                                        parent=self._window.root))


class TimerSwitch:
    def __init__(self, window: PcRemoteWindow, parent: Any) -> None:
        from . import gui_window as gw

        self._gw, self._window = gw, window
        self._last: TimerOutcome | None = None
        cfg = window.cfg
        self.switch = window._switch_row(
            parent, "timer", "Sleep timer", SWITCH, cfg.timer_enabled and cfg.auth_enabled,
            lambda on: window.actions.set_timer_enabled(on))
        self.outcome = window._line(self.switch.detail.master, "", gap=2, inset=82)
        self.render()

    def show_last(self, last: TimerOutcome | None) -> None:
        if last != self._last:
            self._last = last
            self.render()

    def render(self) -> None:
        cfg = self._window.cfg
        self._window._enable(self.switch, cfg.auth_enabled)
        if cfg.auth_enabled and cfg.timer_enabled:
            self.switch.select()
        else:
            self.switch.deselect()
        self.switch.detail.configure(text=SWITCH if cfg.auth_enabled else PIN_OFF)
        if self._last is None:
            self.outcome.pack_forget()
            return
        text, problem = ended(self._last)
        self.outcome.configure(text=text, text_color=self._gw.WARNING if problem else self._gw.MUTED)
        self.outcome.pack(fill="x", pady=(2, 0))
