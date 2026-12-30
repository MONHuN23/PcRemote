"""M8.7 on the Windows side: connected displays that are off, and switching to a whole layout.

Everything runs against the fake desk in ``fake_ccd.py``; no real display is touched.
"""
from __future__ import annotations

import ctypes
import threading
from dataclasses import replace

import pytest
from fake_ccd import LEFT, MAIN, TV, Desk, Monitor, On

from pcremote import win32_display as wd
from pcremote import win32_display_switch as ws
from pcremote import win32_display_targets as wt
from pcremote.display_backend import DisplayChangeError, Layout, assign_sources

TV_ON = On(2, 2560, 0, 3840, 2160)
DESKTOP: Layout = ((LEFT.id, -2560, 0, 2560, 1440), (MAIN.id, 0, 0, 2560, 1440))
CINEMA: Layout = ((TV.id, 0, 0, 3840, 2160),)
ALL: Layout = (*DESKTOP, (TV.id, 2560, 0, 3840, 2160))


@pytest.fixture(autouse=True)
def quick(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(wt, "SETTLE_S", 0.02)
    monkeypatch.setattr(wt, "SETTLE_STEP_S", 0.005)


def states(desk: Desk) -> dict[str, str]:
    return {t.name: t.state for t in desk.provider().list_targets()}


# ---- 7a: what is connected -----------------------------------------------------------------

def test_struct_size() -> None:
    assert ctypes.sizeof(wt.DISPLAYCONFIG_TARGET_PREFERRED_MODE) == 80


def test_inactive_display_is_listed_once_with_its_preferred_size() -> None:
    desk = Desk()
    targets = desk.provider().list_targets()
    assert [(t.name, t.state, t.primary, t.x, t.width) for t in targets] == [
        ("DELL U2719D", "active", False, -2560, 2560), ("LG 27GL850", "active", True, 0, 2560),
        ("TCL TV", "available", False, None, 3840)]
    assert targets[2].id == TV.id and targets[2].stable_key == TV.path
    assert desk.queries == [wt.QDC_ALL_PATHS]


def test_the_list_of_active_displays_stays_active_only() -> None:
    desk = Desk()
    assert [d.id for d in desk.provider().list_displays(refresh_brightness=False)] == [LEFT.id, MAIN.id]
    assert set(desk.queries) == {wd.QDC_ONLY_ACTIVE_PATHS}  # and all paths are never asked for here


def test_hot_plug_between_the_two_calls_is_read_again_but_not_forever() -> None:
    desk = Desk(grow=2)
    assert len(desk.provider().list_targets()) == 3
    desk.grow = 3
    with pytest.raises(OSError, match="kept changing size"):
        desk.provider().list_targets()


def test_absurdly_many_paths_are_refused(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(wd, "MAX_CONFIG_ITEMS", 5)
    with pytest.raises(OSError, match="too many"):
        Desk().provider().list_targets()


def test_unplugged_or_sleeping_displays_and_headsets_are_not_offered() -> None:
    desk = Desk()
    desk.monitors[2].connected = False
    assert "TCL TV" not in states(desk)
    desk.monitors[2] = replace(TV, status=wt.DISPLAYCONFIG_TARGET_IS_HMD)
    assert "TCL TV" not in states(desk)


def test_identical_monitors_get_numbers_and_stay_apart_by_their_path() -> None:
    desk = Desk()
    desk.monitors.append(replace(MAIN, target=0x1103, path=MAIN.path.replace("4353", "4355")))
    assert states(desk) == {"DELL U2719D": "active", "LG 27GL850": "active", "LG 27GL850 2": "available",
                            "TCL TV": "available"}


@pytest.mark.parametrize("edid", [None, (0x1E6D, 0x5B7F, 1)])
def test_a_display_without_an_identity_of_its_own_is_ambiguous(edid: tuple[int, int, int] | None) -> None:
    twin = Monitor(0x1104, "HDMI", "", edid=edid)
    desk = Desk()
    desk.monitors += [twin, replace(twin, target=0x1105, adapter=0x9999)]
    found = states(desk)
    assert found["HDMI"] == found["HDMI 2"] == "ambiguous"
    assert found["TCL TV"] == "available"


def test_an_active_twin_stays_listed_and_makes_the_other_one_ambiguous() -> None:
    desk = Desk()
    desk.monitors[1] = replace(MAIN, path="", edid=(1, 2, 3))
    desk.monitors[2] = replace(TV, path="", edid=(1, 2, 3))
    assert states(desk) == {"DELL U2719D": "active", "LG 27GL850": "active", "TCL TV": "ambiguous"}


def test_no_output_left_is_busy_and_another_graphics_card_helps() -> None:
    desk = Desk()
    for m in desk.monitors:
        m.sources = (0, 1)
    assert states(desk)["TCL TV"] == "busy"
    desk.monitors[2] = replace(TV, adapter=0x9999, sources=(0, 1))  # its own outputs 0 and 1
    assert states(desk)["TCL TV"] == "available"


def test_mirrored_displays_are_both_active() -> None:
    desk = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440), MAIN.target: On(0, 0, 0, 2560, 1440)})
    targets = desk.provider().list_targets()
    assert [(t.state, t.x, t.y) for t in targets[:2]] == [("active", 0, 0)] * 2


