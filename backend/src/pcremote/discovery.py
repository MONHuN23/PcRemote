"""UDP LAN discovery: reply to ``discover`` probes with a unicast ``announce``."""
from __future__ import annotations

import asyncio
import json
import logging
import time
from collections.abc import Callable
from typing import Any

from .net_policy import is_local_peer
from .protocol import PROTOCOL_VERSION

log = logging.getLogger("pcremote.discovery")

APP_NAME = "pcremote"
MAX_PROBE_BYTES = 512
MAX_REPLIES_PER_S = 50
MAX_REPLIES_PER_S_AND_IP = 5  # the app sends a few probes per scan


class DiscoveryProtocol(asyncio.DatagramProtocol):
    """``auth_required`` is asked for every reply: the switch in the window can change it."""

    def __init__(self, ws_port: int, auth_required: Callable[[], bool], hostname: str,
                 clock: Callable[[], float] = time.monotonic) -> None:
        self.ws_port = ws_port
        self.auth_required = auth_required
        self.hostname = hostname
        self._clock = clock
        self._second = clock()  # start of the current one-second window
        self._replies: dict[str, int] = {}  # sent in this window, per address
        self.transport: asyncio.DatagramTransport | None = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def build_announce(self) -> bytes:
        return json.dumps({
            "type": "announce", "app": APP_NAME, "version": PROTOCOL_VERSION,
            "hostname": self.hostname, "ws_port": self.ws_port,
            "auth_required": self.auth_required(),
        }).encode("utf-8")

    @staticmethod
    def is_probe(data: bytes) -> bool:
        if len(data) > MAX_PROBE_BYTES:
            return False
        try:
            msg: Any = json.loads(data.decode("utf-8"))
        except (UnicodeDecodeError, ValueError, RecursionError):
            return False
        return isinstance(msg, dict) and msg.get("type") == "discover" and msg.get("app") == APP_NAME

    def _may_reply(self, ip: str) -> bool:
        now = self._clock()
        if now - self._second >= 1.0:
            self._second = now
            self._replies.clear()
        if (self._replies.get(ip, 0) >= MAX_REPLIES_PER_S_AND_IP
                or sum(self._replies.values()) >= MAX_REPLIES_PER_S):
            return False
        self._replies[ip] = self._replies.get(ip, 0) + 1
        return True

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        # Home network only: a phone on the remote route has the PC's address already.
        if self.transport is None or not is_local_peer(addr[0]) or not self.is_probe(data):
            return
        if not self._may_reply(addr[0]):
            return
        try:
            self.transport.sendto(self.build_announce(), addr)
        except OSError as exc:  # e.g. unreachable sender; never kill the listener
            log.debug("announce to %s failed: %s", addr, exc)

    def error_received(self, exc: Exception) -> None:
        log.debug("UDP error: %s", exc)


async def start_discovery_server(
    host: str, port: int, ws_port: int, auth_required: Callable[[], bool], hostname: str,
) -> asyncio.DatagramTransport:
    loop = asyncio.get_running_loop()
    transport, _ = await loop.create_datagram_endpoint(
        lambda: DiscoveryProtocol(ws_port, auth_required, hostname),
        local_addr=(host, port),
    )
    log.info("UDP discovery listening on %s:%d", host, transport.get_extra_info("sockname")[1])
    return transport  # type: ignore[return-value]
