"""Foreground-only browser keys. No window activation, media-session matching or tab polling."""
from __future__ import annotations

import ntpath
import secrets
import threading
import time
from collections.abc import Callable
from typing import Any

from .launcher import on_thread
from .protocol import BrowserActionMessage
from .sessions import Session

Window = tuple[int, int, int, int]
KEYS = {
    "back": ("browser_back", ()), "forward": ("browser_forward", ()),
    "new_tab": ("t", ("ctrl",)), "close_tab": ("w", ("ctrl",)),
    "reopen": ("t", ("ctrl", "shift")), "previous_tab": ("tab", ("ctrl", "shift")),
    "next_tab": ("tab", ("ctrl",)), "refresh": ("r", ("ctrl",)),
    "address": ("l", ("ctrl",)), "find": ("f", ("ctrl",)),
    "downloads": ("j", ("ctrl",)), "history": ("h", ("ctrl",)), "menu": ("f", ("alt",)),
}
_TAB_CHECK = threading.Lock()
STALE = "Browser changed. Focus Chrome, Edge or Brave and try again."


def foreground() -> Window | None:
    from .win32_video import BROWSER_EXES, GW_OWNER, _window_api
    from .win32_window_scan import class_name

    api = _window_api()
    user = api.user32
    hwnd = user.GetForegroundWindow()
    if not hwnd or user.GetWindow(hwnd, GW_OWNER) or not user.IsWindowVisible(hwnd) or user.IsIconic(hwnd):
        return None
    tid, pid = api.thread(hwnd)
    name = ntpath.basename(api.image_path(pid)).casefold()
    if not tid or name not in (BROWSER_EXES["Chrome"], BROWSER_EXES["Edge"], BROWSER_EXES["Brave"]):
        return None
    started = api.started(pid)
    if class_name(hwnd, api) != "Chrome_WidgetWin_1" or not started:
        return None
    # In particular, a held Shift would turn Ctrl+W into Close window.
    if any(user.GetAsyncKeyState(vk) & 0x8000 for vk in (16, 17, 18, 91, 92)):
        return None
    return (hwnd, tid, pid, started) if hwnd == user.GetForegroundWindow() else None


def another_tab(hwnd: int) -> bool:
    from .win32_tab_list import Win32TabList

    tabs = Win32TabList()
    try:
        return tabs.can_close_tab(hwnd)
    finally:
        tabs.close()


def snapshot(phone: Session, window: Window | None) -> str:
    now = time.monotonic()
    if not window or window != phone.browser_window or now >= phone.browser_until:
        phone.browser_window = window
        phone.browser_ref = secrets.token_hex(8) if window else ""
    phone.browser_until = now + 8
    return phone.browser_ref


async def shortcut(phone: Session, msg: BrowserActionMessage, current: Callable[[], bool],
                   send: Callable[[str, list[str]], None], look: Callable[[], Window | None] = foreground,
                   check: Callable[[int], bool] = another_tab) -> str | None:
    window = phone.browser_window

    def valid() -> bool:
        if not current() or msg.browser_ref != phone.browser_ref or time.monotonic() >= phone.browser_until:
            return False
        try:
            return look() == window
        except OSError:
            return False

    if not window or not valid():
        return STALE
    if phone.closing_tab:
        return "Still checking the tab strip."
    if msg.action == "close_tab":
        phone.closing_tab = True
        try:
            if not await on_thread(lambda: check(window[0]), _TAB_CHECK, 1.2):
                return "Tab kept open. Couldn't verify another tab in this window."
            if not valid():
                return STALE
        except Exception:
            return "Tab kept open. Couldn't check this window."
        finally:
            phone.closing_tab = False
        snapshot(phone, None)  # a double tap cannot close two tabs
    key, modifiers = KEYS[msg.action]
    send(key, list(modifiers))
    return None
