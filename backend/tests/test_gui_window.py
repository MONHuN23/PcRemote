"""Window smoke test: only where customtkinter and a display exist (CI runs it under xvfb)."""
from __future__ import annotations

import asyncio
from dataclasses import replace
import os
import sys
import time
from concurrent.futures import Future
from pathlib import Path
from typing import Any

import pytest

from pcremote.apps import SOUND_SETTINGS, AppEntry, approve
from pcremote.config import ServerConfig
from pcremote.desktop import DisplayTrial, ServerStatus
from pcremote.display_backend import MOCK_DISPLAYS, MockDisplayController
from pcremote.display_setup import DisplaySetup
from pcremote.display_switch import DisplayChangeGuard
from pcremote.installed_apps import Candidate
from pcremote.protocol import SetDisplayConfigMessage, TimerOutcome
from pcremote.timer_text import TimerStatus
from pcremote.win32_files import AnyFiles

ctk = pytest.importorskip("customtkinter")
tk = pytest.importorskip("tkinter")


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
        self.calls.append(("transfer", enabled))

    def set_focus_detection(self, enabled: bool) -> None:
        self.calls.append(("focus", enabled))

    def answer_display_change(self, keep: bool) -> None:
        self.calls.append(("display", keep))

    def set_timer_enabled(self, enabled: bool) -> None:
        self.cfg.timer_enabled = enabled
        self.calls.append(("timer", enabled))

    def set_two_phones_enabled(self, enabled: bool) -> None:
        self.cfg.two_phones_enabled = enabled
        self.calls.append(("phones", enabled))

    def set_window_list_enabled(self, enabled: bool) -> None:
        self.cfg.window_list_enabled = enabled
        self.cfg.window_titles_enabled &= enabled
        self.cfg.window_actions_enabled &= enabled
        self.calls.append(("windows", enabled))

    def set_window_actions_enabled(self, enabled: bool) -> None:
        self.cfg.window_actions_enabled = enabled
        self.calls.append(("actions", enabled))

    def set_window_titles_enabled(self, enabled: bool) -> None:
        self.cfg.window_titles_enabled = enabled
        self.calls.append(("titles", enabled))

    def cancel_timer(self, timer_id: str, revision: int) -> None:
        self.calls.append(("cancel", (timer_id, revision)))

    def set_remote_enabled(self, enabled: bool) -> None:
        self.cfg.remote_enabled = enabled
        self.calls.append(("remote", enabled))

    def set_remote_clipboard(self, enabled: bool) -> None:
        self.cfg.remote_clipboard_enabled = enabled

    def set_remote_rename(self, enabled: bool) -> None:
        self.cfg.remote_rename_enabled = enabled

    def set_remote_phone(self, phone: str, address: str) -> None:
        self.cfg.remote_phone, self.cfg.remote_address = phone, address
        self.calls.append(("phone", (phone, address)))

    def set_remote_launcher(self, enabled: bool) -> None:
        self.cfg.remote_launcher_enabled = enabled

    def set_launcher_enabled(self, enabled: bool) -> None:
        self.cfg.launcher_enabled = enabled
        self.calls.append(("launcher", enabled))

    def display_setup(self, msg: Any) -> Any:
        return None  # the server isn't up

    def try_displays(self, msg: Any) -> Any:
        return None

    files = AnyFiles()

    def suggested_apps(self) -> list[AppEntry]:
        return [AppEntry("draft", "VLC", r"C:\Programs\VLC\vlc.exe"),
                AppEntry("draft", "Sound settings", SOUND_SETTINGS)]

    def app_problems(self) -> dict[str, str]:
        return {}

    def save_app(self, draft: AppEntry, before: AppEntry | None = None) -> AppEntry:
        entry = approve(draft, self.files, before)
        self.cfg.apps = tuple(entry if app is before else app for app in self.cfg.apps)
        if before is None:
            self.cfg.apps += (entry,)
        return entry

    def remove_app(self, app_id: str) -> None:
        self.cfg.apps = tuple(app for app in self.cfg.apps if app.id != app_id)

    def move_app(self, app_id: str, step: int) -> None:
        self.calls.append(("move", (app_id, step)))
        apps = list(self.cfg.apps)
        place = next(i for i, app in enumerate(apps) if app.id == app_id)
        apps.insert(place + step, apps.pop(place))
        self.cfg.apps = tuple(apps)

    def set_autostart(self, enabled: bool) -> None:
        raise OSError("registry says no")


@pytest.fixture
def root(monkeypatch: pytest.MonkeyPatch) -> Any:
    from pcremote import gui_window

    monkeypatch.setattr(gui_window.socket, "gethostname", lambda: "Living-room PC")
    monkeypatch.setattr(gui_window.messagebox, "askyesno", lambda *a, **k: True)
    ctk.set_appearance_mode("dark")
    try:
        r = ctk.CTk()
    except Exception as exc:  # no display
        pytest.skip(f"no display: {exc}")
    r.withdraw()
    items: list[str] = []
    r.writes = []
    r.clipboard_clear = items.clear
    r.clipboard_append = lambda text: (items.append(text), r.writes.append(text))
    r.clipboard_get = lambda: items[-1]
    yield r
    if not getattr(r, "destroyed_by_test", False):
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


def window(root: Any, cfg: ServerConfig | None = None, auto: bool = True,
           icon: Any = None) -> Any:
    from pcremote import gui_window

    cfg = cfg or ServerConfig(pin="0123", dry_run=True)
    actions = FakeActions(cfg)
    if not auto:
        actions.autostart = None
    root.events = []
    win = gui_window.PcRemoteWindow(root, cfg, actions, lambda: root.events.append("hide"),
                                    lambda: root.events.append("quit"), icon)
    win.refresh_addresses(["192.0.2.10"])
    return win


