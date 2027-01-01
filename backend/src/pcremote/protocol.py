"""Wire protocol v1: strict parsing/serialization (pure; no I/O, no Win32)."""
from __future__ import annotations

import base64
import json
import math
import re
from dataclasses import asdict, dataclass, field
from typing import Any, Callable, Union

PROTOCOL_VERSION = 1
MAX_TEXT_LEN = 1024
DT_MIN, DT_MAX = 1, 100
SENSITIVITY_MIN, SENSITIVITY_MAX = 0.25, 4.0
MAX_PIN_LEN = 64
MAX_ECHO_LEN = 64  # client text repeated in an error message
MAX_DELTA = 10_000.0  # move (mm) and scroll (notches); real gestures are far smaller
MAX_CLIENT_NAME_LEN = 128
MAX_SEEK_OFFSET_S = 86400.0  # the phone's position slider can cross a whole video
MAX_MEDIA_SESSION_ID_LEN = 256
MAX_TAB_ID_LEN = 64
MAX_DISPLAY_ID_LEN = 128
MAX_DISPLAY_NICKNAME_LEN = 32
MAX_PROFILE_NAME_LEN = 30
MAX_REVISION = 2**53 - 1  # exact in every JSON reader

ERROR_CODES = frozenset(
    {"AUTH_FAILED", "UNAUTHORIZED", "INVALID_JSON", "UNKNOWN_TYPE", "INVALID_PAYLOAD"}
)
BUTTONS = frozenset({"left", "right", "middle"})
BUTTON_ACTIONS = frozenset({"down", "up"})
MODIFIERS = frozenset({"ctrl", "shift", "alt", "win"})
MEDIA_ACTIONS = frozenset(
    {"volume_up", "volume_down", "volume_mute", "play_pause", "next_track", "prev_track"}
)
FULLSCREEN_ACTIONS = frozenset({"toggle_fullscreen", "exit_fullscreen"})
MEDIA_SESSION_ACTIONS = FULLSCREEN_ACTIONS | frozenset(
    {"query", "jump", "list_tabs", "jump_tab", "play_pause", "play", "pause", "next", "previous", "seek"}
)
MEDIA_RESULTS = frozenset({
    "ok", "failed", "no_session", "unsupported", "unavailable",
    "jump_failed", "fullscreen_ok", "fullscreen_no_session", "fullscreen_window_not_found", "fullscreen_focus_denied",
    "fullscreen_failed", "fullscreen_busy", "fullscreen_unavailable",
})
DISPLAY_RESULTS = frozenset({
    "ok", "not_allowed", "not_found", "failed", "unavailable", "unsupported",
    # M5.3 display switching:
    "pending",  # change applied, waiting for confirm_display_change (auto-revert armed)
    "confirmed", "reverted", "last_display", "no_change", "busy", "rejected",
    "stale",  # enable, profile: something changed since the phone's display_setup
})
DISPLAY_CHANGE_ACTIONS = frozenset({"only", "extend_all", "set_primary", "disable", "enable", "profile"})
DISPLAY_SETUP_ACTIONS = frozenset({"enable", "profile"})  # M8.7: id and revision from display_setup
DISPLAY_CHANGE_ID_ACTIONS = DISPLAY_CHANGE_ACTIONS - {"extend_all"}
DISPLAY_REVERT_SECONDS = 15
# What the result of a display change can't say (M8.2). The first two explain "reverted" and
# "adjusted" explains "pending", once; the others describe the PC and stay until they are no
# longer true.
DISPLAY_CHANGE_DETAILS = frozenset({
    "expired", "screens_changed", "adjusted", "temporary", "not_restored", "unverified",
})
DISPLAY_SETUP_RESULTS = frozenset({  # CONTEXT.md §6.5 item 11
    "ok", "stale", "not_found", "name_taken", "limit", "ambiguous", "busy", "failed", "unavailable",
})
POWER_ACTIONS = frozenset({"lock", "sleep", "restart", "shutdown"})
POWER_RESULTS = frozenset({"ok", "failed", "other_users", "busy", "unavailable", "timer_active"})
TIMER_ACTIONS = frozenset({"sleep", "shutdown", "hibernate"})
TIMER_MIN_S, TIMER_MAX_S = 1, 86_400
TIMER_RESULTS = frozenset({"ok", "disabled", "stale", "too_late", "unavailable", "failed"})
TIMER_OUTCOMES = frozenset({  # how a timer ended (CONTEXT.md §6.5 item 9)
    "done", "accepted", "blocked", "unverified", "failed", "other_users", "locked", "canceled",
    "interrupted", "missed", "revoked", "display_trial", "busy", "not_saved", "unavailable",
})
APP_RESULTS = frozenset({  # CONTEXT.md §6.5 item 10
    "focused", "opened", "started", "focus_denied", "multiple", "missing", "changed", "stale",
    "disabled", "locked", "admin", "busy", "failed", "unverified", "closed",
})
WINDOW_RESULTS = frozenset({  # CONTEXT.md §6.5 item 12
    "ok", "no_window", "not_found", "failed", "busy"})
MAX_ICON_BYTES = 48 * 1024  # one app icon as PNG
WINDOW_LIST_RESULTS = frozenset({"ok", "disabled", "locked", "not_found", "busy", "failed"})
WINDOW_STATES = frozenset({"normal", "maximized", "minimized", "fullscreen"})
WINDOW_ACTIONS = frozenset({"focus", "move", "restore_move", "minimize", "maximize", "restore", "close"})
WINDOW_ACTION_RESULTS = frozenset({  # CONTEXT.md §6.5 item 15
    "ok", "disabled", "locked", "expired", "gone", "not_found", "unavailable", "denied", "busy", "failed",
    "unverified", "requested"})
MAX_LISTED_WINDOWS = 64
MAX_WINDOW_LIST_BYTES = 48 * 1024  # UTF-8, the whole answer
MAX_WINDOW_NAME_LEN = 64
MAX_WINDOW_TITLE_LEN = 96
JUMP_DETAILS = frozenset({"tab_activated", "focused", "window_only", "focus_denied", "cursor_only"})
# Phone keyboard popup modes, least to most automatic (order matters: see focus_rules).
KEYBOARD_POPUP_MODES = ("disabled", "manual", "smart")
FOCUS_INTENT_OPEN = "open"  # the user clicked into the field (or Ctrl+L etc.): open the keyboard
FOCUS_INTENT_HINT = "hint"  # focus moved there by itself (page script, autofocus): badge only
FOCUS_INTENTS = frozenset({FOCUS_INTENT_OPEN, FOCUS_INTENT_HINT})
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
    share_id: str | None = None  # knows how to take turns; the same for all connections of one app run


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
    """Session settings; a field left out (None) keeps its current value."""

    sensitivity: float | None = None
    keyboard_popup_mode: str | None = None


@dataclass(frozen=True)
class PingMessage:
    ts: int


@dataclass(frozen=True)
class MediaSessionMessage:
    """Control (or just ``query``) a media session such as a browser video.

    ``session`` picks one of the ids from the last ``media_state``; ``None``
    lets the server choose (the only playing one, else Windows' current one).
    ``offset`` is the relative jump in seconds for ``seek`` (e.g. -15 / 15).
    """

    action: str
    session: str | None = None
    offset: float = 0.0
    follow_cursor: bool = False
    tab: str | None = None  # jump_tab only: an id from the last media_tabs
    fullscreen: bool = False  # jump_tab only: also make the video fullscreen
    browser: bool = False


BROWSER_ACTIONS = frozenset({"back", "forward", "close_tab", "new_tab", "reopen", "previous_tab",
                             "next_tab", "refresh", "address", "find", "downloads", "history", "menu"})


@dataclass(frozen=True)
class BrowserActionMessage:
    action: str
    browser_ref: str


