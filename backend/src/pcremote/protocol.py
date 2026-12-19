"""Wire protocol v1: strict parsing/serialization (pure; no I/O, no Win32)."""
from __future__ import annotations

import json
import math
from dataclasses import dataclass
from typing import Any, Callable, Union

PROTOCOL_VERSION = 1
MAX_TEXT_LEN = 1024
DT_MIN, DT_MAX = 1, 100
SENSITIVITY_MIN, SENSITIVITY_MAX = 0.25, 4.0
MAX_PIN_LEN = 64
MAX_CLIENT_NAME_LEN = 128

ERROR_CODES = frozenset(
    {"AUTH_FAILED", "UNAUTHORIZED", "INVALID_JSON", "UNKNOWN_TYPE", "INVALID_PAYLOAD"}
)
BUTTONS = frozenset({"left", "right", "middle"})
BUTTON_ACTIONS = frozenset({"down", "up"})
MODIFIERS = frozenset({"ctrl", "shift", "alt", "win"})
MEDIA_ACTIONS = frozenset(
    {"volume_up", "volume_down", "volume_mute", "play_pause", "next_track", "prev_track"}
)
KEYS = frozenset(
    {
        "enter", "escape", "backspace", "delete", "tab", "space",
        "up", "down", "left", "right", "home", "end", "page_up", "page_down",
        "browser_back", "browser_forward", "win",
        *(f"f{i}" for i in range(1, 13)),
        *"abcdefghijklmnopqrstuvwxyz",
        *"0123456789",
        "plus", "minus",
    }
)


