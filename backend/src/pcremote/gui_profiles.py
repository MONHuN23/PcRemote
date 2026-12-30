"""The Display profiles page of the PC window (M8.7): saved layouts, and trying one.

The server reads the displays and does the work; the page only asks (``desktop.py``) and shows
the answer. A layout that is tried is asked about by ``DisplayQuestion``, like every other one.
"""
from __future__ import annotations

from collections.abc import Callable
from concurrent.futures import CancelledError, Future
from tkinter import messagebox
from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from .desktop import DISPLAY_RESCUE, ServerStatus
from .display_profiles import ALL
from .gui_display import MAP_HEIGHT, MAP_WIDTH, draw_map
from .gui_page import SubPage
from .protocol import (
    MAX_PROFILE_NAME_LEN,
    DisplayInfo,
    DisplayProfileDeleteMessage,
    DisplayProfileSaveMessage,
    DisplaySetupGetMessage,
    DisplaySetupMessage,
    DisplaySetupRequest,
    ProfileInfo,
    SetDisplayConfigMessage,
    profile_name,
)

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

POLL_MS = 60
LOOKING = "Looking at the displays..."
NOT_READY = "PcRemote can't read the displays now. Is its server running?"
HOW_TO_SAVE = ("Arrange your displays, then save the layout. For example only the desk monitors as "
               "Desktop, or only the TV as Cinema.")
TRY_HINT = "Try it for 15 seconds. Without Keep, the PC goes back by itself. Panel power stays unchanged."
STATES = {
    "missing": "Not connected, or on another port now: {}",
    "ambiguous": "Can't be told apart from another display: {}",
}
BUSY = "The graphics card can't show all of its displays together."
RESULTS = {
    "ok": "Default primary display saved.",
    "no_change": "This layout is already on.",
    "stale": "The displays changed in the meantime. Look at the list, then try again.",
    "busy": "Another display change is under way.",
    "rejected": "Windows refused this layout. Nothing was changed.",
    "failed": f"Windows didn't carry out this layout. {DISPLAY_RESCUE}",
    "not_found": "This profile or display isn't there any more.",
    "name_taken": "Another profile already has this name.",
    "limit": "There is no room for another profile. Delete one first.",
    "ambiguous": "This layout can't be saved: a display is mirrored or can't be told apart from another.",
    "unavailable": NOT_READY,
}


def result_text(result: str | None, *, saving: bool = False) -> str:
    if saving and result == "failed":
        return "The profile could not be saved."
    return RESULTS.get(result or "", "PcRemote's server isn't running.")


def labels(setup: DisplaySetupMessage) -> dict[str, str]:
    return {t.id: t.nickname or t.name for t in setup.targets}


def active_layout(setup: DisplaySetupMessage) -> list[DisplayInfo]:
    names = labels(setup)
    return [DisplayInfo(t.id, names[t.id], t.x or 0, t.y or 0, t.width or 1, t.height or 1, primary=t.primary)
            for t in setup.targets if t.state == "active"]


def profile_layout(setup: DisplaySetupMessage, profile: ProfileInfo, primary: str | None = None) -> list[DisplayInfo]:
    names = labels(setup)
    return sorted((DisplayInfo(d.id, names.get(d.id, "Display"), d.x, d.y, d.width, d.height,
                               primary=d.id == (primary or profile.primary)) for d in profile.displays),
                  key=lambda d: (d.x, d.y))


def describe(setup: DisplaySetupMessage, profile: ProfileInfo) -> str:
    if profile.state != "ready":
        return STATES.get(profile.state, BUSY).format(", ".join(profile.missing))
    text = f"Primary · {labels(setup).get(profile.primary or '', 'Display')}"
    return f"{text} · without {', '.join(profile.missing)}" if profile.missing else text


class ProfilesPage(SubPage):
    def __init__(self, window: PcRemoteWindow, settings: Any) -> None:
        super().__init__(window, settings, section="DISPLAYS", icon="monitor", title="Display profiles")
        self.setup: DisplaySetupMessage | None = None
        self.view: ProfileView | None = None
        self._waiting: Future[Any] | None = None
        self._trying = False
        content = self._card(self.frame)
        window._line(content, "On now", window.f_section)
        self.map = self.map_frame(content)
        self.primary: Any = self._option_menu(content, [""], self._new_primary)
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
        self.primary.pack_forget()
        if len(on) > 1:
            self.primary.configure(values=[self._numbered(n, d) for n, d in enumerate(on, start=1)])
            self.primary.set("Primary display: " + next((d.name for d in on if d.primary), "?"))
            self.primary.pack(fill="x", pady=(8, 0), before=self.message)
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
        for (profile_id, key), button in self.row_buttons.items():
            ready = self.setup is not None and any(
                p.id == profile_id and p.state == "ready" for p in self.setup.profiles)
            enable(button, free and (ready or key == "edit"))

    @staticmethod
    def _numbered(n: int, display: DisplayInfo) -> str:
        return f"{n} · {display.name}"

    def _new_primary(self, choice: str) -> None:
        """Of what is on now. If that is a profile, Keep also changes its default."""
        setup = self.setup
        if setup is None:
            return
        on = active_layout(setup)
        display = next(d for n, d in enumerate(on, start=1) if self._numbered(n, d) == choice)
        self.primary.set("Primary display: " + next((d.name for d in on if d.primary), "?"))
        if display.primary:
            return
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


