"""CLI entry point: ``python -m pcremote [--host H] [--port P] [--no-pin] [--dry-run] [--gui] ...``."""
from __future__ import annotations

import asyncio
import logging
import sys
from collections.abc import Callable, Sequence
from pathlib import Path

from .config import (
    ConfigError,
    ServerConfig,
    apply_cli_overrides,
    build_arg_parser,
    load_config,
    resolve_config_path,
)
from .discovery import start_discovery_server
from .display_backend import DisplayProvider, MockDisplayController
from .focus import FocusProbe
from .input_backend import InputBackend, LoggingMockInputController
from .media import DemoMediaProvider, MediaController, MediaProvider
from .server import PcRemoteServer
from .tray import start_tray

log = logging.getLogger("pcremote")


def build_input_backend(cfg: ServerConfig) -> InputBackend:
    """Mock controller for ``--dry-run``; otherwise the real Win32 ``SendInput`` one."""
    if cfg.dry_run:
        return LoggingMockInputController()
    from .win32_input import Win32InputController  # Windows-only ctypes setup

    return Win32InputController(cfg.mouse_mode)


def build_focus_probe_factory(cfg: ServerConfig) -> Callable[[], FocusProbe] | None:
    """Text-field focus detection (auto phone keyboard): Windows only, read-only."""
    if cfg.keyboard_popup_mode == "disabled" or sys.platform != "win32":
        return None
    from .win32_focus import Win32FocusProbe

    return Win32FocusProbe


def build_media_controller(cfg: ServerConfig) -> MediaController:
    """Browser/app media sessions: a demo one for ``--dry-run``, WinRT on Windows, else none."""
    factory: Callable[[], MediaProvider] | None = None
    if not cfg.media_control_enabled:
        factory = None
    elif cfg.dry_run:
        factory = DemoMediaProvider
    elif sys.platform == "win32":
        from functools import partial

        from .win32_media import WinRtMediaProvider  # imports nothing from winrt until used
        from .win32_tabs import find_and_activate_tab
        from .win32_video import (
            activate_window,
            find_browser_windows,
            find_jump_target,
            find_video_window,
            locate_media,
            send_alt_key,
            window_monitor_center,
        )

        return MediaController(
            WinRtMediaProvider,
            locate=locate_media,
            find_video_window=find_video_window,
            find_jump_target=find_jump_target,
            find_browser_windows=find_browser_windows,
            window_activator=partial(activate_window, alt_key_event=send_alt_key),
            tab_activator=find_and_activate_tab,
            window_monitor_center=window_monitor_center,
        )
    return MediaController(factory)


def build_display_provider(cfg: ServerConfig) -> DisplayProvider | None:
    """Display list for cursor jump/lock: a fixed 3-display desk for ``--dry-run``, else Win32."""
    if cfg.dry_run:
        return MockDisplayController()
    if sys.platform != "win32":
        return None
    from .win32_display import Win32DisplayProvider

    try:
        return Win32DisplayProvider()
    except OSError as exc:
        log.warning("display control unavailable: %s", exc)
        return None


async def run(
    cfg: ServerConfig,
    backend: InputBackend,
    *,
    stop: asyncio.Event | None = None,
    on_ready: Callable[[PcRemoteServer], None] | None = None,
) -> None:
    """Serve WebSocket + UDP discovery until cancelled/Quit/``stop``, then shut down cleanly.

    ``on_ready`` is called once both listeners are up (the desktop window uses it).
    """
    from .clipboard import MemoryClipboard, Clipboard

    clipboard: Clipboard | None = None
    if cfg.dry_run:
        clipboard = MemoryClipboard()
    elif sys.platform == "win32":
        from .win32_clipboard import WindowsClipboard

        clipboard = WindowsClipboard()
    server = PcRemoteServer(cfg, backend, focus_probe_factory=build_focus_probe_factory(cfg),
                            clipboard=clipboard, media=build_media_controller(cfg),
                            displays=build_display_provider(cfg))
    await server.start()
    discovery = None
    tray = None
    try:
        discovery = await start_discovery_server(
            cfg.host, cfg.discovery_port, server.port, cfg.auth_enabled, server.hostname)
        if stop is None:
            stop = asyncio.Event()
        if on_ready is not None:
            on_ready(server)
        if cfg.tray:
            loop = asyncio.get_running_loop()

            def request_quit() -> None:
                loop.call_soon_threadsafe(stop.set)

            tray = start_tray(
                server.hostname, cfg.pin if cfg.auth_enabled else None,
                lambda: server.active is not None, request_quit,
            )
        await stop.wait()
    finally:
        if tray is not None:
            tray.stop()
        if discovery is not None:
            discovery.close()
        await server.stop()
        log.info("server stopped")


def _fatal(message: str, gui: bool) -> int:
    """Report a startup error on stderr and, for the windowed app, in a message box."""
    if sys.stderr is not None:
        print(f"pcremote: {message}", file=sys.stderr)
    if gui:
        from .gui import show_error_box

        show_error_box(message)
    return 2


def setup_logging(cfg: ServerConfig, log_path: Path | None = None) -> None:
    """Console logging, plus a small rotating ``log_path`` file (the windowed exe has no console)."""
    handlers: list[logging.Handler] = []
    if sys.stderr is not None:
        handlers.append(logging.StreamHandler())
    if log_path is not None:
        from logging.handlers import RotatingFileHandler

        try:
            log_path.parent.mkdir(parents=True, exist_ok=True)
            handlers.append(RotatingFileHandler(log_path, maxBytes=512_000, backupCount=1,
                                                encoding="utf-8"))
        except OSError:
            pass
    logging.getLogger('websockets').setLevel(logging.INFO)
    logging.basicConfig(
        level=logging.DEBUG if cfg.verbose else logging.INFO,
        format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
        handlers=handlers or [logging.NullHandler()],
        force=True,
    )


def main(argv: Sequence[str] | None = None, *, default_gui: bool = False) -> int:
    """CLI entry. ``default_gui`` is True for PcRemote.exe (``--no-gui`` turns it off)."""
    args = build_arg_parser().parse_args(argv)
    gui = default_gui if args.gui is None else bool(args.gui)
    config_path = resolve_config_path(args.config)
    try:
        cfg = apply_cli_overrides(load_config(config_path), args)
    except ConfigError as exc:
        return _fatal(f"config error: {exc}", gui)
    setup_logging(cfg, config_path.parent / "pcremote.log" if gui else None)
    try:
        backend = build_input_backend(cfg)
    except OSError as exc:
        return _fatal(str(exc), gui)
    if cfg.dry_run:
        log.info("dry run: input is logged, the real cursor never moves")
    if gui:
        from .gui import run_gui

        return run_gui(cfg, backend, config_path, runner=run, start_hidden=args.minimized)
    if cfg.auth_enabled:
        log.info("PIN: %s", cfg.pin)
    else:
        log.info("PIN authentication disabled (--no-pin)")
    try:
        asyncio.run(run(cfg, backend))
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
