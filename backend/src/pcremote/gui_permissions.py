"""The Permissions page of the PC window: what a phone may do with the open windows (M9.1, M9.2)."""
from __future__ import annotations

from typing import TYPE_CHECKING, Any

from .config import ServerConfig
from .gui_page import SubPage

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

LIST = "Includes apps outside the approved launcher list. No launch rights."
ACTIONS = "Bring listed windows forward and move them to another display."
TITLES = "Titles may reveal private documents or sites."
PIN_FIRST = "Turn on Require PIN first."
LIST_FIRST = "Turn on List individual windows first."


def permissions_state(cfg: ServerConfig) -> str:
    if not cfg.window_list_enabled:
        return "Phones can't list open windows."
    if not cfg.auth_enabled:
        return "Closed while Require PIN is off."
    may = "list and manage open windows" if cfg.window_actions_enabled else "list open windows"
    return f"Phones with the PIN can {may}{' and read their titles' if cfg.window_titles_enabled else ', without titles'}."


class PermissionsPage(SubPage):
    def __init__(self, window: PcRemoteWindow, settings: Any) -> None:
        super().__init__(window, settings, section="OPEN WINDOWS", icon="shield", title="Permissions")
        content = self._card(self.frame)
        window._eyebrow(content, "WINDOWS · LOCAL PIN ONLY")
        self.sw_list = window._switch_row(
            content, "apps", "List individual windows", LIST, self._list_on,
            lambda on: self._apply(window.actions.set_window_list_enabled, on))
        self.sw_actions = window._switch_row(
            content, "layers", "Manage individual windows", ACTIONS, self._actions_on,
            lambda on: self._apply(window.actions.set_window_actions_enabled, on))
        self.sw_titles = window._switch_row(
            content, "info", "Show short window titles", TITLES, self._titles_on,
            lambda on: self._apply(window.actions.set_window_titles_enabled, on))
        self.render()

    @property
    def _list_on(self) -> bool:
        return self._cfg.window_list_enabled and self._cfg.auth_enabled

    @property
    def _actions_on(self) -> bool:
        return self._list_on and self._cfg.window_actions_enabled

    @property
    def _titles_on(self) -> bool:
        return self._list_on and self._cfg.window_titles_enabled

    def _apply(self, action: Any, on: bool) -> None:
        action(on)  # a failure flips the switch back (``_switch_row``)
        self.render()

    def render(self) -> None:
        self.summary.configure(text=permissions_state(self._cfg))
        first = LIST_FIRST if self._cfg.auth_enabled else PIN_FIRST
        for switch, on, needed, text, missing in (
                (self.sw_list, self._list_on, self._cfg.auth_enabled, LIST, PIN_FIRST),
                (self.sw_actions, self._actions_on, self._list_on, ACTIONS, first),
                (self.sw_titles, self._titles_on, self._list_on, TITLES, first)):
            self._window._enable(switch, needed)
            if on:
                switch.select()
            else:
                switch.deselect()
            switch.detail.configure(text=text if needed else missing)
