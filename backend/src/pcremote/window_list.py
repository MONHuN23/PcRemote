"""The list of open windows for the phone (M9.1): who may see it, and what it says.

It is only for looking; acting on a window is ``window_actions.py``. One pass over the PC's
windows makes one answer, for every view of the phone. What a phone may see is asked for each
answer, and again after Windows was asked. Names, titles and paths are never logged. The wire
format is CONTEXT.md §6.4 item 23 and §6.5 item 14.
"""
from __future__ import annotations

import asyncio
import logging
import secrets
import threading
import time
import unicodedata
from collections.abc import Awaitable, Callable, Iterable, Sequence
from dataclasses import replace
from typing import TYPE_CHECKING, NamedTuple

from .app_icons import IconStore
from .app_match import belongs, is_frame, program_names
from .apps import AppEntry, find_app
from .config import ServerConfig
from .display_backend import find_display
from .launcher import on_thread
from .protocol import (
    MAX_LISTED_WINDOWS,
    MAX_WINDOW_LIST_BYTES,
    MAX_WINDOW_NAME_LEN,
    MAX_WINDOW_TITLE_LEN,
    DisplayInfo,
    ListedWindow,
    WindowListGetMessage,
    WindowListMessage,
    listed_window_bytes,
)
from .window_desk import DeskWindow, Scan, WindowDesk, WindowId, display_of

if TYPE_CHECKING:
    from .sessions import Session

log = logging.getLogger("pcremote.windows")

SCAN_S = 1.2  # then the list is sent as far as it got
SCAN_TIMEOUT_S = 1.5  # and this long at most, if Windows itself hangs
REF_LIFETIME_S = 30.0
MAX_KNOWN = 512
ENVELOPE_BYTES = 256  # of the answer, around the windows


def clean(text: str, limit: int) -> str:
    """One line without anything that hides, reorders or fakes characters."""
    kept = (" " if unicodedata.category(c) in ("Cc", "Zs", "Zl", "Zp") else c
            for c in text[:limit * 8] if unicodedata.category(c) not in ("Cf", "Co", "Cs"))
    return " ".join("".join(kept).split())[:limit].rstrip()


class Rights(NamedTuple):
    """What one phone may do with the PC's windows. The last two only together with the first."""

    see: bool
    titles: bool
    act: bool


def actions_for(window: DeskWindow, display_id: str | None) -> tuple[str, ...]:
    """Keep the M9.2 actions first. A minimized move explicitly permits activation."""
    if display_id is None or not window.manageable:
        return ()
    if window.state == "fullscreen":
        return ("focus",)
    if window.state == "minimized":
        actions = ["focus", "restore_move", "restore"]
    else:
        actions = ["focus", "move"]
        if window.can_minimize:
            actions.append("minimize")
        if window.state == "maximized":
            actions.append("restore")
        elif window.can_maximize:
            actions.append("maximize")
    if window.can_close:
        actions.append("close")
    return tuple(actions)


class Offer(NamedTuple):
    actions: tuple[str, ...]
    close_target: int
    valid: Callable[[], bool]


def close_target(window: DeskWindow) -> int:
    """Local change detector only. A different document needs fresh confirmation."""
    return hash((window.title, window.path, window.app_id, window.state, window.screen))


