"""The display setup for the phone and the PC window (M8.7): what is connected, and the profiles.

Everything here starts with a fresh look at the PC. A request says which look (``revision``) the
user saw; if anything is different by now, nothing happens and the answer is ``stale``. Changing
the displays is left to the guard (``display_switch.py``): this only works out what should be on.
"""
from __future__ import annotations

import asyncio
import hashlib
import json
import logging
from collections.abc import Callable
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import dataclass, replace

from .config import ConfigError, ServerConfig, update_display_profiles
from .display_backend import DisplayProvider
from .display_geometry import arrange
from .display_profiles import (
    ALL,
    Arrangement,
    DisplayProfile,
    ProfileError,
    Resolved,
    add_display,
    capture,
    find_profile,
    is_on,
    new_id,
    profiles_to_json,
    resolve,
    store,
    with_all,
)
from .display_switch import DisplayChangeGuard
from .protocol import (
    DisplayProfileDeleteMessage,
    DisplayProfileSaveMessage,
    DisplaySetupMessage,
    DisplaySetupRequest,
    DisplayTarget,
    ProfileInfo,
    ProfilePlace,
)

log = logging.getLogger("pcremote.display")

READ_TIMEOUT_S = 5.0  # all paths of several graphics cards can take a while


@dataclass(frozen=True)
class Setup:
    """One look at the PC."""

    targets: tuple[DisplayTarget, ...]
    profiles: tuple[tuple[DisplayProfile, Resolved], ...]
    revision: str


@dataclass(frozen=True)
class Change:
    """A checked request: ``arrangement`` can be tried, ``default`` is saved once it is kept."""

    arrangement: Arrangement
    default: tuple[str, str] | None = None  # profile id, key of its new primary display


