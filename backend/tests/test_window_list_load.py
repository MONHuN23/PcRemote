"""The pointer stays smooth while the window list and its icons are fetched (M9.1, R9-W step 5).

A phone on its own thread moves the mock cursor 120 times a second. The bounds are loose, because a
shared runner is no PC. ``pytest -s`` prints what was measured (docs/backend/window-list.md).
"""
from __future__ import annotations

import asyncio
import json
import statistics
import threading
import time
from dataclasses import dataclass, field

import pytest

from pcremote.app_icons import IconStore, sample_icon
from pcremote.server import PcRemoteServer
from test_remote_route import HOME, Factory, serve, ws  # noqa: F401
from test_server import login, mock
from test_window_list import config, desk, pc, until, window

HZ = 120
SECONDS = 2.0


@dataclass
class Trace:
    due: list[float] = field(default_factory=list)
    done: list[float] = field(default_factory=list)
    answers: list[tuple[str, float, int]] = field(default_factory=list)  # result, seconds, bytes
    icons: int = 0

    def line(self, name: str) -> str:
        delays = sorted((b - a) * 1000 for a, b in zip(self.due, self.done, strict=True))
        gap = max(b - a for a, b in zip(self.done, self.done[1:], strict=False)) * 1000
        lists = [seconds * 1000 for result, seconds, _ in self.answers if result == "ok"]
        return (f"{name}: {len(delays)} moves, p50 {statistics.median(delays):.2f} ms, p95 {self.p95:.2f} ms, "
                f"longest gap {gap:.1f} ms" + (f"; {len(lists)} lists, p50 {statistics.median(lists):.1f} ms, "
                f"{max(size for *_, size in self.answers)} bytes, {self.icons} icons" if lists else ""))

    @property
    def p95(self) -> float:
        delays = sorted(b - a for a, b in zip(self.due, self.done, strict=True))
        return delays[int(len(delays) * 0.95)] * 1000


async def _phone(srv: PcRemoteServer, trace: Trace, lists: bool) -> None:
    async with ws(srv, HOME) as conn:
        await login(conn)
        await conn.send('{"type":"mouse_button","button":"left","action":"down"}')
        asked, wanted, waiting = {"at": 0.0}, list[str](), 0

        async def ask() -> None:
            asked["at"] = time.perf_counter()
            await conn.send('{"type":"window_list_get","request_id":"l"}')

        async def read() -> None:
            nonlocal waiting
            async for raw in conn:
                msg = json.loads(raw)
                if msg["type"] == "icon":
                    trace.icons += 1
                    waiting -= 1
                elif msg["type"] == "window_list":
                    trace.answers.append((msg["result"], time.perf_counter() - asked["at"], len(raw.encode())))
                    wanted[:] = wanted or [row["icon_key"] for row in msg["windows"]]
                    await asyncio.sleep(0.01)
                    await ask()
                while waiting < 2 and wanted:  # as many at a time as the app asks for
                    waiting += 1
                    await conn.send(json.dumps({"type": "icon_get", "request_id": "i", "key": wanted.pop(0)}))

        reader = asyncio.create_task(read())
        if lists:
            await ask()
        start = time.perf_counter() + 0.05
        for n in range(int(HZ * SECONDS)):
            trace.due.append(start + n / HZ)
            await asyncio.sleep(max(trace.due[-1] - time.perf_counter(), 0))
            await conn.send('{"type":"move","dx":5,"dy":0,"dt":8}')
        await conn.send('{"type":"mouse_button","button":"left","action":"up"}')
        await asyncio.sleep(0.2)
        reader.cancel()


async def _measure(srv: PcRemoteServer, lists: bool) -> Trace:
    trace, move = Trace(), mock(srv).move_cursor_pixels

    def moved(dx: int, dy: int) -> None:
        trace.done.append(time.perf_counter())
        move(dx, dy)

    mock(srv).move_cursor_pixels = moved  # type: ignore[method-assign]
    await asyncio.to_thread(asyncio.run, _phone(srv, trace, lists))
    await until(lambda: not srv.sessions)
    buttons = [event[1:] for event in mock(srv).events if event[0] == "mouse_button"]
    assert buttons == [("left", "down"), ("left", "up")]  # neither lost nor late
    assert len(trace.done) == len(trace.due) == int(HZ * SECONDS)
    return trace


@pytest.mark.parametrize("scene", ["alone", "lists", "stuck"])
async def test_the_pointer_stays_smooth(serve: Factory, scene: str) -> None:  # noqa: F811
    def slow(path: str) -> bytes | None:
        time.sleep(0.1)
        return sample_icon(path)

    srv = await pc(serve, config(window_titles_enabled=True), *(
        window(n, f"Program {n}", title=f"Egy hosszabb ablakcím, {n}. " * 3) for n in range(1, 81)), icons=IconStore(slow))
    gate, scan = threading.Event(), desk(srv).scan
    if scene == "stuck":
        desk(srv).scan = lambda seconds: gate.wait(20) and scan(seconds)  # type: ignore[method-assign]
    trace = await _measure(srv, scene != "alone")
    gate.set()
    print("\n" + trace.line(scene))
    assert trace.p95 < 100
    if scene == "lists":
        assert {result for result, *_ in trace.answers} == {"ok"} and len(trace.answers) > 10 and trace.icons > 2
        assert abs(desk(srv).scans - len(trace.answers)) <= 1  # one pass for one answer
    if scene == "stuck":
        assert {result for result, *_ in trace.answers} <= {"failed", "busy"} and desk(srv).scans <= 1
