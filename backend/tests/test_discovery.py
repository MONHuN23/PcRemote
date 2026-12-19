"""UDP discovery tests (loopback, ephemeral ports)."""
from __future__ import annotations

import asyncio
import json
import time

import pytest

from pcremote.discovery import start_discovery_server

PROBE = {"type": "discover", "app": "pcremote", "version": 1}


class Client(asyncio.DatagramProtocol):
    def __init__(self) -> None:
        self.queue: asyncio.Queue[bytes] = asyncio.Queue()

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        self.queue.put_nowait(data)


async def _setup(auth: bool = True):
    t = await start_discovery_server("127.0.0.1", 0, 9876, auth, "TEST-PC")
    port = t.get_extra_info("sockname")[1]
    loop = asyncio.get_running_loop()
    c, proto = await loop.create_datagram_endpoint(Client, remote_addr=("127.0.0.1", port))
    return t, c, proto


@pytest.mark.asyncio
@pytest.mark.parametrize("auth", [True, False])
async def test_probe_gets_announce(auth: bool) -> None:
    t, c, proto = await _setup(auth)
    try:
        start = time.perf_counter()
        c.sendto(json.dumps(PROBE).encode())
        data = await asyncio.wait_for(proto.queue.get(), 1)
        assert time.perf_counter() - start < 0.05
        assert json.loads(data) == {
            "type": "announce", "app": "pcremote", "version": 1,
            "hostname": "TEST-PC", "ws_port": 9876, "auth_required": auth,
        }
    finally:
        c.close()
        t.close()


@pytest.mark.asyncio
async def test_garbage_ignored_and_listener_survives() -> None:
    t, c, proto = await _setup()
    try:
        for junk in [b"\xff\xfe\x00\x80", b"not json", b"[]", b"null", b"",
                     json.dumps({**PROBE, "app": "other"}).encode(),
                     json.dumps({**PROBE, "type": "announce"}).encode(),
                     b"[" * 100000, b"x" * 2000]:
            c.sendto(junk)
        await asyncio.sleep(0.1)
        assert proto.queue.empty()
        c.sendto(json.dumps(PROBE).encode())
        assert json.loads(await asyncio.wait_for(proto.queue.get(), 1))["type"] == "announce"
    finally:
        c.close()
        t.close()
