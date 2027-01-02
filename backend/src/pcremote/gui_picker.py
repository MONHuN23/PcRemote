"""On-demand local selection. Only Tk's thread creates widgets or saves approvals."""
from __future__ import annotations

import io
import queue
import threading
from functools import lru_cache
from typing import TYPE_CHECKING, Any

import customtkinter as ctk
from PIL import Image

from .apps import MAX_APPS
from .installed_apps import Candidate, discover
from .win32_icons import icon_reader

if TYPE_CHECKING:
    from .gui_apps import AppsPage

PAGE = 6


def format_picker_target(target: str) -> str:
    """Show a human-readable label for Microsoft Store targets instead of raw shell URIs."""
    if target.lower().startswith("shell:appsfolder\\"):
        return "Microsoft Store app"
    return target


@lru_cache(maxsize=64)
def thumbnail(item: Candidate) -> Image.Image | None:
    try:
        if item.logo:
            logo = item.logo
            path = logo if logo.is_file() else next(logo.parent.glob(logo.stem + ".*.png"))
            source = path.open("rb")
        elif item.entry.is_program:
            data = icon_reader()(item.entry.target)
            if not data:
                return None
            source = io.BytesIO(data)
        else:
            return None
        with source, Image.open(source) as image:
            image.thumbnail((48, 48))
            return image.convert("RGBA")
    except (OSError, ValueError, StopIteration, AttributeError):
        return None


