"""The Approved apps page of the PC window (M8.6): which programs the phone may open.

A new entry has every permission off. Changing what it starts takes its permissions away again.
"""
from __future__ import annotations

import ntpath
from collections.abc import Callable
from dataclasses import replace
import tkinter as tk
from tkinter import filedialog, messagebox
from typing import TYPE_CHECKING, Any

import customtkinter as ctk  # type: ignore[import-not-found, import-untyped, unused-ignore]

from .apps import DEFAULT_LABEL, MAX_APPS, PRESETS, SOUND_SETTINGS, AppEntry, find_app, presets_for
from .config import ServerConfig
from .gui_page import SubPage

if TYPE_CHECKING:
    from .gui_window import PcRemoteWindow

LIST_HINT = ("The phone sees only the name and icon. It can't choose a file, add a parameter or "
             "change this list.")
NO_WINDOWS = "Only available on Windows."
PIN_OFF = "Require PIN is off. Apps are unavailable."
SWITCH = "A phone with the PIN can open the apps that you allow below."
PRESET_HINT = "Fixed options only. They count when the app is started, not when it is already open."
PROJECT_PRESET_HINT = "The phone can't choose another folder."
PROJECT_HINT = "VS Code still asks whether you trust the folder."
CHOOSE = "Choose an installed app..."


PROBLEMS = {"missing": "Not found on this PC. Edit or remove it.",
            "changed": "Something else is at this place now. Edit and approve it again."}


def summary(cfg: ServerConfig, supported: bool) -> str:
    if not supported:
        return NO_WINDOWS
    if not cfg.auth_enabled:
        return PIN_OFF
    if not cfg.launcher_enabled:
        return "Off. The phone can't open apps."
    count = sum(app.allowed for app in cfg.apps)
    return "On, but no app is allowed yet." if not count else (
        f"The phone can open {count} app{'s' if count > 1 else ''}.")


def permissions(app: AppEntry) -> str:
    if not app.allowed:
        return "Not allowed"
    return ("Home + Tailscale" if app.remote else "Home only") + ("" if app.pin else " · not as a favorite")


