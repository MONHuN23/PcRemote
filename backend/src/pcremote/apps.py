"""The programs that the owner approved for the phone (M8.6): what they are, and what may be one.

Nothing here starts anything. The phone only ever sees ``id``, ``name`` and ``icon``.
"""
from __future__ import annotations

import logging
import ntpath
import re
import secrets
from collections.abc import Iterable
from dataclasses import asdict, dataclass, fields, replace
from typing import Any, Protocol

log = logging.getLogger("pcremote.apps")

MAX_APPS = 12
MAX_APP_NAME_LEN = 32
MAX_PATH_LEN = 1024
SOUND_SETTINGS = "ms-settings:sound"  # the one target that isn't a program; never read from a file

# Exact package family + manifest application ID. Never accept arbitrary shell destinations.
PACKAGED = {
    "Microsoft.WindowsCalculator_8wekyb3d8bbwe!App": "calculator",
    "Microsoft.WindowsNotepad_8wekyb3d8bbwe!App": "editor",
    "Microsoft.Paint_8wekyb3d8bbwe!App": "app",
    "Microsoft.Windows.Photos_8wekyb3d8bbwe!App": "app",
    "Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic": "player",
    "SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify": "player",
    "OpenAI.ChatGPT-Desktop_2p2nqsd0c76g0!ChatGPT": "app",
    "OpenAI.Codex_2p2nqsd0c76g0!App": "app",
}

BROWSERS = frozenset({"brave.exe", "chrome.exe", "msedge.exe", "firefox.exe", "opera.exe", "vivaldi.exe"})
CHROMIUM = BROWSERS - {"firefox.exe"}
PLAYERS = frozenset({"vlc.exe", "spotify.exe", "mpc-hc.exe", "mpc-hc64.exe", "mpc-be64.exe",
                     "potplayermini64.exe", "wmplayer.exe", "mpv.exe", "kodi.exe", "plex.exe"})
# Program -> how its window title ends.
EDITORS = {"code.exe": "Visual Studio Code", "code - insiders.exe": "Visual Studio Code - Insiders"}

# Programs that run other programs or scripts. One of them would turn an approved entry into
# something the owner didn't look at.
INTERPRETERS = frozenset({
    "cmd.exe", "powershell.exe", "powershell_ise.exe", "pwsh.exe", "wscript.exe", "cscript.exe",
    "mshta.exe", "rundll32.exe", "regsvr32.exe", "msiexec.exe", "msbuild.exe", "installutil.exe",
    "wsl.exe", "wslhost.exe", "bash.exe", "sh.exe", "git-bash.exe", "mintty.exe", "wt.exe",
    "windowsterminal.exe", "openconsole.exe", "conhost.exe", "python.exe", "pythonw.exe", "py.exe",
    "pyw.exe", "node.exe", "java.exe", "javaw.exe", "perl.exe", "ruby.exe", "php.exe",
    "autohotkey.exe", "autohotkey64.exe", "runas.exe", "forfiles.exe", "schtasks.exe", "at.exe",
    "wmic.exe", "reg.exe", "regedit.exe", "certutil.exe", "bitsadmin.exe", "mmc.exe",
    "explorer.exe", "pcremote.exe",
})


@dataclass(frozen=True)
class Preset:
    """Fixed start parameters. They count only when the program is started, not brought forward."""

    label: str
    arguments: tuple[str, ...]
    programs: frozenset[str]
    project: bool = False  # the project folder comes last


PRESETS = {
    "new_window": Preset("New window", ("--new-window",), CHROMIUM),
    "fullscreen": Preset("Fullscreen", ("--fullscreen",), frozenset({"vlc.exe"})),
    "project": Preset("Open project folder", (), frozenset(EDITORS), project=True),
    "project_new_window": Preset("Open project in new window", ("--new-window",),
                                 frozenset(EDITORS), project=True),
}
DEFAULT_LABEL = "Default"


class AppError(ValueError):
    """The owner can't approve this; the text says why."""


