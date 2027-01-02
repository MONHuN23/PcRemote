"""The Tailscale page of the PC window (M8.3): who may connect from outside the home network.

Everything here is off until the owner turns it on and enters the phone's address. The page
takes the place of the window's normal content; the header and the bottom buttons stay.
"""
from __future__ import annotations

from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from .config import ServerConfig
from .desktop import ServerStatus
from .gui_page import SubPage

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

SETUP_HINT = ("Use the official Tailscale apps on both devices. In Tailscale, let only this phone "
              "reach this PC and port {port}. Do not open a port on your router.")
FULL_CONTROL = "Mouse and keyboard access can control your whole desktop."
LAYOUT_HINT = "Changing the display setup always needs a connection at home."


def pc_address(shared: list[str] | None) -> str | None:
    """This PC's Tailscale address, if there is exactly one candidate."""
    return shared[0] if shared is not None and len(shared) == 1 else None


def address_text(shared: list[str] | None) -> str:
    if shared is None:
        return "Looking up this PC's address..."
    if not shared:
        return "No Tailscale address on this PC. Is Tailscale running and signed in?"
    if len(shared) > 1:
        return (f"This PC has several addresses that could be Tailscale's ({', '.join(shared[:3])}). "
                "Turn off the other network, then try again.")
    return f"This PC · {shared[0]}\nIt must be the address that the Tailscale app shows for this PC."


def remote_state(cfg: ServerConfig, shared: list[str] | None, refused: str | None) -> tuple[str, bool]:
    """(one line about the remote route, True if it needs attention)."""
    if refused is not None:
        return f"A device at {refused} was refused.", True
    if not cfg.remote_enabled:
        return "Off. Phones connect at home only.", False
    if not cfg.auth_enabled:
        return "Closed while Require PIN is off.", True
    if not cfg.remote_phone:
        return "No phone is approved yet.", True
    if shared is not None and cfg.remote_address not in shared:
        return f"Closed: {cfg.remote_address} is not this PC's address now.", True
    return f"{cfg.remote_phone} may connect with the PIN.", False


