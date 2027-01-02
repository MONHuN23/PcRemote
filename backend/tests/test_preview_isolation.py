"""Tests for side-by-side preview isolation (config, ports, single-instance, PE metadata)."""
from __future__ import annotations

import importlib.util
import os
import sys
from pathlib import Path
from typing import Any

import pytest

from pcremote import app_profile, config
from pcremote.single_instance import SingleInstance, notify_running_instance
from pcremote.win32_launcher import clean_environment


def test_production_profile_defaults_unchanged(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    monkeypatch.delenv(app_profile.PREVIEW_ENV, raising=False)
    monkeypatch.setenv("APPDATA", str(tmp_path))

    assert not app_profile.is_preview()
    assert app_profile.profile_name() == "production"
    assert app_profile.app_name() == "PcRemote"
    assert app_profile.appdata_dir_name() == "PcRemote"
    assert app_profile.default_ws_port() == 9876
    assert app_profile.default_discovery_port() == 9877
    assert app_profile.default_instance_port() == 39876
    assert app_profile.app_user_model_id() == "PcRemote.Desktop"

    cfg = config.ServerConfig()
    assert (cfg.ws_port, cfg.discovery_port) == (9876, 9877)
    assert config.candidate_paths()[-1] == tmp_path / "PcRemote" / "config.json"


def test_preview_profile_isolates_paths_and_ports(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    monkeypatch.setenv("APPDATA", str(tmp_path))
    # Even if a production config exists in APPDATA or cwd, preview ignores it.
    prod_cfg = tmp_path / "PcRemote" / "config.json"
    prod_cfg.parent.mkdir(parents=True)
    prod_cfg.write_text('{"pin": "1111"}\n', encoding="utf-8")

    assert app_profile.is_preview()
    assert app_profile.profile_name() == "preview"
    assert app_profile.app_name() == "PcRemote Preview"
    assert app_profile.appdata_dir_name() == "PcRemote-Preview"
    assert app_profile.default_ws_port() == 9878
    assert app_profile.default_discovery_port() == 9879
    assert app_profile.default_instance_port() == 39878
    assert app_profile.app_user_model_id() == "PcRemote.Preview"

    cfg = config.ServerConfig()
    assert (cfg.ws_port, cfg.discovery_port) == (9878, 9879)
    assert config.candidate_paths() == [tmp_path / "PcRemote-Preview" / "config.json"]
    assert config.resolve_config_path() == tmp_path / "PcRemote-Preview" / "config.json"


def test_frozen_production_binary_ignores_preview_env(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    """Frozen production executables must never flip into preview mode from an ambient env var."""
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    monkeypatch.setenv("APPDATA", str(tmp_path))

    assert not app_profile.is_preview()
    assert app_profile.profile_name() == "production"
    assert app_profile.app_name() == "PcRemote"
    assert app_profile.appdata_dir_name() == "PcRemote"
    assert app_profile.default_ws_port() == 9876
    assert app_profile.default_discovery_port() == 9877
    assert app_profile.default_instance_port() == 39876
    assert app_profile.app_user_model_id() == "PcRemote.Desktop"
    assert app_profile.tray_name() == "pcremote"
    assert app_profile.ico_filename() == "pcremote-icon.ico"

    cfg = config.ServerConfig()
    assert (cfg.ws_port, cfg.discovery_port) == (9876, 9877)
    assert config.candidate_paths() == [tmp_path / "PcRemote" / "config.json"]


def test_production_exe_launch_clears_preview_env_and_locks_production(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path,
) -> None:
    """pcremote_exe.launch() strips PCREMOTE_PREVIEW and pins production mode."""
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(sys, "argv", ["PcRemote.exe"])

    mod_path = Path(__file__).resolve().parents[1] / "packaging" / "pcremote_exe.py"
    spec = importlib.util.spec_from_file_location("pcremote_exe_prod_test", mod_path)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)

    observed: dict[str, Any] = {}

    def fake_main(argv: Any, *, default_gui: bool = False) -> int:
        observed["env"] = os.environ.get(app_profile.PREVIEW_ENV)
        observed["locked"] = app_profile.locked_profile()
        observed["is_preview"] = app_profile.is_preview()
        observed["app_name"] = app_profile.app_name()
        observed["ports"] = (app_profile.default_ws_port(), app_profile.default_discovery_port())
        observed["default_gui"] = default_gui
        return 0

    monkeypatch.setattr(mod, "main", fake_main)
    assert mod.launch() == 0
    assert observed == {
        "env": None,
        "locked": False,
        "is_preview": False,
        "app_name": "PcRemote",
        "ports": (9876, 9877),
        "default_gui": True,
    }


def test_preview_exe_explicit_launch_locks_preview_even_when_frozen(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path,
) -> None:
    """Isolated preview builds still lock preview mode explicitly when frozen."""
    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.delenv(app_profile.PREVIEW_ENV, raising=False)
    monkeypatch.setenv("APPDATA", str(tmp_path))
    monkeypatch.setattr(sys, "argv", ["PcRemote-Preview.exe"])

    mod_path = Path(__file__).resolve().parents[1] / "packaging" / "pcremote_exe.py"
    spec = importlib.util.spec_from_file_location("pcremote_exe_prev_test", mod_path)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)

    observed: dict[str, Any] = {}

    def fake_main(argv: Any, *, default_gui: bool = False) -> int:
        observed["locked"] = app_profile.locked_profile()
        observed["is_preview"] = app_profile.is_preview()
        observed["app_name"] = app_profile.app_name()
        observed["ports"] = (app_profile.default_ws_port(), app_profile.default_discovery_port())
        observed["appdata"] = app_profile.appdata_dir_name()
        return 0

    monkeypatch.setattr(mod, "main", fake_main)
    assert mod.launch(preview=True) == 0
    assert observed == {
        "locked": True,
        "is_preview": True,
        "app_name": "PcRemote Preview",
        "ports": (9878, 9879),
        "appdata": "PcRemote-Preview",
    }


def test_clean_environment_strips_preview_env(monkeypatch: pytest.MonkeyPatch) -> None:
    """Child apps launched by PcRemote-Preview must not inherit PCREMOTE_PREVIEW."""
    monkeypatch.delattr(sys, "_MEIPASS", raising=False)
    cleaned = clean_environment({"PATH": "/usr/bin", "PCREMOTE_PREVIEW": "1", "pcremote_preview": "1"})
    assert cleaned == {"PATH": "/usr/bin"}

    monkeypatch.setattr(sys, "_MEIPASS", "/tmp/_MEI1234", raising=False)
    cleaned_frozen = clean_environment({
        "PATH": os.pathsep.join(["/usr/bin", "/tmp/_MEI1234"]),
        "_PYI_ARCHIVE_FILE": "x",
        "PCREMOTE_PREVIEW": "1",
    })
    assert cleaned_frozen == {"PATH": "/usr/bin"}


def test_single_instance_ports_are_disjoint(monkeypatch: pytest.MonkeyPatch) -> None:
    import socket

    monkeypatch.setattr(app_profile, "_LOCKED_PREVIEW", None)
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    monkeypatch.delenv(app_profile.PREVIEW_ENV, raising=False)
    prod_default = app_profile.default_instance_port()
    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    preview_default = app_profile.default_instance_port()
    assert prod_default != preview_default

    def free_port() -> int:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            s.bind(("127.0.0.1", 0))
            return int(s.getsockname()[1])

    port_a, port_b = free_port(), free_port()
    assert port_a != port_b
    prod_hits: list[str] = []
    preview_hits: list[str] = []
    prod_lock = SingleInstance(lambda: prod_hits.append("prod"), port_a)
    preview_lock = SingleInstance(lambda: preview_hits.append("preview"), port_b)
    try:
        assert prod_lock.acquire()
        assert preview_lock.acquire()
        assert notify_running_instance(port_b)
        assert notify_running_instance(port_a)
    finally:
        preview_lock.close()
        prod_lock.close()
    assert prod_hits == ["prod"]
    assert preview_hits == ["preview"]


def test_version_info_supports_production_and_preview() -> None:
    mod_path = Path(__file__).resolve().parents[1] / "packaging" / "make_version_info.py"
    spec = importlib.util.spec_from_file_location("make_version_info_preview_test", mod_path)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)

    prod_txt = mod.render_version_info("1.5.1")
    assert "'ProductName', 'PcRemote'" in prod_txt
    assert "'OriginalFilename', 'PcRemote.exe'" in prod_txt
    assert "Preview" not in prod_txt

    prev_txt = mod.render_version_info("1.5.2-preview", preview=True)
    assert "'ProductName', 'PcRemote Preview'" in prev_txt
    assert "'OriginalFilename', 'PcRemote-Preview.exe'" in prev_txt
    assert "'FileDescription', 'PcRemote Preview Windows Remote Server'" in prev_txt
