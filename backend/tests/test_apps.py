"""Approved apps (M8.6), the owner's side: what may be approved, how it is saved, what is refused.

The files are a fake PC, except in the last part, which only reads real ones on Windows.
"""
from __future__ import annotations

import json
import os
import subprocess
import sys
from dataclasses import replace
from pathlib import Path
from typing import Any

import pytest

from pcremote import config as cfgmod
from pcremote.apps import (
    MAX_APPS,
    PRESETS,
    SOUND_SETTINGS,
    AppEntry,
    AppError,
    approve,
    apps_to_json,
    check_entry,
    problem,
    read_apps,
)
from pcremote.config import ServerConfig, config_from_dict, config_to_dict
from pcremote.desktop import SettingsActions
from pcremote.win32_files import suggested_apps

BRAVE = r"C:\Program Files\Brave\brave.exe"
VLC = r"C:\Program Files\VideoLAN\VLC\vlc.exe"
CODE = r"C:\Users\Jani\AppData\Local\Programs\Microsoft VS Code\Code.exe"
ODD = r"D:\Játékok és zene\Kis lejátszó 2\Lejátszó.exe"
PROJECT = r"D:\Munka\Két szó"


class FakePc:
    """Files by path; ``links`` lead somewhere else."""

    def __init__(self) -> None:
        self.programs = {BRAVE: "Brave", VLC: "VideoLAN", CODE: "Microsoft", ODD: "1:2"}
        self.folders = {PROJECT, r"D:\Munka", r"C:\Program Files\VideoLAN\VLC"}
        self.links: dict[str, str] = {}
        self.drives = {"C:", "D:"}

    def real_path(self, path: str) -> str:
        path = self.links.get(path, path)
        for known in (*self.programs, *self.folders):
            if known.casefold() == path.casefold():
                return known
        raise FileNotFoundError(path)

    def is_fixed_drive(self, path: str) -> bool:
        return path[:2].upper() in self.drives

    def is_file(self, path: str) -> bool:
        return path in self.programs

    def is_folder(self, path: str) -> bool:
        return path in self.folders

    def identity(self, path: str) -> str:
        return self.programs[path]


def entry(name: str = "Brave", target: str = BRAVE, **fields: Any) -> AppEntry:
    return AppEntry("draft", name, target, **fields)


# -- what may be approved ----------------------------------------------------------


@pytest.mark.parametrize("target", [
    "", "brave.exe", r"\\server\share\app.exe", r"\\?\C:\app.exe", r"\\.\C:\app.exe", r"C:app.exe",
    r"C:\a\..\b\app.exe", "C:/a/app.exe", r"C:\a\app.exe:hidden.exe", 'C:\\a\\"b".exe', "C:\\a\nb\\c.exe",
    r"C:\a\start.bat", r"C:\a\start.cmd", r"C:\a\s.ps1", r"C:\a\s.lnk", r"C:\a\s.com", r"C:\a\film.mkv",
    "https://example.com/a.exe", "ms-settings:display", "file:///C:/a.exe", "shell:AppsFolder",
    r"C:\Windows\System32\cmd.exe", r"C:\Windows\System32\WindowsPowerShell\v1.0\PowerShell.EXE",
    r"C:\Windows\System32\rundll32.exe", r"C:\Python\pythonw.exe", r"C:\Windows\explorer.exe",
])
def test_scripts_shells_links_and_remote_places_are_refused(target: str) -> None:
    pc = FakePc()
    pc.programs[target] = "x"
    with pytest.raises(AppError):
        approve(entry(target=target), pc)


@pytest.mark.parametrize("fields", [
    {"preset": "fullscreen"},  # VLC's, not Brave's
    {"preset": "project", "project": PROJECT}, {"preset": "--remote-debugging-port=1"},
    {"project": PROJECT}, {"folder": r"\\server\share"}, {"folder": r"D:\nowhere"}, {"name": " "},
    {"name": "x" * 33}, {"name": "a\u202eb"},
])
def test_options_must_fit_the_program(fields: dict[str, Any]) -> None:
    with pytest.raises(AppError):
        approve(replace(entry(), **fields), FakePc())


def test_a_new_entry_allows_nothing_by_itself() -> None:
    app = approve(entry(ODD[-12:-4], ODD), FakePc())
    assert app.target == ODD and app.identity == "1:2" and app.arguments == ()
    assert not app.allowed and not app.remote
    assert app.id != approve(entry(target=ODD), FakePc()).id  # never used twice


def test_only_what_starts_something_else_retires_the_id() -> None:
    pc = FakePc()
    app = approve(entry("VLC", VLC, allowed=True), pc)
    same = approve(replace(app, name="  Film  néző ", pin=False, remote=True), pc, app)
    assert (same.id, same.name) == (app.id, "Film néző")
    for change in ({"target": BRAVE}, {"preset": "fullscreen"}, {"folder": r"D:\Munka"}):
        assert approve(replace(app, **change), pc, app).id != app.id
    pc.programs[VLC] = "Someone else"
    assert problem(app, pc) == "changed"
    renewed = approve(app, pc, app)
    assert renewed.id != app.id and problem(renewed, pc) is None


