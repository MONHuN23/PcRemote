"""Contextual sliders, with no live monitor or audio writes."""
from __future__ import annotations

import json
from contextlib import contextmanager
from typing import Any, Iterator

import pytest

from pcremote import win32_audio as audio
from pcremote.media import DemoMediaProvider, MediaController, friendly_app_name
from pcremote.protocol import (
    MediaSession, MediaSessionMessage, MediaStateMessage, ProtocolError, SetAppVolumeMessage,
    SetBrightnessMessage, parse_client_message, parse_server_message, serialize_client_message,
    serialize_server_message,
)
from pcremote.win32_brightness import brightness, forget_ranges


@pytest.mark.parametrize("command,field", [
    (SetBrightnessMessage("desk", 0), "brightness"),
    (SetAppVolumeMessage("chrome.exe#2", 100), "app_volume"),
])
def test_levels(command: Any, field: str) -> None:
    raw = serialize_client_message(command)
    assert parse_client_message(raw) == command
    for bad in (-1, 101, 2.5, True, None, "20"):
        with pytest.raises(ProtocolError):
            parse_client_message(json.dumps({**json.loads(raw), field: bad}))


def test_panel_range_and_handle_cleanup() -> None:
    class Panel:
        closed = 0
        level = 30

        def GetNumberOfPhysicalMonitorsFromHMONITOR(self, handle: Any, count: Any) -> bool:
            count._obj.value = 1
            return True

        def GetPhysicalMonitorsFromHMONITOR(self, *args: Any) -> bool:
            return True

        def GetMonitorBrightness(self, handle: Any, lo: Any, now: Any, hi: Any) -> bool:
            lo._obj.value, now._obj.value, hi._obj.value = 10, self.level, 90
            return self.level != 0

        def SetMonitorBrightness(self, handle: Any, level: Any) -> bool:
            self.level = level.value
            return True

        def DestroyPhysicalMonitors(self, *args: Any) -> None:
            self.closed += 1

    panel = Panel()
    assert brightness(1, api=panel) == 25
    assert brightness(1, 75, api=panel) == 75
    assert panel.level == 70
    panel.level = 0
    forget_ranges()
    assert brightness(1, 50, api=panel) is None
    assert panel.closed == 3


@pytest.mark.parametrize("identity,exe", [
    ("BraveHTML.UserData.Default#2", "brave.exe"),
    ("Google.Chrome.Default", "chrome.exe"),
    (r"C:\Tools\MyPlayer.EXE#3", "myplayer.exe"),
    ("SpotifyAB.SpotifyMusic_x!Spotify", "spotify.exe"),
    ("UnknownPackage_x!App", None),
])
def test_audio_identity(identity: str, exe: str | None) -> None:
    assert audio.audio_executable(MediaSession(identity, friendly_app_name(identity))) == exe


def test_exact_package_identity(monkeypatch: pytest.MonkeyPatch) -> None:
    class Package:
        def app_id(self, pid: int) -> str:
            return "publisher_x!player"

    monkeypatch.setattr(audio, "_window_api", Package)
    assert audio._matches(1, "publisher_x!player", None)
    assert not audio._matches(1, "other_x!player", "player.exe")


