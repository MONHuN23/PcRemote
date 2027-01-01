"""Core Audio mixer on the existing WinRT MTA worker. No COM pointer escapes a call."""
from __future__ import annotations

import ctypes as ct
import logging
import ntpath
import re
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from typing import Any, TypeVar
from uuid import UUID

from .protocol import MediaSession
from .win32_video import BROWSER_EXES, _window_api

log = logging.getLogger("pcremote.media")

_T = TypeVar("_T")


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


def _is_target(control: Any, identity: str, executable: str | None) -> bool:
    state = ct.c_int()
    _call(control, 3, ct.pointer(state))  # IAudioSessionControl.GetState
    if state.value != 1:  # AudioSessionStateActive
        return False
    with _interface(control, 0, _guid("bfb7ff88-7239-4fc9-8fa2-07c950be9c6d")) as control2:
        pid = ct.c_ulong()
        _call(control2, 14, ct.pointer(pid))  # IAudioSessionControl2.GetProcessId
        return bool(pid.value) and _matches(pid.value, identity, executable)


@contextmanager
def _output_device() -> Iterator[Any]:
    """The default multimedia output (IMMDeviceEnumerator -> IMMDevice)."""
    with _interface(None, 0) as devices, _interface(devices, 4, ct.c_int(0), ct.c_int(1)) as device:
        yield device


def _on_app(session: MediaSession, use: Callable[[Any], _T]) -> list[_T]:
    """Call ``use`` with the ISimpleAudioVolume of each active audio session of the app."""
    executable = audio_executable(session)
    identity = re.sub(r"#\d+$", "", session.id).casefold()
    if not executable and "!" not in identity:
        return []
    found: list[_T] = []
    try:
        manager_id = _guid("77aa99a0-1bd6-484f-8bc7-2c654c9a9b6f")  # IAudioSessionManager2
        with (
            _output_device() as device,
            _interface(device, 3, manager_id, ct.c_ulong(23), ct.c_void_p()) as manager,
            _interface(manager, 5) as sessions,
        ):
            count = ct.c_int()
            _call(sessions, 3, ct.pointer(count))
            for index in range(count.value):
                try:
                    with _interface(sessions, 4, ct.c_int(index)) as control:
                        if _is_target(control, identity, executable):
                            with _interface(control, 0, _guid("87ce5498-68d6-44e5-9215-6da47ef883d8")) as volume:
                                found.append(use(volume))
                except OSError:
                    continue  # session ended or inaccessible
    except Exception:
        log.debug("App volume unavailable", exc_info=True)
    return found


def _is_muted(volume: Any) -> bool:
    muted = ct.c_int()
    _call(volume, 6, ct.pointer(muted))  # ISimpleAudioVolume.GetMute
    return bool(muted.value)


def app_levels(session: MediaSession) -> tuple[int | None, bool | None]:
    """Read level and mute from the same set of active streams in one mixer traversal."""
    def read(volume: Any) -> tuple[bool, int | None]:
        muted = _is_muted(volume)
        level = ct.c_float()
        try:
            _call(volume, 4, ct.pointer(level))  # GetMasterVolume
        except OSError:
            return muted, None
        return muted, round(level.value * 100)

    # What can be heard counts first; a fully muted app still has a level.
    streams = _on_app(session, read)
    if not streams:
        return None, None
    levels = ((not muted, level) for muted, level in streams if level is not None)
    return max(levels, default=(False, None))[1], all(muted for muted, _ in streams)


def app_volume(session: MediaSession, value: int | None = None) -> int | None:
    """The app's level in the volume mixer; with ``value``, set it. None = no active sound."""
    if value is None:
        return app_levels(session)[0]

    def write(volume: Any) -> None:
        _call(volume, 3, ct.c_float(value / 100), ct.c_void_p())  # SetMasterVolume

    return value if _on_app(session, write) else None


def app_muted(session: MediaSession, muted: bool | None = None) -> bool | None:
    """Whether the whole app is muted in the volume mixer; with ``muted``, set it."""
    if muted is not None:
        def write(volume: Any) -> None:
            _call(volume, 5, ct.c_int(muted), ct.c_void_p())  # SetMute

        return muted if _on_app(session, write) else None
    states = _on_app(session, _is_muted)
    return all(states) if states else None


def system_muted() -> bool | None:
    """Whether the default output is muted, as the volume icon shows. None = no output."""
    endpoint_id = _guid("5cdf2c82-841e-4546-9722-0cf74078229a")  # IAudioEndpointVolume
    try:
        with (
            _output_device() as device,
            _interface(device, 3, endpoint_id, ct.c_ulong(23), ct.c_void_p()) as endpoint,
        ):
            muted = ct.c_int()
            _call(endpoint, 15, ct.pointer(muted))  # IAudioEndpointVolume.GetMute
            return bool(muted.value)
    except Exception:
        log.debug("Mute state unavailable", exc_info=True)
        return None
