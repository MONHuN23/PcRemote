"""Flat JSON configuration (no database) and CLI overrides."""
from __future__ import annotations

import argparse
import json
import logging
import os
import secrets
import sys
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import asdict, dataclass, field, fields
from pathlib import Path
from tempfile import NamedTemporaryFile
from threading import Lock
from typing import Any, Sequence

from .app_profile import (
    appdata_dir_name,
    default_discovery_port,
    default_ws_port,
    is_preview,
)
from .apps import AppEntry, apps_to_json, read_apps
from .display_profiles import DisplayProfile, profiles_to_json, read_profiles
from .net_policy import is_shared_address
from .protocol import KEYBOARD_POPUP_MODES, normalize_display_nickname

log = logging.getLogger("pcremote.config")

MOUSE_MODES = ("absolute_delta", "relative_raw")
MAX_DISPLAY_NAMES = 64
_config_write_lock = Lock()


class ConfigError(ValueError):
    """Raised when config.json holds invalid values."""


@dataclass
class BallisticsConfig:
    v_low: float = 12.0
    v_high: float = 140.0
    g_min: float = 1.2
    g_max: float = 14.0
    power: float = 1.15


@dataclass
class ServerConfig:
    host: str = "0.0.0.0"
    ws_port: int = field(default_factory=default_ws_port)
    discovery_port: int = field(default_factory=default_discovery_port)
    auth_enabled: bool = True
    clipboard_enabled: bool = False
    pin: str = ""
    mouse_mode: str = "absolute_delta"
    ballistics: BallisticsConfig = field(default_factory=BallisticsConfig)
    precision_assist_enabled: bool = False
    # Phone keyboard popup: "disabled" (no UI Automation at all), "manual" (badge
    # only) or "smart". The phone picks its own mode too; the stricter one wins.
    keyboard_popup_mode: str = "smart"
    media_control_enabled: bool = True
    display_names: dict[str, str] = field(default_factory=dict)
    display_profiles: tuple[DisplayProfile, ...] = ()  # M8.7
    # Approved apps (M8.6): off, needs the PIN; each entry has its own permissions, too.
    launcher_enabled: bool = False
    apps: tuple[AppEntry, ...] = ()
    timer_enabled: bool = False  # the sleep timer (M8.5); needs the PIN, never on the remote route
    two_phones_enabled: bool = False  # two phones take turns (M9.8); needs the PIN, home only
    # The list of open windows (M9.1): needs the PIN, home only. The other two only together with it.
    window_list_enabled: bool = False
    window_actions_enabled: bool = False  # bring listed windows forward and move them (M9.2)
    window_titles_enabled: bool = False
    # Remote route (Tailscale, M8.3): off until the owner allows one phone, PIN only.
    remote_enabled: bool = False
    remote_phone: str = ""  # the phone's address, 100.64.0.0/10
    remote_address: str = ""  # this PC's own address on that network
    remote_clipboard_enabled: bool = False
    remote_rename_enabled: bool = False
    remote_launcher_enabled: bool = False
    # Runtime fields (never persisted)
    dry_run: bool = False
    verbose: bool = False
    tray: bool = False
    config_path: Path | None = field(default=None, repr=False, compare=False)

    @property
    def focus_detection_enabled(self) -> bool:
        """v0.1.x on/off view of ``keyboard_popup_mode`` (off = "disabled", on = "smart")."""
        return self.keyboard_popup_mode != "disabled"

    @focus_detection_enabled.setter
    def focus_detection_enabled(self, enabled: bool) -> None:
        self.keyboard_popup_mode = "smart" if enabled else "disabled"


_RUNTIME_ONLY = {"dry_run", "verbose", "tray", "config_path"}


def generate_pin() -> str:
    return f"{secrets.randbelow(10000):04d}"


def candidate_paths() -> list[Path]:
    """PcRemote.exe: only %APPDATA%, so its start folder never changes the settings.

    Preview builds always isolate settings under %APPDATA%\\PcRemote-Preview.
    From source: ``./config.json`` first (developer convenience).
    """
    appdata = os.environ.get("APPDATA")
    user = [Path(appdata) / appdata_dir_name() / "config.json"] if appdata else []
    if (getattr(sys, "frozen", False) or is_preview()) and user:
        return user
    if is_preview():
        return [Path.cwd() / "config.preview.json"]
    return [Path.cwd() / "config.json", *user]


