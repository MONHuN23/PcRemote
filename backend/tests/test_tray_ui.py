"""Tray and queue tests using only fake UI, icon, clocks and server."""
from __future__ import annotations

import queue
import sys
import threading
import time
from pathlib import Path
from types import SimpleNamespace
from typing import Any
from unittest.mock import Mock, call

import pytest

from pcremote import app_icon, gui, tray
from pcremote.config import ServerConfig
from pcremote.desktop import ServerStatus
from pcremote.input_backend import LoggingMockInputController
from pcremote.timer_text import TimerStatus


@pytest.mark.parametrize("with_window", [False, True])
def test_menu(monkeypatch: pytest.MonkeyPatch, with_window: bool) -> None:
    def menu(*items: Any) -> tuple[Any, ...]:
        return items

    menu.SEPARATOR = object()
    icon = Mock()
    factory = Mock(return_value=icon)
    monkeypatch.setitem(sys.modules, "pystray", SimpleNamespace(
        Menu=menu, Icon=factory, MenuItem=lambda label, action, **opts:
        SimpleNamespace(label=label, action=action, **opts)))
    monkeypatch.setattr(tray, "make_icon", lambda size: "image")
    pin = "0021"
    status = ServerStatus("starting")
    opened, quit_app = Mock(), Mock()
    connected = False
    assert tray.start_tray(
        "Test PC", (lambda: pin) if with_window else pin, lambda: connected, quit_app,
        on_open=opened if with_window else None,
        status_text=(lambda: gui._tray_status(status)) if with_window else None,
    ) is icon
    icon.run_detached.assert_called_once_with()
    name, image, tooltip, items = factory.call_args.args
    assert (name, image, tooltip) == ("pcremote", "image", "PcRemote")
    if with_window:
        assert items[0].default and items[0].label == "Open PcRemote"
        items[0].action(icon, items[0])
        opened.assert_called_once_with()
        assert items[1] is menu.SEPARATOR
        items = items[2:]
    pc, state, code, separator, quit_item = items
    assert pc.label == "PC: Test PC" and separator is menu.SEPARATOR
    assert not pc.enabled and not state.enabled and not code.enabled
    assert code.label(code) == "PIN: 0021"
    if with_window:
        pin = "9988"
        assert code.label(code) == "PIN: 9988"
        pin = None
        assert code.label(code) == "PIN: off"
        for value, label in [("starting", "Starting"), ("stopped", "Restarting"),
                             ("error", "Server error"), ("running", "Waiting")]:
            status = ServerStatus(value)
            assert state.label(state) == "Status: " + label
    else:
        assert state.label(state) == "Status: Waiting"
    connected = True
    status = ServerStatus("running", client="192.0.2.25")
    assert state.label(state) == "Status: Connected"
    assert quit_item.label == "Quit"
    quit_item.action(icon, quit_item)
    quit_app.assert_called_once_with()
    icon.stop.assert_not_called()  # runner owns shutdown
    icon.run_detached.side_effect = OSError("no tray")
    assert tray.start_tray("Test PC", None, lambda: False, quit_app) is None


