"""The "Two phones" switch in the PC window, and who is connected (M9.8)."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any

from .desktop import ServerStatus

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

SWITCH = ("Two phones with the PIN can stay connected on this network and take turns. "
          "A third one has to wait.")
PIN_OFF = "Require PIN is off. A new phone replaces the connected one."


class PhonesSwitch:
    def __init__(self, window: PcRemoteWindow, parent: Any) -> None:
        self._window = window
        self.switch = window._switch_row(
            parent, "phone", "Two phones", SWITCH, self._on, window.actions.set_two_phones_enabled)
        self.render()

    @property
    def _on(self) -> bool:
        return self._window.cfg.two_phones_enabled and self._window.cfg.auth_enabled

    def render(self) -> None:
        needed = self._window.cfg.auth_enabled
        self._window._enable(self.switch, needed)
        if self._on:
            self.switch.select()
        else:
            self.switch.deselect()
        self.switch.detail.configure(text=SWITCH if needed else PIN_OFF)


def connected_from(status: ServerStatus) -> str:
    if status.phones > 1:
        return "They take turns. The first touch gets control until it pauses."
    if status.remote:
        return f"Connected from {status.client}, the approved remote phone address."
    return f"Connected from {status.client}."
