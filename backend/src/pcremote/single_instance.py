"""One desktop-app instance per PC: a second launch shows the running window instead.

The lock is a TCP listener on ``127.0.0.1:INSTANCE_PORT`` (loopback only, never
reachable from the LAN). A second launch cannot bind it, so it connects, sends
``SHOW`` and exits; the first instance answers ``OK`` and brings its window up.
If the port is held by some other program (no ``OK`` answer), the app runs
without the guard rather than refusing to start.
"""
from __future__ import annotations

import logging
import socket
import threading
from collections.abc import Callable

log = logging.getLogger("pcremote.instance")

INSTANCE_PORT = 39876
SHOW_REQUEST = b"PCREMOTE SHOW\n"
SHOW_REPLY = b"PCREMOTE OK\n"
IO_TIMEOUT_S = 2.0
ACCEPT_POLL_S = 0.25


class SingleInstance:
    """Holds the loopback lock and calls ``on_activate`` (listener thread) on each ``SHOW``."""

    def __init__(self, on_activate: Callable[[], None], port: int = INSTANCE_PORT) -> None:
        self.on_activate = on_activate
        self.port = port
        self._sock: socket.socket | None = None
        self._thread: threading.Thread | None = None

    def acquire(self) -> bool:
        """Bind the lock. False if another process already listens on the port."""
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        exclusive = getattr(socket, "SO_EXCLUSIVEADDRUSE", None)  # Windows only
        if exclusive is not None:
            sock.setsockopt(socket.SOL_SOCKET, exclusive, 1)
        else:  # POSIX: ignore TIME_WAIT leftovers (still one listener per port)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("127.0.0.1", self.port))
            sock.listen(4)
            sock.settimeout(ACCEPT_POLL_S)  # lets close() end the thread on every OS
        except OSError:
            sock.close()
            return False
        self._sock = sock
        self._thread = threading.Thread(target=self._serve, name="pcremote-instance", daemon=True)
        self._thread.start()
        return True

    def _serve(self) -> None:
        sock = self._sock
        while sock is not None and self._sock is sock:
            try:
                conn, _ = sock.accept()
            except TimeoutError:
                continue
            except OSError:
                return  # closed
            with conn:
                try:
                    conn.settimeout(IO_TIMEOUT_S)
                    if _read_line(conn) != SHOW_REQUEST:
                        continue
                    conn.sendall(SHOW_REPLY)
                except OSError:
                    continue
                try:  # let the caller close first so TIME_WAIT stays off our port
                    conn.recv(1)
                except OSError:
                    pass
            try:
                self.on_activate()
            except Exception:  # never let a GUI hiccup kill the lock thread
                log.exception("activate callback failed")

    def close(self) -> None:
        sock, self._sock = self._sock, None
        # Let the bounded accept finish before closing its Windows socket handle.
        if self._thread is not None:
            self._thread.join(timeout=IO_TIMEOUT_S)
            self._thread = None
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass


def _read_line(conn: socket.socket, limit: int = 64) -> bytes:
    data = b""
    while not data.endswith(b"\n") and len(data) < limit:
        chunk = conn.recv(limit - len(data))
        if not chunk:
            break
        data += chunk
    return data


def notify_running_instance(port: int = INSTANCE_PORT) -> bool:
    """Ask a running PcRemote to show its window. True only if it answered ``OK``."""
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=IO_TIMEOUT_S) as conn:
            conn.sendall(SHOW_REQUEST)
            return _read_line(conn) == SHOW_REPLY
    except OSError:
        return False
