"""CLI entry point: ``python -m pcremote [--host H] [--port P] [--no-pin] [--dry-run] [--gui] ...``."""
from __future__ import annotations

import asyncio
import json
import logging
import os
import sys
from collections.abc import Callable, Sequence
from pathlib import Path

from .app_icons import IconStore, sample_icon
from .auth_throttle import AuthThrottle
from .browser_tabs import DemoBrowserTabs
from .config import (
    ConfigError,
    ServerConfig,
    apply_cli_overrides,
    build_arg_parser,
    load_config,
    resolve_config_path,
)
from .desktop import timer_status
from .discovery import start_discovery_server
from .display_backend import DisplayProvider, MockDisplayController
from .focus import FocusProbe
from .input_backend import InputBackend, LoggingMockInputController
from .launcher import AppLauncher, MockDesk
from .media import DemoMediaProvider, MediaController, MediaProvider
from .power import MockPower, PowerProvider
from .server import PcRemoteServer
from .tray import start_tray
from .win32_files import Win32Files, pc_files
from .window_desk import SAMPLE_WINDOWS, MockWindows, WindowDesk

log = logging.getLogger("pcremote")

# Outlives a server restart, so that a restart doesn't allow new PIN guesses.
AUTH_THROTTLE = AuthThrottle()
PIN_OFF_WARNING = "PIN is off: any device on this network can control this PC."


def build_input_backend(cfg: ServerConfig) -> InputBackend:
    """Mock controller for ``--dry-run``; otherwise the real Win32 ``SendInput`` one."""
    if cfg.dry_run:
        mock = LoggingMockInputController()
        mock.cursor = (640, 540)  # so that a phone has something to show
        return mock
    from .win32_input import Win32InputController  # Windows-only ctypes setup

    return Win32InputController(cfg.mouse_mode)


def build_focus_probe_factory(cfg: ServerConfig) -> Callable[[], FocusProbe] | None:
    """Text-field focus detection (auto phone keyboard): Windows only, read-only.

    Returned even in ``"disabled"`` mode, because the window can switch it on later;
    the server doesn't create a probe before that.
    """
    if sys.platform != "win32":
        return None
    from .win32_focus import Win32FocusProbe

    return Win32FocusProbe


def build_media_controller(cfg: ServerConfig) -> MediaController:
    """Browser/app media sessions: a demo one for ``--dry-run``, WinRT on Windows, else none."""
    factory: Callable[[], MediaProvider] | None = None
    if not cfg.media_control_enabled:
        factory = None
    elif cfg.dry_run:
        return MediaController(DemoMediaProvider, tabs=DemoBrowserTabs())
    elif sys.platform == "win32":
        from functools import partial

        from .win32_media import WinRtMediaProvider  # imports nothing from winrt until used
        from .win32_tab_list import Win32BrowserTabs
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
            tabs=Win32BrowserTabs(),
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


def build_power_provider(cfg: ServerConfig) -> PowerProvider | None:
    """Lock, sleep, restart, shut down: only logged for ``--dry-run``, else Win32."""
    if cfg.dry_run:
        return MockPower()
    if sys.platform != "win32":
        return None
    from .win32_power import Win32Power

    try:
        return Win32Power()
    except (AttributeError, OSError) as exc:
        log.warning("power control unavailable: %s", exc)
        return None


def build_power_watcher_factory(cfg: ServerConfig) -> Callable[[Callable[[str], None]], object] | None:
    """OS shutdown and sleep notifications: Windows only, disabled in ``--dry-run``."""
    if cfg.dry_run or sys.platform != "win32":
        return None
    from .win32_power_events import Win32PowerEventWatcher

    return Win32PowerEventWatcher


def build_launcher(cfg: ServerConfig, power: PowerProvider | None,
                   windows: WindowDesk | None = None) -> AppLauncher | None:
    """Opens the approved apps: only logged for ``--dry-run``, else Win32."""
    files = pc_files(cfg.dry_run)
    if files is None:
        return None
    if cfg.dry_run:
        shown = windows if isinstance(windows, MockWindows) else None
        return AppLauncher(MockDesk(shown=shown) if power is None else MockDesk(power.is_locked, shown), files)
    if power is None:
        return None  # nobody could say whether the PC is locked
    from .win32_launcher import Win32Desk

    try:
        return AppLauncher(Win32Desk(power.is_locked), files)
    except (AttributeError, OSError) as exc:
        log.warning("approved apps unavailable: %s", exc)
        return None


