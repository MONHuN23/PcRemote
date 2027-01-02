"""Entry point for the isolated side-by-side preview executable ``PcRemote-Preview.exe``.

Enables preview isolation (``PCREMOTE_PREVIEW=1``) before importing ``pcremote``
so config, logs, default ports (9878/9879), single-instance port (39878), tray
identity, and startup-registry protection stay strictly isolated from production
``PcRemote.exe``.
"""
from __future__ import annotations

import logging
import os
import sys

os.environ["PCREMOTE_PREVIEW"] = "1"

import pcremote_exe  # noqa: E402
from pcremote.app_profile import lock_profile  # noqa: E402

lock_profile(preview=True)

if __name__ == "__main__":
    exit_code = pcremote_exe.launch(preview=True)
    logging.shutdown()
    for stream in (sys.stdout, sys.stderr):
        try:
            if stream is not None:
                stream.flush()
        except (OSError, ValueError):
            pass
    os._exit(exit_code)
