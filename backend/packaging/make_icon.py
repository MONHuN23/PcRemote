"""Write ``PcRemote.ico`` (PyInstaller ``--icon``) from the same drawing the app uses."""
from __future__ import annotations

import sys
from pathlib import Path

from pcremote.app_icon import write_ico

if __name__ == "__main__":
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "PcRemote.ico")
    write_ico(out)
    print(f"wrote {out}")
