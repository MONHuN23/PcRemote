"""One logged-in phone, and which of them may be connected together (M9.8)."""
from __future__ import annotations

import asyncio
from collections.abc import Sequence
from dataclasses import dataclass, field

from websockets.asyncio.server import ServerConnection

from .cursor_watch import CursorWatch
from .net_policy import Route
from .protocol import SetAppVolumeMessage, SetBrightnessMessage, WindowActionMessage, WindowResultMessage
from .window_list import Rights, WindowRefs

Rect = tuple[int, int, int, int]
Level = SetBrightnessMessage | SetAppVolumeMessage


@dataclass(eq=False)
class Session:
    """Everything that belongs to one phone and ends with its connection."""

    conn: ServerConnection
    watch: CursorWatch
    name: str = ""
    verified: bool = False  # logged in with the PIN
    remote: bool = False  # uses the remote route
    share_id: str | None = None
    takes_turns: bool = False  # and was told so in auth_ok
    known_turn: int = 0
    sensitivity: float = 1.0
    popup_mode: str | None = None  # the phone's own choice (config message)
    clipboard: bool = False  # text transfer was offered in auth_ok
    timer_told: bool = False  # knows the timer messages
    apps_told: bool = False  # heard about the apps in auth_ok
    apps_listens: bool = False  # knows the app messages
    browser_ref: str = ""
    browser_window: tuple[int, int, int, int] | None = None
    browser_until: float = 0
    closing_tab: bool = False
    listing_tabs: bool = False
    listing_windows: bool = False
    list_rights: Rights | None = None  # on the window list, as last told; None: never asked
    refs: WindowRefs = field(default_factory=WindowRefs)  # the windows it was shown last
    window_calls: dict[str, tuple[WindowActionMessage, asyncio.Task[WindowResultMessage]]] = field(default_factory=dict)
    icon_keys: dict[str, set[str]] = field(default_factory=dict)  # the icons it was told of, by source
    holding: set[str] = field(default_factory=set)  # mouse buttons it holds down
    hold_task: asyncio.Task[None] | None = None
    drag_px: int = 0  # distance moved since a button went down
    levels: dict[type, dict[str, Level]] = field(default_factory=dict)
    locked_display: str | None = None  # id its cursor is locked to
    lock_rect: Rect | None = None
    lock_task: asyncio.Task[None] | None = None
    waiting: int = 0  # requests that wait for Windows
    working: int = 0  # those of them that are actions: they keep the turn

    @property
    def key(self) -> str:
        """The same for every connection of one phone; "" for those that never share the PC."""
        return self.share_id or ""

    @property
    def route(self) -> Route | None:
        """For the approved apps: None without the PIN."""
        return None if not self.verified else "remote" if self.remote else "lan"


def admit(new: Session, here: Sequence[Session]) -> list[Session] | None:
    """Who has to go for ``new`` (they get ``4002``). None: ``new`` is turned away instead.

    Two phones that take turns never lose their place to a third one, nor to each other. A phone
    that comes back only replaces its own old connection. In every other case the newest wins.
    """
    own = [s for s in here if new.share_id is not None and s.share_id == new.share_id]
    others = [s for s in here if s not in own]
    if new.takes_turns and len(others) <= 1 and all(s.takes_turns for s in others):
        return own
    return list(here) if len(here) < 2 else None
