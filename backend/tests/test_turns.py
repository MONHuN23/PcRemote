"""Whose turn it is, with a fake clock and a fake timer (M9.8). The sockets are in test_two_phones.py."""
from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

import pytest

from pcremote.protocol import ProtocolError, parse_client_message
from pcremote.turns import IDLE_S, Turns, is_action


@dataclass(eq=False)
class Phone:
    known_turn: int = 0
    engaged: bool = False


class Timer:
    def __init__(self, at: float, call: Callable[[], None]) -> None:
        self.at, self.call, self.cancelled = at, call, False

    def cancel(self) -> None:
        self.cancelled = True


@dataclass
class Rig:
    now: float = 100.0
    timers: list[Timer] = field(default_factory=list)
    changes: list[Any] = field(default_factory=list)

    def __post_init__(self) -> None:
        self.turns: Turns[Phone] = Turns(
            lambda p: p.engaged, lambda: self.changes.append(self.turns.owner), clock=lambda: self.now,
            later=self._later)  # type: ignore[arg-type]

    def _later(self, delay: float, call: Callable[[], None]) -> Timer:
        self.timers.append(Timer(self.now + delay, call))
        return self.timers[-1]

    @property
    def waiting(self) -> list[Timer]:
        return [t for t in self.timers if not t.cancelled]

    def go(self, seconds: float) -> None:
        end = self.now + seconds
        while due := [t for t in self.waiting if t.at <= end + 1e-9]:
            first = min(due, key=lambda t: t.at)
            self.timers.remove(first)
            self.now = max(self.now, first.at)
            first.call()
        self.now = end


def test_the_first_action_wins_and_nothing_is_queued() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    turns = rig.turns
    assert [turns.view(p).state for p in (a, b)] == ["free", "free"]
    assert turns.claim(a) and not turns.claim(b)  # at the same moment: the one that came first
    assert [turns.view(p).state for p in (a, b)] == ["yours", "busy"] and turns.number == 1
    rig.go(IDLE_S + 0.1)
    assert turns.owner is None and rig.changes == [a, None]  # b's action was not kept for later


def test_the_pause_is_measured_from_the_last_action() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    rig.turns.claim(a)
    rig.go(1.4)
    assert rig.turns.claim(a)
    rig.go(1.4)
    rig.turns.acknowledge(b, 1)
    assert rig.turns.owner is a and not rig.turns.claim(b)
    rig.go(0.2)
    assert rig.turns.owner is None and rig.turns.claim(b)


def test_refused_actions_do_not_prolong_a_turn() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    rig.turns.claim(a)
    for _ in range(15):
        rig.go(0.1)
        rig.turns.claim(b)
    assert rig.turns.owner is None


def test_messages_from_before_the_other_phones_turn_are_stale() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    turns = rig.turns
    turns.claim(a)  # turn 1
    rig.go(2)
    assert not turns.claim(b)  # sent before b heard of turn 1
    turns.acknowledge(b, 1)
    assert turns.claim(b)  # turn 2
    rig.go(2)
    assert not turns.claim(a)  # it was on its way since before turn 2
    turns.acknowledge(a, 1)  # an old echo changes nothing
    assert not turns.claim(a)
    turns.acknowledge(a, 2)
    assert turns.claim(a) and turns.number == 3
    turns.acknowledge(a, 2)  # late echo during its own turn
    rig.go(2)
    assert turns.claim(a) and turns.number == 4  # the same phone goes on without losing a tap


def test_a_made_up_echo_is_worth_nothing() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    rig.turns.acknowledge(b, 999)
    rig.turns.claim(a)
    rig.go(2)
    assert b.known_turn == 0 and not rig.turns.claim(b)


