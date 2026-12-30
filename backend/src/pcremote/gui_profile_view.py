"""One display profile in the PC window (M8.7): new, edited, or the preview before it is tried.

``ProfilesPage`` (``gui_profiles.py``) opens it and talks to the server.
"""
from __future__ import annotations

from tkinter import messagebox
from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from .desktop import DISPLAY_RESCUE
from .display_profiles import ALL
from .gui_display import draw_map
from .protocol import (
    MAX_PROFILE_NAME_LEN,
    DisplayInfo,
    DisplayProfileDeleteMessage,
    DisplayProfileSaveMessage,
    DisplaySetupMessage,
    DisplaySetupRequest,
    ProfileInfo,
    SetDisplayConfigMessage,
    profile_name,
)

if TYPE_CHECKING:
    from .gui_profiles import ProfilesPage

NOT_READY = "PcRemote can't read the displays now. Is its server running?"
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


def numbered(n: int, display: DisplayInfo) -> str:
    """As on the map."""
    return f"{n} · {display.name}"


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
        names = [numbered(n, d) for n, d in enumerate(shown, start=1)]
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
                             if numbered(n, d) == choice)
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
