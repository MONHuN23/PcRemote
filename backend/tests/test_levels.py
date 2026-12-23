"""Contextual sliders, with no live monitor or audio writes."""
from __future__ import annotations

import json
from contextlib import contextmanager
from typing import Any, Iterator

import pytest

from pcremote import win32_audio as audio
from pcremote.media import DemoMediaProvider, MediaController, friendly_app_name
from pcremote.protocol import (
    MediaSession, MediaSessionMessage, ProtocolError, SetAppVolumeMessage, SetBrightnessMessage,
    parse_client_message, serialize_client_message,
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

    @contextmanager
    def interface(parent: Any, slot: int, *args: Any) -> Iterator[Any]:
        yield args[0].value if slot == 4 and parent == "sessions" else (
            "sessions" if slot == 5 else parent
        )

    def call(obj: Any, slot: int, *args: Any) -> None:
        if obj == "sessions":
            args[0].contents.value = len(names)
        elif slot == 14:
            args[0].contents.value = obj + 1
        elif slot == 6:
            args[0].contents.value = muted[obj]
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
    assert audio.app_volume(target) == 80
    assert audio.app_volume(target, 10) == 10
    assert levels == [10, 45, 10, 95]
    # Muting all active sessions for the app reports None so UI falls back cleanly.
    muted[0] = muted[2] = 1
    assert audio.app_volume(target) is None


async def test_demo_volume_requires_exact_session() -> None:
    controller = MediaController(DemoMediaProvider)
    try:
        await controller.set_app_volume("pcremote.demo", 0)
        await controller.set_app_volume("gone", 99)
        reply = await controller.handle(MediaSessionMessage("query"))
        assert reply and reply.sessions[0].app_volume == 0
    finally:
        controller.close()
