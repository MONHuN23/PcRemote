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
from pathlib import Path
from typing import Any

from .autostart import Autostart
from .autostart import is_supported as autostart_supported
from .config import ServerConfig
from .desktop import Runner, ServerThread, SettingsActions
from .input_backend import InputBackend
from .single_instance import INSTANCE_PORT, SingleInstance, notify_running_instance
from .tray import start_tray

log = logging.getLogger("pcremote.gui")

POLL_MS = 300
APP_ID = "PcRemote.Desktop"


def show_error_box(message: str) -> None:
    """Best-effort modal error for the windowed exe (no console to print to)."""
    try:
        import tkinter
        from tkinter import messagebox

        root = tkinter.Tk()
        root.withdraw()
        messagebox.showerror("PcRemote", message, parent=root)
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

        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_ID)
    except (AttributeError, OSError):
        pass


def _set_window_icon(root: Any) -> Any | None:
    """Window/taskbar icon from Pillow; returns a CTkImage for the header (or None)."""
    try:
        import tkinter

        import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

        from .app_icon import icon_png_base64, make_icon, write_ico

        if sys.platform == "win32":
            ico = Path(tempfile.gettempdir()) / "pcremote-icon.ico"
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
            start_hidden: bool = False, instance_port: int = INSTANCE_PORT) -> int:
    """Run the desktop app until Quit. A second launch just shows the first one's window."""
    events: queue.Queue[str] = queue.Queue()
    lock = SingleInstance(lambda: events.put("show"), instance_port)
    held = lock.acquire()
    if not held:
        if notify_running_instance(instance_port):
            log.info("PcRemote is already running: showed its window instead")
            return 0
        log.warning("port %d is busy (not PcRemote); running without the single-instance guard",
                    instance_port)
    try:
        return _run_window(cfg, backend, config_path, runner, start_hidden, events)
    finally:
        if held:
            lock.close()


def _run_window(cfg: ServerConfig, backend: InputBackend, config_path: Path, runner: Runner,
                start_hidden: bool, events: queue.Queue[str]) -> int:
    try:
        import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

        from .gui_window import PcRemoteWindow

        _windows_tweaks()
        ctk.set_appearance_mode("dark")
        root = ctk.CTk()
    except Exception as exc:  # ImportError, TclError (no display)...
        log.warning("cannot open the window: %s", exc)
        return _run_headless(cfg, backend, runner)

    server = ServerThread(cfg, backend, runner)
    autostart = Autostart() if autostart_supported() else None
    if autostart is not None and getattr(sys, "frozen", False):
        autostart.repair()
    actions = SettingsActions(cfg, config_path, server, autostart)
    tray: Any | None = None
    state = {"hidden_once": False, "connected": False}

    def hide() -> None:
        if tray is None:  # nowhere to hide: minimise to the taskbar instead
            root.iconify()
            return
        root.withdraw()
        if not state["hidden_once"]:
            state["hidden_once"] = True
            try:
                tray.notify("PcRemote keeps running here. Right-click the icon to quit.",
                            "PcRemote")
            except Exception:  # notifications are optional per backend
                pass

    def show() -> None:
        root.deiconify()
        root.lift()
        root.attributes("-topmost", True)  # win past the foreground lock, then release
        root.after(150, lambda: root.attributes("-topmost", False))
        root.focus_force()
        window.refresh_addresses()

    window = PcRemoteWindow(root, cfg, actions, on_hide=hide, on_quit=root.quit,
                            icon_image=_set_window_icon(root))
    root.protocol("WM_DELETE_WINDOW", hide)
    log.info("desktop window ready (config: %s)", config_path)
    server.start()
    tray = start_tray(
        socket.gethostname(), lambda: cfg.pin if cfg.auth_enabled else None,
        lambda: server.status().client is not None,
        on_quit=lambda: events.put("quit"), on_open=lambda: events.put("show"),
    )

    def tick() -> None:
        while True:
            try:
                event = events.get_nowait()
            except queue.Empty:
                break
            if event == "show":
                show()
            elif event == "quit":
                root.quit()
                return
        status = server.status()
        window.show_status(status)
        connected = status.client is not None
        if tray is not None and connected != state["connected"]:
            _update_tray(tray, connected)
        state["connected"] = connected
        root.after(POLL_MS, tick)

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
        server.stop()
        try:
            root.destroy()
        except Exception:
            pass
    return 0


def _update_tray(tray: Any, connected: bool) -> None:
    try:
        from .app_icon import make_icon

        tray.icon = make_icon(64, connected)
        tray.update_menu()
    except Exception as exc:
        log.debug("tray update failed: %s", exc)
