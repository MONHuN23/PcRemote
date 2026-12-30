"""M8.7 profiles: what is saved, and what it means for the displays that are connected now. Pure."""
from __future__ import annotations

import json
import logging
from dataclasses import replace
from pathlib import Path

import pytest
from fake_ccd import LEFT, MAIN, TV, Desk, Monitor, On

from pcremote.config import (
    config_from_dict,
    config_to_dict,
    load_config,
    save_config,
    update_config_file,
    update_display_name,
    update_display_profiles,
)
from pcremote.display_geometry import arrange
from pcremote.display_profiles import (
    ALL,
    MAX_PROFILES,
    DisplayProfile,
    ProfileError,
    add_display,
    capture,
    is_on,
    new_id,
    profiles_to_json,
    read_profiles,
    resolve,
    store,
    with_all,
)
from pcremote.protocol import DisplayTarget

TV_ON = On(2, 2560, 0, 3840, 2160)


def look(desk: Desk) -> list[DisplayTarget]:
    return desk.provider().list_targets()


def saved(desk: Desk, profile_id: str = "desktop", name: str = "Desktop") -> DisplayProfile:
    """``desk`` as it is on now, saved and read again like after a restart."""
    profile = capture(look(desk), DisplayProfile(profile_id, name, ()))
    return read_profiles(json.loads(json.dumps(profiles_to_json([profile]))))[0]


def places(profile: DisplayProfile, desk: Desk, *others: DisplayProfile) -> dict[str, tuple[int | None, int | None]]:
    resolved = resolve(profile, others, look(desk))
    assert resolved.state == "ready" and resolved.arrangement is not None
    return {d[0]: d[1:3] for d in resolved.arrangement.layout}


DESKTOP = saved(Desk())
CINEMA = saved(Desk(on={TV.target: On(2, 0, 0, 3840, 2160)}), "cinema", "Cinema")
EVERYTHING = DisplayProfile(ALL, "All displays", ())


# ---- what is stored ------------------------------------------------------------------------

def test_only_monitor_keys_and_numbers_are_stored() -> None:
    data = profiles_to_json([DESKTOP])[0]
    assert data == {"id": "desktop", "name": "Desktop", "primary": MAIN.path, "screens": [
        {"key": LEFT.path, "name": LEFT.name, "x": -2560, "y": 0, "width": 2560, "height": 1440},
        {"key": MAIN.path, "name": MAIN.name, "x": 0, "y": 0, "width": 2560, "height": 1440}]}
    text = json.dumps(data)
    assert LEFT.id not in text and "1a2b3" not in text  # no adapter number, no display id


