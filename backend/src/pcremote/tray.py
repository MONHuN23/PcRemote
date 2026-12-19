"""Optional system tray (``--tray``). pystray + Pillow are imported lazily."""
from __future__ import annotations

import logging
from collections.abc import Callable
from typing import Any

log = logging.getLogger("pcremote.tray")


def start_tray(
    hostname: str,
    pin: str | None,
    is_connected: Callable[[], bool],
    on_quit: Callable[[], None],
) -> Any | None:
    """Start a tray icon in a background thread; return it, or None (console fallback)."""
    try:
        import pystray  # type: ignore[import-not-found]
        from PIL import Image, ImageDraw  # type: ignore[import-not-found]
    except ImportError:
        log.warning("--tray needs 'pystray' and 'Pillow' (pip install pystray Pillow); "
                    "continuing in console mode")
        return None

    image = Image.new("RGB", (64, 64), (30, 30, 30))
    ImageDraw.Draw(image).ellipse((12, 12, 52, 52), fill=(80, 170, 255))

    def quit_clicked(icon: Any, _item: Any) -> None:
        icon.stop()
        on_quit()

    items = [
        pystray.MenuItem(f"PcRemote - {hostname}", None, enabled=False),
        pystray.MenuItem(lambda _i: "Status: connected" if is_connected() else "Status: waiting",
                         None, enabled=False),
    ]
    if pin:
        items.append(pystray.MenuItem(f"PIN: {pin}", None, enabled=False))
    items.append(pystray.MenuItem("Quit", quit_clicked))
    icon = pystray.Icon("pcremote", image, "PcRemote", pystray.Menu(*items))
    try:
        icon.run_detached()
    except Exception as exc:  # no display / unsupported backend
        log.warning("tray unavailable (%s); continuing in console mode", exc)
        return None
    return icon