def _check_port(name: str, value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 65535:
        raise ConfigError(f"{name} must be an integer in 1..65535")
    return value


REMOTE_SWITCHES = ("remote_enabled", "remote_clipboard_enabled", "remote_rename_enabled",
                   "remote_launcher_enabled")


def shared_ipv4(name: str, value: Any) -> str:
    """``value`` if it is empty or a plain ``100.64.0.0/10`` address, else ConfigError."""
    if value == "":
        return ""
    if not isinstance(value, str) or ":" in value or "%" in value or not is_shared_address(value):
        raise ConfigError(f"{name} must be an IPv4 address from 100.64.0.0 to 100.127.255.255")
    return value


def _num(name: str, value: Any) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ConfigError(f"ballistics.{name} must be a number")
    return float(value)


def _read_display_names(value: Any) -> dict[str, str]:
    if not isinstance(value, dict):
        log.warning("Ignoring display_names: expected an object")
        return {}
    names: dict[str, str] = {}
    for key, name in value.items():
        if not isinstance(key, str) or not key.strip() or not isinstance(name, str):
            continue
        try:
            nickname = normalize_display_nickname(name)
        except ValueError:
            continue
        if nickname is not None:
            names[key] = nickname
            if len(names) == MAX_DISPLAY_NAMES:
                break
    if len(names) != len(value):
        log.warning("Ignoring invalid or excess display_names entries")
    return names


def config_from_dict(data: dict[str, Any]) -> ServerConfig:
    """Build a validated ServerConfig; missing keys take defaults, unknown keys are ignored."""
    cfg = ServerConfig()
    if not isinstance(data, dict):
        raise ConfigError("config root must be a JSON object")
    if "host" in data:
        if not isinstance(data["host"], str) or not data["host"]:
            raise ConfigError("host must be a non-empty string")
        cfg.host = data["host"]
    if "ws_port" in data:
        cfg.ws_port = _check_port("ws_port", data["ws_port"])
    if "discovery_port" in data:
        cfg.discovery_port = _check_port("discovery_port", data["discovery_port"])
    if "clipboard_enabled" in data:
        if not isinstance(data["clipboard_enabled"], bool):
            raise ConfigError("clipboard_enabled must be a boolean")
        cfg.clipboard_enabled = data["clipboard_enabled"]
    if "auth_enabled" in data:
        if not isinstance(data["auth_enabled"], bool):
            raise ConfigError("auth_enabled must be a boolean")
        cfg.auth_enabled = data["auth_enabled"]
    if "pin" in data:
        pin = data["pin"]
        if not isinstance(pin, str) or not (pin == "" or (len(pin) == 4 and pin.isascii() and pin.isdigit())):
            raise ConfigError("pin must be a 4-digit string")
        cfg.pin = pin
    if "mouse_mode" in data:
        if data["mouse_mode"] not in MOUSE_MODES:
            raise ConfigError(f"mouse_mode must be one of {MOUSE_MODES}")
        cfg.mouse_mode = data["mouse_mode"]
    if "ballistics" in data:
        b = data["ballistics"]
        if not isinstance(b, dict):
            raise ConfigError("ballistics must be an object")
        for f in fields(BallisticsConfig):
            if f.name in b:
                setattr(cfg.ballistics, f.name, _num(f.name, b[f.name]))
        bc = cfg.ballistics
        if not (0 < bc.v_low < bc.v_high and 0 < bc.g_min <= bc.g_max and bc.power > 0):
            raise ConfigError("ballistics values are inconsistent")
    if "precision_assist_enabled" in data:
        if not isinstance(data["precision_assist_enabled"], bool):
            raise ConfigError("precision_assist_enabled must be a boolean")
        cfg.precision_assist_enabled = data["precision_assist_enabled"]
    if "focus_detection_enabled" in data:  # legacy key; keyboard_popup_mode wins
        if not isinstance(data["focus_detection_enabled"], bool):
            raise ConfigError("focus_detection_enabled must be a boolean")
        if not data["focus_detection_enabled"]:
            cfg.keyboard_popup_mode = "disabled"
    if "keyboard_popup_mode" in data:
        if data["keyboard_popup_mode"] not in KEYBOARD_POPUP_MODES:
            raise ConfigError(f"keyboard_popup_mode must be one of {KEYBOARD_POPUP_MODES}")
        cfg.keyboard_popup_mode = data["keyboard_popup_mode"]
    if "media_control_enabled" in data:
        if not isinstance(data["media_control_enabled"], bool):
            raise ConfigError("media_control_enabled must be a boolean")
        cfg.media_control_enabled = data["media_control_enabled"]
    if "timer_enabled" in data:
        if not isinstance(data["timer_enabled"], bool):
            raise ConfigError("timer_enabled must be a boolean")
        cfg.timer_enabled = data["timer_enabled"]
    for name in ("two_phones_enabled", "window_list_enabled", "window_actions_enabled", "window_titles_enabled"):
        if name in data:
            if not isinstance(data[name], bool):
                raise ConfigError(f"{name} must be a boolean")
            setattr(cfg, name, data[name])
    if "launcher_enabled" in data:
        if not isinstance(data["launcher_enabled"], bool):
            raise ConfigError("launcher_enabled must be a boolean")
        cfg.launcher_enabled = data["launcher_enabled"]
    if "apps" in data:
        cfg.apps = read_apps(data["apps"])
    if "display_names" in data:
        cfg.display_names = _read_display_names(data["display_names"])
    if "display_profiles" in data:
        cfg.display_profiles = read_profiles(data["display_profiles"])
    for name in REMOTE_SWITCHES:
        if name in data:
            if not isinstance(data[name], bool):
                raise ConfigError(f"{name} must be a boolean")
            setattr(cfg, name, data[name])
    for name in ("remote_phone", "remote_address"):
        if name in data:
            setattr(cfg, name, shared_ipv4(name, data[name]))
    return cfg


def config_to_dict(cfg: ServerConfig) -> dict[str, Any]:
    d = asdict(cfg)
    for k in _RUNTIME_ONLY:
        d.pop(k, None)
    d["apps"] = apps_to_json(cfg.apps)
    d["display_names"] = _read_display_names(d["display_names"])
    d["display_profiles"] = profiles_to_json(cfg.display_profiles)
    return d


def _write_config(path: Path, data: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temp_path: Path | None = None
    try:
        with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent,
                                prefix=f".{path.name}.", delete=False) as f:
            temp_path = Path(f.name)
            f.write(json.dumps(data, indent=2) + "\n")
        temp_path.replace(path)
    finally:
        if temp_path is not None:
            temp_path.unlink(missing_ok=True)


def save_config(cfg: ServerConfig, path: Path) -> None:
    with _config_write_lock:
        _write_config(path, config_to_dict(cfg))


def resolve_config_path(path: Path | None = None) -> Path:
    """``path`` itself, else the first existing candidate, else where a new file goes."""
    if path is not None:
        return path
    existing = [p for p in candidate_paths() if p.is_file()]
    return existing[0] if existing else candidate_paths()[-1]


def load_config(path: Path | None = None) -> ServerConfig:
    """Load config from ``path`` (or the standard lookup order).

    If no file exists, a default config with a random 4-digit PIN is created
    (in %APPDATA%\\PcRemote when available, else ./config.json). A file with an
    empty PIN gets one generated and saved.
    """
    path = resolve_config_path(path)
    if path.is_file():
        try:  # utf-8-sig: Notepad and PowerShell may put a byte order mark in front
            data = json.loads(path.read_text(encoding="utf-8-sig"))
        except (json.JSONDecodeError, UnicodeError) as exc:
            raise ConfigError(f"{path}: invalid JSON: {exc}") from exc
        cfg = config_from_dict(data)
        cfg.config_path = path
        if not cfg.pin:
            cfg.pin = generate_pin()
            update_config_file(path, {"pin": cfg.pin})  # keeps every other key
        return cfg
    cfg = ServerConfig(pin=generate_pin(), config_path=path)
    try:
        save_config(cfg, path)
        log.info("Created default config at %s", path)
    except OSError as exc:  # read-only location: keep running with in-memory config
        log.warning("Could not write config to %s: %s", path, exc)
    return cfg


def read_config_value(path: Path, key: str) -> Any:
    """One raw value of the file, None if it is missing. For records that aren't settings."""
    try:
        with _config_write_lock:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
    except FileNotFoundError:
        return None
    except (json.JSONDecodeError, UnicodeError) as exc:
        raise ConfigError(f"{path}: invalid JSON: {exc}") from exc
    return data.get(key) if isinstance(data, dict) else None


@contextmanager
def _edit_config_file(path: Path) -> Iterator[dict[str, Any]]:
    with _config_write_lock:
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
        except FileNotFoundError:
            data = {}
        except (json.JSONDecodeError, UnicodeError) as exc:
            raise ConfigError(f"{path}: invalid JSON: {exc}") from exc
        if not isinstance(data, dict):
            raise ConfigError("config root must be a JSON object")
        yield data
        config_from_dict(data)
        _write_config(path, data)


def update_config_file(path: Path, changes: dict[str, Any]) -> None:
    """Apply the desktop settings to the current file while preserving its other keys."""
    with _edit_config_file(path) as data:
        data.update(changes)


def update_display_name(path: Path, key: str, name: str | None) -> dict[str, str]:
    """Persist one nickname and return the full saved nickname map."""
    with _edit_config_file(path) as data:
        names = _read_display_names(data.get("display_names", {}))
        if name is None:
            names.pop(key, None)
        else:
            if key not in names and len(names) >= MAX_DISPLAY_NAMES:
                raise ConfigError(f"Display nickname limit of {MAX_DISPLAY_NAMES} reached")
            names[key] = name
        data["display_names"] = names
    return names


def update_display_profiles(
    path: Path, change: Callable[[tuple[DisplayProfile, ...]], tuple[DisplayProfile, ...]],
) -> tuple[DisplayProfile, ...]:
    """Change the saved profiles and return all of them."""
    with _edit_config_file(path) as data:
        profiles = change(read_profiles(data.get("display_profiles", [])))
        data["display_profiles"] = profiles_to_json(profiles)
    return profiles


def build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="pcremote", description="PcRemote Windows backend")
    p.add_argument("--host", default=None, help="bind address (default 0.0.0.0)")
    p.add_argument("--port", type=int, default=None, help="WebSocket TCP port (default 9876)")
    p.add_argument("--discovery-port", type=int, default=None, help="UDP discovery port (default 9877)")
    p.add_argument("--no-pin", action="store_true", help="disable PIN authentication")
    p.add_argument("--dry-run", action="store_true", help="log input instead of moving the real cursor")
    p.add_argument("--no-focus-detect", action="store_true",
                   help="don't tell the phone when a PC text field is focused (keyboard_popup_mode "
                        "'disabled': no auto keyboard, no UI Automation queries)")
    p.add_argument("--no-media-control", action="store_true",
                   help="don't let the phone control browser videos / media apps (play, +/-15 s)")
    p.add_argument("--tray", action="store_true", help="show a system tray icon (needs pystray + Pillow)")
    p.add_argument("--verbose", action="store_true", help="enable DEBUG logging")
    gui = p.add_mutually_exclusive_group()
    gui.add_argument("--gui", dest="gui", action="store_true", default=None,
                     help="show the desktop window + tray icon (default for PcRemote.exe)")
    gui.add_argument("--no-gui", dest="gui", action="store_false",
                     help="console only, no window (default for python -m pcremote)")
    p.add_argument("--minimized", action="store_true",
                   help="with the window: start hidden in the tray (used by 'Start with Windows')")
    p.add_argument("--config", type=Path, default=None, help="explicit path to config.json")
    return p


def apply_cli_overrides(cfg: ServerConfig, args: argparse.Namespace) -> ServerConfig:
    if args.host is not None:
        cfg.host = args.host
    if args.port is not None:
        cfg.ws_port = _check_port("--port", args.port)
    if args.discovery_port is not None:
        cfg.discovery_port = _check_port("--discovery-port", args.discovery_port)
    if args.no_pin:
        cfg.auth_enabled = False
    if getattr(args, "no_focus_detect", False):
        cfg.keyboard_popup_mode = "disabled"
    if getattr(args, "no_media_control", False):
        cfg.media_control_enabled = False
    cfg.dry_run = bool(args.dry_run)
    cfg.verbose = bool(args.verbose)
    cfg.tray = bool(getattr(args, "tray", False))
    return cfg


def load_from_argv(argv: Sequence[str] | None = None) -> ServerConfig:
    args = build_arg_parser().parse_args(argv)
    return apply_cli_overrides(load_config(args.config), args)