class ProfileView:
    """A new profile, one that is edited, or the preview before it is tried."""

    def __init__(self, page: ProfilesPage, setup: DisplaySetupMessage, profile: ProfileInfo | None,
                 trying: bool) -> None:
        gw, window = page._gw, page._window
        self._page, self._window, self._setup, self.profile, self._trying = page, window, setup, profile, trying
        self.capture = profile is None
        self._primary: str | None = None  # another one than before
        self.frame = gw._frame(window.scroll)
        page._top(self.frame, profile.name if profile is not None and trying else
                  "Edit profile" if profile is not None else "Save current layout", page.close_view)
        content = page._card(self.frame)
        self.name: Any = None
        if not trying:
            window._line(content, "Profile name", window.f_bold)
            self.name = ctk.CTkEntry(content, height=32, corner_radius=7, font=window.f_body,
                                     fg_color=gw.CONTROL, border_color=gw.BORDER, text_color=gw.TEXT)
            self.name.insert(0, self._first_name())
            self.name.pack(fill="x", pady=(6, 0))
            self.name.bind("<Return>", lambda _: self._confirm())
        self.map = page.map_frame(content)
        self.primary = page._option_menu(content, [""], self._choose)
        self.list = window._line(content, "", gap=8)
        self.sw_capture: Any = None
        if profile is not None and not trying:
            self.sw_capture = window._switch_row(
                content, "monitor", "Use the current layout",
                "Saves which displays are on now and where they are.", False, self._set_capture)
        window._line(content, TRY_HINT if trying else "Saving doesn't change your displays.", gap=8)
        self.message = window._line(content, "", gap=4, color=gw.WARNING)
        buttons = gw._frame(self.frame)
        buttons.pack(fill="x", pady=(9, 0))
        self.confirm = window._button(buttons, "Try layout" if trying else "Save", self._confirm,
                                      primary=True, height=36, width=132)
        self.confirm.pack(side="left")
        self.delete: Any = None
        if profile is not None and not trying and profile.id != ALL:
            self.delete = window._button(buttons, "Delete profile", self._delete, outline_danger=True,
                                         width=132, height=36)
            self.delete.pack(side="right")
        self.render()

    def _first_name(self) -> str:
        if self.profile is not None:
            return self.profile.name
        taken = {p.name.casefold() for p in self._setup.profiles}
        return next((n for n in ("Desktop", "Cinema") if n.casefold() not in taken), "")

    def _displays(self) -> list[DisplayInfo]:
        """In the order of the numbers on the map."""
        if self.profile is None or self.capture:
            on = active_layout(self._setup)
            chosen = self._primary if any(d.id == self._primary for d in on) else None
            return [DisplayInfo(d.id, d.name, d.x, d.y, d.width, d.height,
                                primary=d.primary if chosen is None else d.id == chosen) for d in on]
        return profile_layout(self._setup, self.profile, self._primary)

    def render(self) -> None:
        shown = self._displays()
        draw_map(self._window, self.map, shown)
        names = [ProfilesPage._numbered(n, d) for n, d in enumerate(shown, start=1)]
        main = next((n for n, d in zip(names, shown, strict=True) if d.primary), None)
        self.primary.configure(values=names or [""], state="normal" if len(names) > 1 else "disabled")
        self.primary.set(f"Default primary display: {main}" if main else "No display to choose")
        self.primary.pack(fill="x", pady=(8, 0), before=self.list)
        ids = {d.id for d in shown}
        off = [t.nickname or t.name for t in self._setup.targets if t.id not in ids]
        lines = [f"{name} · {'Primary' if d.primary else 'On'}" for name, d in zip(names, shown, strict=True)]
        lines += [f"{name} · Off" for name in off]
        if self.profile is not None and not self.capture and self.profile.missing:
            lines.append(describe(self._setup, self.profile))
        self.list.configure(text="\n".join(lines))
        self._window.wrap_lines()

    def _choose(self, choice: str) -> None:
        shown = self._displays()
        self._primary = next(d.id for n, d in enumerate(shown, start=1)
                             if ProfilesPage._numbered(n, d) == choice)
        self.render()

    def _set_capture(self, on: bool) -> None:
        self.capture = on
        self.render()

    def _confirm(self) -> None:
        page, profile = self._page, self.profile
        if self.confirm.cget("state") != "normal":
            return
        if self._trying:
            assert profile is not None
            page.close_view("try")
            page.try_layout(SetDisplayConfigMessage("profile", profile.id, self._setup.revision, self._primary))
            return
        try:
            name = profile_name(self.name.get())
        except ValueError:
            self._wrong(f"Enter a name with 1 to {MAX_PROFILE_NAME_LEN} characters.")
            return
        shown = {d.id for d in self._displays()}
        self._send(DisplayProfileSaveMessage(
            "pc", self._setup.revision, name, None if profile is None else profile.id,
            self._primary if self._primary in shown else None, self.capture))

    def _delete(self) -> None:
        profile = self.profile
        if profile is not None and messagebox.askyesno(
                "PcRemote", f"Delete {profile.name}?\n\nThe active layout stays as it is.",
                icon="warning", default="no", parent=self._window.root):
            self._send(DisplayProfileDeleteMessage("pc", profile.id))

    def _send(self, request: DisplaySetupRequest) -> None:
        def answered(result: str | None) -> None:
            page = self._page
            if page.view is not self:
                return
            if result == "ok":
                page.close_view()
                page.say("Profile saved." if isinstance(request, DisplayProfileSaveMessage) else "Profile deleted.")
                return
            if page.setup is not None:
                self._setup = page.setup  # what the next try is about
            self._window._enable(self.confirm, True)
            self.render()
            self._wrong(result_text(result, saving=True))

        self._window._enable(self.confirm, False)
        self._page.ask(request, answered)

    def _wrong(self, text: str) -> None:
        self.message.configure(text=text)
        self._window.wrap_lines()