class ProtocolError(Exception):
    """Structured protocol failure carrying a wire ``code`` and human message."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(f"{code}: {message}")
        self.code = code
        self.message = message


# ---- client -> server ----------------------------------------------------

@dataclass(frozen=True)
class AuthMessage:
    pin: str
    client_name: str = ""


@dataclass(frozen=True)
class MoveMessage:
    dx: float
    dy: float
    dt: int


@dataclass(frozen=True)
class ClickMessage:
    button: str
    count: int = 1


@dataclass(frozen=True)
class MouseButtonMessage:
    button: str
    action: str


@dataclass(frozen=True)
class ScrollMessage:
    dx: float
    dy: float


@dataclass(frozen=True)
class TextMessage:
    text: str


@dataclass(frozen=True)
class KeyMessage:
    key: str
    modifiers: tuple[str, ...] = ()


@dataclass(frozen=True)
class MediaMessage:
    action: str


@dataclass(frozen=True)
class ConfigMessage:
    sensitivity: float


@dataclass(frozen=True)
class PingMessage:
    ts: int


ClientMessage = Union[
    AuthMessage, MoveMessage, ClickMessage, MouseButtonMessage, ScrollMessage,
    TextMessage, KeyMessage, MediaMessage, ConfigMessage, PingMessage,
]

# ---- server -> client ----------------------------------------------------

@dataclass(frozen=True)
class HelloMessage:
    hostname: str
    auth_required: bool
    version: int = PROTOCOL_VERSION


@dataclass(frozen=True)
class AuthOkMessage:
    session_id: str


@dataclass(frozen=True)
class PongMessage:
    ts: int


@dataclass(frozen=True)
class ErrorMessage:
    code: str
    message: str


@dataclass(frozen=True)
class FocusMessage:
    """Keyboard focus on the PC moved into (``True``) or out of a text field."""

    text_input: bool


ServerMessage = Union[HelloMessage, AuthOkMessage, PongMessage, ErrorMessage, FocusMessage]


# ---- field validators ----------------------------------------------------

def _invalid(msg: str) -> ProtocolError:
    return ProtocolError("INVALID_PAYLOAD", msg)


def _str(d: dict[str, Any], name: str, *, required: bool = True, default: str = "") -> str:
    if name not in d:
        if required:
            raise _invalid(f"Missing field: '{name}'")
        return default
    v = d[name]
    if not isinstance(v, str):
        raise _invalid(f"Field '{name}' must be a string")
    return v


def _float(d: dict[str, Any], name: str) -> float:
    if name not in d:
        raise _invalid(f"Missing field: '{name}'")
    v = d[name]
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        raise _invalid(f"Field '{name}' must be a number")
    f = float(v)
    if not math.isfinite(f):
        raise _invalid(f"Field '{name}' must be finite")
    return f


def _int(d: dict[str, Any], name: str) -> int:
    if name not in d:
        raise _invalid(f"Missing field: '{name}'")
    v = d[name]
    if isinstance(v, bool):
        raise _invalid(f"Field '{name}' must be an integer")
    if isinstance(v, float):
        if not math.isfinite(v) or v != int(v):
            raise _invalid(f"Field '{name}' must be an integer")
        v = int(v)
    if not isinstance(v, int):
        raise _invalid(f"Field '{name}' must be an integer")
    return v


def _choice(d: dict[str, Any], name: str, allowed: frozenset[str], label: str) -> str:
    v = _str(d, name)
    if v not in allowed:
        raise _invalid(f"Unsupported {label}: '{v}'")
    return v


# ---- per-type parsers ----------------------------------------------------

def _p_auth(d: dict[str, Any]) -> AuthMessage:
    pin = _str(d, "pin")
    name = _str(d, "client_name", required=False)
    if len(pin) > MAX_PIN_LEN or len(name) > MAX_CLIENT_NAME_LEN:
        raise _invalid("auth field too long")
    return AuthMessage(pin=pin, client_name=name)


def _p_move(d: dict[str, Any]) -> MoveMessage:
    dt = max(DT_MIN, min(DT_MAX, _int(d, "dt")))
    return MoveMessage(dx=_float(d, "dx"), dy=_float(d, "dy"), dt=dt)


def _p_click(d: dict[str, Any]) -> ClickMessage:
    button = _choice(d, "button", BUTTONS, "button")
    count = _int(d, "count") if "count" in d else 1
    if count not in (1, 2):
        raise _invalid("Field 'count' must be 1 or 2")
    return ClickMessage(button=button, count=count)


def _p_mouse_button(d: dict[str, Any]) -> MouseButtonMessage:
    return MouseButtonMessage(
        button=_choice(d, "button", BUTTONS, "button"),
        action=_choice(d, "action", BUTTON_ACTIONS, "action"),
    )


def _p_scroll(d: dict[str, Any]) -> ScrollMessage:
    return ScrollMessage(dx=_float(d, "dx"), dy=_float(d, "dy"))


def _p_text(d: dict[str, Any]) -> TextMessage:
    text = _str(d, "text")
    if not 1 <= len(text) <= MAX_TEXT_LEN:
        raise _invalid(f"Field 'text' must be 1..{MAX_TEXT_LEN} characters")
    return TextMessage(text=text)


def _p_key(d: dict[str, Any]) -> KeyMessage:
    key = _choice(d, "key", KEYS, "key identifier")
    raw = d.get("modifiers", [])
    if not isinstance(raw, list):
        raise _invalid("Field 'modifiers' must be an array")
    mods: list[str] = []
    for m in raw:
        if not isinstance(m, str) or m not in MODIFIERS:
            raise _invalid(f"Unsupported modifier: {m!r}")
        if m not in mods:
            mods.append(m)
    return KeyMessage(key=key, modifiers=tuple(mods))


def _p_media(d: dict[str, Any]) -> MediaMessage:
    return MediaMessage(action=_choice(d, "action", MEDIA_ACTIONS, "media action"))


def _p_config(d: dict[str, Any]) -> ConfigMessage:
    s = _float(d, "sensitivity")
    if not SENSITIVITY_MIN <= s <= SENSITIVITY_MAX:
        raise _invalid(f"Field 'sensitivity' must be in [{SENSITIVITY_MIN}, {SENSITIVITY_MAX}]")
    return ConfigMessage(sensitivity=s)


def _p_ping(d: dict[str, Any]) -> PingMessage:
    return PingMessage(ts=_int(d, "ts"))


_PARSERS: dict[str, Callable[[dict[str, Any]], ClientMessage]] = {
    "auth": _p_auth, "move": _p_move, "click": _p_click,
    "mouse_button": _p_mouse_button, "scroll": _p_scroll, "text": _p_text,
    "key": _p_key, "media": _p_media, "config": _p_config, "ping": _p_ping,
}


def _reject_constant(name: str) -> Any:
    raise ValueError(f"non-finite constant {name}")


def parse_client_message(raw: str | bytes) -> ClientMessage:
    """Parse one client JSON frame into a typed dataclass or raise ProtocolError."""
    if isinstance(raw, (bytes, bytearray)):
        try:
            raw = bytes(raw).decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ProtocolError("INVALID_JSON", "Frame is not valid UTF-8") from exc
    try:
        data = json.loads(raw, parse_constant=_reject_constant)
    except (ValueError, RecursionError) as exc:
        raise ProtocolError("INVALID_JSON", f"Malformed JSON: {exc}") from exc
    if not isinstance(data, dict):
        raise ProtocolError("INVALID_JSON", "Message must be a JSON object")
    mtype = data.get("type")
    if not isinstance(mtype, str):
        raise ProtocolError("INVALID_JSON", "Missing or non-string 'type'")
    parser = _PARSERS.get(mtype)
    if parser is None:
        raise ProtocolError("UNKNOWN_TYPE", f"Unknown message type: '{mtype}'")
    return parser(data)


# ---- serialization -------------------------------------------------------

def _dumps(obj: dict[str, Any]) -> str:
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False, allow_nan=False)


def serialize_server_message(msg: ServerMessage) -> str:
    if isinstance(msg, HelloMessage):
        return _dumps({"type": "hello", "version": msg.version,
                       "hostname": msg.hostname, "auth_required": msg.auth_required})
    if isinstance(msg, AuthOkMessage):
        return _dumps({"type": "auth_ok", "session_id": msg.session_id})
    if isinstance(msg, PongMessage):
        return _dumps({"type": "pong", "ts": msg.ts})
    if isinstance(msg, ErrorMessage):
        return _dumps({"type": "error", "code": msg.code, "message": msg.message})
    if isinstance(msg, FocusMessage):
        return _dumps({"type": "focus", "text_input": msg.text_input})
    raise TypeError(f"Not a server message: {type(msg).__name__}")


def serialize_client_message(msg: ClientMessage) -> str:
    """Inverse of parse_client_message (used by tests and Python tooling)."""
    if isinstance(msg, AuthMessage):
        return _dumps({"type": "auth", "pin": msg.pin, "client_name": msg.client_name})
    if isinstance(msg, MoveMessage):
        return _dumps({"type": "move", "dx": msg.dx, "dy": msg.dy, "dt": msg.dt})
    if isinstance(msg, ClickMessage):
        return _dumps({"type": "click", "button": msg.button, "count": msg.count})
    if isinstance(msg, MouseButtonMessage):
        return _dumps({"type": "mouse_button", "button": msg.button, "action": msg.action})
    if isinstance(msg, ScrollMessage):
        return _dumps({"type": "scroll", "dx": msg.dx, "dy": msg.dy})
    if isinstance(msg, TextMessage):
        return _dumps({"type": "text", "text": msg.text})
    if isinstance(msg, KeyMessage):
        return _dumps({"type": "key", "key": msg.key, "modifiers": list(msg.modifiers)})
    if isinstance(msg, MediaMessage):
        return _dumps({"type": "media", "action": msg.action})
    if isinstance(msg, ConfigMessage):
        return _dumps({"type": "config", "sensitivity": msg.sensitivity})
    if isinstance(msg, PingMessage):
        return _dumps({"type": "ping", "ts": msg.ts})
    raise TypeError(f"Not a client message: {type(msg).__name__}")


def parse_server_message(raw: str) -> ServerMessage:
    """Parse a server frame (for tests / Python clients)."""
    try:
        d = json.loads(raw)
    except ValueError as exc:
        raise ProtocolError("INVALID_JSON", str(exc)) from exc
    if not isinstance(d, dict):
        raise ProtocolError("INVALID_JSON", "Message must be a JSON object")
    t = d.get("type")
    try:
        if t == "hello":
            return HelloMessage(hostname=d["hostname"], auth_required=d["auth_required"], version=d["version"])
        if t == "auth_ok":
            return AuthOkMessage(session_id=d["session_id"])
        if t == "pong":
            return PongMessage(ts=d["ts"])
        if t == "error":
            return ErrorMessage(code=d["code"], message=d["message"])
        if t == "focus":
            return FocusMessage(text_input=d["text_input"])
    except KeyError as exc:
        raise _invalid(f"Missing field: {exc}") from exc
    raise ProtocolError("UNKNOWN_TYPE", f"Unknown server message type: {t!r}")
