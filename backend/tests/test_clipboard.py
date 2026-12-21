"""Native ownership and bounds tests using only synthetic memory and mocked APIs."""
from __future__ import annotations

import ctypes
import logging
from unittest.mock import Mock

import pytest

from pcremote.__main__ import setup_logging
from pcremote.config import ConfigError, ServerConfig, config_from_dict
from pcremote.input_backend import LoggingMockInputController
from pcremote.win32_clipboard import WindowsClipboard, MAX_BYTES


def test_config_and_redaction(caplog: pytest.LogCaptureFixture) -> None:
    assert not config_from_dict({}).clipboard_enabled
    with pytest.raises(ConfigError):
        config_from_dict({"clipboard_enabled": "true"})
    logger = logging.getLogger("websockets")
    previous = logger.level
    try:
        with caplog.at_level(logging.DEBUG):
            setup_logging(ServerConfig(verbose=True))
            logging.getLogger("websockets.server").debug("syntheticmarker")
            LoggingMockInputController().send_text("syntheticmarker")
        assert "syntheticmarker" not in caplog.text
    finally:
        logger.setLevel(previous)


@pytest.mark.parametrize("success", [True, False])
def test_owner_and_memory(monkeypatch: pytest.MonkeyPatch, success: bool) -> None:
    u, k = Mock(), Mock()
    cb = WindowsClipboard()
    monkeypatch.setattr(cb, "_apis", lambda: (u, k))
    data = ctypes.create_string_buffer(32)
    k.GlobalLock.return_value = ctypes.addressof(data)
    u.SetClipboardData.return_value = success
    if success:
        cb.write("a\n🎬", lambda: True)
        k.GlobalFree.assert_not_called()
    else:
        with pytest.raises(OSError):
            cb.write("a\n🎬", lambda: True)
        k.GlobalFree.assert_called_once_with(k.GlobalAlloc.return_value)
    assert data.raw.startswith("a\r\n🎬\0".encode("utf-16-le"))
    u.OpenClipboard.assert_called_once_with(u.CreateWindowExW.return_value)
    u.DestroyWindow.assert_called_once_with(u.CreateWindowExW.return_value)
    k.GlobalUnlock.assert_called_once()
    u.CloseClipboard.assert_called_once()


def test_borrowed_handle_and_scan_bound(monkeypatch: pytest.MonkeyPatch) -> None:
    u, k = Mock(), Mock()
    cb = WindowsClipboard()
    monkeypatch.setattr(cb, "_apis", lambda: (u, k))
    data = ctypes.create_string_buffer(("🎬" * 4096 + "\0").encode("utf-16-le"))
    k.GlobalLock.return_value = ctypes.addressof(data)
    k.GlobalSize.return_value = MAX_BYTES
    assert cb.read(lambda: True) == "🎬" * 4096
    data[MAX_BYTES-2] = b"x"
    with pytest.raises(ValueError, match="too_large"):
        cb.read(lambda: True)
    k.GlobalFree.assert_not_called()
    assert k.GlobalUnlock.call_count == u.CloseClipboard.call_count == 2