def test_config_round_trip_keeps_other_keys(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    save_config(config_from_dict({"pin": "1234"}), path)
    update_display_name(path, TV.path, "TV")
    update_display_profiles(path, lambda profiles: store(profiles, DESKTOP))
    update_config_file(path, {"timer_enabled": True})
    cfg = load_config(path)
    assert cfg.display_profiles == (DESKTOP,) and cfg.display_names == {TV.path: "TV"}
    assert cfg.pin == "1234" and cfg.timer_enabled
    assert config_from_dict(config_to_dict(cfg)).display_profiles == (DESKTOP,)


def test_a_refused_change_writes_nothing(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    update_display_profiles(path, lambda _: (DESKTOP,))
    before = path.read_text()
    with pytest.raises(ProfileError):
        update_display_profiles(path, lambda p: store(p, replace(CINEMA, name="DESKTOP")))
    assert path.read_text() == before


@pytest.mark.parametrize("broken", [
    "no list", [1], [{}], [{"id": "x"}],
    [{**profiles_to_json([DESKTOP])[0], "id": "../x"}],
    [{**profiles_to_json([DESKTOP])[0], "name": "  "}],
    [{**profiles_to_json([DESKTOP])[0], "name": "x" * 31}],
    [{**profiles_to_json([DESKTOP])[0], "primary": "someone else"}],
    [{**profiles_to_json([DESKTOP])[0], "screens": []}],
    [{**profiles_to_json([DESKTOP])[0], "screens": profiles_to_json([DESKTOP])[0]["screens"] * 2}],
    [{**profiles_to_json([DESKTOP])[0], "screens": [
        {"key": MAIN.path, "name": "", "x": 1e3, "y": 0, "width": 10, "height": 10}]}],
    [{**profiles_to_json([DESKTOP])[0], "screens": [
        {"key": MAIN.path, "name": "", "x": True, "y": 0, "width": 10, "height": 10}]}],
    [{**profiles_to_json([DESKTOP])[0], "screens": [
        {"key": MAIN.path, "name": "", "x": 0, "y": 0, "width": 0, "height": 10}]}],
])
def test_broken_profiles_are_left_out_and_never_repaired(broken: object, caplog: pytest.LogCaptureFixture) -> None:
    with caplog.at_level(logging.WARNING):
        assert config_from_dict({"display_profiles": broken}).display_profiles == ()
    assert "display_profiles" in caplog.text
    good = profiles_to_json([CINEMA])
    if isinstance(broken, list):
        assert config_from_dict({"display_profiles": [*broken, *good]}).display_profiles == (CINEMA,)


def test_names_are_unique_and_the_number_is_limited() -> None:
    profiles = (DESKTOP,)
    with pytest.raises(ProfileError, match="name_taken"):
        store(profiles, replace(CINEMA, name="desktop"))
    with pytest.raises(ProfileError, match="name_taken"):
        store(profiles, replace(CINEMA, name="ALL DISPLAYS"))
    assert store(profiles, replace(DESKTOP, name="desktop"))[0].name == "desktop"  # its own name
    full = tuple(replace(DESKTOP, id=f"p{i}", name=f"P{i}") for i in range(MAX_PROFILES))
    with pytest.raises(ProfileError, match="limit"):
        store(full, CINEMA)
    assert len(store(full, EVERYTHING)) == MAX_PROFILES + 1  # All displays doesn't count
    assert len(read_profiles(profiles_to_json(store(full, EVERYTHING)))) == MAX_PROFILES + 1


def test_well_known_names_get_well_known_ids() -> None:
    assert new_id((), "Desktop") == "desktop" and new_id((), "CINEMA") == "cinema"
    assert new_id((DESKTOP,), "Desktop") != "desktop"
    assert new_id((), "Games") != new_id((), "Games")
    assert [p.id for p in with_all((DESKTOP,))] == ["desktop", ALL]
    assert [p.id for p in with_all((EVERYTHING, DESKTOP))] == ["desktop", ALL]


# ---- saving the layout that is on --------------------------------------------------------------

def test_capture_takes_positions_and_the_primary_display() -> None:
    desk = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440), MAIN.target: On(1, 2560, -300, 2560, 1440)})
    profile = saved(desk)
    assert profile.primary == LEFT.path
    assert [(s.x, s.y) for s in profile.screens] == [(0, 0), (2560, -300)]


def test_saving_the_current_layout_takes_its_primary_too() -> None:
    other = replace(DESKTOP, primary=LEFT.path)
    assert capture(look(Desk()), other).primary == MAIN.path
    tv_only = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)})
    assert capture(look(tv_only), other).primary == TV.path


def test_mirrored_and_unclear_displays_cannot_be_saved() -> None:
    mirrored = Desk(on={LEFT.target: On(0, 0, 0, 2560, 1440), MAIN.target: On(0, 0, 0, 2560, 1440)})
    nameless = Desk()
    nameless.monitors[0].path = ""
    twins = Desk()
    for m in twins.monitors[:2]:
        m.path, m.edid = "", (1, 2, 3)
    for desk in (mirrored, nameless, twins):
        with pytest.raises(ProfileError, match="ambiguous"):
            capture(look(desk), DESKTOP)


# ---- finding the displays again ------------------------------------------------------------------

def test_new_adapter_number_after_a_restart_is_no_problem() -> None:
    desk = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)})
    for m in desk.monitors:
        m.adapter = 0x77777
    assert places(DESKTOP, desk) == {desk.monitors[0].id: (-2560, 0), desk.monitors[1].id: (0, 0)}