class DisplaySetup:
    def __init__(self, provider: DisplayProvider | None, config: ServerConfig,
                 guard: DisplayChangeGuard) -> None:
        self._provider, self._config, self._guard = provider, config, guard
        self.offered = guard.supported and all(
            hasattr(provider, n) for n in ("list_targets", "apply_layout"))
        self._busy = asyncio.Lock()
        self._pool = ThreadPoolExecutor(1, thread_name_prefix="pcremote-display-setup")
        self._reading: Future[list[DisplayTarget]] | None = None
        self.labels: dict[str, str] = {}  # what the displays were called at the last look, by id

    def close(self) -> None:
        self._pool.shutdown(wait=False, cancel_futures=True)

    # -- looking -----------------------------------------------------------------------

    async def look(self) -> Setup | None:
        """None: the PC can't tell now."""
        if self._provider is None or not self.offered:
            return None
        if self._reading is not None and not self._reading.done():
            return None  # Windows still hasn't answered the last time
        self._reading = self._pool.submit(self._provider.list_targets)
        try:
            async with asyncio.timeout(READ_TIMEOUT_S):
                targets = await asyncio.wrap_future(self._reading)
        except Exception as exc:
            log.warning("reading the display setup failed: %r", exc)
            return None
        names = self._config.display_names
        self.labels = {t.id: names.get(t.stable_key or "") or t.name for t in targets}
        profiles = with_all(self._config.display_profiles)
        shown = json.dumps([[(t.id, t.state, t.primary, t.x, t.y, t.width, t.height, t.stable_key)
                             for t in targets], profiles_to_json(profiles)])
        return Setup(
            tuple(targets), tuple((p, resolve(p, profiles, targets)) for p in profiles),
            hashlib.sha256(shown.encode()).hexdigest()[:16])

    def describe(self, setup: Setup | None, request_id: str, result: str | None = None) -> DisplaySetupMessage:
        if setup is None:
            return DisplaySetupMessage(request_id, False, result)
        names = self._config.display_names
        return DisplaySetupMessage(
            request_id, True, result, setup.revision,
            tuple(replace(t, nickname=names.get(t.stable_key or "")) for t in setup.targets),
            tuple(ProfileInfo(
                p.id, p.name, r.state,
                active=r.arrangement is not None and is_on(r.arrangement, setup.targets),
                primary=None if r.arrangement is None else r.arrangement.primary,
                displays=() if r.arrangement is None else tuple(
                    ProfilePlace(i, x or 0, y or 0, w or 1, h or 1)
                    for i, x, y, w, h in r.arrangement.layout),
                missing=tuple(names.get(key or "") or name for key, name in r.missing),
            ) for p, r in setup.profiles))

    async def answer(self, msg: DisplaySetupRequest) -> DisplaySetupMessage:
        async with self._busy:
            result = None
            if isinstance(msg, DisplayProfileSaveMessage):
                result = await self._save(msg)
            elif isinstance(msg, DisplayProfileDeleteMessage):
                result = await self._delete(msg.id)
            return self.describe(await self.look(), msg.request_id, result)

    # -- saving ------------------------------------------------------------------------

    async def _save(self, msg: DisplayProfileSaveMessage) -> str:
        if self._guard.pending:
            return "busy"  # the layout that is on may be gone in a moment
        setup = await self.look()
        if setup is None:
            return "unavailable"
        if setup.revision != msg.revision:
            return "stale"
        profiles = tuple(p for p, _ in setup.profiles)
        try:
            if msg.id is None:
                profile: DisplayProfile | None = DisplayProfile(new_id(profiles, msg.name), msg.name, ())
            else:
                profile = find_profile(profiles, msg.id)
            if profile is None:
                return "not_found"
            profile = replace(profile, name=msg.name)
            if msg.capture or msg.id is None:
                profile = capture(setup.targets, profile)
            if msg.primary is not None:
                target = next((t for t in setup.targets if t.id == msg.primary), None)
                if target is None or not (profile.id == ALL or any(
                        s.key == target.stable_key for s in profile.screens)):
                    return "not_found"
                if target.stable_key is None or target.state == "ambiguous":
                    return "ambiguous"
                profile = replace(profile, primary=target.stable_key)
        except ProfileError as exc:
            return exc.result
        return await self._store(profile)

    async def _store(self, profile: DisplayProfile) -> str:
        return await self._write(lambda profiles: store(profiles, profile))

    async def _delete(self, profile_id: str) -> str:
        if self._guard.pending:
            return "busy"
        if profile_id == ALL or find_profile(self._config.display_profiles, profile_id) is None:
            return "not_found"
        return await self._write(lambda profiles: tuple(p for p in profiles if p.id != profile_id))

    async def _write(self, change: Callable[[tuple[DisplayProfile, ...]], tuple[DisplayProfile, ...]]) -> str:
        path = self._config.config_path
        if path is None:
            return "failed"
        try:
            self._config.display_profiles = await asyncio.to_thread(
                update_display_profiles, path, change)
        except ProfileError as exc:
            return exc.result
        except (OSError, ConfigError) as exc:
            log.warning("could not save the display profiles: %s", exc)
            return "failed"
        return "ok"

    # -- changing the displays ------------------------------------------------------------

    async def plan(self, action: str, item: str, revision: str | None,
                   primary: str | None = None) -> Change | str:
        """What ``enable`` or ``profile`` should turn on, or the result that says why not."""
        async with self._busy:
            setup = await self.look()
            if setup is None:
                return "unavailable"
            if setup.revision != revision:
                return "stale"
            if action == "enable":
                target = next((t for t in setup.targets if t.id == item), None)
                if target is None:
                    return "not_found"
                added = add_display(target, [p for p, _ in setup.profiles], setup.targets)
                return "rejected" if added is None else Change(added)
            profile, resolved = next(((p, r) for p, r in setup.profiles if p.id == item), (None, None))
            if profile is None or resolved is None or resolved.arrangement is None:
                return "not_found"
            change = Change(resolved.arrangement)
            if primary is not None and primary != change.arrangement.primary:
                key = next((t.stable_key for t in setup.targets if t.id == primary), None)
                if all(d[0] != primary for d in change.arrangement.layout):
                    return "not_found"
                change = Change(
                    replace(change.arrangement, layout=arrange(
                        [(i, x or 0, y or 0, w or 1, h or 1) for i, x, y, w, h in change.arrangement.layout],
                        primary)),
                    None if key is None else (profile.id, key))
            if is_on(change.arrangement, setup.targets, positions=True):
                return "no_change" if change.default is None else await self._new_default(*change.default)
            return change

    async def remember(self, change: Change) -> None:
        """The user kept it: another primary display is the profile's default from now on."""
        if change.default is not None:
            async with self._busy:
                await self._new_default(*change.default)

    async def _new_default(self, profile_id: str, key: str) -> str:
        profile = find_profile(with_all(self._config.display_profiles), profile_id)
        return "not_found" if profile is None else await self._store(replace(profile, primary=key))
