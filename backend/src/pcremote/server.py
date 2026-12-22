"""WebSocket server: /health, Origin rejection, PIN auth, session takeover, dispatch.

Built on the modern ``websockets.asyncio.server`` API (handler takes one
``connection`` argument; ``process_request(connection, request)``).
"""
from __future__ import annotations

import asyncio
import json
import logging
import secrets
import socket
from dataclasses import replace
from typing import Any, Callable
from urllib.parse import urlsplit

from websockets.asyncio.server import Server, ServerConnection, serve
from websockets.exceptions import ConnectionClosed
from websockets.http11 import Request, Response

from .ballistics import PointerBallistics
from .config import ConfigError, ServerConfig, update_display_name
from .display_switch import DisplayChangeGuard
from .display_backend import (
    DisplayChangeError,
    check_change,
    DisplayProvider,
    display_at,
    display_center,
    display_rect,
    find_display,
)
from .focus import DEFAULT_CHECK_DELAYS, FocusProbe, FocusWatcher
from .focus_rules import effective_popup_mode, is_popup_shortcut
from .input_backend import InputBackend
from .clipboard import Clipboard, ClipboardWorker
from .media import MediaController, VideoWindow
from .protocol import (
    PROTOCOL_VERSION,
    AuthMessage,
    AuthOkMessage,
    ClickMessage,
    ClientMessage,
    ClipboardGetMessage,
    ClipboardResultMessage,
    ClipboardSetMessage,
    ConfigMessage,
    ConfirmDisplayChangeMessage,
    DisplayChangePendingMessage,
    DisplayInfo,
    DisplaysMessage,
    ErrorMessage,
    FocusDisplayMessage,
    FocusMessage,
    GetDisplaysMessage,
    HelloMessage,
    KeyMessage,
    MediaMessage,
    MediaSessionMessage,
    MediaStateMessage,
    MouseButtonMessage,
    MoveMessage,
    PingMessage,
    PongMessage,
    ProtocolError,
    RenameDisplayMessage,
    SetDisplayConfigMessage,
    SetAppVolumeMessage,
    SetBrightnessMessage,
    ScrollMessage,
    ServerMessage,
    TextMessage,
    parse_client_message,
    serialize_server_message,
)

log = logging.getLogger("pcremote.server")

WS_PATH = "/ws"
HEALTH_PATH = "/health"
CLOSE_AUTH_FAILED = 4001
CLOSE_REPLACED = 4002
AUTH_TIMEOUT_S = 10.0
AUTH_FAIL_DELAY_S = 0.5
MAX_AUTH_ATTEMPTS = 3
PING_INTERVAL_S = 15.0
PING_TIMEOUT_S = 10.0
MAX_FRAME_BYTES = 64 * 1024  # a 1024-char text frame is < 13 KiB even fully \u-escaped
DISPLAY_QUERY_TIMEOUT_S = 3.0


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