class AppPicker:
    def __init__(self, page: AppsPage) -> None:
        self.page, self.window, self.gw = page, page._window, page._gw
        window, gw = self.window, self.gw
        self.frame = gw._frame(window.scroll)
        page._top(self.frame, "Installed apps", page.close_picker)
        card = page._card(self.frame)
        self.search_label = window._line(card, "Search installed apps", window.f_bold)
        search_row = gw._frame(card)
        search_row.pack(fill="x", pady=(6, 0))
        window._icon_label(search_row, "search", gw.MUTED, 16, 20, 20).pack(side="left", padx=(0, 6))
        self.search = ctk.CTkEntry(search_row, placeholder_text="Filter by app name…", height=36,
                                   font=window.f_body, fg_color=gw.CONTROL, border_color=gw.BORDER,
                                   text_color=gw.TEXT)
        self.search.pack(side="left", fill="x", expand=True)
        self.search.bind("<KeyRelease>", self.filter)
        window._line(card, "Select apps to save. New apps start off — toggle Allow directly on the Approved apps list.", gap=6)
        tools = gw._frame(card)
        tools.pack(fill="x", pady=(8, 0))
        self.save = window._button(tools, "Save (0)", self.commit, primary=True, width=94)
        self.save.pack(side="right")
        self.refresh = window._button(tools, "Refresh", self.load, width=78)
        self.refresh.pack(side="left")
        self.status = window._line(card, "", gap=6)
        self.rows = gw._frame(card)
        self.rows.pack(fill="x")
        nav = gw._frame(card)
        nav.pack(fill="x", pady=(8, 0))
        self.prev = window._button(nav, "Previous", lambda: self.show(self.start - PAGE), width=84)
        self.next = window._button(nav, "Next", lambda: self.show(self.start + PAGE), width=84)
        self.prev.pack(side="left")
        self.next.pack(side="right")
        self.items: list[Candidate] = []
        self.selected: dict[str, Candidate] = {}
        self.limit = MAX_APPS - len(page._cfg.apps)
        self.start = 0
        self.query = ""
        self.complete = True
        self.loading = False
        self.buttons: list[Any] = []
        self._icons: list[tuple[Candidate, Any]] = []
        self._icon_cancel: threading.Event | None = None
        self.load()

    def load(self) -> None:
        self.loading = True
        self.selected.clear()
        self.items.clear()
        self.show(0)
        self.window._enable(self.refresh, False)
        result: queue.SimpleQueue[tuple[list[Candidate], bool]] = queue.SimpleQueue()
        files = self.window.actions.files

        def read() -> None:
            try:
                result.put(discover(files))
            except Exception:
                result.put(([], False))

        def finish() -> None:
            if result.empty():
                self.frame.after(80, finish)
                return
            items, self.complete = result.get()
            existing = {app.target.casefold() for app in self.page._cfg.apps}
            self.items = [item for item in items if item.entry.target.casefold() not in existing]
            self.loading = False
            self.window._enable(self.refresh, True)
            self.show(0)

        threading.Thread(target=read, daemon=True, name="installed-apps").start()
        self.frame.after(80, finish)

    def filter(self, _: Any = None) -> None:
        if self.query != self.search.get():
            self.query = self.search.get()
            self.show(0)

    def toggle(self, item: Candidate) -> None:
        target = item.entry.target
        if target in self.selected:
            del self.selected[target]
        elif len(self.selected) < self.limit:
            self.selected[target] = item
        self.update_selection()

    def update_selection(self) -> None:
        count = len(self.selected)
        self.save.configure(text=f"Save ({count})")
        self.window._enable(self.save, count > 0)
        for button in self.buttons:
            button.configure(state="normal" if button.get() or count < self.limit else "disabled")

    def show(self, start: int) -> None:
        gw, window = self.gw, self.window
        if self._icon_cancel is not None:
            self._icon_cancel.set()
        self._icons.clear()
        self.start = max(0, start)
        results = [item for item in self.items if item.matches(self.query)]
        visible = results[self.start:self.start + PAGE]
        end = self.start + len(visible)
        message = f"{self.start + 1}–{end} of {len(results)} · Choose up to {self.limit}" if visible else "No matches"
        if not self.complete:
            message += " · Limited results. Try Manual."
        self.status.configure(text="Finding apps…" if self.loading else message)
        window._enable(self.prev, self.start > 0)
        window._enable(self.next, end < len(results))
        window.forget_lines(self.rows)
        for child in self.rows.winfo_children():
            child.destroy()
        self.buttons.clear()
        for item in visible:
            row = gw._frame(self.rows)
            row.pack(fill="x", pady=(10, 0))
            icon = window._icon_label(row, item.entry.icon, gw.MUTED, 22, 30, 30)
            icon.pack(side="left", padx=(0, 7))
            text = gw._frame(row)
            text.pack(fill="x", expand=True)
            button = ctk.CTkCheckBox(text, text=item.entry.name, font=window.f_bold, text_color=gw.TEXT,
                                     command=lambda i=item: self.toggle(i), checkbox_width=20, checkbox_height=20)
            button.pack(fill="x")
            if item.entry.target in self.selected:
                button.select()
            self.buttons.append(button)
            window._line(text, format_picker_target(item.entry.target), inset=42)
            self._icons.append((item, icon))
        self.update_selection()
        window.wrap_lines()
        if self._icons and self._icon_cancel is None:
            self._load_icons()

    def _load_icons(self) -> None:
        """One reader per picker. A new search supersedes the rest of the previous page."""
        cancel = self._icon_cancel = threading.Event()
        items = [item for item, _ in self._icons]
        result: queue.SimpleQueue[list[Image.Image | None]] = queue.SimpleQueue()

        def read() -> None:
            images: list[Image.Image | None] = []
            try:
                for item in items:
                    if cancel.is_set():
                        break
                    images.append(thumbnail(item))
            finally:
                result.put(images)

        def finish() -> None:
            if result.empty():
                self.frame.after(25, finish)
                return
            self._icon_cancel = None
            if cancel.is_set():
                if self._icons:
                    self._load_icons()
                return
            for (_, label), image in zip(self._icons, result.get(), strict=False):
                if image is not None:
                    label.configure(image=ctk.CTkImage(light_image=image, dark_image=image, size=(24, 24)))

        threading.Thread(target=read, daemon=True, name="installed-icons").start()
        self.frame.after(25, finish)

    def commit(self) -> None:
        try:
            self.window.actions.add_installed([item.entry for item in self.selected.values()])
        except (OSError, ValueError) as exc:
            self.window._error(self.save, f"Apps were not saved\n{exc}")
            return
        self.page.close_picker()
