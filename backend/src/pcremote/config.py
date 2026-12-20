"""Flat JSON configuration (no database) and CLI overrides."""
from __future__ import annotations

import argparse
import json
import logging
import os
import secrets
from dataclasses import asdict, dataclass, field, fields
from pathlib import Path
from typing import Any, Sequence

from .protocol import KEYBOARD_POPUP_MODES

log = logging.getLogger("pcremote.config")

MOUSE_MODES = ("absolute_delta", "relative_raw")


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
    ws_port: int = 9876
    discovery_port: int = 9877
    auth_enabled: bool = True
    pin: str = ""
    mouse_mode: str = "absolute_delta"
    ballistics: BallisticsConfig = field(default_factory=BallisticsConfig)
    precision_assist_enabled: bool = False
    # Phone keyboard popup: "disabled" (no UI Automation at all), "manual" (badge
    # only) or "smart". The phone picks its own mode too; the stricter one wins.
    keyboard_popup_mode: str = "smart"
    media_control_enabled: bool = True
    # CLI-only (never persisted)
    dry_run: bool = False
    verbose: bool = False
    tray: bool = False

    @property
    def focus_detection_enabled(self) -> bool:
        """v0.1.x on/off view of ``keyboard_popup_mode`` (off = "disabled", on = "smart")."""
        return self.keyboard_popup_mode != "disabled"

    @focus_detection_enabled.setter
    def focus_detection_enabled(self, enabled: bool) -> None:
        self.keyboard_popup_mode = "smart" if enabled else "disabled"


_RUNTIME_ONLY = {"dry_run", "verbose", "tray"}


def generate_pin() -> str:
    return f"{secrets.randbelow(10000):04d}"


def candidate_paths() -> list[Path]:
    paths = [Path.cwd() / "config.json"]
    appdata = os.environ.get("APPDATA")
    if appdata:
        paths.append(Path(appdata) / "PcRemote" / "config.json")
    return paths


def _check_port(name: str, value: Any) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 65535:
        raise ConfigError(f"{name} must be an integer in 1..65535")
    return value


def _num(name: str, value: Any) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ConfigError(f"ballistics.{name} must be a number")
    return float(value)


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
    return cfg


def config_to_dict(cfg: ServerConfig) -> dict[str, Any]:
    d = asdict(cfg)
    for k in _RUNTIME_ONLY:
        d.pop(k, None)
    return d


def save_config(cfg: ServerConfig, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(config_to_dict(cfg), indent=2) + "\n", encoding="utf-8")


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
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            raise ConfigError(f"{path}: invalid JSON: {exc}") from exc
        cfg = config_from_dict(data)
        if not cfg.pin:
            cfg.pin = generate_pin()
            save_config(cfg, path)
        return cfg
    cfg = ServerConfig(pin=generate_pin())
    try:
        save_config(cfg, path)
        log.info("Created default config at %s", path)
    except OSError as exc:  # read-only location: keep running with in-memory config
        log.warning("Could not write config to %s: %s", path, exc)
    return cfg


def update_config_file(path: Path, changes: dict[str, Any]) -> None:
    """Change only ``changes`` in the file (GUI settings), keeping every other key as stored.

    Unlike :func:`save_config` this never writes CLI overrides (``--port``,
    ``--no-pin``...) into the file. The result is validated before it is written.
    """
    data: dict[str, Any] = {}
    if path.is_file():
        try:
            loaded = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            raise ConfigError(f"{path}: invalid JSON: {exc}") from exc
        if isinstance(loaded, dict):
            data = loaded
    data.update(changes)
    config_from_dict(data)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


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
