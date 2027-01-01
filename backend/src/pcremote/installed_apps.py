"""Local-only app suggestions. Read Windows' Start menu index on explicit request."""
from __future__ import annotations

import json
import ntpath
import os
import re
import subprocess
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .apps import MAX_APP_NAME_LEN, PACKAGED, AppEntry, AppError, PcFiles, check_entry
from .win32_files import APP_PATHS, registered_path

# Constant script, with no interpolation or user input. Do not execute or import shortcut commands.
_SHELL = r"""
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$items = (New-Object -ComObject Shell.Application).Namespace('shell:AppsFolder').Items()
foreach ($item in $items) {
    $argsText = $item.ExtendedProperty('System.Link.Arguments')
    if ($argsText -and $argsText -ne '--source-shortcut-location=start-menu') { continue }
    $target = $item.ExtendedProperty('System.Link.TargetParsingPath')
    if (!$target -and $item.Path -notlike '*!*') { continue }
    [pscustomobject]@{
        name = $item.Name
        id = $item.Path
        target = $target
        package = $item.ExtendedProperty('System.AppUserModel.PackageInstallPath')
        logo = $item.ExtendedProperty('System.Tile.SmallLogoPath')
    } | ConvertTo-Json -Compress
}
"""
_SKIP = re.compile(r"unins|uninstall|update|helper|crash|setup|installer|repair|reset|maintenance|"
                   r"appverif|gflags|bugreport|installmanager|recoverydrive|licensemanager|odbcad32|diagcmd|"
                   r"diagnostic|command prompt|terminal|powershell|redistributable|\.cmd\b", re.I)


@dataclass(frozen=True)
class Candidate:
    entry: AppEntry
    logo: Path | None = None

    def matches(self, query: str) -> bool:
        return query.strip().casefold() in (self.entry.name + " " + self.entry.program).casefold()


def shell_rows() -> list[dict[str, Any]]:
    system = Path(os.environ["SystemRoot"]) / "System32"
    ps = system / "WindowsPowerShell" / "v1.0" / "powershell.exe"
    out = subprocess.run([str(ps), "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", _SHELL],
                         cwd=system, stdin=subprocess.DEVNULL, capture_output=True, check=True,
                         timeout=12, creationflags=subprocess.CREATE_NO_WINDOW)
    return [json.loads(line) for line in out.stdout.decode("utf-8-sig").splitlines() if line.strip()]


def registered() -> Iterable[dict[str, str]]:
    import winreg

    seen: set[str] = set()
    for root in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
        try:
            with winreg.OpenKey(root, APP_PATHS) as key:
                for index in range(winreg.QueryInfoKey(key)[0]):
                    program = winreg.EnumKey(key, index)
                    if program.lower().endswith(".exe") and program not in seen:
                        seen.add(program)
                        yield {"target": registered_path(program) or ""}
        except OSError:
            continue


def package_logo(row: dict[str, Any]) -> Path | None:
    base, logo = row.get("package"), row.get("logo")
    if not base or not logo or not re.fullmatch(r"[\w. -]+[\\/][\w. -]+\.png", logo, re.I):
        return None
    folder = Path(base)
    if folder.parent != Path(os.environ["ProgramFiles"]) / "WindowsApps" or ".." in Path(logo).parts:
        return None
    return folder / logo


def candidates(files: PcFiles, rows: Iterable[dict[str, Any]]) -> list[Candidate]:
    found: dict[str, Candidate] = {}
    for row in rows:
        try:
            path = row.get("target") or row.get("id") or ""
            name = row.get("name") or ""
            if path.casefold() in found or _SKIP.search(name + " " + ntpath.basename(path)):
                continue
            if path in PACKAGED:
                logo = package_logo(row)
            else:
                logo = None
                check_entry(AppEntry("draft", "App", path))  # reject shares and scripts before I/O
                if ("\\windowsapps\\" in path.casefold() or not files.is_fixed_drive(path)
                        or files.real_path(path).casefold() != path.casefold() or not files.is_file(path)):
                    continue
                if not name:
                    name = getattr(files, "description", lambda _: "")(path) or ntpath.basename(path)[:-4]
            name = " ".join(name.split())[:MAX_APP_NAME_LEN].rstrip()
            entry = check_entry(AppEntry("draft", name, path))
            found[path.casefold()] = Candidate(entry, logo)
        except (AppError, OSError, TypeError, AttributeError):
            continue
    if "microsoft.windowscalculator_8wekyb3d8bbwe!app" in found:
        found = {key: item for key, item in found.items() if item.entry.program != "calc.exe"}
    return sorted(found.values(), key=lambda item: item.entry.name.casefold())


def discover(files: PcFiles) -> tuple[list[Candidate], bool]:
    try:
        rows, complete = shell_rows(), True
    except (OSError, ValueError, subprocess.SubprocessError):
        rows, complete = [], False
    return candidates(files, [*rows, *registered()]), complete