def test_a_link_is_resolved_before_the_owner_approves_it_and_refused_afterwards() -> None:
    pc = FakePc()
    pc.links[r"C:\Short\br.exe"] = BRAVE
    app = approve(entry(target=r"C:\Short\br.exe"), pc)
    assert app.target == BRAVE
    pc.links[BRAVE] = VLC  # the folder became a junction
    assert problem(app, pc) == "changed"
    del pc.links[BRAVE], pc.programs[BRAVE]
    assert problem(app, pc) == "missing"


def test_a_removable_or_mapped_drive_is_refused() -> None:
    pc = FakePc()
    pc.drives = {"C:"}
    with pytest.raises(AppError):
        approve(entry(target=ODD), pc)
    pc.drives = {"C:", "D:"}
    app = approve(entry(target=ODD), pc)
    pc.drives = {"C:"}
    assert problem(app, pc) == "changed"


def test_project_preset_has_a_fixed_argument_vector() -> None:
    pc = FakePc()
    app = approve(entry("Két szó", CODE, preset="project", project=PROJECT, allowed=True), pc)
    assert app.arguments == (PROJECT,) and app.icon == "editor"
    new_window = approve(replace(app, preset="project_new_window"), pc, app)
    assert new_window.arguments == ("--new-window", PROJECT) and new_window.id != app.id
    other = approve(replace(app, project=r"D:\Munka"), pc, app)
    assert other.id != app.id
    for bad in ("", r"D:\Munka\nincs", r"D:\Munka --install-extension x", '"D:\\Munka"', "--wait"):
        with pytest.raises(AppError):
            approve(replace(app, project=bad), pc, app)
    pc.folders.discard(PROJECT)
    assert problem(app, pc) == "missing"


def test_presets_hold_only_plain_switches() -> None:
    for preset in PRESETS.values():
        assert all(argument.startswith("--") and "=" not in argument for argument in preset.arguments)


# -- the saved list -------------------------------------------------------------------


def test_config_round_trip_and_bad_entries() -> None:
    assert not config_from_dict({}).launcher_enabled and config_from_dict({}).apps == ()
    pc = FakePc()
    apps = (approve(entry(allowed=True, remote=True), pc), approve(entry("Zene", ODD), pc),
            approve(AppEntry("draft", "Hang", SOUND_SETTINGS), pc))
    data = json.loads(json.dumps(config_to_dict(ServerConfig(pin="1234", apps=apps, launcher_enabled=True))))
    assert config_from_dict(data).apps == apps and config_from_dict(data).launcher_enabled

    good = data["apps"][0]
    for change in ({"target": r"C:\Windows\System32\cmd.exe"}, {"allowed": 1}, {"id": "../x"}, {"id": 5},
                   {"preset": "x"}, {"name": ""}, {"target": "ms-settings:privacy"}):
        assert read_apps([{**good, **change}]) == ()
    assert read_apps([good, {**good, "name": "Másik"}, "x", None]) == (apps[0],)  # the ID is taken
    assert read_apps("x") == ()
    assert len(read_apps([{**good, "id": f"n{i}"} for i in range(20)])) == MAX_APPS
    # An entry written by hand without what the PC noted at the approval doesn't start.
    by_hand = read_apps([{"id": "x", "name": "Brave", "target": BRAVE, "allowed": True}])[0]
    assert problem(by_hand, pc) == "changed"
    for name in ("launcher_enabled", "remote_launcher_enabled"):
        with pytest.raises(cfgmod.ConfigError):
            config_from_dict({name: "yes"})


class FakeServerThread:
    def __init__(self) -> None:
        self.calls: list[str] = []

    def settings_changed(self) -> None:
        self.calls.append("settings")


def test_picker_filters_and_commits_together(tmp_path: Path) -> None:
    from pcremote.installed_apps import candidates

    pc = FakePc()
    package = "Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"
    rows = [{"name": "Böngésző", "target": BRAVE}, {"name": "Another", "target": BRAVE.lower()},
            {"name": "Reset VLC", "target": VLC}, {"name": "Calc", "id": package},
            {"name": "Bad", "target": r"\\server\bad.exe"}, {"name": "Bad", "id": "Anything!App"},
            {"name": "Bad", "target": r"C:\Windows\cmd.exe"}]
    items = candidates(pc, rows)
    assert [i.entry.target for i in items] == [BRAVE, package]
    assert items[0].matches("Öng") and items[0].matches("brave")
    path = tmp_path / "config.json"
    cfg, server = cfgmod.load_config(path), FakeServerThread()
    actions = SettingsActions(cfg, path, server, files=pc)  # type: ignore[arg-type]
    with pytest.raises(AppError):
        actions.add_installed([items[0].entry, entry(target=r"C:\gone.exe")])
    assert not cfg.apps and not server.calls
    actions.add_installed([replace(item.entry, allowed=True, remote=True) for item in items])
    assert len(server.calls) == 1 and len(cfg.apps) == 2 and cfgmod.load_config(path).apps == cfg.apps
    assert all(not a.allowed and not a.remote and a.id != "draft" for a in cfg.apps)
    with pytest.raises(AppError):
        actions.add_installed([items[0].entry])
    with pytest.raises(AppError):
        approve(entry(target=package, folder=PROJECT), pc)


