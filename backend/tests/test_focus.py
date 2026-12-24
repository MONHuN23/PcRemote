"""Text-field focus detection: classification table + FocusWatcher with a fake probe."""
from __future__ import annotations

import queue
import threading
import time

import pytest

from pcremote.focus import (
    UIA_COMBOBOX,
    UIA_DOCUMENT,
    UIA_EDIT,
    FocusInfo,
    FocusWatcher,
    is_text_input,
)

UIA_BUTTON, UIA_PANE, UIA_LIST_ITEM = 50000, 50033, 50007

EDIT = FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=False)
PAGE = FocusInfo(UIA_DOCUMENT, value_pattern=True, value_read_only=True)
BUTTON = FocusInfo(UIA_BUTTON)


@pytest.mark.parametrize("info,expected", [
    (EDIT, True),                                                          # <input>, Notepad
    (FocusInfo(UIA_EDIT), True),                                           # edit without ValuePattern
    (FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=True), False),  # read-only box
    (FocusInfo(UIA_EDIT, is_enabled=False), False),
    (PAGE, False),                                                         # web page body
    (FocusInfo(UIA_DOCUMENT, value_pattern=True, value_read_only=False), True),  # contenteditable
    (FocusInfo(UIA_DOCUMENT, has_caret=True), True),                       # Word
    (FocusInfo(UIA_DOCUMENT), False),
    (FocusInfo(UIA_COMBOBOX, value_pattern=True, value_read_only=False), True),  # Google search
    (FocusInfo(UIA_COMBOBOX, value_pattern=True, value_read_only=True), False),  # <select>
    (BUTTON, False),
    (FocusInfo(UIA_LIST_ITEM), False),
    (FocusInfo(UIA_PANE, has_caret=True), True),                           # legacy app, caret only
    (FocusInfo(None, has_caret=True), True),                               # UIA unavailable
    (FocusInfo(None), False),
])
def test_is_text_input(info: FocusInfo, expected: bool) -> None:
    assert is_text_input(info) is expected


class FakeProbe:
    """Reports whatever ``focus`` currently is; ``None`` simulates a failed query."""

    def __init__(self, focus: FocusInfo | None = BUTTON) -> None:
        self.focus = focus
        self.script: list[FocusInfo] = []  # one-shot answers, used before ``focus``
        self.queries = 0
        self.detailed: list[bool] = []  # the ``detailed`` flag of each query
        self.closed = threading.Event()
        self.thread: threading.Thread | None = None

    def query(self, detailed: bool = False) -> FocusInfo | None:
        self.thread = threading.current_thread()
        self.queries += 1
        self.detailed.append(detailed)
        if self.script:
            return self.script.pop(0)
        if isinstance(self.focus, Exception):
            raise self.focus
        return self.focus

    def close(self) -> None:
        self.closed.set()


DELAYS = (0.0, 0.03, 0.06)


@pytest.fixture
def watcher():
    made: list[FocusWatcher] = []

    def factory(probe: FakeProbe, delays: tuple[float, ...] = DELAYS):
        results: queue.Queue[bool] = queue.Queue()
        w = FocusWatcher(lambda: probe, lambda value, _intent: results.put(value), delays=delays)
        w.start()
        made.append(w)
        return w, results

    yield factory
    for w in made:
        w.stop()


def settle(w: FocusWatcher) -> None:
    """Wait until the current schedule has been fully sampled."""
    deadline = time.monotonic() + 2
    while time.monotonic() < deadline:
        with w._cond:
            if not w._schedule:
                break
        time.sleep(0.005)
    time.sleep(0.03)


def drain(results: queue.Queue[bool]) -> list[bool]:
    out = []
    while True:
        try:
            out.append(results.get_nowait())
        except queue.Empty:
            return out


