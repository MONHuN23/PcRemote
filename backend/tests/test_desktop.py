"""Desktop app logic without a display: server thread, settings, single instance, autostart."""
from __future__ import annotations

import asyncio
import json
import socket
import threading
import time
import urllib.request
from pathlib import Path

import pytest

from pcremote import __main__ as cli
from pcremote import autostart as autostart_mod
from pcremote import config as cfgmod
from pcremote import desktop
from pcremote.autostart import VALUE_NAME, Autostart, launch_command
from pcremote.config import ConfigError, ServerConfig
from pcremote.desktop import (
    ServerStatus,
    ServerThread,
    SettingsActions,
    local_ipv4_addresses,
)
from pcremote.input_backend import LoggingMockInputController
from pcremote.protocol import DisplayProfileSaveMessage, DisplaySetupGetMessage, SetDisplayConfigMessage
from pcremote.single_instance import SingleInstance, notify_running_instance
from pcremote.tray import start_tray


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def wait_for(pred, timeout: float = 5.0) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if pred():
            return True
        time.sleep(0.02)
    return pred()


def local_cfg(**kw: object) -> ServerConfig:
    base: dict[str, object] = dict(host="127.0.0.1", ws_port=0, discovery_port=0, pin="1234")
    base.update(kw)
    return ServerConfig(**base)  # type: ignore[arg-type]


def http_get(url: str) -> bytes:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(url, timeout=3) as resp:
        return resp.read()


# -- ServerStatus ---------------------------------------------------------------


def test_status_headline_and_tone() -> None:
    assert ServerStatus("running", 9876).headline == "Ready - waiting for your phone"
    assert ServerStatus("running", 9876).tone == "idle"
    connected = ServerStatus("running", 9876, client="192.168.1.50")
    assert connected.headline == "Phone connected" and connected.tone == "ok"
    assert ServerStatus("starting").tone == "busy"
    assert ServerStatus("stopped").tone == "busy"
    err = ServerStatus("error", error="Port 9876 is already in use.")
    assert err.headline == "Port 9876 is already in use." and err.tone == "bad"


# -- ServerThread -----------------------------------------------------------------


