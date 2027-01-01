"""Display-free logic behind the desktop window: background server thread, status, IPs.

Nothing here imports tkinter, so it is unit-tested on any OS without a display.
"""
from __future__ import annotations

import asyncio
import errno
import ipaddress
import logging
import math
import socket
import threading
import time
from collections.abc import Callable, Coroutine
from concurrent.futures import Future
from dataclasses import dataclass
from pathlib import Path
from typing import Any, TypeVar

from .apps import AppEntry, AppError, PcFiles, approve, apps_to_json, find_app, problem, MAX_APPS
from .autostart import Autostart
from .config import ServerConfig, generate_pin, shared_ipv4, update_config_file
from .input_backend import InputBackend
from .net_policy import is_shared_address
from .protocol import (
    DisplayInfo,
    DisplaySetupMessage,
    DisplaySetupRequest,
    SetDisplayConfigMessage,
    TimerInfo,
    TimerOutcome,
)
from .server import PcRemoteServer
from .timer_text import TimerStatus, time_of_day

log = logging.getLogger("pcremote.desktop")

STOP_TIMEOUT_S = 5.0
DISPLAY_RESTORE_STOP_TIMEOUT_S = 25.0  # an unconfirmed display change is undone on quit
RETRY_DELAYS_S = (5.0, 10.0, 20.0, 30.0)  # after a failed start; the last one repeats

DISPLAY_RESCUE = "Press Win+P to choose a setup, or open Windows Settings > System > Display."
DISPLAY_NOTES = {
    "temporary": "Temporary display setup: Windows could not save it. "
                 "It may be gone after a restart or when a screen is unplugged.",
    "not_restored": f"The previous display setup did not come back. {DISPLAY_RESCUE}",
    "unverified": f"PcRemote can't tell which display setup is on. Check the screens. {DISPLAY_RESCUE}",
}

# pcremote.__main__.run: (cfg, backend, *, stop, on_ready) -> serve until ``stop`` is set
Runner = Callable[..., Coroutine[Any, Any, None]]
_Answer = TypeVar("_Answer")


@dataclass(frozen=True)
class DisplayTrial:
    """A new display setup that waits for Keep or Revert."""

    seconds: int  # until the PC goes back by itself; 0: it is being saved or undone
    displays: tuple[DisplayInfo, ...]


@dataclass(frozen=True)
class ServerStatus:
    state: str               # "starting" | "running" | "error" | "stopped"
    port: int | None = None
    client: str | None = None  # address of the connected phone (of two: the one in control)
    error: str | None = None
    discovery: bool = True   # False: phones can't find this PC by themselves
    trial: DisplayTrial | None = None
    display_note: str | None = None  # "temporary" | "not_restored" | "unverified"
    remote: bool = False  # the phone is connected over the remote route (Tailscale)
    refused: str | None = None  # a phone on that route that was turned away
    timer: TimerStatus | None = None  # the running sleep timer
    timer_last: TimerOutcome | None = None  # how the one before ended
    phones: int = 0  # connected ones: two can take turns (M9.8)

    @property
    def headline(self) -> str:
        if self.state == "running":
            if self.phones > 1:
                return f"{self.phones} phones connected"
            return "Phone connected" if self.client else "Ready - waiting for your phone"
        if self.state == "error":
            return self.error or "Server error"
        return {"starting": "Starting...", "stopped": "Stopped"}.get(self.state, self.state)

    @property
    def tone(self) -> str:
        """Colour key for the status dot: ok | idle | busy | bad."""
        if self.state == "running":
            return "ok" if self.client else "idle"
        return "bad" if self.state == "error" else "busy"  # stopped = mid-restart


def timer_status(info: TimerInfo | None) -> TimerStatus | None:
    if info is None:
        return None
    return TimerStatus(info.id, info.revision, info.action, math.ceil(info.remaining_ms / 1000),
                       time_of_day(round(time.time() * 1000) + info.remaining_ms),
                       info.state == "executing")


def describe_os_error(exc: OSError, cfg: ServerConfig) -> str:
    if exc.errno in (errno.EADDRINUSE, 10048) or getattr(exc, "winerror", None) == 10048:
        return (f"Port {cfg.ws_port} is already in use. "
                "Is PcRemote already running (e.g. in a console window)?")
    return f"Could not start the server: {exc}"


