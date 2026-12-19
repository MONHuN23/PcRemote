"""UDP LAN discovery: reply to ``discover`` probes with a unicast ``announce``."""
from __future__ import annotations

import asyncio
import json
import logging
from typing import Any

from .protocol import PROTOCOL_VERSION

log = logging.getLogger("pcremote.discovery")

APP_NAME = "pcremote"
MAX_PROBE_BYTES = 512


class DiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, ws_port: int, auth_required: bool, hostname: str) -> None:
        self.ws_port = ws_port
        self.auth_required = auth_required
        self.hostname = hostname
        self.transport: asyncio.DatagramTransport | None = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def build_announce(self) -> bytes:
        return json.dumps({
            "type": "announce", "app": APP_NAME, "version": PROTOCOL_VERSION,
            "hostname": self.hostname, "ws_port": self.ws_port,
            "auth_required": self.auth_required,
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

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        if self.transport is None or not self.is_probe(data):
            return
        try:
            self.transport.sendto(self.build_announce(), addr)
        except OSError as exc:  # e.g. unreachable sender; never kill the listener
            log.debug("announce to %s failed: %s", addr, exc)

    def error_received(self, exc: Exception) -> None:
        log.debug("UDP error: %s", exc)


async def start_discovery_server(
    host: str, port: int, ws_port: int, auth_required: bool, hostname: str,
) -> asyncio.DatagramTransport:
    loop = asyncio.get_running_loop()
    transport, _ = await loop.create_datagram_endpoint(
        lambda: DiscoveryProtocol(ws_port, auth_required, hostname),
        local_addr=(host, port),
    )
    log.info("UDP discovery listening on %s:%d", host, transport.get_extra_info("sockname")[1])
    return transport  # type: ignore[return-value]
