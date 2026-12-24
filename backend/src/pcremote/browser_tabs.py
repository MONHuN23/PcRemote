"""Browser tabs with sound: what a Chromium tab's accessible name says about the tab.

The OS-independent part of the phone's Jump list: name parsing, finding a listed tab
again, the ``BrowserTabs`` seam (Windows side: ``win32_tab_list.py``) and the demo tabs
of ``--dry-run``.
"""
from __future__ import annotations

import re
import unicodedata
from collections.abc import Callable, Container, Sequence
from dataclasses import dataclass, replace
from typing import TYPE_CHECKING, NamedTuple, Protocol

from .display_backend import MOCK_DISPLAYS, display_center, display_rect

if TYPE_CHECKING:
    from .media import VideoWindow

# Chromium appends these after the page title, translated, as "<title> - <text>" (en) or
# "<title> – <text>" (hu, de). A fullscreen Brave window adds " -- Brave". Order: split view, group, pinned, ONE alert, inactive/memory.
_PLAYING = ("audio playing", "hanglejátszás", "audiowiedergabe")
_MUTED = ("audio muted", "hang kikapcsolva", "stummgeschaltet")
_PIP = ("video playing in picture-in-picture mode",
        "a videó lejátszása kép a képben módban történik",
        "video wird im bild-im-bild-modus abgespielt")
_STATES = {**dict.fromkeys(_PLAYING, "playing"), **dict.fromkeys(_MUTED, "muted"),
           **dict.fromkeys(_PIP, "playing")}
_MARKER = re.compile(r" [-–] (" + "|".join(map(re.escape, _STATES)) + r")(?= (?:[-–]|--) |$)", re.IGNORECASE)
_BEFORE_ALERT = re.compile(
    r" [-–] (?:pinned|kitűzve|angepinnt|part of unnamed group|név nélküli csoport tagja"
    r"|teil einer unbenannten gruppe|part of group .+|a\(z\) .+ csoport része|teil der gruppe .+)$",
    re.IGNORECASE)
_UNREAD = re.compile(r"^\(\d+\+?\) ")


def normalized_title(title: str) -> str:
    return " ".join(unicodedata.normalize("NFC", title).casefold().split())


def tab_title_matches(tab_name: str, media_title: str) -> bool:
    """Locale-agnostic tab-title matcher stripping leading ``(N+) `` counters."""
    raw, title = normalized_title(tab_name), normalized_title(media_title)
    if not raw or not title:
        return False

    def matches(value: str) -> bool:
        return value == title or value.startswith((title + " - ", title + " — ", title + " – "))

    return matches(raw) or matches(_UNREAD.sub("", raw))


def parse_tab_name(name: str) -> tuple[str, str | None]:
    """``(page title, "playing" | "muted" | None)``. None = no known sound marker."""
    hits = list(_MARKER.finditer(name))
    if not hits:
        return name.strip(), None
    title, state = name[:hits[-1].start()], _STATES[hits[-1].group(1).casefold()]
    while (shorter := _BEFORE_ALERT.sub("", title)) != title:
        title = shorter
    return _UNREAD.sub("", title).strip(), state


@dataclass(frozen=True)
class RawTab:
    """One tab as read from UI Automation (worker thread only)."""

    hwnd: int
    index: int  # position in its window, for equal titles
    name: str
    selected: bool
    icon_visible: bool = False  # the speaker/alert button on the tab
    runtime_id: tuple[int, ...] = ()
    app: str = ""


def sounding_tabs(tabs: Sequence[RawTab]) -> list[tuple[RawTab, str, str]]:
    """``[(tab, title, state)]`` of the tabs with sound.

    The visible tab icon is only trusted when no name has a known marker (a browser language
    that isn't in the table): it also stands for camera, screen sharing and so on.
    """
    parsed = [(t, *parse_tab_name(t.name)) for t in tabs]
    known = [(t, title, state) for t, title, state in parsed if state is not None]
    return known or [(t, title, "playing") for t, title, _ in parsed if t.icon_visible]


def refind(wanted: RawTab, now: Sequence[RawTab]) -> RawTab | None:
    """The listed tab in a fresh scan of its window; None instead of a guess."""
    if wanted.runtime_id:
        same = [t for t in now if t.runtime_id == wanted.runtime_id]
        if len(same) == 1:
            return same[0]
    title = parse_tab_name(wanted.name)[0]
    same = [t for t in now if parse_tab_name(t.name)[0] == title]
    if len(same) > 1:
        same = [t for t in same if parse_tab_name(t.name)[1] is not None] or same
    if len(same) > 1:
        same = [t for t in same if t.index == wanted.index]
    return same[0] if len(same) == 1 else None


