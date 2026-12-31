"""PIN attempt limits (fake clock) and the local-network check."""
from __future__ import annotations

import pytest

from pcremote import auth_throttle as at
from pcremote.auth_throttle import AuthThrottle
from pcremote.net_policy import is_local_peer


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


@pytest.fixture
def clock() -> Clock:
    return Clock()


def test_address_waits_after_three_failures_and_longer_each_time(clock: Clock) -> None:
    t = AuthThrottle(clock)
    for _ in range(2):
        t.failure("a")
    assert t.retry_after("a") == 0
    t.failure("a")
    assert t.retry_after("a") == 30 and t.retry_after("b") == 0
    clock.now += 30
    assert t.retry_after("a") == 0
    t.failure("a")
    assert t.retry_after("a") == 60
    for _ in range(20):
        t.failure("a")
    assert t.retry_after("a") == at.MAX_WAIT_S


def test_success_and_a_quiet_day_clear_an_address(clock: Clock) -> None:
    t = AuthThrottle(clock)
    for _ in range(2):
        t.failure("a")
    t.success("a")
    t.failure("a")
    assert t.retry_after("a") == 0
    t.failure("a")
    clock.now += at.FORGET_AFTER_S + 1
    t.failure("a")
    assert t.retry_after("a") == 0


def test_total_limit_spans_addresses_but_spares_known_phones(clock: Clock) -> None:
    t = AuthThrottle(clock)
    t.success("phone")
    for i in range(at.TOTAL_FREE):
        assert t.retry_after(f"new-{i}") == 0
        t.failure(f"new-{i}")
    assert t.retry_after("another") == 60
    assert t.retry_after("phone") == 0
    t.failure("phone")  # a known phone's typo doesn't count against everyone
    assert t.retry_after("another") == 60
    t.reset()
    assert t.retry_after("another") == 0


def test_tables_stay_bounded(clock: Clock) -> None:
    t = AuthThrottle(clock)
    for i in range(at.MAX_PEERS + 50):
        clock.now += 1
        t.failure(f"p{i}")
        t.success(f"t{i}")
    assert len(t._peers) == at.MAX_PEERS and "p0" not in t._peers
    assert len(t._trusted) == at.MAX_TRUSTED and "t0" not in t._trusted


@pytest.mark.parametrize("ip,local", [
    ("192.168.1.2", True), ("10.0.0.1", True), ("172.16.5.5", True), ("127.0.0.1", True),
    ("169.254.1.1", True), ("100.64.1.1", False), ("fd7a:115c:a1e0::1", False), ("::1", True), ("fe80::1%eth0", True),
    ("fd00::1", True), ("::ffff:192.168.1.2", True),
    ("8.8.8.8", False), ("2001:4860::1", False), ("::ffff:8.8.8.8", False), ("?", False), ("", False),
])
def test_is_local_peer(ip: str, local: bool) -> None:
    assert is_local_peer(ip) is local