@dataclass(frozen=True)
class GetDisplaysMessage:
    """Ask for the PC's displays (answered with ``displays``)."""


@dataclass(frozen=True)
class SetDisplayConfigMessage:
    """Change the Windows display setup (M5.3); auto-reverts unless confirmed.

    ``action``: ``only`` (just ``id`` stays active), ``extend_all`` (every connected
    display active, extended desktop), ``set_primary`` (``id`` becomes primary at
    0,0), ``disable`` (``id`` is switched off), ``enable`` (one display that is off
    comes on), ``profile`` (exactly the displays of profile ``id``, optionally with
    another ``primary``). ``id`` is required except for ``extend_all``, ``revision``
    for the last two.
    """

    action: str
    id: str | None = None
    revision: str | None = None
    primary: str | None = None


@dataclass(frozen=True)
class DisplaySetupGetMessage:
    """Ask for connected displays that are off and for the profiles (M8.7)."""

    request_id: str


@dataclass(frozen=True)
class DisplayProfileSaveMessage:
    request_id: str
    revision: str  # of the display_setup the user looked at
    name: str
    id: str | None = None  # None: a new profile
    primary: str | None = None  # id of a display; None: as it is
    capture: bool = False  # save the layout that is on now


@dataclass(frozen=True)
class DisplayProfileDeleteMessage:
    request_id: str
    id: str


DisplaySetupRequest = DisplaySetupGetMessage | DisplayProfileSaveMessage | DisplayProfileDeleteMessage


@dataclass(frozen=True)
class ConfirmDisplayChangeMessage:
    """Keep (``keep: true``) or undo right now (``keep: false``) the pending display change."""

    keep: bool = True


@dataclass(frozen=True)
class FocusDisplayMessage:
    """Move the cursor to a display and/or lock it there (answered with ``displays``).

    ``jump`` warps the cursor to the display's centre. ``lock: true`` keeps every
    phone move on that display (the cursor is moved there first if it is
    elsewhere); ``lock: false`` releases any lock. ``id: None`` (only with
    ``lock: false``) just unlocks.
    """

    id: str | None
    lock: bool = False
    jump: bool = True


@dataclass(frozen=True)
class SetBrightnessMessage:
    id: str
    brightness: int


@dataclass(frozen=True)
class SetAppVolumeMessage:
    session: str
    app_volume: int
    follow_cursor: bool = False
    muted: bool | None = None  # None = leave the app's mute switch alone


@dataclass(frozen=True)
class RenameDisplayMessage:
    """Set a display's nickname, or clear it with None."""

    id: str
    name: str | None


@dataclass(frozen=True)
class ClipboardGetMessage:
    request_id: str


@dataclass(frozen=True)
class ClipboardSetMessage:
    request_id: str
    text: str = field(repr=False)


@dataclass(frozen=True)
class PowerMessage:
    action: str


@dataclass(frozen=True)
class TimerGetMessage:
    request_id: str


@dataclass(frozen=True)
class TimerSetMessage:
    """Start the sleep timer, or replace exactly the one that ``id`` and ``revision`` name."""

    request_id: str
    action: str
    seconds: int
    id: str | None = None
    revision: int | None = None


@dataclass(frozen=True)
class TimerCancelMessage:
    request_id: str
    id: str
    revision: int


TimerMessage = Union[TimerGetMessage, TimerSetMessage, TimerCancelMessage]


@dataclass(frozen=True)
class AppsGetMessage:
    request_id: str


@dataclass(frozen=True)
class AppLaunchMessage:
    """Open one app that the owner approved on the PC. It can only be named, never described."""

    request_id: str
    id: str
    start: bool = True  # False: only bring its window forward, never start it (M9.2)
    display_id: str | None = None  # where exactly this window should go afterwards (M9.2)


@dataclass(frozen=True)
class CursorWatchMessage:
    """Report the PC's cursor position while ``on``: the phone shows it now."""

    on: bool


@dataclass(frozen=True)
class TurnAckMessage:
    """The phone knows of this turn; whatever it sends from here on belongs to it or a later one."""

    turn: int


@dataclass(frozen=True)
class WindowsGetMessage:
    request_id: str


@dataclass(frozen=True)
class WindowMoveMessage:
    """Move the foreground window to ``display_id``, or, with ``from_display_id``, the topmost
    window of that display."""

    request_id: str
    display_id: str
    from_display_id: str | None = None


@dataclass(frozen=True)
class IconGetMessage:
    request_id: str
    key: str  # an ``icon_key`` that this PC sent before


@dataclass(frozen=True)
class WindowListGetMessage:
    """Every window, or only those on one display, those of one approved app, or a listed one as it
    is now (never two of them)."""

    request_id: str
    display_id: str | None = None
    app_id: str | None = None
    ref: str | None = None


@dataclass(frozen=True)
class WindowActionMessage:
    """Do one thing to exactly the window that ``ref`` stands for (M9.2)."""

    request_id: str
    ref: str = field(repr=False)
    action: str  # one of WINDOW_ACTIONS
    display_id: str | None = None  # only for "move" and "restore_move"


DeskMessage = Union[WindowsGetMessage, WindowMoveMessage]

