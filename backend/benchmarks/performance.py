"""Read-only probes. Run with backend/src on PYTHONPATH. No server, input or settings writes."""
from __future__ import annotations

import argparse
import asyncio
import ctypes
import statistics
import threading
import time
from contextlib import contextmanager
from typing import Any, Iterator
from unittest.mock import patch

from pcremote.config import ServerConfig
from pcremote.display_backend import MockDisplayController, display_rect
from pcremote.input_backend import LoggingMockInputController
from pcremote.media import MediaController
from pcremote.protocol import DisplayInfo, MediaSession
from pcremote.server import PcRemoteServer
from pcremote.win32_media import WinRtMediaProvider


def report(label: str, times: list[float], scans: int) -> None:
    print(f"{label}: {scans} scans, median {statistics.median(times):.3f} ms, "
          f"runs (ms) {[round(t, 3) for t in times]}")


class SlowDisplays(MockDisplayController):
    """Fixed driver delay makes contention observable without touching a monitor."""

    def __init__(self) -> None:
        super().__init__()
        self.lock = threading.Lock()

    def list_displays(self, *, refresh_brightness: bool = True) -> list[DisplayInfo]:
        assert not refresh_brightness
        time.sleep(0.025)
        with self.lock:
            return super().list_displays(refresh_brightness=False)


async def displays() -> None:
    times = []
    scans = 0
    for run in range(8):
        desk = SlowDisplays()
        server = PcRemoteServer(ServerConfig(auth_enabled=False), LoggingMockInputController(), displays=desk)
        target = desk.displays[0]
        item = MediaSession("probe.exe", "Probe", status="playing", monitor_rect=display_rect(target))
        try:
            start = time.perf_counter()
            replies = await asyncio.gather(*(server._with_display_names((item,)) for _ in range(8)))
            elapsed = (time.perf_counter() - start) * 1000
            assert all(reply[0].display_id == target.id for reply in replies)
            if run:
                times.append(elapsed)
                scans += desk.calls
        finally:
            await server.stop()
    report("8 concurrent cold label requests, 25 ms fake driver", times, scans)


class ProbePlayer(WinRtMediaProvider):
    """One synthetic player, no WinRT metadata, real Core Audio reads only."""

    def __init__(self) -> None:
        self.player = MediaSession("pcremote-probe.exe", "Probe", status="playing")

    def sessions(self) -> list[MediaSession]:
        return [self.player]


def mixer() -> None:
    from pcremote import win32_audio as audio

    original = audio._interface
    scans = 0

    @contextmanager
    def counted(parent: Any, slot: int, *args: Any) -> Iterator[Any]:
        nonlocal scans
        with original(parent, slot, *args) as obj:
            if slot == 5:  # IAudioSessionManager2.GetSessionEnumerator
                scans += 1
            yield obj

    ole = ctypes.OleDLL("ole32")
    ole.CoUninitialize.restype = None
    ole.CoInitializeEx(None, 0)
    try:
        controller = MediaController(None)
        player = ProbePlayer()
        times = []
        with patch.object(audio, "_interface", counted):
            for run in range(8):
                start = time.perf_counter()
                for _ in range(30):
                    state = controller._snapshot(player, None, None)
                    assert state.system_muted is not None, "No readable multimedia endpoint"
                if not scans:
                    raise RuntimeError("Core Audio unavailable")
                if run:
                    times.append((time.perf_counter() - start) * 1000 / 30)
                else:
                    scans = 0
        report("Windows mixer snapshot, 30 reads per batch", times, scans)
    finally:
        ole.CoUninitialize()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mixer", action="store_true", help="also read the Windows multimedia endpoint")
    args = parser.parse_args()
    asyncio.run(displays())
    if args.mixer:
        mixer()