class WindowRefs:
    """The windows that one phone was shown last, under random names that only it was told.

    A name is good for one action and for 30 s. After that, and for one more list, it only serves
    to look at the same window again, which gives it a new name. So a phone that missed the answer
    to an action can still see what became of the window."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._windows: dict[str, tuple[WindowId, float]] = {}  # and until when it may be used
        self._before: dict[str, WindowId] = {}  # used, or of the list before
        self._offers: dict[str, Offer] = {}
        self._generation = 0

    def renew(self, windows: Iterable[WindowId]) -> list[str]:
        """Forget the ones before."""
        self._before = {ref: window for ref, (window, _) in self._windows.items()}
        self._windows = {}
        self._offers.clear()
        self._generation += 1
        return [self.add(window) for window in windows]

    def offer(self, ref: str, window: DeskWindow, row: ListedWindow) -> ListedWindow:
        generation, until = self._generation, self._windows[ref][1]
        self._offers[ref] = Offer(row.actions, close_target(window),
                                  lambda: self._generation == generation and self._clock() < until)
        return replace(row, ref=ref)

    def offered(self, ref: str) -> Offer | None:
        return self._offers.get(ref)

    def add(self, window: WindowId, instead_of: str = "") -> str:
        if instead_of in self._windows:
            self._before[instead_of] = self._windows.pop(instead_of)[0]
            self._offers.pop(instead_of, None)
        while len(self._before) > MAX_KNOWN:
            del self._before[next(iter(self._before))]
        ref = secrets.token_urlsafe(9)
        self._windows[ref] = window, self._clock() + REF_LIFETIME_S
        return ref

    def find(self, ref: str) -> WindowId | None:
        """None: never told, used, replaced or too old. There is no second best."""
        window, until = self._windows.get(ref, (None, 0.0))
        return window if self._clock() < until else None

    def use(self, ref: str) -> WindowId | None:
        """``find`` for an action: the same name never serves for a second one."""
        window = self.find(ref)
        if window is not None:
            del self._windows[ref]
            self._offers.pop(ref, None)
            self._before[ref] = window
        return window

    def again(self, ref: str) -> WindowId | None:
        """Only to look at it once more."""
        return self._windows[ref][0] if ref in self._windows else self._before.get(ref)

    def clear(self) -> None:
        self._windows, self._before = {}, {}
        self._offers.clear()
        self._generation += 1


class Numbers:
    """Each window's place in the list, and its number among those with the same name. Both stay,
    so that rows don't change under a finger."""

    def __init__(self) -> None:
        self._known: dict[WindowId, tuple[str, int]] = {}  # in the order they were first seen

    def update(self, windows: Sequence[tuple[WindowId, str]], complete: bool) -> None:
        if complete or len(self._known) > MAX_KNOWN:
            here = dict(windows)
            self._known = {window: known for window, known in self._known.items() if window in here}
        for window, name in windows:
            known = self._known.get(window)
            if known is None or known[0] != name:
                last = max((number for other, number in self._known.values() if other == name), default=0)
                self._known[window] = name, last + 1

    def number(self, window: WindowId) -> int | None:
        """None: not seen yet, or there is nothing to tell apart."""
        if window not in self._known:
            return None
        name, number = self._known[window]
        alone = number == 1 and sum(other == name for other, _ in self._known.values()) == 1
        return None if alone else number

    def places(self) -> dict[WindowId, int]:
        return {window: place for place, window in enumerate(self._known)}