class AppsPage(SubPage):
    def __init__(self, window: PcRemoteWindow, settings: Any) -> None:
        super().__init__(window, settings, icon="apps", title="Approved apps")
        self.supported = window.actions.files is not None
        content = self._card(self.frame)
        self.switch = window._switch_row(
            content, "apps", "Allow phone to open apps", "", self._cfg.launcher_enabled, self._set_enabled)
        window._line(content, LIST_HINT, gap=6)
        self.card = self._card(self.frame, gap=9)
        top = self._gw._frame(self.card)
        top.pack(fill="x")
        self.picker: Any = None
        self.add = window._button(top, "Manual", lambda: self.edit(None), width=72, height=32)
        self.add.pack(side="right", padx=(8, 0))
        self.find = window._button(top, "Find apps", self.find_apps, width=98, height=32, icon="plus")
        self.find.pack(side="right", padx=(4, 0))
        self.count = window._line(top, "", window.f_section, inset=190)
        self.allow_hint = window._line(
            self.card,
            "Newly added apps start off — flip a row's switch to allow launch immediately, "
            "or click Edit for favorites & Tailscale.",
            gap=4,
        )
        self.rows: Any = None
        self.row_buttons: dict[tuple[str, str], Any] = {}
        self.row_switches: dict[str, Any] = {}
        self._shown: tuple[AppEntry, ...] | None = None
        self._problems: dict[str, str] = {}
        self.editor: AppEditor | None = None
        self.render()

    def render(self) -> None:
        cfg, usable = self._cfg, self.supported and self._cfg.auth_enabled
        self.summary.configure(text=summary(cfg, self.supported))
        self._window._enable(self.switch, usable)
        if usable and cfg.launcher_enabled:
            self.switch.select()
        else:
            self.switch.deselect()
        self.switch.detail.configure(
            text=NO_WINDOWS if not self.supported else SWITCH if cfg.auth_enabled else PIN_OFF)
        self._window._enable(self.add, self.supported and len(cfg.apps) < MAX_APPS)
        self._window._enable(self.find, self.supported and len(cfg.apps) < MAX_APPS)
        self.count.configure(text=f"{len(cfg.apps)} of {MAX_APPS} apps")
        if self._shown != cfg.apps:
            self._shown = cfg.apps
            self._problems = self._window.actions.app_problems() if self.visible else {}
            self._show_rows()

    def open(self) -> None:
        self._shown = None  # look again whether the programs are still there
        super().open()
        self.render()

    def _set_enabled(self, on: bool) -> None:
        self._window.actions.set_launcher_enabled(on)
        self._window._render_pin()

    def _show_rows(self) -> None:
        gw, window = self._gw, self._window
        if self.rows is not None:
            window.forget_lines(self.rows)
            self.rows.destroy()
        self.row_buttons.clear()
        self.row_switches.clear()
        self.rows = gw._frame(self.card)
        self.rows.pack(fill="x")
        apps = self._cfg.apps
        if not apps:
            window._line(self.rows, "Nothing yet. Add a browser, a player or Sound settings.", gap=8)
        for place, app in enumerate(apps):
            row = gw._frame(self.rows)
            row.pack(fill="x", pady=(8, 0))
            window._icon_label(row, app.icon, gw.LOGO_ICON if app.allowed else gw.MUTED, 18, 20, 20).pack(
                side="left", padx=(0, 8))
            for key, text, icon, width, action in (
                    ("edit", "Edit", None, 48, lambda a=app: self.edit(a)),
                    ("down", "", "chevdown", 28, lambda a=app: self._move(a, 1)),
                    ("up", "", "chevup", 28, lambda a=app: self._move(a, -1))):
                button = window._button(row, text, action, width=width, height=30, icon=icon)
                button.pack(side="right", padx=(4, 0))
                self.row_buttons[app.id, key] = button
            window._enable(self.row_buttons[app.id, "up"], place > 0)
            window._enable(self.row_buttons[app.id, "down"], place < len(apps) - 1)
            wrong = self._problems.get(app.id)
            sw_var = tk.IntVar(master=row, value=int(app.allowed))
            allow_sw = ctk.CTkSwitch(
                row, text="", width=40, height=28, switch_width=38, switch_height=21,
                border_width=2, button_length=0, border_color="transparent",
                progress_color=gw.ACCENT, fg_color=gw.SWITCH_OFF,
                button_color=gw.ON_SELECTED if app.allowed else gw.MUTED,
                button_hover_color=gw.TEXT, variable=sw_var,
                command=lambda a=app, v=sw_var: self._toggle_allowed(a, bool(v.get())),
            )
            allow_sw._text_label.grid_remove()
            allow_sw._canvas.grid(columnspan=3)
            allow_sw.pack(side="right", padx=(6, 4))
            if wrong or not self.supported:
                allow_sw.configure(state="disabled", fg_color=gw.DISABLED_TRACK,
                                   progress_color=gw.DISABLED_TRACK, button_color=gw.DISABLED)
            else:
                window._keyboard(allow_sw, allow_sw.toggle, row)
            self.row_switches[app.id] = allow_sw
            texts = gw._frame(row)
            texts.pack(fill="x", expand=True)
            window._line(texts, app.name, window.f_bold, inset=214)
            window._line(texts, PROBLEMS[wrong] if wrong else permissions(app), gap=2, inset=214,
                         color=gw.WARNING if (wrong or not app.allowed) else None)
        window.wrap_lines()

    def _toggle_allowed(self, app: AppEntry, allow: bool) -> None:
        sw = self.row_switches.get(app.id)
        draft = replace(app, allowed=allow, remote=app.remote if allow else False)
        try:
            self._window.actions.save_app(draft, app)
        except (OSError, ValueError) as exc:
            if sw is not None:
                (sw.deselect if allow else sw.select)()
                self._window._error(sw, f"Could not update {app.name}\n{exc}")
            return
        self._window._render_pin()

    def _move(self, app: AppEntry, step: int) -> None:
        button = self.row_buttons[app.id, "up" if step < 0 else "down"]
        try:
            self._window.actions.move_app(app.id, step)
        except (OSError, ValueError) as exc:
            self._window._error(button, f"Could not change the order\n{exc}")
            return
        self.render()
        for key in ("up", "down") if step < 0 else ("down", "up"):  # keep the keyboard where it was
            if self.row_buttons[app.id, key].cget("state") == "normal":
                self.row_buttons[app.id, key]._canvas.focus_set()
                break

    def find_apps(self) -> None:
        from .gui_picker import AppPicker

        self.frame.grid_remove()
        self.picker = AppPicker(self)
        self.picker.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        self._window.wrap_lines()
        self.picker.search._entry.focus_set()

    def close_picker(self) -> None:
        picker, self.picker = self.picker, None
        self._window.forget_lines(picker.frame)
        picker.frame.destroy()
        self.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        self._window._render_pin()
        self.find._canvas.focus_set()

    def edit(self, app: AppEntry | None) -> None:
        self.editor = AppEditor(self, app)
        self.frame.grid_remove()
        self.editor.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        self._window.wrap_lines()
        self.editor.name._entry.focus_set()

    def close_editor(self, app: AppEntry | None = None) -> None:
        editor, self.editor = self.editor, None
        if editor is None:
            return
        self._window.forget_lines(editor.frame)
        editor.frame.destroy()
        self.frame.grid(row=1, column=0, sticky="ew")
        self._window.scroll._parent_canvas.yview_moveto(0)
        self._window._render_pin()
        button = self.row_buttons.get((app.id, "edit")) if app is not None else None
        (button or self.add)._canvas.focus_set()

    def escape(self) -> None:
        if self.picker is not None:
            self.close_picker()
        elif self.editor is not None:
            self.close_editor(self.editor.before)
        else:
            self.close()


