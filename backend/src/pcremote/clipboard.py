"""Single-flight, explicit plain-text clipboard operations."""
from __future__ import annotations

import asyncio
import threading
import time
from collections.abc import Callable
from typing import Protocol

from .protocol import (
    ClipboardGetMessage, ClipboardResultMessage, ClipboardSetMessage, clipboard_text,
)

Allowed = Callable[[], bool]


class Clipboard(Protocol):
    def read(self, allowed: Allowed) -> str: ...
    def write(self, text: str, allowed: Allowed) -> None: ...


class MemoryClipboard:
    def __init__(self) -> None:
        self.text = ""

    def read(self, allowed: Allowed) -> str:
        return self.text

    def write(self, text: str, allowed: Allowed) -> None:
        if allowed():
            self.text = text


class ClipboardWorker:
    timeout = 2.0
    # The Windows clipboard is process-external. Keep the guard across GUI restarts.
    _busy = threading.Lock()

    def __init__(self, provider: Clipboard) -> None:
        self.provider = provider

    async def execute(
        self, msg: ClipboardGetMessage | ClipboardSetMessage, allowed: Allowed
    ) -> ClipboardResultMessage:
        rid = msg.request_id
        loop = asyncio.get_running_loop()
        done: asyncio.Future[ClipboardResultMessage] = loop.create_future()
        deadline = time.monotonic() + self.timeout
        cancelled = threading.Event()

        def valid() -> bool:
            return not cancelled.is_set() and time.monotonic() < deadline and allowed()

        def finish(reply: ClipboardResultMessage) -> None:
            if not done.done():
                done.set_result(reply)

        def run() -> None:
            try:
                if not valid():
                    return
                text = None
                if isinstance(msg, ClipboardGetMessage):
                    text = clipboard_text(self.provider.read(valid))
                else:
                    self.provider.write(msg.text, valid)
                reply = ClipboardResultMessage(rid, "ok", text)
            except ValueError as exc:
                code = str(exc)
                if code not in ("empty", "not_text", "too_large", "busy"):
                    code = "failed"
                reply = ClipboardResultMessage(rid, code)
            except Exception:
                reply = ClipboardResultMessage(rid, "failed")
            finally:
                self._busy.release()
            if valid():
                try:
                    loop.call_soon_threadsafe(finish, reply)
                except RuntimeError:
                    pass  # loop closed during restart

        if not self._busy.acquire(blocking=False):
            return ClipboardResultMessage(rid, "busy")
        try:
            threading.Thread(target=run, daemon=True, name="clipboard").start()
        except RuntimeError:
            self._busy.release()
            return ClipboardResultMessage(rid, "failed")
        try:
            return await asyncio.wait_for(done, self.timeout)
        except TimeoutError:
            return ClipboardResultMessage(rid, "failed")
        finally:
            cancelled.set()
