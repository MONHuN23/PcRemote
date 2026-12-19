"""CLI entry point: ``python -m pcremote [--host H] [--port P] [--no-pin] [--dry-run] [--verbose]``."""
from __future__ import annotations

import asyncio
import logging
import sys
from collections.abc import Callable, Sequence

from .config import ConfigError, ServerConfig, load_from_argv
from .input_backend import InputBackend, LoggingMockInputController
from .discovery import start_discovery_server
from .focus import FocusProbe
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
    if not cfg.focus_detection_enabled or sys.platform != "win32":
        return None
    from .win32_focus import Win32FocusProbe

    return Win32FocusProbe


async def run(cfg: ServerConfig, backend: InputBackend) -> None:
    """Serve WebSocket + UDP discovery until cancelled/Quit, then shut down cleanly."""
    server = PcRemoteServer(cfg, backend, focus_probe_factory=build_focus_probe_factory(cfg))
    await server.start()
    discovery = None
    tray = None
    try:
        discovery = await start_discovery_server(
            cfg.host, cfg.discovery_port, server.port, cfg.auth_enabled, server.hostname)
        stop = asyncio.Event()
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


def main(argv: Sequence[str] | None = None) -> int:
    try:
        cfg = load_from_argv(argv)
    except ConfigError as exc:
        print(f"pcremote: config error: {exc}", file=sys.stderr)
        return 2
    logging.basicConfig(
        level=logging.DEBUG if cfg.verbose else logging.INFO,
        format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
    )
    try:
        backend = build_input_backend(cfg)
    except OSError as exc:
        print(f"pcremote: {exc}", file=sys.stderr)
        return 2
    if cfg.dry_run:
        log.info("dry run: input is logged, the real cursor never moves")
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