def tab_of_session(tabs: Sequence[RawTab], app: str, title: str) -> RawTab | None:
    """The tab behind a browser's *playing* media session; None instead of a guess.

    The title decides if one tab has it. Sound decides between several tabs with that title,
    and when no tab has it (a site may tell Windows another title than the page's).
    """
    mine = [t for t in tabs if t.app == app]
    same = [t for t in mine if tab_title_matches(t.name, title)]
    if len(same) == 1:
        return same[0]
    loud = [t for t, _, state in sounding_tabs(same or mine) if state == "playing"]
    return loud[0] if len(loud) == 1 else None


# ---- seam ------------------------------------------------------------------------

@dataclass(frozen=True)
class TabJump:
    """A tab that was selected in its window; next: cursor, foreground, page focus."""

    hwnd: int
    center: tuple[int, int]  # of the window's display
    was_selected: bool
    window: VideoWindow | None = None  # for fullscreen


class TabScan(NamedTuple):
    tabs: list[RawTab]
    searched: bool  # every tab strip was read to the end
    # A minimized or fullscreen window has no tab strip: its background tabs can't be seen.
    hidden: bool = False


class BrowserTabs(Protocol):
    """Blocking access to the tabs of the open browsers (always called from one thread)."""

    apps: frozenset[str]  # names of the browsers it knows, as in ``MediaSession.app``

    def scan(self) -> TabScan:
        """Every tab that can be seen now."""

    def select(self, tab: RawTab) -> RawTab | None:
        """Find ``tab`` again and show it in its window. Returns the tab as it was just before
        (its title may have changed since the scan), None if it is gone or ambiguous."""

    def monitor(self, hwnd: int) -> tuple[tuple[int, int], tuple[int, int, int, int]] | None:
        """(centre, rectangle) of the display with this window."""

    def activate(self, hwnd: int) -> bool: ...

    def focus_page(self, hwnd: int) -> bool:
        """Move the keyboard focus from the address bar etc. into the page."""

    def video_window(self, tab: RawTab) -> VideoWindow | None: ...

    # Inside the visible page, only after the user asked for fullscreen:

    def press_fullscreen(self, hwnd: int, skip: Container[tuple[int, ...]],
                         allowed: Callable[[], bool]) -> tuple[int, ...] | None:
        """Press the player's fullscreen button and return its id; None if there is none except
        those in ``skip``. ``allowed`` is asked right before the press."""

    def player_area(self, hwnd: int) -> tuple[int, int, int, int] | None: ...

    def focus_player(self, hwnd: int) -> bool:
        """Give the embedded page with the player the keyboard focus; False if there is none."""


# ---- dry run ---------------------------------------------------------------------

class _DemoWindow:
    def __init__(self, page: int, full: set[int]) -> None:
        self.page, self._full = page, full

    def activate(self) -> bool:
        return True

    def is_foreground(self) -> bool:
        return True

    def fullscreen_state(self) -> bool | None:
        return self.page in self._full


class DemoBrowserTabs:
    """Two browser windows with three videos on two of the ``--dry-run`` displays."""

    apps = frozenset({"PcRemote demo"})

    def __init__(self) -> None:
        self._full: set[int] = set()
        self._displays = {1: MOCK_DISPLAYS[0], 2: MOCK_DISPLAYS[2]}
        self._tabs = [
            RawTab(1, 0, "Rain sounds for deep sleep - YouTube - Audio muted", True, app="Brave"),
            RawTab(2, 0, "Aurora borealis in 4K - YouTube - Audio playing", True, app="Brave"),
            RawTab(2, 1, "Football highlights, matchday 14: all the goals - YouTube - Audio playing",
                   False, app="Brave"),
            RawTab(2, 2, "Tomato soup recipe", False, app="Brave"),
        ]

    def scan(self) -> TabScan:
        return TabScan(list(self._tabs), True)

    def select(self, tab: RawTab) -> RawTab | None:
        found = refind(tab, [t for t in self._tabs if t.hwnd == tab.hwnd])
        if found is not None:
            if not found.selected:
                self._full.discard(found.hwnd)
            self._tabs = [replace(t, selected=t == found) if t.hwnd == found.hwnd else t
                          for t in self._tabs]
        return found

    def monitor(self, hwnd: int) -> tuple[tuple[int, int], tuple[int, int, int, int]] | None:
        display = self._displays[hwnd]
        return display_center(display), display_rect(display)

    def activate(self, hwnd: int) -> bool:
        return True

    def focus_page(self, hwnd: int) -> bool:
        return True

    def video_window(self, tab: RawTab) -> VideoWindow | None:
        return _DemoWindow(tab.hwnd, self._full)

    def press_fullscreen(self, hwnd: int, skip: Container[tuple[int, ...]],
                         allowed: Callable[[], bool]) -> tuple[int, ...] | None:
        if not allowed():
            return None
        self._full.add(hwnd)
        return (hwnd,)

    def player_area(self, hwnd: int) -> tuple[int, int, int, int] | None:
        return None

    def focus_player(self, hwnd: int) -> bool:
        return False
