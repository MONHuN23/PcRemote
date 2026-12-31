"""Does an open window belong to an approved app? The same rules for opening an app and for the list.

A program is known by its full path, never by its name, icon or caption. Only a VS Code project is
also told by its caption, because one program shows them all.
"""
from __future__ import annotations

import ntpath
from collections.abc import Callable, Iterable

from .apps import EDITORS, SOUND_SETTINGS, AppEntry

# Store apps have no window of their own: Windows shows them in a frame that names the app.
FRAME_HOST = "applicationframehost.exe"
STORE_APPS = {
    "calc.exe": "microsoft.windowscalculator_8wekyb3d8bbwe!app",
    SOUND_SETTINGS: "windows.immersivecontrolpanel_cw5n1h2txyewy!microsoft.windows.immersivecontrolpanel",
}


def is_frame(path: str) -> bool:
    return ntpath.basename(path).casefold() == FRAME_HOST


def belongs(entry: AppEntry, path: str, title: Callable[[], str],
            app_id: Callable[[], str | None]) -> bool | None:
    """``app_id``: of a Store app's frame, None if Windows doesn't say. None: can't tell."""
    store_app = STORE_APPS.get(entry.program if entry.is_program else entry.target)
    if store_app is not None and is_frame(path):
        known = app_id()
        return None if known is None else known.casefold() == store_app
    if not entry.is_program or path.casefold() != entry.target.casefold():
        return False
    return not entry.project or shows_project(title(), entry)


def shows_project(title: str, entry: AppEntry) -> bool:
    """VS Code's own title form: ``<file> - <folder> - Visual Studio Code``. Only a hint: another
    folder may have the same name."""
    folder = ntpath.basename(entry.project.rstrip("\\"))
    ending = f"{folder} - {EDITORS[entry.program]}"
    return bool(folder) and (title == ending or title.endswith(f" - {ending}"))


def program_names(entries: Iterable[AppEntry]) -> dict[str, str]:
    """The owner's own names for programs, by path in lower case. Only where one entry stands for the
    program: a project is one window of it, and two entries can't both be right."""
    names: dict[str, list[str]] = {}
    for entry in entries:
        if entry.is_program and not entry.project:
            names.setdefault(entry.target.casefold(), []).append(entry.name)
    return {path: found[0] for path, found in names.items() if len(found) == 1}
