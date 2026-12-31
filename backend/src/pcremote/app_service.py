"""Which approved apps the connected phone may see and open, and its requests for them (M8.6)."""
from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable, Sequence

from .app_icons import IconStore
from .apps import AppEntry, find_app
from .config import ServerConfig
from .launcher import AppLauncher, Rect
from .net_policy import Route
from .protocol import AppInfo, AppLaunchMessage, AppResultMessage, AppsStateMessage, ProtocolError

MAX_REMEMBERED_LAUNCHES = 256

# For a display: moves the window with this number there and says what came of it.
Placer = Callable[[str], Awaitable[Callable[[int], str]]]


class AppService:
    def __init__(self, launcher: AppLauncher | None, config: ServerConfig, route: Callable[[], Route | None],
                 in_the_way: Callable[[], bool], icons: IconStore | None = None,
                 display_ids: Callable[[Sequence[Rect]], Awaitable[dict[Rect, str]]] | None = None) -> None:
        self._launcher, self._config = launcher, config
        self._route = route  # of the connected phone; None: it didn't log in with the PIN
        self._in_the_way = in_the_way  # something else is changing windows or displays
        self._icons = icons
        self._display_ids = display_ids  # which display covers each of these places
        self._calls: dict[tuple[str, str], tuple[AppLaunchMessage, asyncio.Task[AppResultMessage]]] = {}

    def allowed(self) -> bool:
        """May the phone that is connected now open apps at all?"""
        cfg, route = self._config, self._route()
        return (self._launcher is not None and route is not None and cfg.auth_enabled
                and cfg.launcher_enabled and (route == "lan" or cfg.remote_launcher_enabled))

    def offered(self) -> bool | None:
        """``auth_ok.apps``. Away from home nothing is said about it unless it is allowed there."""
        if self._launcher is None or (self._route() == "remote" and not self.allowed()):
            return None
        return self.allowed()

    def entries(self) -> tuple[AppEntry, ...]:
        if not self.allowed():
            return ()
        home = self._route() == "lan"
        return tuple(app for app in self._config.apps if app.allowed and (home or app.remote))

    async def state(self, request_id: str | None = None) -> AppsStateMessage:
        running: dict[str, tuple[bool, Rect | None]] = {}
        icons: dict[str, str] = {}
        displays: dict[Rect, str] = {}
        entries = self.entries()
        if self._launcher is not None and entries:
            running = await self._launcher.running(entries)
            if self._icons is not None:
                icons = await self._icons.keys(app.target for app in entries if app.is_program)
            places = [place for _, place in running.values() if place is not None]
            if places and self._display_ids is not None:
                displays = await self._display_ids(places)
        # Read again: the owner may have changed the list meanwhile.
        return AppsStateMessage(self.allowed(), tuple(
            AppInfo(app.id, app.name, app.icon, app.pin, seen, icons.get(app.target),
                    displays.get(place) if place is not None else None, app.can_switch)
            for app in self.entries() for seen, place in [running.get(app.id, (None, None))]), request_id)

    def launch(self, msg: AppLaunchMessage, still: Callable[[], bool], phone: str = "",
               placer: Placer | None = None) -> asyncio.Task[AppResultMessage]:
        """Carry out ``msg`` once, however often it comes, also over a new connection of ``phone``."""
        key = phone, msg.request_id
        known = self._calls.get(key)
        if known is not None:
            if known[0] != msg:
                raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
            return known[1]
        task = asyncio.create_task(self._launch(msg, still, placer))
        self._calls[key] = msg, task
        if len(self._calls) > MAX_REMEMBERED_LAUNCHES:
            del self._calls[next(iter(self._calls))]
        return task

    async def _launch(self, msg: AppLaunchMessage, still: Callable[[], bool],
                      placer: Placer | None) -> AppResultMessage:
        def answer(result: str, placed: str | None = None) -> AppResultMessage:
            return AppResultMessage(msg.request_id, msg.id, result, placed)

        if self._launcher is None or not still() or not self.allowed():
            return answer("disabled")
        entry = find_app(self.entries(), msg.id)
        if entry is None:
            return answer("stale")
        if self._in_the_way():
            return answer("busy")
        placed: list[str] = []
        then = None
        if msg.display_id is not None and placer is not None:
            place = await placer(msg.display_id)

            def then(window: int) -> None:
                placed.append(place(window))

        # Asked on the worker thread, right before each step: is it the same phone, and does the
        # owner still allow exactly this entry on its route?
        result = await self._launcher.launch(entry, lambda: (
            still() and find_app(self.entries(), msg.id) is not None and not self._in_the_way()),
            start=msg.start, then=then)
        return answer(result, placed[0] if placed else None)

    def close(self) -> None:
        for _, task in self._calls.values():
            task.cancel()
        self._calls.clear()