def test_missing_display_is_never_replaced_by_the_tv() -> None:
    desk = Desk()
    desk.monitors[1].connected = False
    del desk.on[MAIN.target]
    resolved = resolve(DESKTOP, (), look(desk))
    assert (resolved.state, resolved.arrangement) == ("missing", None)
    assert resolved.missing == ((MAIN.path, MAIN.name),)
    desk.monitors[2].connected = False
    assert resolve(CINEMA, (), look(desk)).state == "missing"


def test_other_port_has_to_be_saved_again() -> None:
    desk = Desk()
    desk.monitors[1].path = MAIN.path.replace("4353", "4360")
    assert resolve(DESKTOP, (), look(desk)).state == "missing"
    assert resolve(capture(look(desk), DESKTOP), (), look(desk)).state == "ready"


def test_duplicate_identity_is_ambiguous() -> None:
    desk = Desk()
    desk.monitors[0].path, desk.monitors[0].edid = "", (1, 2, 3)
    profile = saved(desk)
    desk.monitors.append(Monitor(0x1200, "Twin", "", edid=(1, 2, 3)))
    assert resolve(profile, (), look(desk)).state == "ambiguous"


def test_too_few_outputs_are_busy() -> None:
    desk = Desk(on={TV.target: On(0, 0, 0, 3840, 2160)})
    for m in desk.monitors:
        m.sources = (0,)
    assert resolve(DESKTOP, (), look(desk)).state == "busy"
    assert resolve(CINEMA, (), look(desk)).state == "ready"


def test_other_primary_moves_everything_together() -> None:
    assert places(replace(DESKTOP, primary=LEFT.path), Desk()) == {LEFT.id: (0, 0), MAIN.id: (2560, 0)}


def test_changed_resolution_leaves_no_gap() -> None:
    desk = Desk(on={LEFT.target: On(0, -1920, 0, 1920, 1080), MAIN.target: On(1, 0, 0, 2560, 1440)})
    assert places(DESKTOP, desk) == {LEFT.id: (-1920, 0), MAIN.id: (0, 0)}


def test_active_means_these_displays_with_this_primary() -> None:
    desk = Desk()
    arrangement = resolve(DESKTOP, (), look(desk)).arrangement
    assert arrangement is not None and is_on(arrangement, look(desk), positions=True)
    desk.on[LEFT.target] = replace(desk.on[LEFT.target], y=200)  # moved in Windows' settings
    assert is_on(arrangement, look(desk)) and not is_on(arrangement, look(desk), positions=True)
    desk.on[TV.target] = TV_ON
    assert not is_on(arrangement, look(desk))


# ---- all displays, and one more ------------------------------------------------------------------

def test_all_displays_after_cinema_uses_the_places_of_the_desktop_profile() -> None:
    desk = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)})
    resolved = resolve(EVERYTHING, (DESKTOP, CINEMA), look(desk))
    assert resolved.arrangement is not None and not resolved.arrangement.exact  # the TV's place is a guess
    where = {d[0]: d[1:3] for d in resolved.arrangement.layout}
    assert where[TV.id] == (0, 0)  # the primary display stays the primary display
    assert where[MAIN.id][0] - where[LEFT.id][0] == 2560  # type: ignore[operator]


def test_all_displays_with_a_chosen_primary() -> None:
    desk = Desk(on={TV.target: On(2, 0, 0, 3840, 2160)})
    assert places(replace(EVERYTHING, primary=MAIN.path), desk, DESKTOP) == {
        LEFT.id: (-2560, 0), MAIN.id: (0, 0), TV.id: (2560, 0)}
    desk.monitors[1].connected = False  # the chosen one is gone: what is primary now
    assert places(replace(EVERYTHING, primary=MAIN.path), desk, DESKTOP)[TV.id] == (0, 0)


