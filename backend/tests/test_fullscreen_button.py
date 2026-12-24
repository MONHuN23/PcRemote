"""Rules for a player's fullscreen button, its area and its frame, on plain data."""
from __future__ import annotations

import pytest

from pcremote.fullscreen_button import (
    BUTTON,
    CUSTOM,
    DOCUMENT,
    GROUP,
    PAGE_ID,
    Element,
    Rect,
    fullscreen_buttons,
    player_area,
    player_frame,
)

LINK, IMAGE, CHECK_BOX = 50005, 50006, 50002
PLAYER: Rect = (100, 100, 900, 550)
IN_PLAYER: Rect = (860, 510, 890, 540)
ELSEWHERE: Rect = (1200, 100, 1300, 140)


def found(*elements: Element, area: Rect | None = PLAYER) -> list[int]:
    return fullscreen_buttons(elements, lambda: area)


@pytest.mark.parametrize("name", [
    "Full screen (f)", "Fullscreen", "Enter full-screen", "Teljes képernyős (f)", "Teljes képernyő",
    "Vollbild", "Vollbildmodus (f)", "Plein écran", "Pantalla completa", "全屏",
])
def test_button_by_name(name: str) -> None:
    assert found(Element(BUTTON, name)) == [0]
    assert found(Element(BUTTON, "", help=name)) == [0]


@pytest.mark.parametrize(("classes", "ident"), [
    ("videa-toolbar-fullscreen", ""), ("ytp-fullscreen-button ytp-button", ""),
    ("vjs-fullscreen-control vjs-control vjs-button", ""), ("mgp_fullscreen", ""), ("vp-fullscreen", ""),
    ("fp-fullscreen", ""), ("jw-icon jw-icon-fullscreen", ""), ("", "full-screen-btn"), ("btn-fullscr", ""),
])
def test_button_by_class_or_id(classes: str, ident: str) -> None:
    for kind in (BUTTON, CUSTOM, GROUP, CHECK_BOX):
        assert found(Element(kind, "", classes, ident)) == [0]


@pytest.mark.parametrize("classes", [
    "fulls_button", "btn-full", "dplayer-icon dplayer-full-icon", "icon-full", "full-switch", "fs-button"])
def test_class_that_may_mean_full_width_counts_only_inside_the_player(classes: str) -> None:
    assert found(Element(CUSTOM, "", classes, rect=IN_PLAYER)) == [0]
    assert found(Element(BUTTON, "Subscribe", classes, rect=ELSEWHERE)) == []
    assert found(Element(BUTTON, "Subscribe", classes, rect=IN_PLAYER), area=None) == []
    # A real one beside it doesn't change that.
    assert found(Element(BUTTON, "Subscribe", classes, rect=ELSEWHERE), Element(BUTTON, "Fullscreen")) == [1]


@pytest.mark.parametrize("element", [
    Element(BUTTON, "Maximize"), Element(BUTTON, "Teljes méret"),
    Element(BUTTON, "Exit fullscreen", "ytp-fullscreen-button"),
    Element(BUTTON, "Kilépés a teljes képernyős módból (f)"), Element(BUTTON, "Vollbildmodus beenden"),
    Element(BUTTON, "", "icon-fullscreen-exit"),
    Element(BUTTON, "Theater mode (t)", "theater-fullscreen-toggle"),
    Element(BUTTON, "Web fullscreen", "xgplayer-cssfullscreen"), Element(BUTTON, "网页全屏"),
    Element(BUTTON, "", "web-fullscreen"), Element(BUTTON, "", "css-fullscreen"),
    Element(BUTTON, "Play", "w-full rounded-full h-full", rect=IN_PLAYER),
    Element(BUTTON, "Send", "btn-full-width", rect=IN_PLAYER),
    Element(GROUP, "", "fullscreen-tooltip"),
    Element(LINK, "Fullscreen tips"), Element(IMAGE, "Full screen"), Element(DOCUMENT, "Fullscreen", "fullscreen"),
    Element(BUTTON, "How to watch every video on this site in full screen on your own TV"),
    Element(GROUP, "", "fullscreen-background", rect=(0, 0, 1200, 700)),
])
def test_never_a_button(element: Element) -> None:
    assert found(element) == []


def test_best_first() -> None:
    both = Element(BUTTON, "Full screen", "fullscreen")
    by_class = Element(BUTTON, "", "fullscreen")
    wrapper = Element(GROUP, "", "fullscreen-wrap")
    assert found(wrapper, by_class, both) == [2, 1, 0]
    hidden = Element(BUTTON, "", "fullscreen", rect=IN_PLAYER, offscreen=True)
    assert found(hidden, by_class) == [1, 0]
    # Two players: the button inside the larger one.
    small = Element(BUTTON, "", "fullscreen", rect=ELSEWHERE)
    large = Element(BUTTON, "", "fullscreen", rect=IN_PLAYER)
    assert found(small, large) == [1, 0]


def test_area_is_only_searched_when_needed() -> None:
    def never() -> Rect | None:
        raise AssertionError

    assert fullscreen_buttons([Element(BUTTON, "Fullscreen"), Element(BUTTON, "Play")], never) == [0]
    assert fullscreen_buttons([], never) == []


def test_player_area_and_frame() -> None:
    ad: Rect = (950, 100, 1250, 350)
    page = [
        Element(GROUP, "", "content", rect=(0, 0, 1500, 900)),
        Element(DOCUMENT, "Advert", id=PAGE_ID, rect=ad),
        Element(DOCUMENT, "Outer", id=PAGE_ID, rect=(90, 90, 910, 560)),
        Element(DOCUMENT, "Inner", id=PAGE_ID, rect=PLAYER),
        Element(GROUP, "", "video-js", rect=PLAYER),
        Element(GROUP, "", "player-bar", rect=(100, 500, 900, 550)),  # too flat
        Element(GROUP, "", "video-list", rect=(0, 1000, 1500, 1900), offscreen=True),
    ]
    assert player_area(page) == PLAYER
    assert player_frame(page) == 2
    assert player_frame(page[4:]) is None  # the player is in the main page
    assert player_area(page[:1]) == (0, 0, 1500, 900)
    assert player_area([]) is None and player_frame([]) is None