class WindowList:
    """Event-loop thread only; Windows is asked on a thread of its own."""

    def __init__(self, desk: WindowDesk | None, usable: Callable[[], bool] | None, config: ServerConfig,
                 displays: Callable[[], Awaitable[Sequence[DisplayInfo]]],
                 entries: Callable[[], Sequence[AppEntry]], icons: IconStore | None) -> None:
        self._desk = desk
        self._usable = usable  # is this user at the PC's own unlocked screen? None: nobody can say
        self._config = config
        self._displays = displays
        self._entries = entries  # the approved apps that the phone may open
        self._icons = icons
        self._numbers = Numbers()
        self._turn = asyncio.Lock()  # one pass at a time, also for two phones
        self._busy = threading.Lock()  # a call stuck in Windows keeps it

    # -- who may see it ---------------------------------------------------------------

    def rights(self, phone: Session) -> Rights:
        cfg = self._config
        seen = (self._desk is not None and self._usable is not None and phone.verified and not phone.remote
                and cfg.auth_enabled and cfg.window_list_enabled)
        return Rights(seen, seen and cfg.window_titles_enabled, seen and cfg.window_actions_enabled)

    def offered(self, phone: Session) -> tuple[bool, bool] | tuple[None, None]:
        """``auth_ok.window_list`` and ``window_actions``."""
        if self._desk is None or self._usable is None or phone.remote:
            return None, None
        rights = self.rights(phone)
        return rights.see, rights.act

    def number(self, phone: Session, window: DeskWindow) -> int | None:
        return self._numbers.number(window.id) if self.rights(phone).see else None

    def forget(self, phone: Session) -> None:
        """What it was shown means nothing any more."""
        phone.refs.clear()
        phone.icon_keys["list"] = set()

    def news(self, phone: Session) -> WindowListMessage | None:
        """After a switch was changed: what a phone that knows the list has to hear."""
        rights = self.rights(phone)
        if phone.list_rights is None or phone.list_rights == rights:
            return None
        phone.list_rights = rights
        self.forget(phone)
        return WindowListMessage(rights.see, can_act=rights.act)

    # -- one answer -------------------------------------------------------------------

    async def answer(self, phone: Session, msg: WindowListGetMessage,
                     send: Callable[[WindowListMessage], Awaitable[None]]) -> None:
        phone.list_rights = self.rights(phone)
        if not phone.list_rights.see:
            await send(WindowListMessage(False, (), msg.request_id, "disabled"))
        elif msg.ref is not None:
            await send(await self._answer(phone, msg))
        elif phone.listing_windows:
            await send(WindowListMessage(True, (), msg.request_id, "busy", can_act=phone.list_rights.act))
        else:
            phone.listing_windows = True  # until it is sent: a phone that reads slowly must not pile them up
            try:
                await send(await self._answer(phone, msg))
            finally:
                phone.listing_windows = False

    async def _answer(self, phone: Session, msg: WindowListGetMessage) -> WindowListMessage:
        try:
            async with self._turn:  # a listed window is looked at again only after the list on its way
                reply = await (self._look(phone, msg) if msg.ref is None else self._look_again(phone, msg, msg.ref))
        except Exception as exc:  # noqa: BLE001 - incl. timeout; its text may hold a title
            log.warning("listing windows failed: %s", type(exc).__name__)
            reply = "failed"
        if isinstance(reply, str):
            rights = self.rights(phone)
            if not rights.see or reply == "locked":
                self.forget(phone)
            elif msg.ref is None:
                phone.refs.clear()  # its pictures are still the right ones
            return WindowListMessage(rights.see, (), msg.request_id, reply if rights.see else "disabled",
                                     can_act=rights.act)
        log.debug("window list: %d windows%s", len(reply.windows), ", not all" if reply.partial else "")
        return reply

    async def _look_again(self, phone: Session, msg: WindowListGetMessage, ref: str) -> WindowListMessage | str:
        """One window that was listed. No window in an ``ok``: it is gone."""
        window = phone.refs.again(ref)
        if window is None:
            return "not_found"
        displays = await self._places()
        found = await on_thread(lambda: self._see(window), self._busy, SCAN_TIMEOUT_S)
        if found is None or isinstance(found, str):
            return found or "busy"
        row = None if found.windows == () else await self.tell(phone, found.windows[0], found.front, displays, ref)
        rights = self.rights(phone)
        if not rights.see:
            return "disabled"
        return WindowListMessage(True, () if row is None else (row,), msg.request_id, "ok", can_act=rights.act)

    def _see(self, window: WindowId) -> Scan | str:
        """Runs on the worker thread."""
        assert self._desk is not None and self._usable is not None
        if not self._usable():
            return "locked"
        found = self._desk.look(window.handle)
        return Scan(() if found is None or found.id != window else (found,), front_of(self._desk))

    async def tell(self, phone: Session, window: DeskWindow, front: int, displays: Sequence[DisplayInfo],
                   ref: str) -> ListedWindow | None:
        """The row for ``window`` under a new ref, instead of ``ref``. None: it may not be seen any more."""
        window = self._named([window])[0]
        self._numbers.update([(window.id, window.name)], False)
        keys = await self._keys([window])
        rights = self.rights(phone)
        if not rights.see:
            return None
        row = self._row(window, front, displays, keys, rights)
        if row.icon_key is not None:
            phone.icon_keys.setdefault("list", set()).add(row.icon_key)
        return phone.refs.offer(phone.refs.add(window.id, instead_of=ref), window, row)

    async def _places(self) -> Sequence[DisplayInfo]:
        try:
            return await self._displays()
        except Exception as exc:  # noqa: BLE001 - the windows are still there
            log.debug("no displays for the window list: %s", type(exc).__name__)
            return ()

    def _named(self, windows: Iterable[DeskWindow]) -> list[DeskWindow]:
        names = program_names(self._entries())
        return [replace(w, name=clean(names.get(w.path.casefold()) or w.name, MAX_WINDOW_NAME_LEN) or "Unknown app")
                for w in windows]

    async def _keys(self, windows: Iterable[DeskWindow]) -> dict[str, str]:
        if self._icons is None:
            return {}
        return await self._icons.keys(w.path for w in windows if w.path and not is_frame(w.path))

    def _row(self, w: DeskWindow, front: int, displays: Sequence[DisplayInfo], keys: dict[str, str],
             rights: Rights) -> ListedWindow:
        display_id = display_of(displays, w.screen)
        return ListedWindow(
            "-" * 12, w.name, w.state, self._numbers.number(w.id), display_id, w.handle == front, keys.get(w.path),
            (clean(w.title, MAX_WINDOW_TITLE_LEN) or None) if rights.titles else None,
            tuple(entry.id for entry in self._entries() if _of(entry, w)),
            actions_for(w, display_id) if rights.act else ())

    async def _look(self, phone: Session, msg: WindowListGetMessage) -> WindowListMessage | str:
        displays = await self._places()
        if msg.display_id is not None and find_display(displays, msg.display_id) is None:
            return "not_found" if displays else "failed"
        app = None if msg.app_id is None else find_app(self._entries(), msg.app_id)
        if msg.app_id is not None and app is None:
            return "not_found"
        found = await on_thread(self._scan, self._busy, SCAN_TIMEOUT_S)
        if found is None:
            return "busy"
        if isinstance(found, str):
            return found
        windows = self._named(found.windows)
        self._numbers.update([(w.id, w.name) for w in windows], found.complete)
        windows, unclear = _chosen(windows, displays, msg.display_id, app)
        partial = unclear or not found.complete or not displays
        places = self._numbers.places()
        windows.sort(key=lambda w: (w.handle != found.front, places[w.id]))  # the one in front is never cut off
        partial = partial or len(windows) > MAX_LISTED_WINDOWS
        del windows[MAX_LISTED_WINDOWS:]
        keys = await self._keys(windows)
        rights = self.rights(phone)  # the owner may have changed it meanwhile
        if not rights.see:
            return "disabled"
        rows = [(w, self._row(w, found.front, displays, keys, rights)) for w in windows]
        room = MAX_WINDOW_LIST_BYTES - ENVELOPE_BYTES
        for n, (_, row) in enumerate(rows):
            room -= listed_window_bytes(row)
            if room < 0:
                del rows[n:]
                partial = True
                break
        rows.sort(key=lambda row: places[row[0].id])
        refs = phone.refs.renew(window.id for window, _ in rows)
        told = phone.icon_keys.get("list", set())
        phone.icon_keys["list"] = ({row.icon_key for _, row in rows if row.icon_key is not None}
                                   | (told if len(told) < MAX_KNOWN else set()))
        phone.list_rights = rights
        return WindowListMessage(True, tuple(phone.refs.offer(ref, w, row) for (w, row), ref in zip(rows, refs, strict=True)),
                                 msg.request_id, "ok", partial, rights.act)

    def _scan(self) -> Scan | str:
        """Runs on the worker thread."""
        assert self._desk is not None and self._usable is not None
        if not self._usable():
            return "locked"
        found = self._desk.scan(SCAN_S)
        return found if self._usable() else "locked"  # locked while we were looking


def front_of(desk: WindowDesk) -> int:
    """The number of the window in front; a dialog counts as its window."""
    window = desk.foreground()
    return 0 if window is None else window.handle


def _of(entry: AppEntry, window: DeskWindow) -> bool | None:
    return belongs(entry, window.path, lambda: window.title, lambda: window.app_id)


def _chosen(windows: Sequence[DeskWindow], displays: Sequence[DisplayInfo], display_id: str | None,
            app: AppEntry | None) -> tuple[list[DeskWindow], bool]:
    """What was asked for, and whether there may be more of it."""
    if app is not None:
        match = [(w, _of(app, w) if w.path else None) for w in windows]
        return [w for w, ours in match if ours], any(ours is None for _, ours in match)
    if display_id is not None:
        place = [(w, display_of(displays, w.screen)) for w in windows]
        return [w for w, there in place if there == display_id], any(there is None for _, there in place)
    return list(windows), False
