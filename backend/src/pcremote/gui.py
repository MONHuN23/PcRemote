"""Desktop app: window + tray icon; closing the window keeps the server running in the tray.

Threads: Tk owns the main thread, the server runs on its own asyncio loop
(:class:`~pcremote.desktop.ServerThread`), pystray runs its own thread. Tray and
single-instance callbacks never touch Tk: they post to a queue that the window
drains every few hundred milliseconds.
"""
from __future__ import annotations

import asyncio
import logging
import queue
import socket
import sys
import tempfile
import threading
import time
from dataclasses import replace
from pathlib import Path
from typing import Any

from .app_profile import (
    app_name,
    app_user_model_id,
    default_instance_port,
    ico_filename,
    is_preview,
    profile_name,
)
from .autostart import Autostart
from .autostart import is_supported as autostart_supported
from .config import ServerConfig
from .desktop import (
    DISPLAY_NOTES,
    DISPLAY_RESTORE_STOP_TIMEOUT_S,
    Runner,
    ServerStatus,
    ServerThread,
    SettingsActions,
    local_ipv4_addresses,
)
from .input_backend import InputBackend
from .single_instance import INSTANCE_PORT, SingleInstance, notify_running_instance
from .timer_text import TimerStatus
from .tray import start_tray
from .win32_files import pc_files

log = logging.getLogger("pcremote.gui")

# "show", "quit", "cancel_timer", or ("addresses", [...]) from the lookup thread
Event = str | tuple[str, list[str]]

POLL_MS = 300
ADDRESS_LOOKUP_S = 10.0  # while the window is visible
NOTE_RECHECK_S = 5.0
APP_ID = "PcRemote.Desktop"


def show_error_box(message: str) -> None:
    """Best-effort modal error for the windowed exe (no console to print to)."""
    try:
        import tkinter
        from tkinter import messagebox

        root = tkinter.Tk()
        root.withdraw()
        messagebox.showerror(app_name(), message, parent=root)
        root.destroy()
    except Exception:  # no Tk / no display: stderr already has it
        pass


def _run_headless(cfg: ServerConfig, backend: InputBackend, runner: Runner) -> int:
    log.warning("no window available; running with the tray icon only")
    cfg.tray = True
    try:
        asyncio.run(runner(cfg, backend))
    except KeyboardInterrupt:
        pass
    return 0


def _windows_tweaks() -> None:
    """Own taskbar identity (our icon, not Python's)."""
    if sys.platform != "win32":
        return
    try:
        import ctypes

        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(app_user_model_id())
    except (AttributeError, OSError):
        pass


def _set_window_icon(root: Any) -> Any | None:
    """Window/taskbar icon from Pillow; returns a CTkImage for the header (or None)."""
    try:
        import tkinter

        import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

        from .app_icon import icon_png_base64, make_icon, write_ico

        if sys.platform == "win32":
            ico = Path(tempfile.gettempdir()) / ico_filename()
            write_ico(ico)
            root.iconbitmap(str(ico))  # also stops customtkinter's own default icon
        photo = tkinter.PhotoImage(master=root, data=icon_png_base64(64))
        root.iconphoto(True, photo)
        root._pcremote_icon = photo  # keep a reference
        return ctk.CTkImage(make_icon(128), size=(40, 40))
    except Exception as exc:  # Pillow missing or icon trouble: cosmetic only
        log.debug("window icon unavailable: %s", exc)
        return None


def run_gui(cfg: ServerConfig, backend: InputBackend, config_path: Path, *, runner: Runner,
            start_hidden: bool = False, instance_port: int | None = None) -> int:
    """Run the desktop app until Quit. A second launch just shows the first one's window."""
    if instance_port is None:
        instance_port = default_instance_port()
    events: queue.Queue[Event] = queue.Queue()
    lock = SingleInstance(lambda: events.put("show"), instance_port)
    held = lock.acquire()
    if not held:
        if notify_running_instance(instance_port):
            log.info("%s is already running: showed its window instead", app_name())
            return 0
        log.warning("port %d is busy (not %s); running without the single-instance guard",
                    instance_port, app_name())
    try:
        return _run_window(cfg, backend, config_path, runner, start_hidden, events)
    finally:
        if held:
            lock.close()


