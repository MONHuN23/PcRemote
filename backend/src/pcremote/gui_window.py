"""Responsive desktop pairing window. Tk stays on the main thread."""
from __future__ import annotations

import socket
import sys
import tkinter as tk
from collections.abc import Callable
from tkinter import font as tkfont
from tkinter import messagebox
from typing import Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from . import __version__
from .config import ServerConfig
from .desktop import ServerStatus, SettingsActions, local_ipv4_addresses

BG, CARD, BUTTON, BORDER = "#090B10", "#11151E", "#273145", "#30394B"
ACCENT, ACCENT_HOVER, TEXT, MUTED = "#5CA9FF", "#7DBBFF", "#E6EAF2", "#98A4BC"
INK, EDGE, DISABLED = "#06162A", "#72839F", "#8390A8"
SELECTED, ON_SELECTED, PRESSED = "#1A3557", "#D6E8FF", "#4898ED"
TONES = {"ok": "#4ADE80", "idle": ACCENT, "busy": "#FBBF24", "bad": "#FB7185"}
TRANSFER = ("One plain-text transfer at a time. Requires PIN sign-in. "
            "Use trusted Wi-Fi only. Text is unencrypted.")


def _family(root: Any) -> str:
    available = set(tkfont.families(root))
    for name in ("Segoe UI Variable Text", "Segoe UI", "Inter", "DejaVu Sans"):
        if name in available:
            return name
    return "TkDefaultFont"


def _work_area(root: Any) -> tuple[int, int, int, int]:
    """Screen pixels of the nearest work area, including negative monitor origins."""
    if sys.platform == "win32":
        import ctypes
        from ctypes import wintypes

        class MonitorInfo(ctypes.Structure):
            _fields_ = [("size", wintypes.DWORD), ("monitor", wintypes.RECT),
                        ("work", wintypes.RECT), ("flags", wintypes.DWORD)]

        user = ctypes.windll.user32
        nearest = user.MonitorFromWindow
        nearest.restype = wintypes.HANDLE
        monitor = nearest(wintypes.HWND(root.winfo_id()), 2)
        info = MonitorInfo(ctypes.sizeof(MonitorInfo))
        if user.GetMonitorInfoW(wintypes.HANDLE(monitor), ctypes.byref(info)):
            rect = info.work
            return rect.left, rect.top, rect.right, rect.bottom
    return 0, 0, root.winfo_screenwidth(), root.winfo_screenheight()


def _frame(parent: Any) -> Any:
    return ctk.CTkFrame(parent, fg_color="transparent", corner_radius=0, border_width=0)