class AppEditor:
    """One entry. Nothing is saved before Approve."""

    def __init__(self, page: AppsPage, before: AppEntry | None) -> None:
        gw, window = page._gw, page._window
        self._gw, self._page, self._window, self.before = gw, page, window, before
        self.draft = before or AppEntry("draft", "", "")
        self.frame = gw._frame(window.scroll)
        self.back, _ = page._top(self.frame, "Edit app" if before else "Add app",
                                 lambda: page.close_editor(self.before))
        content = page._card(self.frame)
        self.menu: Any = None
        if before is None:
            self._suggestions = {app.name: app for app in window.actions.suggested_apps()
                                 if app.target.casefold() not in {a.target.casefold() for a in page._cfg.apps}}
            self.menu = page._option_menu(content, [CHOOSE, *self._suggestions], self._suggested)
            self.menu.pack(fill="x", pady=(0, 4))
        window._line(content, "Name on the phone", window.f_bold, gap=4)
        self.name = ctk.CTkEntry(content, height=32, corner_radius=7, font=window.f_body, fg_color=gw.CONTROL,
                                 border_color=gw.BORDER, text_color=gw.TEXT)
        self.name.insert(0, self.draft.name)
        self.name.pack(fill="x", pady=(6, 0))
        self.program = self._path_row(content, "Program", self._browse_program)
        self.details = gw._frame(content)  # not for Sound settings
        self.folder = self._path_row(self.details, "Working directory (optional)", self._browse_folder,
                                     clear=lambda: self._change(folder=""))
        window._line(self.details, "Start options", window.f_bold, gap=10)
        self.preset = page._option_menu(self.details, [DEFAULT_LABEL], self._choose_preset)
        self.preset.pack(fill="x", pady=(6, 0))
        self.preset_hint = window._line(self.details, PRESET_HINT, gap=4)
        self.project_box = gw._frame(self.details)
        self.project = self._path_row(self.project_box, "Project folder", self._browse_project)
        window._line(self.project_box, PROJECT_HINT, gap=2)

        self.permissions = page._card(self.frame, gap=9)
        self.sw_allowed = window._switch_row(
            self.permissions, "shield", "Allow launch", "", self.draft.allowed,
            lambda on: self._permit(allowed=on))
        self.sw_pin = window._switch_row(
            self.permissions, "apps", "Allow as a favorite", "The phone can show it on its Controls page.",
            self.draft.pin, lambda on: self._permit(pin=on))
        self.sw_remote = window._switch_row(
            self.permissions, "route", "Allow over Tailscale",
            "Also needs Approved apps on the Tailscale page.", self.draft.remote,
            lambda on: self._permit(remote=on))
        buttons = gw._frame(self.frame)
        buttons.pack(fill="x", pady=(9, 0))
        self.approve = window._button(buttons, "Approve", self._approve, primary=True, height=36, width=132)
        self.approve.pack(side="left")
        self.remove: Any = None
        if before is not None:
            self.remove = window._button(buttons, "Remove approval", self._remove, outline_danger=True,
                                         width=142, height=36)
            self.remove.pack(side="right")
        self.render()

    def _path_row(self, parent: Any, title: str, browse: Callable[[], None],
                  clear: Callable[[], None] | None = None) -> Any:
        window = self._window
        row = self._gw._frame(parent)
        row.pack(fill="x", pady=(10, 0))
        button = window._button(row, "Browse", browse, width=72, height=30)
        button.pack(side="right", padx=(8, 0))
        inset = 84
        if clear is not None:
            clear_button = window._button(row, "Clear", clear, width=60, height=30)
            clear_button.pack(side="right", padx=(8, 0))
            inset += 68
        texts = self._gw._frame(row)
        texts.pack(fill="x", expand=True)
        window._line(texts, title, window.f_bold, inset=inset)
        value = window._line(texts, "", gap=2, inset=inset)
        value.button = button
        return value

    # -- changes -----------------------------------------------------------------

    def _change(self, **changes: str) -> None:
        """Something else would be started, so the owner has to allow it again."""
        draft = replace(self.draft, **changes)  # type: ignore[arg-type]
        if draft.starts != self.draft.starts:
            draft = replace(draft, allowed=False, remote=False)
        self.draft = draft
        self.render()

    def _permit(self, **changes: bool) -> None:
        self.draft = replace(self.draft, **changes)  # type: ignore[arg-type]
        if not self.draft.allowed:
            self.draft = replace(self.draft, remote=False)
        self.render()

    def _set_target(self, target: str, name: str) -> None:
        old = self.name.get().strip()
        if not old or old == self.draft.name:  # not typed by the owner
            self.name.delete(0, "end")
            self.name.insert(0, name[:32])
        self.draft = replace(self.draft, name=name[:32])
        self._change(target=target, folder="", preset="", project="")

    def _suggested(self, name: str) -> None:
        app = self._suggestions.get(name)
        if app is not None:
            self._set_target(app.target, app.name)

    def _browse_program(self) -> None:
        path = filedialog.askopenfilename(parent=self._window.root, title="Choose a program",
                                          filetypes=[("Programs", "*.exe")])
        if path:
            target = ntpath.normpath(path)
            self._set_target(target, ntpath.splitext(ntpath.basename(target))[0])

    def _browse_folder(self) -> None:
        path = filedialog.askdirectory(parent=self._window.root, title="Choose the working directory")
        if path:
            self._change(folder=ntpath.normpath(path))

    def _browse_project(self) -> None:
        path = filedialog.askdirectory(parent=self._window.root, title="Choose the project folder")
        if path:
            self._change(project=ntpath.normpath(path))

    def _choose_preset(self, label: str) -> None:
        key = next((k for k in presets_for(self.draft.target) if PRESETS[k].label == label), "")
        keep = bool(key) and PRESETS[key].project
        self._change(preset=key, project=self.draft.project if keep else "")

    # -- result ------------------------------------------------------------------

    def _approve(self) -> None:
        draft = replace(self.draft, name=self.name.get())
        try:
            saved = self._window.actions.save_app(draft, self.before)
        except (OSError, ValueError) as exc:
            self._window._error(self.approve, f"This app was not approved\n{exc}")
            return
        self._page.close_editor(saved)

    def _remove(self) -> None:
        before = self.before
        if before is None or not messagebox.askyesno(
                "PcRemote", f"Remove {before.name}?\n\nThis also removes it from the phone's favorites.",
                icon="warning", default="no", parent=self._window.root):
            return
        try:
            self._window.actions.remove_app(before.id)
        except (OSError, ValueError) as exc:
            self._window._error(self.remove, f"Could not remove this app\n{exc}")
            return
        self._page.close_editor()

    def render(self) -> None:
        draft, window = self.draft, self._window
        self.program.configure(text="Windows Sound settings" if draft.target == SOUND_SETTINGS
                               else draft.target or "No program chosen yet.")
        if draft.target and draft.is_program:
            self.details.pack(fill="x")
        else:
            self.details.pack_forget()
        self.folder.configure(text=draft.folder or "The program's own folder")
        labels = [DEFAULT_LABEL, *(PRESETS[key].label for key in presets_for(draft.target))]
        self.preset.configure(values=labels, state="normal" if len(labels) > 1 else "disabled")
        self.preset.set(PRESETS[draft.preset].label if draft.preset else DEFAULT_LABEL)
        project = bool(draft.preset) and PRESETS[draft.preset].project
        self.preset_hint.configure(text="This program has none." if len(labels) == 1 else
                                   PROJECT_PRESET_HINT if project else PRESET_HINT)
        if project:
            self.project_box.pack(fill="x")
        else:
            self.project_box.pack_forget()
        self.project.configure(text=draft.project or "No folder chosen yet.")
        for switch, on in ((self.sw_allowed, draft.allowed), (self.sw_remote, draft.remote and draft.allowed)):
            (switch.select if on else switch.deselect)()
        before = self.before and find_app(self._page._cfg.apps, self.before.id)
        changed = bool(before and before.allowed and before.starts != draft.starts and not draft.allowed)
        self.sw_allowed.detail.configure(
            text="Something else would be started now. Allow it again if that is right." if changed else
            "The phone can open it." if draft.allowed else "Off: the phone doesn't see this app.",
            text_color=self._gw.WARNING if changed else self._gw.MUTED)
        window._enable(self.sw_remote, draft.allowed)
        self.approve.configure(text="Approve" if draft.allowed else "Save")
