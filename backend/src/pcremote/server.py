"""WebSocket server: /health, Origin rejection, PIN auth, session takeover, dispatch.

One phone controls the PC at a time. Two may be connected if the owner allows it (M9.8): who
gets in is decided in ``sessions.py``, whose turn it is in ``turns.py``.

Built on the modern ``websockets.asyncio.server`` API (handler takes one
``connection`` argument; ``process_request(connection, request)``).
"""
from __future__ import annotations

import asyncio
import json
import logging
import math
import secrets
import socket
import sys
import threading
import time
from collections.abc import Callable, Coroutine, Sequence
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import replace
from functools import partial
from typing import Any, TypeVar
from urllib.parse import urlsplit

from websockets.asyncio.server import Server, ServerConnection, serve
from websockets.exceptions import ConnectionClosed
from websockets.http11 import Request, Response

from .app_icons import IconStore
from .app_match import program_names
from .app_service import AppService
from .auth_throttle import AuthThrottle
from .browser_tabs import TabJump
from .ballistics import PointerBallistics
from .config import ConfigError, ServerConfig, update_display_name
from . import browser_controls
from .cursor_watch import CursorWatch
from .display_setup import Change, DisplaySetup
from .display_switch import DisplayChangeGuard
from .display_trial import Outcome
from .display_backend import (
    check_change,
    DisplayProvider,
    display_at,
    contains,
    display_center,
    display_rect,
    find_display,
    sort_displays,
)
from .focus import DEFAULT_CHECK_DELAYS, FocusProbe, FocusWatcher
from .focus_rules import effective_popup_mode, is_popup_shortcut, is_text_input
from .fullscreen_button import Rect, center
from .fullscreen_flow import enter_fullscreen
from .input_backend import InputBackend
from .clipboard import Clipboard, ClipboardWorker
from .launcher import WINDOW_CHANGES, AppLauncher
from .media import MediaController, VideoWindow, fullscreen_reply
from .net_policy import Route, client_route, is_shared_address
from .power import PowerControl, PowerProvider
from .sessions import Session, admit
from .sleep_clock import Clock
from .sleep_timer import SleepTimer
from .turns import Turns, is_action
from .window_desk import WindowDesk, WindowService, display_of
from .window_actions import WindowActions
from .window_list import WindowList
from .protocol import (
    DISPLAY_SETUP_ACTIONS,
    PROTOCOL_VERSION,
    AppLaunchMessage,
    AppResultMessage,
    AppsGetMessage,
    AuthMessage,
    AuthOkMessage,
    BrowserActionMessage,
    BrowserTab,
    ClickMessage,
    ClientMessage,
    ClipboardGetMessage,
    ClipboardResultMessage,
    ClipboardSetMessage,
    ConfigMessage,
    ConfirmDisplayChangeMessage,
    CursorWatchMessage,
    DeskMessage,
    DisplayChangePendingMessage,
    DisplayInfo,
    DisplayProfileDeleteMessage,
    DisplayProfileSaveMessage,
    DisplaySetupGetMessage,
    DisplaySetupRequest,
    DisplaysMessage,
    ErrorMessage,
    FocusDisplayMessage,
    FocusMessage,
    GetDisplaysMessage,
    HelloMessage,
    IconGetMessage,
    IconMessage,
    KeyMessage,
    LockStateMessage,
    MediaMessage,
    MediaSession,
    MediaSessionMessage,
    MediaStateMessage,
    MouseButtonMessage,
    MoveMessage,
    PingMessage,
    PongMessage,
    PowerMessage,
    PowerResultMessage,
    ProtocolError,
    RenameDisplayMessage,
    SetDisplayConfigMessage,
    SetAppVolumeMessage,
    SetBrightnessMessage,
    ScrollMessage,
    ServerMessage,
    TextMessage,
    TimerCancelMessage,
    TimerGetMessage,
    TimerMessage,
    TimerSetMessage,
    TimerStateMessage,
    TurnAckMessage,
    WindowActionMessage,
    WindowListGetMessage,
    WindowMoveMessage,
    WindowResultMessage,
    WindowsGetMessage,
    parse_client_message,
    serialize_server_message,
)

log = logging.getLogger("pcremote.server")

WS_PATH = "/ws"
HEALTH_PATH = "/health"
CLOSE_GOING_AWAY = 1001  # the app reconnects by itself unless a PC_* power reason says otherwise
POWER_CLOSE_REASONS = {
    "shutdown": "PC_SHUTTING_DOWN",
    "restart": "PC_RESTARTING",
    "sleep": "PC_SLEEPING",
    "hibernate": "PC_HIBERNATING",
}
POWER_FLUSH_TIMEOUT_S = 0.4  # bounded flush so OS shutdown/sleep is never delayed
CLOSE_TRY_LATER = 1013
CLOSE_AUTH_FAILED = 4001
CLOSE_REPLACED = 4002
CLOSE_TWO_PHONES = 4003  # turned away: two phones already take turns
AUTH_TIMEOUT_S = 10.0
AUTH_FAIL_DELAY_S = 0.5
MAX_AUTH_ATTEMPTS = 3
MAX_AUTH_NOISE = 10  # invalid or non-auth messages before login
MAX_PENDING_TOTAL = 16  # connections that have not logged in yet
MAX_PENDING_PER_IP = 4
MAX_BACKGROUND = 32  # requests of one phone waiting for Windows
MAX_REMEMBERED_REQUESTS = 256
WARN_INTERVAL_S = 10.0
PING_INTERVAL_S = 15.0
PING_TIMEOUT_S = 10.0
CLOSE_TIMEOUT_S = 1.0  # a phone that is gone never answers the close
HOLD_PING_S = 1.0  # while the phone holds a mouse button...
HOLD_PONG_S = 3.0  # ...it is released if the phone stops answering for this long
CLICK_SLOP_PX = 8  # moving further with the button held is a drag, not a click
LOCK_CHECK_S = 2.0
MAX_FRAME_BYTES = 64 * 1024  # a 1024-char text frame is < 13 KiB even fully \u-escaped
DISPLAY_QUERY_TIMEOUT_S = 3.0
DISPLAY_LABEL_MAX_AGE_S = 30.0
FULLSCREEN_ACTIVATE_TIMEOUT_S = 2.0
FOCUS_QUERY_TIMEOUT_S = 0.3
TAB_SHOWN_TIMEOUT_S = 0.5  # the caption follows a tab change with a delay


def set_tcp_nodelay(connection: Any) -> bool:
    """Disable Nagle on the connection's TCP socket. Returns True on success."""
    sock = connection.transport.get_extra_info("socket")
    if sock is None:
        return False
    try:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except OSError as exc:
        log.warning("could not set TCP_NODELAY: %s", exc)
        return False
    return True


def peer_ip(connection: ServerConnection) -> str:
    addr = connection.remote_address
    return str(addr[0]) if addr else "?"


def local_ip(connection: ServerConnection) -> str:
    """This PC's address that the client connected to."""
    addr = connection.local_address
    return str(addr[0]) if addr else "?"


# Answered by a background task, because Windows may take seconds. (Keep / Revert is never
# refused for a full queue, so ConfirmDisplayChangeMessage isn't here.)
BACKGROUND_MESSAGES = (BrowserActionMessage, ClipboardGetMessage, ClipboardSetMessage, MediaSessionMessage,
                       GetDisplaysMessage, FocusDisplayMessage, RenameDisplayMessage,
                       SetDisplayConfigMessage, DisplaySetupGetMessage, DisplayProfileSaveMessage,
                       DisplayProfileDeleteMessage, PowerMessage,
                       TimerGetMessage, TimerSetMessage, TimerCancelMessage,
                       AppsGetMessage, AppLaunchMessage,
                       WindowsGetMessage, WindowMoveMessage, WindowListGetMessage, WindowActionMessage,
                       IconGetMessage)


# All that a phone on the remote route may send. Whatever is added to the protocol later is
# refused there until it gets its own permission. The last four rows check theirs.
REMOTE_MESSAGES = (MoveMessage, ScrollMessage, ClickMessage, MouseButtonMessage, TextMessage,
                   KeyMessage, MediaMessage, ConfigMessage, PingMessage, AuthMessage,
                   MediaSessionMessage, SetAppVolumeMessage, SetBrightnessMessage,
                   GetDisplaysMessage, FocusDisplayMessage,
                   ClipboardGetMessage, ClipboardSetMessage,
                   RenameDisplayMessage,
                   AppsGetMessage, AppLaunchMessage, IconGetMessage,
                   SetDisplayConfigMessage, ConfirmDisplayChangeMessage)


_Result = TypeVar("_Result")
_Located = TypeVar("_Located", MediaSession, BrowserTab)


class _PageSteps:
    """``fullscreen_flow.PageSteps`` for one request of the phone."""

    def __init__(self, server: PcRemoteServer, conn: ServerConnection, hwnd: int, check_text: bool) -> None:
        self._server, self._conn, self._hwnd, self._check_text = server, conn, hwnd, check_text
        self._pointer: tuple[tuple[int, int], tuple[int, int] | None] | None = None  # before, after

    def alive(self) -> bool:
        return self._server.connected(self._conn)

    async def on_page(self, step: str, *args: Any) -> Any:
        result = await self._server.media.on_page(step, self._hwnd, *args)
        log.debug("fullscreen step %s: %s", step, result)
        return result

    def hover(self, area: Rect) -> bool:
        phone = self._server.sessions.get(self._conn)
        if phone is None:
            return False
        inp, lock, (x, y) = self._server.input, phone.lock_rect, center(area)
        if phone.holding or (lock is not None and not contains(lock, x, y)):
            return False
        before = inp.cursor_position()
        if not inp.warp_cursor(x, y):
            return False
        inp.move_cursor_pixels(4, 4)  # the pointer may have been there already
        if before is not None:
            self._pointer = before, inp.cursor_position()
        return True

    def restore_pointer(self) -> None:
        """Undo ``hover``, unless the pointer was moved since then."""
        if self._pointer is not None and self.alive() and self._server._cursor_position() == self._pointer[1]:
            self._server.input.warp_cursor(*self._pointer[0])

    async def typing(self) -> bool:
        typing = self._check_text and await self._server._typing()
        log.debug("fullscreen step F: %s", "skipped, a text field has the focus" if typing else "sent")
        return typing

    def send_f(self) -> None:
        self._server.input.send_key("f", [])