def test_virtual_mode_paths_are_never_guessed_at() -> None:
    paths, _ = Desk()._tables(wt.QDC_ALL_PATHS)
    paths[0].flags |= wt.DISPLAYCONFIG_PATH_SUPPORT_VIRTUAL_MODE
    with pytest.raises(OSError, match="virtual"):
        wt.merge_paths(paths)


def test_laptop_panel_without_a_name_is_called_like_in_the_list_of_displays() -> None:
    desk = Desk()
    desk.monitors[0].name = ""
    provider = desk.provider()
    assert provider.list_targets()[0].name == provider.list_displays(refresh_brightness=False)[0].name


def test_unknown_preferred_size_is_left_open() -> None:
    desk = Desk()
    desk.monitors[2].width = 0
    assert desk.provider().list_targets()[2].width is None


# ---- outputs of the graphics card ------------------------------------------------------------

def test_assign_sources_moves_only_displays_that_are_off() -> None:
    a, b, c = (1, 0), (1, 1), (1, 2)
    assert assign_sources([("on", (a, b, c)), ("new", (a, b)), ("late", (a, b))], {"on"}) == {"on": a, "new": b}
    assert assign_sources([("new", (a, b)), ("picky", (a,))]) == {"new": b, "picky": a}
    # Mirrored: one keeps the shared output, the other one gets its own.
    assert assign_sources([("x", (a, b)), ("y", (a, b))], {"x", "y"}) == {"x": a, "y": b}


# ---- 7c: switching to a layout ----------------------------------------------------------------

def test_enable_uses_what_windows_remembers_for_this_set() -> None:
    desk = Desk(memory={frozenset({LEFT.target, MAIN.target, TV.target}): {
        LEFT.target: On(0, -2560, 100, 2560, 1440), MAIN.target: On(1, 0, 0, 2560, 1440, 144),
        TV.target: On(2, 0, -2160, 3840, 2160, 120)}})
    desk.provider().apply_layout(ALL, exact=False)
    assert desk.layout == {LEFT.id: (-2560, 100), MAIN.id: (0, 0), TV.id: (0, -2160)}
    assert desk.on[TV.target].hz == 120  # its own refresh rate, not a guess
    assert desk.calls == [ws.SDC_VALIDATE | wt.FLAGS_REMEMBERED, ws.SDC_APPLY | wt.FLAGS_REMEMBERED]


def test_enable_without_memory_keeps_the_others_as_they_are() -> None:
    desk = Desk()
    desk.provider().apply_layout(ALL, exact=False)
    assert desk.layout == {LEFT.id: (-2560, 0), MAIN.id: (0, 0), TV.id: (2560, 0)}
    assert desk.on[MAIN.target].hz == 144
    assert desk.saved == 0  # a trial is never saved


def test_profile_positions_win_over_what_windows_remembers() -> None:
    both = {LEFT.target: On(0, 0, 0, 2560, 1440, 75), MAIN.target: On(1, 2560, 0, 2560, 1440, 144)}
    desk = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)}, memory={frozenset(both): both})
    desk.provider().apply_layout(DESKTOP)
    assert desk.layout == {LEFT.id: (-2560, 0), MAIN.id: (0, 0)}  # the primary one changed, too
    assert (desk.on[LEFT.target].hz, desk.on[MAIN.target].hz) == (75, 144)


def test_desktop_after_cinema_without_memory() -> None:
    desk = Desk(on={TV.target: On(0, 0, 0, 3840, 2160)})
    desk.provider().apply_layout(DESKTOP)
    assert desk.layout == {LEFT.id: (-2560, 0), MAIN.id: (0, 0)}


def test_switching_some_off_takes_one_step_and_keeps_their_modes() -> None:
    desk = Desk()
    desk.on[TV.target] = TV_ON
    desk.provider().apply_layout(DESKTOP)
    assert desk.layout == {LEFT.id: (-2560, 0), MAIN.id: (0, 0)}  # nothing moved, yet the TV is off
    assert desk.calls == [ws.SDC_VALIDATE | ws.FLAGS_TRIAL, ws.SDC_APPLY | ws.FLAGS_TRIAL]