@pytest.mark.parametrize("size", ["400x500", "480x780", "640x800", "900x720"])
def test_layout_and_status(root: Any, monkeypatch: pytest.MonkeyPatch, size: str) -> None:
    from pcremote import gui_window

    monkeypatch.setattr(gui_window.socket, "gethostname", lambda: "W" * 64)
    win = window(root)
    assert win.headline.cget("text") == ServerStatus("starting").headline
    root.geometry(size)
    root.deiconify()
    root.update()
    assert win.hostname.cget("text") == "W" * 64
    assert win.hostname.winfo_height() > win.f_body.metrics("linespace") * root._get_window_scaling()
    canvas = win.scroll._parent_canvas
    assert win.body.winfo_width() <= 601 * root._get_window_scaling()
    assert win.quit.winfo_rooty() + win.quit.winfo_height() <= root.winfo_rooty() + root.winfo_height()
    canvas.yview_moveto(.22)
    for status, detail in (
        (ServerStatus("starting"), "Starting the server…"),
        (ServerStatus("stopped"), "Waiting for the server to restart."),
        (ServerStatus("running", 9876), "Open PcRemote on your phone"),
        (ServerStatus("running", 9876, "192.0.2.25"), "Connected from 192.0.2.25. Input is simulated."),
        (ServerStatus("error", error="Port 5000 or 5001 is already in use."), "Close other copies"),
        (ServerStatus("error", error="Failure " + "X" * 150), "Check the error above"),
    ):
        win.show_status(status)
        root.update_idletasks()
        assert win.headline.cget("text") == status.headline
        assert win.subline.cget("text").startswith(detail)
        assert win.dot.cget("fg_color") == gui_window.TONES[status.tone]
        exp_bg, exp_border, exp_badge = gui_window.STATUS_SURFACES[status.tone]
        assert win.status_card.cget("fg_color") == exp_bg
        assert win.status_card.cget("border_color") == exp_border
        assert win.status_badge.cget("fg_color") == exp_badge
        offset = canvas.canvasy(0)
        win.show_status(status)
        root.update_idletasks()
        assert canvas.canvasy(0) == offset
        for widget in [*win._wrap, win.copy_addr, win.copy_pin, win.new_pin,
                       win.sw_clipboard, win.hide, win.quit]:
            if widget.winfo_ismapped():
                assert widget.winfo_x() >= 0
                assert widget.winfo_x() + widget.winfo_width() <= widget.master.winfo_width() + 1
                if widget in win._wrap:
                    assert widget._label.winfo_reqwidth() <= widget.winfo_width() + 1
    assert root.writes == []


