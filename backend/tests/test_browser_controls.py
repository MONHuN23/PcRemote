from __future__ import annotations

from unittest.mock import Mock

import pytest

from pcremote.browser_controls import KEYS, shortcut, snapshot
from pcremote.protocol import (
    BROWSER_ACTIONS, BrowserActionMessage, MediaSessionMessage, MediaStateMessage,
    ProtocolError, parse_client_message, parse_server_message, serialize_client_message, serialize_server_message,
)
from pcremote.sessions import Session
from pcremote.turns import is_action


def test_protocol_and_turns() -> None:
    query = MediaSessionMessage("query", browser=True)
    state = MediaStateMessage(False, browser_ref="0123456789abcdef")
    assert parse_client_message(serialize_client_message(query)) == query
    assert parse_server_message(serialize_server_message(state)) == state
    assert set(KEYS) == BROWSER_ACTIONS
    for action in KEYS:
        msg = BrowserActionMessage(action, "0123456789abcdef")
        assert parse_client_message(serialize_client_message(msg)) == msg and is_action(msg)
    for bad in (BrowserActionMessage("close_window", "a" * 16), BrowserActionMessage("back", "X")):
        with pytest.raises(ProtocolError):
            parse_client_message(serialize_client_message(bad))


async def test_lost_foreground_during_probe_refuses_shortcut() -> None:
    phone = Session(Mock(), Mock())
    ref = snapshot(phone, (1, 2, 3, 4))
    send = Mock()
    assert await shortcut(phone, BrowserActionMessage("back", ref), lambda: True, send,
                          Mock(side_effect=OSError("window closed")))
    send.assert_not_called()


async def test_close_rechecks_after_lookup_and_expires() -> None:
    phone = Session(Mock(), Mock())
    send = Mock()
    first = (1, 2, 3, 4)
    ref = snapshot(phone, first)
    msg = BrowserActionMessage("close_tab", ref)
    assert ref == snapshot(phone, first)
    assert await shortcut(phone, msg, lambda: True, send, lambda: first, lambda _: False)
    assert await shortcut(phone, msg, lambda: True, send, Mock(side_effect=[first, (1, 2, 3, 5)]), lambda _: True)
    assert await shortcut(phone, msg, Mock(side_effect=[True, False]), send, lambda: first, lambda _: True)
    send.assert_not_called()
    assert await shortcut(phone, msg, lambda: True, send, lambda: first, lambda _: True) is None
    assert await shortcut(phone, msg, lambda: True, send, lambda: first, lambda _: True)
    send.assert_called_once_with("w", ["ctrl"])
    old = snapshot(phone, first)
    phone.browser_until = 0
    assert await shortcut(phone, BrowserActionMessage("back", old), lambda: True, send, lambda: first)
    assert snapshot(phone, first) != old
