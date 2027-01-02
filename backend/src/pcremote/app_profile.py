"""Runtime profile isolating side-by-side preview builds from production PcRemote.

Production builds leave ``PCREMOTE_PREVIEW`` unset and keep all default paths,
ports, tray labels, and single-instance IDs untouched. The preview executable
sets ``PCREMOTE_PREVIEW=1`` before importing ``pcremote`` so configuration,
logs, ports, and Windows startup entries stay strictly isolated.
"""
from __future__ import annotations

import os

PREVIEW_ENV = "PCREMOTE_PREVIEW"


def is_preview() -> bool:
    return os.environ.get(PREVIEW_ENV, "").strip() == "1"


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