class ServerThread:
    """Runs ``runner`` (:func:`pcremote.__main__.run`) on its own asyncio loop in a daemon thread."""

    def __init__(self, cfg: ServerConfig, backend: InputBackend, runner: Runner,
                 on_change: Callable[[], None] | None = None) -> None:
        self.cfg = cfg
        self.backend = backend
        self.runner = runner
        self.on_change = on_change
        self.server: PcRemoteServer | None = None
        self._state = "stopped"
        self._error: str | None = None
        self._thread: threading.Thread | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._stop: asyncio.Event | None = None
        self._stop_requested = threading.Event()
        self._lock = threading.Lock()
        self._restart_lock = threading.Lock()
        self._retry_at: float | None = None
        self._retries = 0

    # -- lifecycle -------------------------------------------------------------

    def start(self) -> None:
        with self._lock:
            if self._thread is not None and self._thread.is_alive():
                return
            self._stop_requested.clear()
            self._set_state("starting", None)
            self._thread = threading.Thread(target=self._main, name="pcremote-server", daemon=True)
            self._thread.start()

    def stop(self, timeout: float = STOP_TIMEOUT_S) -> None:
        with self._lock:
            thread = self._thread
            self._stop_requested.set()
            loop, stop = self._loop, self._stop
            if loop is not None and stop is not None:
                try:
                    loop.call_soon_threadsafe(stop.set)
                except RuntimeError:  # loop already closed
                    pass
        if thread is not None:
            thread.join(timeout)

    def needs_time(self) -> bool:
        """An unconfirmed display change is still being undone: quitting must wait for it."""
        server = self.server
        return server is not None and server.display_guard.pending

    def restart(self) -> None:
        """Apply settings that the server only reads at start. Blocks until the old one is gone."""
        with self._restart_lock:
            self.stop()
            thread = self._thread
            if thread is not None and thread.is_alive():
                log.warning("old server is still stopping; waiting for it")
                thread.join()
            self.start()

    def retry_if_failed(self, now: float) -> None:
        """Call regularly: starts the server again some time after an error."""
        if self._state == "running":
            self._retry_at, self._retries = None, 0
        elif self._state == "error":
            if self._retry_at is None:
                self._retry_at = now + RETRY_DELAYS_S[min(self._retries, len(RETRY_DELAYS_S) - 1)]
                self._retries += 1
            elif now >= self._retry_at:
                self._retry_at = None
                self.start()

    def pin_changed(self) -> None:
        """The PIN is new: disconnect the phone and forget earlier wrong attempts."""
        self._call_server(PcRemoteServer.pin_changed)

    def settings_changed(self) -> None:
        """A switch changed ``cfg``: reconnect the phone only if it has to notice."""
        self._call_server(PcRemoteServer.settings_changed)

    def answer_display_change(self, keep: bool) -> None:
        """Keep / Revert, pressed on the PC."""
        self._call_server(lambda server: server.display_guard.confirm(keep))

    def cancel_timer(self, timer_id: str, revision: int) -> None:
        self._call_server(lambda server: server.cancel_timer(timer_id, revision))

    def recheck_displays(self) -> None:
        """Is the lasting note about the displays still true?"""
        self._call_server(PcRemoteServer.recheck_displays)

    def display_setup(self, msg: DisplaySetupRequest) -> Future[DisplaySetupMessage] | None:
        return self._ask_server(lambda server: server.display_setup.answer(msg))

    def try_displays(self, msg: SetDisplayConfigMessage) -> Future[str] | None:
        """``pending`` once the new setup waits for Keep or Revert, else why it doesn't."""
        return self._ask_server(lambda server: server.try_on_pc(msg))

    def _ask_server(self, ask: Callable[[PcRemoteServer], Coroutine[Any, Any, _Answer]]) -> Future[_Answer] | None:
        """The answer comes later; None: the server isn't up."""
        loop, server = self._loop, self.server
        if loop is None or server is None:
            return None
        question = ask(server)
        try:
            return asyncio.run_coroutine_threadsafe(question, loop)
        except RuntimeError:  # loop already closed
            question.close()
            return None

    def _call_server(self, method: Callable[[PcRemoteServer], object]) -> None:
        loop, server = self._loop, self.server
        if loop is None or server is None:
            return  # not up: it reads the new settings when it starts
        try:
            loop.call_soon_threadsafe(method, server)
        except RuntimeError:  # loop already closed
            pass

    def _main(self) -> None:
        try:
            asyncio.run(self._serve())
        except OSError as exc:
            log.error("server failed: %s", exc)
            self._set_state("error", describe_os_error(exc, self.cfg))
        except Exception as exc:  # noqa: BLE001 - shown in the window, never a silent crash
            log.exception("server crashed")
            self._set_state("error", f"Server error: {exc}")
        else:
            self._set_state("stopped", None)
        finally:
            self.server = None
            self._loop = None
            self._stop = None

    async def _serve(self) -> None:
        self._stop = asyncio.Event()
        self._loop = asyncio.get_running_loop()
        if self._stop_requested.is_set():
            return

        def ready(server: PcRemoteServer) -> None:
            self.server = server
            self._set_state("running", None)
            server.settings_changed()  # a switch may have changed while it was starting

        await self.runner(self.cfg, self.backend, stop=self._stop, on_ready=ready)

    # -- status ------------------------------------------------------------------

    def _set_state(self, state: str, error: str | None) -> None:
        self._state, self._error = state, error
        if self.on_change is not None:
            try:
                self.on_change()
            except Exception:
                log.exception("status callback failed")

    def status(self) -> ServerStatus:
        server = self.server
        port = client = None
        discovery = True
        trial = note = refused = timer = last = None
        remote, phones = False, 0
        if server is not None and self._state == "running":
            try:
                port = server.port
            except RuntimeError:
                port = None
            discovery = server.discovery_error is None
            conn = server.active
            if conn is not None:
                addr = conn.remote_address
                client = str(addr[0]) if addr else "phone"
                remote, phones = server.remote, len(server.sessions)
            refused = server.refused_remote
            timer, last = timer_status(server.timer.info()), server.timer.last
            guard = server.display_guard
            displays, note = server.trial_displays(), guard.detail
            if displays is not None:
                trial = DisplayTrial(math.ceil(guard.remaining or 0), displays)
        return ServerStatus(self._state, port, client, self._error, discovery, trial, note,
                            remote, refused, timer, last, phones)