@dataclass(frozen=True)
class AppEntry:
    id: str
    name: str
    target: str  # real program path, fixed package ID or SOUND_SETTINGS
    folder: str = ""  # working directory; "": the program's own folder
    preset: str = ""  # a key of PRESETS, "": no parameters
    project: str = ""  # only for presets with a project folder
    identity: str = ""  # what the program was when it was approved
    allowed: bool = False  # Allow launch
    pin: bool = True  # may be one of the phone's favorites
    remote: bool = False  # Allow over Tailscale

    @property
    def is_program(self) -> bool:
        return self.target != SOUND_SETTINGS and self.target not in PACKAGED

    @property
    def can_switch(self) -> bool:
        """It has windows of its own that can be brought forward without starting it. Settings and an
        editor with a project keep to one copy of themselves and are always asked."""
        return self.is_program and not self.project

    @property
    def program(self) -> str:
        return ntpath.basename(self.target).casefold()

    @property
    def icon(self) -> str:
        if not self.is_program:
            return PACKAGED.get(self.target, "sound")
        name = self.program
        if name in BROWSERS:
            return "browser"
        if name in PLAYERS:
            return "player"
        return "calculator" if name == "calc.exe" else "editor" if name in EDITORS else "app"

    @property
    def arguments(self) -> tuple[str, ...]:
        """Everything after the program's path. No part of it ever comes from the phone."""
        if not self.preset:
            return ()
        preset = PRESETS[self.preset]
        return (*preset.arguments, self.project) if preset.project else preset.arguments

    @property
    def starts(self) -> tuple[str, ...]:
        """What the approval is about. Another value needs a new one."""
        return self.target, self.folder, self.preset, self.project


class PcFiles(Protocol):
    """Read-only questions about this PC's files (``win32_files.py``)."""

    def real_path(self, path: str) -> str:
        """Where ``path`` really leads, with every link and short name resolved. OSError: nowhere."""

    def is_fixed_drive(self, path: str) -> bool: ...

    def is_file(self, path: str) -> bool: ...

    def is_folder(self, path: str) -> bool: ...

    def identity(self, path: str) -> str:
        """The same after an update of the program, another one for another program."""


def new_id() -> str:
    return secrets.token_hex(8)


def clean_name(name: str) -> str:
    text = " ".join(name.split())
    if not text or len(text) > MAX_APP_NAME_LEN or not text.isprintable():
        raise AppError(f"Enter a name with 1 to {MAX_APP_NAME_LEN} characters.")
    return text


def presets_for(target: str) -> list[str]:
    name = ntpath.basename(target).casefold()
    return [key for key, preset in PRESETS.items() if name in preset.programs]


def _check_path(path: str, what: str) -> None:
    """A plain path on a drive: no network share, device path, stream or way up."""
    drive, rest = ntpath.splitdrive(path)
    if (len(path) > MAX_PATH_LEN or not re.fullmatch(r"[A-Za-z]:", drive) or not rest.startswith("\\")
            or re.search(r'[/:*?"<>|\x00-\x1f]', rest) or ".." in rest.split("\\")
            or not path.isprintable()):
        raise AppError(f"{what} must be on a drive of this PC.")


def check_entry(entry: AppEntry) -> AppEntry:
    """Raise AppError unless ``entry`` is well formed. Doesn't look at the disk."""
    if not re.fullmatch(r"[a-zA-Z0-9-]{1,64}", entry.id) or clean_name(entry.name) != entry.name:
        raise AppError("The entry has no valid ID or name.")
    if not entry.is_program:
        if any(entry.starts[1:]):
            raise AppError("This Windows app has no start options.")
        return entry
    if not entry.target:
        raise AppError("Choose a program first.")
    _check_path(entry.target, "The program")
    if not entry.program.endswith(".exe"):
        raise AppError("Choose a program (.exe). Shortcuts, scripts and documents can't be approved.")
    if entry.program in INTERPRETERS:
        raise AppError("This program can run other programs or scripts, so it can't be approved.")
    if entry.folder:
        _check_path(entry.folder, "The working directory")
    if entry.preset and entry.preset not in presets_for(entry.target):
        raise AppError("This start option doesn't belong to this program.")
    if bool(entry.project) != (bool(entry.preset) and PRESETS[entry.preset].project):
        raise AppError("Choose the project folder.")
    if entry.project:
        _check_path(entry.project, "The project folder")
    return entry


