"""Entry point for the PyInstaller-built ``PcRemote.exe`` (double-click friendly).

Runs the normal CLI (``pcremote.__main__.main``) with any extra arguments, and
keeps the console window open when startup fails (e.g. port already in use) so
the error can be read instead of the window vanishing.
"""
from __future__ import annotations

import sys
import traceback

from pcremote import __version__
from pcremote.__main__ import main


def _pause() -> None:
    if sys.stdin is not None and sys.stdin.isatty():
        try:
            input("\nPress Enter to close this window...")
        except (EOFError, KeyboardInterrupt):
            pass


def launch() -> int:
    print(f"PcRemote {__version__} - keep this window open while you use the phone app.", flush=True)
    print("Stop the server with Ctrl+C or by closing this window.\n", flush=True)
    try:
        code = main(sys.argv[1:])
    except SystemExit as exc:  # argparse --help / bad flags
        code = exc.code if isinstance(exc.code, int) else 1
    except Exception:  # noqa: BLE001 - show any startup crash before the window closes
        traceback.print_exc()
        code = 1
    if code:
        _pause()
    return code


if __name__ == "__main__":
    sys.exit(launch())
