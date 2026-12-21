"""The PcRemote window: status, how to connect (IP, port, PIN) and settings switches.

Built with customtkinter (rounded cards, switches, dark title bar on Windows) in
the Android app's colours. Only :mod:`pcremote.gui` imports this module, after
customtkinter itself has imported fine.
"""
from __future__ import annotations

import logging
import socket
from collections.abc import Callable
from tkinter import font as tkfont
from tkinter import messagebox
from typing import Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from . import __version__
from .config import ServerConfig
from .desktop import ServerStatus, SettingsActions, local_ipv4_addresses

log = logging.getLogger("pcremote.gui")

BG, CARD, CARD_HI, BORDER = "#090B10", "#11151E", "#1A202E", "#273145"
ACCENT, ACCENT_HOVER, TEXT, MUTED = "#5CA9FF", "#7DBBFF", "#E6EAF2", "#98A4BC"
TONES = {"ok": "#4ADE80", "idle": ACCENT, "busy": "#FBBF24", "bad": "#FF6B7A"}
SUBLINES = {
    "ok": "From {client}. Your phone is in control.",
    "idle": "Open PcRemote on your phone (same Wi-Fi) and tap this PC.",
    "busy": "Starting the server...",
    "bad": "Close other copies of PcRemote, then quit and start it again.",
}


def _family(root: Any) -> str:
    available = set(tkfont.families(root))
    for name in ("Segoe UI Variable Text", "Segoe UI", "Inter", "DejaVu Sans"):
        if name in available:
            return name
    return "TkDefaultFont"


