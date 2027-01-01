"""Power menu: protocol, command flow, lock state and the Win32 calls. Nothing here touches the real PC:
the Win32 tests use fake DLLs, and the live one only reads."""
from __future__ import annotations

import asyncio
import ctypes
import json
import sys
from collections.abc import AsyncIterator, Awaitable, Callable
from typing import Any

import pytest
from websockets.asyncio.client import ClientConnection, connect

from pcremote import power
from pcremote import win32_power as wp
from pcremote import win32_power_events as wpe
from pcremote.__main__ import build_power_provider, build_power_watcher_factory
from pcremote.config import ServerConfig
from pcremote.input_backend import LoggingMockInputController
from pcremote.power import MockPower, PowerControl
from pcremote.protocol import (
    AuthOkMessage,
    LockStateMessage,
    PowerMessage,
    PowerResultMessage,
    ProtocolError,
    parse_client_message,
    parse_server_message,
    serialize_client_message,
    serialize_server_message,
)
from pcremote.server import PcRemoteServer

ALL = ["lock", "sleep", "restart", "shutdown"]


# ---- protocol --------------------------------------------------------------------

@pytest.mark.parametrize("action", ALL)
def test_power_message_round_trip(action: str) -> None:
    msg = parse_client_message(json.dumps({"type": "power", "action": action}))
    assert msg == PowerMessage(action)
    assert parse_client_message(serialize_client_message(msg)) == msg


@pytest.mark.parametrize("bad", [{}, {"action": "hibernate"}, {"action": None}, {"action": ["lock"]}])
def test_bad_power_message(bad: dict[str, Any]) -> None:
    with pytest.raises(ProtocolError) as err:
        parse_client_message(json.dumps({"type": "power", **bad}))
    assert err.value.code == "INVALID_PAYLOAD"


def test_server_messages_round_trip() -> None:
    for msg in (PowerResultMessage("restart", "other_users"), LockStateMessage(True),
                AuthOkMessage("s", power=("lock", "shutdown"))):
        assert parse_server_message(serialize_server_message(msg)) == msg
    assert "power" not in json.loads(serialize_server_message(AuthOkMessage("s")))


# ---- server flow -----------------------------------------------------------------

class FakePower(MockPower):
    """Locked until told otherwise, with answers a test can change."""

    def __init__(self) -> None:
        super().__init__()
        self.offered = tuple(ALL)
        self.locked: bool | None = False
        self.locks = self.sleeps = True
        self.result = "ok"
        self.error: Exception | None = None

    def actions(self) -> tuple[str, ...]:
        return self.offered

    def is_locked(self) -> bool | None:
        return self.locked

    def lock(self) -> bool:
        self._note("lock")
        self.locked = self.locks
        return True

    def suspend(self) -> bool:
        super().suspend()
        return self.sleeps

    def end(self, restart: bool) -> str:
        super().end(restart)
        if self.error is not None:
            raise self.error
        return self.result


ServerFactory = Callable[..., Awaitable[PcRemoteServer]]


@pytest.fixture
async def make_server(monkeypatch: pytest.MonkeyPatch) -> AsyncIterator[ServerFactory]:
    monkeypatch.setattr(power, "LOCK_POLL_S", 0.02)
    monkeypatch.setattr(power, "LOCK_CONFIRM_S", 0.2)
    monkeypatch.setattr(power, "SLEEP_DELAY_S", 0.05)
    servers: list[PcRemoteServer] = []

    async def factory(provider: Any, **config: Any) -> PcRemoteServer:
        cfg = ServerConfig(**{"host": "127.0.0.1", "ws_port": 0, "auth_enabled": False, **config})
        srv = PcRemoteServer(cfg, LoggingMockInputController(), hostname="TEST-PC", power=provider)
        await srv.start()
        servers.append(srv)
        return srv

    yield factory
    for srv in servers:
        await srv.stop()


async def recv(ws: ClientConnection) -> dict[str, Any]:
    return json.loads(await asyncio.wait_for(ws.recv(), 5))


async def ask(ws: ClientConnection, action: str) -> None:
    await ws.send(json.dumps({"type": "power", "action": action}))