def test_the_window_saves_the_list_and_tells_the_server(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    path.write_text(json.dumps({"pin": "1111", "custom": "kept"}), "utf-8")
    cfg, server, pc = cfgmod.load_config(path), FakeServerThread(), FakePc()
    actions = SettingsActions(cfg, path, server, files=pc)  # type: ignore[arg-type]
    first = actions.save_app(entry(allowed=True))
    second = actions.save_app(entry("VLC", VLC))
    actions.move_app(second.id, -1)
    actions.move_app(second.id, -1)  # already first
    actions.move_app("gone", 1)
    assert [app.name for app in cfg.apps] == ["VLC", "Brave"]
    renamed = actions.save_app(replace(first, name="Böngésző"), first)
    assert renamed.id == first.id
    saved = json.loads(path.read_text("utf-8"))
    assert saved["custom"] == "kept" and saved["apps"] == apps_to_json(cfg.apps)
    assert cfgmod.load_config(path).apps == cfg.apps
    assert len(server.calls) == 5

    del pc.programs[VLC]
    assert actions.app_problems() == {second.id: "missing"}
    actions.remove_app(second.id)
    assert cfg.apps == (renamed,)
    for number in range(MAX_APPS - 1):
        actions.save_app(entry(f"App {number}"))
    with pytest.raises(AppError):
        actions.save_app(entry("One more"))
    actions.set_launcher_enabled(True)
    actions.set_remote_launcher(True)
    assert cfg.launcher_enabled and cfgmod.load_config(path).remote_launcher_enabled


def test_a_failed_save_changes_nothing(tmp_path: Path) -> None:
    cfg, server = ServerConfig(pin="1111"), FakeServerThread()
    (tmp_path / "config.json").write_text("{", "utf-8")
    actions = SettingsActions(cfg, tmp_path / "config.json", server, files=FakePc())  # type: ignore[arg-type]
    with pytest.raises(ValueError):
        actions.save_app(entry(allowed=True))
    assert cfg.apps == () and server.calls == []
    no_windows = SettingsActions(cfg, tmp_path / "config.json", server)  # type: ignore[arg-type]
    with pytest.raises(AppError):
        no_windows.save_app(entry())
    assert no_windows.app_problems() == {} and no_windows.suggested_apps() == []


def test_suggestions_are_installed_apps_and_only_drafts(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in ("ProgramFiles", "APPDATA", "LOCALAPPDATA", "SystemRoot"):
        monkeypatch.setenv(name, "C:\\nowhere")
    pc = FakePc()
    found = suggested_apps(pc, {"brave.exe": BRAVE, "vlc.exe": r"C:\gone\vlc.exe",
                                "chrome.exe": VLC}.get)  # not what it claims to be
    assert [app.name for app in found] == ["Brave", "Sound settings"]
    assert not any(app.allowed or app.identity for app in found)
    monkeypatch.setenv("ProgramFiles", r"C:\Program Files")  # Windows didn't register it, but it is there
    assert [app.name for app in suggested_apps(pc, {}.get)] == ["VLC", "Sound settings"]


# -- real Windows, reading only ---------------------------------------------------------


@pytest.mark.skipif(sys.platform != "win32", reason="Windows file checks")
def test_real_windows_files(tmp_path: Path) -> None:
    from pcremote.win32_files import Win32Files

    files = Win32Files()
    calc = os.path.expandvars(r"%SystemRoot%\System32\calc.exe")
    if os.path.isfile(calc):  # not on every server edition
        app = approve(entry("Calculator", calc), files)
        assert problem(app, files) is None and "Microsoft" in app.identity
    notepad = os.path.expandvars(r"%SystemRoot%\System32\notepad.exe")
    assert files.identity(notepad).startswith("Microsoft Corporation|")
    assert files.is_fixed_drive(notepad) and not files.is_fixed_drive(r"\\localhost\c$\x")

    real, link = tmp_path / "igazi hely", tmp_path / "link"
    real.mkdir()
    (real / "app.exe").write_bytes(b"MZ")
    subprocess.run(["cmd", "/c", "mklink", "/J", str(link), str(real)], check=True, capture_output=True)
    through = str(link / "app.exe")
    assert files.real_path(through).casefold() == files.real_path(str(real / "app.exe")).casefold()
    before = files.identity(str(real / "app.exe"))
    (real / "app.exe").write_bytes(b"MZ other")
    assert files.identity(str(real / "app.exe")) != before
    with pytest.raises(OSError):
        files.real_path(str(real / "gone.exe"))
    assert all(problem(replace(check_entry(app), identity="x"), files) in (None, "changed")
               for app in suggested_apps(files))