def test_all_displays_can_be_saved_with_the_tv_on_the_left() -> None:
    desk = Desk()
    desk.on[TV.target] = On(2, -6400, 0, 3840, 2160)
    everything = saved(desk, ALL, "All displays")
    desk.on = {MAIN.target: On(1, 0, 0, 2560, 1440)}
    resolved = resolve(everything, (DESKTOP,), look(desk))
    assert resolved.arrangement is not None and resolved.arrangement.exact
    assert resolved.arrangement.layout[2][:2] == (TV.id, -6400)


def test_all_displays_leaves_out_what_is_unclear_or_does_not_fit() -> None:
    desk = Desk()
    desk.monitors.append(Monitor(0x1200, "Box", ""))
    resolved = resolve(EVERYTHING, (), look(desk))
    assert resolved.state == "ready" and resolved.missing == ((None, "Box"),)
    for m in desk.monitors:
        m.sources = (0, 1)
    resolved = resolve(EVERYTHING, (), look(desk))
    assert resolved.arrangement is not None
    assert [d[0] for d in resolved.arrangement.layout] == [LEFT.id, MAIN.id]
    assert {name for _, name in resolved.missing} == {"Box", TV.name}


def test_enable_adds_one_display_next_to_the_others() -> None:
    desk = Desk()
    desk.monitors.append(Monitor(0x1200, "Second TV", r"\\?\DISPLAY#X", 1920, 1080))
    targets = look(desk)
    tv = next(t for t in targets if t.id == TV.id)
    added = add_display(tv, (), targets)
    assert added is not None and not added.exact and added.primary == MAIN.id
    assert {d[0]: d[1] for d in added.layout} == {LEFT.id: -2560, MAIN.id: 0, TV.id: 2560}
    # A profile that knows its place helps, whatever is primary there.
    left = capture(look(Desk(on={MAIN.target: On(1, 3840, 0, 2560, 1440), TV.target: On(2, 0, 0, 3840, 2160)})),
                   DisplayProfile("x", "X", ()))
    desk.on = {MAIN.target: On(1, 0, 0, 2560, 1440)}
    targets = look(desk)
    added = add_display(next(t for t in targets if t.id == TV.id), (left,), targets)
    assert added is not None and {d[0]: d[1] for d in added.layout} == {MAIN.id: 0, TV.id: -3840}


def test_enable_is_only_for_available_displays() -> None:
    targets = look(Desk())
    assert add_display(targets[0], (), targets) is None  # on already
    assert add_display(replace(targets[2], state="busy"), (), targets) is None


# ---- geometry -------------------------------------------------------------------------------------

def test_arrange_keeps_what_fits() -> None:
    corner = [("a", 100, 100, 1000, 1000), ("b", 1100, 1100, 500, 500)]  # corners touch
    assert arrange(corner, "a") == (("a", 0, 0, 1000, 1000), ("b", 1000, 1000, 500, 500))
    chain = [("a", 0, 0, 10, 10), ("b", 10, 5, 10, 10), ("c", 20, 14, 10, 10)]
    assert arrange(chain, "a") == tuple(chain)


def test_arrange_closes_gaps_and_overlaps_and_keeps_the_side() -> None:
    boxes = [("main", 0, 0, 2560, 1440), ("left", -3000, 200, 1920, 1080), ("tv", 2000, 100, 3840, 2160),
             ("top", 300, -2000, 1920, 1080)]
    out = {i: (x, y) for i, x, y, _, _ in arrange(boxes, "main")}
    assert out == {"main": (0, 0), "left": (-1920, 200), "tv": (2560, 100), "top": (300, -1080)}


def test_arrange_always_ends_up_connected() -> None:
    import random

    rng = random.Random(7)
    for _ in range(300):
        boxes = [(str(i), rng.randrange(-5000, 5000), rng.randrange(-5000, 5000), rng.randrange(1, 4000),
                  rng.randrange(1, 4000)) for i in range(rng.randrange(1, 7))]
        out = arrange(boxes, "0")
        assert {b[0] for b in out} == {b[0] for b in boxes}
        assert next(b for b in out if b[0] == "0")[1:3] == (0, 0)
        assert arrange([(b[0], b[1] or 0, b[2] or 0, b[3] or 0, b[4] or 0) for b in out], "0") == out  # fits
