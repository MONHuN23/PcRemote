"""Pure rules of the Jump list: tab names, finding a tab again, choosing a session's tab."""
from __future__ import annotations

import pytest

from pcremote.browser_tabs import RawTab, parse_tab_name, refind, sounding_tabs, tab_of_session


@pytest.mark.parametrize(("name", "expected"), [
    ("Video Gamma - YouTube - Audio playing", ("Video Gamma - YouTube", "playing")),  # real, en
    ("Video Alpha - YouTube – Hanglejátszás", ("Video Alpha - YouTube", "playing")),  # real, hu
    ("Video Beta - YouTube", ("Video Beta - YouTube", None)),  # real, silent
    ("(3) Dal - YouTube – Kitűzve – Hang kikapcsolva", ("Dal - YouTube", "muted")),
    ("Film – a(z) Este csoport része – Hanglejátszás – Memóriahasználat – 312 MB", ("Film", "playing")),
    ("Clip - Part of group TV - Pinned - Audio playing - Memory usage - 312 MB", ("Clip", "playing")),
    ("How Audio playing works - Blog", ("How Audio playing works - Blog", None)),
    ("Film - Video playing in picture-in-picture mode", ("Film", "playing")),
    # real, a fullscreen Brave window's root view
    ("PcRemote teszt B - YouTube – Hanglejátszás -- Brave", ("PcRemote teszt B - YouTube", "playing")),
    ("Cat - Audio playing -- Brave", ("Cat", "playing")),
    ("Cat – Hang kikapcsolva -- Brave", ("Cat", "muted")),
    ("", ("", None)),
])
def test_parse_tab_name(name: str, expected: tuple[str, str | None]) -> None:
    assert parse_tab_name(name) == expected


def test_icon_only_counts_when_no_name_has_a_known_marker() -> None:
    a = RawTab(1, 0, "Film - Lecture audio", False, True)
    b = RawTab(1, 1, "Mail", True)
    assert [t for t, *_ in sounding_tabs([a, b])] == [a]
    c = RawTab(2, 0, "Zene – Hanglejátszás", True, True)
    assert [t for t, *_ in sounding_tabs([a, b, c])] == [c]


def test_refind_never_guesses() -> None:
    known = RawTab(1, 2, "A - Audio playing", False, runtime_id=(42, 7))
    moved = refind(known, [RawTab(1, 0, "Next video", False, runtime_id=(42, 7))])
    assert moved is not None and moved.index == 0
    wanted = RawTab(1, 2, "A - Audio playing", False)
    silent, loud = RawTab(1, 0, "A", False), RawTab(1, 1, "A - Audio playing", False)
    assert refind(wanted, [silent, loud]) == loud
    same_place = RawTab(1, 2, "A", False)
    assert refind(wanted, [silent, same_place]) == same_place
    assert refind(wanted, [silent, RawTab(1, 1, "A", False)]) is None
    assert refind(wanted, [RawTab(1, 0, "B", False)]) is None


def test_tab_of_session_uses_title_then_sound() -> None:
    def tab(index: int, name: str, app: str = "Brave") -> RawTab:
        return RawTab(1, index, name, False, app=app)

    silent = tab(0, "Mix - YouTube")
    loud = tab(1, "Mix - YouTube - Audio playing")
    other = tab(2, "News - Audio playing")
    chrome = tab(3, "Mix - YouTube - Audio playing", "Chrome")
    # A single title match wins, also over another tab that makes sound.
    assert tab_of_session([silent, other, chrome], "Brave", "Mix") == silent
    # The same video open twice: the one that plays.
    assert tab_of_session([silent, loud, other], "Brave", "Mix") == loud
    assert tab_of_session([loud, tab(4, "Mix - YouTube - Audio playing")], "Brave", "Mix") is None
    # The site's media title differs from the page title: the only tab with sound.
    assert tab_of_session([silent, other], "Brave", "Evening bulletin") == other
    assert tab_of_session([loud, other], "Brave", "Evening bulletin") is None
    assert tab_of_session([tab(0, "Clip - Audio muted")], "Brave", "Something") is None
