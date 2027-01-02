"""The Display profiles page of the PC window (M8.7): saved layouts, and trying one.

The server reads the displays and does the work; the page only asks (``desktop.py``) and shows
the answer. A layout that is tried is asked about by ``DisplayQuestion``, like every other one.
"""
from __future__ import annotations

from collections.abc import Callable
from concurrent.futures import CancelledError, Future
from typing import TYPE_CHECKING, Any

from .desktop import ServerStatus
from .display_profiles import ALL
from .gui_display import MAP_HEIGHT, MAP_WIDTH, draw_map
from .gui_page import SubPage
from .gui_profile_view import (
    NOT_READY,
    ProfileView,
    active_layout,
    describe,
    numbered,
    result_text,
)
from .protocol import (
    DisplaySetupGetMessage,
    DisplaySetupMessage,
    DisplaySetupRequest,
    ProfileInfo,
    SetDisplayConfigMessage,
)

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

POLL_MS = 60
LOOKING = "Looking at the displays..."
HOW_TO_SAVE = ("Arrange your displays, then save the layout. For example only the desk monitors as "
               "Desktop, or only the TV as Cinema.")


class ProfilesPage(SubPage):
    def __init__(self, window: PcRemoteWindow, settings: Any) -> None:
        super().__init__(window, settings, icon="monitor", title="Display profiles")
        self.setup: DisplaySetupMessage | None = None
        self.view: ProfileView | None = None
        self._waiting: Future[Any] | None = None
        self._trying = False
        self._pending_primary: Any = None
        content = self._card(self.frame)
        window._line(content, "On now", window.f_section)
        self.map = self.map_frame(content)
        self.primary: Any = self._option_menu(content, [""], self._new_primary)
        self.primary_hint = window._line(content, "Choose a screen, then confirm to start a 15 s trial.", gap=4)
        self.primary_confirm_row = self._gw._frame(content)
        self.primary_cancel = window._button(self.primary_confirm_row, "Cancel", self._cancel_primary, width=76, height=32)
        self.primary_cancel.pack(side="left")
        self.primary_apply = window._button(self.primary_confirm_row, "Try change (15 s)", self._apply_primary,
                                            primary=True, width=136, height=32)
        self.primary_apply.pack(side="left", padx=(8, 0))
        self.message = window._line(content, "", gap=6)
        self.card = self._card(self.frame, gap=9)
        top = self._gw._frame(self.card)
        top.pack(fill="x")
        self.save = window._button(top, "Save current layout", lambda: self.edit(None), width=150, height=32,
                                   icon="plus")
        self.save.pack(side="right", padx=(8, 0))
        window._line(top, "Saved profiles", window.f_section, inset=166)
        window._line(self.card, HOW_TO_SAVE, gap=6)
        self.rows: Any = None
        self.row_buttons: dict[tuple[str, str], Any] = {}
        self._show_summary()

    def map_frame(self, parent: Any) -> Any:
        frame = self._gw._frame(parent, fg_color=self._gw.BG, corner_radius=10)
        frame.configure(width=MAP_WIDTH, height=MAP_HEIGHT + 16)
        frame.pack(pady=(8, 0))
        return frame

    # -- asking the server ----------------------------------------------------------

    def ask(self, request: DisplaySetupRequest, then: Callable[[str | None], None] | None = None) -> None:
        """Ask for the setup, or save something first. ``then`` hears the result."""
        def answered(setup: DisplaySetupMessage | None) -> None:
            self.setup = setup if setup is not None and setup.available else None
            self._show()
            if then is not None:
                then("unavailable" if setup is None else setup.result)

        self._wait(self._window.actions.display_setup(request), answered)

    def try_layout(self, request: SetDisplayConfigMessage) -> None:
        def answered(result: str | None) -> None:
            if result == "pending":  # the question is on its way
                self.say("")
            else:
                self.say(result_text(result), wrong=result not in ("ok", "no_change"))
                self.ask(DisplaySetupGetMessage("pc"))

        self.say("Changing the displays...")
        self._wait(self._window.actions.try_displays(request), answered)

    def _wait(self, answer: Future[Any] | None, then: Callable[[Any], None]) -> None:
        self._waiting = answer
        self._enable()

        def look() -> None:
            if self._waiting is not answer or not self.frame.winfo_exists():
                return  # something newer was asked
            if answer is not None and not answer.done():
                self._window.root.after(POLL_MS, look)
                return
            self._waiting = None
            try:
                value = None if answer is None else answer.result()
            except (Exception, CancelledError):  # the server stopped meanwhile
                value = None
            self._enable()
            then(value)

        look()

    def say(self, text: str, wrong: bool = False) -> None:
        self.message.configure(text=text, text_color=self._gw.WARNING if wrong else self._gw.MUTED)
        self._window.wrap_lines()

    # -- page -----------------------------------------------------------------------

    def open(self) -> None:
        super().open()
        self.reload()

    def reload(self) -> None:
        self.say(LOOKING)
        self.ask(DisplaySetupGetMessage("pc"), lambda _: self.say("" if self.setup else NOT_READY, self.setup is None))

    def update(self, status: ServerStatus) -> None:
        """After Keep or Revert the list has to be read again."""
        trying, self._trying = self._trying, status.trial is not None
        if trying and not self._trying and self.visible:
            self.reload()

    def close(self) -> None:
        self._waiting = None
        self._pending_primary = None
        super().close()

    def escape(self) -> None:
        if self.view is not None:
            self.close_view()
        else:
            self.close()

    def _show_summary(self) -> None:
        names = [p.name for p in self._cfg.display_profiles if p.id != ALL]
        self.summary.configure(text=", ".join(names) if names else "Save your desk and TV layouts.")

    def _show(self) -> None:
        gw, window, setup = self._gw, self._window, self.setup
        self._show_summary()
        if self.rows is not None:
            window.forget_lines(self.rows)
            self.rows.destroy()
        self.row_buttons.clear()
        self.rows = gw._frame(self.card)
        self.rows.pack(fill="x")
        on = active_layout(setup) if setup is not None else []
        draw_map(window, self.map, on)
        self._pending_primary = None
        self.primary.pack_forget()
        self.primary_hint.pack_forget()
        self.primary_confirm_row.pack_forget()
        if len(on) > 1:
            self.primary.configure(values=[numbered(n, d) for n, d in enumerate(on, start=1)])
            self.primary.set("Primary display: " + next((d.name for d in on if d.primary), "?"))
            self.primary.pack(fill="x", pady=(8, 0), before=self.message)
            self.primary_hint.pack(fill="x", pady=(4, 0), before=self.message)
        if setup is not None:
            for profile in setup.profiles:
                self._show_row(setup, profile)
        self._enable()
        window.wrap_lines()

    def _show_row(self, setup: DisplaySetupMessage, profile: ProfileInfo) -> None:
        gw, window = self._gw, self._window
        row = gw._frame(self.rows)
        row.pack(fill="x", pady=(8, 0))
        window._icon_label(row, "monitor", gw.LOGO_ICON if profile.active else gw.MUTED, 18, 20, 20).pack(
            side="left", padx=(0, 9))
        for key, text, action in (("edit", "Edit", lambda p=profile: self.edit(p)),
                                  ("try", "Try", lambda p=profile: self.preview(p))):
            button = window._button(row, text, action, width=56, height=30)
            button.pack(side="right", padx=(6, 0))
            self.row_buttons[profile.id, key] = button
        texts = gw._frame(row)
        texts.pack(fill="x", expand=True)
        window._line(texts, profile.name + (" · on now" if profile.active else ""), window.f_bold,
                     inset=154, color=gw.LOGO_ICON if profile.active else None)
        ready = profile.state == "ready"
        window._line(texts, describe(setup, profile), gap=2, inset=154, color=None if ready else gw.WARNING)

    def _enable(self) -> None:
        free = self._waiting is None and self.setup is not None
        enable = self._window._enable
        enable(self.save, free)
        self.primary.configure(state="normal" if free else "disabled")
        enable(self.primary_cancel, free)
        enable(self.primary_apply, free and self._pending_primary is not None)
        for (profile_id, key), button in self.row_buttons.items():
            ready = self.setup is not None and any(
                p.id == profile_id and p.state == "ready" for p in self.setup.profiles)
            enable(button, free and (ready or key == "edit"))

    def _new_primary(self, choice: str) -> None:
        """Hold the chosen primary display until the owner confirms starting a 15 s trial."""
        setup = self.setup
        if setup is None:
            return
        on = active_layout(setup)
        display = next((d for n, d in enumerate(on, start=1) if numbered(n, d) == choice), None)
        if display is None or display.primary:
            self._cancel_primary()
            return
        self._pending_primary = display
        self.primary.set("Primary display: " + display.name)
        self.primary_hint.pack_forget()
        if not self.primary_confirm_row.winfo_manager():
            self.primary_confirm_row.pack(fill="x", pady=(6, 0), before=self.message)
        self._enable()

    def _cancel_primary(self) -> None:
        self._pending_primary = None
        self.primary_confirm_row.pack_forget()
        on = active_layout(self.setup) if self.setup is not None else []
        if len(on) > 1:
            self.primary.set("Primary display: " + next((d.name for d in on if d.primary), "?"))
            if not self.primary_hint.winfo_manager():
                self.primary_hint.pack(fill="x", pady=(4, 0), before=self.message)
        self._enable()

    def _apply_primary(self) -> None:
        """Apply the pending primary change. If a profile is active, Keep also changes its default."""
        setup, display = self.setup, self._pending_primary
        if setup is None or display is None or display.primary:
            return
        self._cancel_primary()
        profile = next((p for p in setup.profiles if p.active), None)
        self.try_layout(SetDisplayConfigMessage("set_primary", display.id) if profile is None else
                        SetDisplayConfigMessage("profile", profile.id, setup.revision, display.id))

    # -- one profile --------------------------------------------------------------------

    def edit(self, profile: ProfileInfo | None) -> None:
        self._open_view(profile, trying=False)

    def preview(self, profile: ProfileInfo) -> None:
        self._open_view(profile, trying=True)

    def _open_view(self, profile: ProfileInfo | None, trying: bool) -> None:
        if self.setup is None:
            return
        self.view = ProfileView(self, self.setup, profile, trying)
        self.frame.grid_remove()
        self.view.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        self._window.wrap_lines()
        (self.view.confirm._canvas if trying else self.view.name._entry).focus_set()

    def close_view(self, key: str = "edit") -> None:
        view, self.view = self.view, None
        if view is None:
            return
        self._window.forget_lines(view.frame)
        view.frame.destroy()
        self.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        button = self.row_buttons.get((view.profile.id, key)) if view.profile is not None else None
        (button or self.save)._canvas.focus_set()