ClientMessage = Union[
    TurnAckMessage, CursorWatchMessage, WindowsGetMessage, WindowMoveMessage, IconGetMessage,
    WindowListGetMessage, WindowActionMessage,
    ClipboardGetMessage, ClipboardSetMessage,
    AuthMessage, MoveMessage, ClickMessage, MouseButtonMessage, ScrollMessage,
    TextMessage, KeyMessage, MediaMessage, ConfigMessage, PingMessage,
    MediaSessionMessage, BrowserActionMessage, GetDisplaysMessage, FocusDisplayMessage, RenameDisplayMessage,
    SetBrightnessMessage, SetAppVolumeMessage, SetDisplayConfigMessage,
    ConfirmDisplayChangeMessage, PowerMessage,
    TimerGetMessage, TimerSetMessage, TimerCancelMessage, AppsGetMessage, AppLaunchMessage,
    DisplaySetupGetMessage, DisplayProfileSaveMessage, DisplayProfileDeleteMessage,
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
    clipboard_text: bool = False
    power: tuple[str, ...] = ()  # the power actions this PC offers
    timer: tuple[str, ...] | None = None  # what the sleep timer offers; None: no timer here
    apps: bool | None = None  # may this phone open the approved apps; None: not here
    display_setup: bool = False  # displays that are off and profiles are offered (M8.7)
    windows: bool = False  # the foreground window can be shown and moved
    cursor: bool = False  # the cursor's position can be watched
    turns: ControlMessage | None = None  # this connection takes turns with another phone (M9.8)
    window_list: bool | None = None  # may this phone list the open windows (M9.1); None: not here
    window_actions: bool | None = None  # and bring them forward or move them (M9.2); None: not here


@dataclass(frozen=True)
class ClipboardResultMessage:
    request_id: str
    result: str
    text: str | None = field(default=None, repr=False)


@dataclass(frozen=True)
class PongMessage:
    ts: int


@dataclass(frozen=True)
class ErrorMessage:
    code: str
    message: str


@dataclass(frozen=True)
class FocusMessage:
    """Keyboard focus on the PC moved into (``True``) or out of a text field.

    ``intent`` (only with ``text_input: true``) says whether the phone should open
    its keyboard (``"open"``) or just show a badge (``"hint"``). Old servers omit
    it, which clients read as ``"open"``.
    """

    text_input: bool
    intent: str | None = None


@dataclass(frozen=True)
class MediaSession:
    """One media session as Windows reports it (an app, e.g. Chrome's playing tab)."""

    id: str
    app: str
    title: str = ""
    artist: str = ""
    status: str = "unknown"  # playing | paused | stopped | changing | opened | closed | unknown
    position: float | None = None  # seconds from the start, None when unknown
    duration: float | None = None
    can_play_pause: bool = False
    can_seek: bool = False
    can_next: bool = False
    can_previous: bool = False
    current: bool = False  # Windows' own "current session" (what the media keys control)
    app_volume: int | None = None
    app_muted: bool | None = None
    can_jump: bool = False
    # Worker-local monitor data, never accepted from the phone.
    monitor_center: tuple[int, int] | None = None
    under_cursor: bool = False
    display_id: str | None = None
    display_name: str | None = None
    monitor_rect: tuple[int, int, int, int] | None = field(default=None, repr=False)
    # Only for a resolved Jump on the PC. Never serialized or parsed.
    jump_window: tuple[int, str] | None = field(default=None, repr=False, compare=False)


@dataclass(frozen=True)
class MediaStateMessage:
    """Reply to ``media_session``: every session plus the one commands go to."""

    available: bool
    sessions: tuple[MediaSession, ...] = ()
    target: str | None = None
    result: str | None = None  # outcome of a command; None for a plain query
    can_target_fullscreen: bool = False
    video_fullscreen: bool | None = None  # state of this snapshot's target, if observed
    system_muted: bool | None = None  # the PC's main volume; None = unknown
    can_list_tabs: bool = False  # list_tabs / jump_tab are offered now
    browser_ref: str | None = None


@dataclass(frozen=True)
class BrowserTab:
    """A browser tab with sound."""

    id: str  # valid until the next list
    app: str
    title: str
    state: str  # playing | muted (muted in the browser)
    selected: bool = False  # the visible tab of its window
    under_cursor: bool = False  # its window is on the display that holds the cursor
    display_id: str | None = None
    display_name: str | None = None
    # Worker-local monitor data, never sent.
    monitor_center: tuple[int, int] | None = field(default=None, repr=False)
    monitor_rect: tuple[int, int, int, int] | None = field(default=None, repr=False)


@dataclass(frozen=True)
class MediaTabsMessage:
    """Reply to ``media_session`` ``list_tabs``."""

    available: bool
    tabs: tuple[BrowserTab, ...] = ()
    complete: bool = True  # False: a limit was reached, tabs may be missing


@dataclass(frozen=True)
class DisplayInfo:
    """One active display. Rect and position are physical pixels on the virtual desktop."""

    id: str  # stable while the PC runs: adapter LUID + target id (CCD)
    name: str  # EDID friendly name, e.g. "TCL TV"; "Display 2" when the monitor has none
    x: int
    y: int
    width: int
    height: int
    scale: float = 1.0  # Windows display scale (1.5 = 150 %)
    refresh_hz: float | None = None
    primary: bool = False
    cursor: bool = False  # the cursor is on this display right now
    nickname: str | None = None
    can_rename: bool = False
    stable_key: str | None = field(default=None, repr=False, compare=False)  # backend only
    brightness: int | None = None


@dataclass(frozen=True)
class DisplaysMessage:
    """Reply to ``get_displays`` / ``focus_display`` / ``rename_display`` / media ``jump``."""

    available: bool
    displays: tuple[DisplayInfo, ...] = ()
    locked: str | None = None  # id of the display the cursor is locked to
    result: str | None = None  # command outcome; None for get_displays
    jump_detail: str | None = None  # media jump outcome detail when result == "ok"
    change_detail: str | None = None  # one of DISPLAY_CHANGE_DETAILS
    can_switch: bool = True  # False: this session may not change the setup (remote route)


@dataclass(frozen=True)
class DisplayChangePendingMessage:
    """A display change was applied and is undone in ``seconds`` unless confirmed."""

    seconds: int
    remaining_ms: int | None = None  # exact time left when this was sent (M8.2)


@dataclass(frozen=True)
class DisplayTarget:
    """One connected display, on or off (M8.7)."""

    id: str
    name: str
    state: str  # active | available | busy | ambiguous
    primary: bool = False
    x: int | None = None  # None while it is off
    y: int | None = None
    width: int | None = None  # its preferred size while it is off
    height: int | None = None
    nickname: str | None = None
    stable_key: str | None = field(default=None, repr=False, compare=False)  # backend only
    # Backend only: the outputs of the graphics card that can drive it, the one in use first.
    sources: tuple[tuple[int, int], ...] = field(default=(), repr=False, compare=False)


@dataclass(frozen=True)
class ProfilePlace:
    """Where a profile puts one display."""

    id: str
    x: int
    y: int
    width: int
    height: int


@dataclass(frozen=True)
class ProfileInfo:
    id: str
    name: str
    state: str  # ready | missing | ambiguous | busy
    active: bool = False
    primary: str | None = None
    displays: tuple[ProfilePlace, ...] = ()
    missing: tuple[str, ...] = ()  # names of displays it can't use


@dataclass(frozen=True)
class DisplaySetupMessage:
    request_id: str
    available: bool
    result: str | None = None  # one of DISPLAY_SETUP_RESULTS; None for display_setup_get
    revision: str = ""
    targets: tuple[DisplayTarget, ...] = ()
    profiles: tuple[ProfileInfo, ...] = ()


@dataclass(frozen=True)
class PowerResultMessage:
    """``"ok"`` for restart and shut down only means that Windows accepted it: an app can still stop it."""

    action: str
    result: str


@dataclass(frozen=True)
class LockStateMessage:
    """The PC was locked or unlocked. Nobody can control it from the phone while it is locked."""

    locked: bool


@dataclass(frozen=True)
class TimerInfo:
    """The active sleep timer."""

    id: str
    revision: int
    state: str  # running | executing
    action: str
    seconds: int
    remaining_ms: int


@dataclass(frozen=True)
class TimerOutcome:
    """How the last sleep timer ended."""

    action: str
    result: str  # one of TIMER_OUTCOMES
    at: int  # ms since 1970, for display only


@dataclass(frozen=True)
class TimerStateMessage:
    actions: tuple[str, ...]
    timer: TimerInfo | None = None
    last: TimerOutcome | None = None
    request_id: str | None = None  # None: the PC reports a change by itself
    result: str | None = None  # one of TIMER_RESULTS, only for timer_set and timer_cancel


@dataclass(frozen=True)
class AppInfo:
    """All that a phone learns about an approved app."""

    id: str
    name: str
    icon: str
    pin: bool
    running: bool | None = None
    icon_key: str | None = None  # the program's own icon, for ``icon_get``
    display_id: str | None = None  # the display with its only window
    can_switch: bool = False  # its window can be brought forward without ever starting it (M9.2)


@dataclass(frozen=True)
class AppsStateMessage:
    allowed: bool
    apps: tuple[AppInfo, ...] = ()
    request_id: str | None = None  # None: the PC reports a change by itself


@dataclass(frozen=True)
class AppResultMessage:
    request_id: str
    id: str
    result: str  # one of APP_RESULTS
    placed: str | None = None  # one of WINDOW_ACTION_RESULTS, if it had a display to go to


@dataclass(frozen=True)
class ControlMessage:
    """Whose turn it is, as one of the two phones sees it."""

    state: str  # free | yours | busy
    turn: int


@dataclass(frozen=True)
class CursorMessage:
    """Physical pixels of the virtual desktop, like the places in ``displays``."""

    x: int
    y: int


@dataclass(frozen=True)
class WindowInfo:
    """All that a phone learns about the foreground window: the program, never its title."""

    name: str
    display_id: str | None = None
    icon_key: str | None = None
    number: int | None = None  # as in the window list, for a phone that may see it


@dataclass(frozen=True)
class WindowsStateMessage:
    request_id: str
    window: WindowInfo | None = None  # None: the desktop or nothing is in front
    result: str | None = None  # one of WINDOW_RESULTS, for a move


@dataclass(frozen=True)
class ListedWindow:
    """All that a phone learns about one open window. ``ref`` is random and says nothing about it."""

    ref: str
    name: str
    state: str = "normal"  # one of WINDOW_STATES
    number: int | None = None  # tells windows with the same name apart
    display_id: str | None = None  # None: not certain
    front: bool = False
    icon_key: str | None = None
    title: str | None = field(default=None, repr=False)  # only with the owner's consent
    app_ids: tuple[str, ...] = ()  # the approved apps that it belongs to
    actions: tuple[str, ...] = ()  # of WINDOW_ACTIONS: what this phone may do with it now


@dataclass(frozen=True)
class WindowListMessage:
    """``request_id`` None: the PC's switches were changed, forget the list."""

    allowed: bool
    windows: tuple[ListedWindow, ...] = ()
    request_id: str | None = None
    result: str | None = None  # one of WINDOW_LIST_RESULTS
    partial: bool = False
    can_act: bool = False  # the owner allows this phone to act on listed windows


@dataclass(frozen=True)
class WindowResultMessage:
    """What came of a ``window_action``. ``window``: the same window, read back, under a new ref."""

    request_id: str
    result: str  # one of WINDOW_ACTION_RESULTS
    window: ListedWindow | None = None


@dataclass(frozen=True)
class IconMessage:
    request_id: str
    key: str
    png: bytes | None = field(default=None, repr=False)  # None: not known (any more)


ServerMessage = Union[
    ControlMessage, CursorMessage, WindowsStateMessage, WindowListMessage, WindowResultMessage, IconMessage,
    AppsStateMessage, AppResultMessage, DisplaySetupMessage,
    DisplayChangePendingMessage, PowerResultMessage, LockStateMessage, TimerStateMessage,
    ClipboardResultMessage,
    HelloMessage, AuthOkMessage, PongMessage, ErrorMessage, FocusMessage, MediaStateMessage,
    MediaTabsMessage, DisplaysMessage,
]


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
    try:
        f = float(v)
    except OverflowError as exc:
        raise _invalid(f"Field '{name}' is out of range") from exc
    if not math.isfinite(f):
        raise _invalid(f"Field '{name}' must be finite")
    return f


def _delta(d: dict[str, Any], name: str) -> float:
    return max(-MAX_DELTA, min(MAX_DELTA, _float(d, name)))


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


def _bool(d: dict[str, Any], name: str, default: bool) -> bool:
    v = d.get(name)
    if v is None:
        return default
    if not isinstance(v, bool):
        raise _invalid(f"Field '{name}' must be a boolean")
    return v


def _choice(d: dict[str, Any], name: str, allowed: frozenset[str], label: str) -> str:
    v = _str(d, name)
    if v not in allowed:
        raise _invalid(f"Unsupported {label}: {v[:MAX_ECHO_LEN]!r}")
    return v


# ---- per-type parsers ----------------------------------------------------

def _p_auth(d: dict[str, Any]) -> AuthMessage:
    pin = _str(d, "pin")
    name = _str(d, "client_name", required=False)
    if len(pin) > MAX_PIN_LEN or len(name) > MAX_CLIENT_NAME_LEN:
        raise _invalid("auth field too long")
    share_id = d.get("share_id")
    if share_id is not None and (not isinstance(share_id, str)
                                 or not re.fullmatch(r"[A-Za-z0-9-]{8,64}", share_id)):
        raise _invalid("Invalid share ID")
    return AuthMessage(pin=pin, client_name=name, share_id=share_id)


def _p_turn_ack(d: dict[str, Any]) -> TurnAckMessage:
    turn = _int(d, "turn")
    if turn < 0:
        raise _invalid("Field 'turn' must not be negative")
    return TurnAckMessage(turn)


def _p_move(d: dict[str, Any]) -> MoveMessage:
    dt = max(DT_MIN, min(DT_MAX, _int(d, "dt")))
    return MoveMessage(dx=_delta(d, "dx"), dy=_delta(d, "dy"), dt=dt)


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
    return ScrollMessage(dx=_delta(d, "dx"), dy=_delta(d, "dy"))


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
    s: float | None = None
    if d.get("sensitivity") is not None:
        s = _float(d, "sensitivity")
        if not SENSITIVITY_MIN <= s <= SENSITIVITY_MAX:
            raise _invalid(f"Field 'sensitivity' must be in [{SENSITIVITY_MIN}, {SENSITIVITY_MAX}]")
    mode: str | None = None
    if d.get("keyboard_popup_mode") is not None:
        mode = _choice(d, "keyboard_popup_mode", frozenset(KEYBOARD_POPUP_MODES),
                       "keyboard_popup_mode")
    if s is None and mode is None:
        raise _invalid("config needs 'sensitivity' and/or 'keyboard_popup_mode'")
    return ConfigMessage(sensitivity=s, keyboard_popup_mode=mode)


def _p_ping(d: dict[str, Any]) -> PingMessage:
    return PingMessage(ts=_int(d, "ts"))


def _p_media_session(d: dict[str, Any]) -> MediaSessionMessage:
    action = _choice(d, "action", MEDIA_SESSION_ACTIONS, "media session action")
    session: str | None = None
    if d.get("session") is not None:
        session = _str(d, "session")
        if not 1 <= len(session) <= MAX_MEDIA_SESSION_ID_LEN:
            raise _invalid(f"Field 'session' must be 1..{MAX_MEDIA_SESSION_ID_LEN} characters")
    if action == "jump" and session is None:
        raise _invalid("Jump requires a media session ID")
    if action in FULLSCREEN_ACTIONS and session is None:
        raise _invalid("Targeted fullscreen requires a media session ID")
    offset = 0.0
    if action == "seek":
        offset = _float(d, "offset")
        if offset == 0 or abs(offset) > MAX_SEEK_OFFSET_S:
            raise _invalid(f"Field 'offset' must be non-zero and within +/-{MAX_SEEK_OFFSET_S:g} s")
    tab: str | None = None
    if action == "jump_tab":
        tab = _str(d, "tab")
        if not 1 <= len(tab) <= MAX_TAB_ID_LEN:
            raise _invalid(f"Field 'tab' must be 1..{MAX_TAB_ID_LEN} characters")
    return MediaSessionMessage(action=action, session=session, offset=offset,
                               browser=action == "query" and _bool(d, "browser", False),
                               follow_cursor=_bool(d, "follow_cursor", False), tab=tab,
                               fullscreen=action in ("jump", "jump_tab") and _bool(d, "fullscreen", False))


def _p_browser_action(d: dict[str, Any]) -> BrowserActionMessage:
    ref = _str(d, "browser_ref")
    if len(ref) != 16 or any(c not in "0123456789abcdef" for c in ref):
        raise _invalid("Invalid browser reference")
    return BrowserActionMessage(_choice(d, "action", BROWSER_ACTIONS, "browser action"), ref)


def _p_get_displays(d: dict[str, Any]) -> GetDisplaysMessage:
    return GetDisplaysMessage()


def _display_id(d: dict[str, Any], name: str = "id") -> str:
    display_id = _str(d, name)
    if not 1 <= len(display_id) <= MAX_DISPLAY_ID_LEN:
        raise _invalid(f"Field '{name}' must be 1..{MAX_DISPLAY_ID_LEN} characters")
    return display_id


def _short_id(d: dict[str, Any], name: str) -> str:
    value = d.get(name)
    if not isinstance(value, str) or not re.fullmatch(r"[a-zA-Z0-9-]{1,64}", value):
        raise _invalid(f"Invalid field '{name}'")
    return value


def _p_set_display_config(d: dict[str, Any]) -> SetDisplayConfigMessage:
    action = _choice(d, "action", DISPLAY_CHANGE_ACTIONS, "display action")
    if action in DISPLAY_SETUP_ACTIONS:
        primary = action == "profile" and d.get("primary") is not None
        return SetDisplayConfigMessage(action, _display_id(d), _short_id(d, "revision"),
                                       _display_id(d, "primary") if primary else None)
    if action in DISPLAY_CHANGE_ID_ACTIONS:
        return SetDisplayConfigMessage(action, _display_id(d))
    return SetDisplayConfigMessage(action)


def _p_focus_display(d: dict[str, Any]) -> FocusDisplayMessage:
    display_id = _display_id(d) if d.get("id") is not None else None
    lock = _bool(d, "lock", False)
    jump = _bool(d, "jump", True)
    if display_id is None:
        if lock:
            raise _invalid("Field 'id' is required to lock the cursor")
        jump = False  # no display: this is just "unlock"
    return FocusDisplayMessage(id=display_id, lock=lock, jump=jump)


def _display_setup(d: dict[str, Any]) -> DisplaySetupRequest:
    """Exact field sets: a misspelled ``capture`` must not save something else."""
    rid = _request_id(d)
    extra = set(d) - {"type", "request_id"}
    if d["type"] == "display_setup_get" and not extra:
        return DisplaySetupGetMessage(rid)
    if d["type"] == "display_profile_delete" and extra == {"id"}:
        return DisplayProfileDeleteMessage(rid, _short_id(d, "id"))
    if (d["type"] == "display_profile_save" and {"revision", "name"} <= extra
            and extra <= {"revision", "name", "id", "primary", "capture"}):
        try:
            name = profile_name(_str(d, "name"))
        except ValueError as exc:
            raise _invalid(str(exc)) from exc
        msg = DisplayProfileSaveMessage(
            rid, _short_id(d, "revision"), name, _short_id(d, "id") if "id" in d else None,
            _display_id(d, "primary") if "primary" in d else None, _bool(d, "capture", False))
        if msg.id is not None or msg.capture:
            return msg
    raise _invalid("Invalid display profile payload")


def _trimmed(name: str, limit: int, what: str) -> str:
    name = name.strip()
    if len(name) > limit:
        raise ValueError(f"{what} must be at most {limit} characters")
    try:
        name.encode("utf-8")
    except UnicodeEncodeError as exc:
        raise ValueError(f"{what} must be valid Unicode") from exc
    return name


def normalize_display_nickname(name: str) -> str | None:
    """Trim a nickname and validate its character count and Unicode encoding."""
    return _trimmed(name, MAX_DISPLAY_NICKNAME_LEN, "Display nickname") or None


def profile_name(name: str) -> str:
    """Trim the name of a display profile; ValueError if it can't be one."""
    name = _trimmed(name, MAX_PROFILE_NAME_LEN, "Profile name")
    if not name.isprintable() or not name:
        raise ValueError("Profile name must have at least one character and no line breaks")
    return name


def _percent(d: dict[str, Any], name: str) -> int:
    value = _int(d, name)
    if not 0 <= value <= 100:
        raise _invalid(f"Field '{name}' must be 0..100")
    return value


def _p_app_volume(d: dict[str, Any]) -> SetAppVolumeMessage:
    session = _str(d, "session")
    if not 1 <= len(session) <= MAX_MEDIA_SESSION_ID_LEN:
        raise _invalid("Invalid media session")
    return SetAppVolumeMessage(session, _percent(d, "app_volume"), _bool(d, "follow_cursor", False),
                               _bool(d, "muted", False) if d.get("muted") is not None else None)


def _p_rename_display(d: dict[str, Any]) -> RenameDisplayMessage:
    display_id = _display_id(d)
    if "name" in d and d["name"] is None:
        return RenameDisplayMessage(display_id, None)
    try:
        name = normalize_display_nickname(_str(d, "name"))
    except ValueError as exc:
        raise _invalid(str(exc)) from exc
    return RenameDisplayMessage(display_id, name)


def clipboard_text(value: object) -> str:
    if not isinstance(value, str):
        raise ValueError("not_text")
    text = value.replace("\r\n", "\n").replace("\r", "\n")
    if not text:
        raise ValueError("empty")
    if len(text) > 4096:
        raise ValueError("too_large")
    if re.search(r"[\x00\ud800-\udfff]", text):
        raise ValueError("not_text")
    return text


def _request_id(d: dict[str, Any]) -> str:
    rid = d.get("request_id")
    if not isinstance(rid, str) or not re.fullmatch(r"[a-zA-Z0-9-]{1,64}", rid):
        raise _invalid("Invalid request ID")
    return rid


def _clipboard(d: dict[str, Any]) -> ClipboardGetMessage | ClipboardSetMessage:
    rid = _request_id(d)
    if d["type"] == "clipboard_get" and set(d) == {"type", "request_id"}:
        return ClipboardGetMessage(rid)
    if d["type"] == "clipboard_set" and set(d) == {"type", "request_id", "text"}:
        try:
            return ClipboardSetMessage(rid, clipboard_text(d["text"]))
        except ValueError:
            pass
    raise _invalid("Invalid clipboard payload")


def _strict_int(d: dict[str, Any], name: str, low: int, high: int) -> int:
    value = d.get(name)
    if type(value) is not int or not low <= value <= high:
        raise _invalid(f"Field '{name}' must be a whole number from {low} to {high}")
    return value


def _timer(d: dict[str, Any]) -> TimerMessage:
    """Exact field sets: a unit or a misspelled revision must not be ignored here."""
    rid = _request_id(d)
    extra = set(d) - {"type", "request_id"}
    kind = d["type"]
    if kind == "timer_get" and not extra:
        return TimerGetMessage(rid)
    timer_id, revision = None, None
    if extra >= {"id", "revision"}:
        timer_id = d["id"]
        if not isinstance(timer_id, str) or not re.fullmatch(r"[a-zA-Z0-9-]{1,64}", timer_id):
            raise _invalid("Invalid timer ID")
        revision = _strict_int(d, "revision", 1, MAX_REVISION)
        extra -= {"id", "revision"}
    if kind == "timer_set" and extra == {"action", "seconds"}:
        return TimerSetMessage(rid, _choice(d, "action", TIMER_ACTIONS, "timer action"),
                               _strict_int(d, "seconds", TIMER_MIN_S, TIMER_MAX_S), timer_id, revision)
    if kind == "timer_cancel" and not extra and timer_id is not None and revision is not None:
        return TimerCancelMessage(rid, timer_id, revision)
    raise _invalid("Invalid timer payload")


def _app(d: dict[str, Any]) -> AppsGetMessage | AppLaunchMessage:
    """Exact field sets: nobody may believe that a path or a parameter was used."""
    rid = _request_id(d)
    extra = set(d) - {"type", "request_id"}
    if d["type"] == "apps_get" and not extra:
        return AppsGetMessage(rid)
    if (d["type"] == "app_launch" and "id" in extra and extra <= {"id", "start", "display_id"} and _is_app_id(d["id"])
            and isinstance(d.get("start", True), bool)):
        return AppLaunchMessage(rid, d["id"], d.get("start", True),
                                _display_id(d, "display_id") if "display_id" in d else None)
    raise _invalid("Invalid app payload")


def _is_app_id(value: object) -> bool:
    return isinstance(value, str) and re.fullmatch(r"[a-zA-Z0-9-]{1,64}", value) is not None


def _is_window_ref(value: object) -> bool:
    return isinstance(value, str) and re.fullmatch(r"[a-zA-Z0-9_-]{1,64}", value) is not None


def _desk(d: dict[str, Any]) -> DeskMessage | WindowListGetMessage | WindowActionMessage | IconGetMessage:
    """Exact field sets, as for the apps."""
    rid = _request_id(d)
    extra = set(d) - {"type", "request_id"}
    kind = d["type"]
    if kind == "windows_get" and not extra:
        return WindowsGetMessage(rid)
    if kind == "window_move" and "display_id" in extra and extra <= {"display_id", "from_display_id"}:
        return WindowMoveMessage(rid, _display_id(d, "display_id"),
                                 _display_id(d, "from_display_id") if "from_display_id" in d else None)
    if kind == "window_list_get" and not extra:
        return WindowListGetMessage(rid)
    if kind == "window_list_get" and extra == {"display_id"}:
        return WindowListGetMessage(rid, display_id=_display_id(d, "display_id"))
    if kind == "window_list_get" and extra == {"app_id"} and _is_app_id(d["app_id"]):
        return WindowListGetMessage(rid, app_id=d["app_id"])
    if kind == "window_list_get" and extra == {"ref"} and _is_window_ref(d["ref"]):
        return WindowListGetMessage(rid, ref=d["ref"])
    if (kind == "window_action" and _is_window_ref(d.get("ref"))
            and extra == ({"ref", "action", "display_id"} if d.get("action") in ("move", "restore_move")
                          else {"ref", "action"})):
        return WindowActionMessage(rid, d["ref"], _choice(d, "action", WINDOW_ACTIONS, "window action"),
                                   _display_id(d, "display_id") if "display_id" in d else None)
    key = d.get("key")
    if kind == "icon_get" and extra == {"key"} and isinstance(key, str) and re.fullmatch(r"[0-9a-f]{1,64}", key):
        return IconGetMessage(rid, key)
    raise _invalid("Invalid window payload")


def _cursor_watch(d: dict[str, Any]) -> CursorWatchMessage:
    if "on" not in d:
        raise _invalid("Missing field: 'on'")
    return CursorWatchMessage(_bool(d, "on", False))


_PARSERS: dict[str, Callable[[dict[str, Any]], ClientMessage]] = {
    "clipboard_get": _clipboard, "clipboard_set": _clipboard,
    "auth": _p_auth, "move": _p_move, "click": _p_click,
    "mouse_button": _p_mouse_button, "scroll": _p_scroll, "text": _p_text,
    "key": _p_key, "media": _p_media, "config": _p_config, "ping": _p_ping,
    "turn_ack": _p_turn_ack,
    "browser_action": _p_browser_action,
    "media_session": _p_media_session, "get_displays": _p_get_displays,
    "set_app_volume": _p_app_volume,
    "set_brightness": lambda d: SetBrightnessMessage(_display_id(d), _percent(d, "brightness")),
    "set_display_config": _p_set_display_config,
    "confirm_display_change": lambda d: ConfirmDisplayChangeMessage(_bool(d, "keep", True)),
    "focus_display": _p_focus_display, "rename_display": _p_rename_display,
    "timer_get": _timer, "timer_set": _timer, "timer_cancel": _timer,
    "apps_get": _app, "app_launch": _app,
    "windows_get": _desk, "window_move": _desk, "icon_get": _desk, "cursor_watch": _cursor_watch,
    "window_list_get": _desk, "window_action": _desk,
    "display_setup_get": _display_setup, "display_profile_save": _display_setup,
    "display_profile_delete": _display_setup,
    "power": lambda d: PowerMessage(_choice(d, "action", POWER_ACTIONS, "power action")),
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
        raise ProtocolError("UNKNOWN_TYPE", f"Unknown message type: {mtype[:MAX_ECHO_LEN]!r}")
    return parser(data)


# ---- serialization -------------------------------------------------------

def _dumps(obj: dict[str, Any]) -> str:
    text = json.dumps(obj, separators=(",", ":"), ensure_ascii=False, allow_nan=False)
    # Half an emoji (a title cut in the middle) can't be sent as UTF-8: it becomes "?".
    return text.encode("utf-8", "replace").decode("utf-8")


def _no_nones(d: dict[str, Any]) -> dict[str, Any]:
    return {k: v for k, v in d.items() if v is not None}


def _seconds(v: float | None) -> float | None:
    return None if v is None or not math.isfinite(v) else round(v, 1)


def _media_session_dict(s: MediaSession) -> dict[str, Any]:
    return {
        **({"can_jump": True} if s.can_jump else {}),
        **({"under_cursor": True} if s.under_cursor else {}),
        **({"display_id": s.display_id} if s.display_id is not None else {}),
        **({"display_name": s.display_name} if s.display_name is not None else {}),
        **({"app_volume": s.app_volume} if s.app_volume is not None else {}),
        **({"app_muted": s.app_muted} if s.app_muted is not None else {}),
        "id": s.id, "app": s.app, "title": s.title, "artist": s.artist,
        "status": s.status, "position": _seconds(s.position), "duration": _seconds(s.duration),
        "can_play_pause": s.can_play_pause, "can_seek": s.can_seek,
        "can_next": s.can_next, "can_previous": s.can_previous, "current": s.current,
    }


def _browser_tab_dict(t: BrowserTab) -> dict[str, Any]:
    return {
        "id": t.id, "app": t.app, "title": t.title, "state": t.state, "selected": t.selected,
        **({"under_cursor": True} if t.under_cursor else {}),
        **({"display_id": t.display_id} if t.display_id is not None else {}),
        **({"display_name": t.display_name} if t.display_name is not None else {}),
    }


def _display_dict(d: DisplayInfo) -> dict[str, Any]:
    return {
        **({"brightness": d.brightness} if d.brightness is not None else {}),
        "id": d.id, "name": d.name, "x": d.x, "y": d.y, "width": d.width, "height": d.height,
        "scale": round(d.scale, 2),
        "refresh_hz": None if d.refresh_hz is None else round(d.refresh_hz, 2),
        "primary": d.primary, "cursor": d.cursor,
        "nickname": d.nickname, "can_rename": d.can_rename,
    }


def _listed_window(window: ListedWindow) -> dict[str, Any]:
    """Without what is not known, and without what goes without saying."""
    return {name: list(value) if isinstance(value, tuple) else value for name, value in asdict(window).items()
            if value is not None and value is not False and value != ()}


def _read_listed(d: dict[str, Any]) -> ListedWindow:
    return ListedWindow(**{**d, "app_ids": tuple(d.get("app_ids", ())), "actions": tuple(d.get("actions", ()))})


def listed_window_bytes(window: ListedWindow) -> int:
    """What this window adds to a ``window_list``."""
    return len(_dumps(_listed_window(window)).encode("utf-8")) + 1


def serialize_server_message(msg: ServerMessage) -> str:
    if isinstance(msg, HelloMessage):
        return _dumps({"type": "hello", "version": msg.version,
                       "hostname": msg.hostname, "auth_required": msg.auth_required})
    if isinstance(msg, AuthOkMessage):
        return _dumps({"type": "auth_ok", "session_id": msg.session_id,
                       **({"clipboard_text": True} if msg.clipboard_text else {}),
                       **({"power": list(msg.power)} if msg.power else {}),
                       **({"timer": list(msg.timer)} if msg.timer is not None else {}),
                       **({"apps": msg.apps} if msg.apps is not None else {}),
                       **({"display_setup": True} if msg.display_setup else {}),
                       **({"windows": True} if msg.windows else {}),
                       **({"cursor": True} if msg.cursor else {}),
                       **({"window_list": msg.window_list} if msg.window_list is not None else {}),
                       **({"window_actions": msg.window_actions} if msg.window_actions is not None else {}),
                       **({"turns": asdict(msg.turns)} if msg.turns is not None else {})})
    if isinstance(msg, ControlMessage):
        return _dumps({"type": "control", **asdict(msg)})
    if isinstance(msg, CursorMessage):
        return _dumps({"type": "cursor", "x": msg.x, "y": msg.y})
    if isinstance(msg, WindowsStateMessage):
        return _dumps({"type": "windows_state", "request_id": msg.request_id,
                       "window": None if msg.window is None else _no_nones(asdict(msg.window)),
                       **({"result": msg.result} if msg.result is not None else {})})
    if isinstance(msg, WindowListMessage):
        return _dumps({"type": "window_list",
                       **({"request_id": msg.request_id} if msg.request_id is not None else {}),
                       "allowed": msg.allowed, **({"can_act": True} if msg.can_act else {}),
                       "result": msg.result, "partial": msg.partial,
                       "windows": [_listed_window(w) for w in msg.windows]})
    if isinstance(msg, WindowResultMessage):
        return _dumps({"type": "window_result", "request_id": msg.request_id, "result": msg.result,
                       **({"window": _listed_window(msg.window)} if msg.window is not None else {})})
    if isinstance(msg, IconMessage):
        return _dumps({"type": "icon", "request_id": msg.request_id, "key": msg.key,
                       "png": None if msg.png is None else base64.b64encode(msg.png).decode("ascii")})
    if isinstance(msg, ClipboardResultMessage):
        payload = {"type": "clipboard_result", "request_id": msg.request_id, "result": msg.result}
        if msg.result == "ok" and msg.text is not None:
            payload["text"] = clipboard_text(msg.text)
        return _dumps(payload)
    if isinstance(msg, PongMessage):
        return _dumps({"type": "pong", "ts": msg.ts})
    if isinstance(msg, ErrorMessage):
        return _dumps({"type": "error", "code": msg.code, "message": msg.message})
    if isinstance(msg, FocusMessage):
        focus: dict[str, Any] = {"type": "focus", "text_input": msg.text_input}
        if msg.text_input and msg.intent is not None:
            focus["intent"] = msg.intent
        return _dumps(focus)
    if isinstance(msg, MediaStateMessage):
        media = {"type": "media_state", "available": msg.available,
                 "sessions": [_media_session_dict(s) for s in msg.sessions],
                 "target": msg.target, "result": msg.result}
        if msg.can_target_fullscreen:
            media["can_target_fullscreen"] = True
        if msg.video_fullscreen is not None:
            media["video_fullscreen"] = msg.video_fullscreen
        if msg.system_muted is not None:
            media["system_muted"] = msg.system_muted
        if msg.can_list_tabs:
            media["can_list_tabs"] = True
        if msg.browser_ref is not None:
            media["browser_ref"] = msg.browser_ref
        return _dumps(media)
    if isinstance(msg, MediaTabsMessage):
        return _dumps({"type": "media_tabs", "available": msg.available, "complete": msg.complete,
                       "tabs": [_browser_tab_dict(t) for t in msg.tabs]})
    if isinstance(msg, DisplayChangePendingMessage):
        out = {"type": "display_change_pending", "seconds": msg.seconds}
        if msg.remaining_ms is not None:
            out["remaining_ms"] = msg.remaining_ms
        return _dumps(out)
    if isinstance(msg, TimerStateMessage):
        return _dumps({
            "type": "timer_state",
            **({"request_id": msg.request_id} if msg.request_id is not None else {}),
            **({"result": msg.result} if msg.result is not None else {}),
            "actions": list(msg.actions),
            "timer": asdict(msg.timer) if msg.timer is not None else None,
            "last": asdict(msg.last) if msg.last is not None else None})
    if isinstance(msg, AppsStateMessage):
        return _dumps({
            "type": "apps_state",
            **({"request_id": msg.request_id} if msg.request_id is not None else {}),
            "allowed": msg.allowed,
            "apps": [{"id": a.id, "name": a.name, "icon": a.icon, "pin": a.pin,
                      **({"running": a.running} if a.running is not None else {}),
                      **({"icon_key": a.icon_key} if a.icon_key is not None else {}),
                      **({"display_id": a.display_id} if a.display_id is not None else {}),
                      **({"can_switch": True} if a.can_switch else {})} for a in msg.apps]})
    if isinstance(msg, AppResultMessage):
        return _dumps({"type": "app_result", **_no_nones(asdict(msg))})
    if isinstance(msg, DisplaySetupMessage):
        return _dumps({
            "type": "display_setup", "request_id": msg.request_id, "available": msg.available,
            "result": msg.result, "revision": msg.revision,
            "targets": [{"id": t.id, "name": t.name, "nickname": t.nickname, "state": t.state,
                         "primary": t.primary, "x": t.x, "y": t.y, "width": t.width,
                         "height": t.height} for t in msg.targets],
            "profiles": [asdict(p) for p in msg.profiles]})
    if isinstance(msg, PowerResultMessage):
        return _dumps({"type": "power_result", "action": msg.action, "result": msg.result})
    if isinstance(msg, LockStateMessage):
        return _dumps({"type": "lock_state", "locked": msg.locked})
    if isinstance(msg, DisplaysMessage):
        out = {"type": "displays", "available": msg.available,
               "displays": [_display_dict(d) for d in msg.displays],
               "locked": msg.locked, "result": msg.result}
        if msg.jump_detail is not None:
            out["jump_detail"] = msg.jump_detail
        if msg.change_detail is not None:
            out["change_detail"] = msg.change_detail
        if not msg.can_switch:
            out["can_switch"] = False
        return _dumps(out)
    raise TypeError(f"Not a server message: {type(msg).__name__}")


def serialize_client_message(msg: ClientMessage) -> str:
    """Inverse of parse_client_message (used by tests and Python tooling)."""
    if isinstance(msg, ClipboardGetMessage):
        return _dumps({"type": "clipboard_get", "request_id": msg.request_id})
    if isinstance(msg, ClipboardSetMessage):
        return _dumps({"type": "clipboard_set", "request_id": msg.request_id,
                       "text": clipboard_text(msg.text)})
    if isinstance(msg, AuthMessage):
        return _dumps({"type": "auth", "pin": msg.pin, "client_name": msg.client_name,
                       **({"share_id": msg.share_id} if msg.share_id is not None else {})})
    if isinstance(msg, TurnAckMessage):
        return _dumps({"type": "turn_ack", "turn": msg.turn})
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
        cfg: dict[str, Any] = {"type": "config"}
        if msg.sensitivity is not None:
            cfg["sensitivity"] = msg.sensitivity
        if msg.keyboard_popup_mode is not None:
            cfg["keyboard_popup_mode"] = msg.keyboard_popup_mode
        return _dumps(cfg)
    if isinstance(msg, PingMessage):
        return _dumps({"type": "ping", "ts": msg.ts})
    if isinstance(msg, SetDisplayConfigMessage):
        cfg2: dict[str, Any] = {"type": "set_display_config", "action": msg.action}
        if msg.id is not None:
            cfg2["id"] = msg.id
        if msg.revision is not None:
            cfg2["revision"] = msg.revision
        if msg.primary is not None:
            cfg2["primary"] = msg.primary
        return _dumps(cfg2)
    if isinstance(msg, ConfirmDisplayChangeMessage):
        return _dumps({"type": "confirm_display_change", "keep": msg.keep})
    if isinstance(msg, BrowserActionMessage):
        return _dumps({"type": "browser_action", "action": msg.action, "browser_ref": msg.browser_ref})
    if isinstance(msg, MediaSessionMessage):
        out: dict[str, Any] = {"type": "media_session", "action": msg.action}
        if msg.session is not None:
            out["session"] = msg.session
        if msg.follow_cursor:
            out["follow_cursor"] = True
        if msg.action == "seek":
            out["offset"] = msg.offset
        if msg.tab is not None:
            out["tab"] = msg.tab
        if msg.browser:
            out["browser"] = True
        if msg.fullscreen:
            out["fullscreen"] = True
        return _dumps(out)
    if isinstance(msg, GetDisplaysMessage):
        return _dumps({"type": "get_displays"})
    if isinstance(msg, FocusDisplayMessage):
        return _dumps({"type": "focus_display", "id": msg.id, "lock": msg.lock,
                       "jump": msg.jump})
    if isinstance(msg, SetBrightnessMessage):
        return _dumps({"type": "set_brightness", "id": msg.id, "brightness": msg.brightness})
    if isinstance(msg, SetAppVolumeMessage):
        return _dumps({"type": "set_app_volume", "session": msg.session, "app_volume": msg.app_volume,
                       **({"follow_cursor": True} if msg.follow_cursor else {}),
                       **({"muted": msg.muted} if msg.muted is not None else {})})
    if isinstance(msg, RenameDisplayMessage):
        return _dumps({"type": "rename_display", "id": msg.id, "name": msg.name})
    if isinstance(msg, PowerMessage):
        return _dumps({"type": "power", "action": msg.action})
    if isinstance(msg, TimerGetMessage):
        return _dumps({"type": "timer_get", "request_id": msg.request_id})
    if isinstance(msg, TimerSetMessage):
        named = {} if msg.id is None else {"id": msg.id, "revision": msg.revision}
        return _dumps({"type": "timer_set", "request_id": msg.request_id, "action": msg.action,
                       "seconds": msg.seconds, **named})
    if isinstance(msg, TimerCancelMessage):
        return _dumps({"type": "timer_cancel", **asdict(msg)})
    if isinstance(msg, (AppsGetMessage, AppLaunchMessage)):
        return _dumps({"type": "apps_get" if isinstance(msg, AppsGetMessage) else "app_launch",
                       **{k: v for k, v in asdict(msg).items() if v is not None and (k, v) != ("start", True)}})
    if isinstance(msg, DisplaySetupGetMessage):
        return _dumps({"type": "display_setup_get", **asdict(msg)})
    if isinstance(msg, DisplayProfileDeleteMessage):
        return _dumps({"type": "display_profile_delete", **asdict(msg)})
    if isinstance(msg, DisplayProfileSaveMessage):
        return _dumps({"type": "display_profile_save",
                       **{k: v for k, v in asdict(msg).items() if v is not None}})
    if isinstance(msg, CursorWatchMessage):
        return _dumps({"type": "cursor_watch", "on": msg.on})
    if isinstance(msg, (WindowsGetMessage, WindowMoveMessage, IconGetMessage, WindowListGetMessage, WindowActionMessage)):
        kind = {WindowsGetMessage: "windows_get", WindowMoveMessage: "window_move", WindowActionMessage: "window_action",
                IconGetMessage: "icon_get", WindowListGetMessage: "window_list_get"}[type(msg)]
        return _dumps({"type": kind, **_no_nones(asdict(msg))})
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
            return AuthOkMessage(d["session_id"], d.get("clipboard_text") is True, tuple(d.get("power", ())),
                                 tuple(d["timer"]) if "timer" in d else None, d.get("apps"),
                                 d.get("display_setup") is True, d.get("windows") is True,
                                 d.get("cursor") is True,
                                 ControlMessage(**d["turns"]) if "turns" in d else None, d.get("window_list"),
                                 d.get("window_actions"))
        if t == "control":
            return ControlMessage(d["state"], d["turn"])
        if t == "cursor":
            return CursorMessage(d["x"], d["y"])
        if t == "windows_state":
            if d.get("result") is not None and d["result"] not in WINDOW_RESULTS:
                raise _invalid("Invalid result")
            return WindowsStateMessage(
                _request_id(d), None if d["window"] is None else WindowInfo(**d["window"]), d.get("result"))
        if t == "window_list":
            if d["result"] is not None and d["result"] not in WINDOW_LIST_RESULTS:
                raise _invalid("Invalid result")
            return WindowListMessage(
                d["allowed"], tuple(map(_read_listed, d["windows"])),
                _request_id(d) if "request_id" in d else None, d["result"], d["partial"], d.get("can_act") is True)
        if t == "window_result":
            if d["result"] not in WINDOW_ACTION_RESULTS:
                raise _invalid("Invalid result")
            return WindowResultMessage(_request_id(d), d["result"],
                                       _read_listed(d["window"]) if "window" in d else None)
        if t == "icon":
            return IconMessage(_request_id(d), d["key"],
                               None if d["png"] is None else base64.b64decode(d["png"], validate=True))
        if t == "clipboard_result":
            result = d["result"]
            if result not in ("ok", "disabled", "empty", "not_text", "too_large", "busy", "failed"):
                raise _invalid("Invalid result")
            if "text" in d and result != "ok":
                raise _invalid("Unexpected text")
            try:
                text = clipboard_text(d["text"]) if "text" in d else None
            except ValueError:
                raise _invalid("Invalid clipboard text") from None
            return ClipboardResultMessage(_request_id(d), result, text)
        if t == "pong":
            return PongMessage(ts=d["ts"])
        if t == "error":
            return ErrorMessage(code=d["code"], message=d["message"])
        if t == "focus":
            return FocusMessage(text_input=d["text_input"], intent=d.get("intent"))
        if t == "media_state":
            return MediaStateMessage(
                available=d["available"],
                sessions=tuple(MediaSession(**s) for s in d["sessions"]),
                target=d["target"], result=d["result"],
                can_target_fullscreen=d.get("can_target_fullscreen", False),
                video_fullscreen=d.get("video_fullscreen"), system_muted=d.get("system_muted"),
                can_list_tabs=d.get("can_list_tabs", False), browser_ref=d.get("browser_ref"),
            )
        if t == "media_tabs":
            return MediaTabsMessage(available=d["available"], complete=d["complete"],
                                    tabs=tuple(BrowserTab(**x) for x in d["tabs"]))
        if t == "display_change_pending":
            return DisplayChangePendingMessage(seconds=d["seconds"], remaining_ms=d.get("remaining_ms"))
        if t == "power_result":
            return PowerResultMessage(d["action"], d["result"])
        if t == "timer_state":
            return TimerStateMessage(
                tuple(d["actions"]), None if d["timer"] is None else TimerInfo(**d["timer"]),
                None if d["last"] is None else TimerOutcome(**d["last"]),
                d.get("request_id"), d.get("result"))
        if t == "apps_state":
            return AppsStateMessage(d["allowed"], tuple(AppInfo(**a) for a in d["apps"]),
                                    d.get("request_id"))
        if t == "app_result":
            if d["result"] not in APP_RESULTS:
                raise _invalid("Invalid result")
            return AppResultMessage(_request_id(d), d["id"], d["result"], d.get("placed"))
        if t == "display_setup":
            if d["result"] is not None and d["result"] not in DISPLAY_SETUP_RESULTS:
                raise _invalid("Invalid result")
            return DisplaySetupMessage(
                _request_id(d), d["available"], d["result"], d["revision"],
                tuple(DisplayTarget(**x) for x in d["targets"]),
                tuple(ProfileInfo(**{**p, "displays": tuple(ProfilePlace(**x) for x in p["displays"]),
                                     "missing": tuple(p["missing"])}) for p in d["profiles"]))
        if t == "lock_state":
            return LockStateMessage(d["locked"])
        if t == "displays":
            jump_detail = d.get("jump_detail")
            if jump_detail is not None and jump_detail not in JUMP_DETAILS:
                raise _invalid(f"Invalid jump_detail: {jump_detail!r}")
            change_detail = d.get("change_detail")
            if change_detail is not None and change_detail not in DISPLAY_CHANGE_DETAILS:
                raise _invalid(f"Invalid change_detail: {change_detail!r}")
            return DisplaysMessage(
                available=d["available"],
                displays=tuple(DisplayInfo(**x) for x in d["displays"]),
                locked=d["locked"], result=d["result"],
                jump_detail=jump_detail, change_detail=change_detail,
                can_switch=d.get("can_switch") is not False,
            )
    except (KeyError, TypeError) as exc:
        raise _invalid(f"Bad server message: {exc}") from exc
    raise ProtocolError("UNKNOWN_TYPE", f"Unknown server message type: {t!r}")
