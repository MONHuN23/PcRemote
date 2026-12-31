# Backend Config & Wire Protocol (`docs/backend/protocol.md`)

> **Modules:** `config.py`, `protocol.py` | **Milestone:** `M2.1` (implemented)
> Extras: `serialize_client_message` / `parse_server_message` (test helpers), `ConfigError`, `load_from_argv`, `--config`, `--host`, `--tray`, `--verbose` CLI flags. Messages are frozen dataclasses; `KeyMessage.modifiers` is a de-duplicated tuple. `move.dt` must be an int (floats with fractional part are rejected) and is clamped, not rejected.
> **Authoritative Wire Contract:** [CONTEXT.md](../../CONTEXT.md) §6

---

## 1. Persistence: Flat JSON Config (No Database)

PcRemote intentionally has **no database** (no SQLite, no ORM, no `database/` folder). All backend settings live in a single flat JSON file (`config.py`):

* **Lookup order:** `PcRemote.exe` uses only `%APPDATA%\PcRemote\config.json`, so the folder it is started from never changes the settings. When run from source: `./config.json`, then `%APPDATA%\PcRemote\config.json`. `--config <path>` always wins.
* **Encoding:** UTF-8; a byte order mark (older Notepad, Windows PowerShell 5) is accepted.
* **First run:** Auto-creates default config with a randomly generated 4-digit PIN (e.g., `"4829"`).
* **Key Config Fields (`ServerConfig` dataclass):**
  * `host: str` (default `"0.0.0.0"`)
  * `ws_port: int` (default `9876`)
  * `discovery_port: int` (default `9877`)
  * `auth_enabled: bool` (default `true`; overridden to `false` by `--no-pin`)
  * `pin: str` (4 digits; generated once via `secrets.randbelow(10000)` formatted `{:04d}`)
  * `mouse_mode: Literal["absolute_delta", "relative_raw"]` (default `"absolute_delta"`)
  * `ballistics`: `v_low` (`12.0`), `v_high` (`140.0`), `g_min` (`1.2`), `g_max` (`14.0`), `power` (`1.15`)
  * `precision_assist_enabled: bool` (default `false`; reserved, no effect; still accepted so old files stay valid)
  * `keyboard_popup_mode: "disabled" | "manual" | "smart"` (default `"smart"`; `--no-focus-detect` sets `"disabled"` for one run; the legacy `focus_detection_enabled: false` is still read as `"disabled"`, and `ServerConfig.focus_detection_enabled` remains as an on/off property) — sends `focus` hints so the phone keyboard opens on PC text fields; the phone's own mode can only make it stricter (see [focus.md](focus.md))
  * `media_control_enabled: bool` (default `true`; `--no-media-control` turns it off for one run) — lets the phone control browser videos / media apps (see [media.md](media.md))
  * `display_names: dict[str, str]` (default `{}`) — up to 64 nicknames keyed by stable monitor identity. Names are trimmed and limited to 32 characters. Invalid entries are dropped on load. See [display.md](display.md).
  * `display_profiles: list` (default `[]`) — up to 12 [display profiles](display-profiles.md), plus the changes to All displays. An invalid entry is dropped on load, never repaired.
  * `remote_enabled: bool` (`false`), `remote_phone: str` (`""`), `remote_address: str` (`""`) — the remote route (M8.3): the one phone address that may connect, and this PC's own address on that network. Both must be IPv4 in `100.64.0.0/10`. See [networking.md](networking.md#remote-route-m83).
  * `remote_clipboard_enabled: bool` (`false`), `remote_rename_enabled: bool` (`false`) — what that phone may do besides pointer, keyboard, media and volume.
  * `timer_enabled: bool` (default `false`) — lets a phone with the PIN use the [sleep timer](sleep-timer.md). The key `sleep_timer` is the timer's own record, written by the server. `ServerConfig` doesn't load it.
  * `two_phones_enabled: bool` (default `false`) — two phones with the PIN may stay connected and [take turns](two-phones.md).
  * `window_list_enabled: bool` (default `false`), `window_titles_enabled: bool` (default `false`) — a phone with the PIN may read the [list of open windows](window-list.md), and the titles in it.
  * `window_actions_enabled: bool` (default `false`) — such a phone may also [bring listed windows forward and move them](window-actions.md). Off whenever the list is off.
  * `launcher_enabled: bool` (default `false`), `remote_launcher_enabled: bool` (default `false`), `apps: list` (default `[]`) — the [approved apps](apps.md) and whether a phone with the PIN may open them, at home and over the remote route. An invalid entry is dropped on load, never repaired.