class RemotePage(SubPage):
    def __init__(self, window: PcRemoteWindow, settings: Any) -> None:
        super().__init__(window, settings, icon="route", title="Tailscale")
        gw = self._gw
        self._shared: list[str] | None = None
        self._refused: str | None = None
        self._saved_note: str = ""
        content = self._card(self.frame)

        actions = window.actions
        self.sw_remote = window._switch_row(
            content, "route", "Allow remote access", "", self._cfg.remote_enabled,
            lambda on: self._apply(actions.set_remote_enabled, on))
        self.hint = window._line(content, "", gap=6)
        window._divider(content)
        addr_row = gw._frame(content)
        addr_row.pack(fill="x")
        self.copy_address = window._button(addr_row, "Copy", self._copy_pc_address,
                                           width=gw.COPY_BTN_WIDTH, height=32, icon="copy")
        self.copy_address.pack(side="right", padx=(8, 0))
        addr_texts = gw._frame(addr_row)
        addr_texts.pack(side="left", fill="x", expand=True)
        self.address = window._line(addr_texts, "", color=gw.LOGO_ICON, inset=gw.COPY_BTN_WIDTH + 16)
        window._line(content, "Approved phone address", window.f_bold, gap=10)
        window._line(content, "The phone's own address in the Tailscale app.", gap=2)
        row = gw._frame(content)
        row.pack(fill="x", pady=(6, 0))
        self.phone = ctk.CTkEntry(row, placeholder_text="100.x.y.z", height=32, corner_radius=7,
                                  font=window.f_body, fg_color=gw.CONTROL, border_color=gw.BORDER,
                                  text_color=gw.TEXT)
        if self._cfg.remote_phone:
            self.phone.insert(0, self._cfg.remote_phone)
        self.approve = window._button(row, "Approve", self._approve, width=88, height=32)
        self.approve.pack(side="right", padx=(8, 0))
        self.phone.pack(side="left", fill="x", expand=True)
        self.phone.bind("<Return>", lambda _: self._approve())
        self.state = window._line(content, "", gap=6)

        note = gw._frame(content, fg_color=gw.WARN_BG, corner_radius=7)
        note.pack(fill="x", pady=(9, 0))
        inner = gw._frame(note)
        inner.pack(fill="x", padx=8, pady=7)
        window._icon_label(inner, "shield", gw.WARNING, 15, 16, 16).pack(
            side="left", anchor="n", padx=(0, 7), pady=(1, 0))
        window._line(inner, FULL_CONTROL, window.f_small, inset=42, color=gw.WARN_TEXT)

        window._eyebrow(content, "ADDITIONAL REMOTE PERMISSIONS", gap=12)
        self.sw_clipboard = window._switch_row(
            content, "paste", "Text transfer", "Also needs Allow text transfer in Settings.",
            self._cfg.remote_clipboard_enabled,
            lambda on: self._apply(actions.set_remote_clipboard, on))
        self.sw_rename = window._switch_row(
            content, "monitor", "Display nicknames", LAYOUT_HINT, self._cfg.remote_rename_enabled,
            lambda on: self._apply(actions.set_remote_rename, on))
        self.sw_apps = window._switch_row(
            content, "apps", "Approved apps", "", self._cfg.remote_launcher_enabled,
            lambda on: self._apply(actions.set_remote_launcher, on))
        self.render()

    def _apply(self, action: Any, on: bool) -> None:
        action(on)  # a failure flips the switch back (``_switch_row``)
        if self._cfg.remote_enabled:
            self._saved_note = ""
        self.render()

    def _copy_pc_address(self) -> None:
        ip = pc_address(self._shared)
        if ip:
            self._window._copy_labels[self.copy_address] = "Copy"
            self._window._copy(ip, self.copy_address)

    def _approve(self) -> None:
        if self.approve.cget("state") != "normal":
            return
        phone = self.phone.get().strip()
        address = pc_address(self._shared)
        try:
            if phone and address is None:
                raise ValueError(address_text(self._shared))
            self._window.actions.set_remote_phone(phone, address or "" if phone else "")
        except (OSError, ValueError) as exc:
            self._window._error(self.phone, f"Could not approve this phone\n{exc}")
            return
        self._refused = None
        self._saved_note = (
            f"Saved {phone} · turn on Allow remote access to enable."
            if phone and not self._cfg.remote_enabled else ""
        )
        self.render()

    def update(self, *, shared: list[str] | None = None, status: ServerStatus | None = None) -> None:
        """News from the address lookup or from the server."""
        if shared is not None:
            self._shared = list(shared)
        if status is not None:
            self._refused = status.refused
            if status.refused is not None:
                self._saved_note = ""
        self.render()

    def render(self) -> None:
        gw, cfg = self._gw, self._cfg
        text, attention = remote_state(cfg, self._shared, self._refused)
        color = gw.WARNING if attention else gw.MUTED
        self.summary.configure(text=text, text_color=color)
        if self._refused is not None:
            state_text = text + (" If this is your phone, compare the address with the Tailscale app, "
                                 "then approve it here.")
            state_color = color
        elif self._saved_note and not cfg.remote_enabled:
            state_text = self._saved_note
            state_color = gw.ACCENT
        else:
            state_text = text
            state_color = color
        self.state.configure(text=state_text, text_color=state_color)
        self.hint.configure(text=SETUP_HINT.format(port=cfg.ws_port))
        self.address.configure(text=address_text(self._shared))
        self._window._enable(self.copy_address, pc_address(self._shared) is not None)
        pin = cfg.auth_enabled
        self.sw_remote.detail.configure(
            text="Needs an approved phone and the PIN." if pin else "Turn on Require PIN first.")
        self._window._enable(self.sw_remote, pin)
        for switch in (self.sw_clipboard, self.sw_rename):
            self._window._enable(switch, pin and cfg.remote_enabled)
        self._window._enable(self.sw_apps, pin and cfg.remote_enabled and cfg.launcher_enabled)
        self.sw_apps.detail.configure(
            text="Also allow each app separately." if cfg.launcher_enabled else
            "Turn on Approved apps in Settings first.")
