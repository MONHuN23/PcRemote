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
from .app_icon import make_ui_icon
from .app_profile import app_name, is_preview
from .config import ServerConfig
from .desktop import ServerStatus, SettingsActions, split_addresses
from .gui_apps import AppsPage
from .gui_display import DisplayNote, DisplayQuestion
from .gui_phones import PhonesSwitch, connected_from
from .gui_profiles import ProfilesPage
from .gui_permissions import PermissionsPage
from .gui_remote import RemotePage
from .gui_timer import TimerCard, TimerSwitch

# Palette aligned with PcRemote UI Design Reference.html
BG = "#090B10"
CARD = "#151A24"
CARD_BORDER = "#252D3B"
CARD_DIVIDER = "#2B3444"
CONNECTED_BG = "#111B1A"
CONNECTED_BORDER = "#263C35"
CONNECTED_BADGE = "#1B332A"
LOGO_BG = "#1A3557"
LOGO_BORDER = "#39699D"
LOGO_ICON = "#8BC4FF"
CONTROL = "#202735"
ROW_HOVER = "#1C2332"
BUTTON = "#273145"
DISABLED_TRACK = "#30394B"
BORDER = "#596882"
ACCENT = "#5CA9FF"
ACCENT_HOVER = "#7DBBFF"
TEXT = "#E6EAF2"
MUTED = "#98A4BC"
INK = "#06162A"
EDGE = "#72839F"
DISABLED = "#8390A8"
SELECTED = "#1A3557"
ON_SELECTED = "#D6E8FF"
PRESSED = "#4898ED"
WARNING = "#D8AD65"
WARN_BG = "#24231F"
WARN_TEXT = "#D6C5A8"
QUIT_BORDER = "#7C485B"
QUIT_HOVER = "#2A1820"
QUIT_PRESS = "#3A1E28"
SWITCH_OFF = "#596882"
TONES = {"ok": "#4ADE80", "idle": ACCENT, "busy": WARNING, "bad": "#FB7185"}
STATUS_SURFACES = {
    "ok": (CONNECTED_BG, CONNECTED_BORDER, CONNECTED_BADGE),
    "idle": (CARD, CARD_BORDER, SELECTED),
    "busy": (CARD, CARD_BORDER, "#29241B"),
    "bad": (CARD, CARD_BORDER, "#2B1B22"),
}
STATUS_ICONS = {"ok": "phone", "idle": "phone", "busy": "refresh", "bad": "info"}
TRANSFER = ("Text transfer is unencrypted and requires PIN authentication. "
            "Use trusted networks only.")
RECONNECT_NOTE = "Turning on a security setting may briefly disconnect the phone."
PIN_OFF = "PIN is off: any device on this network can control this PC."
PIN_OFF_QUESTION = ("Turn off Require PIN?\n\nAny device on this network will be able to control "
                    "this PC without asking.")
PIN_OFF_TIMER = "\n\nThe running sleep timer will be canceled."
DEFAULT_WIDTH = 480
DEFAULT_HEIGHT = 800
MIN_WIDTH = 400
MIN_HEIGHT = 500
COPY_BTN_WIDTH = 76
NEW_PIN_BTN_WIDTH = 96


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


def _frame(parent: Any, fg_color: str = "transparent", corner_radius: int = 0,
           border_width: int = 0, border_color: str | None = None) -> Any:
    kwargs: dict[str, Any] = {
        "fg_color": fg_color,
        "corner_radius": corner_radius,
        "border_width": border_width,
    }
    if border_color is not None:
        kwargs["border_color"] = border_color
    return ctk.CTkFrame(parent, **kwargs)


