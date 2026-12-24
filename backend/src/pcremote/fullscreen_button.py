"""Find a web player's own fullscreen button among the elements of a page.

Works on plain data, without Windows and without rules for single sites. The rules come from
the button names and classes of common web players (M7.10 in ``IMPLEMENTATION_PLAN.md``).
Chromium puts the HTML ``class`` in UI Automation's ClassName and the ``id`` in AutomationId.
"""
from __future__ import annotations

import re
from collections.abc import Callable, Sequence
from dataclasses import dataclass

Rect = tuple[int, int, int, int]  # left, top, right, bottom

BUTTON, GROUP, CUSTOM, DOCUMENT = 50000, 50026, 50025, 50030
# Control type -> points lost. Everything else is never a button.
_COST = {BUTTON: 0, 50002: 1, 50005: 1, 50006: 1, 50007: 1, 50011: 1, 50020: 1,  # check box, link,
         GROUP: 2, CUSTOM: 2}  # image, list item, menu item, text
PAGE_ID = "RootWebArea"  # AutomationId of every page, embedded ones included
MAX_NAME = 60
MIN_PLAYER = (200, 110)

_NAME = re.compile(
    r"full[ -]?screen|teljes képerny|vollbild|plein écran|pantalla completa|schermo intero"
    r"|tela cheia|pełny ekran|полноэкран|полный экран|全屏|全画面", re.IGNORECASE)
_NOT_NAME = re.compile(  # "web fullscreen" only fills the browser tab
    r"exit|leave|close|kilép|bezár|beenden|quitter|salir|web[ -]?full|网页", re.IGNORECASE)
_CLASS = re.compile(r"full[-_]?scr", re.IGNORECASE)
# These can also mean "full width", so they only count inside the player.
_WEAK_CLASS = re.compile(
    r"(?:^|[-_])fulls(?:$|[-_])|(?:btn|button|icon|control|toggle|expand)[-_]?full(?:$|[-_])"
    r"|(?:^|[-_])full[-_]?(?:btn|button|icon|toggle|switch)|(?:^|[-_])fs[-_]?(?:btn|button|icon)",
    re.IGNORECASE)
_NOT_CLASS = re.compile(
    r"w-full|h-full|rounded-full|full-?width|full-?name|full-?bleed|web[-_]?full|css[-_]?full"
    r"|theat|tooltip|exit", re.IGNORECASE)
_PLAYER = re.compile(r"video|player|vjs|jw|media|embed", re.IGNORECASE)


@dataclass(frozen=True)
class Element:
    """One element of a page, in document order."""

    kind: int  # UI Automation control type
    name: str = ""
    classes: str = ""
    id: str = ""
    help: str = ""  # HelpText and FullDescription
    rect: Rect | None = None
    offscreen: bool = False


def _size(rect: Rect | None) -> tuple[int, int]:
    return (rect[2] - rect[0], rect[3] - rect[1]) if rect is not None else (0, 0)


def center(rect: Rect) -> tuple[int, int]:
    return (rect[0] + rect[2]) // 2, (rect[1] + rect[3]) // 2


def _inside(rect: Rect | None, point: tuple[int, int]) -> bool:
    return rect is not None and rect[0] <= point[0] < rect[2] and rect[1] <= point[1] < rect[3]


def _score(e: Element) -> tuple[int, bool] | None:
    """(points, only a class that may mean "full width"); None = not a fullscreen button."""
    cost = _COST.get(e.kind)
    width, height = _size(e.rect)
    if cost is None or len(e.name) > MAX_NAME or (width >= MIN_PLAYER[0] and height >= MIN_PLAYER[1]):
        return None
    text = f"{e.name} {e.help}"
    if _NOT_NAME.search(text):
        return None
    named = _NAME.search(text) is not None
    tokens = [t for t in f"{e.classes} {e.id}".split() if not _NOT_CLASS.search(t)]
    strong = any(map(_CLASS.search, tokens))
    weak = not strong and any(map(_WEAK_CLASS.search, tokens))
    if not (strong or weak or (named and e.kind == BUTTON)):
        return None  # a link named "Fullscreen tips" is no button
    return 4 * named + 3 * (strong or weak) - cost, weak and not named


def fullscreen_buttons(elements: Sequence[Element], player: Callable[[], Rect | None]) -> list[int]:
    """Indexes of the likely fullscreen buttons, best first.

    ``player`` gives the player's area. It costs a second search, so it is only called if a weak
    class or a tie needs it.
    """
    found = [(i, *s) for i, e in enumerate(elements) if (s := _score(e)) is not None]
    if len(found) > 1 or any(weak for *_, weak in found):
        area = player()
        inside = {i: area is not None and (r := elements[i].rect) is not None and _inside(area, center(r))
                  for i, *_ in found}
        found = [f for f in found if inside[f[0]] or not f[2]]
        found.sort(key=lambda f: (-f[1], elements[f[0]].offscreen, not inside[f[0]]))
    return [i for i, *_ in found]


def player_area(elements: Sequence[Element]) -> Rect | None:
    """Where the player is, from the raw view of the page: the largest player-like box."""
    best: tuple[bool, int] = (False, 0)
    area = None
    for e in elements:
        width, height = _size(e.rect)
        if (e.offscreen or e.kind not in (GROUP, CUSTOM, DOCUMENT) or width < MIN_PLAYER[0]
                or height < MIN_PLAYER[1] or not 0.9 <= width / height <= 2.7):
            continue
        rank = (_PLAYER.search(f"{e.classes} {e.id} {e.name}") is not None, width * height)
        if rank > best:
            best, area = rank, e.rect
    return area


def player_frame(elements: Sequence[Element]) -> int | None:
    """Index of the outermost embedded page around the player; None = it is in the main page."""
    area = player_area(elements)
    if area is None:
        return None
    return next((i for i, e in enumerate(elements) if e.kind == DOCUMENT and e.id == PAGE_ID
                 and not e.offscreen and _inside(e.rect, center(area))), None)