def test_server_thread_runs_serves_health_and_stops() -> None:
    backend = LoggingMockInputController()
    st = ServerThread(local_cfg(), backend, cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        port = st.status().port
        assert port
        body = json.loads(http_get(f"http://127.0.0.1:{port}/health"))
        assert body["status"] == "ok"
        assert st.status().client is None
    finally:
        st.stop()
    assert st.status().state == "stopped"
    assert st.server is None


def test_server_thread_reports_connected_client() -> None:
    from websockets.sync.client import connect

    st = ServerThread(local_cfg(), LoggingMockInputController(), cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        port = st.status().port
        with connect(f"ws://127.0.0.1:{port}/ws", proxy=None) as ws:
            ws.recv()  # hello
            ws.send(json.dumps({"type": "auth", "pin": "1234", "client_name": "Pixel"}))
            assert json.loads(ws.recv())["type"] == "auth_ok"
            assert wait_for(lambda: st.status().client == "127.0.0.1")
            assert st.status().tone == "ok"
        assert wait_for(lambda: st.status().client is None)
    finally:
        st.stop()


def test_display_change_is_shown_and_answered_on_the_pc() -> None:
    from websockets.sync.client import connect

    st = ServerThread(local_cfg(auth_enabled=False, dry_run=True), LoggingMockInputController(), cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        assert st.status().trial is None and st.status().display_note is None
        st.answer_display_change(True)  # nothing to answer
        with connect(f"ws://127.0.0.1:{st.status().port}/ws", proxy=None) as ws:
            def result() -> str:
                while (msg := json.loads(ws.recv(5)))["type"] != "displays":
                    pass
                return msg["result"]

            for keep, outcome in ((False, "reverted"), (True, "confirmed")):
                ws.send(json.dumps({"type": "set_display_config", "action": "only", "id": "mock-tv"}))
                assert result() == "pending"
                assert st.needs_time()
                trial = st.status().trial
                assert trial is not None and 10 < trial.seconds <= 15
                assert [(d.name, d.primary) for d in trial.displays] == [("TCL TV", True)]
                st.answer_display_change(keep)
                assert result() == outcome  # the phone is told what the PC answered
                assert wait_for(lambda: st.status().trial is None)
        st.recheck_displays()
    finally:
        st.stop()


def test_display_profiles_are_read_and_tried_from_the_window(tmp_path: Path) -> None:
    cfg = local_cfg(dry_run=True, config_path=tmp_path / "config.json")
    st = ServerThread(cfg, LoggingMockInputController(), cli.run)
    actions = SettingsActions(cfg, tmp_path / "config.json", st, None)
    assert actions.display_setup(DisplaySetupGetMessage("a")) is None  # not running yet
    assert actions.try_displays(SetDisplayConfigMessage("profile", "all")) is None
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        asked = actions.display_setup(DisplaySetupGetMessage("a"))
        assert asked is not None
        setup = asked.result(5)
        assert setup.available and [p.id for p in setup.profiles] == ["all"]
        asked = actions.display_setup(DisplayProfileSaveMessage("b", setup.revision, "Desktop"))
        assert asked is not None and asked.result(5).result == "ok"
        assert [p.name for p in cfgmod.load_config(tmp_path / "config.json").display_profiles] == ["Desktop"]

        tried = actions.try_displays(SetDisplayConfigMessage("only", "mock-tv"))
        assert tried is not None and tried.result(5) == "pending"
        assert wait_for(lambda: st.status().trial is not None)
        st.answer_display_change(False)
        assert wait_for(lambda: st.status().trial is None)
    finally:
        st.stop()
    assert actions.display_setup(DisplaySetupGetMessage("c")) is None


def test_server_thread_port_in_use_is_reported_not_raised() -> None:
    blocker = socket.socket()
    blocker.bind(("127.0.0.1", 0))
    blocker.listen(1)
    try:
        port = blocker.getsockname()[1]
        st = ServerThread(local_cfg(ws_port=port), LoggingMockInputController(), cli.run)
        st.start()
        assert wait_for(lambda: st.status().state == "error")
        assert "already in use" in (st.status().error or "")
        assert st.status().tone == "bad"
        st.stop()
    finally:
        blocker.close()


def test_server_thread_restart_applies_new_settings() -> None:
    cfg = local_cfg()
    st = ServerThread(cfg, LoggingMockInputController(), cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        first = st.server
        cfg.auth_enabled = False
        st.restart()
        assert wait_for(lambda: st.status().state == "running" and st.server is not first)
        assert st.server is not None and st.server.auth_required is False
    finally:
        st.stop()


def test_server_thread_counts_two_phones() -> None:
    from websockets.sync.client import connect

    st = ServerThread(local_cfg(two_phones_enabled=True), LoggingMockInputController(), cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        url = f"ws://127.0.0.1:{st.status().port}/ws"
        with connect(url, proxy=None) as one, connect(url, proxy=None) as two:
            for ws, share_id in ((one, "phone-one"), (two, "phone-two")):
                ws.recv()  # hello
                ws.send(json.dumps({"type": "auth", "pin": "1234", "share_id": share_id}))
                assert "turns" in json.loads(ws.recv())
            assert st.status().phones == 2 and st.status().headline == "2 phones connected"
        assert wait_for(lambda: st.status().phones == 0 and st.status().client is None)
    finally:
        st.stop()


def test_server_thread_stop_right_after_start_does_not_hang() -> None:
    st = ServerThread(local_cfg(), LoggingMockInputController(), cli.run)
    st.start()
    st.stop()
    assert st.status().state == "stopped"  # never stuck in "starting"
    assert not wait_for(lambda: st._thread is not None and st._thread.is_alive(), 0.2)


def unresponsive_phone(port: int) -> socket.socket:
    """A phone that is connected but never answers again (asleep, out of range)."""
    s = socket.create_connection(("127.0.0.1", port))
    s.sendall(b"GET /ws HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
              b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")
    return s


def test_restart_with_unresponsive_phone_comes_back(caplog: pytest.LogCaptureFixture) -> None:
    st = ServerThread(local_cfg(auth_enabled=False), LoggingMockInputController(), cli.run)
    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        first = st.server
        with unresponsive_phone(st.status().port or 0):
            assert wait_for(lambda: st.status().client is not None)
            restart = threading.Thread(target=st.restart)
            start = time.monotonic()
            restart.start()
            while restart.is_alive():
                st.status()  # the window polls meanwhile: must never raise
            assert wait_for(lambda: st.status().state == "running" and st.server is not first)
            assert time.monotonic() - start < 5
    finally:
        st.stop()


def test_restart_waits_for_a_slow_old_server(monkeypatch: pytest.MonkeyPatch) -> None:
    import asyncio

    monkeypatch.setattr(desktop, "STOP_TIMEOUT_S", 0.05)
    runs: list[int] = []

    async def slow_runner(cfg, backend, *, stop, on_ready):  # type: ignore[no-untyped-def]
        runs.append(1)
        await stop.wait()
        await asyncio.sleep(0.3)

    st = ServerThread(local_cfg(), LoggingMockInputController(), slow_runner)
    monkeypatch.setattr(st, "stop", lambda: ServerThread.stop(st, 0.05))
    st.start()
    assert wait_for(lambda: len(runs) == 1)
    st.restart()
    assert wait_for(lambda: len(runs) == 2)
    ServerThread.stop(st, 5)


def test_busy_discovery_port_does_not_stop_the_server() -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as blocker:
        blocker.bind(("127.0.0.1", 0))
        st = ServerThread(local_cfg(discovery_port=blocker.getsockname()[1]),
                          LoggingMockInputController(), cli.run)
        st.start()
        try:
            assert wait_for(lambda: st.status().state == "running")
            assert st.status().discovery is False
            assert json.loads(http_get(f"http://127.0.0.1:{st.status().port}/health"))["status"] == "ok"
        finally:
            st.stop()


def test_failed_start_is_retried() -> None:
    with socket.socket() as blocker:
        blocker.bind(("127.0.0.1", 0))
        blocker.listen(1)
        st = ServerThread(local_cfg(ws_port=blocker.getsockname()[1]),
                          LoggingMockInputController(), cli.run)
        st.start()
        assert wait_for(lambda: st.status().state == "error")
        st.retry_if_failed(100.0)
        st.retry_if_failed(104.9)
        assert st.status().state == "error"  # 5 s are not over yet
        st.retry_if_failed(105.0)
        assert wait_for(lambda: st.status().state == "error")  # still busy
    assert wait_for(lambda: st._thread is not None and not st._thread.is_alive())
    try:
        st.retry_if_failed(105.3)
        st.retry_if_failed(115.2)
        assert st.status().state == "error"  # the second wait is longer
        st.retry_if_failed(115.3)
        assert wait_for(lambda: st.status().state == "running")
        st.retry_if_failed(116.0)
        assert st._retries == 0
    finally:
        st.stop()


def test_wrong_pins_are_remembered_across_a_restart(monkeypatch: pytest.MonkeyPatch,
                                                    tmp_path: Path) -> None:
    from websockets.sync.client import connect

    from pcremote.auth_throttle import AuthThrottle

    monkeypatch.setattr(cli, "AUTH_THROTTLE", AuthThrottle())
    cfg = local_cfg()
    st = ServerThread(cfg, LoggingMockInputController(), cli.run)

    def try_pin(pin: str) -> dict[str, object]:
        with connect(f"ws://127.0.0.1:{st.status().port}/ws", proxy=None) as ws:
            ws.recv()
            ws.send(json.dumps({"type": "auth", "pin": pin}))
            return json.loads(ws.recv())

    st.start()
    try:
        assert wait_for(lambda: st.status().state == "running")
        for _ in range(3):
            assert try_pin("0000")["message"] == "Wrong PIN"
        st.restart()
        assert wait_for(lambda: st.status().state == "running")
        assert "Try again in" in str(try_pin("1234")["message"])  # right, but too early
        actions = SettingsActions(cfg, tmp_path / "config.json", st)
        pin = actions.regenerate_pin()  # a new PIN starts from zero
        assert wait_for(lambda: try_pin(pin)["type"] == "auth_ok")
    finally:
        st.stop()


def test_describe_os_error_port_in_use() -> None:
    import errno

    msg = desktop.describe_os_error(OSError(errno.EADDRINUSE, "in use"), ServerConfig())
    assert "9876" in msg and "already in use" in msg
    assert "boom" in desktop.describe_os_error(OSError("boom"), ServerConfig())


# -- SettingsActions ----------------------------------------------------------------


class FakeServerThread:
    def __init__(self) -> None:
        self.calls: list[str] = []

    def pin_changed(self) -> None:
        self.calls.append("pin")

    def settings_changed(self) -> None:
        self.calls.append("settings")

    def cancel_timer(self, timer_id: str, revision: int) -> None:
        self.calls.append(f"cancel {timer_id} {revision}")


def make_actions(tmp_path: Path, autostart: Autostart | None = None):
    path = tmp_path / "config.json"
    path.write_text(json.dumps({"pin": "1111", "ws_port": 9876, "custom": "kept"}), "utf-8")
    cfg = cfgmod.load_config(path)
    cfg.ws_port = 5555  # a CLI override: must never be written back
    fake = FakeServerThread()
    return cfg, path, fake, SettingsActions(cfg, path, fake, autostart)  # type: ignore[arg-type]


def test_regenerate_pin_is_live_and_saved_without_cli_overrides(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)
    pin = actions.regenerate_pin()
    assert cfg.pin == pin and len(pin) == 4 and pin.isdigit()
    saved = json.loads(path.read_text("utf-8"))
    assert saved == {"pin": pin, "ws_port": 9876, "custom": "kept"}
    assert fake.calls == ["pin"]


def test_focus_and_pin_switches_save_and_apply(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)
    actions.set_clipboard_enabled(True)
    assert cfg.clipboard_enabled and json.loads(path.read_text("utf-8"))["clipboard_enabled"]
    actions.set_focus_detection(False)
    assert cfg.focus_detection_enabled is False
    actions.set_pin_required(False)
    assert fake.calls == ["settings"] * 3
    assert cfg.auth_enabled is False
    saved = json.loads(path.read_text("utf-8"))
    assert saved["keyboard_popup_mode"] == "disabled" and saved["auth_enabled"] is False
    assert saved["ws_port"] == 9876


def test_remote_access_settings_save_and_apply(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)
    actions.set_remote_enabled(True)
    actions.set_remote_phone("100.84.0.17", "100.84.0.10")
    actions.set_remote_clipboard(True)
    actions.set_remote_rename(True)
    assert fake.calls == ["settings"] * 4
    saved = json.loads(path.read_text("utf-8"))
    names = ("remote_enabled", "remote_phone", "remote_address", "remote_clipboard_enabled",
             "remote_rename_enabled")
    assert [saved[n] for n in names] == [getattr(cfg, n) for n in names] == [
        True, "100.84.0.17", "100.84.0.10", True, True]
    for phone, address in (("192.168.1.5", "100.84.0.10"), ("100.84.0.17", ""), ("", "100.84.0.10"),
                           ("100.84.0.10", "100.84.0.10"), ("phone", "100.84.0.10")):
        with pytest.raises(ValueError):
            actions.set_remote_phone(phone, address)
    assert json.loads(path.read_text("utf-8")) == saved and cfg.remote_phone == "100.84.0.17"
    actions.set_remote_phone("", "")
    assert cfg.remote_phone == cfg.remote_address == ""


def test_split_addresses() -> None:
    assert desktop.split_addresses(["192.168.1.2", "100.84.0.10", "10.0.0.3"]) == (
        ["192.168.1.2", "10.0.0.3"], ["100.84.0.10"])


def test_autostart_switch_without_windows_raises(tmp_path: Path) -> None:
    *_, actions = make_actions(tmp_path)
    with pytest.raises(OSError):
        actions.set_autostart(True)


def test_autostart_switch_uses_run_key(tmp_path: Path) -> None:
    key = FakeRunKey()
    *_, actions = make_actions(tmp_path, Autostart(key, command='"C:\\PcRemote.exe" --minimized'))
    actions.set_autostart(True)
    assert key.values[VALUE_NAME] == '"C:\\PcRemote.exe" --minimized'
    actions.set_autostart(False)
    assert VALUE_NAME not in key.values


# -- config helpers ---------------------------------------------------------------


def test_update_config_file_validates_before_writing(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    path.write_text('{"pin": "1234"}', "utf-8")
    with pytest.raises(ConfigError):
        cfgmod.update_config_file(path, {"pin": "12"})
    assert json.loads(path.read_text("utf-8")) == {"pin": "1234"}
    new = tmp_path / "sub" / "new.json"
    cfgmod.update_config_file(new, {"auth_enabled": False})
    assert json.loads(new.read_text("utf-8")) == {"auth_enabled": False}


def test_gui_flags_parse() -> None:
    p = cfgmod.build_arg_parser()
    assert p.parse_args([]).gui is None
    assert p.parse_args(["--gui"]).gui is True
    assert p.parse_args(["--no-gui"]).gui is False
    assert p.parse_args(["--minimized"]).minimized is True
    with pytest.raises(SystemExit):
        p.parse_args(["--gui", "--no-gui"])


def test_resolve_config_path(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("APPDATA", str(tmp_path / "appdata"))
    assert cfgmod.resolve_config_path() == tmp_path / "appdata" / "PcRemote" / "config.json"
    (tmp_path / "config.json").write_text("{}", "utf-8")
    assert cfgmod.resolve_config_path() == tmp_path / "config.json"
    assert cfgmod.resolve_config_path(tmp_path / "x.json") == tmp_path / "x.json"


# -- main(): window vs console ----------------------------------------------------


@pytest.fixture
def isolated(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):  # type: ignore[no-untyped-def]
    import logging

    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("APPDATA", str(tmp_path / "appdata"))
    yield tmp_path
    root = logging.getLogger()
    for h in list(root.handlers):  # main() may have added pcremote.log: release the file
        if isinstance(h, logging.FileHandler):
            root.removeHandler(h)
            h.close()


def test_main_default_gui_runs_window(isolated: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui

    calls: list[dict[str, object]] = []

    def fake_run_gui(cfg, backend, config_path, *, runner, start_hidden=False):  # type: ignore[no-untyped-def]
        calls.append(dict(path=config_path, runner=runner, hidden=start_hidden, dry=cfg.dry_run))
        return 0

    monkeypatch.setattr(gui, "run_gui", fake_run_gui)
    assert cli.main(["--dry-run", "--minimized"], default_gui=True) == 0
    assert calls and calls[0]["runner"] is cli.run and calls[0]["hidden"] is True
    assert calls[0]["path"] == isolated / "appdata" / "PcRemote" / "config.json"
    assert (isolated / "appdata" / "PcRemote" / "pcremote.log").is_file()


def test_main_no_gui_stays_console(isolated: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui

    monkeypatch.setattr(gui, "run_gui", lambda *a, **k: pytest.fail("window opened"))
    ran: list[bool] = []

    async def fake_run(cfg, backend, **_kw):  # type: ignore[no-untyped-def]
        ran.append(True)

    monkeypatch.setattr(cli, "run", fake_run)
    assert cli.main(["--dry-run", "--no-gui"], default_gui=True) == 0
    assert cli.main(["--dry-run"]) == 0  # python -m pcremote: console by default
    assert ran == [True, True]


def test_main_config_error_in_gui_mode_shows_box(isolated: Path,
                                                monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui

    shown: list[str] = []
    monkeypatch.setattr(gui, "show_error_box", shown.append)
    (isolated / "config.json").write_text('{"pin": "1"}', "utf-8")
    assert cli.main([], default_gui=True) == 2
    assert shown and "pin" in shown[0]


def test_damaged_config_is_kept_and_replaced_in_gui_mode(isolated: Path,
                                                         monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui

    shown: list[str] = []
    pins: list[str] = []
    monkeypatch.setattr(gui, "show_error_box", shown.append)
    monkeypatch.setattr(gui, "run_gui", lambda cfg, *a, **k: pins.append(cfg.pin) or 0)
    path = isolated / "config.json"
    path.write_text('{"pin": "12', "utf-8")
    assert cli.main(["--dry-run", "--no-gui"], default_gui=True) == 2  # console: only an error
    assert path.read_text("utf-8") == '{"pin": "12' and not shown
    assert cli.main(["--dry-run"], default_gui=True) == 0
    assert (isolated / "config.json.broken").read_text("utf-8") == '{"pin": "12'
    assert len(shown) == 1 and "config.json.broken" in shown[0]
    assert json.loads(path.read_text("utf-8"))["pin"] == pins[0]


# -- single instance ------------------------------------------------------------------


def test_single_instance_second_launch_activates_first() -> None:
    port = free_port()
    activated = threading.Event()
    first = SingleInstance(activated.set, port)
    assert first.acquire()
    try:
        second = SingleInstance(lambda: None, port)
        assert not second.acquire()
        assert notify_running_instance(port) is True
        assert activated.wait(2)
    finally:
        first.close()
    again = SingleInstance(lambda: None, port)  # released on close
    assert again.acquire()
    again.close()


def test_notify_without_instance_or_with_foreign_listener() -> None:
    port = free_port()
    assert notify_running_instance(port) is False
    foreign = socket.socket()
    foreign.bind(("127.0.0.1", port))
    foreign.listen(1)

    def answer_garbage() -> None:
        conn, _ = foreign.accept()
        with conn:
            conn.recv(64)
            conn.sendall(b"HTTP/1.0 400 Bad\r\n")

    t = threading.Thread(target=answer_garbage, daemon=True)
    t.start()
    try:
        assert notify_running_instance(port) is False
    finally:
        t.join(2)
        foreign.close()


def test_single_instance_ignores_wrong_request() -> None:
    port = free_port()
    activated = threading.Event()
    lock = SingleInstance(activated.set, port)
    assert lock.acquire()
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=2) as c:
            c.sendall(b"GET / HTTP/1.0\n")
            assert c.recv(64) == b""
        assert not activated.wait(0.3)
    finally:
        lock.close()


# -- autostart -----------------------------------------------------------------------


class FakeRunKey:
    def __init__(self) -> None:
        self.values: dict[str, str] = {}
        self.disabled: set[str] = set()  # switched off in Task Manager
        self.fail = False

    def get(self, name: str) -> str | None:
        if self.fail:
            raise OSError("denied")
        return self.values.get(name)

    def set(self, name: str, value: str) -> None:
        if self.fail:
            raise OSError("denied")
        self.values[name] = value

    def delete(self, name: str) -> None:
        self.values.pop(name, None)

    def approved(self, name: str) -> bool:
        return name not in self.disabled

    def clear_approval(self, name: str) -> None:
        self.disabled.discard(name)


def test_launch_command_frozen_exe() -> None:
    cmd = launch_command(r"C:\Program Files\PcRemote\PcRemote.exe", frozen=True)
    assert cmd == '"C:\\Program Files\\PcRemote\\PcRemote.exe" --minimized'


def test_launch_command_python_prefers_pythonw(tmp_path: Path) -> None:
    py = tmp_path / "python.exe"
    py.write_text("")
    assert launch_command(str(py), frozen=False).endswith("python.exe -m pcremote --gui --minimized")
    (tmp_path / "pythonw.exe").write_text("")
    cmd = launch_command(str(py), frozen=False)
    assert "pythonw.exe" in cmd and cmd.endswith("-m pcremote --gui --minimized")


def test_autostart_enable_disable_and_repair() -> None:
    key = FakeRunKey()
    auto = Autostart(key, command="new")
    assert not auto.is_enabled()
    auto.repair()
    assert key.values == {}  # repair never enables
    auto.set_enabled(True)
    assert auto.is_enabled() and key.values[VALUE_NAME] == "new"
    key.values[VALUE_NAME] = "old location"
    auto.repair()
    assert key.values[VALUE_NAME] == "new"
    auto.set_enabled(False)
    assert not auto.is_enabled()
    auto.set_enabled(False)  # idempotent


def test_autostart_registry_errors() -> None:
    key = FakeRunKey()
    key.fail = True
    auto = Autostart(key, command="x")
    assert auto.is_enabled() is False
    auto.repair()  # logged, not raised
    with pytest.raises(OSError):
        auto.set_enabled(True)


def test_autostart_supported_only_on_windows(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(autostart_mod.sys, "platform", "linux")
    assert autostart_mod.is_supported() is False
    monkeypatch.setattr(autostart_mod.sys, "platform", "win32")
    assert autostart_mod.is_supported() is True


# -- misc --------------------------------------------------------------------------


def test_local_ipv4_addresses_filters_and_orders(monkeypatch: pytest.MonkeyPatch) -> None:
    class FakeSock:
        def __enter__(self) -> FakeSock:
            return self

        def __exit__(self, *a: object) -> None:
            pass

        def connect(self, addr: object) -> None:
            pass

        def getsockname(self) -> tuple[str, int]:
            return ("192.168.1.23", 5000)

    infos = [(0, 0, 0, "", (ip, 0)) for ip in
             ("127.0.1.1", "169.254.3.4", "10.0.0.7", "192.168.1.23", "10.0.0.7")]
    monkeypatch.setattr(desktop.socket, "socket", lambda *a, **k: FakeSock())
    monkeypatch.setattr(desktop.socket, "getaddrinfo", lambda *a, **k: infos)
    assert local_ipv4_addresses("pc") == ["192.168.1.23", "10.0.0.7"]


def test_local_ipv4_addresses_offline(monkeypatch: pytest.MonkeyPatch) -> None:
    def boom(*a: object, **k: object) -> object:
        raise OSError("no network")

    monkeypatch.setattr(desktop.socket, "socket", boom)
    monkeypatch.setattr(desktop.socket, "getaddrinfo", boom)
    assert local_ipv4_addresses("pc") == []


def test_start_tray_without_pystray_returns_none(monkeypatch: pytest.MonkeyPatch) -> None:
    import sys

    monkeypatch.setitem(sys.modules, "pystray", None)  # import fails
    assert start_tray("pc", lambda: "1234", lambda: False, lambda: None,
                      on_open=lambda: None) is None


def test_app_icon_sizes() -> None:
    pytest.importorskip("PIL")
    from pcremote.app_icon import icon_png_base64, make_icon

    assert make_icon(32).size == (32, 32)
    assert make_icon(64).getpixel((0, 0))[3] == 0  # transparent corner
    assert make_icon(64, connected=True).getpixel((54, 54))[1] > 150  # green badge
    assert icon_png_base64(16)


def test_write_ico(tmp_path: Path) -> None:
    pytest.importorskip("PIL")
    from pcremote.app_icon import write_ico

    out = tmp_path / "PcRemote.ico"
    write_ico(out)
    assert out.read_bytes()[:4] == b"\x00\x00\x01\x00"


# -- run_gui without a window ------------------------------------------------------------


def test_run_gui_second_launch_hands_off_and_exits(tmp_path: Path) -> None:
    from pcremote import gui

    port = free_port()
    activated = threading.Event()
    first = SingleInstance(activated.set, port)
    assert first.acquire()
    try:
        async def never(*a: object, **k: object) -> None:
            pytest.fail("second instance must not start a server")

        code = gui.run_gui(local_cfg(), LoggingMockInputController(), tmp_path / "c.json",
                           runner=never, instance_port=port)
        assert code == 0 and activated.wait(2)
    finally:
        first.close()


def test_run_gui_without_window_toolkit_falls_back_to_tray(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    import sys

    from pcremote import gui

    monkeypatch.setitem(sys.modules, "customtkinter", None)
    seen: list[bool] = []

    async def runner(cfg: ServerConfig, backend: object, **_k: object) -> None:
        seen.append(cfg.tray)

    port = free_port()
    assert gui.run_gui(local_cfg(), LoggingMockInputController(), tmp_path / "c.json",
                       runner=runner, instance_port=port) == 0
    assert seen == [True]
    lock = SingleInstance(lambda: None, port)  # released afterwards
    assert lock.acquire()
    lock.close()


@pytest.mark.skipif(not autostart_mod.is_supported(), reason="real registry: Windows only")
def test_winreg_run_key_roundtrip() -> None:
    key = autostart_mod.WinRegRunKey()
    name = "PcRemoteTestValue"
    try:
        assert key.get(name) is None
        key.set(name, '"C:\\x\\PcRemote.exe" --minimized')
        assert key.get(name) == '"C:\\x\\PcRemote.exe" --minimized'
    finally:
        key.delete(name)
    assert key.get(name) is None
    key.delete(name)  # missing value: no error


def test_transfer_change_requires_new_pin_session(tmp_path: Path) -> None:
    from websockets.exceptions import ConnectionClosed
    from websockets.sync.client import connect

    cfg = local_cfg(dry_run=True)
    thread = ServerThread(cfg, LoggingMockInputController(), cli.run)
    path = tmp_path / "config.json"
    path.write_text('{"pin":"1234"}', encoding="utf-8")
    actions = SettingsActions(cfg, path, thread)

    def authenticate(ws):
        assert json.loads(ws.recv())["type"] == "hello"
        ws.send(json.dumps({"type": "auth", "pin": "1234", "client_name": "Test phone"}))
        reply = json.loads(ws.recv())
        assert reply["type"] == "auth_ok"
        return reply.get("clipboard_text", False)

    thread.start()
    try:
        assert wait_for(lambda: thread.status().state == "running")
        first = thread.server
        with connect(f"ws://127.0.0.1:{thread.status().port}/ws", proxy=None) as ws:
            assert not authenticate(ws)
            actions.set_clipboard_enabled(True)
            with pytest.raises(ConnectionClosed) as closed:
                ws.recv(timeout=5)
            assert closed.value.rcvd is not None and closed.value.rcvd.code == 1001
            assert thread.server is first  # no restart needed
        with connect(f"ws://127.0.0.1:{thread.status().port}/ws", proxy=None) as ws:
            assert authenticate(ws)
        assert json.loads(path.read_text("utf-8")) == {"pin": "1234", "clipboard_enabled": True}
    finally:
        thread.stop()


def test_startup_error_and_console_dispatch(isolated: Path, monkeypatch: pytest.MonkeyPatch,
                                            capsys: pytest.CaptureFixture[str]) -> None:
    from unittest.mock import Mock
    from pcremote import gui

    box, launch, log = Mock(), Mock(), Mock()
    monkeypatch.setattr(gui, "show_error_box", box)
    monkeypatch.setattr(gui, "run_gui", launch)
    monkeypatch.setattr(cli, "setup_logging", Mock())
    monkeypatch.setattr(cli, "log", log)
    backend = Mock(return_value=LoggingMockInputController())
    monkeypatch.setattr(cli, "build_input_backend", backend)
    calls = []

    async def console(cfg: ServerConfig, controller: object) -> None:
        calls.append((cfg.tray, cfg.dry_run, cfg.auth_enabled))
        raise KeyboardInterrupt

    monkeypatch.setattr(cli, "run", console)
    assert cli.main(["--dry-run", "--tray", "--no-pin"]) == 0
    assert calls == [(True, True, False)]
    log.warning.assert_called_once_with(cli.PIN_OFF_WARNING)
    assert cli.main(["--dry-run"]) == 0
    log.info.assert_any_call("PIN: %s", backend.call_args.args[0].pin)
    backend.side_effect = OSError("input unavailable")
    assert cli.main(["--gui"]) == 2
    box.assert_called_once_with("input unavailable")
    assert "input unavailable" in capsys.readouterr().err
    launch.assert_not_called()


@pytest.mark.parametrize(("args", "owned", "expected"), [
    (["--help"], True, 0), (["--no-gui", "--bad-option"], True, 2),
    (["--no-gui", "--bad-option"], False, 2), ([], False, 1),
])
def test_packaged_dispatch(monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str],
                           args: list[str], owned: bool, expected: int) -> None:
    import runpy
    import sys
    from unittest.mock import Mock
    from pcremote import __version__, gui

    box, pause = Mock(), Mock()
    monkeypatch.setattr(gui, "show_error_box", box)
    monkeypatch.setattr(sys, "argv", ["PcRemote.exe", *args])
    launcher = runpy.run_path(str(Path(__file__).parents[1] / "packaging" / "pcremote_exe.py"))
    launch = launcher["launch"]
    ensure = Mock(return_value=owned)
    launch.__globals__.update(_ensure_console=ensure, _pause=pause)
    if not args:
        launch.__globals__["main"] = Mock(side_effect=RuntimeError("failed startup"))
    assert launch() == expected
    output = capsys.readouterr()
    assert pause.call_count == int(owned and expected != 0)
    if args:
        ensure.assert_called_once_with()
        assert __version__ in output.out and "Ctrl+C" in output.out
        assert "usage:" in (output.err if expected else output.out).lower()
        box.assert_not_called()
    else:
        ensure.assert_not_called()
        box.assert_called_once()
        assert "failed startup" in box.call_args.args[0] and "failed startup" in output.err


def test_startup_error_uses_hidden_parent(monkeypatch: pytest.MonkeyPatch) -> None:
    import sys
    from types import SimpleNamespace
    from unittest.mock import Mock, call
    from pcremote import gui

    parent = Mock()
    toolkit = SimpleNamespace(Tk=Mock(return_value=parent), messagebox=Mock())
    monkeypatch.setitem(sys.modules, "tkinter", toolkit)
    gui.show_error_box("bad configuration")
    toolkit.Tk.assert_called_once_with()
    assert parent.method_calls == [call.withdraw(), call.destroy()]
    toolkit.messagebox.showerror.assert_called_once_with("PcRemote", "bad configuration", parent=parent)


def test_timer_switch_and_cancel(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)
    actions.set_timer_enabled(True)
    assert cfg.timer_enabled and json.loads(path.read_text("utf-8"))["timer_enabled"] is True
    actions.cancel_timer("a", 4)
    assert fake.calls == ["settings", "cancel a 4"]


def test_two_phones_switch(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)
    actions.set_two_phones_enabled(True)
    assert cfg.two_phones_enabled and json.loads(path.read_text("utf-8"))["two_phones_enabled"] is True
    assert fake.calls == ["settings"]


def test_window_list_switches(tmp_path: Path) -> None:
    cfg, path, fake, actions = make_actions(tmp_path)

    def saved() -> tuple[bool, bool, bool]:
        """The list, acting on its windows, their titles."""
        data = json.loads(path.read_text("utf-8"))
        now = cfg.window_list_enabled, cfg.window_actions_enabled, cfg.window_titles_enabled
        assert now == (data["window_list_enabled"], data.get("window_actions_enabled", False),
                       data.get("window_titles_enabled", False))
        return now

    actions.set_window_list_enabled(True)
    assert saved() == (True, False, False)  # the other two are other questions
    actions.set_window_actions_enabled(True)
    assert saved() == (True, True, False)
    actions.set_window_titles_enabled(True)
    assert saved() == (True, True, True)
    actions.set_window_list_enabled(False)
    assert saved() == (False, False, False)
    actions.set_window_list_enabled(True)
    assert saved() == (True, False, False) and fake.calls == ["settings"] * 5


def test_every_way_a_timer_ends_has_its_words() -> None:
    from pcremote.protocol import TIMER_OUTCOMES, TimerInfo, TimerOutcome
    from pcremote.timer_text import _ENDED, ended

    assert set(_ENDED) | {"done"} == TIMER_OUTCOMES
    text, problem = ended(TimerOutcome("hibernate", "done", 1_800_000_000_000))
    assert not problem and text.endswith("the PC hibernated.")
    text, problem = ended(TimerOutcome("shutdown", "blocked", 10**30))  # a record someone edited
    assert problem and text.startswith("Last timer (Shut down, earlier)")
    status = desktop.timer_status(TimerInfo("a", 1, "running", "sleep", 60, 59_001))
    assert status is not None and status.seconds_left == 60 and status.urgent
    assert desktop.timer_status(None) is None


def test_timer_through_the_server_thread(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    st = ServerThread(local_cfg(timer_enabled=True, dry_run=True, config_path=path),
                      LoggingMockInputController(), cli.run)
    st.start()
    try:
        wait_for(lambda: st.status().state == "running")
        assert st.server is not None and st._loop is not None
        asyncio.run_coroutine_threadsafe(st.server.timer.set("sleep", 1800), st._loop).result(5)
        timer = st.status().timer
        assert timer is not None and timer.seconds_left == 1800 and not timer.urgent
        st.cancel_timer(timer.id, timer.revision + 1)  # not the one that is running
        st.cancel_timer(timer.id, timer.revision)
        wait_for(lambda: st.status().timer is None)
        last = st.status().timer_last
        assert last is not None and last.result == "canceled"
        asyncio.run_coroutine_threadsafe(st.server.timer.set("sleep", 1800), st._loop).result(5)
    finally:
        st.stop()
    assert json.loads(path.read_text("utf-8"))["sleep_timer"]["last"]["result"] == "interrupted"