def test_same_displays_other_primary() -> None:
    desk = Desk()
    desk.provider().apply_layout(((LEFT.id, 0, 0, 2560, 1440), (MAIN.id, 2560, 0, 2560, 1440)))
    assert desk.layout == {LEFT.id: (0, 0), MAIN.id: (2560, 0)}


def test_layout_that_is_on_already_changes_nothing() -> None:
    desk = Desk()
    desk.provider().apply_layout(DESKTOP)
    assert desk.calls == []


def test_a_mode_windows_picked_never_leaves_a_gap() -> None:
    desk = Desk(resize={TV.target: (1920, 1080)}, on={TV.target: On(2, 0, 0, 3840, 2160)})
    left_of_tv: Layout = ((LEFT.id, 0, 0, 2560, 1440), (MAIN.id, -2560, 0, 2560, 1440))
    desk.provider().apply_layout(left_of_tv)
    desk.provider().apply_layout(((TV.id, -3840, 0, 3840, 2160), (MAIN.id, 0, 0, 2560, 1440)))
    assert desk.layout == {TV.id: (-1920, 0), MAIN.id: (0, 0)}  # the fake refuses gaps, too


def test_mirrored_displays_come_apart() -> None:
    desk = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440), MAIN.target: On(0, 0, 0, 2560, 1440)})
    desk.provider().apply_layout(DESKTOP)
    assert desk.layout == {LEFT.id: (-2560, 0), MAIN.id: (0, 0)}
    assert len({o.source for o in desk.on.values()}) == 2


def test_memory_that_brings_another_display_along_is_not_used() -> None:
    both = {LEFT.target: On(0, -2560, 0, 2560, 1440), MAIN.target: On(1, 0, 0, 2560, 1440)}
    desk = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440)}, memory={frozenset(both): both}, also_on=TV_ON)
    desk.provider().apply_layout(DESKTOP)
    assert set(desk.on) == {LEFT.target, MAIN.target}


@pytest.mark.parametrize(("change", "result"), [
    ({"most": 2}, "rejected"),  # bandwidth
    ({"refuse": ws.SDC_APPLY}, "failed"),
])
def test_refusals(change: dict[str, int], result: str) -> None:
    desk = replace(Desk(), **change)
    with pytest.raises(DisplayChangeError) as err:
        desk.provider().apply_layout(ALL)
    assert err.value.result == result
    assert set(desk.on) == {LEFT.target, MAIN.target}


def test_refusal_after_something_changed_is_failed_so_the_guard_goes_back() -> None:
    both = {LEFT.target: On(0, -2560, 0, 2560, 1440), MAIN.target: On(1, 0, 0, 2560, 1440)}
    desk = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440)}, memory={frozenset(both): both},
                also_on=TV_ON, refuse=ws.SDC_VALIDATE, refuse_from=3)
    with pytest.raises(DisplayChangeError) as err:
        desk.provider().apply_layout(DESKTOP)
    assert err.value.result == "failed"


def test_stale_target_and_too_few_outputs() -> None:
    desk = Desk()
    with pytest.raises(DisplayChangeError) as err:
        desk.provider().apply_layout(((MAIN.id, 0, 0, 2560, 1440), ("1a2b3-dead", 2560, 0, 1, 1)))
    assert err.value.result == "not_found"
    for m in desk.monitors:
        m.sources = (0, 1)
    with pytest.raises(DisplayChangeError) as err:
        desk.provider().apply_layout(ALL)
    assert err.value.result == "rejected"
    desk.provider().apply_layout(CINEMA)  # the others go off, so there is one for the TV
    assert desk.layout == {TV.id: (0, 0)}
    assert all(f & ws.SDC_SAVE_TO_DATABASE == 0 for f in desk.calls)


def test_places_that_windows_refuses_leave_the_decision_to_the_guard() -> None:
    desk = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)}, refuse=ws.SDC_VALIDATE, refuse_from=4)
    desk.provider().apply_layout(DESKTOP)  # no error: the right displays are on
    assert set(desk.on) == {LEFT.target, MAIN.target}


def test_cancel_before_anything_was_applied() -> None:
    desk, cancel = Desk(), threading.Event()
    cancel.set()
    for layout in (ALL, CINEMA, ((LEFT.id, 0, 0, 2560, 1440),)):
        with pytest.raises(DisplayChangeError):
            desk.provider().apply_layout(layout, cancel=cancel)
    assert not any(f & ws.SDC_APPLY for f in desk.calls)


def test_windows_that_changes_nothing_is_left_to_the_guard() -> None:
    desk = Desk(ignore=True)
    desk.provider().apply_layout(ALL)
    assert set(desk.on) == {LEFT.target, MAIN.target}