async def session(srv: PcRemoteServer, offers: list[str] | None = ALL) -> ClientConnection:
    ws = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    assert (await recv(ws))["type"] == "hello"
    assert (await recv(ws)).get("power") == offers
    return ws


@pytest.mark.parametrize("action", ["restart", "shutdown"])
@pytest.mark.parametrize("result", ["ok", "failed", "other_users"])
async def test_restart_and_shutdown_report_what_windows_said(
        make_server: ServerFactory, action: str, result: str) -> None:
    provider = FakePower()
    provider.result = result
    async with await session(await make_server(provider)) as ws:
        await ask(ws, action)
        assert await recv(ws) == {"type": "power_result", "action": action, "result": result}
    assert provider.calls == [action]


async def test_an_error_is_a_failure_and_the_next_command_works(make_server: ServerFactory) -> None:
    provider = FakePower()
    provider.error = OSError("no")
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "shutdown")
        assert (await recv(ws))["result"] == "failed"
        provider.error = None
        await ask(ws, "shutdown")
        assert (await recv(ws))["result"] == "ok"


async def test_lock_is_reported_once_the_pc_is_locked_and_again_when_it_opens(make_server: ServerFactory) -> None:
    provider = FakePower()
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "lock")
        replies = [await recv(ws), await recv(ws)]  # the watch may see the lock first
        assert {"type": "power_result", "action": "lock", "result": "ok"} in replies
        assert {"type": "lock_state", "locked": True} in replies
        provider.locked = None  # Windows doesn't say: nothing changes
        await asyncio.sleep(0.1)
        provider.locked = False
        assert await recv(ws) == {"type": "lock_state", "locked": False}


async def test_lock_that_never_happens_is_a_failure(make_server: ServerFactory) -> None:
    provider = FakePower()
    provider.locks = False
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "lock")
        assert await recv(ws) == {"type": "power_result", "action": "lock", "result": "failed"}


async def test_a_phone_that_connects_to_a_locked_pc_is_told(make_server: ServerFactory) -> None:
    provider = FakePower()
    provider.locked = True
    async with await session(await make_server(provider)) as ws:
        assert await recv(ws) == {"type": "lock_state", "locked": True}


async def test_sleep_answers_first(make_server: ServerFactory) -> None:
    provider = FakePower()
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "sleep")
        assert await recv(ws) == {"type": "power_result", "action": "sleep", "result": "ok"}
        assert provider.calls == []
        await asyncio.sleep(0.2)
        assert provider.calls == ["sleep"]
        provider.sleeps = False
        await ask(ws, "sleep")
        assert [(await recv(ws))["result"], (await recv(ws))["result"]] == ["ok", "failed"]


async def test_one_command_at_a_time(make_server: ServerFactory) -> None:
    provider = FakePower()
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "sleep")
        await ask(ws, "shutdown")
        assert (await recv(ws))["result"] == "ok"
        assert await recv(ws) == {"type": "power_result", "action": "shutdown", "result": "busy"}
        await asyncio.sleep(0.2)
    assert provider.calls == ["sleep"]


async def test_only_offered_actions_run(make_server: ServerFactory) -> None:
    provider = FakePower()
    provider.offered = ("lock", "restart", "shutdown")
    async with await session(await make_server(provider), list(provider.offered)) as ws:
        await ask(ws, "sleep")
        assert (await recv(ws))["result"] == "unavailable"
    async with await session(await make_server(None), None) as ws:
        await ask(ws, "shutdown")
        assert (await recv(ws))["result"] == "unavailable"
    assert provider.calls == []


async def test_nothing_happens_before_login(make_server: ServerFactory) -> None:
    provider = FakePower()
    srv = await make_server(provider, auth_enabled=True, pin="4829")
    async with connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None) as ws:
        assert "power" not in await recv(ws)
        await ask(ws, "shutdown")
        assert (await recv(ws))["code"] == "UNAUTHORIZED"
    assert provider.calls == []


def test_dry_run_never_gets_the_real_provider() -> None:
    assert isinstance(build_power_provider(ServerConfig(dry_run=True)), MockPower)