class PcRemoteServer:
    """Single-active-session remote control server."""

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
        self.sensitivity = 1.0
        self.client_popup_mode: str | None = None  # the phone's choice (config message)
        self.active: ServerConnection | None = None
        self._server: Server | None = None
        self._bg: set[asyncio.Task[None]] = set()
        self._loop: asyncio.AbstractEventLoop | None = None
        self.clipboard = ClipboardWorker(clipboard) if clipboard is not None else None
        self._clipboard_owner: ServerConnection | None = None
        # No controller = media control not offered: requests answer "available": false.
        self.media = media or MediaController(None)
        # No provider = multi-monitor control not offered ("available": false).
        self.displays = displays
        self._levels: dict[type, dict[str, SetBrightnessMessage | SetAppVolumeMessage]] = {}
        self.locked_display: str | None = None  # id the cursor is locked to (this session)
        self.display_guard = DisplayChangeGuard(displays, on_auto_revert=self._display_auto_reverted)
        self._display_busy = asyncio.Lock()  # requests apply in arrival order (lock, unlock...)
        self.focus: FocusWatcher | None = None
        if focus_probe_factory is not None and config.keyboard_popup_mode != "disabled":
            self.focus = FocusWatcher(focus_probe_factory, self._focus_changed,
                                      delays=focus_check_delays or DEFAULT_CHECK_DELAYS)

    @property
    def auth_required(self) -> bool:
        return self.config.auth_enabled

    @property
    def keyboard_popup_mode(self) -> str:
        """Effective mode for this session: the stricter of PC config and phone."""
        return effective_popup_mode(self.config.keyboard_popup_mode, self.client_popup_mode)

    @property
    def port(self) -> int:
        """Actually bound TCP port (useful with ``ws_port=0``)."""
        if self._server is None:
            raise RuntimeError("server not started")
        return int(next(iter(self._server.sockets)).getsockname()[1])

    # -- lifecycle -------------------------------------------------------------

    async def start(self) -> None:
        self._loop = asyncio.get_running_loop()
        self._server = await serve(
            self.handle_connection, self.config.host, self.config.ws_port,
            process_request=self.process_request,
            ping_interval=PING_INTERVAL_S, ping_timeout=PING_TIMEOUT_S,
            max_size=MAX_FRAME_BYTES, compression=None,
        )
        log.info("WebSocket server listening on ws://%s:%d%s (auth %s)",
                 self.config.host, self.port, WS_PATH,
                 "PIN" if self.auth_required else "disabled")
        if self.focus is not None:
            self.focus.start()
        self.media.warm_up()

    async def stop(self) -> None:
        self._clipboard_owner = None
        if self.focus is not None:
            await asyncio.to_thread(self.focus.stop)
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None
        # A nickname write already sent to a worker must finish before the GUI
        # can restart with the same in-memory config.
        await self.display_guard.abort()
        async with self._display_busy:
            pass
        for task in list(self._bg):
            task.cancel()
        self.media.close()
        self._end_session()

    # -- HTTP layer ------------------------------------------------------------

    def process_request(self, connection: ServerConnection, request: Request) -> Response | None:
        if "Origin" in request.headers:  # browsers always send it; our app never does
            log.warning("rejected request with Origin %r", request.headers["Origin"])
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

    # -- WebSocket session -----------------------------------------------------

    async def handle_connection(self, conn: ServerConnection) -> None:
        set_tcp_nodelay(conn)
        peer = conn.remote_address
        log.info("client connected: %s", peer)
        try:
            require_pin = self.auth_required
            await self._send(conn, HelloMessage(self.hostname, require_pin))
            client_name = ""
            if require_pin:
                name = await self._authenticate(conn)
                if name is None:
                    return
                client_name = name
            await self._promote(conn, client_name, require_pin)
            await self._serve_session(conn)
        except ConnectionClosed:
            pass
        finally:
            if self.active is conn:
                self.active = None
                self._end_session()
                await self.display_guard.abort()  # undo an unconfirmed display change
                log.info("session ended: %s", peer)
            else:
                log.info("client disconnected: %s", peer)

    async def _authenticate(self, conn: ServerConnection) -> str | None:
        """Run the PIN exchange: client name on success, None after closing with 4001."""
        failures = 0
        try:
            async with asyncio.timeout(self.auth_timeout):
                while True:
                    try:
                        msg = parse_client_message(await conn.recv())
                    except ProtocolError as exc:
                        await self._send(conn, ErrorMessage(exc.code, exc.message))
                        continue
                    if not isinstance(msg, AuthMessage):
                        await self._send(conn, ErrorMessage("UNAUTHORIZED", "Authenticate first"))
                        continue
                    if secrets.compare_digest(msg.pin.encode(), self.config.pin.encode()):
                        return msg.client_name
                    failures += 1
                    log.warning("wrong PIN from %s (%d/%d)", conn.remote_address,
                                failures, self.max_auth_attempts)
                    await self._send(conn, ErrorMessage("AUTH_FAILED", "Wrong PIN"))
                    await asyncio.sleep(self.auth_fail_delay)
                    if failures >= self.max_auth_attempts:
                        await conn.close(CLOSE_AUTH_FAILED, "AUTH_FAILED")
                        return None
        except TimeoutError:
            log.warning("auth timeout from %s", conn.remote_address)
            await self._send(conn, ErrorMessage("AUTH_FAILED", "Authentication timed out"))
            await conn.close(CLOSE_AUTH_FAILED, "AUTH_TIMEOUT")
            return None

    async def _promote(self, conn: ServerConnection, client_name: str, verified: bool) -> None:
        """Make ``conn`` the active session, replacing (4002) any previous one."""
        old = self.active
        self.active = conn
        if old is not None and old is not conn:
            log.info("session %s replaced by %s", old.remote_address, conn.remote_address)
            self._end_session()
            await self.display_guard.abort()
            # Don't await: a dead old socket could stall the new client for close_timeout.
            self._spawn(old.close(CLOSE_REPLACED, "REPLACED_BY_NEW_SESSION"))
        self.sensitivity = 1.0
        self.client_popup_mode = None
        if self.focus is not None:
            self.focus.reset()
        # A previous teardown may have encountered a partial SendInput batch.
        self.input.release_all()
        if verified and self.auth_required and self.config.clipboard_enabled and self.clipboard:
            self._clipboard_owner = conn
        session_id = secrets.token_hex(4)
        log.info("authenticated %s (%s) session=%s", conn.remote_address,
                 client_name or "unnamed", session_id)
        await self._send(conn, AuthOkMessage(session_id, self._clipboard_owner is conn))

    async def _clipboard_request(
        self, conn: ServerConnection, msg: ClipboardGetMessage | ClipboardSetMessage
    ) -> None:
        def allowed() -> bool:
            return (self.active is conn and self._clipboard_owner is conn
                    and self.config.clipboard_enabled and self.auth_required)

        reply = ClipboardResultMessage(msg.request_id, "disabled")
        if self.clipboard and allowed():
            result = await self.clipboard.execute(msg, allowed)
            if allowed():
                reply = result
        if self.active is conn:
            await self._send_quietly(conn, reply)

    async def _serve_session(self, conn: ServerConnection) -> None:
        requests: set[str] = set()
        while True:
            raw = await conn.recv()
            if self.active is not conn:
                continue  # replaced: drop buffered frames until our 4002 close lands
            try:
                msg = parse_client_message(raw)
                if isinstance(msg, (ClipboardGetMessage, ClipboardSetMessage)):
                    if msg.request_id in requests:
                        raise ProtocolError("INVALID_PAYLOAD", "Duplicate request ID")
                    if self._clipboard_owner is conn:
                        requests.add(msg.request_id)
                    self._spawn(self._clipboard_request(conn, msg))
                    continue
                if isinstance(msg, (SetBrightnessMessage, SetAppVolumeMessage)):
                    self._queue_level(conn, msg)
                    continue
                if isinstance(msg, MediaSessionMessage):
                    # Cross-process calls (up to seconds for a hung app): never block input.
                    self._spawn(self._media_request(conn, msg))
                    continue
                if isinstance(msg, (SetDisplayConfigMessage, ConfirmDisplayChangeMessage)):
                    self._spawn(self._display_change_request(conn, msg))
                    continue
                if isinstance(msg, (GetDisplaysMessage, FocusDisplayMessage, RenameDisplayMessage)):
                    self._spawn(self._display_request(conn, msg))
                    continue
                reply = self._dispatch(msg)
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

    def _dispatch(self, msg: ClientMessage) -> ServerMessage | None:
        inp = self.input
        if isinstance(msg, MoveMessage):
            sx, sy = self.ballistics.process(msg.dx, msg.dy, msg.dt,
                                             dpi_scale=inp.get_dpi_scale(),
                                             sensitivity=self.sensitivity)
            if sx or sy:
                inp.move_cursor_pixels(sx, sy)
        elif isinstance(msg, ScrollMessage):
            inp.scroll(msg.dx, msg.dy)
        elif isinstance(msg, ClickMessage):
            inp.mouse_click(msg.button, msg.count)
            self._focus_trigger(click=True)
        elif isinstance(msg, MouseButtonMessage):
            inp.mouse_button(msg.button, msg.action)
            if msg.action == "up":
                self._focus_trigger(click=True)
        elif isinstance(msg, TextMessage):
            inp.send_text(msg.text)
        elif isinstance(msg, KeyMessage):
            inp.send_key(msg.key, list(msg.modifiers))
            self._focus_trigger(shortcut=is_popup_shortcut(msg.key, msg.modifiers))
        elif isinstance(msg, MediaMessage):
            inp.media_action(msg.action)
        elif isinstance(msg, ConfigMessage):
            self._apply_config(msg)
        elif isinstance(msg, PingMessage):
            return PongMessage(msg.ts)
        elif isinstance(msg, AuthMessage):
            log.debug("ignoring auth on an authenticated session")
        return None

    def _apply_config(self, msg: ConfigMessage) -> None:
        if msg.sensitivity is not None:
            self.sensitivity = msg.sensitivity
            log.info("session sensitivity set to %.2f", msg.sensitivity)
        if msg.keyboard_popup_mode is not None:
            self.client_popup_mode = msg.keyboard_popup_mode
            log.info("phone keyboard popup mode: %s (effective %s)",
                     msg.keyboard_popup_mode, self.keyboard_popup_mode)
            if self.focus is not None and self.keyboard_popup_mode == "disabled":
                self.focus.reset()  # drop pending samples: no UI Automation from here on

    def _end_session(self) -> None:
        """Release held input and clear pointer state. Never raises."""
        self._clipboard_owner = None
        self._levels.clear()
        try:
            self.input.release_all()
        except Exception:
            log.exception("release_all failed")
        self.ballistics.reset()
        self.sensitivity = 1.0
        self.client_popup_mode = None
        self.locked_display = None  # release_all() dropped the input layer's lock
        if self.focus is not None:
            self.focus.reset()

    # -- text-field focus -> phone keyboard -------------------------------------

    def _focus_trigger(self, *, click: bool = False, shortcut: bool = False) -> None:
        if self.focus is None:
            return
        mode = self.keyboard_popup_mode
        if mode == "disabled":
            return  # zero UI Automation queries
        smart = mode == "smart"
        point = None
        if click and smart:
            try:
                point = self.input.cursor_position()
            except Exception:
                log.debug("cursor_position failed", exc_info=True)
        self.focus.trigger(click=click, shortcut=shortcut, point=point, smart=smart)

    def _focus_changed(self, text_input: bool, intent: str | None = None) -> None:
        """FocusWatcher callback (watcher thread): hop onto the event loop."""
        loop = self._loop
        if loop is None or loop.is_closed():
            return
        try:
            loop.call_soon_threadsafe(self._send_focus, text_input, intent)
        except RuntimeError:  # loop shutting down
            pass

    def _send_focus(self, text_input: bool, intent: str | None) -> None:
        conn = self.active
        if conn is None or self.keyboard_popup_mode == "disabled":
            return
        self._spawn(self._send_quietly(conn, FocusMessage(text_input, intent)))

    def _queue_level(self, conn: ServerConnection, msg: SetBrightnessMessage | SetAppVolumeMessage) -> None:
        # One drain per control, with one pending value per target. Bound bogus IDs too.
        kind = type(msg)
        key = msg.id if isinstance(msg, SetBrightnessMessage) else msg.session
        pending = self._levels.get(kind)
        if pending is None:
            pending = self._levels[kind] = {}
            self._spawn(self._drain_levels(conn, kind, pending))
        if key in pending or len(pending) < 32:
            pending[key] = msg

    async def _drain_levels(
        self, conn: ServerConnection, kind: type,
        pending: dict[str, SetBrightnessMessage | SetAppVolumeMessage],
    ) -> None:
        while pending and self.active is conn:
            msg = pending.pop(next(iter(pending)))
            try:
                if isinstance(msg, SetBrightnessMessage):
                    await self._display_request(conn, msg)
                else:
                    await self.media.set_app_volume(msg.session, msg.app_volume, msg.follow_cursor)
            except Exception:
                log.debug("Slider write unavailable", exc_info=True)
        if self._levels.get(kind) is pending:
            del self._levels[kind]

    # -- media sessions (browser video etc.) -------------------------------------

    async def _media_request(self, conn: ServerConnection, msg: MediaSessionMessage) -> None:
        if self.active is not conn:
            return

        async def fullscreen(window: VideoWindow) -> str:
            # The worker only locates a window. A disconnected client must not
            # focus a window or inject a late key after a stalled lookup.
            if self.active is not conn:
                return "failed"
            try:
                if not window.is_foreground() and window.activate():
                    deadline = asyncio.get_running_loop().time() + 0.35
                    while self.active is conn and not window.is_foreground():
                        if asyncio.get_running_loop().time() >= deadline:
                            break
                        await asyncio.sleep(0.015)
                if self.active is not conn or not window.is_foreground():
                    return "focus_denied"
                key = "f" if msg.action == "toggle_fullscreen" else "escape"
                self.input.send_key(key, [])
                return "ok"
            except Exception:
                log.debug("could not send fullscreen shortcut", exc_info=True)
                return "failed"

        state = await self.media.handle(msg, apply_fullscreen=fullscreen)
        if msg.action == "jump" and self.active is conn:
            center = state.sessions[0].monitor_center if state and state.sessions else None
            if center is not None:
                async with self._display_busy:
                    reply = await self._display_reply(conn, center)
                if reply and reply.result == "ok" and self.active is conn:
                    await self._send_quietly(conn, reply)
                    return
            state = MediaStateMessage(available=True, result="jump_failed")
        if state is not None and self.active is conn:
            await self._send_quietly(conn, state)

    # -- displays: list, jump, lock, rename ----------------------------------------

    async def _display_request(
        self, conn: ServerConnection,
        msg: GetDisplaysMessage | FocusDisplayMessage | RenameDisplayMessage | SetBrightnessMessage,
    ) -> None:
        async with self._display_busy:
            reply = await self._display_reply(conn, msg)
        if reply is not None and self.active is conn:
            await self._send_quietly(conn, reply)

    async def _display_reply(
        self, conn: ServerConnection,
        msg: GetDisplaysMessage | FocusDisplayMessage | RenameDisplayMessage | SetBrightnessMessage | tuple[int, int],
    ) -> DisplaysMessage | None:
        if self.active is not conn:
            return None
        if self.displays is None:
            if isinstance(msg, RenameDisplayMessage):
                return DisplaysMessage(False, result="unsupported")
            result = None if isinstance(msg, GetDisplaysMessage) else "unavailable"
            return DisplaysMessage(False, result=result)
        try:
            async with asyncio.timeout(DISPLAY_QUERY_TIMEOUT_S):
                if isinstance(msg, SetBrightnessMessage):
                    displays = await asyncio.to_thread(self.displays.set_brightness, msg.id, msg.brightness)
                else:
                    displays = await asyncio.to_thread(
                        self.displays.list_displays, refresh_brightness=isinstance(msg, GetDisplaysMessage),
                    )
        except Exception as exc:  # incl. timeout: a stuck driver must not hang the session
            log.warning("listing displays failed: %r", exc)
            result = None if isinstance(msg, GetDisplaysMessage) else "failed"
            return DisplaysMessage(False, result=result)
        if self.active is not conn:
            return None  # replaced while we listed: never lock the new session's cursor
        result: str | None = None
        if isinstance(msg, tuple):
            # A media jump supplies only a worker-resolved monitor centre.
            target = display_at(displays, msg)
            if target is None or display_center(target) != msg:
                return DisplaysMessage(True, result="not_found")
            msg = FocusDisplayMessage(target.id, lock=self.locked_display == target.id, jump=True)
        if isinstance(msg, FocusDisplayMessage):
            try:
                result = self._focus_display(msg, displays)
            except Exception:
                log.exception("focus_display failed")
                result = "failed"
        elif isinstance(msg, RenameDisplayMessage):
            result = await self._rename_display(msg, displays)
            if self.active is not conn:
                return None
        if self.locked_display is not None and find_display(displays, self.locked_display) is None:
            self._set_lock(None, None)  # the locked display went away: never trap the cursor
        try:
            cursor = self.input.cursor_position()
        except Exception:
            cursor = None
        here = display_at(displays, cursor)
        shown = tuple(
            replace(
                d, cursor=d is here,
                nickname=self.config.display_names.get(d.stable_key) if d.stable_key else None,
                can_rename=d.stable_key is not None and self.config.config_path is not None,
            )
            for d in displays
        )
        return DisplaysMessage(True, shown, self.locked_display, result)

    # -- display switching with auto-revert (M5.3) ----------------------------------

    async def _display_change_request(
        self, conn: ServerConnection, msg: SetDisplayConfigMessage | ConfirmDisplayChangeMessage,
    ) -> None:
        reply, pending = await self._display_change_reply(conn, msg)
        if reply is not None and self.active is conn:
            if pending:
                await self._send_quietly(conn, DisplayChangePendingMessage(
                    round(self.display_guard.revert_after)))
            await self._send_quietly(conn, reply)

    async def _display_change_reply(
        self, conn: ServerConnection, msg: SetDisplayConfigMessage | ConfirmDisplayChangeMessage,
    ) -> tuple[DisplaysMessage | None, bool]:
        guard = self.display_guard
        if not guard.supported:
            return DisplaysMessage(False, result="unavailable"), False
        if isinstance(msg, ConfirmDisplayChangeMessage):
            result = await guard.confirm(msg.keep)
            return await self._display_listing(conn, result), False
        listing = await self._display_listing(conn, None)
        if listing is None or not listing.available:
            return listing, False
        reason = check_change(listing.displays, msg.action, msg.id)
        if reason is None:
            try:
                await guard.apply(msg.action, msg.id)
            except DisplayChangeError as exc:
                reason = exc.result
            if reason is None and self.active is not conn:
                await guard.abort()  # session replaced while applying
                return None, False
        if reason is not None:
            return replace(listing, result=reason), False
        self._set_lock(None, None)  # the layout changed: a cursor lock rect is stale
        self.ballistics.reset()
        return await self._display_listing(conn, "pending"), True

    async def _display_listing(self, conn: ServerConnection, result: str | None) -> DisplaysMessage | None:
        async with self._display_busy:
            listing = await self._display_reply(conn, GetDisplaysMessage())
        return listing if listing is None or result is None else replace(listing, result=result)

    async def _display_auto_reverted(self) -> None:
        """Timer fired: the layout is back; tell the phone."""
        conn = self.active
        if conn is None:
            return
        reply = await self._display_listing(conn, "reverted")
        if reply is not None and self.active is conn:
            await self._send_quietly(conn, reply)

    async def _rename_display(self, msg: RenameDisplayMessage, displays: list[DisplayInfo]) -> str:
        target = find_display(displays, msg.id)
        if target is None:
            return "not_found"
        path, key = self.config.config_path, target.stable_key
        if path is None or key is None:
            return "unsupported"
        try:
            names = await asyncio.to_thread(update_display_name, path, key, msg.name)
        except (OSError, ConfigError) as exc:
            log.warning("Could not save display nickname: %s", exc)
            return "failed"
        self.config.display_names = names
        return "ok"

    def _focus_display(self, msg: FocusDisplayMessage, displays: list[DisplayInfo]) -> str:
        """Apply a jump/lock request on the event-loop thread; returns the wire result."""
        if not msg.lock:
            self._set_lock(None, None)
        if msg.id is None:
            return "ok"
        target = find_display(displays, msg.id)
        if target is None:
            return "not_found"
        cursor_on_target = display_at(displays, self.input.cursor_position()) is target
        if msg.jump or (msg.lock and not cursor_on_target):
            self.input.warp_cursor(*display_center(target))
            self.ballistics.reset()  # no leftover velocity carried onto the new display
        if msg.lock:
            self._set_lock(target.id, display_rect(target))
        log.info("display %s: %s%s", target.name, "jump " if msg.jump else "",
                 "locked" if msg.lock else "unlocked")
        return "ok"

    def _set_lock(self, display_id: str | None, rect: tuple[int, int, int, int] | None) -> None:
        if display_id is None and self.locked_display is None:
            return
        self.input.set_cursor_lock(rect)
        self.locked_display = display_id

    def _spawn(self, coro: Any) -> None:
        task = asyncio.create_task(coro)
        self._bg.add(task)
        task.add_done_callback(self._bg.discard)

    async def _send_quietly(self, conn: ServerConnection, msg: ServerMessage) -> None:
        try:
            await self._send(conn, msg)
        except ConnectionClosed:
            pass

    @staticmethod
    async def _send(conn: ServerConnection, msg: ServerMessage) -> None:
        await conn.send(serialize_server_message(msg))