* **Planned Functions (`config.py`):**
  * `load_config(path: Path | None = None) -> ServerConfig` — Reads JSON, applies defaults for missing fields, generates & saves initial config if absent. A generated PIN is added without touching the file's other keys.
  * `save_config(config: ServerConfig, path: Path) -> None` — Writes formatted UTF-8 JSON.

---

## 2. Protocol Parsing & Serialization (`protocol.py`)

Uses Python `dataclasses` (no `pydantic`). Pure module with zero I/O or Win32 imports.

### Error Type
* `ProtocolError(Exception)` with fields `code: str` and `message: str`.
* Standard error codes: `"AUTH_FAILED"`, `"UNAUTHORIZED"`, `"INVALID_JSON"`, `"UNKNOWN_TYPE"`, `"INVALID_PAYLOAD"`.

### Planned Functions
* `parse_client_message(raw: str) -> ClientMessage`
  * Parses UTF-8 JSON, requires `dict` with string `"type"`.
  * Rejects `NaN` / `Infinity` floats, missing required fields, wrong types, unsupported enums.
  * Clamps `move.dt` safely to `[1, 100]` ms.
  * Enforces `1 <= len(text) <= 1024` for `text` messages.
  * Enforces `0.25 <= sensitivity <= 4.0` for `config` messages.
* `serialize_server_message(msg: ServerMessage) -> str`
  * Serializes `hello`, `auth_ok`, `pong`, `error` dataclasses to compact UTF-8 JSON.

### Client -> Server Message Dataclasses
| `type` | Fields & Constraints |
| :--- | :--- |
| `auth` | `pin: str`, `client_name: str = ""` |
| `move` | `dx: float` (mm), `dy: float` (mm), `dt: int` (ms, clamped `1..100`) |
| `click` | `button: "left"\|"right"\|"middle"`, `count: 1\|2 = 1` |
| `mouse_button` | `button: "left"\|"right"\|"middle"`, `action: "down"\|"up"` |
| `scroll` | `dx: float`, `dy: float` (wheel notches; `dy > 0` = UP, `dy < 0` = DOWN) |
| `text` | `text: str` (`1..1024` chars) |
| `key` | `key: str` (allowlisted canonical name), `modifiers: list[str] = []` (`ctrl`, `shift`, `alt`, `win`) |
| `media` | `action: "volume_up"\|"volume_down"\|"volume_mute"\|"play_pause"\|"next_track"\|"prev_track"` |
| `config` | `sensitivity: float` (`0.25..4.0`, optional), `keyboard_popup_mode: str` (optional, `disabled`/`manual`/`smart`); at least one present, `null` = absent |
| `ping` | `ts: int` |
| `set_brightness` | `id` and integer `brightness` (0–100) advertised by a display |
| `set_app_volume` | `session` and integer `app_volume` (0–100) advertised by the media target, `muted: bool` (optional, `null` = absent) |
| `rename_display` | `id: str` from the last `displays` reply, `name: str \| null` (trimmed, up to 32 characters, empty or `null` clears) |

### Server -> Client Message Dataclasses
* `HelloMessage(version=1, hostname, auth_required)`
* `AuthOkMessage(session_id)`
* `PongMessage(ts)`
* `ErrorMessage(code, message)`
* `FocusMessage(text_input, intent=None)` — serialized as `{"type":"focus","text_input":true|false}` plus `"intent":"open"|"hint"` when `text_input` is true and an intent is set (`CONTEXT.md` §6.5 item 4)
* `MediaSessionMessage(action, session=None, offset=0.0)` (client) and `MediaStateMessage(available, sessions: tuple[MediaSession, ...], target, result)` (server) — `CONTEXT.md` §6.4 item 10 / §6.5 item 5

### Allowed `key` Identifiers
* Editing/Nav: `enter`, `escape`, `backspace`, `delete`, `tab`, `space`, `up`, `down`, `left`, `right`, `home`, `end`, `page_up`, `page_down`
* System/Browser: `browser_back`, `browser_forward`, `win`, `f1`..`f12`
* Alphanumeric/Symbol: `a`..`z`, `0`..`9`, `plus`, `minus`


## One-shot clipboard transfer

Enable **Allow text transfer** (`clipboard_enabled`, default false) and require a PIN. Reconnect to receive `clipboard_text` in `auth_ok`. No-PIN sessions retain normal controls. Each `clipboard_get` or `clipboard_set` needs a fresh ID and returns a matching `clipboard_result`. See [the v1 contract](../../CONTEXT.md) §§6.3–6.5 for limits and errors. The worker permits one operation at a time. A timeout cannot rule out a completed write. Dry runs use memory only.

The PIN permits a client to read and replace clipboard text over unencrypted Wi-Fi. Replacing text can discard rich formats, and OS history may retain data. Use disposable text for manual checks.