class PcRemoteWindow:
    def __init__(self, root: Any, cfg: ServerConfig, actions: SettingsActions,
                 on_hide: Callable[[], None], on_quit: Callable[[], None],
                 icon_image: Any | None = None) -> None:
        self.root, self.cfg, self.actions = root, cfg, actions
        self._icon, self._hide, self._quit = icon_image, on_hide, on_quit
        self._tray = True
        self._status: ServerStatus | None = None
        self._endpoint = ""
        self._ips: list[str] | None = None  # None: not looked up yet
        self.header: Any = None
        self.footer: Any = None
        self.close_detail: Any = None
        self._timers: dict[Any, str] = {}
        self._wrap: dict[Any, int] = {}
        self._images: dict[tuple[str, str, int], Any] = {}
        self._layout_job: str | None = None
        self._layout_key: tuple[Any, ...] | None = None
        self._compact: bool | None = None
        self._area: tuple[Any, ...] | None = None
        fam = _family(root)
        self.f_title = ctk.CTkFont(fam, 22, "bold")
        self.f_question = ctk.CTkFont(fam, 17, "bold")
        self.f_section = ctk.CTkFont(fam, 14, "bold")
        self.f_body = ctk.CTkFont(fam, 13)
        self.f_bold = ctk.CTkFont(fam, 13, "bold")
        self.f_button = ctk.CTkFont(fam, 12, "bold")
        self.f_small = ctk.CTkFont(fam, 11)
        self.f_eyebrow = ctk.CTkFont(fam, 10, "bold")
        self.f_pin = ctk.CTkFont(fam, 26, "bold")

        root.title(app_name())
        root.configure(fg_color=BG)
        root.resizable(True, True)
        root.grid_columnconfigure(0, weight=1)
        root.grid_rowconfigure(1, weight=1)
        width, height = self.fit_window(initial=True)

        self.scroll = ctk.CTkScrollableFrame(root, width=1, height=1, fg_color=BG,
                                             corner_radius=0, border_width=0)
        self.scroll._scrollbar.configure(width=12, button_color=DISABLED_TRACK, button_hover_color=EDGE)
        self.scroll._scrollbar.grid_configure(padx=0)
        self.scroll.grid_columnconfigure(0, weight=1)
        self.body = _frame(self.scroll)
        self.body.grid(row=1, column=0, sticky="ew")

        self._build_status_card()
        self._pairing()
        self._settings()
        self.timer_card = TimerCard(self)
        self.display_note = DisplayNote(self)
        self.question = DisplayQuestion(self, actions.answer_display_change)
        self.remote.bind_escape(root)
        self.apps.bind_escape(root)
        self.permissions.bind_escape(root)
        self.profiles.bind_escape(root)
        self._copy_labels = {self.copy_addr: "Copy", self.copy_pin: "Copy"}
        self._render_pin()
        self.show_status(ServerStatus("starting"))
        self._layout(width, height)
        root.bind("<Configure>", self._resize, add="+")
        root.bind("<Destroy>", self._destroy, add="+")

    def _ui_image(self, name: str, color: str, size: int) -> Any | None:
        key = (name, color, size)
        if key not in self._images:
            try:
                pil_img = make_ui_icon(name, color=color, size=size * 2)
                self._images[key] = ctk.CTkImage(light_image=pil_img, dark_image=pil_img,
                                                 size=(size, size))
            except ImportError:
                return None
        return self._images[key]

    def _icon_label(self, parent: Any, name: str, color: str, size: int,
                    width: int | None = None, height: int | None = None) -> Any:
        img = self._ui_image(name, color, size)
        return ctk.CTkLabel(
            parent, text="", image=img,
            width=width if width is not None else size,
            height=height if height is not None else size,
        )

    def _build_status_card(self) -> None:
        card = _frame(self.body, fg_color=CARD, corner_radius=10,
                      border_width=1, border_color=CARD_BORDER)
        card.pack(fill="x")
        self.status_card = card
        row = _frame(card)
        row.pack(fill="x", padx=12, pady=11)

        self.status_badge = _frame(row, fg_color=SELECTED, corner_radius=10)
        self.status_badge.configure(width=32, height=32)
        self.status_badge.pack_propagate(False)
        self.status_badge.pack(side="left", padx=(0, 10))
        self.status_icon = self._icon_label(self.status_badge, "phone", ACCENT, 18, 32, 32)
        self.status_icon.place(relx=0.5, rely=0.5, anchor="center")

        self.dot = ctk.CTkFrame(row, width=8, height=8, corner_radius=4, fg_color=ACCENT)
        self.dot.pack(side="right", padx=(10, 0))

        texts = _frame(row)
        texts.pack(side="left", fill="x", expand=True)
        self.headline = self._line(texts, "", self.f_bold, inset=64)
        self.subline = self._line(texts, "", gap=2, inset=64)

    def fit_window(self, initial: bool = False) -> tuple[int, int]:
        root = self.root
        scale = root._get_window_scaling()
        left, top, right, bottom = _work_area(root)
        # Native resize borders and caption, plus 16 logical units on each side.
        max_w = max(1, int((right - left) / scale) - 48)
        max_h = max(1, int((bottom - top) / scale) - 80)
        root.minsize(min(MIN_WIDTH, max_w), min(MIN_HEIGHT, max_h))
        self._area = left, top, right, bottom, scale
        w = min(DEFAULT_WIDTH if initial else round(root.winfo_width() / scale), max_w)
        h = min(DEFAULT_HEIGHT if initial else round(root.winfo_height() / scale), max_h)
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
        margin = max(14, (width - 611) // 2)
        inner = width - 2 * margin - 12
        card_inner = inner - 24
        self.scroll.grid(row=1, column=0, sticky="nsew", padx=margin, pady=12 if compact else 0)
        if not compact:
            self.header.grid(row=0, column=0, sticky="ew", padx=(margin, margin + 12), pady=(12, 10))
            self.footer.grid(row=2, column=0, sticky="ew", padx=(margin, margin + 12), pady=(9, 10))

        for value, buttons, font, btn_reserve in self._pairs:
            stacked = card_inner < font.measure(value.cget("text")) + btn_reserve + 16
            buttons.grid(row=int(stacked), column=int(not stacked),
                         columnspan=2 if stacked else 1,
                         sticky="w" if stacked else "e",
                         padx=(0 if stacked else 12, 0), pady=(8 if stacked else 0, 0))
            self._wrap[value] = 0 if stacked else btn_reserve + 12

        pin_stacked = card_inner < self.f_pin.measure(self.pin.cget("text")) + (
            COPY_BTN_WIDTH + NEW_PIN_BTN_WIDTH + 22)
        horizontal_pin = (not pin_stacked) or card_inner >= 200
        self.copy_pin.grid(row=0, column=0, sticky="w")
        self.new_pin.grid(
            row=0 if horizontal_pin else 1,
            column=1 if horizontal_pin else 0,
            padx=(6 if horizontal_pin else 0, 0),
            pady=(0 if horizontal_pin else 6, 0),
            sticky="ew",
        )

        narrow = inner < 304
        if narrow:
            self.footer.grid_columnconfigure(0, weight=1, uniform="")
            self.footer.grid_columnconfigure(1, weight=0, uniform="")
            self.hide.grid(row=0, column=0, columnspan=2, sticky="ew", padx=0)
            self.quit.grid(row=1, column=0, columnspan=2, sticky="ew", padx=0, pady=(6, 0))
        else:
            self.footer.grid_columnconfigure(0, weight=1, uniform="")
            self.footer.grid_columnconfigure(1, weight=0, uniform="")
            self.hide.grid(row=0, column=0, columnspan=1, sticky="ew", padx=(0, 8))
            self.quit.grid(row=0, column=1, columnspan=1, sticky="e", padx=0, pady=0)

        for label, inset in self._wrap.items():
            base = inner if label is self.close_detail else card_inner
            label.configure(wraplength=max(1, base - inset - 2))

    def _card(self, gap: int = 0) -> tuple[Any, Any]:
        card = _frame(self.body, fg_color=CARD, corner_radius=10,
                      border_width=1, border_color=CARD_BORDER)
        card.pack(fill="x", pady=(gap, 0))
        content = _frame(card)
        content.pack(fill="x", padx=12, pady=10)
        return card, content

    def _card_header(self, parent: Any, icon_name: str, title: str) -> None:
        row = _frame(parent)
        row.pack(fill="x")
        self._icon_label(row, icon_name, MUTED, 14, 16, 16).pack(side="left", padx=(0, 7))
        self._line(row, title, self.f_section, inset=24)

    def _divider(self, parent: Any, pady: tuple[int, int] = (8, 8)) -> Any:
        sep = tk.Frame(parent, height=1, background=CARD_DIVIDER, borderwidth=0)
        sep.pack(fill="x", pady=pady)
        return sep

    def _line(self, parent: Any, text: str, font: Any = None, gap: int = 0,
              inset: int = 0, color: str | None = None) -> Any:
        text_color = color if color is not None else (TEXT if font else MUTED)
        line = ctk.CTkLabel(parent, text=text, font=font or self.f_small, height=1, width=1,
                            text_color=text_color, anchor="w", justify="left")
        line.pack(fill="x", pady=(gap, 0))
        self._wrap[line] = inset
        return line

    def _pairing(self) -> None:
        self.connection_card, card = self._card(9)
        self._card_header(card, "link", "Connection")

        pc_row = _frame(card)
        pc_row.pack(fill="x", pady=(8, 0))
        pc_row.grid_columnconfigure(0, weight=1)
        pc_texts = _frame(pc_row)
        pc_texts.grid(row=0, column=0, sticky="ew")
        self._line(pc_texts, "PC name", inset=28)
        self.hostname = self._line(pc_texts, socket.gethostname(), self.f_bold, gap=2, inset=28)
        self._icon_label(pc_row, "monitor", MUTED, 18, 20, 20).grid(
            row=0, column=1, padx=(8, 0), sticky="e")

        self._divider(card)
        self._pairs: list[tuple[Any, Any, Any, int]] = []

        def pair(title: str, font: Any, reserve: int,
                 icon_name: str | None = None, top_gap: int = 0) -> tuple[Any, Any]:
            row = _frame(card)
            row.pack(fill="x", pady=(top_gap, 0))
            row.grid_columnconfigure(0, weight=1)
            texts = _frame(row)
            texts.grid(row=0, column=0, sticky="ew")
            if icon_name is not None:
                lbl_row = _frame(texts)
                lbl_row.pack(fill="x")
                self._icon_label(lbl_row, icon_name, MUTED, 13, 14, 14).pack(
                    side="left", padx=(0, 5))
                self._line(lbl_row, title, inset=20)
            else:
                self._line(texts, title)
            value = self._line(texts, "", font, gap=2, inset=reserve + 12)
            buttons = _frame(row)
            self._pairs.append((value, buttons, font, reserve))
            return value, buttons

        self.address, group = pair("Network address", self.f_bold, COPY_BTN_WIDTH)
        self.copy_addr = self._button(group, "Copy", self._copy_address,
                                      width=COPY_BTN_WIDTH, height=32, icon="copy")
        self.copy_addr.grid(row=0, column=0)
        self.more_ips = self._line(card, "", gap=4)
        self.separator = self._divider(card)
        self.pin, group = pair("Pairing PIN", self.f_pin,
                               COPY_BTN_WIDTH + NEW_PIN_BTN_WIDTH + 6,
                               icon_name="lock")
        self.copy_pin = self._button(group, "Copy", self._copy_pin,
                                     width=COPY_BTN_WIDTH, height=32, icon="copy")
        self.copy_pin.grid(row=0, column=0)
        self.new_pin = self._button(group, "New PIN", self._new_pin,
                                    width=NEW_PIN_BTN_WIDTH, height=32, icon="refresh")
        self.new_pin.grid(row=0, column=1, padx=(6, 0))
        self.pin_detail = self._line(card, "", gap=4)

    def _eyebrow(self, parent: Any, text: str, gap: int = 8) -> Any:
        label = self._line(parent, text, self.f_eyebrow, gap=gap, color=MUTED)
        return label

    def _settings(self) -> None:
        self.settings_card, settings = self._card(9)
        self._card_header(settings, "settings", "Settings")

        self.general_eyebrow = self._eyebrow(settings, "GENERAL", gap=8)
        auto = self.actions.autostart
        start_detail = (
            "Disabled in preview build so production startup is untouched."
            if is_preview() else "Unavailable on this system."
        )
        self.sw_start = self._switch_row(
            settings, "power", "Start with Windows", start_detail,
            auto is not None and auto.is_enabled(), self.actions.set_autostart)
        self._enable(self.sw_start, auto is not None)
        self.sw_focus = self._switch_row(
            settings, "keyboard", "Auto keyboard",
            "Open the phone keyboard when typing on PC.",
            self.cfg.focus_detection_enabled, self.actions.set_focus_detection)

        self._divider(settings, pady=(7, 0))
        self.security_eyebrow = self._eyebrow(settings, "SECURITY & PRIVACY", gap=8)
        self.sw_pin = self._switch_row(
            settings, "shield", "Require PIN",
            "Authenticate new phone connections.",
            self.cfg.auth_enabled, self._set_pin_required)
        self.phones = PhonesSwitch(self, settings)
        self.sw_clipboard = self._switch_row(
            settings, "paste", "Allow text transfer",
            "Unencrypted · requires PIN.",
            self.cfg.clipboard_enabled,
            self._set_clipboard_enabled)

        # Styled warning callout for unencrypted text transfer (shown dynamically when enabled)
        self.transfer_warning = _frame(settings, fg_color=WARN_BG, corner_radius=7)
        warn_row = _frame(self.transfer_warning)
        warn_row.pack(fill="x", padx=8, pady=7)
        self._icon_label(warn_row, "shield", WARNING, 15, 16, 16).pack(
            side="left", anchor="n", padx=(0, 7), pady=(1, 0))
        self.transfer_warning_label = self._line(
            warn_row, TRANSFER, self.f_small, inset=42, color=WARN_TEXT)

        # Info note belongs right under SECURITY & PRIVACY where it applies.
        self.restart_note = _frame(settings)
        self.restart_note.pack(fill="x", pady=(7, 0))
        self._icon_label(self.restart_note, "info", MUTED, 14, 15, 15).pack(
            side="left", anchor="n", padx=(0, 7), pady=(1, 0))
        self.restart_note_label = self._line(
            self.restart_note, RECONNECT_NOTE, self.f_small, inset=24, color=MUTED)

        self._divider(settings, pady=(7, 0))
        self.controls_eyebrow = self._eyebrow(settings, "PC CONTROLS & ACCESS", gap=8)
        self.timer = TimerSwitch(self, settings)
        self.profiles = ProfilesPage(self, settings)
        self.apps = AppsPage(self, settings)
        self.permissions = PermissionsPage(self, settings)
        self.remote = RemotePage(self, settings)

    def _switch_row(self, parent: Any, icon_name: str, title: str, sub: str, value: bool,
                    apply: Callable[[bool], None]) -> Any:
        row = _frame(parent, corner_radius=7)
        row.pack(fill="x", pady=(5, 1))
        inner = _frame(row)
        inner.pack(fill="x", padx=4, pady=3)
        icon_lbl = self._icon_label(inner, icon_name, MUTED, 18, 20, 20)
        icon_lbl.pack(side="left", padx=(0, 9))

        switch_value = tk.IntVar(master=row, value=int(value))
        sw = ctk.CTkSwitch(
            inner, text="", width=42, height=28, switch_width=40, switch_height=22,
            border_width=2, button_length=0, border_color="transparent",
            progress_color=ACCENT, fg_color=SWITCH_OFF,
            button_color=ON_SELECTED if value else MUTED,
            button_hover_color=TEXT, variable=switch_value,
        )

        def sync_colors(*_: Any) -> None:
            enabled = sw.cget("state") != "disabled"
            on = bool(switch_value.get())
            if not enabled:
                sw.configure(border_color="transparent", fg_color=DISABLED_TRACK,
                             progress_color=DISABLED_TRACK, button_color=DISABLED)
            elif on:
                sw.configure(border_color="transparent", fg_color=SWITCH_OFF,
                             progress_color=ACCENT, button_color=ON_SELECTED)
            else:
                sw.configure(border_color="transparent", fg_color=SWITCH_OFF,
                             progress_color=ACCENT, button_color=MUTED)

        switch_value.trace_add("write", sync_colors)
        sw.pack(side="right", padx=(8, 0))
        sw._text_label.grid_remove()
        sw._canvas.grid(columnspan=3)

        texts = _frame(inner)
        texts.pack(fill="x", expand=True)
        sw.icon_label = icon_lbl
        sw.title = self._line(texts, title, self.f_bold, inset=86)
        sw.detail = self._line(texts, sub, gap=2, inset=86)
        sw._row_frame = row
        if value:
            sw.select()
        sync_colors()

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

        def click_row(_: Any = None) -> None:
            if sw.cget("state") != "disabled":
                sw.toggle()

        def hover(active: bool) -> None:
            if sw.cget("state") == "disabled":
                row.configure(fg_color="transparent")
            else:
                row.configure(fg_color=ROW_HOVER if active else "transparent")

        sw.configure(command=toggled)
        for target in (row, inner, texts, sw.title, sw.detail, icon_lbl):
            target.bind("<Button-1>", click_row)
            target.bind("<Enter>", lambda _: hover(True), add="+")
            target.bind("<Leave>", lambda _: hover(False), add="+")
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
        self.header = _frame(parent, fg_color=BG)
        self.footer = _frame(parent, fg_color=BG)
        if compact:
            self.header.grid(row=0, column=0, sticky="ew", pady=(0, 10))
            self.footer.grid(row=2, column=0, sticky="ew", pady=(10, 0))

        if self._icon is not None:
            ctk.CTkLabel(self.header, image=self._icon, text="", width=40, height=40).pack(
                side="left", padx=(0, 10))
        else:
            logo = _frame(self.header, fg_color=LOGO_BG, corner_radius=10,
                          border_width=1, border_color=LOGO_BORDER)
            logo.configure(width=40, height=40)
            logo.pack_propagate(False)
            logo.pack(side="left", padx=(0, 10))
            self._icon_label(logo, "device", LOGO_ICON, 24, 40, 40).place(
                relx=0.5, rely=0.5, anchor="center")

        brand = _frame(self.header)
        brand.pack(side="left", fill="x", expand=True)
        ctk.CTkLabel(brand, text=app_name(), font=self.f_title, height=26,
                     text_color=TEXT, anchor="w").pack(anchor="w")
        ctk.CTkLabel(brand, text="Your PC, at your fingertips.", font=self.f_small,
                     height=14, text_color=MUTED, anchor="w").pack(anchor="w")

        tag = _frame(self.header)
        tag.pack(side="right", padx=(8, 0))
        ctk.CTkLabel(tag, text=f"v{__version__}", font=self.f_small, text_color=MUTED,
                     height=14).pack(anchor="e")
        if is_preview():
            ctk.CTkLabel(tag, text="PREVIEW", font=self.f_eyebrow, text_color=ACCENT,
                         height=14).pack(anchor="e", pady=(2, 0))
        if self.cfg.dry_run:
            ctk.CTkLabel(tag, text="DRY RUN", font=self.f_eyebrow, text_color=WARNING,
                         height=14).pack(anchor="e", pady=(2, 0))

        self.hide = self._button(self.footer, "Hide to tray", self._hide,
                                 primary=True, height=36, icon="chevdown")
        self.quit = self._button(self.footer, "Quit Preview" if is_preview() else "Quit PcRemote", self._quit,
                                 outline_danger=True, width=132, height=36, icon="power")
        self.close_detail = ctk.CTkLabel(
            self.footer, text="", height=1, width=1,
            text_color=MUTED, font=self.f_small, anchor="center", justify="center")
        self.close_detail.grid(row=2, column=0, columnspan=2, sticky="ew", pady=(6, 0))
        self._wrap[self.close_detail] = 0
        self.set_tray_available(self._tray)

    def set_tray_available(self, available: bool) -> None:
        self._tray = available
        self.hide.configure(text="Hide to tray" if available else "Minimize")
        self.close_detail.configure(
            text=f"Closing the window keeps {app_name()} running."
            if available else "Closing this window minimizes it to the taskbar.")
        if self.actions.autostart is not None:
            self.sw_start.detail.configure(
                text="Launch silently in the system tray."
                if available else "Starts when you sign in. The window stays visible without a tray.")

    def _button(self, parent: Any, text: str, action: Callable[[], None],
                primary: bool = False, outline_danger: bool = False,
                width: int = 124, height: int = 32, icon: str | None = None) -> Any:
        if primary:
            fg = ACCENT
            hover = ACCENT_HOVER
            color = INK
            border_w = 0
            border_c = ACCENT
            press_fg, press_text = PRESSED, INK
        elif outline_danger:
            fg = "transparent"
            hover = QUIT_HOVER
            color = TONES["bad"]
            border_w = 1
            border_c = QUIT_BORDER
            press_fg, press_text = QUIT_PRESS, TONES["bad"]
        else:
            fg = CONTROL
            hover = SELECTED
            color = TEXT
            border_w = 0
            border_c = ACCENT
            press_fg, press_text = SELECTED, ON_SELECTED

        enabled_img = self._ui_image(icon, color, 14) if icon else None
        disabled_img = self._ui_image(icon, DISABLED, 14) if icon else None

        button = ctk.CTkButton(
            parent, text=text, command=action, width=width, height=height,
            corner_radius=7, font=self.f_button, fg_color=fg,
            hover_color=hover, border_width=border_w, border_color=border_c,
            text_color=color, text_color_disabled=DISABLED,
            image=enabled_img, compound="left",
        )
        button._base_fg = fg
        button._base_text = color
        button._base_border = border_c
        button._base_border_width = border_w
        button._enabled_image = enabled_img
        button._disabled_image = disabled_img

        def press(_: Any) -> None:
            if button.cget("state") == "normal":
                button.configure(fg_color=press_fg, text_color=press_text)

        def release(_: Any) -> None:
            if button.cget("state") == "normal":
                button.configure(fg_color=fg, text_color=color)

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
                if active:
                    widget.configure(border_width=2, border_color=ACCENT)
                else:
                    widget.configure(
                        border_width=getattr(widget, "_base_border_width", 0),
                        border_color=getattr(widget, "_base_border", ACCENT),
                    )
            else:
                bg = widget._bg_canvas
                bg.delete("focus")
                if active:
                    stroke = max(2, round(2 * self.root._get_window_scaling()))
                    bg.create_rectangle(1, 1, bg.winfo_width() - 1, bg.winfo_height() - 1,
                                        outline=ACCENT, width=stroke, tags="focus")
            if active and str(widget).startswith(str(self.scroll)):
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
            base_fg = getattr(widget, "_base_fg", CONTROL)
            widget.configure(fg_color=base_fg if enabled else DISABLED_TRACK)
            img = getattr(widget, "_enabled_image", None) if enabled else getattr(
                widget, "_disabled_image", None)
            if img is not None:
                widget.configure(image=img)
        else:
            on = bool(widget.get())
            widget.title.configure(text_color=TEXT if enabled else DISABLED)
            row_frame = getattr(widget, "_row_frame", None)
            if row_frame is not None:
                if not enabled:
                    row_frame.configure(fg_color="transparent")
                cursor = "hand2" if enabled else ""
                for target in (row_frame, widget.title, widget.detail, widget.icon_label):
                    try:
                        target.configure(cursor=cursor)
                    except tk.TclError:
                        pass
            if not enabled:
                widget.configure(fg_color=DISABLED_TRACK, border_color="transparent",
                                 progress_color=DISABLED_TRACK, button_color=DISABLED)
            else:
                widget.configure(
                    fg_color=SWITCH_OFF,
                    border_color="transparent",
                    progress_color=ACCENT,
                    button_color=ON_SELECTED if on else MUTED,
                )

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
        if not self.cfg.auth_enabled or not self.timer_card.allows_new_pin():
            return
        try:
            self.actions.regenerate_pin()
        except (OSError, ValueError) as exc:
            self._error(self.new_pin, f"Could not save the new PIN\n{exc}")
            return
        self._render_pin()

    def _set_clipboard_enabled(self, enabled: bool) -> None:
        self.actions.set_clipboard_enabled(enabled)
        self._render_clipboard_notice()

    def _render_clipboard_notice(self) -> None:
        on = self.cfg.auth_enabled
        active = on and self.cfg.clipboard_enabled
        self.sw_clipboard.detail.configure(
            text=("Enable clipboard transfers between devices." if active
                  else "Unencrypted · requires PIN." if on
                  else "Require PIN is off. Transfers are unavailable."))
        if active:
            if not self.transfer_warning.winfo_manager():
                self.transfer_warning.pack(fill="x", pady=(7, 0), before=self.restart_note)
        elif self.transfer_warning.winfo_manager():
            self.transfer_warning.pack_forget()

    def _set_pin_required(self, enabled: bool) -> None:
        question = PIN_OFF_QUESTION + (PIN_OFF_TIMER if self.timer_card.timer is not None else "")
        if not enabled and not messagebox.askyesno(
                "PcRemote", question, icon="warning", default="no", parent=self.root):
            self.sw_pin.select()
            return
        self.actions.set_pin_required(enabled)
        self._render_pin()

    def _render_pin(self) -> None:
        on = self.cfg.auth_enabled
        self._reset(self.copy_pin)
        self.pin.configure(text=" ".join(self.cfg.pin) if on else "Off",
                           text_color=ACCENT if on else MUTED)
        self.pin_detail.configure(text="A new PIN disconnects the current phone." if on else PIN_OFF,
                                  text_color=MUTED if on else WARNING)
        for widget in (self.copy_pin, self.new_pin, self.sw_clipboard):
            self._enable(widget, on)
        if on and self.cfg.clipboard_enabled:
            self.sw_clipboard.select()
        else:
            self.sw_clipboard.deselect()
        self._render_clipboard_notice()
        self.phones.render()
        self.timer.render()
        self.apps.render()
        self.permissions.render()
        self.remote.render()
        if self._compact is not None:
            self._resize_idle_if_needed()

    def forget_lines(self, parent: Any) -> None:
        """Before ``parent`` is destroyed: its texts no longer follow the window's width."""
        inside = str(parent) + "."
        for label in [label for label in self._wrap if str(label).startswith(inside)]:
            del self._wrap[label]

    def wrap_lines(self) -> None:
        """After new texts were added."""
        self._layout_key = None
        self._resize_idle_if_needed()

    def _resize_idle_if_needed(self) -> None:
        if self._layout_job is None:
            self._layout_job = self.root.after_idle(self._resize_idle)

    def refresh_addresses(self, ips: list[str]) -> None:
        """Show the PC's addresses, found by a thread in ``gui.py``."""
        home, shared = split_addresses(ips)
        self.remote.update(shared=shared)
        if home != self._ips:
            self._ips = home
            self._render_addresses()

    def _render_addresses(self) -> None:
        ips = self._ips or []
        port = self._status.port if self._status and self._status.port else self.cfg.ws_port
        endpoint = f"{ips[0]}:{port}" if ips else ""
        if self._endpoint != endpoint:
            self._reset(self.copy_addr)
        self._endpoint = endpoint
        self.address.configure(text=endpoint or (
            "Looking up..." if self._ips is None else "No network address"))
        self._enable(self.copy_addr, bool(endpoint))
        if len(ips) == 1 or self._ips is None:
            self.more_ips.pack_forget()
        else:
            detail = ("Other interfaces: " + ", ".join(ips[1:3]) if ips else
                      f"Port {port}\nConnect this PC to Wi-Fi or Ethernet.")
            self.more_ips.configure(text=detail)
            self.more_ips.pack(before=self.separator, fill="x", pady=(4, 0))
        if self._compact is not None:
            self._resize_idle_if_needed()

    def show_status(self, status: ServerStatus) -> None:
        if status == self._status:
            return
        port_changed = self._status is None or status.port != self._status.port
        if self._status is None or status.display_note != self._status.display_note:
            self.display_note.show(status.display_note)
        self.timer_card.show(status.timer)
        self.timer.show_last(status.timer_last)
        self.question.show(status.trial)
        self.remote.update(status=status)
        self.profiles.update(status)
        self._status = status
        if status.state == "error":
            detail = ("Close other copies of PcRemote. This one tries again by itself."
                      if "already in use" in status.headline else
                      "Check the error above. PcRemote tries again by itself.")
        elif status.state == "stopped":
            detail = "Waiting for the server to restart."
        elif status.state == "starting":
            detail = "Starting the server…"
        elif status.client:
            detail = connected_from(status)
            if self.cfg.dry_run:
                detail += " Input is simulated."
        elif not status.discovery:
            detail = "Automatic search is unavailable. Enter the address below in the phone app."
        else:
            detail = "Open PcRemote on your phone on the same Wi-Fi and choose this PC."
        tone = status.tone
        accent = TONES[tone]
        card_bg, card_border, badge_bg = STATUS_SURFACES[tone]
        self.status_card.configure(fg_color=card_bg, border_color=card_border)
        self.status_badge.configure(fg_color=badge_bg)
        self.status_icon.configure(image=self._ui_image(STATUS_ICONS[tone], accent, 18))
        self.dot.configure(fg_color=accent)
        self.headline.configure(text=status.headline, text_color=accent)
        self.subline.configure(text=detail)
        if port_changed:
            self._render_addresses()