def test_a_held_button_or_running_work_keeps_the_turn() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    a.engaged = True
    rig.turns.claim(a)
    rig.go(60)
    assert rig.turns.owner is a and len(rig.waiting) == 1
    a.engaged = False
    rig.turns.touch(a)
    rig.turns.touch(b)  # not its turn: nothing
    rig.go(IDLE_S - 0.1)
    assert rig.turns.owner is a
    rig.go(0.2)
    assert rig.turns.owner is None

    rig.turns.claim(a)
    a.engaged = True
    rig.go(5)
    a.engaged = False
    rig.turns.recheck()  # it fell silent: no new pause
    assert rig.turns.owner is None


def test_one_timer_however_many_actions() -> None:
    rig, a = Rig(), Phone()
    for _ in range(1200):  # 10 s at 120 Hz
        rig.turns.claim(a)
        rig.go(1 / 120)
        assert len(rig.waiting) == 1
    assert rig.changes == [a] and rig.turns.number == 1


def test_leaving() -> None:
    rig, a, b = Rig(), Phone(), Phone()
    rig.turns.claim(a)
    rig.turns.drop(b)
    assert rig.turns.owner is a and rig.changes == [a]
    rig.turns.drop(a)
    assert rig.turns.owner is None and rig.turns.last is None and not rig.waiting
    rig.turns.acknowledge(b, 1)
    assert rig.turns.claim(b)


@pytest.mark.parametrize(("raw", "action"), [
    ('{"type":"move","dx":1,"dy":0,"dt":8}', True), ('{"type":"move","dx":0,"dy":0,"dt":8}', False),
    ('{"type":"scroll","dx":0,"dy":0.1}', True), ('{"type":"scroll","dx":0,"dy":0}', False),
    ('{"type":"click","button":"left"}', True), ('{"type":"key","key":"a"}', True),
    ('{"type":"text","text":"a"}', True), ('{"type":"media","action":"volume_up"}', True),
    ('{"type":"mouse_button","button":"left","action":"up"}', True),
    ('{"type":"media_session","action":"query"}', False),
    ('{"type":"media_session","action":"list_tabs"}', False),
    ('{"type":"media_session","action":"play_pause"}', True),
    ('{"type":"clipboard_get","request_id":"a"}', True), ('{"type":"power","action":"lock"}', True),
    ('{"type":"set_brightness","id":"a","brightness":5}', True), ('{"type":"get_displays"}', False),
    ('{"type":"focus_display","id":"a"}', True), ('{"type":"rename_display","id":"a","name":"b"}', True),
    ('{"type":"set_display_config","action":"extend_all"}', True),
    ('{"type":"confirm_display_change","keep":true}', False), ('{"type":"ping","ts":1}', False),
    ('{"type":"config","sensitivity":1}', False), ('{"type":"cursor_watch","on":true}', False),
    ('{"type":"timer_get","request_id":"a"}', False),
    ('{"type":"timer_set","request_id":"a","action":"sleep","seconds":60}', True),
    ('{"type":"apps_get","request_id":"a"}', False), ('{"type":"app_launch","request_id":"a","id":"0123456789abcdef"}', True),
    ('{"type":"windows_get","request_id":"a"}', False),
    ('{"type":"window_move","request_id":"a","display_id":"b"}', True),
    ('{"type":"icon_get","request_id":"a","key":"ab"}', False),
    ('{"type":"window_list_get","request_id":"a"}', False),
    ('{"type":"display_setup_get","request_id":"a"}', False), ('{"type":"turn_ack","turn":1}', False),
])
def test_what_needs_the_turn(raw: str, action: bool) -> None:
    assert is_action(parse_client_message(raw)) is action


@pytest.mark.parametrize("raw", [
    '{"type":"turn_ack"}', '{"type":"turn_ack","turn":-1}', '{"type":"turn_ack","turn":"1"}',
    '{"type":"turn_ack","turn":true}', '{"type":"auth","pin":"1","share_id":"short"}',
    '{"type":"auth","pin":"1","share_id":"with space in it"}', '{"type":"auth","pin":"1","share_id":7}',
])
def test_bad_fields_are_refused(raw: str) -> None:
    with pytest.raises(ProtocolError) as caught:
        parse_client_message(raw)
    assert caught.value.code == "INVALID_PAYLOAD"
