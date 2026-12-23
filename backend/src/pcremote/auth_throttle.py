"""Limits wrong PIN attempts, per address and in total. Event-loop thread only, no I/O."""
from __future__ import annotations

import time
from collections.abc import Callable
from dataclasses import dataclass

PEER_FREE = 3  # wrong PINs per address before it has to wait
PEER_BASE_S = 30.0
TOTAL_FREE = 20  # wrong PINs from all addresses that never logged in, together
TOTAL_BASE_S = 60.0
MAX_WAIT_S = 900.0
MAX_PEERS = 256
MAX_TRUSTED = 64
FORGET_AFTER_S = 24 * 3600.0


@dataclass
class _Entry:
    failures: int = 0
    blocked_until: float = 0.0
    last: float = 0.0

    def fail(self, now: float, free: int, base: float) -> None:
        if now - self.last > FORGET_AFTER_S:
            self.failures = 0
        self.failures += 1
        self.last = now
        if self.failures >= free:  # doubles with every further failure
            self.blocked_until = now + min(MAX_WAIT_S, base * 2 ** min(self.failures - free, 10))


class AuthThrottle:
    """An address that has logged in before is exempt from the total limit, so a
    stranger's guessing can't lock the owner's phone out."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self.reset()

    def reset(self) -> None:
        """Forget everything (a new PIN was set)."""
        self._peers: dict[str, _Entry] = {}
        self._total = _Entry()
        self._trusted: dict[str, None] = {}  # used as an ordered set

    def retry_after(self, ip: str) -> float:
        """Seconds this address must still wait; 0 means it may try now."""
        peer = self._peers.get(ip)
        until = peer.blocked_until if peer is not None else 0.0
        if ip not in self._trusted:
            until = max(until, self._total.blocked_until)
        return max(0.0, until - self._clock())

    def failure(self, ip: str) -> None:
        now = self._clock()
        if ip not in self._peers and len(self._peers) >= MAX_PEERS:
            del self._peers[min(self._peers, key=lambda known: self._peers[known].last)]
        self._peers.setdefault(ip, _Entry(last=now)).fail(now, PEER_FREE, PEER_BASE_S)
        if ip not in self._trusted:
            self._total.fail(now, TOTAL_FREE, TOTAL_BASE_S)

    def success(self, ip: str) -> None:
        self._peers.pop(ip, None)
        self._trusted.pop(ip, None)
        self._trusted[ip] = None
        if len(self._trusted) > MAX_TRUSTED:
            del self._trusted[next(iter(self._trusted))]