# ---- Win32 -----------------------------------------------------------------------

class Call:
    """A DLL function: notes its arguments and returns ``result`` (or what it computes)."""

    def __init__(self, result: Any = 1) -> None:
        self.result, self.args = result, []

    def __call__(self, *args: Any) -> Any:
        self.args.append(args)
        return self.result(*args) if callable(self.result) else self.result


class Dll:
    def __init__(self, **calls: Any) -> None:
        self.__dict__.update({name: Call(result) for name, result in calls.items()})


def win32(*, sleep: int = 1, shutdown: int = 0, flags: int = 0, level: int = 1,
          hibernate: int = 1, error: int = 0) -> tuple[wp.Win32Power, dict[str, Any]]:
    info = wp.SessionInfoEx(level=level, session_id=1, flags=flags)

    def query(server: Any, sid: int, kind: int, buffer: Any, size: Any) -> int:
        assert (sid, kind) == (0xFFFFFFFF, 25)
        buffer._obj.value, size._obj.value = ctypes.addressof(info), ctypes.sizeof(info)
        return 1

    dlls = {
        "user32": Dll(LockWorkStation=1),
        "kernel32": Dll(GetCurrentProcess=-1, CloseHandle=1, GetLastError=error),
        "advapi32": Dll(OpenProcessToken=1, LookupPrivilegeValueW=1, AdjustTokenPrivileges=1,
                        InitiateShutdownW=shutdown),
        "powrprof": Dll(IsPwrSuspendAllowed=sleep, IsPwrHibernateAllowed=hibernate, SetSuspendState=1),
        "wtsapi32": Dll(WTSQuerySessionInformationW=query, WTSFreeMemory=None),
    }
    return wp.Win32Power(dlls), dlls


def test_struct_layout() -> None:
    assert wp.SessionInfoEx.flags.offset == 16  # 4 level + 4 padding + session id + state
    assert ctypes.sizeof(wp.TokenPrivileges) == 16


def test_sleep_is_offered_only_where_windows_has_it() -> None:
    assert win32()[0].actions() == tuple(ALL)
    assert win32(sleep=0)[0].actions() == ("lock", "restart", "shutdown")


@pytest.mark.parametrize(("flags", "locked"), [(0, True), (1, False), (-1, None)])
def test_lock_state(flags: int, locked: bool | None) -> None:
    provider, dlls = win32(flags=flags)
    assert provider.is_locked() is locked
    assert len(dlls["wtsapi32"].WTSFreeMemory.args) == 1


def test_unknown_lock_info_is_not_a_lock() -> None:
    assert win32(level=2)[0].is_locked() is None


@pytest.mark.parametrize(("restart", "flags"), [(True, 0x4), (False, 0x208)])
def test_shutdown_never_forces_apps_or_other_users(restart: bool, flags: int) -> None:
    provider, dlls = win32()
    assert provider.end(restart) == "ok"
    assert dlls["advapi32"].InitiateShutdownW.args == [(None, None, 0, flags, 0x80000000)]
    assert flags & 0x3 == 0  # SHUTDOWN_FORCE_OTHERS | SHUTDOWN_FORCE_SELF
    assert len(dlls["advapi32"].AdjustTokenPrivileges.args) == len(dlls["kernel32"].CloseHandle.args) == 1


@pytest.mark.parametrize(("error", "result"), [(5, "failed"), (1115, "ok"), (1190, "failed"), (1191, "other_users"),
                                               (1271, "locked")])
def test_shutdown_errors(error: int, result: str) -> None:
    assert win32(shutdown=error)[0].end(False) == result


def test_sleep_and_lock_calls() -> None:
    provider, dlls = win32()
    assert provider.suspend() and provider.lock()
    assert dlls["powrprof"].SetSuspendState.args == [(0, 0, 0)]  # sleep, not hibernate; wake events stay on


