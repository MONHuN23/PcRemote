"""Text-field focus detection: pure classification + a background watcher thread.

After the phone clicks or presses a key, the watcher asks a ``FocusProbe`` (on
Windows: UI Automation + system caret, see ``win32_focus.py``) what has keyboard
focus a few times over the next second, and reports ``True``/``False`` through a
callback whenever "a text field is focused" changes. The server turns that into
the server -> client ``focus`` message so the phone can open its keyboard.

All probe calls run on the watcher's own thread: cross-process UI Automation
calls can take milliseconds (or block on a hung app) and must never stall the
asyncio loop.
"""
from __future__ import annotations

import logging
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

log = logging.getLogger("pcremote.focus")

# UI Automation control type ids (UIAutomationClient.h)
UIA_COMBOBOX = 50003
UIA_EDIT = 50004
UIA_DOCUMENT = 50030

# Seconds after a trigger at which focus is sampled. Apps (and web pages) need
# a moment to move focus after a click, so one sample is not enough.
DEFAULT_CHECK_DELAYS: tuple[float, ...] = (0.15, 0.45, 1.2)


@dataclass(frozen=True)
class FocusInfo:
    """What the probe saw. ``control_type`` is None when UI Automation gave nothing."""

    control_type: int | None = None
    is_enabled: bool = True
    value_pattern: bool = False
    value_read_only: bool = True
    has_caret: bool = False


def is_text_input(info: FocusInfo) -> bool:
    """True when the focused element accepts typed text."""
    if not info.is_enabled:
        return False
    ct = info.control_type
    if ct == UIA_EDIT:
        # Plain edit boxes, browser <input>/<textarea>, address bars. A read-only
        # one (e.g. a log viewer) reports ValuePattern.IsReadOnly = true.
        return not (info.value_pattern and info.value_read_only)
    if ct in (UIA_DOCUMENT, UIA_COMBOBOX):
        # Web pages are Documents too, but read-only; search boxes such as
        # Google's are role=combobox with a writable value.
        if info.value_pattern:
            return not info.value_read_only
        return info.has_caret  # e.g. Word: no ValuePattern, but a blinking caret
    # Unknown/other element (or UI Automation unavailable): a system caret in
    # the foreground window is the classic Win32 "text is being edited" signal.
    return info.has_caret


class FocusProbe(Protocol):
    def query(self) -> FocusInfo | None:
        """Inspect the current keyboard focus; None when nothing could be read."""

    def close(self) -> None: ...


class FocusWatcher:
    """Samples focus after triggers on a daemon thread and reports changes.

    * ``trigger(click=...)`` (re)starts a sampling schedule; triggers arriving
      faster than the first delay (held Backspace, fast arrows) just push it back.
    * ``True`` is reported as soon as it is seen. After a *click* it is reported
      even if unchanged, so clicking into the same field reopens a keyboard the
      user closed on the phone.
    * ``False`` is reported only once two samples agree (or on the last sample),
      so a momentary focus hop during a click does not close the phone keyboard.
    """

    def __init__(
        self,
        probe_factory: Callable[[], FocusProbe],
        on_result: Callable[[bool], None],
        *,
        delays: tuple[float, ...] = DEFAULT_CHECK_DELAYS,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        if not delays or any(d < 0 for d in delays):
            raise ValueError("delays must be a non-empty tuple of non-negative seconds")
        self._probe_factory = probe_factory
        self._on_result = on_result
        self._delays = tuple(sorted(delays))
        self._clock = clock
        self._cond = threading.Condition()
        self._schedule: list[float] = []
        self._assert_true = False  # a click is waiting for its "True" re-assert
        self._prev_sample: bool | None = None  # previous sample of this schedule
        self._last: bool | None = None  # last value reported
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

    def trigger(self, *, click: bool = False) -> None:
        """Called from the asyncio thread after phone input; never blocks for long."""
        with self._cond:
            now = self._clock()
            self._schedule = [now + d for d in self._delays]
            self._prev_sample = None
            if click:
                self._assert_true = True
            self._cond.notify_all()

    def reset(self) -> None:
        """Forget state (new/ended session): the next sample is reported as-is."""
        with self._cond:
            self._schedule = []
            self._assert_true = False
            self._prev_sample = None
            self._last = None
            self._gen += 1

    # -- worker thread ---------------------------------------------------------

    def _next_due(self) -> int | None:
        """Wait until a sample is due; return the generation, or None when stopped."""
        with self._cond:
            while not self._stopped:
                if self._schedule:
                    wait = self._schedule[0] - self._clock()
                    if wait <= 0:
                        self._schedule.pop(0)
                        return self._gen
                    self._cond.wait(wait)
                else:
                    self._cond.wait()
            return None

    def _decide(self, sample: bool) -> bool:
        """Update state for one sample; True if it must be reported. Lock held."""
        last_of_schedule = not self._schedule
        prev, self._prev_sample = self._prev_sample, sample
        report = False
        if sample:
            report = self._last is not True or self._assert_true
            self._assert_true = False
        elif self._last is not False and (prev is False or last_of_schedule):
            report = True
        if last_of_schedule:
            self._assert_true = False
        if report:
            self._last = sample
        return report

    def _run(self) -> None:
        try:
            probe = self._probe_factory()
        except Exception as exc:
            log.warning("text-field focus detection unavailable: %s", exc)
            return
        log.info("text-field focus detection active")
        try:
            while True:
                gen = self._next_due()
                if gen is None:
                    return
                try:
                    info = probe.query()
                except Exception:
                    log.debug("focus probe failed", exc_info=True)
                    info = None
                if info is None:
                    continue
                sample = is_text_input(info)
                with self._cond:
                    if gen != self._gen or self._stopped:
                        continue
                    report = self._decide(sample)
                if report:
                    log.debug("text field focused: %s (%s)", sample, info)
                    try:
                        self._on_result(sample)
                    except Exception:
                        log.exception("focus callback failed")
        finally:
            try:
                probe.close()
            except Exception:
                log.debug("focus probe close failed", exc_info=True)
