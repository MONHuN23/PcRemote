"""A page of the PC window that takes the place of its normal content. The header and the bottom
buttons stay. A row in Settings opens it; Back or Esc returns."""
from __future__ import annotations

import tkinter as tk
from collections.abc import Callable
from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow


class SubPage:
    def __init__(self, window: PcRemoteWindow, settings: Any, *, section: str, icon: str, title: str) -> None:
        from . import gui_window as gw

        self._gw, self._window, self._cfg = gw, window, window.cfg
        self.visible = False
        self._entry_row(settings, section, icon, title)
        self.frame = gw._frame(window.scroll)
        self.back, self.title = self._top(self.frame, title, self.close)

    def _top(self, parent: Any, title: str, back: Any) -> tuple[Any, Any]:
        top = self._gw._frame(parent)
        top.pack(fill="x", pady=(0, 9))
        button = self._window._button(top, "Back", back, width=76, height=32, icon="back")
        button.pack(side="left", padx=(0, 10))
        label = ctk.CTkLabel(top, text=title, font=self._window.f_question, text_color=self._gw.TEXT,
                             height=32)
        label.pack(side="left")
        return button, label

    def _card(self, parent: Any, gap: int = 0) -> Any:
        gw = self._gw
        card = gw._frame(parent, fg_color=gw.CARD, corner_radius=10, border_width=1,
                         border_color=gw.CARD_BORDER)
        card.pack(fill="x", pady=(gap, 0))
        content = gw._frame(card)
        content.pack(fill="x", padx=12, pady=10)
        return content

    def _option_menu(self, parent: Any, values: list[str], choose: Callable[[str], None]) -> Any:
        gw, window = self._gw, self._window
        menu = ctk.CTkOptionMenu(
            parent, values=values, command=choose, height=32, corner_radius=7, font=window.f_body,
            fg_color=gw.CONTROL, button_color=gw.BUTTON, button_hover_color=gw.SELECTED,
            text_color=gw.TEXT, dropdown_fg_color=gw.CONTROL, dropdown_text_color=gw.TEXT,
            dropdown_hover_color=gw.SELECTED, dropdown_font=window.f_body, dynamic_resizing=False)
        canvas = menu._canvas
        canvas.configure(takefocus=1)

        def opened(_: Any) -> str:
            menu._open_dropdown_menu()
            return "break"

        for key in ("<space>", "<Return>", "<Down>"):
            canvas.bind(key, opened)
        canvas.bind("<FocusIn>", lambda _: menu.configure(button_color=gw.ACCENT))
        canvas.bind("<FocusOut>", lambda _: menu.configure(button_color=gw.BUTTON))
        return menu

    def _entry_row(self, settings: Any, section: str, icon: str, title: str) -> None:
        gw, window = self._gw, self._window
        window._divider(settings, pady=(7, 0))
        window._eyebrow(settings, section, gap=8)
        row = gw._frame(settings)
        row.pack(fill="x", pady=(6, 1))
        window._icon_label(row, icon, gw.MUTED, 18, 20, 20).pack(side="left", padx=(0, 9))
        self.open_button = window._button(row, "Open", self.open, width=66, height=30)
        self.open_button.pack(side="right", padx=(8, 0))
        texts = gw._frame(row)
        texts.pack(fill="x", expand=True)
        window._line(texts, title, window.f_bold, inset=106)
        self.summary = window._line(texts, "", gap=2, inset=106)

    def open(self) -> None:
        self._switch(True)
        self.back._canvas.focus_set()

    def close(self) -> None:
        self._switch(False)
        self.open_button._canvas.focus_set()

    def _switch(self, visible: bool) -> None:
        self.visible = visible
        hide, show = (self._window.body, self.frame) if visible else (self.frame, self._window.body)
        hide.grid_remove()
        show.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)

    def escape(self) -> None:
        self.close()

    def bind_escape(self, root: tk.Misc) -> None:
        def pressed(_: Any) -> None:
            if self.visible and not self._window.question.visible:
                self.escape()

        root.bind("<Escape>", pressed, add="+")