def test_all_active_browser_processes(monkeypatch: pytest.MonkeyPatch) -> None:
    names = ["chrome.exe", "brave.exe", "chrome.exe", "chrome.exe"]
    levels = [20, 45, 80, 95]
    muted = [0, 0, 0, 0]
    scans = 0

    @contextmanager
    def interface(parent: Any, slot: int, *args: Any) -> Iterator[Any]:
        yield args[0].value if slot == 4 and parent == "sessions" else (
            "sessions" if slot == 5 else parent
        )

    def call(obj: Any, slot: int, *args: Any) -> None:
        nonlocal scans
        if obj == "sessions":
            scans += 1
            args[0].contents.value = len(names)
        elif slot == 14:
            args[0].contents.value = obj + 1
        elif slot == 6:
            args[0].contents.value = muted[obj]
        elif slot == 5:
            muted[obj] = args[0].value
        elif slot == 4:
            args[0].contents.value = levels[obj] / 100
        elif len(args) == 2:
            levels[obj] = round(args[0].value * 100)
        else:
            args[0].contents.value = int(obj != 3)

    monkeypatch.setattr(audio, "_interface", interface)
    monkeypatch.setattr(audio, "_call", call)
    monkeypatch.setattr(audio, "_window_api", lambda: type("Lookup", (), {
        "executable": staticmethod(lambda pid: names[pid - 1]),
    }))
    target = MediaSession("chrome.exe#2", "Chrome")
    assert audio.app_levels(target) == (80, False)
    assert scans == 1
    assert audio.app_volume(target) == 80
    assert audio.app_volume(target, 10) == 10
    assert levels == [10, 45, 10, 95]
    # One muted process: the others are still heard, and their level counts.
    levels[0], muted[0] = 90, 1
    assert audio.app_levels(target) == (10, False)
    assert audio.app_volume(target) == 10
    assert audio.app_muted(target) is False
    # Muting the app covers its active processes only, and its level stays readable.
    assert audio.app_muted(target, True) is True
    assert muted == [1, 0, 1, 0]
    assert audio.app_levels(target) == (90, True)
    assert audio.app_muted(target) is True
    assert audio.app_volume(target) == 90
    assert audio.app_muted(target, False) is False
    assert muted == [0, 0, 0, 0]
    assert audio.app_muted(MediaSession("vlc.exe", "VLC")) is None
    assert audio.app_levels(MediaSession("vlc.exe", "VLC")) == (None, None)


def test_missing_level_still_reports_mute(monkeypatch: pytest.MonkeyPatch) -> None:
    def call(obj: Any, slot: int, *args: Any) -> None:
        if slot == 4:
            raise OSError("level unavailable")
        args[0].contents.value = 1

    monkeypatch.setattr(audio, "_call", call)
    monkeypatch.setattr(audio, "_on_app", lambda session, use: [use(None)])
    assert audio.app_levels(MediaSession("vlc.exe", "VLC")) == (None, True)


def test_system_mute(monkeypatch: pytest.MonkeyPatch) -> None:
    @contextmanager
    def interface(parent: Any, slot: int, *args: Any) -> Iterator[Any]:
        yield {(None, 0): "devices", ("devices", 4): "device", ("device", 3): "endpoint"}[parent, slot]

    def call(obj: Any, slot: int, *args: Any) -> None:
        assert (obj, slot) == ("endpoint", 15)
        args[0].contents.value = 1

    monkeypatch.setattr(audio, "_interface", interface)
    monkeypatch.setattr(audio, "_call", call)
    assert audio.system_muted() is True

    def no_output(*_args: Any) -> None:
        raise OSError("no audio device")

    monkeypatch.setattr(audio, "_call", no_output)
    assert audio.system_muted() is None


def test_mute_fields_on_the_wire() -> None:
    command = SetAppVolumeMessage("chrome.exe", 40, muted=True)
    raw = serialize_client_message(command)
    assert json.loads(raw)["muted"] is True
    assert parse_client_message(raw) == command
    assert "muted" not in serialize_client_message(SetAppVolumeMessage("chrome.exe", 40))
    with pytest.raises(ProtocolError):
        parse_client_message(json.dumps({**json.loads(raw), "muted": 1}))

    session = MediaSession("chrome.exe", "Chrome", app_volume=40, app_muted=True)
    state = MediaStateMessage(True, (session,), "chrome.exe", system_muted=False)
    assert parse_server_message(serialize_server_message(state)) == state
    bare = serialize_server_message(MediaStateMessage(True, (MediaSession("chrome.exe", "Chrome"),)))
    assert "muted" not in bare


async def test_demo_volume_requires_exact_session() -> None:
    controller = MediaController(DemoMediaProvider)
    try:
        await controller.set_app_volume("pcremote.demo", 0)
        await controller.set_app_volume("gone", 99)
        reply = await controller.handle(MediaSessionMessage("query"))
        assert reply and reply.sessions[0].app_volume == 0
        assert reply.sessions[0].app_muted is False and reply.system_muted is False
        await controller.set_app_volume("pcremote.demo", 30, muted=True)
        await controller.set_app_volume("pcremote.demo", 35)  # a level alone keeps the mute
        reply = await controller.handle(MediaSessionMessage("query"))
        assert reply and (reply.sessions[0].app_volume, reply.sessions[0].app_muted) == (35, True)
    finally:
        controller.close()