def test_hibernate_only_with_the_capability_and_the_right() -> None:
    provider, dlls = win32()
    assert provider.can_hibernate() and "hibernate" not in provider.actions()
    assert dlls["powrprof"].SetSuspendState.args == []  # asking does nothing
    assert provider.hibernate() and dlls["powrprof"].SetSuspendState.args == [(1, 0, 0)]
    assert not win32(hibernate=0)[0].can_hibernate()
    assert not win32(error=1300)[0].can_hibernate()  # ERROR_NOT_ALL_ASSIGNED
    provider, dlls = win32()
    dlls["advapi32"].OpenProcessToken = Call(0)
    assert not provider.can_hibernate()


@pytest.mark.parametrize(("sleep", "hibernate", "offered"), [
    (1, 1, ("sleep", "shutdown", "hibernate")), (0, 0, ("shutdown",)), (0, 1, ("shutdown", "hibernate"))])
def test_what_the_timer_offers(sleep: int, hibernate: int, offered: tuple[str, ...]) -> None:
    assert PowerControl(win32(sleep=sleep, hibernate=hibernate)[0]).timed_actions == offered


async def test_an_action_nobody_knows_does_nothing() -> None:
    """It used to end in the shutdown branch."""
    provider = FakePower()
    provider.offered = (*ALL, "warp")
    control = PowerControl(provider)
    control.timed_actions += ("warp",)
    sent: list[Any] = []

    async def send(msg: Any) -> None:
        sent.append(msg)

    await control.run("warp", send)
    assert sent == [PowerResultMessage("warp", "unavailable")]
    assert await control.run_timed("warp") == "unavailable"
    assert await control.run_timed("restart") == await control.run_timed("lock") == "unavailable"
    assert provider.calls == []


async def test_a_locked_pc_that_refuses_reads_as_failed_on_the_wire(make_server: ServerFactory) -> None:
    provider = FakePower()
    provider.result = "locked"
    async with await session(await make_server(provider)) as ws:
        await ask(ws, "shutdown")
        assert (await recv(ws))["result"] == "failed"


@pytest.mark.skipif(sys.platform != "win32", reason="real Windows, read-only")
def test_live_read_only() -> None:
    provider = wp.Win32Power()
    assert {"lock", "restart", "shutdown"} <= set(provider.actions())
    assert provider.is_locked() in (True, False, None)
    assert provider.can_hibernate() in (True, False)


# ---- Windows system power / shutdown events --------------------------------------

@pytest.mark.parametrize(("msg", "wparam", "lparam", "expected"), [
    (wpe.WM_QUERYENDSESSION, 0, 0, (None, 1)),
    (wpe.WM_ENDSESSION, 1, 0, ("shutdown", 0)),
    (wpe.WM_ENDSESSION, 0, 0, ("shutdown_canceled", 0)),
    (wpe.WM_ENDSESSION, 1, wpe.ENDSESSION_LOGOFF, (None, 0)),
    (wpe.WM_POWERBROADCAST, wpe.PBT_APMSUSPEND, 0, ("sleep", 1)),
    (wpe.WM_POWERBROADCAST, 0x0012, 0, (None, None)),  # PBT_APMRESUMEAUTOMATIC
    (0x0001, 0, 0, (None, None)),
])
def test_classify_window_message(msg: int, wparam: int, lparam: int, expected: tuple[str | None, int | None]) -> None:
    assert wpe.classify_window_message(msg, wparam, lparam) == expected


