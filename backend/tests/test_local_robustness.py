"""Settings file, refused input, brightness, autostart approval and process exit (all faked)."""
from __future__ import annotations

import json
import logging
import runpy
import sys
import threading
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest

from pcremote import config as cfgmod
from pcremote import win32_brightness, win32_display, win32_dll
from pcremote.autostart import APPROVED_KEY, VALUE_NAME, Autostart, WinRegRunKey
from pcremote.win32_display import MonitorRecord, PathRecord, Win32DisplayProvider
from test_desktop import FakeRunKey
from test_win32_mapping import make, vk

# ---- settings file --------------------------------------------------------------------


@pytest.fixture
def folders(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> tuple[Path, Path]:
    start, appdata = tmp_path / "Downloads", tmp_path / "appdata"
    start.mkdir()
    monkeypatch.chdir(start)
    monkeypatch.setenv("APPDATA", str(appdata))
    return start / "config.json", appdata / "PcRemote" / "config.json"


def test_exe_ignores_a_config_in_its_start_folder(
    folders: tuple[Path, Path], monkeypatch: pytest.MonkeyPatch,
) -> None:
    local, user = folders
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    foreign = '{"auth_enabled": false, "theme": "dark"}'
    local.write_text(foreign)
    cfg = cfgmod.load_config()
    assert cfg.auth_enabled and cfg.config_path == user and user.is_file()
    assert local.read_text() == foreign
    assert cfgmod.load_config(local).auth_enabled is False  # --config still wins


def test_source_run_still_prefers_the_current_folder(folders: tuple[Path, Path]) -> None:
    local, _user = folders
    local.write_text('{"pin": "1234"}')
    assert cfgmod.load_config().config_path == local


def test_generated_pin_keeps_other_keys(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    path.write_text('{"ws_port": 9000, "theme": "dark"}')
    cfg = cfgmod.load_config(path)
    assert json.loads(path.read_text()) == {"ws_port": 9000, "theme": "dark", "pin": cfg.pin}


def test_byte_order_mark_is_accepted(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    path.write_bytes(b'\xef\xbb\xbf{"pin":"1234"}')
    assert cfgmod.load_config(path).pin == "1234"
    cfgmod.update_config_file(path, {"ws_port": 9000})
    assert json.loads(path.read_bytes()) == {"pin": "1234", "ws_port": 9000}


# ---- refused input ----------------------------------------------------------------------

CTRL_UP, ALT_UP = vk(0x11, up=True), vk(0x12, up=True)


def refuse_after_first_key(user32: Any) -> None:
    """The next batch gets one event through (a modifier press); everything later is refused."""
    normal = type(user32).SendInput

    def send(n: int, arr: Any, size: int) -> int:
        normal(user32, n, arr, size)
        user32.fail_send = True
        user32.SendInput = lambda *args: normal(user32, *args)
        return 1

    user32.SendInput = send


@pytest.mark.parametrize("next_input", [
    lambda c: c.send_key("a"), lambda c: c.send_text("a"), lambda c: c.media_action("play_pause"),
    lambda c: c.release_all()])
def test_refused_key_release_is_retried_until_it_works(next_input: Any) -> None:
    controller, user32 = make()
    refuse_after_first_key(user32)
    controller.send_key("t", ["ctrl"])
    user32.key_batches.clear()
    next_input(controller)  # still refused
    assert user32.key_batches[0] == [CTRL_UP]
    user32.fail_send = False
    user32.key_batches.clear()
    next_input(controller)
    assert user32.key_batches[0] == [CTRL_UP]
    user32.key_batches.clear()
    next_input(controller)
    assert [CTRL_UP] not in user32.key_batches


def test_two_refused_releases_are_both_kept() -> None:
    controller, user32 = make()
    refuse_after_first_key(user32)
    controller.send_key("t", ["ctrl"])
    controller._send_keys([])  # nothing new must not forget the old one
    assert controller._stuck_vks == [0x11]
    controller._release_keys([0x12])
    user32.fail_send = False
    user32.key_batches.clear()
    controller.release_all()
    assert user32.key_batches == [[ALT_UP, CTRL_UP]]


def test_blocked_moves_write_one_log_line(
    caplog: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch,
) -> None:
    from pcremote import win32_input

    now = [50.0]
    monkeypatch.setattr(win32_input, "time", SimpleNamespace(monotonic=lambda: now[0]))
    controller, user32 = make()
    user32.fail_send = True
    with caplog.at_level(logging.WARNING, logger="pcremote.win32"):
        for _ in range(100):
            controller.move_cursor_pixels(1, 1)
        assert len(caplog.records) == 1
        now[0] += win32_input.REFUSED_LOG_EVERY_S
        controller.move_cursor_pixels(1, 1)
    assert "refused 100 call(s)" in caplog.records[1].getMessage()


# ---- brightness -------------------------------------------------------------------------

class Panel:
    def __init__(self) -> None:
        self.reads = 0
        self.level = 30
        self.accept = True

    def GetNumberOfPhysicalMonitorsFromHMONITOR(self, _handle: Any, count: Any) -> bool:
        count._obj.value = 1
        return True

    def GetPhysicalMonitorsFromHMONITOR(self, *_args: Any) -> bool:
        return True

    def GetMonitorBrightness(self, _handle: Any, low: Any, now: Any, high: Any) -> bool:
        self.reads += 1
        low._obj.value, now._obj.value, high._obj.value = 10, self.level, 90
        return True

    def SetMonitorBrightness(self, _handle: Any, level: Any) -> bool:
        if self.accept:
            self.level = level.value
        return self.accept

    def DestroyPhysicalMonitors(self, *_args: Any) -> None:
        pass


def test_brightness_steps_read_the_monitor_once() -> None:
    win32_brightness.forget_ranges()
    panel = Panel()
    for value in range(0, 100, 10):
        assert win32_brightness.brightness(1, value, api=panel) == value
    assert panel.reads == 1 and panel.level == 82
    panel.accept = False
    assert win32_brightness.brightness(1, 50, api=panel) is None
    panel.accept = True
    assert win32_brightness.brightness(1, 50, api=panel) == 50
    assert panel.reads == 2
    win32_brightness.forget_ranges()


class Desk(Win32DisplayProvider):
    def monitors(self) -> list[MonitorRecord]:
        return [MonitorRecord("A", (0, 0, 100, 100), handle=1), MonitorRecord("B", (100, 0, 200, 100), handle=2)]

    def paths(self) -> list[PathRecord]:
        return [PathRecord(1, 1, "A", "Desk"), PathRecord(1, 2, "B", "TV")]


@pytest.fixture
def desk(monkeypatch: pytest.MonkeyPatch) -> Any:
    now = [0.0]
    state = SimpleNamespace(now=now, levels={1: 40, 2: None}, delay={2: 2.0}, asked=[], hook=None)

    def brightness(handle: int, value: int | None = None) -> int | None:
        state.asked.append((handle, value))
        now[0] += state.delay.get(handle, 0)
        if state.hook is not None:
            state.hook(handle, value)
        if value is not None:
            state.levels[handle] = value
        return state.levels[handle]

    monkeypatch.setattr(win32_display, "brightness", brightness)
    state.provider = Desk(user32=SimpleNamespace(), clock=lambda: now[0])
    return state


def test_monitor_that_fails_slowly_is_skipped_for_a_while(desk: Any) -> None:
    assert [d.brightness for d in desk.provider.list_displays()] == [40, None]
    desk.provider.list_displays()
    assert desk.asked == [(1, None), (2, None), (1, None)]
    desk.now[0] += win32_display.SLOW_RETRY_S
    desk.provider.list_displays()
    assert desk.asked[-1] == (2, None)
    desk.provider.set_brightness("1-2", 60)  # a working write ends the pause
    desk.provider.list_displays()
    assert desk.asked[-2:] == [(1, None), (2, None)]


def test_monitor_that_fails_quickly_is_asked_again(desk: Any) -> None:
    desk.delay.clear()
    desk.provider.list_displays()
    desk.provider.list_displays()
    assert desk.asked.count((2, None)) == 2


def test_plain_list_is_not_blocked_by_a_monitor_and_restores_nothing(desk: Any) -> None:
    desk.delay.clear()
    desk.provider.list_displays()
    entered, go = threading.Event(), threading.Event()

    def hook(_handle: int, value: int | None) -> None:
        if value == 80:
            entered.set()
            go.wait(5)

    desk.hook = hook
    writer = threading.Thread(target=desk.provider.set_brightness, args=("1-1", 80))
    writer.start()
    try:
        assert entered.wait(5)
        done: list[Any] = []
        reader = threading.Thread(
            target=lambda: done.append(desk.provider.list_displays(refresh_brightness=False)))
        reader.start()
        reader.join(5)
        assert done and done[0][0].brightness == 40  # the write isn't finished yet
    finally:
        go.set()
        writer.join(5)
    assert desk.provider.list_displays(refresh_brightness=False)[0].brightness == 80


def test_two_monitor_calls_never_overlap(desk: Any) -> None:
    active, peak = [0], [0]
    guard = threading.Lock()

    def hook(_handle: int, _value: int | None) -> None:
        with guard:
            active[0] += 1
            peak[0] = max(peak[0], active[0])
        threading.Event().wait(0.02)
        with guard:
            active[0] -= 1

    desk.hook = hook
    threads = [threading.Thread(target=desk.provider.list_displays),
               threading.Thread(target=desk.provider.set_brightness, args=("1-1", 80))]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(5)
    assert peak[0] == 1


# ---- start with Windows --------------------------------------------------------------------

def test_autostart_respects_task_manager() -> None:
    key = FakeRunKey()
    auto = Autostart(key, command="new")
    auto.set_enabled(True)
    key.disabled.add(VALUE_NAME)
    assert not auto.is_enabled()
    key.values[VALUE_NAME] = "old"
    auto.repair()
    assert key.values[VALUE_NAME] == "new" and not auto.is_enabled()  # still the user's choice
    auto.set_enabled(True)
    assert auto.is_enabled()


@pytest.mark.parametrize("value,approved", [
    (None, True), (b"\x02" + bytes(11), True), (b"\x03" + bytes(11), False), (b"", True), ("text", True)])
def test_startup_approved_value(value: Any, approved: bool, monkeypatch: pytest.MonkeyPatch) -> None:
    class Key:
        def __enter__(self) -> Key:
            return self

        def __exit__(self, *_exc: Any) -> None:
            pass

    def open_key(_root: int, path: str) -> Key:
        assert path == APPROVED_KEY
        return Key()

    def query(_key: Key, _name: str) -> tuple[Any, int]:
        if value is None:
            raise FileNotFoundError
        return value, 3

    monkeypatch.setitem(sys.modules, "winreg", SimpleNamespace(
        HKEY_CURRENT_USER=1, OpenKey=open_key, QueryValueEx=query))
    assert WinRegRunKey().approved("PcRemote") is approved


# ---- system DLLs + exit ----------------------------------------------------------------------

def test_system_dlls_come_from_system32(monkeypatch: pytest.MonkeyPatch) -> None:
    calls: list[tuple[str, dict[str, Any]]] = []
    monkeypatch.setattr(win32_dll.ctypes, "WinDLL", lambda name, **kw: calls.append((name, kw)), raising=False)
    win32_dll.system_dll("dxva2.dll", use_last_error=True)
    assert calls == [("dxva2.dll", {"winmode": 0x800, "use_last_error": True})]


@pytest.mark.skipif(sys.platform != "win32", reason="loads the real DLLs")
def test_real_system_dlls_load() -> None:
    for name in ("user32.dll", "kernel32.dll", "shcore.dll", "dxva2.dll"):
        assert win32_dll.system_dll(name)


def test_exe_ends_without_waiting_for_worker_threads(monkeypatch: pytest.MonkeyPatch) -> None:
    codes: list[int] = []
    monkeypatch.setattr("pcremote.__main__.main", lambda *_args, **_kw: 3)
    monkeypatch.setattr("os._exit", codes.append)
    monkeypatch.setattr("logging.shutdown", lambda: None)
    monkeypatch.setattr(sys, "argv", ["PcRemote.exe"])
    script = Path(__file__).parents[1] / "packaging" / "pcremote_exe.py"
    runpy.run_path(str(script), run_name="__main__")
    assert codes == [3]