@pytest.mark.parametrize("available", [True, False])
def test_gui_loop(available: bool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    cfg = ServerConfig(pin="1234", dry_run=True)
    root, window, server, icon = Mock(), Mock(), Mock(), Mock()
    monkeypatch.setitem(sys.modules, "customtkinter",
                        SimpleNamespace(CTk=lambda: root, set_appearance_mode=Mock()))
    create = Mock(return_value=window)
    module = SimpleNamespace(PcRemoteWindow=create)
    monkeypatch.setitem(sys.modules, "pcremote.gui_window", module)
    monkeypatch.setattr(gui, "_windows_tweaks", Mock())
    monkeypatch.setattr(gui, "_set_window_icon", Mock())
    monkeypatch.setattr(gui, "autostart_supported", lambda: False)
    monkeypatch.setattr(gui, "local_ipv4_addresses", lambda: ["192.0.2.10"])
    monkeypatch.setattr(gui, "ServerThread", Mock(return_value=server))
    launch = Mock(return_value=icon if available else None)
    monkeypatch.setattr(gui, "start_tray", launch)
    draw = Mock(return_value="connected")
    monkeypatch.setattr(app_icon, "make_icon", draw)
    icon.notify.side_effect = OSError("blocked")
    jobs = {}
    root.after.side_effect = lambda delay, job: jobs.update({delay: job})
    server.status.return_value = ServerStatus("running", 9876)

    def simulate() -> None:
        window.set_tray_available.assert_called_once_with(available)
        assert root.withdraw.call_count == int(available)
        icon.notify.assert_not_called()
        assert root.protocol.call_args.args[0] == "WM_DELETE_WINDOW"
        close = root.protocol.call_args.args[1]
        assert close is create.call_args.kwargs["on_hide"]
        close()
        close()
        if available:
            assert root.withdraw.call_count == 3
            icon.notify.assert_called_once_with(
                "PcRemote keeps running here. Right-click the icon to quit.", "PcRemote")
        else:
            assert root.iconify.call_count == 2
        jobs[0]()
        if available:
            for new_pin in ("0246", "0246", None):
                cfg.auth_enabled = new_pin is not None
                if new_pin:
                    cfg.pin = new_pin
                jobs[300]()
            assert icon.update_menu.call_count == 3
            draw.assert_not_called()
            server.status.return_value = ServerStatus("running", 9876, "192.0.2.25")
            jobs[300]()
            draw.assert_called_once_with(64, True)
            assert icon.update_menu.call_count == 4
            launch.call_args.kwargs["on_open"]()
            root.deiconify.assert_not_called()
            jobs[300]()
            root.deiconify.assert_called_once_with()
            root.lift.assert_called_once_with()
            root.focus_force.assert_not_called()
            jobs[150]()
            assert root.attributes.call_args_list == [call("-topmost", True), call("-topmost", False)]
            root.focus_force.assert_called_once_with()
            launch.call_args.kwargs["on_quit"]()
            jobs[300]()
        else:
            create.call_args.kwargs["on_quit"]()
        root.quit.assert_called_once_with()

    root.mainloop.side_effect = simulate
    assert gui._run_window(cfg, LoggingMockInputController(), tmp_path / "cfg.json",
                           Mock(), True, queue.Queue()) == 0
    assert not (tmp_path / "cfg.json").exists()
    assert icon.stop.call_count == int(available)
    server.start.assert_called_once_with()
    server.stop.assert_called_once_with()
    root.destroy.assert_called_once_with()


def run_loop(monkeypatch: pytest.MonkeyPatch, tmp_path: Path, simulate: Any,
             tray: Any = None) -> SimpleNamespace:
    """The real window loop with fake Tk; ``simulate(ui)`` plays the mainloop."""
    ui = SimpleNamespace(root=Mock(), window=Mock(), server=Mock(), jobs={}, events=queue.Queue())
    monkeypatch.setitem(sys.modules, "customtkinter",
                        SimpleNamespace(CTk=lambda: ui.root, set_appearance_mode=Mock()))
    monkeypatch.setitem(sys.modules, "pcremote.gui_window",
                        SimpleNamespace(PcRemoteWindow=Mock(return_value=ui.window)))
    monkeypatch.setattr(gui, "_windows_tweaks", Mock())
    monkeypatch.setattr(gui, "_set_window_icon", Mock())
    monkeypatch.setattr(gui, "autostart_supported", lambda: False)
    monkeypatch.setattr(gui, "ServerThread", Mock(return_value=ui.server))
    monkeypatch.setattr(gui, "start_tray", Mock(return_value=tray))
    ui.root.after.side_effect = lambda delay, job: ui.jobs.update({delay: job})
    ui.root.state.return_value = "normal"
    ui.server.status.return_value = ServerStatus("running", 9876)
    ui.root.mainloop.side_effect = lambda: simulate(ui)
    assert gui._run_window(ServerConfig(pin="1234"), LoggingMockInputController(),
                           tmp_path / "cfg.json", Mock(), False, ui.events) == 0
    return ui


def test_one_failed_poll_does_not_stop_the_loop(tmp_path: Path,
                                                monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(gui, "local_ipv4_addresses", list)

    def simulate(ui: SimpleNamespace) -> None:
        ui.server.status.side_effect = [StopIteration(), ServerStatus("running", 9876)]
        ui.jobs[0]()
        ui.window.show_status.assert_not_called()
        ui.jobs.pop(300)()
        ui.window.show_status.assert_called_once()
        ui.events.put("quit")
        ui.jobs.pop(300)()
        ui.root.quit.assert_called_once_with()
        assert 300 not in ui.jobs  # quitting: not re-armed

    run_loop(monkeypatch, tmp_path, simulate)


def test_failed_display_undo_is_told_from_the_tray_once(tmp_path: Path,
                                                        monkeypatch: pytest.MonkeyPatch) -> None:
    icon = Mock()

    def simulate(ui: SimpleNamespace) -> None:
        ui.root.state.return_value = "withdrawn"

        def poll(note: str | None) -> None:
            ui.server.status.return_value = ServerStatus("running", 9876, display_note=note)
            ui.jobs[gui.POLL_MS if gui.POLL_MS in ui.jobs else 0]()

        poll("temporary")
        poll("not_restored")
        poll("not_restored")
        poll(None)

    ui = run_loop(monkeypatch, tmp_path, simulate, tray=icon)
    icon.notify.assert_called_once()
    assert "did not come back" in icon.notify.call_args.args[0]
    ui.server.recheck_displays.assert_called_once_with()  # at most every few seconds


def test_addresses_are_looked_up_off_the_window_thread(tmp_path: Path,
                                                       monkeypatch: pytest.MonkeyPatch) -> None:
    ips = ["192.0.2.1"]
    threads: list[threading.Thread] = []

    def look_up() -> list[str]:
        threads.append(threading.current_thread())
        return list(ips)

    monkeypatch.setattr(gui, "local_ipv4_addresses", look_up)
    monkeypatch.setattr(gui, "ADDRESS_LOOKUP_S", 0.0)

    def simulate(ui: SimpleNamespace) -> None:
        def shown() -> list[str] | None:
            calls = ui.window.refresh_addresses.call_args_list
            return calls[-1].args[0] if calls else None

        def poll_until(expected: list[str]) -> None:
            deadline = time.monotonic() + 5
            while shown() != expected and time.monotonic() < deadline:
                ui.jobs[300]()
                time.sleep(0.005)
            assert shown() == expected

        ui.root.state.return_value = "withdrawn"
        ui.jobs[0]()
        assert not threads  # hidden: no lookups
        ui.root.state.return_value = "normal"
        poll_until(["192.0.2.1"])
        ips[:] = ["192.0.2.2"]  # joined another network while the window is open
        poll_until(["192.0.2.2"])
        assert threading.main_thread() not in threads

    run_loop(monkeypatch, tmp_path, simulate)


def test_timer_in_the_tray_menu(monkeypatch: pytest.MonkeyPatch) -> None:
    def menu(*items: Any) -> tuple[Any, ...]:
        return items

    menu.SEPARATOR = object()
    factory = Mock()
    monkeypatch.setitem(sys.modules, "pystray", SimpleNamespace(
        Menu=menu, Icon=factory, MenuItem=lambda label, action, **opts:
        SimpleNamespace(label=label, action=action, **opts)))
    monkeypatch.setattr(tray, "make_icon", lambda size: "image")
    status, cancel = ServerStatus("running"), Mock()
    tray.start_tray("PC", None, lambda: False, Mock(), timer_text=lambda: gui._tray_timer(status),
                    on_cancel_timer=cancel)
    text, button, quit_item = factory.call_args.args[3][-3:]
    assert quit_item.label == "Quit" and not text.visible(text) and not button.visible(button)
    status = ServerStatus("running", timer=TimerStatus("a", 1, "sleep", 60, "23:41"))
    assert text.visible(text) and button.visible(button)
    assert text.label(text) == "Sleep timer: Sleep at 23:41" and not text.enabled
    button.action(None, button)
    cancel.assert_called_once_with()


def test_timer_warning_cancel_and_quit(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(gui, "local_ipv4_addresses", list)
    icon = Mock()

    def simulate(ui: SimpleNamespace) -> None:
        def poll(left: int | None, revision: int = 1) -> None:
            timer = None if left is None else TimerStatus("a", revision, "shutdown", left, "23:41")
            ui.server.status.return_value = ServerStatus("running", 9876, timer=timer)
            ui.jobs[gui.POLL_MS if gui.POLL_MS in ui.jobs else 0]()

        poll(62)
        menus = icon.update_menu.call_count
        poll(61)
        icon.notify.assert_not_called()
        assert icon.update_menu.call_count == menus  # not once a second
        poll(60)
        poll(59)
        icon.notify.assert_called_once()
        assert "shuts down in less than a minute" in icon.notify.call_args.args[0]
        poll(30, revision=2)
        assert icon.notify.call_count == 2
        ui.events.put("cancel_timer")
        poll(29, revision=2)
        ui.server.cancel_timer.assert_called_once_with("a", 2)

        ui.window.timer_card.allows_quit.return_value = False
        ui.events.put("quit")
        poll(28, revision=2)
        ui.window.timer_card.allows_quit.assert_not_called()  # the loop went on first
        ui.jobs.pop(1)()
        ui.window.timer_card.allows_quit.assert_called_once_with()
        ui.root.quit.assert_not_called()
        ui.window.timer_card.allows_quit.return_value = True
        sys.modules["pcremote.gui_window"].PcRemoteWindow.call_args.kwargs["on_quit"]()
        ui.root.quit.assert_called_once_with()
        ui.server.status.side_effect = OSError("broken")
        sys.modules["pcremote.gui_window"].PcRemoteWindow.call_args.kwargs["on_quit"]()
        assert ui.root.quit.call_count == 2

    run_loop(monkeypatch, tmp_path, simulate, tray=icon)
