"""Entry point for the PyInstaller-built ``PcRemote.exe`` (windowed, double-click friendly).

By default it opens the desktop window (closing it keeps PcRemote running in the
tray). ``--no-gui`` runs the classic console server: since the exe is built
without a console, it attaches to the terminal it was started from (or opens a
new console window) so the log and PIN are visible, and on a startup error the
window waits for Enter so the message can be read.
"""
from __future__ import annotations

import logging
import os
import sys
import traceback

from pcremote import __version__
from pcremote.__main__ import main


def _ensure_console() -> bool:
    """Give a windowed exe stdout/stderr: the parent's console, else a new one."""
    if sys.stdout is not None and sys.stderr is not None:
        return False  # already has streams (python.exe, or redirected by a script)
    if sys.platform != "win32":
        return False
    import ctypes

    kernel32 = ctypes.windll.kernel32
    attached = bool(kernel32.AttachConsole(-1))  # ATTACH_PARENT_PROCESS
    if not attached and not kernel32.AllocConsole():
        return False
    sys.stdout = open("CONOUT$", "w", encoding="utf-8", errors="replace", buffering=1)  # noqa: SIM115
    sys.stderr = sys.stdout
    if not attached:
        sys.stdin = open("CONIN$", encoding="utf-8", errors="replace")  # noqa: SIM115
    return not attached


def _pause() -> None:
    if sys.stdin is not None and sys.stdin.isatty():
        try:
            input("\nPress Enter to close this window...")
        except (EOFError, KeyboardInterrupt):
            pass


def launch() -> int:
    argv = sys.argv[1:]
    console = "--no-gui" in argv or "-h" in argv or "--help" in argv
    own_console = _ensure_console() if console else False
    if console:
        print(f"PcRemote {__version__} (console mode) - stop it with Ctrl+C.", flush=True)
    try:
        code = main(argv, default_gui=True)
    except SystemExit as exc:  # argparse --help / bad flags
        code = exc.code if isinstance(exc.code, int) else 1
    except Exception:  # noqa: BLE001 - show any startup crash before the window closes
        if sys.stderr is not None:
            traceback.print_exc()
        if not console:
            from pcremote.gui import show_error_box

            show_error_box("PcRemote could not start:\n\n" + traceback.format_exc(limit=3))
        code = 1
    if code and own_console:
        _pause()
    return code


if __name__ == "__main__":
    exit_code = launch()
    # The server is closed and input released by now. Don't let Python wait for a
    # worker thread stuck in a Windows call: the process would never end.
    logging.shutdown()
    for stream in (sys.stdout, sys.stderr):
        try:
            if stream is not None:
                stream.flush()
        except (OSError, ValueError):
            pass
    os._exit(exit_code)