class PcRemoteServer:
    """Remote control server with one phone in control at a time."""

    def __init__(
        self,
        config: ServerConfig,
        input_backend: InputBackend,
        ballistics: PointerBallistics | None = None,
        *,
        hostname: str | None = None,
        auth_timeout: float = AUTH_TIMEOUT_S,
        auth_fail_delay: float = AUTH_FAIL_DELAY_S,
        max_auth_attempts: int = MAX_AUTH_ATTEMPTS,
        focus_probe_factory: Callable[[], FocusProbe] | None = None,
        focus_check_delays: tuple[float, ...] | None = None,
        clipboard: Clipboard | None = None,
        media: MediaController | None = None,
        displays: DisplayProvider | None = None,
        power: PowerProvider | None = None,
        throttle: AuthThrottle | None = None,
        clock: Clock | None = None,
        launcher: AppLauncher | None = None,
        icons: IconStore | None = None,
        windows: WindowDesk | None = None,
        power_watcher_factory: Callable[[Callable[[str], None]], Any] | None = None,
    ) -> None:
        if config.auth_enabled and not config.pin:
            raise ValueError("auth is enabled but no PIN is configured")
        self.config = config
        self.input = input_backend
        self.ballistics = ballistics or PointerBallistics.from_config(config.ballistics)
        self.hostname = hostname or socket.gethostname()
        self.auth_timeout = auth_timeout
        self.auth_fail_delay = auth_fail_delay
        self.max_auth_attempts = max_auth_attempts
        self.throttle = throttle or AuthThrottle()
        self.discovery_error: str | None = None  # set when phones can't find this PC
        self._pending: dict[str, int] = {}  # connections before login, per address
        self._warn_at: dict[str, float] = {}
        self.sessions: dict[ServerConnection, Session] = {}  # one phone, or two that take turns
        self._current: Session | None = None  # whose pointer settings apply: it had the last turn
        self.turns: Turns[Session] = Turns(self._keeps_turn, self._turn_changed)
        self.refused_remote: str | None = None  # shared-range address turned away last
        self._entering_fullscreen = False
        self._server: Server | None = None
        self._bg: set[asyncio.Task[Any]] = set()
        self._loop: asyncio.AbstractEventLoop | None = None
        self.clipboard = ClipboardWorker(clipboard) if clipboard is not None else None
        # No controller = media control not offered: requests answer "available": false.
        self.media = media or MediaController(None)
        self.browser_probe = browser_controls.foreground if sys.platform == "win32" and not config.dry_run else None
        # No provider = multi-monitor control not offered ("available": false).
        self.displays = displays
        self.power = PowerControl(power)
        self._power_watcher_factory = power_watcher_factory
        self._power_watcher: Any | None = None
        self.timer = SleepTimer(
            self.power, config.config_path, clock=clock,
            allowed=lambda: self.config.timer_enabled and self.config.auth_enabled,
            skip=lambda: "display_trial" if self.display_guard.pending else None,
            on_change=self._timer_changed)
        self.power.timer_active = lambda: self.timer.active
        self.display_guard = DisplayChangeGuard(displays, on_outcome=self._display_outcome)
        self.display_setup = DisplaySetup(displays, config, self.display_guard)
        self._trying: Change | None = None  # the profile or display that is being tried
        self._pc_waits: asyncio.Future[str] | None = None  # the PC's window, for the first news
        self.apps = AppService(
            launcher, config,
            route=lambda: None if self._current is None else self._current.route,  # two: both "lan"
            in_the_way=self._in_the_way,
            icons=icons, display_ids=self._display_ids)
        self.windows = WindowService(
            windows, icons, self._list_displays,
            names=lambda: program_names(self.apps.entries()),
            in_the_way=self._in_the_way)
        # Without the launcher nobody can say whether this user is at an unlocked screen.
        usable = None if launcher is None else launcher.desk.usable
        self.window_list = WindowList(windows, usable, config, self._list_displays, self.apps.entries, icons)
        self.window_actions = WindowActions(windows, usable, self.window_list, self._list_displays,
                                            connected=lambda phone: self.connected(phone.conn) and (
                                                not phone.takes_turns or self.turns.owner is phone),
                                            in_the_way=self._in_the_way)
        self.icons = icons
        self._listing_tabs = asyncio.Lock()
        self._display_busy = asyncio.Lock()  # requests apply in arrival order (lock, unlock...)
        self._display_label_cache: dict[tuple[int, int, int, int], tuple[str, str]] = {}
        self._display_labels_at = 0.0
        self._label_refresh: asyncio.Task[None] | None = None
        self._label_deadline = 0.0
        # Own threads: a call stuck in a driver must not use up asyncio's shared ones.
        self._display_pool = ThreadPoolExecutor(3, thread_name_prefix="pcremote-display")
        self._panel_call: Future[list[DisplayInfo]] | None = None  # latest brightness access
        self._focus_phone: ServerConnection | None = None  # its action made us look at the focus
        self.focus: FocusWatcher | None = None
        if focus_probe_factory is not None:  # the probe is created only when first needed
            self.focus = FocusWatcher(focus_probe_factory, self._focus_changed,
                                      delays=focus_check_delays or DEFAULT_CHECK_DELAYS)

    @property
    def auth_required(self) -> bool:
        return self.config.auth_enabled

    @property
    def active(self) -> ServerConnection | None:
        """The phone in control, or the one that was it last (any thread)."""
        phone = self._current
        return None if phone is None else phone.conn

    def connected(self, conn: ServerConnection) -> bool:
        """Is this phone still logged in? What it started must end when it isn't."""
        return conn in self.sessions

    def _in_the_way(self) -> bool:
        """No window may be changed now (any thread)."""
        return self.display_guard.pending or self._entering_fullscreen

    # Of the phone in control; there is usually only this one.

    @property
    def remote(self) -> bool:
        return self._current is not None and self._current.remote

    @property
    def sensitivity(self) -> float:
        return 1.0 if self._current is None else self._current.sensitivity

    @property
    def client_popup_mode(self) -> str | None:
        return None if self._current is None else self._current.popup_mode

    @property
    def keyboard_popup_mode(self) -> str:
        """The stricter of PC config and phone."""
        return effective_popup_mode(self.config.keyboard_popup_mode, self.client_popup_mode)

    @property
    def locked_display(self) -> str | None:
        return None if self._current is None else self._current.locked_display

    @property
    def in_control(self) -> Session | None:
        """The same phone, with all that belongs to it (event-loop thread)."""
        return self._current

    def _popup_mode(self, phone: Session) -> str:
        return effective_popup_mode(self.config.keyboard_popup_mode, phone.popup_mode)

    @property
    def port(self) -> int:
        """Actually bound TCP port (useful with ``ws_port=0``)."""
        sockets = self._server.sockets if self._server is not None else ()
        if not sockets:  # not started, or closing (websockets returns () then)
            raise RuntimeError("server not listening")
        try:
            return int(sockets[0].getsockname()[1])
        except OSError as exc:  # another thread asked just while the socket was closing
            raise RuntimeError("server not listening") from exc

    # -- lifecycle -------------------------------------------------------------

    async def start(self) -> None:
        self._loop = asyncio.get_running_loop()
        await self.timer.start()
        self._server = await serve(
            self.handle_connection, self.config.host, self.config.ws_port,
            process_request=self.process_request,
            ping_interval=PING_INTERVAL_S, ping_timeout=PING_TIMEOUT_S,
            max_size=MAX_FRAME_BYTES, compression=None, close_timeout=CLOSE_TIMEOUT_S,
        )
        log.info("WebSocket server listening on ws://%s:%d%s (auth %s)",
                 self.config.host, self.port, WS_PATH,
                 "PIN" if self.auth_required else "disabled")
        if self.config.remote_enabled:
            ready = self.config.auth_enabled and self.config.remote_phone and self.config.remote_address
            log.info("remote route: %s", f"{self.config.remote_phone} may connect to "
                     f"{self.config.remote_address}, PIN required" if ready else
                     "closed until a PIN, the phone's address and this PC's address are set")
        if self.focus is not None:
            self.focus.start()
        if self._power_watcher_factory is not None:
            self._power_watcher = self._power_watcher_factory(self._on_system_power_threadsafe)
            self._power_watcher.start()
        self.media.warm_up()

    async def stop(self) -> None:
        if self._power_watcher is not None:
            watcher, self._power_watcher = self._power_watcher, None
            await asyncio.to_thread(watcher.stop)
        for phone in self.sessions.values():
            phone.clipboard = False
        await self.timer.close()
        if self.focus is not None:
            await asyncio.to_thread(self.focus.stop)
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None
        self.display_guard.abort()
        await self.display_guard.idle()
        # A nickname write already sent to a worker must finish before the GUI
        # can restart with the same in-memory config.
        async with self._display_busy:
            pass
        for task in list(self._bg):
            task.cancel()
        self.apps.close()
        self.media.close()
        for phone in list(self.sessions.values()):
            self._end_session(phone)
        self._let_go()
        self.display_setup.close()
        self._display_pool.shutdown(wait=False, cancel_futures=True)

    # -- HTTP layer ------------------------------------------------------------

    def process_request(self, connection: ServerConnection, request: Request) -> Response | None:
        if self._route(connection) is None:
            ip = peer_ip(connection)
            if is_shared_address(ip):
                self.refused_remote = ip
                self._warn("remote", "refused %s: remote access is off or not allowed for this "
                           "phone and address", ip)
            else:
                self._warn("foreign", "rejected a client outside the local network: %s",
                           connection.remote_address)
            return connection.respond(403, "Forbidden\n")
        if "Origin" in request.headers:  # browsers always send it; our app never does
            self._warn("origin", "rejected request with Origin %.200r", request.headers["Origin"])
            return connection.respond(403, "Forbidden\n")
        path = urlsplit(request.path).path
        if path == HEALTH_PATH:
            body = json.dumps({"status": "ok", "app": "pcremote",
                               "version": PROTOCOL_VERSION, "hostname": self.hostname})
            response = connection.respond(200, body)
            del response.headers["Content-Type"]
            response.headers["Content-Type"] = "application/json"
            return response
        if path == WS_PATH:
            return None
        return connection.respond(404, "Not Found\n")

    def _route(self, conn: ServerConnection) -> Route | None:
        """Checked again whenever it matters: the owner can change the permission any time."""
        return client_route(peer_ip(conn), local_ip(conn), self.config)

    # -- WebSocket session -----------------------------------------------------

    async def handle_connection(self, conn: ServerConnection) -> None:
        set_tcp_nodelay(conn)
        peer, ip = conn.remote_address, peer_ip(conn)
        if (self._pending.get(ip, 0) >= MAX_PENDING_PER_IP
                or sum(self._pending.values()) >= MAX_PENDING_TOTAL):
            self._warn("pending", "too many connections without login; refused %s", ip)
            await conn.close(CLOSE_TRY_LATER, "TOO_MANY_CONNECTIONS")
            return
        log.debug("client connected: %s", peer)
        self._pending[ip] = self._pending.get(ip, 0) + 1
        login = None
        try:
            login = await self._login(conn, ip)
            if login is not None:
                route = self._route(conn)
                if route is None or (route == "remote" and not login[1]):
                    login = None  # the permission ended while the phone was logging in
                    await conn.close(CLOSE_GOING_AWAY, "REMOTE_ACCESS_OFF")
        except ConnectionClosed:
            pass
        finally:
            self._pending[ip] -= 1
            if not self._pending[ip]:
                del self._pending[ip]
        if login is None:
            log.debug("client disconnected before login: %s", peer)
            return
        try:
            if await self._promote(conn, *login):
                await self._serve_session(conn)
        except ConnectionClosed:
            pass
        finally:
            phone = self.sessions.get(conn)
            if phone is not None:
                self._end_session(phone)
                log.info("session ended: %s", peer)
            else:
                log.info("client disconnected: %s", peer)

    async def _login(self, conn: ServerConnection, ip: str) -> tuple[str, bool, str | None] | None:
        """Greet the client: (name, PIN verified, share ID), or None when it was turned away."""
        require_pin = self.auth_required
        await self._send(conn, HelloMessage(self.hostname, require_pin))
        if require_pin:
            auth = await self._authenticate(conn, ip)
            return None if auth is None else (auth.client_name, True, auth.share_id)
        if self.auth_required:  # switched on while we were saying hello
            await conn.close(CLOSE_GOING_AWAY, "PIN_REQUIRED")
            return None
        return "", False, None

    async def _authenticate(self, conn: ServerConnection, ip: str) -> AuthMessage | None:
        """Run the PIN exchange: the right login, or None after closing with 4001."""
        failures = noise = 0
        try:
            async with asyncio.timeout(self.auth_timeout):
                while noise < MAX_AUTH_NOISE:
                    try:
                        msg = parse_client_message(await conn.recv())
                    except ProtocolError as exc:
                        noise += 1
                        await self._send(conn, ErrorMessage(exc.code, exc.message))
                        continue
                    if not isinstance(msg, AuthMessage):
                        noise += 1
                        await self._send(conn, ErrorMessage("UNAUTHORIZED", "Authenticate first"))
                        continue
                    # No await from here until the attempt is counted: parallel
                    # connections must not pass the check together.
                    wait = self.throttle.retry_after(ip)
                    if wait > 0:
                        await self._send(conn, ErrorMessage(
                            "AUTH_FAILED",
                            f"Too many wrong PINs. Try again in {math.ceil(wait)} s."))
                        await conn.close(CLOSE_AUTH_FAILED, "AUTH_THROTTLED")
                        return None
                    if secrets.compare_digest(msg.pin.encode("utf-8", "replace"),
                                              self.config.pin.encode()):
                        self.throttle.success(ip)
                        return msg
                    self.throttle.failure(ip)
                    failures += 1
                    log.warning("wrong PIN from %s (%d/%d)", ip, failures, self.max_auth_attempts)
                    await asyncio.sleep(self.auth_fail_delay)
                    await self._send(conn, ErrorMessage("AUTH_FAILED", "Wrong PIN"))
                    if failures >= self.max_auth_attempts:
                        await conn.close(CLOSE_AUTH_FAILED, "AUTH_FAILED")
                        return None
        except TimeoutError:
            self._warn("timeout", "auth timeout from %s", ip)
            await self._send(conn, ErrorMessage("AUTH_FAILED", "Authentication timed out"))
            await conn.close(CLOSE_AUTH_FAILED, "AUTH_TIMEOUT")
            return None
        await conn.close(CLOSE_AUTH_FAILED, "AUTH_FAILED")
        return None

    def _warn(self, kind: str, message: str, *args: object) -> None:
        """Warn about something any device on the network can trigger: rarely, so that it
        can't push useful lines out of the small log file."""
        now = time.monotonic()
        if now >= self._warn_at.get(kind, 0.0):
            self._warn_at[kind] = now + WARN_INTERVAL_S
            log.warning(message, *args)
        else:
            log.debug(message, *args)

    def pin_changed(self) -> None:
        """A new PIN is set (event-loop thread): whoever is connected must enter it."""
        self.throttle.reset()
        self.timer.revoke()
        self._spawn(self.timer.check())
        for phone in list(self.sessions.values()):
            self._disconnect(phone, CLOSE_AUTH_FAILED, "PIN_CHANGED")

    def settings_changed(self) -> None:
        """A switch changed ``config`` (event-loop thread); most settings are read live."""
        self.refused_remote = None
        self._spawn(self.timer.check())  # its permission may be gone
        if self.focus is not None and self.keyboard_popup_mode == "disabled":
            self.focus.reset()  # drop pending samples: no UI Automation from here on
        for phone in list(self.sessions.values()):
            reason = self._outdated(phone)
            if reason is not None:
                self._disconnect(phone, CLOSE_GOING_AWAY, reason)
        if not self._sharing:
            self._end_sharing()
        self._timer_changed()  # what the phones may do with it, too
        for conn, phone in self.sessions.items():
            if phone.apps_listens:
                self._spawn(self._send_apps_state(conn))
            news = self.window_list.news(phone)
            if news is not None:
                self._spawn(self._send_if_here(conn, news))

    def _outdated(self, phone: Session) -> str | None:
        """Why this phone has to connect again after a setting was changed."""
        if self._route(phone.conn) is None:
            return "REMOTE_ACCESS_OFF"
        if self.auth_required and not phone.verified:
            return "PIN_REQUIRED"
        # The app learns about text transfer and turns, and away from home about apps, only
        # while it connects.
        if ((self.clipboard and self._clipboard_allowed(phone) and not phone.clipboard)
                or (self.apps.offered() is not None and not phone.apps_told)
                or (self._can_take_turns(phone) and not phone.takes_turns)):
            return "SETTINGS_CHANGED"
        return None

    def _disconnect(self, phone: Session, code: int, reason: str) -> None:
        """End this session now; its connection closes in the background."""
        log.info("disconnecting %s: %s", phone.conn.remote_address, reason)
        self._end_session(phone)  # frames still buffered are dropped
        # Don't await: a dead old socket could stall the new client for close_timeout.
        self._spawn(phone.conn.close(code, reason))

    def _on_system_power_threadsafe(self, event: str) -> None:
        """Win32 power-watcher callback (watcher thread): notify phones and wait briefly to flush."""
        loop = self._loop
        if loop is None or loop.is_closed():
            return
        done = threading.Event()
        try:
            loop.call_soon_threadsafe(self.handle_system_power_event, event, done)
        except RuntimeError:
            return
        if event in ("shutdown", "sleep"):
            done.wait(timeout=POWER_FLUSH_TIMEOUT_S + 0.15)

    def handle_system_power_event(self, event: str, done: threading.Event | None = None) -> None:
        """Handle an OS shutdown, cancelled shutdown, or sleep broadcast (event-loop thread)."""
        if event == "shutdown_canceled":
            action = self.power.cancel_pending()
            if action is not None:
                log.info("Windows shutdown/restart canceled; notifying phone(s) (%s)", action)
                msg = PowerResultMessage(action, "failed")
                for conn, phone in list(self.sessions.items()):
                    if not phone.remote:
                        self._spawn(self._send_if_here(conn, msg))
            if done is not None:
                done.set()
            return
        if event not in ("shutdown", "sleep"):
            if done is not None:
                done.set()
            return
        resolved = self.power.resolve_system_event(event)
        reason = POWER_CLOSE_REASONS.get(resolved, "PC_SHUTTING_DOWN")
        log.info("system power transition (%s -> %s); notifying %d session(s)",
                 event, reason, len(self.sessions))
        self._spawn(self._close_for_power(reason, done))

    async def _close_for_power(self, reason: str, done: threading.Event | None) -> None:
        """Release input state and flush an explicit power close reason to every connected phone."""
        try:
            phones = list(self.sessions.values())
            for phone in phones:
                self._end_session(phone)
            if phones:
                try:
                    await asyncio.wait_for(
                        asyncio.gather(
                            *(phone.conn.close(CLOSE_GOING_AWAY, reason) for phone in phones),
                            return_exceptions=True,
                        ),
                        timeout=POWER_FLUSH_TIMEOUT_S,
                    )
                except TimeoutError:
                    log.debug("timed out waiting for close acknowledgement on %s", reason)
        finally:
            if done is not None:
                done.set()

    async def _promote(self, conn: ServerConnection, client_name: str, verified: bool,
                       share_id: str | None = None) -> bool:
        """Log ``conn`` in. The phones that have to go for it get 4002. False: turned away."""
        new = Session(conn, CursorWatch(self._cursor_position), client_name, verified,
                      remote=self._route(conn) == "remote", share_id=share_id,
                      known_turn=self.turns.number)
        new.takes_turns = self._can_take_turns(new)
        leaving = admit(new, list(self.sessions.values()))
        if leaving is None:
            log.info("turned away %s: two phones are connected", conn.remote_address)
            # An older app knows only 4002; both codes keep it from trying again by itself.
            await conn.close(CLOSE_REPLACED if share_id is None else CLOSE_TWO_PHONES, "TWO_PHONES")
            return False
        for old in leaving:
            log.info("session %s replaced by %s", old.conn.remote_address, conn.remote_address)
            self._disconnect(old, CLOSE_REPLACED, "REPLACED_BY_NEW_SESSION")
        self.sessions[conn] = new
        if len(self.sessions) == 1:
            self._hand_over(new)
            # A previous teardown may have encountered a partial SendInput batch.
            self.input.release_all()
        new.clipboard = verified and self.clipboard is not None and self._clipboard_allowed(new)
        session_id = secrets.token_hex(4)
        log.info("authenticated %s (%r) session=%s%s%s", conn.remote_address,
                 client_name or "unnamed", session_id, " (remote route)" if new.remote else "",
                 f" (takes turns, {len(self.sessions)} connected)" if new.takes_turns else "")
        apps = self.apps.offered()
        new.apps_told = apps is not None
        # No Power menu, timer or display setup over the remote route: it doesn't hear of them.
        await self._send(conn, AuthOkMessage(session_id, new.clipboard,
                                             () if new.remote else self.power.actions,
                                             None if new.remote or not self.timer.supported
                                             else self._timer_actions(new),
                                             apps, self.display_setup.offered and not new.remote,
                                             self.windows.desk is not None and not new.remote,
                                             self.displays is not None and not new.remote,
                                             self.turns.view(new) if new.takes_turns else None,
                                             *self.window_list.offered(new)))
        if not new.remote:
            self._spawn(self.power.watch(lambda: self.connected(conn), partial(self._lock_news, new)))
        return True

    # -- two phones, one at a time (M9.8) ----------------------------------------------

    @property
    def _sharing(self) -> bool:
        return self.config.two_phones_enabled and self.config.auth_enabled

    def _can_take_turns(self, phone: Session) -> bool:
        return self._sharing and phone.verified and not phone.remote and phone.share_id is not None

    def _keeps_turn(self, phone: Session) -> bool:
        """However long it takes: a held button, work of the PC for it, its display trial."""
        return bool(phone.holding or phone.working or self.display_guard.held_by(phone.conn))

    def _turn_changed(self) -> None:
        if self.turns.owner is not None:
            self._hand_over(self.turns.owner)
        for conn, phone in self.sessions.items():
            if phone.takes_turns:  # in this order on the wire, too: sends are first come, first served
                self._spawn(self._send_if_here(conn, self.turns.view(phone)))

    def _hand_over(self, phone: Session | None) -> None:
        """From here on ``phone``'s cursor lock and speed apply, and nothing left of the other's."""
        before, self._current = self._current, phone
        if before is phone:
            return
        self.media.change_owner()
        self.ballistics.reset()
        if self.focus is not None:
            self.focus.reset()
        lock = None if phone is None else phone.lock_rect
        if lock != (None if before is None else before.lock_rect):
            self.input.set_cursor_lock(lock)

    def _end_sharing(self) -> None:
        """The switch or the PIN was turned off: the phone that had the last turn stays."""
        phones = [p for p in self.sessions.values() if p.takes_turns]
        for phone in phones:
            phone.takes_turns = False
            if phone is not self._current:
                self._disconnect(phone, CLOSE_REPLACED, "TWO_PHONES_OFF")

    def _clipboard_allowed(self, phone: Session) -> bool:
        """May this phone transfer text? (It also needs the PIN.)"""
        cfg = self.config
        return (cfg.auth_enabled and cfg.clipboard_enabled
                and (not phone.remote or cfg.remote_clipboard_enabled))

    async def _clipboard_request(
        self, conn: ServerConnection, msg: ClipboardGetMessage | ClipboardSetMessage
    ) -> None:
        def allowed() -> bool:
            phone = self.sessions.get(conn)
            return phone is not None and phone.clipboard and self._clipboard_allowed(phone)

        reply = ClipboardResultMessage(msg.request_id, "disabled")
        if self.clipboard and allowed():
            result = await self.clipboard.execute(msg, allowed)
            if allowed():
                reply = result
        if self.connected(conn):
            await self._send_quietly(conn, reply)

    # -- sleep timer -------------------------------------------------------------------

    def cancel_timer(self, timer_id: str, revision: int) -> None:
        """From the PC's own window or tray (event-loop thread)."""
        self._spawn(self.timer.cancel(timer_id, revision))

    def _timer_allowed(self, phone: Session | None) -> bool:
        """May this phone use the timer?"""
        return (phone is not None and phone.verified and not phone.remote
                and self.config.timer_enabled and self.config.auth_enabled)

    def _timer_actions(self, phone: Session | None) -> tuple[str, ...]:
        return self.timer.actions if self._timer_allowed(phone) else ()

    def _timer_state(self, conn: ServerConnection, request_id: str | None = None,
                     result: str | None = None) -> TimerStateMessage:
        actions = self._timer_actions(self.sessions.get(conn))
        if not actions:
            return TimerStateMessage((), request_id=request_id, result=result)
        return TimerStateMessage(actions, self.timer.info(), self.timer.last, request_id, result)

    def _timer_changed(self) -> None:
        for conn, phone in self.sessions.items():
            if phone.timer_told:
                self._spawn(self._send_timer_state(conn))

    async def _send_timer_state(self, conn: ServerConnection) -> None:
        if self.connected(conn):  # the state is read now, so the latest news always comes last
            await self._send_quietly(conn, self._timer_state(conn))

    def _timer_call(self, phone: Session, msg: TimerMessage,
                    seen: dict[str, tuple[TimerMessage, asyncio.Task[str | None]]]) -> asyncio.Task[str | None]:
        """Carry out ``msg`` once, however often the phone repeats it."""
        known = seen.get(msg.request_id)
        if known is not None:
            if known[0] != msg:
                raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
            return known[1]
        phone.timer_told = True
        task = self._spawn(self._timer_command(phone.conn, msg))
        seen[msg.request_id] = msg, task
        if len(seen) > MAX_REMEMBERED_REQUESTS:
            del seen[next(iter(seen))]
        return task

    async def _timer_command(self, conn: ServerConnection, msg: TimerMessage) -> str | None:
        def still() -> bool:
            return self._timer_allowed(self.sessions.get(conn))

        if isinstance(msg, TimerGetMessage):
            return None
        if not still():
            return "disabled"
        if isinstance(msg, TimerSetMessage):
            return await self.timer.set(msg.action, msg.seconds, msg.id, msg.revision, still=still)
        return await self.timer.cancel(msg.id, msg.revision, still=still)

    async def _timer_request(self, conn: ServerConnection, request_id: str,
                             call: asyncio.Task[str | None]) -> None:
        result = await asyncio.shield(call)
        if self.connected(conn):
            await self._send_quietly(conn, self._timer_state(conn, request_id, result))

    # -- approved apps -----------------------------------------------------------------

    async def _send_apps_state(self, conn: ServerConnection, request_id: str | None = None) -> None:
        reply = await self.apps.state(request_id)
        phone = self.sessions.get(conn)
        if phone is not None:
            phone.icon_keys["apps"] = {app.icon_key for app in reply.apps if app.icon_key is not None}
            await self._send_quietly(conn, reply)

    async def _app_request(self, conn: ServerConnection, msg: AppLaunchMessage,
                           call: asyncio.Task[AppResultMessage]) -> None:
        result = await asyncio.shield(call)
        if self.connected(conn):
            await self._send_quietly(conn, result)

    # -- windows, icons ----------------------------------------------------------------

    async def _window_request(self, phone: Session, msg: DeskMessage) -> None:
        reply = await self.windows.answer(msg, lambda: self.connected(phone.conn),
                                          partial(self.window_list.number, phone))
        if reply.window is not None and reply.window.icon_key is not None:
            phone.icon_keys.setdefault("front", set()).add(reply.window.icon_key)
        await self._send_if_here(phone.conn, reply)

    async def _window_list_request(self, phone: Session, msg: WindowListGetMessage) -> None:
        await self.window_list.answer(phone, msg, partial(self._send_if_here, phone.conn))

    async def _window_action_request(self, phone: Session, call: asyncio.Task[WindowResultMessage]) -> None:
        await self._send_if_here(phone.conn, await asyncio.shield(call))

    async def _icon_request(self, phone: Session, msg: IconGetMessage) -> None:
        """Only pictures that this phone was told of, and still is allowed to see."""
        def told() -> bool:
            return any(msg.key in keys for keys in phone.icon_keys.values())

        png = await self.icons.get(msg.key) if self.icons is not None and told() else None
        await self._send_if_here(phone.conn, IconMessage(msg.request_id, msg.key, png if told() else None))

    async def _lock_news(self, phone: Session, msg: ServerMessage) -> None:
        if isinstance(msg, LockStateMessage) and msg.locked:
            self.window_list.forget(phone)
            browser_controls.snapshot(phone, None)
        await self._send_if_here(phone.conn, msg)

    async def _list_displays(self) -> list[DisplayInfo]:
        if self.displays is None:
            return []
        return await self._display_call(self.displays.list_displays, refresh_brightness=False)

    async def _display_ids(self, places: Sequence[tuple[int, int, int, int]]) -> dict[tuple[int, int, int, int], str]:
        try:
            displays = await self._list_displays()
        except Exception:
            log.debug("no displays for the apps", exc_info=True)
            return {}
        return {place: shown for place in places if (shown := display_of(displays, place)) is not None}

    async def _serve_session(self, conn: ServerConnection) -> None:
        requests: dict[str, None] = {}  # recent clipboard request ids, oldest first
        setup_requests: dict[str, None] = {}  # the same for the display setup
        timer_calls: dict[str, tuple[TimerMessage, asyncio.Task[str | None]]] = {}
        while True:
            raw = await conn.recv()
            phone = self.sessions.get(conn)
            if phone is None:
                continue  # replaced: drop buffered frames until our 4002 close lands
            try:
                msg = parse_client_message(raw)
                if phone.takes_turns and not self._its_turn(phone, msg):
                    continue
                if phone.remote and not isinstance(msg, REMOTE_MESSAGES):
                    raise ProtocolError("UNAUTHORIZED", "Not allowed over the remote route")
                if phone.waiting >= MAX_BACKGROUND and isinstance(msg, BACKGROUND_MESSAGES):
                    raise ProtocolError("INVALID_PAYLOAD", "Too many requests are waiting")
                if isinstance(msg, (ClipboardGetMessage, ClipboardSetMessage)):
                    if msg.request_id in requests:
                        raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
                    if phone.clipboard:
                        requests[msg.request_id] = None
                        if len(requests) > MAX_REMEMBERED_REQUESTS:
                            del requests[next(iter(requests))]
                    self._serve(phone, msg, self._clipboard_request(conn, msg))
                    continue
                if isinstance(msg, (DisplaySetupGetMessage, DisplayProfileSaveMessage,
                                    DisplayProfileDeleteMessage)):
                    if msg.request_id in setup_requests:
                        raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
                    setup_requests[msg.request_id] = None
                    if len(setup_requests) > MAX_REMEMBERED_REQUESTS:
                        del setup_requests[next(iter(setup_requests))]
                    self._serve(phone, msg, self._display_setup_request(conn, msg))
                    continue
                if isinstance(msg, (SetBrightnessMessage, SetAppVolumeMessage)):
                    self._queue_level(phone, msg)
                    continue
                if isinstance(msg, BrowserActionMessage):
                    self._serve(phone, msg, self._browser_action(phone, msg))
                    continue
                if isinstance(msg, MediaSessionMessage):
                    # Cross-process calls (up to seconds for a hung app): never block input.
                    self._serve(phone, msg, self._media_request(conn, msg))
                    continue
                if isinstance(msg, PowerMessage):
                    self._serve(phone, msg, self.power.run(msg.action, partial(self._send_if_here, conn)))
                    continue
                if isinstance(msg, (TimerGetMessage, TimerSetMessage, TimerCancelMessage)):
                    call = self._timer_call(phone, msg, timer_calls)
                    self._serve(phone, msg, self._timer_request(conn, msg.request_id, call))
                    continue
                if isinstance(msg, AppsGetMessage):
                    phone.apps_listens = True
                    self._serve(phone, msg, self._send_apps_state(conn, msg.request_id))
                    continue
                if isinstance(msg, AppLaunchMessage):
                    phone.apps_listens = True
                    launch = self.apps.launch(msg, lambda: self.connected(conn), phone.key,
                                              partial(self.window_actions.placer, phone))
                    self._serve(phone, msg, self._app_request(conn, msg, launch))
                    continue
                if isinstance(msg, (WindowsGetMessage, WindowMoveMessage)):
                    self._serve(phone, msg, self._window_request(phone, msg))
                    continue
                if isinstance(msg, WindowListGetMessage):
                    self._serve(phone, msg, self._window_list_request(phone, msg))
                    continue
                if isinstance(msg, WindowActionMessage):
                    self._serve(phone, msg, self._window_action_request(phone, self.window_actions.run(phone, msg)))
                    continue
                if isinstance(msg, IconGetMessage):
                    self._serve(phone, msg, self._icon_request(phone, msg))
                    continue
                if isinstance(msg, CursorWatchMessage):
                    if msg.on:
                        phone.watch.start(partial(self._send_if_here, conn))
                    else:
                        phone.watch.stop()
                    continue
                if isinstance(msg, (SetDisplayConfigMessage, ConfirmDisplayChangeMessage)):
                    self._serve(phone, msg, self._display_change_request(conn, msg))
                    continue
                if isinstance(msg, (GetDisplaysMessage, FocusDisplayMessage, RenameDisplayMessage)):
                    self._serve(phone, msg, self._display_request(conn, msg))
                    continue
                reply = self._dispatch(phone, msg)
            except ProtocolError as exc:
                await self._send(conn, ErrorMessage(exc.code, exc.message))
                continue
            except ValueError as exc:
                await self._send(conn, ErrorMessage("INVALID_PAYLOAD", str(exc)))
                continue
            except Exception:  # an OS input failure must not kill the session
                log.exception("input dispatch failed")
                continue
            if reply is not None:
                await self._send(conn, reply)

    def _its_turn(self, phone: Session, msg: ClientMessage) -> bool:
        """May ``msg`` be carried out? What another phone's turn forbids is dropped, never kept."""
        if isinstance(msg, TurnAckMessage):
            self.turns.acknowledge(phone, msg.turn)
            return False
        if isinstance(msg, MouseButtonMessage) and msg.action == "up" and msg.button not in phone.holding:
            return False  # we let go of it already; it must not touch the other phone's button
        if is_action(msg):
            return self.turns.claim(phone)
        # A zero delta needs no turn, but can reset the owner's speed and fractions.
        return not isinstance(msg, MoveMessage) or self.turns.owner is phone

    def _serve(self, phone: Session, msg: ClientMessage, coro: Coroutine[Any, Any, None]) -> None:
        """Answer ``msg`` in the background. An action keeps the turn until it is done."""
        action = is_action(msg)
        phone.waiting += 1
        phone.working += action

        def done(_: asyncio.Task[None]) -> None:
            phone.waiting -= 1
            if action:
                phone.working -= 1
                self.turns.touch(phone)

        self._spawn(coro).add_done_callback(done)

    def _dispatch(self, phone: Session, msg: ClientMessage) -> ServerMessage | None:
        inp = self.input
        if isinstance(msg, MoveMessage):
            sx, sy = self.ballistics.process(msg.dx, msg.dy, msg.dt,
                                             dpi_scale=inp.get_dpi_scale(),
                                             sensitivity=phone.sensitivity)
            if phone.holding:
                phone.drag_px += abs(sx) + abs(sy)
            if sx or sy:
                inp.move_cursor_pixels(sx, sy)
        elif isinstance(msg, ScrollMessage):
            inp.scroll(msg.dx, msg.dy)
        elif isinstance(msg, ClickMessage):
            inp.mouse_click(msg.button, msg.count)
            self._focus_trigger(phone, click=msg.button == "left")
        elif isinstance(msg, MouseButtonMessage):
            if msg.action == "down":
                self._hold(phone, msg.button)
            else:
                phone.holding.discard(msg.button)
            inp.mouse_button(msg.button, msg.action)
            if msg.action == "up":
                self._focus_trigger(phone, click=msg.button == "left" and phone.drag_px <= CLICK_SLOP_PX)
        elif isinstance(msg, TextMessage):
            inp.send_text(msg.text)
        elif isinstance(msg, KeyMessage):
            inp.send_key(msg.key, list(msg.modifiers))
            self._focus_trigger(phone, shortcut=is_popup_shortcut(msg.key, msg.modifiers))
        elif isinstance(msg, MediaMessage):
            inp.media_action(msg.action)
        elif isinstance(msg, ConfigMessage):
            self._apply_config(phone, msg)
        elif isinstance(msg, PingMessage):
            return PongMessage(msg.ts)
        elif isinstance(msg, AuthMessage):
            log.debug("ignoring auth on an authenticated session")
        return None

    def _hold(self, phone: Session, button: str) -> None:
        phone.holding.add(button)
        phone.drag_px = 0
        if phone.hold_task is None or phone.hold_task.done():
            phone.hold_task = asyncio.create_task(self._watch_hold(phone))

    async def _watch_hold(self, phone: Session) -> None:
        """While the phone holds a button: release it if the phone stops answering.

        The normal keepalive needs up to 25 s, and the button is down for the whole PC.
        Silence alone means nothing (a finger may rest), so the phone is pinged.
        """
        while phone.holding:
            try:
                async with asyncio.timeout(HOLD_PONG_S):
                    await asyncio.shield(await phone.conn.ping())
            except ConnectionClosed:
                return  # the session's own cleanup releases everything
            except TimeoutError:
                buttons = sorted(phone.holding)
                phone.holding.clear()
                if buttons:
                    log.warning("the phone stopped answering: releasing %s", ", ".join(buttons))
                for button in buttons:  # not release_all(): that would drop the cursor lock too
                    try:
                        self.input.mouse_button(button, "up")
                    except Exception:
                        log.exception("could not release the %s button", button)
                self.turns.recheck()
                return
            await asyncio.sleep(HOLD_PING_S)

    def _apply_config(self, phone: Session, msg: ConfigMessage) -> None:
        if msg.sensitivity is not None:
            phone.sensitivity = msg.sensitivity
            log.info("session sensitivity set to %.2f", msg.sensitivity)
        if msg.keyboard_popup_mode is not None:
            phone.popup_mode = msg.keyboard_popup_mode
            log.info("phone keyboard popup mode: %s (effective %s)",
                     msg.keyboard_popup_mode, self._popup_mode(phone))
            if self.focus is not None and self.keyboard_popup_mode == "disabled":
                self.focus.reset()  # drop pending samples: no UI Automation from here on

    def _end_session(self, phone: Session) -> None:
        """This phone is gone. Release what it holds, clear pointer state and undo its display
        change, which nobody can confirm any more (in the background, it can take seconds).
        The phone that shares the PC with it keeps everything of its own. Never raises."""
        self.sessions.pop(phone.conn, None)
        self.display_guard.abort(phone.conn)
        phone.watch.stop()
        phone.levels.clear()
        phone.holding.clear()
        if phone.hold_task is not None:
            phone.hold_task.cancel()
        self._stop_lock_watch(phone)
        phone.locked_display = None
        if phone is self._current:
            self._let_go()  # also drops the input layer's lock
            phone.lock_rect = None
            self._hand_over(next(iter(self.sessions.values()), None))
        self.turns.drop(phone)  # only now: the other phone may act from here on

    def _let_go(self) -> None:
        try:
            self.input.release_all()
        except Exception:
            log.exception("release_all failed")
        self.ballistics.reset()
        if self.focus is not None:
            self.focus.reset()

    # -- text-field focus -> phone keyboard -------------------------------------

    def _focus_trigger(self, phone: Session, *, click: bool = False, shortcut: bool = False) -> None:
        if self.focus is None:
            return
        mode = self._popup_mode(phone)
        if mode == "disabled":
            return  # zero UI Automation queries
        smart = mode == "smart"
        point = None
        if click and smart:
            try:
                point = self.input.cursor_position()
            except Exception:
                log.debug("cursor_position failed", exc_info=True)
        self._focus_phone = phone.conn
        self.focus.trigger(click=click, shortcut=shortcut, point=point, smart=smart)

    def _focus_changed(self, text_input: bool, intent: str | None = None) -> None:
        """FocusWatcher callback (watcher thread): hop onto the event loop."""
        loop = self._loop
        if loop is None or loop.is_closed():
            return
        try:
            loop.call_soon_threadsafe(self._send_focus, self._focus_phone, text_input, intent)
        except RuntimeError:  # loop shutting down
            pass

    def _send_focus(self, conn: ServerConnection | None, text_input: bool, intent: str | None) -> None:
        # Only to the phone whose action moved the focus, and only while it has the last word.
        if conn is None or conn is not self.active or self.keyboard_popup_mode == "disabled":
            return
        self._spawn(self._send_quietly(conn, FocusMessage(text_input, intent)))

    def _queue_level(self, phone: Session, msg: SetBrightnessMessage | SetAppVolumeMessage) -> None:
        # One drain per control, with one pending value per target. Bound bogus IDs too.
        kind = type(msg)
        key = msg.id if isinstance(msg, SetBrightnessMessage) else msg.session
        pending = phone.levels.get(kind)
        if pending is None:
            pending = phone.levels[kind] = {}
            self._serve(phone, msg, self._drain_levels(phone, kind, pending))
        if key in pending or len(pending) < 32:
            pending[key] = msg

    async def _drain_levels(
        self, phone: Session, kind: type,
        pending: dict[str, SetBrightnessMessage | SetAppVolumeMessage],
    ) -> None:
        while pending and self.connected(phone.conn):
            msg = pending.pop(next(iter(pending)))
            try:
                if isinstance(msg, SetBrightnessMessage):
                    await self._display_request(phone.conn, msg)
                else:
                    await self.media.set_app_volume(msg.session, msg.app_volume, msg.follow_cursor, msg.muted)
            except Exception:
                log.debug("Slider write unavailable", exc_info=True)
        if phone.levels.get(kind) is pending:
            del phone.levels[kind]

    # -- media sessions (browser video etc.) -------------------------------------

    async def _browser_action(self, phone: Session, msg: BrowserActionMessage) -> None:
        def current() -> bool:
            return (self.sessions.get(phone.conn) is phone and not self._in_the_way()
                    and (not phone.takes_turns or self.turns.owner is phone))

        def send(key: str, mods: list[str]) -> None:
            self.input.send_key(key, mods)
            self._focus_trigger(phone, shortcut=is_popup_shortcut(key, tuple(mods)))

        error = (await browser_controls.shortcut(phone, msg, current, send, self.browser_probe)
                 if self.browser_probe else browser_controls.STALE)
        if error:
            await self._send_if_here(phone.conn, ErrorMessage("BROWSER_UNAVAILABLE", error))

    async def _media_request(self, conn: ServerConnection, msg: MediaSessionMessage) -> None:
        phone = self.sessions.get(conn)
        if phone is None:
            return

        if msg.action == "list_tabs":
            if phone.listing_tabs:
                return
            phone.listing_tabs = True
            try:
                async with self._listing_tabs:  # the other phone may be asking, too
                    tabs = await self.media.list_tabs(phone.key)
            finally:
                phone.listing_tabs = False
            if tabs is not None and self.connected(conn):
                cursor = self._cursor_position()
                here = [t.monitor_rect is not None and cursor is not None
                        and contains(t.monitor_rect, *cursor) for t in tabs.tabs]
                tabs = replace(tabs, tabs=await self._with_display_names(tuple(
                    replace(t, under_cursor=h) for t, h in zip(tabs.tabs, here, strict=True))))
                if self.connected(conn):
                    await self._send_quietly(conn, tabs)
            return
        if msg.action == "jump_tab":
            await self._jump_tab(phone, msg)
            return

        async def fullscreen(window: VideoWindow) -> str:
            check_text = self._popup_mode(phone) != "disabled"
            if msg.action == "toggle_fullscreen":
                if window.page is None or not window.fullscreen_state():
                    return await self._enter_fullscreen(conn, window, check_text=check_text, keep_pointer=True)
            return await self._send_fullscreen_key(conn, window, "escape", check_text=False)

        state = await self.media.handle(msg, apply_fullscreen=fullscreen)
        if msg.action == "jump" and self.connected(conn):
            match = state.sessions[0] if state and state.sessions else None
            center = match.monitor_center if match is not None else None
            if match is not None and center is not None:
                async with self._display_busy:
                    reply = await self._display_reply(conn, center)
                if reply and reply.result == "ok" and self.connected(conn):
                    jump_detail = await self.media.activate_jump(match)
                    if jump_detail is not None:
                        reply = replace(reply, jump_detail=jump_detail)
                    if self.connected(conn):
                        await self._send_quietly(conn, reply)
                    if msg.fullscreen and self.connected(conn):
                        await self._fullscreen_session(conn, match, jump_detail)
                    return
            state = MediaStateMessage(available=True, result="jump_failed")
        if state is not None and self.connected(conn):
            if state.sessions:
                state = replace(state, sessions=await self._with_display_names(state.sessions))
            if self.connected(conn):
                if msg.browser and not phone.remote and self.browser_probe:
                    try:
                        window = self.browser_probe()
                    except OSError:
                        window = None
                    state = replace(state, browser_ref=browser_controls.snapshot(phone, window))
                await self._send_quietly(conn, state)

    async def _bring_forward(self, conn: ServerConnection, window: VideoWindow) -> bool:
        async with asyncio.timeout(FULLSCREEN_ACTIVATE_TIMEOUT_S):
            activated = (not window.is_foreground()
                         and await asyncio.to_thread(window.activate))
        if activated:
            deadline = asyncio.get_running_loop().time() + 0.35
            while self.connected(conn) and not window.is_foreground():
                if asyncio.get_running_loop().time() >= deadline:
                    break
                await asyncio.sleep(0.015)
        return self.connected(conn) and window.is_foreground()

    async def _typing(self) -> bool:
        """A text field has the focus, e.g. the search box: a letter would be typed there."""
        if self.focus is None:
            return False
        info = await asyncio.to_thread(self.focus.query_now, FOCUS_QUERY_TIMEOUT_S)
        return info is not None and is_text_input(info)

    async def _send_fullscreen_key(
        self, conn: ServerConnection, window: VideoWindow, key: str, *, check_text: bool,
    ) -> str:
        """Bring ``window`` forward and send F or Esc to it; returns the ``fullscreen_*`` outcome."""
        # The worker only locates a window. A disconnected client must not
        # focus a window or inject a late key after a stalled lookup.
        if not self.connected(conn):
            return "failed"
        try:
            if not await self._bring_forward(conn, window):
                return "focus_denied"
            if key == "f" and check_text:
                if await self._typing():
                    return "failed"
                if not self.connected(conn) or not window.is_foreground():
                    return "focus_denied"
            self.input.send_key(key, [])
            return "ok"
        except Exception:
            log.debug("could not send fullscreen shortcut", exc_info=True)
            return "failed"

    async def _enter_fullscreen(
        self, conn: ServerConnection, window: VideoWindow, *, check_text: bool, keep_pointer: bool,
    ) -> str:
        """Make the window's video fullscreen; returns the ``fullscreen_*`` outcome."""
        if window.page is None:  # not a browser whose pages we can search
            return await self._send_fullscreen_key(conn, window, "f", check_text=check_text)
        if self._entering_fullscreen or WINDOW_CHANGES.locked():
            return "busy"
        if not self.connected(conn):
            return "failed"
        self._entering_fullscreen = True
        steps = _PageSteps(self, conn, window.page, check_text)
        try:
            if not await self._bring_forward(conn, window):
                return "focus_denied"
            return await enter_fullscreen(window, steps)
        except Exception:
            log.debug("could not make the video fullscreen", exc_info=True)
            return "failed"
        finally:
            self._entering_fullscreen = False
            if keep_pointer:
                steps.restore_pointer()

    async def _jump_tab(self, phone: Session, msg: MediaSessionMessage) -> None:
        """Select tab -> cursor -> foreground and page focus -> optional fullscreen, in this order."""
        conn = phone.conn
        jump = await self.media.select_tab(msg.tab or "", phone.key)
        if not self.connected(conn):
            return
        reply = None
        if jump is not None:
            async with self._display_busy:
                reply = await self._display_reply(conn, jump.center)
            if not self.connected(conn):
                return
        if jump is None or reply is None or reply.result != "ok":
            await self._send_quietly(conn, MediaStateMessage(available=True, result="jump_failed"))
            return
        detail = await self.media.activate_tab(jump)
        if not self.connected(conn):
            return
        await self._send_quietly(conn, replace(reply, jump_detail=detail))
        if msg.fullscreen and self.connected(conn):
            result = detail if detail == "focus_denied" else await self._fullscreen_tab(conn, jump)
            if self.connected(conn):
                await self._send_quietly(conn, fullscreen_reply(result))

    async def _fullscreen_session(
        self, conn: ServerConnection, session: MediaSession, jump_detail: str | None,
    ) -> None:
        """Make the video of a player that was just jumped to fullscreen, unless it already is."""
        async def enter(window: VideoWindow) -> str:
            if window.fullscreen_state():
                return "ok"  # another press would end it
            return await self._enter_fullscreen(conn, window, check_text=True, keep_pointer=False)

        reply: MediaStateMessage | None = fullscreen_reply("focus_denied")
        if jump_detail != "focus_denied":
            find = MediaSessionMessage("toggle_fullscreen", session=session.id)
            reply = await self.media.handle(find, apply_fullscreen=enter)
            if reply is not None and reply.result == "fullscreen_window_not_found" and self.connected(conn):
                await asyncio.sleep(TAB_SHOWN_TIMEOUT_S)  # a tab shown just now: its caption comes later
                if self.connected(conn):
                    reply = await self.media.handle(find, apply_fullscreen=enter)
        if reply is not None and self.connected(conn):
            await self._send_quietly(conn, reply)

    async def _fullscreen_tab(self, conn: ServerConnection, jump: TabJump) -> str:
        window = jump.window
        if window is None:
            return "unavailable"
        # Changing the tab ends another tab's fullscreen, so "fullscreen" can still be the old
        # tab's state for a moment. A state of None means the caption is not the new tab's yet.
        loop = asyncio.get_running_loop()
        deadline = loop.time() + TAB_SHOWN_TIMEOUT_S
        try:
            state = window.fullscreen_state()
            while (state is None or (state and not jump.was_selected)) and loop.time() < deadline:
                await asyncio.sleep(0.03)
                if not self.connected(conn):
                    return "failed"
                state = window.fullscreen_state()
        except Exception:
            log.debug("could not read the window state", exc_info=True)
            return "failed"
        if state is None:
            return "window_not_found"
        if state:
            return "ok"  # already fullscreen: another press would end it
        # Always check for a text field here: the page may have refused the focus.
        return await self._enter_fullscreen(conn, window, check_text=True, keep_pointer=False)

    def _update_display_label_cache(self, displays: Sequence[DisplayInfo]) -> None:
        cache: dict[tuple[int, int, int, int], tuple[str, str]] = {}
        for d in displays:
            label = (self.config.display_names.get(d.stable_key) if d.stable_key else None) or d.name
            cache[display_rect(d)] = (d.id, label)
        self._display_label_cache = cache
        self._display_labels_at = time.monotonic()

    def _lookup_display_label(
        self, rect: tuple[int, int, int, int] | None, center: tuple[int, int] | None,
    ) -> tuple[str, str] | None:
        if rect is not None and rect in self._display_label_cache:
            return self._display_label_cache[rect]
        if center is not None:
            cx, cy = center
            for (left, top, right, bottom), info in self._display_label_cache.items():
                if left <= cx < right and top <= cy < bottom:
                    return info
        return None

    async def _refresh_labels(self, previous: dict[Rect, tuple[str, str]]) -> None:
        """One metadata-only read. A stuck driver keeps its slot until the native call finishes."""
        assert self.displays is not None
        try:
            displays = await asyncio.get_running_loop().run_in_executor(
                self._display_pool, partial(self.displays.list_displays, refresh_brightness=False))
        except Exception:
            log.debug("Could not refresh display label cache", exc_info=True)
            return
        # A newer explicit listing or rename takes precedence over this background read.
        if previous is self._display_label_cache and time.monotonic() <= self._label_deadline:
            self._update_display_label_cache(displays)

    async def _with_display_names(self, items: tuple[_Located, ...]) -> tuple[_Located, ...]:
        """Fill in ``display_id`` / ``display_name`` of media sessions or browser tabs."""
        if self.displays is None:
            return items
        located = [s for s in items
                   if s.monitor_rect is not None or s.monitor_center is not None]
        # A new monitor can take over a known rectangle, so known names get old too.
        now = time.monotonic()
        old = now - self._display_labels_at >= DISPLAY_LABEL_MAX_AGE_S
        if located and (old or any(
                self._lookup_display_label(s.monitor_rect, s.monitor_center) is None
                for s in located)):
            if self._label_refresh is None or self._label_refresh.done():
                self._display_labels_at = now
                self._label_deadline = now + DISPLAY_QUERY_TIMEOUT_S
                self._label_refresh = self._spawn(self._refresh_labels(self._display_label_cache))
            # A timeout or cancelled phone must not cancel the shared read or queue more.
            if now < self._label_deadline:
                await asyncio.wait({self._label_refresh}, timeout=self._label_deadline - now)
        updated = []
        for s in items:
            info = self._lookup_display_label(s.monitor_rect, s.monitor_center)
            updated.append(s if info is None else replace(s, display_id=info[0], display_name=info[1]))
        return tuple(updated)

    # -- displays: list, jump, lock, rename ----------------------------------------

    async def _display_request(
        self, conn: ServerConnection,
        msg: GetDisplaysMessage | FocusDisplayMessage | RenameDisplayMessage | SetBrightnessMessage,
    ) -> None:
        async with self._display_busy:
            reply = await self._display_reply(conn, msg)
        if reply is not None and self.connected(conn):
            await self._send_quietly(conn, reply)

    async def _display_reply(
        self, conn: ServerConnection,
        msg: GetDisplaysMessage | FocusDisplayMessage | RenameDisplayMessage | SetBrightnessMessage
        | tuple[int, int] | None,  # None: just the list, without asking the monitors
    ) -> DisplaysMessage | None:
        phone = self.sessions.get(conn)
        if phone is None:
            return None
        if self.displays is None:
            if isinstance(msg, RenameDisplayMessage):
                return DisplaysMessage(False, result="unsupported")
            return DisplaysMessage(
                False, result=None if isinstance(msg, GetDisplaysMessage) else "unavailable")
        await self.display_guard.recheck()
        result: str | None = None
        try:
            displays = None
            if isinstance(msg, (GetDisplaysMessage, SetBrightnessMessage)):
                displays = await self._panel_access(self.displays, msg)
                if displays is None and isinstance(msg, SetBrightnessMessage):
                    result = "failed"
            if displays is None:
                displays = await self._display_call(
                    self.displays.list_displays, refresh_brightness=False)
        except Exception as exc:  # incl. timeout: a stuck driver must not hang the session
            log.warning("listing displays failed: %r", exc)
            return DisplaysMessage(
                False, locked=phone.locked_display, change_detail=self.display_guard.detail,
                result=None if msg is None or isinstance(msg, GetDisplaysMessage) else "failed")
        if not self.connected(conn):
            return None  # replaced while we listed: never lock the new session's cursor
        if isinstance(msg, tuple):
            # A media jump supplies only a worker-resolved monitor centre.
            target = display_at(displays, msg)
            if target is None or display_center(target) != msg:
                return DisplaysMessage(True, result="not_found", change_detail=self.display_guard.detail)
            msg = FocusDisplayMessage(target.id, lock=phone.locked_display == target.id, jump=True)
        if isinstance(msg, FocusDisplayMessage):
            try:
                result = self._focus_display(phone, msg, displays)
            except Exception:
                log.exception("focus_display failed")
                result = "failed"
        elif isinstance(msg, RenameDisplayMessage):
            result = await self._rename_display(phone, msg, displays)
            if not self.connected(conn):
                return None
        self._refresh_lock(phone, displays)
        return self._describe_displays(phone, displays, result)

    async def _display_call(
        self, func: Callable[..., list[DisplayInfo]], *args: Any, panel: bool = False, **kwargs: Any,
    ) -> list[DisplayInfo]:
        """Run one provider call on a display thread; TimeoutError when it takes too long."""
        call = self._display_pool.submit(func, *args, **kwargs)
        if panel:
            self._panel_call = call
        async with asyncio.timeout(DISPLAY_QUERY_TIMEOUT_S):
            return await asyncio.wrap_future(call)

    async def _panel_access(
        self, provider: DisplayProvider, msg: GetDisplaysMessage | SetBrightnessMessage,
    ) -> list[DisplayInfo] | None:
        """Read or set brightness over the monitor cable; None if that failed or was too slow.

        The list itself takes milliseconds, so the caller can still get it without brightness.
        """
        if self._panel_call is not None and not self._panel_call.done():
            return None  # a monitor still hasn't answered the previous request
        try:
            if isinstance(msg, SetBrightnessMessage):
                return await self._display_call(provider.set_brightness, msg.id, msg.brightness,
                                                panel=True)
            return await self._display_call(provider.list_displays, refresh_brightness=True,
                                            panel=True)
        except Exception as exc:
            log.warning("monitor brightness unavailable: %r", exc)
            return None

    def _cursor_position(self) -> tuple[int, int] | None:
        try:
            return self.input.cursor_position()
        except Exception:
            return None

    def _describe_displays(self, phone: Session, displays: Sequence[DisplayInfo],
                           result: str | None) -> DisplaysMessage:
        self._update_display_label_cache(displays)
        here = display_at(displays, self._cursor_position())
        shown = tuple(
            replace(
                d, cursor=d is here,
                nickname=self.config.display_names.get(d.stable_key) if d.stable_key else None,
                can_rename=d.stable_key is not None and self.config.config_path is not None
                and (not phone.remote or self.config.remote_rename_enabled),
            )
            for d in displays
        )
        return DisplaysMessage(True, shown, phone.locked_display, result,
                               change_detail=self.display_guard.detail, can_switch=not phone.remote)

    # -- display switching with auto-revert (M5.3) ----------------------------------

    def trial_displays(self) -> tuple[DisplayInfo, ...] | None:
        """The displays the user is asked about (for the PC's own window, any thread)."""
        layout = self.display_guard.asking
        if layout is None:
            return None
        names = {**self.display_setup.labels, **dict(self._display_label_cache.values())}
        return tuple(sort_displays([
            DisplayInfo(d[0], names.get(d[0], "Display"), d[1] or 0, d[2] or 0, d[3] or 1, d[4] or 1,
                        primary=d[1:3] == (0, 0))
            for d in layout]))

    def recheck_displays(self) -> None:
        self._spawn(self.display_guard.recheck())

    async def _display_change_request(
        self, conn: ServerConnection, msg: SetDisplayConfigMessage | ConfirmDisplayChangeMessage,
    ) -> None:
        reply = await self._display_change_reply(conn, msg)
        if reply is not None and self.connected(conn):
            await self._send_quietly(conn, reply)

    async def _display_change_reply(
        self, conn: ServerConnection, msg: SetDisplayConfigMessage | ConfirmDisplayChangeMessage,
    ) -> DisplaysMessage | None:
        """The answer to a request that starts or ends nothing; None = ``_display_outcome`` tells."""
        guard = self.display_guard
        if not guard.supported:
            return DisplaysMessage(False, result="unavailable")
        phone = self.sessions.get(conn)
        if phone is not None and phone.remote:
            # Nobody there may see the screens: a wrong setup could not be put right.
            return await self._display_listing(conn, "not_allowed")
        if isinstance(msg, ConfirmDisplayChangeMessage):
            if not self.connected(conn) or guard.confirm(msg.keep, conn):
                return None
            return await self._display_listing(conn, "no_change")
        await guard.settled()  # the undo of the previous session comes first
        if msg.action in DISPLAY_SETUP_ACTIONS:
            refused = await self._try_setup(msg, conn)
            return None if refused is None else await self._display_listing(conn, refused)
        listing = await self._display_listing(conn, "failed")
        if listing is None or not listing.available or not self.connected(conn):
            return listing
        reason = ("busy" if guard.pending or WINDOW_CHANGES.locked()
                  else check_change(listing.displays, msg.action, msg.id))
        if reason is None:
            self._trying = None
            guard.start(msg.action, msg.id, conn)  # no await since the check: never refused
            return None
        return replace(listing, result=reason)

    async def _try_setup(self, msg: SetDisplayConfigMessage, conn: ServerConnection | None) -> str | None:
        """Start ``enable`` or ``profile``. The result if nothing starts; None: news will follow."""
        if self.display_guard.pending or WINDOW_CHANGES.locked():
            return "busy"
        change = await self.display_setup.plan(msg.action, msg.id or "", msg.revision, msg.primary)
        if isinstance(change, str):
            return change
        if conn is not None and not self.connected(conn):
            return "failed"  # nobody would see the question
        if WINDOW_CHANGES.locked() or not self.display_guard.start(msg.action, msg.id, conn, change.arrangement):
            return "busy"
        self._trying = change
        return None

    async def try_on_pc(self, msg: SetDisplayConfigMessage) -> str:
        """A change started in the PC's own window: ``pending``, or what came of it instead."""
        await self.display_guard.settled()
        if msg.action in DISPLAY_SETUP_ACTIONS:
            refused = await self._try_setup(msg, None)
        else:
            refused = await self._try_active(msg)
        if refused is not None:
            return refused
        self._pc_waits = asyncio.get_running_loop().create_future()
        return await self._pc_waits

    async def _try_active(self, msg: SetDisplayConfigMessage) -> str | None:
        if self.displays is None or not self.display_guard.supported:
            return "unavailable"
        try:
            displays = await self._display_call(self.displays.list_displays, refresh_brightness=False)
        except Exception as exc:
            log.warning("listing displays failed: %r", exc)
            return "failed"
        reason = check_change(displays, msg.action, msg.id)
        if reason is not None:
            return reason
        self._trying = None
        if WINDOW_CHANGES.locked() or not self.display_guard.start(msg.action, msg.id, None):
            return "busy"
        return None

    async def _display_setup_request(self, conn: ServerConnection, msg: DisplaySetupRequest) -> None:
        if not isinstance(msg, DisplaySetupGetMessage):
            await self.display_guard.settled()
        if not self.connected(conn):
            return
        reply = await self.display_setup.answer(msg)
        if self.connected(conn):
            await self._send_quietly(conn, reply)

    async def _display_listing(self, conn: ServerConnection, result: str,
                               *, brightness: bool = False) -> DisplaysMessage | None:
        async with self._display_busy:
            listing = await self._display_reply(conn, GetDisplaysMessage() if brightness else None)
        return listing if listing is None else replace(listing, result=result)

    def _display_outcome(self, outcome: Outcome) -> None:
        """News from the guard: tell the phone that asked, or whoever is here if it is gone. The
        phone that shares the PC with it only gets the new list."""
        changed = outcome.result not in ("no_change", "rejected")
        if changed:
            self.ballistics.reset()
        if self._pc_waits is not None and not self._pc_waits.done():
            self._pc_waits.set_result(outcome.result)
        if outcome.result == "confirmed" and self._trying is not None:
            self._spawn(self.display_setup.remember(self._trying))
        asked = next((p for p in self.sessions.values() if p.conn is self.display_guard.owner), None)
        for conn, phone in self.sessions.items():
            if changed:
                self._set_lock(phone, None, None)  # its rectangle may be off every screen now
            if asked is None or phone is asked:
                self._spawn(self._send_display_outcome(phone, outcome))
            elif outcome.result != "pending":
                self._spawn(self._display_request(conn, GetDisplaysMessage()))
        if asked is not None:
            self.turns.touch(asked)

    async def _send_display_outcome(self, phone: Session, outcome: Outcome) -> None:
        conn, trying = phone.conn, outcome.result == "pending"
        if phone.remote:  # started at the PC: away from home there is nothing to answer or to check
            if not trying:
                await self._display_request(conn, GetDisplaysMessage())
            return
        if trying:  # first of all: the list can take seconds, and the time is running
            left = self.display_guard.remaining
            if left is None:
                return
            await self._send_quietly(conn, DisplayChangePendingMessage(
                max(1, round(left)), int(left * 1000)))
        reply = await self._display_listing(conn, outcome.result,
                                            brightness=outcome.result in ("confirmed", "reverted"))
        if reply is None or not self.connected(conn) or (trying and self.display_guard.remaining is None):
            return
        if outcome.detail is not None:
            reply = replace(reply, change_detail=outcome.detail)
        await self._send_quietly(conn, reply)

    async def _rename_display(self, phone: Session, msg: RenameDisplayMessage,
                              displays: list[DisplayInfo]) -> str:
        target = find_display(displays, msg.id)
        if target is None:
            return "not_found"
        if phone.remote and not self.config.remote_rename_enabled:
            return "not_allowed"
        path, key = self.config.config_path, target.stable_key
        if path is None or key is None:
            return "unsupported"
        try:
            names = await asyncio.to_thread(update_display_name, path, key, msg.name)
        except (OSError, ConfigError) as exc:
            log.warning("Could not save display nickname: %s", exc)
            return "failed"
        self.config.display_names = names
        self._display_label_cache = {}
        return "ok"

    def _focus_display(self, phone: Session, msg: FocusDisplayMessage, displays: list[DisplayInfo]) -> str:
        """Apply a jump/lock request on the event-loop thread; returns the wire result."""
        if msg.id is None:
            self._set_lock(phone, None, None)
            return "ok"
        target = find_display(displays, msg.id)
        if target is None:
            return "not_found"
        cursor_on_target = display_at(displays, self.input.cursor_position()) is target
        if msg.jump or (msg.lock and not cursor_on_target):
            if not self.input.warp_cursor(*display_center(target)):
                return "failed"
            self.ballistics.reset()  # no leftover velocity carried onto the new display
        if msg.lock:
            self._set_lock(phone, target.id, display_rect(target))
        else:
            self._set_lock(phone, None, None)
        log.info("display %s: %s%s", target.name, "jump " if msg.jump else "",
                 "locked" if msg.lock else "unlocked")
        return "ok"

    def _refresh_lock(self, phone: Session, displays: Sequence[DisplayInfo]) -> bool:
        """Drop the lock if its display is gone, follow it if it moved. True if changed."""
        if phone.locked_display is None:
            return False
        target = find_display(displays, phone.locked_display)
        rect = display_rect(target) if target is not None else None
        if rect == phone.lock_rect:
            return False
        self._set_lock(phone, target.id if target is not None else None, rect)
        return True

    async def _watch_lock(self, phone: Session, provider: DisplayProvider) -> None:
        """While locked: notice an unplugged/resized display so the cursor is never trapped."""
        while phone.lock_task is asyncio.current_task():
            await asyncio.sleep(LOCK_CHECK_S)
            async with self._display_busy:
                try:
                    displays = await self._display_call(provider.list_displays,
                                                        refresh_brightness=False)
                    changed = self._refresh_lock(phone, displays)
                except Exception:
                    log.debug("lock check failed", exc_info=True)
                    continue
                if not changed:
                    continue
                update = self._describe_displays(phone, displays, None)
            await self._send_quietly(phone.conn, update)

    def _set_lock(self, phone: Session, display_id: str | None,
                  rect: tuple[int, int, int, int] | None) -> None:
        if display_id is None and phone.locked_display is None:
            return
        if phone is self._current:  # another phone's lock waits for its next turn
            self.input.set_cursor_lock(rect)
        phone.locked_display, phone.lock_rect = display_id, rect
        if display_id is None:
            self._stop_lock_watch(phone)
        elif phone.lock_task is None and self.connected(phone.conn) and self.displays is not None:
            phone.lock_task = asyncio.create_task(self._watch_lock(phone, self.displays))

    @staticmethod
    def _stop_lock_watch(phone: Session) -> None:
        task, phone.lock_task = phone.lock_task, None
        if task is not None and task is not asyncio.current_task():
            task.cancel()  # the watcher itself still has to tell the phone, then ends

    def _spawn(self, coro: Coroutine[Any, Any, _Result]) -> asyncio.Task[_Result]:
        task = asyncio.create_task(coro)
        self._bg.add(task)
        task.add_done_callback(self._bg.discard)
        return task

    async def _send_if_here(self, conn: ServerConnection, msg: ServerMessage) -> None:
        if self.connected(conn):
            await self._send_quietly(conn, msg)

    async def _send_quietly(self, conn: ServerConnection, msg: ServerMessage) -> None:
        try:
            await self._send(conn, msg)
        except ConnectionClosed:
            pass

    @staticmethod
    async def _send(conn: ServerConnection, msg: ServerMessage) -> None:
        await conn.send(serialize_server_message(msg))
