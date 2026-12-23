"""Text-field focus detection: pure classification + a background watcher thread.

After the phone clicks or presses a key, the watcher asks a ``FocusProbe`` (on
Windows: UI Automation + system caret, see ``win32_focus.py``) what has keyboard
focus a few times over the next second, and reports ``True``/``False`` (plus an
``"open"``/``"hint"`` intent for ``True``, see ``focus_rules.py``) through a
callback whenever "a text field is focused" changes. The server turns that into
the server -> client ``focus`` message so the phone can open its keyboard.

All probe calls run on the watcher's own thread: cross-process UI Automation
calls can take milliseconds (or block on a hung app) and must never stall the
asyncio loop.
"""
from __future__ import annotations

import logging
import math
import threading
import time
from collections.abc import Callable
from concurrent.futures import CancelledError, Future
from typing import Protocol

from .focus_rules import (  # re-exported: tests and older imports use pcremote.focus
    TRIGGER_CLICK,
    TRIGGER_KEY,
    TRIGGER_SHORTCUT,
    UIA_COMBOBOX,
    UIA_DOCUMENT,
    UIA_EDIT,
    FocusInfo,
    Trigger,
    is_text_input,
    popup_intent,
)
from .protocol import FOCUS_INTENT_OPEN

__all__ = [
    "DEFAULT_CHECK_DELAYS",
    "UIA_COMBOBOX",
    "UIA_DOCUMENT",
    "UIA_EDIT",
    "FocusInfo",
    "FocusProbe",
    "FocusWatcher",
    "Trigger",
    "is_text_input",
]

log = logging.getLogger("pcremote.focus")

# Seconds after a trigger at which focus is sampled. Apps (and web pages) need
# a moment to move focus after a click, so one sample is not enough.
DEFAULT_CHECK_DELAYS: tuple[float, ...] = (0.15, 0.45, 1.2)

# Seconds to wait after a failed probe start (e.g. Windows is still signing in);
# the last one repeats. The next trigger after that tries again.
PROBE_RETRY_DELAYS: tuple[float, ...] = (5.0, 15.0, 60.0)

# on_result(text_input, intent): intent is "open"/"hint" for True, None for False.
FocusCallback = Callable[[bool, str | None], None]


class FocusProbe(Protocol):
    def query(self, detailed: bool = False) -> FocusInfo | None:
        """Inspect the current keyboard focus; None when nothing could be read.

        ``detailed`` also reads the element's rectangle and UIA framework id.
        """

    def close(self) -> None: ...