class PcRemoteWindow:
    def __init__(self, root: Any, cfg: ServerConfig, actions: SettingsActions,
                 on_hide: Callable[[], None], on_quit: Callable[[], None],
                 icon_image: Any | None = None) -> None:
        self.root, self.cfg, self.actions = root, cfg, actions
        self._icon, self._hide, self._quit = icon_image, on_hide, on_quit
        self._tray = True
        self._status: ServerStatus | None = None
        self._endpoint = ""
        self._timers: dict[Any, str] = {}
        self._wrap: dict[Any, int] = {}
        self._layout_job: str | None = None
        self._layout_key: tuple[Any, ...] | None = None
        self._compact: bool | None = None
        self._area: tuple[Any, ...] | None = None
        fam = _family(root)
        self.f_title = ctk.CTkFont(fam, 20, "bold")
        self.f_section = ctk.CTkFont(fam, 17, "bold")
        self.f_body = ctk.CTkFont(fam, 16)
        self.f_bold = ctk.CTkFont(fam, 16, "bold")
        self.f_small = ctk.CTkFont(fam, 13)
        self.f_pin = ctk.CTkFont(fam, 26, "bold")

        root.title("PcRemote")
        root.configure(fg_color=BG)
        root.resizable(True, True)
        root.grid_columnconfigure(0, weight=1)
        root.grid_rowconfigure(1, weight=1)
        width, height = self.fit_window(initial=True)
        self.scroll = ctk.CTkScrollableFrame(root, width=1, height=1, fg_color=BG,
                                             corner_radius=0, border_width=0)
        self.scroll._scrollbar.configure(width=12, button_color="#50617B", button_hover_color=EDGE)
        self.scroll._scrollbar.grid_configure(padx=0)
        self.scroll.grid_columnconfigure(0, weight=1)
        self.body = _frame(self.scroll)
        self.body.grid(row=1, column=0, sticky="ew")
        status = self._card()
        summary = _frame(status)
        summary.pack(fill="x")
        self.dot = ctk.CTkFrame(summary, width=10, height=10, corner_radius=5)
        self.dot.pack(side="left", padx=(0, 4))
        self.headline = self._line(summary, "", self.f_section, inset=40)
        self.subline = self._line(status, "", gap=4)

        self._pairing()
        self._settings()
        self._copy_labels = {self.copy_addr: "Copy address", self.copy_pin: "Copy PIN"}
        self._render_pin()
        self.show_status(ServerStatus("starting"))
        self._layout(width, height)
        root.bind("<Configure>", self._resize, add="+")
        root.bind("<Destroy>", self._destroy, add="+")

    def fit_window(self, initial: bool = False) -> tuple[int, int]:
        root = self.root
        scale = root._get_window_scaling()
        left, top, right, bottom = _work_area(root)
        # Native resize borders and caption, plus 16 logical units on each side.
        max_w = max(1, int((right - left) / scale) - 48)
        max_h = max(1, int((bottom - top) / scale) - 80)
        root.minsize(min(360, max_w), min(400, max_h))
        self._area = left, top, right, bottom, scale
        w = min(392 if initial else round(root.winfo_width() / scale), max_w)
        h = min(952 if initial else round(root.winfo_height() / scale), max_h)
        if initial:
            x = round((left + right - w * scale) / 2)
            y = round((top + bottom - (h + 40) * scale) / 2)
        else:
            x = min(max(root.winfo_x(), left), right - round((w + 16) * scale))
            y = min(max(root.winfo_y(), top), bottom - round((h + 48) * scale))
        if initial or root.state() != "zoomed":
            root.geometry(f"{w}x{h}+{x}+{y}")
        return w, h

    def _resize(self, event: Any) -> None:
        if event.widget is self.root:
            self._resize_idle_if_needed()

    def _resize_idle(self) -> None:
        self._layout_job = None
        root = self.root
        if root.winfo_width() <= 1:
            return
        scale = root._get_window_scaling()
        if self._area != (*_work_area(root), scale):
            self.fit_window()
        self._layout(round(root.winfo_width() / scale), round(root.winfo_height() / scale))

    def _layout(self, width: int, height: int) -> None:
        compact = height < 400
        key = width, compact, self.root._get_window_scaling(), self._endpoint, self.cfg.auth_enabled
        if key == self._layout_key:
            return
        self._layout_key = key
        if compact != self._compact:
            self._chrome(compact)
        margin = max(12, (width - 611) // 2)
        inner = width - 2 * margin - 12
        card_inner = inner - 24
        self.scroll.grid(row=1, column=0, sticky="nsew", padx=margin, pady=16 if compact else 0)
        if not compact:
            self.header.grid(row=0, column=0, sticky="ew", padx=(margin, margin + 12), pady=(12, 8))
            self.footer.grid(row=2, column=0, sticky="ew", padx=margin, pady=(12, 12))
        widest = max(self.f_bold.measure(self.address.cget("text")),
                     self.f_pin.measure(self.pin.cget("text")))
        stacked = card_inner < widest + 128
        for value, buttons in self._pairs:
            buttons.grid(row=int(stacked), column=int(not stacked), sticky="w" if stacked else "e",
                         padx=(0 if stacked else 12, 0), pady=(8 if stacked else 0, 0))
            self._wrap[value] = 0 if stacked else 128
        horizontal = stacked and card_inner >= 200
        self.new_pin.grid(row=int(not horizontal), column=int(horizontal),
                          padx=(8 if horizontal else 0, 0), pady=(0 if horizontal else 4, 0),
                          sticky="ew")
        narrow = inner < 304
        self.footer.grid_columnconfigure(1, weight=int(not narrow), uniform="" if narrow else "b")
        self.hide.grid(row=0, column=0, sticky="ew", padx=(0, 0 if narrow else 4))
        self.quit.grid(row=int(narrow), column=int(not narrow), sticky="ew",
                       padx=(0 if narrow else 4, 0), pady=(8 if narrow else 0, 0))
        for label, inset in self._wrap.items():
            label.configure(wraplength=max(1, (inner if label is self.close_detail else card_inner) - inset - 2))

    def _card(self, gap: int = 0) -> Any:
        card = ctk.CTkFrame(self.body, fg_color=CARD, corner_radius=12, border_width=0)
        card.pack(fill="x", pady=(gap, 0))
        content = _frame(card)
        content.pack(fill="x", padx=12, pady=12)
        return content

    def _line(self, parent: Any, text: str, font: Any = None, gap: int = 0,
              inset: int = 0) -> Any:
        line = ctk.CTkLabel(parent, text=text, font=font or self.f_small, height=1, width=1,
                            text_color=TEXT if font else MUTED, anchor="w", justify="left")
        line.pack(fill="x", pady=(gap, 0))
        self._wrap[line] = inset
        return line

    def _pairing(self) -> None:
        card = self._card(12)
        self._line(card, "Connect your phone", self.f_section)
        self._line(card, "This PC", gap=8)
        self.hostname = self._line(card, socket.gethostname(), self.f_bold)
        self._pairs: list[tuple[Any, Any]] = []

        def pair(title: str, font: Any) -> tuple[Any, Any]:
            row = _frame(card)
            row.pack(fill="x", pady=(16, 0))
            row.grid_columnconfigure(0, weight=1)
            texts = _frame(row)
            texts.grid(row=0, column=0, sticky="ew")
            self._line(texts, title)
            value = self._line(texts, "", font)
            buttons = _frame(row)
            self._pairs.append((value, buttons))
            return value, buttons

        self.address, group = pair("Address", self.f_bold)
        self.copy_addr = self._button(group, "Copy address", self._copy_address, width=116)
        self.copy_addr.grid(row=0, column=0)
        self.more_ips = self._line(card, "", gap=4)
        self.separator = tk.Frame(card, height=1, background=BORDER, borderwidth=0)
        self.separator.pack(fill="x", pady=(16, 4))
        self.pin, group = pair("PIN", self.f_pin)
        self.copy_pin = self._button(group, "Copy PIN", self._copy_pin, width=88)
        self.copy_pin.grid(row=0, column=0)
        self.new_pin = self._button(group, "New PIN", self._new_pin, width=88)
        self.pin_detail = self._line(card, "", gap=12)

    def _settings(self) -> None:
        settings = self._card(12)
        self._line(settings, "Settings", self.f_section)
        auto = self.actions.autostart
        self.sw_start = self._switch_row(
            settings, "Start with Windows", "Unavailable on this system.",
            auto is not None and auto.is_enabled(), self.actions.set_autostart)
        self._enable(self.sw_start, auto is not None)
        tk.Frame(settings, height=1, background=BORDER, borderwidth=0).pack(fill="x", pady=(8, 0))
        self._line(settings, "Changing the last three settings restarts the server. "
                   "Your phone may need to reconnect.", gap=8)
        self.sw_focus = self._switch_row(
            settings, "Auto keyboard", "Let the phone respond to text fields. "
            "Its own setting can be more restrictive.",
            self.cfg.focus_detection_enabled, self.actions.set_focus_detection)
        self.sw_pin = self._switch_row(
            settings, "Require PIN", "Ask phones for a four-digit PIN when connecting.",
            self.cfg.auth_enabled, self._set_pin_required)
        self.sw_clipboard = self._switch_row(
            settings, "Allow text transfer", TRANSFER, self.cfg.clipboard_enabled,
            lambda value: self.actions.set_clipboard_enabled(value))

    def _switch_row(self, parent: Any, title: str, sub: str, value: bool,
                    apply: Callable[[bool], None]) -> Any:
        row = _frame(parent)
        row.pack(fill="x", pady=(8, 4))
        switch_value = tk.IntVar(master=row, value=int(value))
        sw = ctk.CTkSwitch(row, text="", width=48, height=44, switch_width=48, switch_height=28,
                           border_width=4, button_length=0, border_color=BUTTON,
                           progress_color=ACCENT, fg_color=BUTTON, button_color=INK if value else MUTED,
                           button_hover_color=TEXT, variable=switch_value)
        switch_value.trace_add("write", lambda *_: sw.configure(
            button_color=DISABLED if sw.cget("state") == "disabled" else INK if switch_value.get() else MUTED))
        sw.pack(side="right", padx=(8, 0))
        sw._text_label.grid_remove()
        sw._canvas.grid(columnspan=3)
        texts = _frame(row)
        texts.pack(fill="x", expand=True)
        sw.title = self._line(texts, title, self.f_body, inset=56)
        sw.detail = self._line(texts, sub, gap=4, inset=56)
        if value:
            sw.select()

        def toggled() -> None:
            want = bool(sw.get())
            try:
                apply(want)
            except (OSError, ValueError) as exc:
                if want:
                    sw.deselect()
                else:
                    sw.select()
                self._error(sw, f"Could not change {title}\n{exc}")

        sw.configure(command=toggled)
        sw.title.bind("<Button-1>", lambda _: sw.toggle())
        sw._bg_canvas.bind("<Button-1>", sw.toggle)
        self._keyboard(sw, sw.toggle, row)
        return sw

    def _chrome(self, compact: bool) -> None:
        # Tk cannot reparent a widget. Rebuild only the two fixed rows when
        # crossing the short-work-area threshold, keeping the body and its state.
        if self._compact is not None:
            self._wrap.pop(self.close_detail)
            self.header.destroy()
            self.footer.destroy()
        self._compact = compact
        parent = self.scroll if compact else self.root
        self.header, self.footer = _frame(parent), _frame(parent)
        if compact:
            self.header.grid(row=0, column=0, sticky="ew", pady=(0, 12))
            self.footer.grid(row=2, column=0, sticky="ew", pady=(12, 0))
        if self._icon is not None:
            ctk.CTkLabel(self.header, image=self._icon, text="", width=40, height=40).pack(
                side="left", padx=(0, 12))
        ctk.CTkLabel(self.header, text="PcRemote", font=self.f_title, height=40,
                     text_color=TEXT).pack(side="left")
        tag = _frame(self.header)
        tag.pack(side="right")
        ctk.CTkLabel(tag, text=f"v{__version__}", font=self.f_small, text_color=MUTED,
                     height=1).pack(anchor="e")
        if self.cfg.dry_run:
            ctk.CTkLabel(tag, text="DRY RUN", font=self.f_small, text_color=TONES["busy"],
                         height=1).pack(anchor="e")

        self.footer.grid_columnconfigure(0, weight=1, uniform="b")
        self.hide = self._button(self.footer, "Hide to tray", self._hide, primary=True)
        self.quit = self._button(self.footer, "Quit PcRemote", self._quit)
        self.close_detail = ctk.CTkLabel(self.footer, text="", height=1, width=1,
                                         text_color=MUTED, font=self.f_small, anchor="w", justify="left")
        self.close_detail.grid(row=2, column=0, columnspan=2, sticky="ew", pady=(4, 0))
        self._wrap[self.close_detail] = 0
        self.set_tray_available(self._tray)

    def set_tray_available(self, available: bool) -> None:
        self._tray = available
        self.hide.configure(text="Hide to tray" if available else "Minimize")
        self.close_detail.configure(text="Closing this window keeps PcRemote running in the tray."
                                    if available else "Closing this window minimizes it to the taskbar.")
        if self.actions.autostart is not None:
            self.sw_start.detail.configure(text="Start in the tray when you sign in." if available
                                           else "Starts when you sign in. The window stays visible without a tray.")

    def _button(self, parent: Any, text: str, action: Callable[[], None],
                primary: bool = False, width: int = 124) -> Any:
        color = INK if primary else TONES["bad"] if text == "Quit PcRemote" else TEXT
        button = ctk.CTkButton(
            parent, text=text, command=action, width=width, height=44,
            corner_radius=8, font=self.f_body, fg_color=ACCENT if primary else BUTTON,
            hover_color=ACCENT_HOVER if primary else SELECTED, border_color=INK if primary else ACCENT,
            text_color=color, text_color_disabled=DISABLED)

        def press(_: Any) -> None:
            if button.cget("state") == "normal":
                button.configure(fg_color=PRESSED if primary else SELECTED,
                                 text_color=INK if primary else ON_SELECTED)

        def release(_: Any) -> None:
            if button.cget("state") == "normal":
                button.configure(fg_color=ACCENT if primary else BUTTON, text_color=color)

        button.bind("<ButtonPress-1>", press)
        button.bind("<ButtonRelease-1>", release)
        button.bind("<Leave>", release)
        self._keyboard(button, button.invoke)
        return button

    def _keyboard(self, widget: Any, activate: Callable[[], None], row: Any = None) -> None:
        # CTk composites delegate key events to children. Give just the canvas
        # a Tk traversal stop and leave the internal pointer bindings intact.
        canvas = widget._canvas
        canvas.configure(takefocus=1)

        def focus(active: bool) -> None:
            if row is None:
                widget.configure(border_width=2 if active else 0)
            else:
                bg = widget._bg_canvas
                bg.delete("focus")
                if active:
                    stroke = max(2, round(2 * self.root._get_window_scaling()))
                    bg.create_rectangle(1, 1, bg.winfo_width() - 1, bg.winfo_height() - 1,
                                        outline=ACCENT, width=stroke, tags="focus")
            if active and (self._compact or widget.master is not self.footer):
                self._reveal(row or widget)

        def key(_: Any) -> str:
            if widget.cget("state") == "normal":
                activate()
            return "break"

        canvas.bind("<FocusIn>", lambda _: focus(True))
        canvas.bind("<FocusOut>", lambda _: focus(False))
        canvas.bind("<space>", key)
        if row is None:
            canvas.bind("<Return>", key)

    def _reveal(self, target: Any) -> None:
        canvas = self.scroll._parent_canvas
        top = target.winfo_rooty() - canvas.winfo_rooty()
        overflow = top + target.winfo_height() - canvas.winfo_height()
        if top < 0 or overflow > 0:
            offset = top if top < 0 else overflow
            canvas.yview_moveto((canvas.canvasy(0) + offset) / max(1, self.scroll.winfo_height()))

    def _enable(self, widget: Any, enabled: bool) -> None:
        widget.configure(state="normal" if enabled else "disabled")
        widget._canvas.configure(takefocus=int(enabled))
        if isinstance(widget, ctk.CTkButton):
            widget.configure(fg_color=BUTTON if enabled else BORDER)
        else:
            widget.title.configure(text_color=TEXT if enabled else DISABLED)
            widget.configure(fg_color=BUTTON if enabled else BORDER,
                             button_color=(INK if widget.get() else MUTED) if enabled else DISABLED)

    def _error(self, widget: Any, message: str) -> None:
        messagebox.showerror("PcRemote", message, parent=self.root)
        widget._canvas.focus_set()

    def _destroy(self, event: Any) -> None:
        if event.widget is self.root:
            for timer in self._timers.values():
                self.root.after_cancel(timer)
            self._timers.clear()
            if self._layout_job:
                self.root.after_cancel(self._layout_job)

    def _reset(self, button: Any) -> None:
        timer = self._timers.pop(button, None)
        if timer:
            self.root.after_cancel(timer)
            button.configure(text=self._copy_labels[button])

    def _copy(self, text: str, button: Any) -> None:
        self._reset(button)
        try:
            self.root.clipboard_clear()
            self.root.clipboard_append(text)
        except tk.TclError:
            what = "address" if button is self.copy_addr else "PIN"
            self._error(button, f"Could not copy the {what}\nTry again when the clipboard is available.")
            return

        def restore() -> None:
            self._timers.pop(button)
            button.configure(text=self._copy_labels[button])

        button.configure(text="Copied")
        self._timers[button] = self.root.after(1200, restore)

    def _copy_address(self) -> None:
        if self._endpoint:
            self._copy(self._endpoint, self.copy_addr)

    def _copy_pin(self) -> None:
        if self.cfg.auth_enabled:
            self._copy(self.cfg.pin, self.copy_pin)

    def _new_pin(self) -> None:
        if not self.cfg.auth_enabled:
            return
        try:
            self.actions.regenerate_pin()
        except (OSError, ValueError) as exc:
            self._error(self.new_pin, f"Could not save the new PIN\n{exc}")
            return
        self._render_pin()

    def _set_pin_required(self, enabled: bool) -> None:
        self.actions.set_pin_required(enabled)
        self._render_pin()

    def _render_pin(self) -> None:
        on = self.cfg.auth_enabled
        self._reset(self.copy_pin)
        self.pin.configure(text=" ".join(self.cfg.pin) if on else "Off",
                           text_color=ACCENT if on else MUTED)
        self.pin_detail.configure(text="A new PIN applies the next time a phone connects."
                                  if on else "Turn on Require PIN to use a code.")
        for widget in (self.copy_pin, self.new_pin, self.sw_clipboard):
            self._enable(widget, on)
        if on and self.cfg.clipboard_enabled:
            self.sw_clipboard.select()
        else:
            self.sw_clipboard.deselect()
        self.sw_clipboard.detail.configure(text=TRANSFER if on else
                                           "Require PIN is off. Transfers are unavailable.")
        if self._compact is not None:
            self._resize_idle_if_needed()

    def _resize_idle_if_needed(self) -> None:
        if self._layout_job is None:
            self._layout_job = self.root.after_idle(self._resize_idle)

    def refresh_addresses(self) -> None:
        ips = local_ipv4_addresses()
        port = self._status.port if self._status and self._status.port else self.cfg.ws_port
        endpoint = f"{ips[0]}:{port}" if ips else ""
        if self._endpoint != endpoint:
            self._reset(self.copy_addr)
        self._endpoint = endpoint
        self.address.configure(text=endpoint or "No network address")
        self._enable(self.copy_addr, bool(endpoint))
        if len(ips) == 1:
            self.more_ips.pack_forget()
        else:
            detail = ("Also available on " + ", ".join(ips[1:3]) if ips else
                      f"Port {port}\nConnect this PC to Wi-Fi or Ethernet.")
            self.more_ips.configure(text=detail)
            self.more_ips.pack(before=self.separator, fill="x", pady=(4, 0))
        if self._compact is not None:
            self._resize_idle_if_needed()

    def show_status(self, status: ServerStatus) -> None:
        if status == self._status:
            return
        port_changed = self._status is None or status.port != self._status.port
        self._status = status
        if status.state == "error":
            detail = ("Close other copies of PcRemote, then quit and reopen this app."
                      if "already in use" in status.headline else
                      "Check the error above, then quit and reopen PcRemote.")
        elif status.state == "stopped":
            detail = "Waiting for the server to restart."
        elif status.state == "starting":
            detail = "Starting the server…"
        elif status.client:
            detail = f"Connected from {status.client}."
            if self.cfg.dry_run:
                detail += " Input is simulated."
        else:
            detail = "Open PcRemote on your phone on the same Wi-Fi and choose this PC."
        self.dot.configure(fg_color=TONES[status.tone])
        self.headline.configure(text=status.headline, text_color=TONES[status.tone])
        self.subline.configure(text=detail)
        if port_changed:
            self.refresh_addresses()