def test_power_watcher_uses_hidden_window_and_cleans_up() -> None:
    events: list[str] = []
    wndproc_holder: list[Any] = []
    calls: list[str] = []

    def register_class(wc_ptr: Any) -> int:
        wndproc_holder.append(wc_ptr._obj.lpfnWndProc)
        calls.append("register_class")
        return 1

    def create_window(*_args: Any) -> int:
        calls.append("create_window")
        return 42

    def register_suspend(hwnd: Any, flags: int) -> int:
        assert hwnd == 42 and flags == wpe.DEVICE_NOTIFY_WINDOW_HANDLE
        calls.append("register_suspend")
        return 99

    queued = [
        (wpe.WM_QUERYENDSESSION, 0, 0),
        (wpe.WM_POWERBROADCAST, wpe.PBT_APMSUSPEND, 0),
        (wpe.WM_ENDSESSION, 1, wpe.ENDSESSION_LOGOFF),
        (wpe.WM_ENDSESSION, 0, 0),
        (wpe.WM_ENDSESSION, 1, 0),
        (wpe.WM_CLOSE, 0, 0),
    ]

    def get_message(msg_ptr: Any, *_args: Any) -> int:
        if not queued:
            return 0
        m, wp_val, lp_val = queued.pop(0)
        msg_ptr._obj.hwnd = 42
        msg_ptr._obj.message = m
        msg_ptr._obj.wParam = wp_val
        msg_ptr._obj.lParam = lp_val
        return 1

    def dispatch_message(msg_ptr: Any) -> int:
        m = msg_ptr._obj
        return int(wndproc_holder[0](m.hwnd, m.message, m.wParam, m.lParam))

    def destroy_window(hwnd: Any) -> int:
        calls.append("destroy_window")
        wndproc_holder[0](hwnd, wpe.WM_DESTROY, 0, 0)
        return 1

    dlls = {
        "kernel32": Dll(GetModuleHandleW=1),
        "user32": Dll(
            RegisterClassExW=register_class,
            UnregisterClassW=lambda *_a: (calls.append("unregister_class"), 1)[1],
            CreateWindowExW=create_window,
            DestroyWindow=destroy_window,
            DefWindowProcW=0,
            GetMessageW=get_message,
            TranslateMessage=1,
            DispatchMessageW=dispatch_message,
            PostMessageW=1,
            PostQuitMessage=lambda *_a: calls.append("post_quit"),
            RegisterSuspendResumeNotification=register_suspend,
            UnregisterSuspendResumeNotification=lambda h: (calls.append(f"unregister_suspend:{h}"), 1)[1],
        ),
    }

    watcher = wpe.Win32PowerEventWatcher(events.append, dlls=dlls)
    watcher.start()
    assert watcher._thread is not None
    watcher._thread.join(timeout=2.0)
    watcher.stop()
    assert events == ["sleep", "shutdown_canceled", "shutdown"]
    assert "register_suspend" in calls
    assert "unregister_suspend:99" in calls
    assert "destroy_window" in calls
    assert "post_quit" in calls
    assert "unregister_class" in calls


def test_dry_run_disables_power_watcher() -> None:
    assert build_power_watcher_factory(ServerConfig(dry_run=True)) is None


async def test_power_control_resolves_and_expires_pending_action() -> None:
    now = [100.0]
    provider = FakePower()
    control = PowerControl(provider, clock=lambda: now[0])

    async def noop(_msg: Any) -> None:
        pass

    assert control.resolve_system_event("shutdown") == "shutdown"
    assert control.resolve_system_event("sleep") == "sleep"

    await control.run("restart", noop)
    assert control.resolve_system_event("shutdown") == "restart"
    assert control.resolve_system_event("shutdown") == "shutdown"  # consumed once

    await control.run("restart", noop)
    now[0] += power.PENDING_ACTION_TTL_S + 1.0
    assert control.resolve_system_event("shutdown") == "shutdown"  # expired

    await control.run("shutdown", noop)
    assert control.cancel_pending() == "shutdown"
    assert control.cancel_pending() is None

    provider.result = "failed"
    await control.run("shutdown", noop)
    assert control.cancel_pending() is None


async def test_manual_windows_shutdown_closes_with_reason_and_releases_buttons(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower())
    ws = await session(srv)
    try:
        await ws.send(json.dumps({"type": "mouse_button", "button": "left", "action": "down"}))
        await asyncio.sleep(0.05)
        srv.handle_system_power_event("shutdown")
        with pytest.raises(Exception):
            await asyncio.wait_for(ws.recv(), 2)
        assert ws.close_code == 1001
        assert ws.close_reason == "PC_SHUTTING_DOWN"
        assert ("mouse_button", "left", "up") in srv.input.events  # type: ignore[attr-defined]
    finally:
        await ws.close()