def _run_window(cfg: ServerConfig, backend: InputBackend, config_path: Path, runner: Runner,
                start_hidden: bool, events: queue.Queue[Event]) -> int:
    try:
        # Windowed PyInstaller builds have sys.stderr = None; guard against library warnings calling .write().
        if sys.stderr is None:
            import io
            sys.stderr = io.StringIO()
        import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

        from .gui_window import PcRemoteWindow

        _windows_tweaks()
        ctk.set_appearance_mode("dark")
        root = ctk.CTk()
    except Exception as exc:  # ImportError, TclError (no display)...
        log.warning("cannot open the window: %s", exc)
        return _run_headless(cfg, backend, runner)

    server = ServerThread(cfg, backend, runner)
    autostart = None if is_preview() else (Autostart() if autostart_supported() else None)
    if autostart is not None and getattr(sys, "frozen", False):
        autostart.repair()
    actions = SettingsActions(cfg, config_path, server, autostart, pc_files(cfg.dry_run))
    tray: Any | None = None
    state = {"hidden_once": False, "connected": False}

    def hide() -> None:
        if tray is None:  # nowhere to hide: minimise to the taskbar instead
            root.iconify()
            return
        root.withdraw()
        if not state["hidden_once"]:
            state["hidden_once"] = True
            _notify(tray, f"{app_name()} keeps running here. Right-click the icon to quit.")

    next_lookup: float | None = 0.0  # None while a lookup is running

    def look_up_addresses() -> None:
        """Own thread: the name lookup can take seconds on a badly configured network."""
        try:
            found = local_ipv4_addresses()
        except Exception:
            log.debug("address lookup failed", exc_info=True)
            found = []
        events.put(("addresses", found))

    lift_job: str | None = None

    def release_lift() -> None:
        nonlocal lift_job
        lift_job = None
        root.attributes("-topmost", False)
        if root.state() not in ("withdrawn", "iconic"):
            root.focus_force()

    def show() -> None:
        nonlocal lift_job, next_lookup
        root.deiconify()
        window.fit_window()
        if next_lookup is not None:
            next_lookup = 0.0  # look up the address again right away
        root.lift()
        root.attributes("-topmost", True)  # win past the foreground lock, then release
        if lift_job is not None:
            root.after_cancel(lift_job)
        lift_job = root.after(150, release_lift)

    def running_timer() -> TimerStatus | None:
        try:
            return server.status().timer
        except Exception:  # quitting must always work
            log.exception("can't read the status")
            return None

    asking_quit = False

    def ask_quit() -> None:
        nonlocal asking_quit
        if asking_quit:
            return
        asking_quit = True
        try:
            if window.timer_card.allows_quit():
                root.quit()
        finally:
            asking_quit = False

    def request_quit() -> None:
        if running_timer() is None:
            root.quit()
        else:
            ask_quit()

    window = PcRemoteWindow(root, cfg, actions, on_hide=hide, on_quit=request_quit,
                            icon_image=_set_window_icon(root))
    root.protocol("WM_DELETE_WINDOW", hide)
    log.info(
        "desktop window ready (app: %s, profile: %s, config: %s, ws_port: %d, discovery_port: %d, autostart: %s)",
        app_name(), profile_name(), config_path, cfg.ws_port, cfg.discovery_port,
        "available" if autostart is not None else "unavailable",
    )
    server.start()
    tray = start_tray(
        socket.gethostname(), lambda: cfg.pin if cfg.auth_enabled else None,
        lambda: server.status().client is not None,
        on_quit=lambda: events.put("quit"), on_open=lambda: events.put("show"),
        status_text=lambda: _tray_status(server.status()),
        timer_text=lambda: _tray_timer(server.status()),
        on_cancel_timer=lambda: events.put("cancel_timer"),
    )
    window.set_tray_available(tray is not None)
    last_menu: tuple[object, ...] | None = None
    warned: tuple[str, int] | None = None  # the timer whose last minute was announced
    last_note: str | None = None
    next_recheck = 0.0

    def tick() -> None:
        # Always re-arm: one failed poll must never leave the window and tray dead.
        try:
            if poll():
                return  # quitting
        except Exception:
            log.exception("window poll failed")
        root.after(POLL_MS, tick)

    def poll() -> bool:
        """One round of tray events + status. True when the app is quitting."""
        nonlocal last_menu, last_note, next_lookup, next_recheck, warned
        while True:
            try:
                event = events.get_nowait()
            except queue.Empty:
                break
            if event == "show":
                show()
            elif event == "quit":
                if running_timer() is None:
                    root.quit()
                    return True
                show()
                root.after(1, ask_quit)  # not from here: the countdown goes on behind the question
            elif event == "cancel_timer":
                timer = running_timer()
                if timer is not None:
                    server.cancel_timer(timer.id, timer.revision)
            elif isinstance(event, tuple):
                next_lookup = time.monotonic() + ADDRESS_LOOKUP_S
                window.refresh_addresses(event[1])
        now = time.monotonic()
        if next_lookup is not None and now >= next_lookup and root.state() not in ("withdrawn", "iconic"):
            next_lookup = None
            threading.Thread(target=look_up_addresses, name="pcremote-addresses", daemon=True).start()
        server.retry_if_failed(now)
        status = server.status()
        window.show_status(status)
        if status.display_note is not None and now >= next_recheck:
            next_recheck = now + NOTE_RECHECK_S  # someone may have used Win+P
            server.recheck_displays()
        if status.display_note != last_note:
            last_note = status.display_note
            if tray is not None and last_note in ("not_restored", "unverified") and root.state() == "withdrawn":
                _notify(tray, DISPLAY_NOTES[last_note])
        timer = status.timer
        if tray is not None and timer is not None and timer.urgent and warned != (timer.id, timer.revision):
            warned = timer.id, timer.revision
            _notify(tray, timer.warning)
        connected = status.client is not None
        menu = (replace(status, trial=None, timer=None), _tray_timer(status),
                cfg.pin if cfg.auth_enabled else None)
        if tray is not None and menu != last_menu:
            _update_tray(tray, connected if connected != state["connected"] else None)
        last_menu = menu
        state["connected"] = connected
        return False

    if start_hidden and tray is not None:
        root.withdraw()
    root.after(0, tick)
    try:
        root.mainloop()
    finally:
        log.info("quitting")
        if tray is not None:
            try:
                tray.stop()
            except Exception:
                pass
        try:
            root.withdraw()  # nothing to watch while the layout is being put back
        except Exception:
            pass
        if server.needs_time() is True:
            server.stop(timeout=DISPLAY_RESTORE_STOP_TIMEOUT_S)
        else:
            server.stop()
        try:
            root.destroy()
        except Exception:
            pass
    return 0


def _notify(tray: Any, text: str) -> None:
    try:
        tray.notify(text, app_name())
    except Exception:  # notifications are optional per backend
        pass


def _tray_status(status: ServerStatus) -> str:
    if status.state == "running":
        return "Connected" if status.client else "Waiting"
    return {"starting": "Starting", "stopped": "Restarting", "error": "Server error"}[status.state]


def _tray_timer(status: ServerStatus) -> str | None:
    return status.timer.tray if status.timer is not None else None


def _update_tray(tray: Any, connected: bool | None) -> None:
    try:
        from .app_icon import make_icon

        if connected is not None:
            tray.icon = make_icon(64, connected)
        tray.update_menu()
    except Exception as exc:
        log.debug("tray update failed: %s", exc)
