"""Tests for Windows executable PE version metadata generation."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

import pytest

PACKAGING_DIR = Path(__file__).resolve().parents[1] / "packaging"


def _load_version_module():
    spec = importlib.util.spec_from_file_location("pcremote_make_version_info", PACKAGING_DIR / "make_version_info.py")
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


@pytest.mark.parametrize(("raw", "quad", "display"), [
    ("0.2.0", (0, 2, 0, 0), "0.2.0"),
    ("1.4.0", (1, 4, 0, 0), "1.4.0"),
    ("v1.5.0", (1, 5, 0, 0), "1.5.0"),
    ("1.5.0-rc1", (1, 5, 0, 0), "1.5.0-rc1"),
    ("v2.10.3-beta.1", (2, 10, 3, 0), "2.10.3-beta.1"),
])
def test_parse_windows_version(raw: str, quad: tuple[int, int, int, int], display: str) -> None:
    mod = _load_version_module()
    assert mod.parse_windows_version(raw) == (quad, display)


@pytest.mark.parametrize("bad", ["", "1.2", "abc", "70000.0.0", "1.2.3.4", "1.2.3;evil"])
def test_parse_windows_version_rejects_invalid_strings(bad: str) -> None:
    mod = _load_version_module()
    with pytest.raises(ValueError):
        mod.parse_windows_version(bad)


def test_write_version_info_contains_expected_pe_fields(tmp_path: Path) -> None:
    mod = _load_version_module()
    out = mod.write_version_info(tmp_path / "version_info.txt", "1.5.0")
    text = out.read_text(encoding="utf-8")
    assert "filevers=(1, 5, 0, 0)" in text
    assert "prodvers=(1, 5, 0, 0)" in text
    for expected in (
        "StringStruct('CompanyName', 'PcRemote')",
        "StringStruct('FileDescription', 'PcRemote Windows Remote Server')",
        "StringStruct('FileVersion', '1.5.0')",
        "StringStruct('InternalName', 'PcRemote')",
        "StringStruct('OriginalFilename', 'PcRemote.exe')",
        "StringStruct('ProductName', 'PcRemote')",
        "StringStruct('ProductVersion', '1.5.0')",
    ):
        assert expected in text

    # When PyInstaller is present, verify PyInstaller's real parser accepts the generated file.
    if sys.platform == "win32":
        try:
            from PyInstaller.utils.win32.versioninfo import load_version_info_from_text_file
        except ImportError:
            return
        parsed = load_version_info_from_text_file(str(out))
        assert parsed.ffi.fileVersionMS == ((1 << 16) | 5)
        assert parsed.ffi.fileVersionLS == 0
        strings = {entry.name: entry.val for entry in parsed.kids[0].kids[0].kids}
        assert strings["CompanyName"] == "PcRemote"
        assert strings["FileDescription"] == "PcRemote Windows Remote Server"
        assert strings["ProductName"] == "PcRemote"
        assert strings["OriginalFilename"] == "PcRemote.exe"
        assert strings["FileVersion"] == "1.5.0"
        assert strings["ProductVersion"] == "1.5.0"
        assert parsed.toRaw()


def test_backend_workflow_packages_production_entry_point_and_guards() -> None:
    workflow = Path(__file__).resolve().parents[2] / ".github" / "workflows" / "backend.yml"
    text = workflow.read_text(encoding="utf-8")
    assert "packaging/pcremote_exe.py" in text
    assert "packaging/pcremote_preview_exe.py" not in text
    assert "python packaging/make_version_info.py version_info.txt" in text
    assert "make_version_info.py --preview" not in text
    assert "PCREMOTE_PREVIEW" in text
    assert "profile: production" in text
    assert "ws_port: 9876, discovery_port: 9877, autostart: available" in text