class FocusWatcher:
    """Samples focus after triggers on a daemon thread and reports changes.

    * ``trigger(...)`` (re)starts a sampling schedule; triggers arriving faster
      than the first delay (held Backspace, fast arrows) just push it back. A
      plain key never downgrades a pending click/shortcut trigger.
    * ``True`` is reported with an intent (``focus_rules.popup_intent``) as soon
      as it is seen. After a click/shortcut it is reported even if unchanged, so
      clicking into the same field reopens a keyboard the user closed on the
      phone; a later ``"open"`` sample upgrades an earlier ``"hint"``.
    * ``False`` is reported only once two samples agree (or on the last sample),
      so a momentary focus hop during a click does not close the phone keyboard.
    * The probe is created by the first trigger, so a watcher that is never
      triggered (``disabled`` mode) makes no UI Automation call at all.
    """

    def __init__(
        self,
        probe_factory: Callable[[], FocusProbe],
        on_result: FocusCallback,
        *,
        delays: tuple[float, ...] = DEFAULT_CHECK_DELAYS,
        retry_delays: tuple[float, ...] = PROBE_RETRY_DELAYS,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        if not delays or any(d < 0 for d in delays):
            raise ValueError("delays must be a non-empty tuple of non-negative seconds")
        self._probe_factory = probe_factory
        self._on_result = on_result
        self._delays = tuple(sorted(delays))
        self._retry_delays = retry_delays
        self._clock = clock
        self._probe: FocusProbe | None = None  # watcher thread only, like the next two
        self._probe_failures = 0
        self._probe_retry_at = 0.0
        self._probe_upgrade_at: float | None = None  # when to retry a degraded probe, once
        self._question: Future[FocusInfo | None] | None = None  # from query_now()
        self._cond = threading.Condition()
        self._schedule: list[float] = []
        self._assert_true = False  # a click is waiting for its "True" re-assert
        self._prev_sample: bool | None = None  # previous sample of this schedule
        self._last: bool | None = None  # last value reported
        self._last_intent: str | None = None  # intent of the last reported True
        self._trigger = Trigger()  # what started the current schedule
        self._gen = 0  # bumped by reset(); drops samples taken before it
        self._stopped = False
        self._thread: threading.Thread | None = None

    def start(self) -> None:
        if self._thread is not None:
            return
        self._thread = threading.Thread(target=self._run, name="pcremote-focus", daemon=True)
        self._thread.start()

    def stop(self, timeout: float = 2.0) -> None:
        with self._cond:
            self._stopped = True
            self._cond.notify_all()
        if self._thread is not None:
            self._thread.join(timeout)
            self._thread = None

    def trigger(self, *, click: bool = False, shortcut: bool = False,
                point: tuple[int, int] | None = None, smart: bool = True) -> None:
        """Called from the asyncio thread after phone input; never blocks for long.

        ``point`` is the cursor position of a click (physical pixels), ``smart``
        False (``manual`` mode) makes every text field a hint.
        """
        kind = TRIGGER_CLICK if click else TRIGGER_SHORTCUT if shortcut else TRIGGER_KEY
        trig = Trigger(kind, point if click else None, smart)
        with self._cond:
            if trig.causal:
                self._assert_true = True
            elif self._schedule and self._trigger.causal:
                # keep the pending click/shortcut's meaning (but don't re-arm its assert)
                trig = Trigger(self._trigger.kind, self._trigger.point, smart)
            self._trigger = trig
            now = self._clock()
            self._schedule = [now + d for d in self._delays]
            self._prev_sample = None
            self._cond.notify_all()

    def reset(self) -> None:
        """Forget state (new/ended session): the next sample is reported as-is."""
        with self._cond:
            self._schedule = []
            self._assert_true = False
            self._prev_sample = None
            self._last = None
            self._last_intent = None
            self._trigger = Trigger()
            self._gen += 1

    def query_now(self, timeout: float) -> FocusInfo | None:
        """What has the keyboard focus right now? Blocks; None if unknown or too slow."""
        question: Future[FocusInfo | None] = Future()
        with self._cond:
            if self._stopped or self._thread is None:
                return None
            if self._question is not None:
                self._question.cancel()
            self._question = question
            self._cond.notify_all()
        try:
            return question.result(timeout)
        except (TimeoutError, CancelledError):
            question.cancel()
            return None

    # -- worker thread ---------------------------------------------------------

    def _next_due(self) -> tuple[int, Trigger] | Future[FocusInfo | None] | None:
        """Wait for work: a due sample as (generation, trigger), a ``query_now`` question,
        or None when stopped."""
        with self._cond:
            while not self._stopped:
                if self._question is not None:
                    question, self._question = self._question, None
                    return question
                if self._schedule:
                    wait = self._schedule[0] - self._clock()
                    if wait <= 0:
                        self._schedule.pop(0)
                        return self._gen, self._trigger
                    self._cond.wait(wait)
                else:
                    self._cond.wait()
            return None

    def _decide(self, sample: bool, intent: str | None) -> bool:
        """Update state for one sample; True if it must be reported. Lock held."""
        last_of_schedule = not self._schedule
        prev, self._prev_sample = self._prev_sample, sample
        report = False
        if sample:
            report = (self._last is not True or self._assert_true
                      or (intent == FOCUS_INTENT_OPEN and self._last_intent != FOCUS_INTENT_OPEN))
            self._assert_true = False
        elif self._last is not False and (prev is False or last_of_schedule):
            report = True
        if last_of_schedule:
            self._assert_true = False
        if report:
            self._last = sample
            self._last_intent = intent
        return report

    def _probe_failed(self) -> None:
        delays = self._retry_delays
        self._probe_retry_at = self._clock() + delays[min(self._probe_failures, len(delays) - 1)]
        self._probe_failures += 1

    def _query(self, detailed: bool) -> FocusInfo | None:
        """Ask the probe, creating it first if needed. None when nothing could be read."""
        first = self._probe is None and self._probe_upgrade_at is None
        if self._probe_upgrade_at is not None and self._clock() >= self._probe_upgrade_at:
            self._close_probe()
            self._probe_upgrade_at = math.inf
        if self._probe is None:
            if self._probe_failures and self._clock() < self._probe_retry_at:
                return None
            try:
                self._probe = self._probe_factory()
            except Exception as exc:
                self._probe_failed()
                log.warning("text-field focus detection unavailable: %s", exc)
                return None
            log.info("text-field focus detection active")
            if first and getattr(self._probe, "degraded", False):
                self._probe_upgrade_at = self._clock() + self._retry_delays[0]
        try:
            return self._probe.query(detailed)
        except Exception:
            log.debug("focus probe failed", exc_info=True)
            return None

    def _close_probe(self) -> None:
        probe, self._probe = self._probe, None
        if probe is not None:
            try:
                probe.close()
            except Exception:
                log.debug("focus probe close failed", exc_info=True)

    def _run(self) -> None:
        try:
            while True:
                due = self._next_due()
                if due is None:
                    return
                if isinstance(due, Future):
                    if due.set_running_or_notify_cancel():
                        due.set_result(self._query(False))
                    continue
                gen, trig = due
                info = self._query(trig.needs_detail)
                if info is None:
                    continue
                sample = is_text_input(info)
                intent = popup_intent(info, trig) if sample else None
                with self._cond:
                    if gen != self._gen or self._stopped:
                        continue
                    report = self._decide(sample, intent)
                if report:
                    log.debug("text field focused: %s %s (%s, %s)", sample, intent, trig, info)
                    try:
                        self._on_result(sample, intent)
                    except Exception:
                        log.exception("focus callback failed")
        finally:
            self._close_probe()
