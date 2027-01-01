# CLAUDE.md — Claude Code Instructions (Windows Backend)

You are implementing **Phase 2: Windows Backend (`backend/`)** for **PcRemote**, a lightweight, personal Android-to-Windows wireless touchpad and keyboard for couch-based TV control over home Wi-Fi.

**Current Status:** M2.1–M2.7 implemented (M2.8 optional, skipped).

---

## 1. Read Order (Before Writing Any Code)

1. [docs/index.md](docs/index.md) — Map of all docs (where to find every module, rule, and contract).
2. [AGENTS.md](AGENTS.md) — Shared engineering constraints, forbidden packages, and agent boundaries.
3. [CONTEXT.md](CONTEXT.md) — Single source of truth for the v1 WebSocket/UDP wire contract (§6).
4. [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — Consolidated roadmap and release checks.
5. [docs/backend/overview.md](docs/backend/overview.md) and the specific `docs/backend/*.md` file for the milestone you are implementing.

---

## 2. Your Scope & Boundaries

* **You own:** `backend/**` (Python 3.11+, Windows 10/11).
* **Do NOT create or modify:** `android/**`. Gemini owns Phase 3 and integrates against your backend after `M2.1`–`M2.7` pass.
* **Wire contract rule:** Do not silently rename JSON fields, alter sign conventions (`scroll.dy > 0` = scroll UP), or change close codes (`4001`, `4002`). If an unavoidable Windows constraint requires a change, update `CONTEXT.md` §6 and record it in `CONTEXT.md` §10 first.
* **No database:** There is intentionally **no** SQLite/Postgres/ORM/database folder. Persistence is strictly a single flat JSON file (`config.json`).

---

## 3. Hard Technical Rules

* **Single required runtime dependency:** `websockets >= 14.0` (`websockets.asyncio.server.serve`). Handler signature is `async def handler(connection)` and `process_request(connection, request)` — never legacy `websockets` v10 `(websocket, path)`.
* **Forbidden Python packages:** `pyautogui`, `pynput`, `fastapi`, `flask`, `django`, `sqlalchemy`, `zeroconf`, `pydantic`.
* **Security scope (home Wi-Fi only):** Plain `ws://`, reject HTTP `Origin` headers with `403 Forbidden`, optional 4-digit PIN (`--no-pin` supported). **No** self-signed TLS, X.509 certs, OAuth, or HMAC challenge-response.
* **Low latency:** Explicitly set `TCP_NODELAY = 1` on every accepted client socket. Never log every `move`/`scroll` frame at `INFO` level.
* **Win32 `ctypes` safety:**
  * Call `SetProcessDpiAwarenessContext(-4)` (Per-Monitor DPI Awareness V2) once at startup before querying metrics/cursor.
  * On 64-bit Windows, `ctypes.sizeof(INPUT)` must be **`40` bytes**. Verify `SendInput` return value (`== nInputs`).
  * Default `mouse_mode` is `"absolute_delta"` (pixel-center normalized `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK`) to avoid Windows *"Enhance pointer precision"* double-acceleration.
* **Zero stuck input:**
  * Shortcuts are dispatched atomically (`[mods_down..., key_down, key_up, reversed_mods_up...]`).
  * Always call `input_backend.release_all()` and `ballistics.reset()` in a `finally:` block on disconnect or session takeover (`4002`).
* **No cursor hijacking in tests:** All `pytest` runs must use `LoggingMockInputController` or mocked `ctypes`. Never move the real Windows cursor in automated tests.

---

## 4. Planned Backend Commands

Once Milestone `M2.1` scaffolds `backend/`:

```powershell
# Run automated tests (safe, uses mock input controller)
pytest backend/tests

# Run server without moving real cursor (UDP 9877 + WS 9876)
python -m pcremote --dry-run

# Run live server without PIN prompt (home Wi-Fi convenience)
python -m pcremote --no-pin
```

---

## 5. Documentation Rules (Keep Docs in Sync)

* When you finish a milestone:
  1. Update its status in `IMPLEMENTATION_PLAN.md` and `CONTEXT.md` §10.
  2. If a module name, public function signature, config key, or dependency changes, update the matching `docs/backend/<area>.md` file in the same turn.
* Keep modules small (~100–250 lines), typed (`from __future__ import annotations`), and free of 1-to-1 wrapper classes.
* **Linux CI & release safety (see [AGENTS.md](AGENTS.md) §10):** Guard all Windows-only imports/symbols (`ctypes.WINFUNCTYPE`, `ctypes.windll`, `winreg`, `winrt.*`) so `backend/` imports and passes tests on Ubuntu CI runners. Release builds are driven by `v*` tags and must preserve `make_version_info.py` PE metadata, `PcRemote.exe` + `PcRemote.exe.sha256` naming, and hash-pinned `requirements-build.txt`.