class PcRemoteWindow:
    def __init__(self, root: Any, cfg: ServerConfig, actions: SettingsActions,
                 on_hide: Callable[[], None], on_quit: Callable[[], None],
                 icon_image: Any | None = None) -> None:
        self.root, self.cfg, self.actions = root, cfg, actions
        self._status: ServerStatus | None = None
        fam = _family(root)
        self.f_title = ctk.CTkFont(fam, 20, "bold")
        self.f_body = ctk.CTkFont(fam, 13)
        self.f_bold = ctk.CTkFont(fam, 13, "bold")
        self.f_small = ctk.CTkFont(fam, 11)
        self.f_pin = ctk.CTkFont(fam, 34, "bold")

        root.title("PcRemote")
        root.configure(fg_color=BG)
        root.resizable(False, False)
        body = ctk.CTkFrame(root, fg_color=BG)
        body.pack(fill="both", expand=True, padx=18, pady=16)

        # header ---------------------------------------------------------------
        head = ctk.CTkFrame(body, fg_color=BG)
        head.pack(fill="x")
        ctk.CTkLabel(head, text="", image=icon_image, width=40).pack(side="left", padx=(0, 10))
        ctk.CTkLabel(head, text="PcRemote", font=self.f_title, text_color=TEXT).pack(side="left")
        tag = ctk.CTkFrame(head, fg_color=BG)
        tag.pack(side="right")
        ctk.CTkLabel(tag, text=f"v{__version__}", font=self.f_small, text_color=MUTED,
                     height=16).pack(anchor="e")
        if cfg.dry_run:
            ctk.CTkLabel(tag, text="DRY RUN", font=self.f_small, text_color=TONES["busy"],
                         height=16).pack(anchor="e")

        # status ---------------------------------------------------------------
        st = self._card(body, pady=(14, 0))
        self.dot = ctk.CTkLabel(st, text="\u25cf", font=ctk.CTkFont(fam, 22), width=22)
        self.dot.grid(row=0, column=0, rowspan=2, padx=(16, 10), pady=12)
        self.headline = ctk.CTkLabel(st, text="", font=self.f_bold, text_color=TEXT,
                                     anchor="w", justify="left", wraplength=300)
        self.headline.grid(row=0, column=1, sticky="sw", pady=(12, 0), padx=(0, 14))
        self.subline = ctk.CTkLabel(st, text="", font=self.f_small, text_color=MUTED,
                                    anchor="w", justify="left", wraplength=300)
        self.subline.grid(row=1, column=1, sticky="nw", pady=(0, 12), padx=(0, 14))

        # connect card -----------------------------------------------------------
        self._section(body, "CONNECT YOUR PHONE")
        cc = self._card(body)
        cc.grid_columnconfigure(1, weight=1)
        self._row_label(cc, 0, "This PC")
        ctk.CTkLabel(cc, text=socket.gethostname(), font=self.f_body, text_color=TEXT,
                     anchor="w").grid(row=0, column=1, columnspan=2, sticky="w", pady=(14, 2))
        self._row_label(cc, 1, "Address")
        self.address = ctk.CTkLabel(cc, text="", font=self.f_bold, text_color=TEXT, anchor="w")
        self.address.grid(row=1, column=1, sticky="w", pady=2)
        self.copy_addr = self._ghost(cc, "Copy", self._copy_address)
        self.copy_addr.grid(row=1, column=2, padx=(6, 14), pady=2)
        self.more_ips = ctk.CTkLabel(cc, text="", font=self.f_small, text_color=MUTED, anchor="w")
        self.more_ips.grid(row=2, column=1, columnspan=2, sticky="w")
        ctk.CTkFrame(cc, height=1, fg_color=BORDER).grid(
            row=3, column=0, columnspan=3, sticky="ew", padx=14, pady=(8, 6))
        self._row_label(cc, 4, "PIN")
        self.pin = ctk.CTkLabel(cc, text="", font=self.f_pin, text_color=ACCENT, anchor="w")
        self.pin.grid(row=4, column=1, sticky="w", pady=(0, 10))
        pin_btns = ctk.CTkFrame(cc, fg_color=CARD)
        pin_btns.grid(row=4, column=2, padx=(6, 14), pady=(0, 10))
        self.copy_pin = self._ghost(pin_btns, "Copy", self._copy_pin)
        self.copy_pin.pack(pady=(0, 4))
        self.new_pin = self._ghost(pin_btns, "New", self._new_pin)
        self.new_pin.pack()

        # settings card ------------------------------------------------------------
        self._section(body, "SETTINGS")
        sc = self._card(body)
        sc.grid_columnconfigure(0, weight=1)
        auto = actions.autostart
        self.sw_start = self._switch_row(
            sc, 0, "Start with Windows", "Runs quietly in the tray when you sign in",
            auto is not None and auto.is_enabled(), actions.set_autostart, enabled=auto is not None)
        self.sw_focus = self._switch_row(
            sc, 1, "Auto keyboard", "Phone keyboard pops up when you click a text field",
            cfg.focus_detection_enabled, actions.set_focus_detection)
        self.sw_pin = self._switch_row(
            sc, 2, "Require PIN", "Ask for the PIN when a phone connects",
            cfg.auth_enabled, self._set_pin_required)
        self.sw_clipboard = self._switch_row(
            sc, 3, "Allow text transfer", "PIN required. Reconnect. Trusted Wi-Fi only.",
            cfg.clipboard_enabled, lambda value: actions.set_clipboard_enabled(value),
            enabled=cfg.auth_enabled, last=True)

        # footer -----------------------------------------------------------------
        foot = ctk.CTkFrame(body, fg_color=BG)
        foot.pack(fill="x", pady=(16, 0))
        foot.grid_columnconfigure((0, 1), weight=1, uniform="b")
        ctk.CTkButton(foot, text="Hide to tray", command=on_hide, height=38, corner_radius=12,
                      font=self.f_bold, fg_color=ACCENT, hover_color=ACCENT_HOVER,
                      text_color="#06162A").grid(row=0, column=0, sticky="ew", padx=(0, 6))
        ctk.CTkButton(foot, text="Quit PcRemote", command=on_quit, height=38, corner_radius=12,
                      font=self.f_bold, fg_color=CARD_HI, hover_color=BORDER,
                      text_color=TONES["bad"]).grid(row=0, column=1, sticky="ew", padx=(6, 0))
        ctk.CTkLabel(body, text="Closing this window keeps PcRemote running in the tray.",
                     font=self.f_small, text_color=MUTED).pack(pady=(8, 0))

        self.refresh_addresses()
        self._render_pin()

    # -- building blocks ------------------------------------------------------------

    def _card(self, parent: Any, pady: tuple[int, int] = (0, 0)) -> Any:
        card = ctk.CTkFrame(parent, fg_color=CARD, corner_radius=16, border_width=1,
                            border_color=BORDER)
        card.pack(fill="x", pady=pady)
        return card

    def _section(self, parent: Any, text: str) -> None:
        ctk.CTkLabel(parent, text=text, font=self.f_small, text_color=MUTED, anchor="w",
                     height=18).pack(fill="x", padx=6, pady=(16, 6))

    def _row_label(self, parent: Any, row: int, text: str) -> None:
        ctk.CTkLabel(parent, text=text, font=self.f_body, text_color=MUTED, anchor="w",
                     width=76).grid(row=row, column=0, sticky="w", padx=(16, 8),
                                    pady=(14, 2) if row == 0 else 2)

    def _ghost(self, parent: Any, text: str, command: Callable[[], None]) -> Any:
        return ctk.CTkButton(parent, text=text, command=command, width=64, height=28,
                             corner_radius=9, font=self.f_small, fg_color=CARD_HI,
                             hover_color=BORDER, text_color=TEXT)

    def _switch_row(self, parent: Any, row: int, title: str, sub: str, value: bool,
                    apply: Callable[[bool], None], *, enabled: bool = True,
                    last: bool = False) -> Any:
        pad = (12, 12 if last else 0)
        texts = ctk.CTkFrame(parent, fg_color=CARD)
        texts.grid(row=row, column=0, sticky="w", padx=(16, 8), pady=pad)
        ctk.CTkLabel(texts, text=title, font=self.f_bold, text_color=TEXT, anchor="w",
                     height=20).pack(anchor="w")
        ctk.CTkLabel(texts, text=sub, font=self.f_small, text_color=MUTED, anchor="w",
                     height=16).pack(anchor="w")
        var = ctk.BooleanVar(value=value)
        sw = ctk.CTkSwitch(parent, text="", variable=var, width=46, switch_width=42,
                           switch_height=22, progress_color=ACCENT, button_color=TEXT,
                           button_hover_color="#FFFFFF", fg_color=BORDER,
                           state="normal" if enabled else "disabled")

        def toggled() -> None:
            want = bool(var.get())
            try:
                apply(want)
            except (OSError, ValueError) as exc:
                var.set(not want)
                messagebox.showerror("PcRemote", f"Could not change '{title}':\n{exc}",
                                     parent=self.root)

        sw.configure(command=toggled)
        sw.grid(row=row, column=1, sticky="e", padx=(8, 14), pady=pad)
        return sw

    # -- actions ----------------------------------------------------------------

    def _flash(self, button: Any, text: str) -> None:
        old = button.cget("text")
        button.configure(text=text)
        self.root.after(1200, lambda: button.configure(text=old))

    def _copy(self, text: str, button: Any) -> None:
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self._flash(button, "Copied")

    def _copy_address(self) -> None:
        self._copy(self.address.cget("text").replace(" ", ""), self.copy_addr)

    def _copy_pin(self) -> None:
        if self.cfg.auth_enabled:
            self._copy(self.cfg.pin, self.copy_pin)

    def _new_pin(self) -> None:
        try:
            self.actions.regenerate_pin()
        except (OSError, ValueError) as exc:
            messagebox.showerror("PcRemote", f"Could not save the new PIN:\n{exc}", parent=self.root)
        self._render_pin()

    def _set_pin_required(self, enabled: bool) -> None:
        self.actions.set_pin_required(enabled)
        self._render_pin()

    # -- refresh ------------------------------------------------------------------

    def _render_pin(self) -> None:
        on = self.cfg.auth_enabled
        self.sw_clipboard.configure(state="normal" if on else "disabled")
        self.pin.configure(text=" ".join(self.cfg.pin) if on else "Off",
                           text_color=ACCENT if on else MUTED)
        for b in (self.copy_pin, self.new_pin):
            b.configure(state="normal" if on else "disabled")

    def refresh_addresses(self) -> None:
        self._ips = local_ipv4_addresses() or ["(no network)"]
        port = self._status.port if self._status and self._status.port else self.cfg.ws_port
        self.address.configure(text=f"{self._ips[0]} : {port}")
        extra = self._ips[1:3]
        self.more_ips.configure(text=("also " + ", ".join(extra)) if extra else "")
        if extra:
            self.more_ips.grid()
        else:
            self.more_ips.grid_remove()

    def show_status(self, status: ServerStatus) -> None:
        if status == self._status:
            return
        port_changed = self._status is None or status.port != self._status.port
        self._status = status
        self.dot.configure(text_color=TONES[status.tone])
        self.headline.configure(text=status.headline)
        self.subline.configure(text=SUBLINES[status.tone].format(client=status.client))
        if port_changed and status.port:
            self.refresh_addresses()
