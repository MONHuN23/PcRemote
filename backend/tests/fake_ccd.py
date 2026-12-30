"""A desk behind a fake ``user32``: enough of the Windows display API (CCD) for M8.7's tests.

It checks what Windows would refuse (modes given twice, gaps, overlaps, two displays on one
source, leftover mode numbers) and remembers layouts per set of displays like Windows' database.
"""
from __future__ import annotations

import ctypes
from dataclasses import dataclass, field, replace
from typing import Any

from pcremote import win32_display as wd
from pcremote import win32_display_switch as ws
from pcremote import win32_display_targets as wt

OK, BAD_PARAMETER, REFUSED, TOO_SMALL, NOT_REMEMBERED = 0, 87, 31, 122, 1610
ADAPTER = 0x1A2B3


@dataclass
class Monitor:
    target: int
    name: str
    path: str = ""  # monitorDevicePath
    width: int = 2560
    height: int = 1440
    adapter: int = ADAPTER
    connected: bool = True
    edid: tuple[int, int, int] | None = None  # maker, product, connector
    status: int = 0
    sources: tuple[int, ...] = (0, 1, 2, 3)

    @property
    def id(self) -> str:
        return wd.path_id(self.adapter, self.target)


@dataclass(frozen=True)
class On:
    """One active display."""

    source: int
    x: int
    y: int
    width: int
    height: int
    hz: int = 60


LEFT = Monitor(0x1100, "DELL U2719D", r"\\?\DISPLAY#DELA0EC#5&2e0a4f2&0&UID4352#{e6f0}")
MAIN = Monitor(0x1101, "LG 27GL850", r"\\?\DISPLAY#GSM5B7F#5&2e0a4f2&0&UID4353#{e6f0}")
TV = Monitor(0x1102, "TCL TV", r"\\?\DISPLAY#TCL0000#5&2e0a4f2&0&UID4354#{e6f0}", 3840, 2160)


