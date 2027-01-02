"""Tests for side-by-side preview isolation (config, ports, single-instance, PE metadata)."""
from __future__ import annotations

import importlib.util
from pathlib import Path

import pytest

from pcremote import app_profile, config
from pcremote.single_instance import SingleInstance, notify_running_instance


def test_production_profile_defaults_unchanged(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.delenv(app_profile.PREVIEW_ENV, raising=False)
    monkeypatch.setenv("APPDATA", str(tmp_path))

    assert not app_profile.is_preview()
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
    monkeypatch.setenv(app_profile.PREVIEW_ENV, "1")
    monkeypatch.setenv("APPDATA", str(tmp_path))
    # Even if a production config exists in APPDATA or cwd, preview ignores it.
    prod_cfg = tmp_path / "PcRemote" / "config.json"
    prod_cfg.parent.mkdir(parents=True)
    prod_cfg.write_text('{"pin": "1111"}\n', encoding="utf-8")

    assert app_profile.is_preview()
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


def test_single_instance_ports_are_disjoint(monkeypatch: pytest.MonkeyPatch) -> None:
    import socket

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

    prev_txt = mod.render_version_info("1.5.2-preview", preview=True)
    assert "'ProductName', 'PcRemote Preview'" in prev_txt
    assert "'OriginalFilename', 'PcRemote-Preview.exe'" in prev_txt
    assert "'FileDescription', 'PcRemote Preview Windows Remote Server'" in prev_txt