async def test_manual_windows_shutdown_notifies_both_phones_when_sharing(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower(), auth_enabled=True, pin="4829", two_phones_enabled=True)
    ws1 = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    ws2 = await connect(f"ws://127.0.0.1:{srv.port}/ws", proxy=None, open_timeout=5)
    try:
        for ws, share_id in ((ws1, "phone-alpha-1"), (ws2, "phone-beta-2")):
            assert (await recv(ws))["type"] == "hello"
            await ws.send(json.dumps({"type": "auth", "pin": "4829", "share_id": share_id}))
            assert (await recv(ws))["type"] == "auth_ok"
        srv.handle_system_power_event("shutdown")
        for ws in (ws1, ws2):
            with pytest.raises(Exception):
                await asyncio.wait_for(ws.recv(), 2)
            assert ws.close_code == 1001
            assert ws.close_reason == "PC_SHUTTING_DOWN"
    finally:
        await ws1.close()
        await ws2.close()


async def test_restart_command_refines_os_shutdown_event_to_restarting(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower())
    ws = await session(srv)
    try:
        await ask(ws, "restart")
        assert await recv(ws) == {"type": "power_result", "action": "restart", "result": "ok"}
        srv.handle_system_power_event("shutdown")
        with pytest.raises(Exception):
            await asyncio.wait_for(ws.recv(), 2)
        assert ws.close_code == 1001
        assert ws.close_reason == "PC_RESTARTING"
    finally:
        await ws.close()


@pytest.mark.parametrize("action", ["shutdown", "restart"])
async def test_cancel_before_native_return_cannot_rearm_power(
        make_server: ServerFactory, action: str, monkeypatch: pytest.MonkeyPatch) -> None:
    srv = await make_server(FakePower())

    async def cancel_before_return(provider: Any, requested: str) -> str:
        assert requested == action
        srv.handle_system_power_event("shutdown_canceled")
        await asyncio.sleep(0)
        return "ok"

    monkeypatch.setattr(srv.power, "_do", cancel_before_return)
    async with await session(srv) as ws:
        await ask(ws, action)
        assert await recv(ws) == {"type": "power_result", "action": action, "result": "failed"}
        await ws.send(json.dumps({"type": "ping", "ts": 7}))
        assert await recv(ws) == {"type": "pong", "ts": 7}


async def test_cancel_before_native_return_rejects_timed_shutdown(monkeypatch: pytest.MonkeyPatch) -> None:
    control = PowerControl(FakePower())

    async def cancel_before_return(provider: Any, requested: str) -> str:
        assert control.cancel_pending() == requested
        return "ok"

    monkeypatch.setattr(control, "_do", cancel_before_return)
    assert await control.run_timed("shutdown") == "failed"


async def test_canceled_shutdown_notifies_phone_and_keeps_session(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower())
    async with await session(srv) as ws:
        await ask(ws, "shutdown")
        assert await recv(ws) == {"type": "power_result", "action": "shutdown", "result": "ok"}
        srv.handle_system_power_event("shutdown_canceled")
        assert await recv(ws) == {"type": "power_result", "action": "shutdown", "result": "failed"}
        await ws.send(json.dumps({"type": "ping", "ts": 7}))
        assert await recv(ws) == {"type": "pong", "ts": 7}


async def test_manual_windows_sleep_closes_session_and_keeps_server_ready_for_wake(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower())
    ws = await session(srv)
    try:
        srv.handle_system_power_event("sleep")
        with pytest.raises(Exception):
            await asyncio.wait_for(ws.recv(), 2)
        assert ws.close_code == 1001
        assert ws.close_reason == "PC_SLEEPING"
    finally:
        await ws.close()
    # After wake, the server still accepts a fresh connection cleanly.
    async with await session(srv) as ws2:
        await ws2.send(json.dumps({"type": "ping", "ts": 99}))
        assert await recv(ws2) == {"type": "pong", "ts": 99}


async def test_normal_server_stop_does_not_claim_pc_powered_off(make_server: ServerFactory) -> None:
    srv = await make_server(FakePower())
    ws = await session(srv)
    try:
        await srv.stop()
        with pytest.raises(Exception):
            await asyncio.wait_for(ws.recv(), 2)
        assert ws.close_reason == ""
    finally:
        await ws.close()
