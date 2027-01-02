"""System tray icon (``--tray`` and the desktop window). pystray + Pillow are imported lazily."""
from __future__ import annotations

import logging
from collections.abc import Callable
from typing import Any

from .app_icon import make_icon
from .app_profile import app_name, tray_name

log = logging.getLogger("pcremote.tray")

PinSource = str | None | Callable[[], str | None]


def start_tray(
    hostname: str,
    pin: PinSource,
    is_connected: Callable[[], bool],
    on_quit: Callable[[], None],
    *,
    on_open: Callable[[], None] | None = None,
    status_text: Callable[[], str] | None = None,
    timer_text: Callable[[], str | None] | None = None,
    on_cancel_timer: Callable[[], None] | None = None,
) -> Any | None:
    """Start a tray icon in a background thread; return it, or None (console fallback).

    ``pin`` may be a callable so a PIN changed in the window shows up in the menu;
    None means that no PIN is required.
    With ``on_open`` the menu gets a default "Open PcRemote" item (also on icon click).
    With ``timer_text`` and ``on_cancel_timer`` it shows the sleep timer while there is one (not None).
    Callbacks run on the tray thread.
    """
    try:
        import pystray  # type: ignore[import-not-found, import-untyped, unused-ignore]

        image = make_icon(64)
    except Exception:  # ImportError, or a backend that fails at import (e.g. no Gtk)
        log.warning("the tray needs 'pystray' and 'Pillow' (pip install pystray Pillow); "
                    "continuing without it")
        return None

    def current_pin() -> str | None:
        return pin() if callable(pin) else pin

    def quit_clicked(_icon: Any, _item: Any) -> None:
        # Both GUI and console runners own the icon and stop it in finally.
        on_quit()

    def status_label(_item: Any) -> str:
        text = status_text() if status_text else ("Connected" if is_connected() else "Waiting")
        return f"Status: {text}"

    label = app_name()
    items = []
    if on_open is not None:
        items.append(pystray.MenuItem(f"Open {label}", lambda _i, _it: on_open(), default=True))
        items.append(pystray.Menu.SEPARATOR)
    items += [
        pystray.MenuItem(f"PC: {hostname}", None, enabled=False),
        pystray.MenuItem(status_label, None, enabled=False),
        pystray.MenuItem(lambda _i: f"PIN: {current_pin() or 'off'}", None, enabled=False),
        pystray.Menu.SEPARATOR,
    ]
    if timer_text is not None and on_cancel_timer is not None:
        def running(_item: Any) -> bool:
            return timer_text() is not None

        items += [
            pystray.MenuItem(lambda _i: timer_text() or "", None, enabled=False, visible=running),
            pystray.MenuItem("Cancel timer", lambda _i, _it: on_cancel_timer(), visible=running),
        ]
    items.append(pystray.MenuItem("Quit", quit_clicked))
    try:
        icon = pystray.Icon(tray_name(), image, label, pystray.Menu(*items))
        icon.run_detached()
    except Exception as exc:  # no display / unsupported backend
        log.warning("tray unavailable (%s); continuing without it", exc)
        return None
    return icon
