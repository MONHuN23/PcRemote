"""Core Audio mixer on the existing WinRT MTA worker. No COM pointer escapes a call."""
from __future__ import annotations

import ctypes as ct
import logging
import ntpath
import re
from collections.abc import Iterator
from contextlib import contextmanager
from typing import Any
from uuid import UUID

from .protocol import MediaSession
from .win32_video import BROWSER_EXES, _window_api

log = logging.getLogger("pcremote.media")


def audio_executable(session: MediaSession) -> str | None:
    raw = re.sub(r"#\d+$", "", session.id).casefold()
    name = ntpath.basename(raw)
    if name.endswith(".exe"):
        return name
    # AppUserModelIDs may be vendor-qualified, packaged or profile-specific.
    if session.app in BROWSER_EXES:
        return BROWSER_EXES[session.app]
    if session.app in ("Spotify", "VLC"):
        return session.app.lower() + ".exe"
    if "!" in raw:
        return None  # generic package suffixes like !App aren't process names
    return name + ".exe" if re.fullmatch(r"[a-z0-9_-]+", name) else None


def _guid(value: str) -> Any:
    return ct.create_string_buffer(UUID(value).bytes_le, 16)


def _call(obj: Any, slot: int, *args: Any) -> None:
    """Invoke an HRESULT method with explicitly sized arguments."""
    table = ct.cast(obj, ct.POINTER(ct.POINTER(ct.c_void_p))).contents
    method = ct.WINFUNCTYPE(ct.HRESULT, ct.c_void_p, *(type(a) for a in args))
    method(table[slot])(obj, *args)


@contextmanager
def _interface(parent: Any, slot: int, *args: Any) -> Iterator[Any]:
    ptr = ct.c_void_p()
    if parent is None:
        ct.OleDLL("ole32").CoCreateInstance(
            _guid("bcde0395-e52f-467c-8e3d-c4579291692e"), None, 1,
            _guid("a95664d2-9614-4f35-a746-de8db63617e6"), ct.byref(ptr),
        )
    else:
        _call(parent, slot, *args, ct.pointer(ptr))
    if not ptr.value:
        raise OSError("Missing Core Audio interface")
    try:
        yield ptr
    finally:
        table = ct.cast(ptr, ct.POINTER(ct.POINTER(ct.c_void_p))).contents
        ct.WINFUNCTYPE(ct.c_ulong, ct.c_void_p)(table[2])(ptr)  # IUnknown.Release


def _matches(pid: int, identity: str, executable: str | None) -> bool:
    api = _window_api()
    if "!" in identity:
        package = api.app_id(pid)
        if package:
            return package == identity
    return executable is not None and api.executable(pid) == executable


def _level(control: Any, identity: str, executable: str | None, value: int | None) -> int | None:
    state = ct.c_int()
    _call(control, 3, ct.pointer(state))  # IAudioSessionControl.GetState
    if state.value != 1:  # AudioSessionStateActive
        return None
    with _interface(control, 0, _guid("bfb7ff88-7239-4fc9-8fa2-07c950be9c6d")) as control2:
        pid = ct.c_ulong()
        _call(control2, 14, ct.pointer(pid))  # IAudioSessionControl2.GetProcessId
        if not pid.value or not _matches(pid.value, identity, executable):
            return None
    with _interface(control, 0, _guid("87ce5498-68d6-44e5-9215-6da47ef883d8")) as volume:
        if value is not None:
            _call(volume, 3, ct.c_float(value / 100), ct.c_void_p())  # ISimpleAudioVolume
            return value
        muted = ct.c_int()
        _call(volume, 6, ct.pointer(muted))  # ISimpleAudioVolume.GetMute
        if muted.value:
            return None
        level = ct.c_float()
        _call(volume, 4, ct.pointer(level))
        return round(level.value * 100)


def app_volume(session: MediaSession, value: int | None = None) -> int | None:
    executable = audio_executable(session)
    identity = re.sub(r"#\d+$", "", session.id).casefold()
    if not executable and "!" not in identity:
        return None
    levels = []
    try:
        # IMMDeviceEnumerator -> default render endpoint -> IAudioSessionManager2
        manager_id = _guid("77aa99a0-1bd6-484f-8bc7-2c654c9a9b6f")
        with (
            _interface(None, 0) as devices,
            _interface(devices, 4, ct.c_int(0), ct.c_int(1)) as device,
            _interface(device, 3, manager_id, ct.c_ulong(23), ct.c_void_p()) as manager,
            _interface(manager, 5) as sessions,
        ):
            count = ct.c_int()
            _call(sessions, 3, ct.pointer(count))
            for index in range(count.value):
                try:
                    with _interface(sessions, 4, ct.c_int(index)) as control:
                        level = _level(control, identity, executable, value)
                        if level is not None:
                            levels.append(level)
                except OSError:
                    continue  # session ended or inaccessible
    except Exception:
        log.debug("App volume unavailable", exc_info=True)
    return max(levels, default=None)