@dataclass
class Desk:
    monitors: list[Monitor] = field(default_factory=lambda: [replace(m) for m in (LEFT, MAIN, TV)])
    on: dict[int, On] = field(default_factory=lambda: {
        LEFT.target: On(0, -2560, 0, 2560, 1440), MAIN.target: On(1, 0, 0, 2560, 1440, 144)})
    memory: dict[frozenset[int], dict[int, On]] = field(default_factory=dict)
    most: int = 99  # more displays than this at once: refused (bandwidth)
    grow: int = 0  # so many queries fail with "buffer too small"
    refuse: int = 0  # calls with one of these flags are refused...
    refuse_from: int = 1  # ...from this call on
    ignore: bool = False  # says OK and changes nothing
    also_on: On | None = None  # the remembered set brings the TV along
    resize: dict[int, tuple[int, int]] = field(default_factory=dict)  # Windows picks another mode
    calls: list[int] = field(default_factory=list)  # flags of every SetDisplayConfig
    queries: list[int] = field(default_factory=list)
    saved: int = 0

    def monitor(self, target: int, adapter: int | None = None) -> Monitor:
        return next(m for m in self.monitors if m.target == target and adapter in (None, m.adapter))

    @property
    def layout(self) -> dict[str, tuple[int, int]]:
        return {self.monitor(t).id: (o.x, o.y) for t, o in self.on.items()}

    # -- what is there --------------------------------------------------------------

    def _tables(self, flags: int) -> tuple[list[Any], list[Any]]:
        paths, modes = [], []
        shown: dict[tuple[int, int], int] = {}
        for target, o in self.on.items():
            m = self.monitor(target)
            if (m.adapter, o.source) not in shown:
                shown[m.adapter, o.source] = len(modes)
                modes.append(_source_mode(m.adapter, o))
            target_mode = wd.DISPLAYCONFIG_MODE_INFO()
            target_mode.infoType, target_mode.id = 2, target
            target_mode.targetMode.targetVideoSignalInfo.vSyncFreq.Numerator = o.hz
            modes.append(target_mode)
            p = _path(m, o.source)
            p.flags = wt.DISPLAYCONFIG_PATH_ACTIVE
            p.sourceInfo.modeInfoIdx, p.targetInfo.modeInfoIdx = shown[m.adapter, o.source], len(modes) - 1
            p.targetInfo.refreshRate.Numerator, p.targetInfo.refreshRate.Denominator = o.hz, 1
            paths.append(p)
        if flags & wt.QDC_ALL_PATHS:
            for m in self.monitors:
                for source in m.sources:
                    if m.target not in self.on or self.on[m.target].source != source:
                        paths.append(_path(m, source))
        return paths, modes

    def GetDisplayConfigBufferSizes(self, flags: int, n_paths: Any, n_modes: Any) -> int:
        paths, modes = self._tables(flags)
        n_paths._obj.value, n_modes._obj.value = len(paths), len(modes)
        return OK

    def QueryDisplayConfig(self, flags: int, n_paths: Any, paths: Any, n_modes: Any, modes: Any,
                           _topology: Any) -> int:
        self.queries.append(flags)
        if self.grow:
            self.grow -= 1
            return TOO_SMALL
        new_paths, new_modes = self._tables(flags)
        for i, p in enumerate(new_paths):
            paths[i] = p
        for i, mode in enumerate(new_modes):
            modes[i] = mode
        n_paths._obj.value, n_modes._obj.value = len(new_paths), len(new_modes)
        return OK

    def DisplayConfigGetDeviceInfo(self, header: Any) -> int:
        h = header._obj
        adapter = wd.luid_value(h.adapterId)
        address = ctypes.addressof(h)
        if h.type == wd.DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME:
            packet = wd.DISPLAYCONFIG_SOURCE_DEVICE_NAME.from_address(address)
            _write(packet.viewGdiDeviceName, rf"\\.\DISPLAY{h.id + 1}")
            return OK
        m = self.monitor(h.id, adapter)
        if h.type == wt.DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_PREFERRED_MODE:
            size = wt.DISPLAYCONFIG_TARGET_PREFERRED_MODE.from_address(address)
            size.width, size.height = m.width, m.height
            return OK if m.width else REFUSED
        target = wd.DISPLAYCONFIG_TARGET_DEVICE_NAME.from_address(address)
        _write(target.monitorFriendlyDeviceName, m.name)
        _write(target.monitorDevicePath, m.path)
        if m.edid is not None:
            target.flags = wd.DISPLAYCONFIG_EDID_IDS_VALID
            target.edidManufactureId, target.edidProductCodeId, target.connectorInstance = m.edid
        return OK

    # -- changing it ------------------------------------------------------------------

    def SetDisplayConfig(self, n_p: Any, paths: Any, n_m: Any, modes: Any, flags: Any) -> int:
        f = flags.value
        self.calls.append(f)
        assert bool(f & ws.SDC_APPLY) != bool(f & ws.SDC_VALIDATE)
        if f & self.refuse and len(self.calls) >= self.refuse_from:
            return REFUSED
        given = list(paths[: n_p.value])
        assert given and all(p.flags & wt.DISPLAYCONFIG_PATH_ACTIVE for p in given)
        if len(given) > self.most:
            return REFUSED
        if f & wt.SDC_TOPOLOGY_SUPPLIED:
            assert modes is None and n_m.value == 0 and not f & ws.SDC_USE_SUPPLIED_DISPLAY_CONFIG
            assert all(p.sourceInfo.modeInfoIdx == p.targetInfo.modeInfoIdx == ws.INVALID_IDX for p in given)
            known = self.memory.get(frozenset(p.targetInfo.id for p in given))
            if known is None:
                return NOT_REMEMBERED
            new = {p.targetInfo.id: replace(known[p.targetInfo.id], source=p.sourceInfo.id) for p in given}
            if self.also_on is not None:
                new[TV.target] = self.also_on
        else:
            new = self._supplied(given, list(modes[: n_m.value]) if modes is not None else [])
        if f & ws.SDC_APPLY and not self.ignore:
            self.on = new
            if f & ws.SDC_SAVE_TO_DATABASE:
                self.saved += 1
                self.memory[frozenset(new)] = dict(new)
        return OK

    def _supplied(self, paths: list[Any], modes: list[Any]) -> dict[int, On]:
        used = [i for p in paths for i in (p.sourceInfo.modeInfoIdx, p.targetInfo.modeInfoIdx)
                if i != ws.INVALID_IDX]
        assert sorted(used) == list(range(len(modes))), "each mode exactly once, none left over"
        sources = [(wd.luid_value(p.sourceInfo.adapterId), p.sourceInfo.id) for p in paths]
        assert len(set(sources)) == len(sources), "a source of its own for every display"
        new: dict[int, On] = {}
        for p in paths:
            m = self.monitor(p.targetInfo.id, wd.luid_value(p.targetInfo.adapterId))
            assert m.connected and p.sourceInfo.id in m.sources
            if p.sourceInfo.modeInfoIdx == ws.INVALID_IDX:
                assert p.targetInfo.modeInfoIdx == ws.INVALID_IDX  # never a target mode alone
                continue
            mode = modes[p.sourceInfo.modeInfoIdx]
            assert (mode.infoType, mode.id) == (ws.MODE_INFO_TYPE_SOURCE, p.sourceInfo.id)
            s = mode.sourceMode
            hz = 60 if p.targetInfo.modeInfoIdx == ws.INVALID_IDX else modes[
                p.targetInfo.modeInfoIdx].targetMode.targetVideoSignalInfo.vSyncFreq.Numerator
            new[m.target] = On(p.sourceInfo.id, s.position.x, s.position.y, s.width, s.height, hz)
        if new:
            assert (0, 0) in [(o.x, o.y) for o in new.values()], "no display at the origin"
            if len(new) == len(paths):
                boxes = [(str(t), o.x, o.y, o.width, o.height) for t, o in new.items()]
                assert wt.arrange(boxes, next(b[0] for b in boxes if b[1:3] == (0, 0))) == tuple(sorted(boxes))
        for p in paths:  # Windows picks a mode and puts it on the right
            m = self.monitor(p.targetInfo.id)
            if m.target not in new:
                width, height = self.resize.get(m.target, (m.width, m.height))
                right = max((o.x + o.width for o in new.values()), default=0)
                new[m.target] = On(p.sourceInfo.id, right, 0, width, height)
        return new

    def provider(self) -> wd.Win32DisplayProvider:
        return DeskProvider(user32=self)