def build_window_desk(cfg: ServerConfig) -> tuple[WindowDesk | None, IconStore | None]:
    """The foreground window and the programs' icons: samples for ``--dry-run``, else Win32."""
    if cfg.dry_run:
        return MockWindows(SAMPLE_WINDOWS), IconStore(sample_icon)
    files = pc_files(False)
    if sys.platform != "win32" or not isinstance(files, Win32Files):
        return None, None
    from .win32_icons import icon_reader
    from .win32_windows import Win32Windows

    try:
        return Win32Windows(files.description), IconStore(icon_reader())
    except (AttributeError, OSError) as exc:
        log.warning("window control unavailable: %s", exc)
        return None, None


async def run(
    cfg: ServerConfig,
    backend: InputBackend,
    *,
    stop: asyncio.Event | None = None,
    on_ready: Callable[[PcRemoteServer], None] | None = None,
) -> None:
    """Serve WebSocket + UDP discovery until cancelled/Quit/``stop``, then shut down cleanly.

    ``on_ready`` is called once the server is up (the desktop window uses it). Without
    the discovery port phones can still connect by address, so that is not an error.
    """
    from .clipboard import MemoryClipboard, Clipboard

    clipboard: Clipboard | None = None
    if cfg.dry_run:
        clipboard = MemoryClipboard()
    elif sys.platform == "win32":
        from .win32_clipboard import WindowsClipboard

        clipboard = WindowsClipboard()
    power = build_power_provider(cfg)
    windows, icons = build_window_desk(cfg)
    server = PcRemoteServer(cfg, backend, focus_probe_factory=build_focus_probe_factory(cfg),
                            clipboard=clipboard, media=build_media_controller(cfg),
                            displays=build_display_provider(cfg),
                            power=power, throttle=AUTH_THROTTLE,
                            launcher=build_launcher(cfg, power, windows), icons=icons, windows=windows,
                            power_watcher_factory=build_power_watcher_factory(cfg))
    await server.start()
    discovery = None
    tray = None
    try:
        try:
            discovery = await start_discovery_server(
                cfg.host, cfg.discovery_port, server.port, lambda: cfg.auth_enabled,
                server.hostname)
        except OSError as exc:
            log.warning("phones can't find this PC automatically (UDP port %d: %s); "
                        "connect by address instead", cfg.discovery_port, exc)
            server.discovery_error = str(exc)
        if stop is None:
            stop = asyncio.Event()
        if on_ready is not None:
            on_ready(server)
        if cfg.tray:
            loop = asyncio.get_running_loop()

            def request_quit() -> None:
                loop.call_soon_threadsafe(stop.set)

            def cancel_timer() -> None:
                info = server.timer.info()
                if info is not None:
                    server.cancel_timer(info.id, info.revision)

            def request_cancel() -> None:
                loop.call_soon_threadsafe(cancel_timer)

            tray = start_tray(
                server.hostname, cfg.pin if cfg.auth_enabled else None,
                lambda: server.active is not None, request_quit,
                timer_text=lambda: timer.tray if (timer := timer_status(server.timer.info())) else None,
                on_cancel_timer=request_cancel,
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


def _is_damaged(exc: ConfigError) -> bool:
    """True for a file that isn't JSON at all, False for a wrong value in it."""
    return isinstance(exc.__cause__, (json.JSONDecodeError, UnicodeError))


def _replace_damaged_config(path: Path) -> ServerConfig:
    """Keep the damaged file as ``config.json.broken`` and start with new settings."""
    broken = path.with_name(path.name + ".broken")
    try:
        os.replace(path, broken)
    except OSError as exc:
        raise ConfigError(f"cannot rename the damaged {path}: {exc}") from exc
    cfg = load_config(path)
    from .gui import show_error_box

    show_error_box(f"The settings file was damaged. PcRemote starts with default settings "
                   f"and a new PIN.\n\nThe old file was kept as:\n{broken}")
    return cfg


def _not_failed_handshake(record: logging.LogRecord) -> bool:
    return record.msg != "opening handshake failed"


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
    # Per-connection lines (and a traceback for every port scan) would push useful
    # lines out of the small log file.
    logging.getLogger("websockets").setLevel(logging.WARNING)
    logging.getLogger("websockets.server").addFilter(_not_failed_handshake)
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
        try:
            cfg = load_config(config_path)
        except ConfigError as exc:
            if not gui or not _is_damaged(exc):
                raise
            cfg = _replace_damaged_config(config_path)
        cfg = apply_cli_overrides(cfg, args)
    except ConfigError as exc:
        return _fatal(f"config error: {exc}", gui)
    setup_logging(cfg, config_path.parent / "pcremote.log" if gui else None)
    local = Path.cwd() / "config.json"
    if getattr(sys, "frozen", False) and args.config is None and local != config_path and local.exists():
        log.info("ignoring %s; the settings are in %s", local, config_path)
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
        log.warning(PIN_OFF_WARNING)
    try:
        asyncio.run(run(cfg, backend))
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
