"""'Start with Windows': a value under the per-user ``Run`` registry key (no admin needed).

The registry is reached through the tiny :class:`RunKey` protocol so tests use a
dict-backed fake; :class:`WinRegRunKey` is the real ``winreg`` one (Windows only).
"""
from __future__ import annotations

import logging
import subprocess
import sys
from pathlib import Path
from typing import Any, Protocol

log = logging.getLogger("pcremote.autostart")

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
# Task Manager and Settings keep the Run value and switch the entry off here.
APPROVED_KEY = r"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run"
VALUE_NAME = "PcRemote"


def _winreg() -> Any:
    import importlib

    return importlib.import_module("winreg")  # Windows only; Any keeps mypy happy elsewhere


class RunKey(Protocol):
    def get(self, name: str) -> str | None: ...
    def set(self, name: str, value: str) -> None: ...
    def delete(self, name: str) -> None: ...
    def approved(self, name: str) -> bool: ...
    def clear_approval(self, name: str) -> None: ...


class WinRegRunKey:
    """``HKEY_CURRENT_USER\\...\\Run`` via ``winreg``."""

    def get(self, name: str) -> str | None:
        winreg = _winreg()
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
                value, _kind = winreg.QueryValueEx(key, name)
        except FileNotFoundError:
            return None
        return value if isinstance(value, str) else None

    def set(self, name: str, value: str) -> None:
        winreg = _winreg()
        with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as key:
            winreg.SetValueEx(key, name, 0, winreg.REG_SZ, value)

    def delete(self, name: str) -> None:
        self._delete(RUN_KEY, name)

    def approved(self, name: str) -> bool:
        """False when the user switched the entry off in Task Manager or Settings."""
        winreg = _winreg()
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, APPROVED_KEY) as key:
                value, _kind = winreg.QueryValueEx(key, name)
        except FileNotFoundError:
            return True
        # First byte: even (02) = on, odd (03) = off.
        return not (isinstance(value, bytes) and value and value[0] % 2)

    def clear_approval(self, name: str) -> None:
        self._delete(APPROVED_KEY, name)  # no value means "on"

    @staticmethod
    def _delete(path: str, name: str) -> None:
        winreg = _winreg()
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path, 0, winreg.KEY_SET_VALUE) as key:
                winreg.DeleteValue(key, name)
        except FileNotFoundError:
            pass


def is_supported() -> bool:
    return sys.platform == "win32"


def launch_command(executable: str | None = None, frozen: bool | None = None) -> str:
    """Command line Windows runs at sign-in: the app, hidden in the tray."""
    executable = executable or sys.executable
    if frozen is None:
        frozen = bool(getattr(sys, "frozen", False))
    if frozen:  # PcRemote.exe
        return subprocess.list2cmdline([executable, "--minimized"])
    exe = Path(executable)
    windowless = exe.with_name("pythonw.exe")  # no console window at sign-in
    if exe.name.lower() == "python.exe" and windowless.is_file():
        exe = windowless
    return subprocess.list2cmdline([str(exe), "-m", "pcremote", "--gui", "--minimized"])


class Autostart:
    """Reads/writes the ``PcRemote`` Run value for one launch ``command``."""

    def __init__(self, run_key: RunKey | None = None, command: str | None = None) -> None:
        self.run_key = run_key if run_key is not None else WinRegRunKey()
        self.command = command or launch_command()

    def is_enabled(self) -> bool:
        try:
            return self.run_key.get(VALUE_NAME) is not None and self.run_key.approved(VALUE_NAME)
        except OSError as exc:
            log.warning("could not read the Run key: %s", exc)
            return False

    def set_enabled(self, enabled: bool) -> None:
        """Raises OSError when the registry refuses (caller shows it)."""
        if enabled:
            self.run_key.set(VALUE_NAME, self.command)
            self.run_key.clear_approval(VALUE_NAME)
            log.info("start with Windows: on (%s)", self.command)
        else:
            self.run_key.delete(VALUE_NAME)
            log.info("start with Windows: off")

    def repair(self) -> None:
        """If enabled but pointing elsewhere (the exe was moved/renamed), point it at us."""
        try:
            current = self.run_key.get(VALUE_NAME)
            if current is not None and current != self.command:
                self.run_key.set(VALUE_NAME, self.command)
                log.info("start with Windows entry updated to %s", self.command)
        except OSError as exc:
            log.warning("could not update the Run key: %s", exc)