def local_ipv4_addresses(hostname: str | None = None) -> list[str]:
    """This PC's IPv4 addresses, the default-route one first (``split_addresses`` sorts them)."""
    found: list[str] = []
    # No packet is sent: connect() on UDP only picks the outgoing interface. The second
    # address is Tailscale's own DNS service, so it picks the Tailscale adapter if it is on.
    for target in ("192.0.2.1", "100.100.100.100"):
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect((target, 9))
                found.append(s.getsockname()[0])
        except OSError:
            pass
    try:
        infos = socket.getaddrinfo(hostname or socket.gethostname(), None, socket.AF_INET)
        found += [str(info[4][0]) for info in infos]
    except OSError:
        pass
    result: list[str] = []
    for ip in found:
        try:
            addr = ipaddress.IPv4Address(ip)
        except ValueError:
            continue
        if addr.is_loopback or addr.is_link_local or addr.is_unspecified or ip in result:
            continue
        result.append(ip)
    return result


def split_addresses(ips: list[str]) -> tuple[list[str], list[str]]:
    """(home network, remote route) addresses of this PC."""
    shared = [ip for ip in ips if is_shared_address(ip)]
    return [ip for ip in ips if ip not in shared], shared


class SettingsActions:
    """What the window's PIN button and switches do (saved to config.json, applied live)."""

    def __init__(self, cfg: ServerConfig, config_path: Path, server: ServerThread,
                 autostart: Autostart | None = None, files: PcFiles | None = None) -> None:
        self.cfg = cfg
        self.config_path = config_path
        self.server = server
        self.autostart = autostart  # None: not on Windows
        self.files = files  # None: this PC can't open apps for the phone

    def regenerate_pin(self) -> str:
        """New PIN; the connected phone is disconnected and has to enter it."""
        pin = generate_pin()
        update_config_file(self.config_path, {"pin": pin})
        self.cfg.pin = pin
        self.server.pin_changed()
        log.info("new PIN generated")
        return pin

    def set_pin_required(self, enabled: bool) -> None:
        update_config_file(self.config_path, {"auth_enabled": enabled})
        self.cfg.auth_enabled = enabled
        self.server.settings_changed()

    def set_clipboard_enabled(self, enabled: bool) -> None:
        update_config_file(self.config_path, {"clipboard_enabled": enabled})
        self.cfg.clipboard_enabled = enabled
        self.server.settings_changed()

    def set_timer_enabled(self, enabled: bool) -> None:
        """Turning it off also ends a running timer."""
        self._set_switch("timer_enabled", enabled)

    def set_two_phones_enabled(self, enabled: bool) -> None:
        """Turning it off leaves only the phone that was in control last."""
        self._set_switch("two_phones_enabled", enabled)

    def set_window_list_enabled(self, enabled: bool) -> None:
        """Turning it off also turns off what belongs to it, so that it never comes back unasked."""
        self._set_switches(window_list_enabled=enabled, **({} if enabled else {
            "window_actions_enabled": False, "window_titles_enabled": False}))

    def set_window_actions_enabled(self, enabled: bool) -> None:
        self._set_switch("window_actions_enabled", enabled)

    def set_window_titles_enabled(self, enabled: bool) -> None:
        self._set_switch("window_titles_enabled", enabled)

    def cancel_timer(self, timer_id: str, revision: int) -> None:
        self.server.cancel_timer(timer_id, revision)

    def set_remote_enabled(self, enabled: bool) -> None:
        self._set_switch("remote_enabled", enabled)

    def set_remote_clipboard(self, enabled: bool) -> None:
        self._set_switch("remote_clipboard_enabled", enabled)

    def set_remote_rename(self, enabled: bool) -> None:
        self._set_switch("remote_rename_enabled", enabled)

    def set_remote_launcher(self, enabled: bool) -> None:
        self._set_switch("remote_launcher_enabled", enabled)

    def set_launcher_enabled(self, enabled: bool) -> None:
        self._set_switch("launcher_enabled", enabled)

    def suggested_apps(self) -> list[AppEntry]:
        from .win32_files import suggested_apps

        return suggested_apps(self.files) if self.files is not None else []

    def add_installed(self, chosen: list[AppEntry]) -> None:
        """Save the whole local selection once. Permissions are a separate step in Edit."""
        if self.files is None or not chosen or len(chosen) + len(self.cfg.apps) > MAX_APPS:
            raise AppError("Check the number of selected apps.")
        apps = list(self.cfg.apps)
        seen = {app.target.casefold() for app in apps}
        for item in chosen:
            entry = approve(AppEntry("", item.name, item.target), self.files)
            if entry.target.casefold() in seen or entry.target.casefold() != item.target.casefold():
                raise AppError("An app is already listed or has moved. Refresh the list.")
            seen.add(entry.target.casefold())
            apps.append(entry)
        self._save_apps(apps)

    def save_app(self, draft: AppEntry, before: AppEntry | None = None) -> AppEntry:
        """Approve ``draft``, as a new entry or instead of ``before``. AppError says what is wrong."""
        if self.files is None:
            raise AppError("Apps can only be approved on Windows.")
        apps = list(self.cfg.apps)
        entry = approve(draft, self.files, before)
        if before is not None:
            apps[apps.index(before)] = entry
        elif len(apps) >= MAX_APPS:
            raise AppError(f"Only {MAX_APPS} apps can be approved. Remove one first.")
        else:
            apps.append(entry)
        self._save_apps(apps)
        return entry

    def app_problems(self) -> dict[str, str]:
        """Approved apps that wouldn't open now: ``missing`` or ``changed``, by ID."""
        files = self.files
        if files is None:
            return {}
        found = {app.id: problem(app, files) for app in self.cfg.apps}
        return {app_id: what for app_id, what in found.items() if what is not None}

    def remove_app(self, app_id: str) -> None:
        self._save_apps([app for app in self.cfg.apps if app.id != app_id])

    def move_app(self, app_id: str, step: int) -> None:
        apps, app = list(self.cfg.apps), find_app(self.cfg.apps, app_id)
        if app is None:
            return
        place = apps.index(app)
        apps.insert(max(0, min(len(apps) - 1, place + step)), apps.pop(place))
        self._save_apps(apps)

    def _save_apps(self, apps: list[AppEntry]) -> None:
        update_config_file(self.config_path, {"apps": apps_to_json(apps)})
        self.cfg.apps = tuple(apps)
        self.server.settings_changed()

    def _set_switch(self, name: str, enabled: bool) -> None:
        self._set_switches(**{name: enabled})

    def _set_switches(self, **values: bool) -> None:
        update_config_file(self.config_path, dict(values))
        for name, value in values.items():
            setattr(self.cfg, name, value)
        self.server.settings_changed()

    def set_remote_phone(self, phone: str, address: str) -> None:
        """Allow ``phone`` to connect to this PC's ``address``; both empty = nobody.

        A phone that is no longer allowed is disconnected.
        """
        if bool(phone) != bool(address) or (phone and phone == address):
            raise ValueError("Enter the phone's own address, not this PC's.")
        changes = {"remote_phone": shared_ipv4("The phone's address", phone),
                   "remote_address": shared_ipv4("This PC's address", address)}
        update_config_file(self.config_path, changes)
        self.cfg.remote_phone, self.cfg.remote_address = phone, address
        self.server.settings_changed()

    def set_focus_detection(self, enabled: bool) -> None:
        """Auto keyboard switch: off = "disabled" (no UI Automation), on = "smart".

        The phone chooses between off / manual / smart itself; the stricter one wins.
        """
        mode = "smart" if enabled else "disabled"
        update_config_file(self.config_path, {"keyboard_popup_mode": mode})
        self.cfg.keyboard_popup_mode = mode
        self.server.settings_changed()

    def answer_display_change(self, keep: bool) -> None:
        self.server.answer_display_change(keep)

    def display_setup(self, msg: DisplaySetupRequest) -> Future[DisplaySetupMessage] | None:
        return self.server.display_setup(msg)

    def try_displays(self, msg: SetDisplayConfigMessage) -> Future[str] | None:
        return self.server.try_displays(msg)

    def set_autostart(self, enabled: bool) -> None:
        if self.autostart is None:
            raise OSError("Start with Windows is only available on Windows")
        self.autostart.set_enabled(enabled)