class DeskProvider(wd.Win32DisplayProvider):
    """The real provider; only the list of monitors comes from the desk instead of GDI."""

    def monitors(self) -> list[wd.MonitorRecord]:
        return [wd.MonitorRecord(rf"\\.\DISPLAY{o.source + 1}", (o.x, o.y, o.x + o.width, o.y + o.height),
                                 (o.x, o.y) == (0, 0), 1.0) for o in self.user32.on.values()]


def _luid(value: int) -> wd.LUID:
    return wd.LUID(value & 0xFFFFFFFF, value >> 32)


def _path(m: Monitor, source: int) -> wd.DISPLAYCONFIG_PATH_INFO:
    p = wd.DISPLAYCONFIG_PATH_INFO()
    p.sourceInfo.adapterId = p.targetInfo.adapterId = _luid(m.adapter)
    p.sourceInfo.id, p.targetInfo.id = source, m.target
    p.sourceInfo.modeInfoIdx = p.targetInfo.modeInfoIdx = ws.INVALID_IDX
    p.targetInfo.targetAvailable, p.targetInfo.statusFlags = m.connected, m.status
    return p


def _source_mode(adapter: int, o: On) -> wd.DISPLAYCONFIG_MODE_INFO:
    mode = wd.DISPLAYCONFIG_MODE_INFO()
    mode.infoType, mode.id, mode.adapterId = ws.MODE_INFO_TYPE_SOURCE, o.source, _luid(adapter)
    mode.sourceMode.width, mode.sourceMode.height = o.width, o.height
    mode.sourceMode.position.x, mode.sourceMode.position.y = o.x, o.y
    return mode


def _write(array: Any, text: str) -> None:
    for i, char in enumerate(text):
        array[i] = ord(char)
