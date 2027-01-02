"""Simulated CCD topology and Windows brightness providers. No physical writes."""
from __future__ import annotations

import subprocess
import sys
from types import SimpleNamespace
from typing import Any

import pytest

from pcremote import win32_brightness as brightness
from pcremote import win32_display as displays

KEY = r"\\?\DISPLAY#ABC1234#4&11&0&UID1#{e6f07b5f-ee97-4a90-b076-33f57bf4eaa7}"
INSTANCE = r"DISPLAY\ABC1234\4&11&0&UID1_0"


@pytest.fixture
def laptop(monkeypatch: pytest.MonkeyPatch) -> Any:
    panel = SimpleNamespace(adapter=1, target_id=1, gdi_name="A", friendly_name="Laptop",
                            stable_key=KEY, refresh_hz=60, output_technology=11)
    pc = displays.Win32DisplayProvider(user32=object())
    rig = SimpleNamespace(pc=pc, panel=panel, paths=[panel], ddc=None, calls=[], result=b"50\n")
    monkeypatch.setattr(pc, "paths", lambda: rig.paths)
    monkeypatch.setattr(pc, "monitors", lambda: [
        displays.MonitorRecord("A", (0, 0, 1920, 1080), handle=1)])

    def cable(handle: int, value: int | None = None) -> int | None:
        rig.calls.append(("ddc", value))
        return rig.ddc

    def wmi(command: list[str], **kwargs: Any) -> Any:
        env = kwargs["env"]
        assert env["PCREMOTE_PANEL"] == INSTANCE
        assert INSTANCE not in command[-1]
        rig.calls.append(("wmi", env["PCREMOTE_LEVEL"]))
        if isinstance(rig.result, Exception):
            raise rig.result
        return SimpleNamespace(stdout=rig.result)

    monkeypatch.setattr(displays, "brightness", cable)
    monkeypatch.setenv("SystemRoot", "C:\\Windows")
    monkeypatch.setattr(subprocess, "run", wmi)
    return rig


def test_internal_without_ddc_uses_verified_wmi_and_cached_read(laptop: Any) -> None:
    pc = laptop.pc
    assert pc.list_displays()[0].brightness == 50
    assert pc.list_displays(refresh_brightness=False)[0].brightness == 50
    laptop.result = b"75\n"
    assert pc.set_brightness("1-1", 73)[0].brightness == 75
    assert laptop.calls == [("ddc", None), ("wmi", ""), ("wmi", "73")]


def test_never_redirect_wmi_write_after_panel_replacement(laptop: Any) -> None:
    pc = laptop.pc
    assert pc.list_displays()[0].brightness == 50
    laptop.panel.stable_key = KEY.replace("UID1", "UID2")
    assert pc.list_displays(refresh_brightness=False)[0].brightness is None
    assert pc.set_brightness("1-1", 75)[0].brightness is None
    assert laptop.calls == [("ddc", None), ("wmi", "")]


@pytest.mark.parametrize("technology", [5, 10, -1])
def test_external_and_unknown_connectors_do_not_probe_wmi(laptop: Any, technology: int) -> None:
    laptop.panel.output_technology = technology
    assert laptop.pc.list_displays()[0].brightness is None
    assert laptop.calls == [("ddc", None)]


def test_clones_unidentified_panels_and_working_ddc(laptop: Any) -> None:
    laptop.paths.append(displays.PathRecord(1, 2, "A", "Mirrored"))
    assert all(d.brightness is None for d in laptop.pc.list_displays())
    assert not laptop.calls
    laptop.paths.pop()
    laptop.panel.stable_key = "edid:0001:0002:3"
    assert laptop.pc.list_displays()[0].brightness is None
    laptop.panel.stable_key = KEY
    laptop.ddc = 40
    assert laptop.pc.list_displays()[0].brightness == 40
    assert laptop.calls == [("ddc", None), ("ddc", None)]


@pytest.mark.parametrize("failure", [b"", b"bad", b"101", subprocess.TimeoutExpired("probe", 2),
                                     subprocess.CalledProcessError(1, "probe"), PermissionError()])
def test_failed_wmi_write_removes_capability_and_does_not_retry(laptop: Any, failure: Any) -> None:
    assert laptop.pc.list_displays()[0].brightness == 50
    laptop.result = failure
    assert laptop.pc.set_brightness("1-1", 60)[0].brightness is None
    assert laptop.pc.set_brightness("1-1", 61)[0].brightness is None
    assert laptop.calls == [("ddc", None), ("wmi", ""), ("wmi", "60")]


@pytest.mark.skipif(sys.platform != "win32", reason="Windows PowerShell with simulated CIM only")
def test_cim_command_validates_method_levels_and_readback(monkeypatch: pytest.MonkeyPatch) -> None:
    # Rename both commands so even a failed stub definition cannot access a physical display.
    command = brightness._PANEL.replace("Get-CimInstance", "Get-FakePanel").replace(
        "Invoke-CimMethod", "Set-FakePanel")
    fake = r"""
$script:current = 50
function Get-FakePanel($Namespace, $ClassName) {
    if ($ClassName -eq 'WmiMonitorBrightnessMethods' -and $env:TEST_CASE -eq 'missing') { return }
    $item = [pscustomobject]@{
        Active = $true
        InstanceName = $env:PCREMOTE_PANEL
        CurrentBrightness = $script:current
        Level = [byte[]](0, 25, 50, 75, 100)
        Levels = 5
    }
    $item
    if ($env:TEST_CASE -eq 'duplicate') { $item }
}
function Set-FakePanel($InputObject, $MethodName, $Arguments) {
    if ($InputObject.InstanceName -ne $env:PCREMOTE_PANEL -or $MethodName -ne 'WmiSetBrightness' -or
        $Arguments.Timeout -ne 0 -or $Arguments.Brightness -ne 75) { throw 'Wrong request' }
    if ($env:TEST_CASE -ne 'ignored') { $script:current = $Arguments.Brightness }
    [pscustomobject]@{ReturnValue = [int]($env:TEST_CASE -eq 'denied')}
}
"""
    monkeypatch.setattr(brightness, "_PANEL", fake + command)
    for case in ("ok", "missing", "duplicate", "ignored", "denied"):
        monkeypatch.setenv("TEST_CASE", case)
        assert brightness.panel_brightness(INSTANCE, 73) == (75 if case == "ok" else None), case