def problem(entry: AppEntry, files: PcFiles) -> str | None:
    """Is what the owner approved still there? None, ``missing`` or ``changed``. May block."""
    if not entry.is_program:
        return None
    folders = [path for path in (entry.folder, entry.project) if path]
    for path in (entry.target, *folders):
        try:
            real = files.real_path(path)
        except OSError:
            return "missing"
        if real.casefold() != path.casefold() or not files.is_fixed_drive(path):
            return "changed"  # a link leads somewhere else now
    if not files.is_file(entry.target) or not all(map(files.is_folder, folders)):
        return "missing"
    try:
        return None if entry.identity and files.identity(entry.target) == entry.identity else "changed"
    except OSError:
        return "changed"


def approve(draft: AppEntry, files: PcFiles, before: AppEntry | None = None) -> AppEntry:
    """``draft`` as the owner sees and confirms it: real paths, today's program, and a new ID if
    it starts anything else than ``before``. May block; raises AppError."""
    draft = check_entry(replace(draft, id=before.id if before else new_id(), name=clean_name(draft.name),
                                target=draft.target.strip(), folder=draft.folder.strip(),
                                project=draft.project.strip()))
    if draft.is_program:
        def real(path: str, what: str) -> str:
            if not path:
                return ""
            try:
                found = files.real_path(path)
            except OSError as exc:
                raise AppError(f"{what} was not found, or it is only a link to an app.") from exc
            return found if found.casefold() != path.casefold() else path

        draft = check_entry(replace(
            draft, target=real(draft.target, "The program"),
            folder=real(draft.folder, "The working directory"),
            project=real(draft.project, "The project folder")))
        try:
            draft = replace(draft, identity=files.identity(draft.target))
        except OSError as exc:
            raise AppError("The program can't be read.") from exc
        wrong = problem(draft, files)
        if wrong is not None:
            raise AppError("The program and its folders must exist on a built-in drive of this PC.")
    if before is not None and (draft.starts, draft.identity) != (before.starts, before.identity):
        draft = replace(draft, id=new_id())
    return draft


def find_app(apps: Iterable[AppEntry], app_id: str) -> AppEntry | None:
    return next((app for app in apps if app.id == app_id), None)


def read_apps(value: Any) -> tuple[AppEntry, ...]:
    """The saved list. An entry that isn't valid is dropped, never repaired."""
    if not isinstance(value, (list, tuple)):
        log.warning("Ignoring apps: expected a list")
        return ()
    apps: list[AppEntry] = []
    for item in value:
        try:
            entry = check_entry(_read_entry(item))
        except (AppError, TypeError):
            continue
        if find_app(apps, entry.id) is None and len(apps) < MAX_APPS:
            apps.append(entry)
    if len(apps) != len(value):
        log.warning("Ignoring %d invalid, duplicate or excess apps", len(value) - len(apps))
    return tuple(apps)


def _read_entry(item: Any) -> AppEntry:
    if isinstance(item, AppEntry):
        return item
    if not isinstance(item, dict):
        raise TypeError("not an object")
    known = {f.name: item[f.name] for f in fields(AppEntry) if f.name in item}
    if any(not isinstance(value, bool if name in ("allowed", "pin", "remote") else str)
           for name, value in known.items()):
        raise TypeError("wrong type")
    return AppEntry(**known)


def apps_to_json(apps: Iterable[AppEntry]) -> list[dict[str, Any]]:
    return [asdict(app) for app in apps]