def test_reports_text_field_after_click(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    w.trigger(click=True)
    assert results.get(timeout=2) is True
    settle(w)
    assert drain(results) == []  # one report, not one per sample
    assert probe.thread is not threading.current_thread()  # probing is off the caller's thread


def test_no_reports_without_trigger(watcher) -> None:
    probe = FakeProbe(EDIT)
    _w, results = watcher(probe)
    time.sleep(0.1)
    assert probe.queries == 0 and drain(results) == []


def test_false_needs_two_samples_or_end_of_schedule(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    w.trigger(click=True)
    assert results.get(timeout=2) is True
    settle(w)
    probe.focus = PAGE
    w.trigger(click=True)
    assert results.get(timeout=2) is False
    settle(w)
    assert drain(results) == []


def test_single_sample_schedule_reports_false(watcher) -> None:
    w, results = watcher(FakeProbe(BUTTON), delays=(0.0,))
    w.trigger()
    assert results.get(timeout=2) is False


def test_momentary_false_does_not_flicker(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    w.trigger(click=True)
    assert results.get(timeout=2) is True
    settle(w)

    probe.script = [PAGE]  # focus hops away for one sample during the next schedule
    w.trigger(click=False)
    settle(w)
    assert drain(results) == []  # stayed "text field" throughout


def test_click_reasserts_true_but_keys_do_not(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    w.trigger(click=True)
    assert results.get(timeout=2) is True
    settle(w)
    w.trigger(click=False)  # e.g. typing arrows in the same field
    settle(w)
    assert drain(results) == []
    w.trigger(click=True)  # clicking the field again reopens the phone keyboard
    assert results.get(timeout=2) is True
    settle(w)
    assert drain(results) == []


def test_late_focus_is_caught_by_later_sample(watcher) -> None:
    probe = FakeProbe(BUTTON)
    w, results = watcher(probe, delays=(0.0, 0.05, 0.15))
    w.trigger(click=True)
    time.sleep(0.08)  # page "loads" and focuses its search box after the click
    probe.focus = EDIT
    got = [results.get(timeout=2), results.get(timeout=2)]
    assert got == [False, True]


def test_failed_queries_are_skipped(watcher) -> None:
    probe = FakeProbe(None)
    w, results = watcher(probe)
    w.trigger(click=True)
    settle(w)
    probe.focus = RuntimeError("UIA timeout")  # type: ignore[assignment]
    w.trigger(click=True)
    settle(w)
    assert probe.queries >= 6 and drain(results) == []


def test_reset_forgets_state(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    w.trigger(click=False)
    assert results.get(timeout=2) is True
    settle(w)
    w.reset()  # new session: the new phone must hear about the focused field
    w.trigger(click=False)
    assert results.get(timeout=2) is True


def test_stop_closes_probe_and_survives_factory_failure() -> None:
    probe = FakeProbe(EDIT)
    w = FocusWatcher(lambda: probe, lambda _v, _i: None, delays=DELAYS)
    w.start()
    w.trigger(click=True)
    settle(w)
    w.stop()
    assert probe.closed.wait(2)

    def broken() -> FakeProbe:
        raise OSError("no COM here")

    w2 = FocusWatcher(broken, lambda _v, _i: None)
    w2.start()
    w2.trigger(click=True)  # must not raise
    w2.stop()


def test_callback_errors_do_not_kill_watcher() -> None:
    calls: list[bool] = []

    def flaky(v: bool, _intent: str | None) -> None:
        calls.append(v)
        if len(calls) == 1:
            raise RuntimeError("boom")

    probe = FakeProbe(EDIT)
    w = FocusWatcher(lambda: probe, flaky, delays=DELAYS)
    w.start()
    try:
        w.trigger(click=True)
        settle(w)
        w.trigger(click=True)
        settle(w)
        assert calls == [True, True]
    finally:
        w.stop()


def test_bad_delays_rejected() -> None:
    with pytest.raises(ValueError):
        FocusWatcher(FakeProbe, lambda _v, _i: None, delays=())
    with pytest.raises(ValueError):
        FocusWatcher(FakeProbe, lambda _v, _i: None, delays=(-1.0,))


# ---- M5.1: popup intent ("open" / "hint") ----------------------------------------

FIELD_RECT = (100, 200, 500, 240)
WEB_FIELD = FocusInfo(UIA_EDIT, value_pattern=True, value_read_only=False,
                      rect=FIELD_RECT, framework_id="Chrome")


class DetailProbe(FakeProbe):
    """Like the real probe: rect/framework only for detailed queries."""

    def query(self, detailed: bool = False) -> FocusInfo | None:
        info = super().query(detailed)
        if info is not None and not detailed:
            info = FocusInfo(info.control_type, info.is_enabled, info.value_pattern,
                             info.value_read_only, info.has_caret)
        return info


@pytest.fixture
def iwatcher():
    made: list[FocusWatcher] = []

    def factory(probe: FakeProbe, delays: tuple[float, ...] = DELAYS):
        results: queue.Queue[tuple[bool, str | None]] = queue.Queue()
        w = FocusWatcher(lambda: probe, lambda v, i: results.put((v, i)), delays=delays)
        w.start()
        made.append(w)
        return w, results

    yield factory
    for w in made:
        w.stop()


def test_click_inside_field_opens(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(click=True, point=(300, 220))
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    assert probe.detailed and all(probe.detailed)


def test_script_focus_after_button_click_is_hint(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(click=True, point=(20, 20))  # ChatGPT sidebar button
    assert results.get(timeout=2) == (True, "hint")
    settle(w)
    assert drain(results) == []


def test_autofocus_after_key_is_hint_and_skips_detail(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger()  # Enter -> new page focuses its search box
    assert results.get(timeout=2) == (True, "hint")
    settle(w)
    assert probe.detailed and not any(probe.detailed)


def test_shortcut_opens_and_reasserts(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(shortcut=True)
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    w.trigger(shortcut=True)  # Ctrl+L again after the user closed the phone keyboard
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    assert not any(probe.detailed)


def test_manual_mode_only_hints(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(click=True, point=(300, 220), smart=False)
    assert results.get(timeout=2) == (True, "hint")
    settle(w)
    assert not any(probe.detailed)  # manual never reads rectangles


def test_later_open_upgrades_earlier_hint(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(click=True, point=(20, 20))
    assert results.get(timeout=2) == (True, "hint")
    settle(w)
    w.trigger(click=True, point=(300, 220))  # now really into the field
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    w.trigger()  # a key in the same field: no downgrade, no repeat
    settle(w)
    assert drain(results) == []


def test_key_does_not_downgrade_pending_click(iwatcher) -> None:
    probe = DetailProbe(BUTTON)
    w, results = iwatcher(probe, delays=(0.05, 0.1, 0.15))
    w.trigger(click=True, point=(300, 220))
    w.trigger()  # e.g. a fast arrow right after the click, before the first sample
    probe.focus = WEB_FIELD
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    assert drain(results) == []


def test_false_has_no_intent(iwatcher) -> None:
    probe = DetailProbe(WEB_FIELD)
    w, results = iwatcher(probe)
    w.trigger(click=True, point=(300, 220))
    assert results.get(timeout=2) == (True, "open")
    settle(w)
    probe.focus = PAGE
    w.trigger(click=True, point=(5, 5))
    assert results.get(timeout=2) == (False, None)


def test_failed_probe_start_is_retried_on_later_triggers() -> None:
    now = 0.0
    attempts: list[float] = []
    results: queue.Queue[bool] = queue.Queue()

    def factory() -> FakeProbe:
        attempts.append(now)
        if len(attempts) < 3:
            raise OSError("Windows is still starting")
        return FakeProbe(EDIT)

    w = FocusWatcher(factory, lambda value, _i: results.put(value), delays=(0.0,),
                     retry_delays=(5.0, 15.0), clock=lambda: now)
    w.start()
    try:
        assert attempts == []  # nothing is created before it is needed
        for now in (1.0, 5.9, 6.0, 20.9, 21.0):  # noqa: B020
            w.trigger(click=True)
            settle(w)
        assert attempts == [1.0, 6.0, 21.0]
        assert drain(results) == [True]
    finally:
        w.stop()


def test_probe_without_ui_automation_is_recreated_once() -> None:
    now = 0.0
    probes: list[FakeProbe] = []

    def factory() -> FakeProbe:
        probes.append(FakeProbe(EDIT))
        probes[-1].degraded = True  # type: ignore[attr-defined]
        return probes[-1]

    w = FocusWatcher(factory, lambda *_: None, delays=(0.0,), retry_delays=(5.0,), clock=lambda: now)
    w.start()
    try:
        for now, count in ((1.0, 1), (5.0, 1), (6.0, 2), (60.0, 2)):  # noqa: B020
            w.trigger(click=True)
            settle(w)
            assert len(probes) == count
        assert probes[0].closed.is_set() and not probes[1].closed.is_set()
    finally:
        w.stop()


def test_query_now_answers_or_gives_up(watcher) -> None:
    probe = FakeProbe(EDIT)
    w, results = watcher(probe)
    assert w.query_now(2) == EDIT
    assert probe.thread is not threading.current_thread() and drain(results) == []
    gate = threading.Event()
    probe.query = lambda detailed=False: gate.wait(5) and None  # type: ignore[method-assign]
    start = time.monotonic()
    assert w.query_now(0.05) is None
    assert time.monotonic() - start < 1
    gate.set()
    w.stop()
    assert w.query_now(1) is None
