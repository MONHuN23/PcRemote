"""Runtime profile isolating side-by-side preview builds from production PcRemote.

Production ``PcRemote.exe`` locks the production profile at startup and ignores
any ambient ``PCREMOTE_PREVIEW`` environment variable, keeping all default
paths, ports, tray labels, Windows startup support, and single-instance IDs on
their production values. The isolated preview executable explicitly locks the
preview profile via :func:`lock_profile` before launching. Running from source
(unfrozen ``python -m pcremote`` or tests) still honors ``PCREMOTE_PREVIEW=1``.
"""
from __future__ import annotations

import os
import sys

PREVIEW_ENV = "PCREMOTE_PREVIEW"
_LOCKED_PREVIEW: bool | None = None


def lock_profile(*, preview: bool) -> None:
    """Pin this process to production (``False``) or preview (``True``) mode."""
    global _LOCKED_PREVIEW
    _LOCKED_PREVIEW = bool(preview)


def locked_profile() -> bool | None:
    """Return the locked preview state, or ``None`` if unlocked."""
    return _LOCKED_PREVIEW


def is_preview() -> bool:
    if _LOCKED_PREVIEW is not None:
        return _LOCKED_PREVIEW
    if getattr(sys, "frozen", False):
        return False
    return os.environ.get(PREVIEW_ENV, "").strip() == "1"


def profile_name() -> str:
    return "preview" if is_preview() else "production"


def app_name() -> str:
    return "PcRemote Preview" if is_preview() else "PcRemote"


def appdata_dir_name() -> str:
    return "PcRemote-Preview" if is_preview() else "PcRemote"


def default_ws_port() -> int:
    return 9878 if is_preview() else 9876


def default_discovery_port() -> int:
    return 9879 if is_preview() else 9877


def default_instance_port() -> int:
    return 39878 if is_preview() else 39876


def app_user_model_id() -> str:
    return "PcRemote.Preview" if is_preview() else "PcRemote.Desktop"


def tray_name() -> str:
    return "pcremote-preview" if is_preview() else "pcremote"


def ico_filename() -> str:
    return "pcremote-preview-icon.ico" if is_preview() else "pcremote-icon.ico"
