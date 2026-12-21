"""Window smoke test: only where customtkinter and a display exist (CI runs it under xvfb)."""
from __future__ import annotations

from typing import Any

import pytest

from pcremote.config import ServerConfig
from pcremote.desktop import ServerStatus

ctk = pytest.importorskip("customtkinter")


class FakeAutostart:
    def __init__(self) -> None:
        self.on = False

    def is_enabled(self) -> bool:
        return self.on


class FakeActions:
    def __init__(self, cfg: ServerConfig) -> None:
        self.cfg = cfg
        self.autostart = FakeAutostart()
        self.calls: list[tuple[str, Any]] = []

    def regenerate_pin(self) -> str:
        self.cfg.pin = "9999"
        self.calls.append(("pin", None))
        return "9999"

    def set_pin_required(self, enabled: bool) -> None:
        self.cfg.auth_enabled = enabled
        self.calls.append(("auth", enabled))

    def set_clipboard_enabled(self, enabled: bool) -> None:
        self.cfg.clipboard_enabled = enabled

    def set_focus_detection(self, enabled: bool) -> None:
        self.calls.append(("focus", enabled))

    def set_autostart(self, enabled: bool) -> None:
        raise OSError("registry says no")


@pytest.fixture
def root() -> Any:
    try:
        r = ctk.CTk()
    except Exception as exc:  # no display
        pytest.skip(f"no display: {exc}")
    r.withdraw()
    items: list[str] = []
    r.clipboard_clear = items.clear
    r.clipboard_append = items.append
    r.clipboard_get = lambda: items[-1]
    yield r
    r.destroy()


def test_window_renders_states_and_actions(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    errors: list[str] = []
    monkeypatch.setattr(gui_window.messagebox, "showerror", lambda *a, **k: errors.append(a[1]))
    cfg = ServerConfig(pin="1234", dry_run=True)
    actions = FakeActions(cfg)
    hidden: list[bool] = []
    win = gui_window.PcRemoteWindow(root, cfg, actions, on_hide=lambda: hidden.append(True),
                                    on_quit=lambda: None)  # type: ignore[arg-type]
    assert win.pin.cget("text") == "1 2 3 4"
    for status in (ServerStatus("starting"), ServerStatus("running", 9876),
                   ServerStatus("running", 9876, client="192.168.1.50"),
                   ServerStatus("error", error="Port 9876 is already in use.")):
        win.show_status(status)
        root.update_idletasks()
        assert win.headline.cget("text") == status.headline
    assert "192.168.1.50" not in win.subline.cget("text")  # error line now

    win._new_pin()
    assert win.pin.cget("text") == "9 9 9 9"
    win._copy_pin()
    assert root.clipboard_get() == "9999"

    win.sw_clipboard.toggle()
    assert cfg.clipboard_enabled

    def fail(enabled: bool) -> None:
        raise OSError("no write")

    monkeypatch.setattr(actions, "set_clipboard_enabled", fail)
    win.sw_clipboard.toggle()
    assert errors and win.sw_clipboard.get() == 1
    errors.clear()
    win.sw_pin.toggle()
    assert win.sw_clipboard.cget("state") == "disabled"   # Require PIN off
    assert ("auth", False) in actions.calls and win.pin.cget("text") == "Off"
    win.sw_start.toggle()  # registry refuses: switch flips back, error shown
    assert errors and win.sw_start.get() == 0