def test_small_work_area_scrolls_footer(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    scale = root._get_window_scaling()
    monkeypatch.setattr(gui_window, "_work_area", lambda _: (0, 0, int(370*scale), int(440*scale)))
    win = window(root)
    root.deiconify()
    root.update()
    assert win.footer.master is win.scroll and win.header.master is win.scroll
    assert win.quit.grid_info()["row"] == 1
    win.scroll._parent_canvas.yview_moveto(1)
    root.update_idletasks()
    assert root.winfo_rooty() <= win.quit.winfo_rooty() < root.winfo_rooty() + root.winfo_height()


def test_endpoint_refresh_and_timers(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    ips: list[str] = []
    win = window(root)
    win.refresh_addresses(ips)
    assert "Port 9876" in win.more_ips.cget("text")
    win.copy_addr.invoke()
    assert win.address.cget("text") == "No network address"
    assert win.copy_addr.cget("state") == "disabled"
    ips.append("192.0.2.1")
    win.refresh_addresses(ips)
    assert not win.more_ips.winfo_manager()
    ips.extend(["192.0.2.2", "192.0.2.3"])
    for _ in range(2):
        win.refresh_addresses(ips)
        assert win.more_ips.cget("text") == "Other interfaces: 192.0.2.2, 192.0.2.3"
        ips.append("192.0.2.4")
    assert root.writes == []
    timers: dict[str, Any] = {}
    original_after, cancel = root.after, root.after_cancel

    def after(ms: int, callback: Any, *args: Any) -> Any:
        if ms != 1200:
            return original_after(ms, callback, *args)
        name = f"copy-{len(root.writes)}"
        timers[name] = callback
        return name

    monkeypatch.setattr(root, "after", after)
    monkeypatch.setattr(root, "after_cancel", lambda t: timers.pop(t) if t in timers else cancel(t))
    win.copy_addr.invoke()
    win.copy_pin.invoke()
    win.copy_addr.invoke()
    assert set(timers) == {"copy-2", "copy-3"}
    assert root.writes == ["192.0.2.1:9876", "0123", "192.0.2.1:9876"]
    timers.pop("copy-3")()
    assert win.copy_addr.cget("text") == "Copy"
    assert win.copy_pin.cget("text") == "Copied"
    win.new_pin.invoke()
    assert not timers and win.copy_pin.cget("text") == "Copy"
    win.copy_addr.invoke()
    win.show_status(ServerStatus("running", 1789))
    assert not timers and win.address.cget("text") == "192.0.2.1:1789"
    win.copy_addr.invoke()
    assert root.writes[-1] == "192.0.2.1:1789"
    win.copy_pin.invoke()
    root.destroy()
    root.destroyed_by_test = True
    assert not timers


def test_keyboard_and_fallback(root: Any) -> None:
    cfg = ServerConfig(pin="0123", auth_enabled=False, clipboard_enabled=True,
                       keyboard_popup_mode="manual")
    win = window(root, cfg, auto=False)
    assert win.sw_start.detail.cget("text") == "Unavailable on this system."
    assert win.sw_clipboard.get() == 0 and cfg.clipboard_enabled
    assert win.sw_focus.get() == 1 and cfg.keyboard_popup_mode == "manual"
    win.new_pin.invoke()
    win.copy_pin.invoke()
    assert win.actions.calls == [] and not root.writes
    root.geometry("400x500")
    root.deiconify()
    root.update()
    win.copy_addr._canvas.focus_force()
    root.update()
    for key, target in [("<Tab>", win.sw_focus), ("<Tab>", win.sw_pin),
                        ("<Shift-Tab>", win.sw_focus), ("<Tab>", win.sw_pin)]:
        root.focus_get().event_generate(key)
        root.update()
        assert root.focus_get() is target._canvas
        assert target.winfo_rooty() >= win.scroll._parent_canvas.winfo_rooty()
        assert target.winfo_rooty() + target.winfo_height() <= win.footer.winfo_rooty()
    root.focus_get().event_generate("<space>")
    assert win.sw_clipboard.get() == 1 and win.actions.calls == [("auth", True)]
    for target, key in [(win.copy_addr, "<Return>"), (win.copy_pin, "<space>"),
                        (win.hide, "<space>"), (win.quit, "<Return>")]:
        target._canvas.focus_force()
        root.update()
        target._canvas.event_generate(key)
    assert root.writes == ["192.0.2.10:9876", "0123"]
    assert root.events == ["hide", "quit"]
    win.set_tray_available(False)
    assert win.hide.cget("text") == "Minimize"
    assert "taskbar" in win.close_detail.cget("text")


@pytest.mark.parametrize(("attr", "method"), [
    ("sw_start", "set_autostart"), ("sw_focus", "set_focus_detection"),
    ("sw_pin", "set_pin_required"), ("sw_clipboard", "set_clipboard_enabled"),
])
def test_switch_activation_and_rollback(root: Any, monkeypatch: pytest.MonkeyPatch,
                                        attr: str, method: str) -> None:
    from pcremote import gui_window

    calls = []
    deny = False

    def apply(self: FakeActions, value: bool) -> None:
        if deny:
            raise OSError("permission denied")
        calls.append(value)

    monkeypatch.setattr(FakeActions, method, apply)
    win = window(root)
    root.deiconify()
    root.update()
    sw = getattr(win, attr)
    before = bool(sw.get())
    sw.title._label.event_generate("<Button-1>")
    sw._canvas.focus_force()
    root.update()
    sw._canvas.event_generate("<space>")
    assert calls == [not before, before]

    errors = []
    deny = True
    monkeypatch.setattr(gui_window.messagebox, "showerror",
                        lambda _, msg, parent: errors.append((parent, msg, sw.get())))
    sw.toggle()
    assert len(errors) == 1 and errors[0][0] is root and errors[0][2] == before
    assert "permission denied" in errors[0][1]
    assert root.focus_get() is sw._canvas
    assert win.sw_clipboard.cget("state") == "normal"
    win.show_status(ServerStatus("error", error="restart failed"))
    assert win.headline.cget("text") == "restart failed" and len(errors) == 1


def test_failed_copy_and_new_pin(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    win = window(root)
    errors = []
    monkeypatch.setattr(gui_window.messagebox, "showerror",
                        lambda _, msg, parent: errors.append((parent, msg)))

    def busy(*args: Any) -> None:
        raise tk.TclError("secret clipboard")

    def denied() -> None:
        raise ValueError("not saved")

    monkeypatch.setattr(root, "clipboard_append", busy)
    monkeypatch.setattr(win.actions, "regenerate_pin", denied)
    win.copy_addr.invoke()
    win.copy_pin.invoke()
    win.new_pin.invoke()
    assert win.pin.cget("text") == "0 1 2 3"
    assert errors == [(root, "Could not copy the address\nTry again when the clipboard is available."),
                      (root, "Could not copy the PIN\nTry again when the clipboard is available."),
                      (root, "Could not save the new PIN\nnot saved")]


def test_window_visual_structure_and_geometry(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    scale = root._get_window_scaling()
    monkeypatch.setattr(gui_window, "_work_area", lambda _: (0, 0, int(1280 * scale), int(1024 * scale)))
    win = window(root)
    root.deiconify()
    root.update()

    # Target initial geometry 480x800 and minsize 400x500
    assert win.header.master is root and win.footer.master is root
    assert win.scroll._parent_frame.master is root
    assert round(root.winfo_width() / scale) == 480
    assert round(root.winfo_height() / scale) == 800
    assert (root._min_width, root._min_height) == (400, 500)
    root.geometry("300x300")
    root.update()
    assert round(root.winfo_width() / scale) >= 400
    assert round(root.winfo_height() / scale) >= 500

    # Three distinct bordered cards inside scrollable body
    for card in (win.status_card, win.connection_card, win.settings_card):
        assert card.master is win.body
        assert card.cget("border_width") == 1
        assert card.cget("corner_radius") == 10

    # Side-by-side Copy and New PIN buttons at both 480x800 and min 400x500
    for geom in ("480x800", "400x500"):
        root.geometry(geom)
        root.update()
        assert win.copy_pin.grid_info()["row"] == win.new_pin.grid_info()["row"] == 0
        assert win.copy_pin.grid_info()["column"] == 0
        assert win.new_pin.grid_info()["column"] == 1
        assert win.hide.cget("fg_color") == gui_window.ACCENT
        assert win.quit.cget("fg_color") == "transparent"
        assert win.quit.cget("border_width") == 1
        assert win.quit.cget("border_color") == gui_window.QUIT_BORDER

    # Eyebrows, warning callout, and restart info note
    assert win.general_eyebrow.cget("text") == "GENERAL"
    assert win.security_eyebrow.cget("text") == "SECURITY & PRIVACY"
    assert win.transfer_warning.cget("fg_color") == gui_window.WARN_BG
    assert win.transfer_warning_label.cget("text_color") == gui_window.WARN_TEXT
    assert "unencrypted" in win.transfer_warning_label.cget("text").lower()
    assert "disconnect the phone" in win.restart_note_label.cget("text").lower()


def test_pin_off_preserves_clipboard_preference(root: Any) -> None:
    cfg = ServerConfig(pin="1234", auth_enabled=True, clipboard_enabled=True)
    win = window(root, cfg)
    assert win.sw_clipboard.get() == 1
    assert win.sw_clipboard.cget("state") == "normal"

    # Turning PIN off disables clipboard switch visually without erasing cfg preference
    win.sw_pin.toggle()
    assert not cfg.auth_enabled
    assert cfg.clipboard_enabled is True
    assert win.sw_clipboard.cget("state") == "disabled"
    assert win.sw_clipboard.get() == 0
    assert win.copy_pin.cget("state") == "disabled"
    assert win.new_pin.cget("state") == "disabled"

    # Turning PIN back on restores the retained preference
    win.sw_pin.toggle()
    assert cfg.auth_enabled is True
    assert cfg.clipboard_enabled is True
    assert win.sw_clipboard.cget("state") == "normal"
    assert win.sw_clipboard.get() == 1
    assert win.copy_pin.cget("state") == "normal"
    assert win.new_pin.cget("state") == "normal"


def test_pin_off_warns_and_asks_first(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    asked: list[Any] = []
    answer = False

    def ask(_title: str, message: str, **kw: Any) -> bool:
        asked.append((kw["parent"], message))
        return answer

    monkeypatch.setattr(gui_window.messagebox, "askyesno", ask)
    win = window(root)
    assert "disconnects the current phone" in win.pin_detail.cget("text")
    win.sw_pin.toggle()  # cancelled: nothing changes
    assert len(asked) == 1 and asked[0][0] is root and "control this PC" in asked[0][1]
    assert win.sw_pin.get() == 1 and win.cfg.auth_enabled and win.actions.calls == []
    answer = True
    win.sw_pin.toggle()
    assert not win.cfg.auth_enabled
    assert win.pin_detail.cget("text") == gui_window.PIN_OFF
    assert win.pin_detail.cget("text_color") == gui_window.WARNING
    win.sw_pin.toggle()  # turning it on needs no question
    assert len(asked) == 2 and win.cfg.auth_enabled
    assert win.pin_detail.cget("text_color") == gui_window.MUTED


def test_status_without_discovery_points_to_the_address(root: Any) -> None:
    win = window(root)
    win.show_status(ServerStatus("running", 9876, discovery=False))
    assert "Enter the address" in win.subline.cget("text")
    win.show_status(ServerStatus("running", 9876, client="192.0.2.5", discovery=False))
    assert "192.0.2.5" in win.subline.cget("text")


def test_make_ui_icon_all_names() -> None:
    pytest.importorskip("PIL")
    from pcremote.app_icon import UI_ICON_NAMES, make_ui_icon

    for name in UI_ICON_NAMES:
        img = make_ui_icon(name, "#5CA9FF", 16)
        assert img.mode == "RGBA"
        assert img.size == (16, 16)
        assert img.getbbox() is not None

    with pytest.raises(ValueError, match="Unknown UI icon"):
        make_ui_icon("does_not_exist", "#FFFFFF", 16)


if os.environ.get("PCREMOTE_CAPTURE_DIR") and sys.platform == "win32":
    def test_synthetic_captures(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
        """Opt-in evidence. Capture only the fake Tk window by HWND."""
        from PIL import ImageGrab
        from pcremote import gui_window
        from pcremote.app_icon import make_icon

        folder = Path(os.environ["PCREMOTE_CAPTURE_DIR"])
        folder.mkdir(parents=True, exist_ok=True)
        ips = ["192.0.2.10"]
        monkeypatch.setattr(gui_window.socket, "gethostname", lambda: "LIVING-ROOM-PC")
        win = window(root, icon=ctk.CTkImage(make_icon(128), size=(40, 40)))
        root.deiconify()
        root.update()

        def save(name: str) -> None:
            root.update()
            handle = int(root.winfo_id())
            assert handle
            image = ImageGrab.grab(window=handle)
            assert image.getbbox()
            image.save(folder / name)
            print(name, image.size, root._get_window_scaling(), win._area)

        for size in ["400x500", "480x780", "640x800"]:
            root.geometry(size)
            for name, status in [
                ("starting", ServerStatus("starting")),
                ("waiting", ServerStatus("running", 9876)),
                ("connected", ServerStatus("running", 9876, "192.0.2.25")),
                ("offline", ServerStatus("running", 9876)),
                ("disabled", ServerStatus("running", 9876)),
                ("failed", ServerStatus("error", error="Port 9876 or 9877 is already in use.")),
                ("no-tray", ServerStatus("running", 9876)),
            ]:
                ips[:] = [] if name == "offline" else ["192.0.2.10"]
                if win.cfg.auth_enabled == (name == "disabled"):
                    win.sw_pin.toggle()
                win.set_tray_available(name != "no-tray")
                win.show_status(status)
                win.refresh_addresses(ips)
                win.scroll._parent_canvas.yview_moveto(0)
                save(f"{name}-{size}.png")
        win.set_tray_available(True)
        root.geometry("600x1100")
        root.update()
        win.fit_window()
        save("desktop-window.png")


# ---- display changes (M8.2) ------------------------------------------------------------------

def asked(seconds: int, displays: Any = MOCK_DISPLAYS, note: str | None = None) -> ServerStatus:
    return ServerStatus("running", 9876, client="192.168.1.50",
                        trial=DisplayTrial(seconds, tuple(displays)), display_note=note)


@pytest.mark.parametrize("size", ["400x500", "480x800", "900x720"])
def test_display_question_covers_the_window_and_fits(root: Any, size: str) -> None:
    win = window(root)
    root.deiconify()
    root.geometry(size)
    win.show_status(asked(15))
    root.update()
    question = win.question
    assert question.visible and question.cover.winfo_width() == root.winfo_width()
    assert question.cover.winfo_height() == root.winfo_height()
    for button in (question.revert, question.keep):
        bottom = button.winfo_rooty() + button.winfo_height()
        assert root.winfo_rooty() < button.winfo_rooty() and bottom < root.winfo_rooty() + root.winfo_height()
    assert question.countdown.cget("text") == "Reverting in 15 s"
    assert question.summary.cget("text") == "Primary · LG 27GL850\n3 active"
    win.show_status(asked(9))
    assert question.countdown.cget("text") == "Reverting in 9 s"
    win.show_status(ServerStatus("running", 9876, client="192.168.1.50"))
    root.update()
    assert not question.visible and not question.cover.winfo_ismapped()


@pytest.mark.parametrize(("keep", "text"), [(True, "Saving…"), (False, "Going back…")])
def test_display_question_is_answered_once(root: Any, keep: bool, text: str) -> None:
    win = window(root)
    win.show_status(asked(15))
    button = win.question.keep if keep else win.question.revert
    button.invoke()
    assert win.question.countdown.cget("text") == text
    win.show_status(asked(14))  # an old countdown value doesn't bring the buttons back
    win.question.revert.invoke()
    win.question.keep.invoke()
    assert win.actions.calls == [("display", keep)]
    assert win.question.keep.cget("state") == win.question.revert.cget("state") == "disabled"
    win.show_status(asked(0))
    win.show_status(ServerStatus("running", 9876))
    win.show_status(asked(15))  # the next change is asked about again
    assert win.question.keep.cget("state") == "normal"


def test_display_question_when_the_phone_answered(root: Any) -> None:
    win = window(root)
    win.show_status(asked(12))
    win.show_status(asked(0))
    assert win.question.countdown.cget("text") == "One moment…"
    win.question.keep.invoke()
    assert win.actions.calls == []


def test_display_note_stays_on_top_until_it_is_settled(root: Any) -> None:
    win = window(root)
    root.deiconify()
    root.update()
    assert not win.display_note.card.winfo_ismapped()
    for note, words in (("temporary", "could not save"), ("not_restored", "Win+P"),
                        ("unverified", "can't tell")):
        win.show_status(ServerStatus("running", 9876, display_note=note))
        root.update()
        assert words in win.display_note.text.cget("text")
        assert win.display_note.card.winfo_rooty() < win.status_card.winfo_rooty()
    win.show_status(ServerStatus("running", 9876))
    root.update()
    assert not win.display_note.card.winfo_ismapped()


def test_layout_rects_keep_the_shape_inside_the_box() -> None:
    from pcremote.gui_display import layout_rects

    rects = layout_rects(MOCK_DISPLAYS, 284, 88)
    assert [r[0] for r in rects] == sorted(r[0] for r in rects)
    assert all(x >= 0 and y >= 0 and x + w <= 284 and y + h <= 88 for x, y, w, h in rects)
    assert rects[2][2] > rects[0][2]  # the 4K TV is wider
    assert layout_rects([], 284, 88) == []


def test_slow_icon_does_not_block_picker_search(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    import threading
    import time
    from pcremote import gui_picker

    win = window(root)
    items = [gui_picker.Candidate(AppEntry("draft", name, f"C:\\{name}.exe")) for name in ("One", "Two")]
    started, release, finished = threading.Event(), threading.Event(), threading.Event()
    reads = []

    def stalled(item: gui_picker.Candidate) -> Any:
        reads.append((item.entry.name, threading.current_thread() is threading.main_thread()))
        if len(reads) == 1:
            started.set()
            release.wait(1)
            finished.set()
        return None

    monkeypatch.setattr(gui_picker, "discover", lambda _: (items, True))
    monkeypatch.setattr(gui_picker, "thumbnail", stalled)
    root.deiconify()
    win.apps.open()
    win.apps.find.invoke()
    picker = win.apps.picker
    until = time.monotonic() + 4
    try:
        while not started.is_set() and time.monotonic() < until:
            root.update()
        assert started.is_set()
        picker.search.insert(0, "two")
        picker.filter()
        assert len(picker.buttons) == 1
        assert not finished.is_set(), f"Search waited for the icon reader: {reads}"
    finally:
        release.set()
    while len(reads) < 2 and time.monotonic() < until:
        root.update()
    assert reads == [("One", False), ("Two", False)]
    win.apps.close_picker()
    root.update()


def test_search_installed(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    import time
    from pcremote import gui_picker

    win = window(root)
    page = win.apps
    items = [gui_picker.Candidate(AppEntry("draft", name, "C:\\\\" + name + ".exe")) for name in ("One", "Two")]
    saved: list[AppEntry] = []
    monkeypatch.setattr(gui_picker, "discover", lambda _: (items, True))
    monkeypatch.setattr(gui_picker, "thumbnail", lambda _: None)
    monkeypatch.setattr(win.actions, "add_installed", saved.extend, raising=False)
    root.geometry("400x550")
    root.deiconify()
    page.open()
    page.find.invoke()
    picker = page.picker
    until = time.monotonic() + 3
    while picker.loading and time.monotonic() < until:
        root.update()
    assert len(picker.buttons) == 2
    picker.buttons[0].toggle()
    picker.search.insert(0, "two")
    picker.filter()
    assert len(picker.buttons) == 1
    picker.buttons[0].toggle()
    assert not saved
    picker.save.invoke()
    assert saved == [i.entry for i in items] and page.picker is None


def test_approved_apps_page(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_apps, gui_window

    errors: list[str] = []
    monkeypatch.setattr(gui_window.messagebox, "showerror", lambda *a, **k: errors.append(a[1]))
    win = window(root)
    page, cfg = win.apps, win.cfg
    root.deiconify()
    root.update()
    assert page.summary.cget("text").startswith("Off.") and not page.visible
    page.open()
    root.update()
    assert page.frame.winfo_ismapped() and not win.body.winfo_ismapped()
    page.switch.toggle()
    assert cfg.launcher_enabled and "no app is allowed yet" in page.summary.cget("text")

    page.add.invoke()  # a new one: nothing is allowed by itself
    editor = page.editor
    editor.approve.invoke()
    assert errors and cfg.apps == () and page.editor is editor
    editor._suggested("VLC")
    root.update()
    assert editor.name.get() == "VLC" and not editor.draft.allowed and not editor.sw_allowed.get()
    assert editor.sw_remote.cget("state") == "disabled" and editor.approve.cget("text") == "Save"
    editor._choose_preset("Fullscreen")
    editor.sw_allowed.toggle()
    editor.sw_remote.toggle()
    assert editor.approve.cget("text") == "Approve"
    editor.approve.invoke()
    root.update()
    (vlc,) = cfg.apps
    assert vlc.allowed and vlc.remote and vlc.preset == "fullscreen" and page.editor is None
    assert page.summary.cget("text") == "The phone can open 1 app."
    assert "VLC" not in page._window.actions.calls

    page.edit(None)
    page.editor._suggested("Sound settings")
    root.update()
    assert not page.editor.details.winfo_ismapped()  # nothing to choose there
    page.editor.approve.invoke()
    sound = cfg.apps[1]
    page.row_buttons[sound.id, "up"].invoke()
    assert cfg.apps == (sound, vlc)
    assert page.row_buttons[sound.id, "up"].cget("state") == "disabled"

    # Another program: both permissions have to be given again, and the ID is a new one.
    page.edit(vlc)
    monkeypatch.setattr(gui_apps.filedialog, "askopenfilename",
                        lambda **k: "D:/Zen\u00e9k/M\u00e1sik lej\u00e1tsz\u00f3.exe")
    page.editor._browse_program()
    assert not page.editor.draft.allowed and not page.editor.draft.remote
    assert "Allow it again" in page.editor.sw_allowed.detail.cget("text")
    assert page.editor.name.get() == "M\u00e1sik lej\u00e1tsz\u00f3" and page.editor.draft.preset == ""
    root.focus_force()
    root.event_generate("<Escape>")
    root.update()
    assert page.editor is None and page.visible and cfg.apps == (sound, vlc)  # nothing was saved

    page.edit(vlc)
    page.editor.remove.invoke()
    assert cfg.apps == (sound,)
    page.close()
    root.update()
    assert win.body.winfo_ismapped()
    win.sw_pin.toggle()
    assert page.switch.cget("state") == "disabled" and "Require PIN is off" in page.summary.cget("text")


def test_approved_apps_page_shows_what_is_broken_and_resizes(root: Any) -> None:
    cfg = ServerConfig(pin="0123", launcher_enabled=True, apps=tuple(
        AppEntry(f"a{i}", "W" * 32, rf"C:\Apps\app{i}.exe", identity="x", allowed=i % 2 == 0) for i in range(12)))
    win = window(root, cfg)
    win.actions.app_problems = lambda: {"a3": "changed", "a4": "missing"}
    root.geometry("400x500")
    root.deiconify()
    win.apps.open()
    root.update()
    assert win.apps.add.cget("state") == "disabled"  # 12 of 12
    lines = [label.cget("text") for label in win._wrap if str(label).startswith(str(win.apps.rows))]
    assert sum("Edit" in line for line in lines) == 2
    win.apps.edit(cfg.apps[0])
    root.geometry("640x700")
    root.update()
    win.apps.escape()
    root.geometry("480x700")
    root.update()  # texts that are gone must not be laid out any more
    assert all(label.winfo_exists() for label in win._wrap)


def test_tailscale_page_allows_one_phone(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    errors: list[str] = []
    monkeypatch.setattr(gui_window.messagebox, "showerror", lambda *a, **k: errors.append(a[1]))
    win = window(root)
    page, cfg, calls = win.remote, win.cfg, win.actions.calls
    assert page.summary.cget("text").startswith("Off.")
    win.refresh_addresses(["192.168.1.20", "100.84.0.10"])
    assert win.address.cget("text") == "192.168.1.20:9876"  # the remote address isn't offered at home
    assert "100.84" not in win.more_ips.cget("text")

    win.show_status(ServerStatus("running", 9876, refused="100.84.0.17"))
    assert "100.84.0.17 was refused" in page.summary.cget("text")
    assert not cfg.remote_enabled and not cfg.remote_phone and page.phone.get() == ""

    page.open()
    root.update_idletasks()
    assert page.visible and not win.body.grid_info() and page.frame.grid_info()
    page.sw_remote.toggle()
    assert cfg.remote_enabled and page.sw_clipboard.cget("state") == "normal"
    page.phone.insert(0, " 100.84.0.17 ")
    page.approve.invoke()
    assert ("phone", ("100.84.0.17", "100.84.0.10")) in calls and errors == []
    assert "may connect with the PIN" in page.state.cget("text")

    win.refresh_addresses(["192.168.1.20", "100.84.0.99"])
    assert "not this PC's address now" in page.state.cget("text")
    win.refresh_addresses(["192.168.1.20", "100.84.0.99", "100.70.0.1"])
    page.approve.invoke()
    assert "several addresses" in errors[-1] and cfg.remote_address == "100.84.0.10"

    page.phone.delete(0, "end")  # empty = nobody
    page.approve.invoke()
    assert cfg.remote_phone == cfg.remote_address == ""

    win.sw_pin.toggle()
    assert page.sw_remote.cget("state") == "disabled" and "Require PIN is off" in page.state.cget("text")
    page.close()
    assert win.body.grid_info() and not page.frame.grid_info()


def test_status_names_the_remote_phone(root: Any) -> None:
    win = window(root)
    win.show_status(ServerStatus("running", 9876, client="100.84.0.17", remote=True))
    assert "approved remote phone" in win.subline.cget("text")


def test_two_phones_switch_and_status(root: Any) -> None:
    from pcremote import gui_window

    cfg = ServerConfig(pin="1234")
    actions = FakeActions(cfg)
    win = gui_window.PcRemoteWindow(root, cfg, actions, on_hide=lambda: None,  # type: ignore[arg-type]
                                    on_quit=lambda: None)
    switch = win.phones.switch
    assert switch.get() == 0 and "take turns" in switch.detail.cget("text")
    switch.toggle()
    assert cfg.two_phones_enabled and actions.calls == [("phones", True)]

    win.show_status(ServerStatus("running", 1, client="192.0.2.7", phones=1))
    assert win.headline.cget("text") == "Phone connected" and "192.0.2.7" in win.subline.cget("text")
    win.show_status(ServerStatus("running", 1, client="192.0.2.7", phones=2))
    assert win.headline.cget("text") == "2 phones connected" and "take turns" in win.subline.cget("text")

    cfg.auth_enabled = False  # needs the PIN; the choice itself is kept
    win._render_pin()
    assert switch.cget("state") == "disabled" and switch.get() == 0 and cfg.two_phones_enabled
    assert "PIN is off" in switch.detail.cget("text")
    cfg.auth_enabled = True
    win._render_pin()
    assert switch.cget("state") == "normal" and switch.get() == 1


def test_window_list_permissions(root: Any) -> None:
    from pcremote import gui_window

    cfg = ServerConfig(pin="1234")
    actions = FakeActions(cfg)
    win = gui_window.PcRemoteWindow(root, cfg, actions, on_hide=lambda: None,  # type: ignore[arg-type]
                                    on_quit=lambda: None)
    page = win.permissions
    root.deiconify()
    page.open()
    root.update()
    assert page.frame.winfo_ismapped() and not win.body.winfo_ismapped()
    assert page.sw_list.get() == page.sw_titles.get() == 0 and "can't list" in page.summary.cget("text")
    assert "outside the approved" in page.sw_list.detail.cget("text")
    assert page.sw_titles.cget("state") == "disabled" and "List individual" in page.sw_titles.detail.cget("text")
    page.sw_list.toggle()
    assert page.sw_titles.cget("state") == "normal" and "private documents" in page.sw_titles.detail.cget("text")
    assert page.sw_actions.cget("state") == "normal"
    assert page.sw_actions.detail.cget("text") == "Focus, move, resize and request close."
    assert "can list open windows, without titles" in page.summary.cget("text")
    page.sw_actions.toggle()
    assert "list and manage open windows, without titles" in page.summary.cget("text")
    page.sw_titles.toggle()
    assert "read their titles" in page.summary.cget("text")

    cfg.auth_enabled = False  # needs the PIN; the choice itself is kept
    win._render_pin()
    assert page.sw_list.get() == page.sw_titles.get() == 0 and page.sw_list.cget("state") == "disabled"
    assert "PIN" in page.sw_list.detail.cget("text") and "Closed" in page.summary.cget("text")
    cfg.auth_enabled = True
    win._render_pin()
    assert page.sw_list.get() == page.sw_titles.get() == 1
    page.sw_list.toggle()
    assert page.sw_titles.get() == page.sw_actions.get() == 0
    assert page.sw_actions.cget("state") == "disabled" and "List individual" in page.sw_actions.detail.cget("text")
    assert not cfg.window_titles_enabled and not cfg.window_actions_enabled
    assert actions.calls == [("windows", True), ("actions", True), ("titles", True), ("windows", False)]


def test_sleep_timer_without_a_phone(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_window

    asked: list[str] = []
    answer = [False]

    def ask(title: str, question: str, **_: Any) -> bool:
        asked.append(question)
        return answer[0]

    monkeypatch.setattr(gui_window.messagebox, "askyesno", ask)
    cfg = ServerConfig(pin="1234")
    actions = FakeActions(cfg)
    win = gui_window.PcRemoteWindow(root, cfg, actions, on_hide=lambda: None,  # type: ignore[arg-type]
                                    on_quit=lambda: None)
    card = win.timer_card
    assert not card.card.winfo_manager() and card.allows_quit() and card.allows_new_pin() and not asked
    assert win.timer.switch.get() == 0 and not win.timer.outcome.winfo_manager()
    win.timer.switch.toggle()
    assert cfg.timer_enabled and ("timer", True) in actions.calls

    win.show_status(ServerStatus("running", 1, timer=TimerStatus("a", 3, "shutdown", 3725, "23:41")))
    assert card.card.winfo_manager() == "pack"
    assert card.headline.cget("text") == "Shut down in 1:02:05"
    assert "shuts down at 23:41" in card.detail.cget("text")
    assert card.card.cget("fg_color") == gui_window.CARD
    card.cancel.invoke()
    assert not any(c[0] == "cancel" for c in actions.calls)  # said no
    answer[0] = True
    card.cancel.invoke()
    assert ("cancel", ("a", 3)) in actions.calls and "23:41" in asked[-1]
    answer[0] = False
    assert not card.allows_quit() and "will be canceled" in asked[-1]
    win._new_pin()
    assert cfg.pin == "1234" and "cancels the running sleep timer" in asked[-1]
    win.sw_pin.toggle()
    assert cfg.auth_enabled and "sleep timer will be canceled" in asked[-1]

    win.show_status(ServerStatus("running", 1, timer=TimerStatus("a", 3, "sleep", 59, "23:41")))
    assert card.headline.cget("text") == "Sleep in 0:59" and card.card.cget("fg_color") == gui_window.WARN_BG
    win.show_status(ServerStatus("running", 1, timer=TimerStatus("a", 3, "sleep", 0, "23:41", True)))
    assert card.cancel.cget("state") == "disabled" and "now" in card.headline.cget("text")

    for result, color in (("done", gui_window.MUTED), ("missed", gui_window.WARNING)):
        win.show_status(ServerStatus("running", 1, timer_last=TimerOutcome("sleep", result, 1_800_000_000_000)))
        assert not card.card.winfo_manager() and win.timer.outcome.winfo_manager() == "pack"
        assert win.timer.outcome.cget("text").startswith("Last timer (Sleep, ")
        assert win.timer.outcome.cget("text_color") == color

    answer[0] = True
    win.sw_pin.toggle()  # no PIN, no timer
    assert win.timer.switch.cget("state") == "disabled" and win.timer.switch.get() == 0
    assert "PIN is off" in win.timer.switch.detail.cget("text")
    win.sw_pin.toggle()
    assert win.timer.switch.cget("state") == "normal" and win.timer.switch.get() == 1


# ---- display profiles (M8.7) ----------------------------------------------------------------------

class SetupActions(FakeActions):
    """Answers like the server, from the mock desk. ``later`` holds the answers back."""

    def __init__(self, cfg: ServerConfig) -> None:
        super().__init__(cfg)
        self.desk = MockDisplayController()
        self.guard = DisplayChangeGuard(self.desk)
        self.setup = DisplaySetup(self.desk, cfg, self.guard)
        self.result = "pending"
        self.tried: list[SetDisplayConfigMessage] = []
        self.later: list[tuple[Future[Any], Any]] | None = None

    def _done(self, value: Any) -> Future[Any]:
        future: Future[Any] = Future()
        if self.later is None:
            future.set_result(value)
        else:
            self.later.append((future, value))
        return future

    def display_setup(self, msg: Any) -> Future[Any]:
        return self._done(asyncio.run(self.setup.answer(msg)))

    def try_displays(self, msg: SetDisplayConfigMessage) -> Future[Any]:
        self.tried.append(msg)
        return self._done(self.result)


def profiles_window(root: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> tuple[Any, SetupActions]:
    from pcremote import gui_window

    monkeypatch.setattr(sys.modules[__name__], "FakeActions", SetupActions)
    monkeypatch.setattr(gui_window.messagebox, "showerror", lambda *a, **k: pytest.fail(a[1]))
    win = window(root, ServerConfig(pin="0123", config_path=tmp_path / "config.json"))
    root.deiconify()
    root.update()
    return win, win.actions


def texts(win: Any, parent: Any) -> str:
    return "\n".join(label.cget("text") for label in win._wrap if str(label).startswith(str(parent) + "."))


def test_profiles_page_saves_edits_and_deletes(root: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    win, actions = profiles_window(root, tmp_path, monkeypatch)
    page, cfg = win.profiles, win.cfg
    assert "Save your desk" in page.summary.cget("text") and actions.desk.target_reads == 0
    page.open()
    root.update()
    assert page.frame.winfo_ismapped() and "All displays · on now" in texts(win, page.rows)

    actions.desk.displays = actions.desk.displays[:2]  # the TV is off
    page.reload()
    page.save.invoke()
    view = page.view
    assert view.name.get() == "Desktop" and view.delete is None
    assert "2 · LG 27GL850 · Primary" in view.list.cget("text") and "TCL TV · Off" in view.list.cget("text")
    view.name.delete(0, "end")
    view.confirm.invoke()
    assert "Enter a name" in view.message.cget("text") and cfg.display_profiles == ()
    view.name.insert(0, "All displays")
    view.confirm.invoke()
    assert "already has this name" in view.message.cget("text")
    view.name.delete(0, "end")
    view.name.insert(0, "Desktop")
    view._choose("1 · DELL U2719D")
    view.confirm.invoke()
    root.update()
    (desktop,) = cfg.display_profiles
    assert page.view is None and (desktop.id, desktop.primary) == ("desktop", "mock:left")
    assert page.summary.cget("text") == "Desktop" and page.message.cget("text") == "Profile saved."
    assert [d.id for d in actions.desk.displays] == ["mock-left", "mock-main"] and actions.tried == []

    page.row_buttons["desktop", "edit"].invoke()
    page.view._choose("2 · LG 27GL850")
    page.view.name.insert("end", " 2")
    page.view.confirm.invoke()
    assert (cfg.display_profiles[0].name, cfg.display_profiles[0].primary) == ("Desktop 2", "mock:main")

    actions.desk.displays = actions.desk.displays[1:]  # another layout: save it into the same profile
    page.reload()
    page.row_buttons["desktop", "edit"].invoke()
    page.view.sw_capture.toggle()
    assert "TCL TV · Off" in page.view.list.cget("text") and "DELL U2719D · Off" in page.view.list.cget("text")
    page.view.confirm.invoke()
    assert [s.key for s in cfg.display_profiles[0].screens] == ["mock:main"]

    page.row_buttons["desktop", "edit"].invoke()
    page.view.delete.invoke()
    assert cfg.display_profiles == () and page.view is None
    page.row_buttons["all", "edit"].invoke()
    assert page.view.delete is None  # All displays always exists
    root.focus_force()
    root.event_generate("<Escape>")
    root.update()
    assert page.view is None and page.visible


def test_profiles_page_previews_before_it_tries(root: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    win, actions = profiles_window(root, tmp_path, monkeypatch)
    page = win.profiles
    actions.desk.displays = actions.desk.displays[:2]
    page.open()
    page.row_buttons["all", "try"].invoke()
    assert actions.tried == [] and "3 · TCL TV · On" in page.view.list.cget("text")
    page.view.confirm.invoke()
    (tried,) = actions.tried
    assert (tried.action, tried.id, tried.primary) == ("profile", "all", None) and tried.revision
    assert page.view is None and page.message.cget("text") == ""

    page.row_buttons["all", "try"].invoke()
    page.view._choose("3 · TCL TV")
    assert "2 · LG 27GL850 · On" in page.view.list.cget("text")
    actions.result = "rejected"
    page.view.confirm.invoke()
    assert actions.tried[-1].primary == "mock-tv" and "Windows refused" in page.message.cget("text")

    # The question comes with the status. When it is answered, the list is read again.
    reads = actions.desk.target_reads
    win.show_status(asked(15))
    assert actions.desk.target_reads == reads and win.question.visible
    win.show_status(ServerStatus("running", 9876))
    assert actions.desk.target_reads == reads + 1

    page._new_primary("1 · DELL U2719D")  # F-12: stages pending change, does not switch immediately
    assert len(actions.tried) == 2 and page.primary_confirm_row.winfo_ismapped()
    page.primary_cancel.invoke()
    root.update()
    assert len(actions.tried) == 2 and not page.primary_confirm_row.winfo_ismapped()
    page._new_primary("1 · DELL U2719D")
    page.primary_apply.invoke()
    assert (actions.tried[-1].action, actions.tried[-1].id) == ("set_primary", "mock-left")
    page._new_primary("2 · LG 27GL850")  # it is already
    assert len(actions.tried) == 3 and not page.primary_confirm_row.winfo_ismapped()
    actions.desk.displays = list(actions.desk.all_displays)
    page.reload()
    page._new_primary("1 · DELL U2719D")
    assert len(actions.tried) == 3
    page.primary_apply.invoke()
    assert (actions.tried[-1].action, actions.tried[-1].id, actions.tried[-1].primary) == (
        "profile", "all", "mock-left")


def test_profiles_page_with_a_missing_display_a_slow_or_a_stopped_server(
        root: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    win, actions = profiles_window(root, tmp_path, monkeypatch)
    page = win.profiles
    page.open()
    page.edit(None)
    page.view.confirm.invoke()
    actions.desk.displays = actions.desk.displays[:1]
    actions.desk.all_displays = actions.desk.all_displays[:1]
    page.reload()
    assert "Not connected, or on another port now: LG 27GL850, TCL TV" in texts(win, page.rows)
    assert page.row_buttons["desktop", "try"].cget("state") == "disabled"
    page.row_buttons["desktop", "edit"].invoke()
    assert "Not connected" in page.view.list.cget("text") and page.view.primary.cget("state") == "disabled"
    page.escape()

    actions.later = []
    page.reload()
    assert page.message.cget("text").startswith("Looking") and page.save.cget("state") == "disabled"
    future, answer = actions.later.pop()
    future.set_result(answer)
    root.after(100, root.quit)
    root.mainloop()
    assert page.message.cget("text") == "" and page.save.cget("state") == "normal"
    page.reload()
    actions.later.pop()[0].cancel()  # the server stopped meanwhile
    root.after(100, root.quit)
    root.mainloop()
    assert "can't read the displays" in page.message.cget("text") and page.save.cget("state") == "disabled"
    page.close()
    root.update()
    assert win.body.winfo_ismapped()


@pytest.mark.parametrize("size", ["400x500", "640x800"])
def test_profiles_page_fits(root: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch, size: str) -> None:
    win, actions = profiles_window(root, tmp_path, monkeypatch)
    root.geometry(size)
    page = win.profiles
    page.open()
    page.edit(None)
    page.view.name.delete(0, "end")
    page.view.name.insert(0, "W" * 30)
    page.view.confirm.invoke()
    root.update()
    for button in page.row_buttons.values():
        right = button.winfo_rootx() + button.winfo_width()
        assert right <= root.winfo_rootx() + root.winfo_width()
    page.row_buttons["all", "edit"].invoke()
    root.update()
    assert page.view.confirm.winfo_ismapped()
    page.escape()
    root.update()
    assert all(label.winfo_exists() for label in win._wrap)


def test_f10_f15_compact_settings_clickable_rows_and_contrast(root: Any) -> None:
    from pcremote import gui_window

    assert gui_window.BORDER == "#596882"
    assert gui_window.SWITCH_OFF == "#596882"
    assert gui_window.QUIT_BORDER == "#7C485B"

    win = window(root, ServerConfig(pin="0123", clipboard_enabled=False))
    root.deiconify()
    root.update()
    assert win.controls_eyebrow.cget("text") == "PC CONTROLS & ACCESS"
    assert win.permissions.title.cget("text") == "Open windows"
    assert win.permissions.entry_title.cget("text") == "Open windows"
    assert not win.transfer_warning.winfo_ismapped()

    # Clicking the descriptive label toggles the whole switch row (F-10).
    win.sw_clipboard.detail._label.event_generate("<Button-1>")
    root.update()
    assert win.cfg.clipboard_enabled and win.transfer_warning.winfo_ismapped()

    # Clicking a sub-page entry row opens it (F-10).
    win.apps.entry_title._label.event_generate("<Button-1>")
    root.update()
    assert win.apps.visible
    win.apps.close()
    root.update()
    assert not win.apps.visible


def test_f11_inline_app_allow_switch_and_picker_labels(root: Any, monkeypatch: pytest.MonkeyPatch) -> None:
    from pcremote import gui_picker, gui_window

    assert gui_picker.format_picker_target(
        r"shell:AppsFolder\Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"
    ) == "Microsoft Store app"
    assert gui_picker.format_picker_target(r"C:\Apps\vlc.exe") == r"C:\Apps\vlc.exe"

    errors: list[str] = []
    monkeypatch.setattr(gui_window.messagebox, "showerror", lambda *a, **k: errors.append(a[1]))
    app = AppEntry("vlc", "VLC", r"C:\Apps\vlc.exe", identity=AnyFiles().identity(r"C:\Apps\vlc.exe"),
                   allowed=False, remote=False)
    win = window(root, ServerConfig(pin="0123", launcher_enabled=True, apps=(app,)))
    root.deiconify()
    win.apps.open()
    root.update()

    # Flip inline Allow ON (must preserve local-only remote=False by default).
    app_id = win.cfg.apps[0].id
    win.apps.row_switches[app_id].toggle()
    root.update()
    assert win.cfg.apps[0].allowed is True and win.cfg.apps[0].remote is False

    # Flip inline Allow OFF (also clears remote if it had been set).
    app_id = win.cfg.apps[0].id
    win.cfg.apps = (replace(win.cfg.apps[0], allowed=True, remote=True),)
    win.apps._shown = None
    win.apps.render()
    win.apps.row_switches[app_id].toggle()
    root.update()
    assert win.cfg.apps[0].allowed is False and win.cfg.apps[0].remote is False

    # Validation errors roll back the inline switch cleanly.
    def reject_save(draft: AppEntry, before: AppEntry | None = None) -> None:
        raise ValueError("Target missing")

    win.actions.save_app = reject_save  # type: ignore[method-assign]
    app_id = win.cfg.apps[0].id
    win.apps.row_switches[app_id].toggle()
    root.update()
    assert errors and not win.apps.row_switches[app_id].get()

    # Picker shows persistent search label and readable Microsoft Store target.
    store = Candidate(
        AppEntry("calc", "Calculator", r"shell:AppsFolder\Microsoft.WindowsCalculator_8wekyb3d8bbwe!App",
                 identity="calc", allowed=False),
        None,
    )
    monkeypatch.setattr(gui_picker, "discover", lambda _files: ([store], True))
    win.apps.find.invoke()
    picker = win.apps.picker
    until = time.monotonic() + 3
    while picker.loading and time.monotonic() < until:
        root.update()
    assert picker.search_label.cget("text") == "Search installed apps"
    assert "Microsoft Store app" in texts(win, picker.rows)
    assert "shell:AppsFolder" not in texts(win, picker.rows)
    win.apps.close_picker()


def test_f16_tailscale_copy_placeholder_and_saved_while_off(root: Any) -> None:
    win = window(root, ServerConfig(pin="0123", remote_enabled=False))
    root.deiconify()
    page = win.remote
    page.open()
    root.update()
    assert page.copy_address.cget("state") == "disabled"
    assert page.phone.cget("placeholder_text") == "100.x.y.z"

    win.refresh_addresses(["192.168.1.20", "100.84.0.10"])
    root.update()
    assert page.copy_address.cget("state") == "normal"
    page.copy_address.invoke()
    assert root.clipboard_get() == "100.84.0.10"

    page.phone.insert(0, "100.84.0.17")
    page.approve.invoke()
    root.update()
    assert "Saved 100.84.0.17" in page.state.cget("text")
    assert "Allow remote access" in page.state.cget("text")


def test_window_production_mode_ignores_preview_env_when_locked(
    root: Any, monkeypatch: pytest.MonkeyPatch,
) -> None:
    from pcremote import app_profile

    def label_texts(widget: Any) -> list[str]:
        found: list[str] = []
        if isinstance(widget, ctk.CTkLabel):
            found.append(str(widget.cget("text")))
        for child in widget.winfo_children():
            found.extend(label_texts(child))
        return found

    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", False)
    win = window(root, ServerConfig(pin="0123"))
    root.update()
    assert root.title() == "PcRemote"
    assert win.quit.cget("text") == "Quit PcRemote"
    assert win.sw_start.cget("state") == "normal"
    header_texts = label_texts(win.header)
    assert "PcRemote" in header_texts
    assert "PREVIEW" not in header_texts

    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", True)
    win_preview = window(root, ServerConfig(pin="0123"), auto=False)
    root.update()
    assert root.title() == "PcRemote Preview"
    assert win_preview.quit.cget("text") == "Quit Preview"
    assert "PREVIEW" in label_texts(win_preview.header)
    assert win_preview.sw_start.cget("state") == "disabled"
    assert "Disabled in preview build" in win_preview.sw_start.detail.cget("text")
