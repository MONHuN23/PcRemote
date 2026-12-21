from __future__ import annotations

import json

import pytest

from pcremote import config as cfgmod
from pcremote.protocol import (
    AuthMessage, AuthOkMessage, ClickMessage, ConfigMessage, ErrorMessage, FocusMessage, HelloMessage,
    KeyMessage, MediaMessage, MouseButtonMessage, MoveMessage, PingMessage, PongMessage,
    ProtocolError, ScrollMessage, TextMessage, KEYS, parse_client_message,
    parse_server_message, serialize_client_message, serialize_server_message,
)

# ---- every CONTEXT.md §6 example ----
CLIENT_EXAMPLES = [
    ('{"type":"auth","pin":"4829","client_name":"Pixel 9"}', AuthMessage("4829", "Pixel 9")),
    ('{"type":"move","dx":1.85,"dy":-0.62,"dt":8}', MoveMessage(1.85, -0.62, 8)),
    ('{"type":"click","button":"left","count":1}', ClickMessage("left", 1)),
    ('{"type":"mouse_button","button":"left","action":"down"}', MouseButtonMessage("left", "down")),
    ('{"type":"scroll","dx":0.0,"dy":-0.35}', ScrollMessage(0.0, -0.35)),
    ('{"type":"text","text":"sci-fi movies 4k"}', TextMessage("sci-fi movies 4k")),
    ('{"type":"key","key":"t","modifiers":["ctrl"]}', KeyMessage("t", ("ctrl",))),
    ('{"type":"media","action":"volume_up"}', MediaMessage("volume_up")),
    ('{"type":"config","sensitivity":1.25}', ConfigMessage(1.25)),
    ('{"type":"config","sensitivity":1.25,"keyboard_popup_mode":"smart"}', ConfigMessage(1.25, "smart")),
    ('{"type":"config","keyboard_popup_mode":"disabled"}', ConfigMessage(None, "disabled")),
    ('{"type":"ping","ts":1734601234567}', PingMessage(1734601234567)),
]

SERVER_EXAMPLES = [
    ('{"type":"hello","version":1,"hostname":"LIVINGROOM-PC","auth_required":true}',
     HelloMessage("LIVINGROOM-PC", True)),
    ('{"type":"auth_ok","session_id":"f47ac10b"}', AuthOkMessage("f47ac10b")),
    ('{"type":"pong","ts":1734601234567}', PongMessage(1734601234567)),
    ('{"type":"error","code":"INVALID_PAYLOAD","message":"Unsupported key identifier: \'capslock\'"}',
     ErrorMessage("INVALID_PAYLOAD", "Unsupported key identifier: 'capslock'")),
    ('{"type":"focus","text_input":true}', FocusMessage(True)),  # pre-M5.1 server
    ('{"type":"focus","text_input":true,"intent":"open"}', FocusMessage(True, "open")),
    ('{"type":"focus","text_input":true,"intent":"hint"}', FocusMessage(True, "hint")),
    ('{"type":"focus","text_input":false}', FocusMessage(False)),
]


@pytest.mark.parametrize("raw,expected", CLIENT_EXAMPLES)
def test_client_parse_and_roundtrip(raw, expected):
    assert parse_client_message(raw) == expected
    assert parse_client_message(serialize_client_message(expected)) == expected


@pytest.mark.parametrize("raw,expected", SERVER_EXAMPLES)
def test_server_serialize_and_roundtrip(raw, expected):
    assert json.loads(serialize_server_message(expected)) == json.loads(raw)
    assert parse_server_message(serialize_server_message(expected)) == expected


def test_defaults():
    assert parse_client_message('{"type":"click","button":"right"}') == ClickMessage("right", 1)
    assert parse_client_message('{"type":"key","key":"enter"}') == KeyMessage("enter", ())
    assert parse_client_message('{"type":"auth","pin":"1"}').client_name == ""


def test_bytes_input_and_int_valued_floats():
    assert parse_client_message(b'{"type":"scroll","dx":1,"dy":-2}') == ScrollMessage(1.0, -2.0)


def test_all_keys_accepted():
    for k in KEYS:
        assert parse_client_message(json.dumps({"type": "key", "key": k})).key == k
    assert len(KEYS) == 14 + 3 + 12 + 26 + 10 + 2


# ---- dt / limits ----
@pytest.mark.parametrize("dt,expected", [(0, 1), (-5, 1), (1, 1), (8, 8), (100, 100), (5000, 100)])
def test_dt_clamped(dt, expected):
    assert parse_client_message(json.dumps({"type": "move", "dx": 1, "dy": 1, "dt": dt})).dt == expected


def test_text_limits():
    assert parse_client_message(json.dumps({"type": "text", "text": "x" * 1024})).text == "x" * 1024
    for bad in ("", "x" * 1025):
        with pytest.raises(ProtocolError) as e:
            parse_client_message(json.dumps({"type": "text", "text": bad}))
        assert e.value.code == "INVALID_PAYLOAD"


def test_text_unicode_kept():
    assert parse_client_message(json.dumps({"type": "text", "text": "🎬 café Łódź"})).text == "🎬 café Łódź"


@pytest.mark.parametrize("s,ok", [(0.25, True), (4.0, True), (1.0, True), (0.24, False), (4.01, False), (0, False)])
def test_sensitivity_range(s, ok):
    raw = json.dumps({"type": "config", "sensitivity": s})
    if ok:
        assert parse_client_message(raw).sensitivity == s
    else:
        with pytest.raises(ProtocolError) as e:
            parse_client_message(raw)
        assert e.value.code == "INVALID_PAYLOAD"


# ---- negatives ----
def code_of(raw) -> str:
    with pytest.raises(ProtocolError) as e:
        parse_client_message(raw)
    return e.value.code


@pytest.mark.parametrize("raw", ["", "not json", "{", "[]", "42", '"x"', "null", '{"no_type":1}',
                                 '{"type":5}', "[" * 100000])
def test_invalid_json(raw):
    assert code_of(raw) == "INVALID_JSON"


def test_invalid_utf8_bytes():
    assert code_of(b"\xff\xfe") == "INVALID_JSON"


@pytest.mark.parametrize("t", ["hello", "MOVE", "", "drag", "pong"])
def test_unknown_type(t):
    assert code_of(json.dumps({"type": t})) == "UNKNOWN_TYPE"


@pytest.mark.parametrize("raw", [
    '{"type":"move","dx":NaN,"dy":0,"dt":8}',
    '{"type":"move","dx":Infinity,"dy":0,"dt":8}',
    '{"type":"move","dx":0,"dy":-Infinity,"dt":8}',
    '{"type":"scroll","dx":NaN,"dy":0}',
    '{"type":"config","sensitivity":NaN}',
    '{"type":"move","dx":1e999,"dy":0,"dt":8}',
])
def test_nan_inf_rejected(raw):
    assert code_of(raw) in {"INVALID_JSON", "INVALID_PAYLOAD"}


@pytest.mark.parametrize("payload", [
    {"type": "click", "button": "side"},
    {"type": "click", "button": "left", "count": 3},
    {"type": "click", "button": "left", "count": 0},
    {"type": "click", "button": "left", "count": "1"},
    {"type": "click"},
    {"type": "mouse_button", "button": "left", "action": "hold"},
    {"type": "mouse_button", "button": "x", "action": "down"},
    {"type": "mouse_button", "button": "left"},
    {"type": "key", "key": "capslock"},
    {"type": "key", "key": "T"},
    {"type": "key", "key": "t", "modifiers": ["meta"]},
    {"type": "key", "key": "t", "modifiers": "ctrl"},
    {"type": "key", "key": "t", "modifiers": [1]},
    {"type": "key"},
    {"type": "media", "action": "eject"},
    {"type": "move", "dx": 1, "dy": 1},
    {"type": "move", "dx": "1", "dy": 1, "dt": 8},
    {"type": "move", "dx": True, "dy": 1, "dt": 8},
    {"type": "move", "dx": 1, "dy": 1, "dt": 8.5},
    {"type": "move", "dx": 1, "dy": 1, "dt": None},
    {"type": "scroll", "dx": 0},
    {"type": "text"},
    {"type": "text", "text": 5},
    {"type": "ping"},
    {"type": "ping", "ts": "now"},
    {"type": "auth"},
    {"type": "auth", "pin": 1234},
    {"type": "auth", "pin": "1" * 100},
    {"type": "config"},
    {"type": "config", "sensitivity": None, "keyboard_popup_mode": None},
    {"type": "config", "keyboard_popup_mode": "always"},
    {"type": "config", "keyboard_popup_mode": 1},
])
def test_invalid_payload(payload):
    assert code_of(json.dumps(payload)) == "INVALID_PAYLOAD"


def test_config_null_mode_means_unchanged():
    # kotlinx encodes an unset optional as null: treat it like a missing field
    m = parse_client_message('{"type":"config","sensitivity":1.0,"keyboard_popup_mode":null}')
    assert m == ConfigMessage(1.0, None)


def test_focus_false_never_carries_intent():
    assert json.loads(serialize_server_message(FocusMessage(False, "open"))) == {
        "type": "focus", "text_input": False}


def test_duplicate_modifiers_deduped():
    m = parse_client_message('{"type":"key","key":"t","modifiers":["ctrl","shift","ctrl"]}')
    assert m.modifiers == ("ctrl", "shift")


def test_protocol_error_fields():
    e = ProtocolError("INVALID_PAYLOAD", "boom")
    assert (e.code, e.message) == ("INVALID_PAYLOAD", "boom")


def test_serialize_rejects_wrong_types():
    with pytest.raises(TypeError):
        serialize_server_message(PingMessage(1))  # type: ignore[arg-type]


# ---- config ----
def test_first_run_creates_config_with_pin(tmp_path):
    p = tmp_path / "sub" / "config.json"
    c = cfgmod.load_config(p)
    assert len(c.pin) == 4 and c.pin.isdigit()
    assert p.is_file()
    again = cfgmod.load_config(p)
    assert again.pin == c.pin  # persisted, not regenerated
    saved = json.loads(p.read_text("utf-8"))
    assert "dry_run" not in saved and saved["mouse_mode"] == "absolute_delta"
    assert saved["ballistics"]["v_high"] == 140.0


def test_defaults_for_partial_file(tmp_path):
    p = tmp_path / "config.json"
    p.write_text('{"ws_port": 1234, "pin": "0042", "ballistics": {"g_max": 10}}')
    c = cfgmod.load_config(p)
    assert (c.ws_port, c.pin, c.ballistics.g_max, c.ballistics.v_low) == (1234, "0042", 10.0, 12.0)
    assert c.discovery_port == 9877 and c.auth_enabled is True


def test_display_names_load_and_save(tmp_path, caplog):
    p = tmp_path / "config.json"
    data = {"pin": "1234", "display_names": {
        "known": "  TV  ", "disconnected": "  Old monitor", "": "ignored",
        "number": 99, "empty": " \t", "long": "a" * 33, "surrogate": "\ud800",
    }}
    p.write_text(json.dumps(data), encoding="utf-8")
    cfg = cfgmod.load_config(p)
    assert cfg.display_names == {"known": "TV", "disconnected": "Old monitor"}
    assert "Ignoring invalid or excess display_names entries" in caplog.text
    cfgmod.save_config(cfg, p)
    saved = json.loads(p.read_text(encoding="utf-8"))
    assert saved["display_names"] == cfg.display_names and "config_path" not in saved
    assert cfgmod.config_from_dict({"display_names": ["garbage"]}).display_names == {}
    assert cfgmod.config_from_dict({"display_names": {23: "not a string"}}).display_names == {}


def test_display_names_cap_keeps_existing_entries(tmp_path):
    p = tmp_path / "config.json"
    names = {f"key-{i}": f"Display {i}" for i in range(65)}
    p.write_text(json.dumps({"pin": "1234", "display_names": names}), encoding="utf-8")
    cfg = cfgmod.load_config(p)
    assert len(cfg.display_names) == 64 and "key-64" not in cfg.display_names
    before = p.read_bytes()
    with pytest.raises(cfgmod.ConfigError):
        cfgmod.update_display_name(p, "new", "TV")
    assert p.read_bytes() == before
    assert cfgmod.update_display_name(p, "key-63", "Updated")["key-63"] == "Updated"
    cfgmod.update_display_name(p, "key-1", None)
    assert len(cfgmod.update_display_name(p, "new", "TV")) == 64


def test_missing_pin_generated_and_saved(tmp_path):
    p = tmp_path / "config.json"
    p.write_text('{"ws_port": 1234}')
    c = cfgmod.load_config(p)
    assert len(c.pin) == 4
    assert json.loads(p.read_text())["pin"] == c.pin


@pytest.mark.parametrize("bad", [
    '{"pin": "12"}', '{"pin": 1234}', '{"ws_port": 0}', '{"ws_port": "9876"}', '{"ws_port": 70000}',
    '{"mouse_mode": "teleport"}', '{"auth_enabled": "yes"}', '[]', '{"ballistics": 3}',
    '{"ballistics": {"v_low": 200}}', '{"ballistics": {"power": "x"}}', 'garbage',
    '{"focus_detection_enabled": 1}', '{"keyboard_popup_mode": "always"}',
    '{"keyboard_popup_mode": false}',
])
def test_invalid_config_raises(tmp_path, bad):
    p = tmp_path / "config.json"
    p.write_text(bad)
    with pytest.raises(cfgmod.ConfigError):
        cfgmod.load_config(p)


def test_pin_generation_format():
    for _ in range(200):
        pin = cfgmod.generate_pin()
        assert len(pin) == 4 and pin.isdigit()


def test_cli_overrides(tmp_path):
    p = tmp_path / "config.json"
    args = cfgmod.build_arg_parser().parse_args(
        ["--config", str(p), "--port", "1111", "--discovery-port", "2222", "--no-pin", "--dry-run", "--verbose"])
    c = cfgmod.apply_cli_overrides(cfgmod.load_config(args.config), args)
    assert (c.ws_port, c.discovery_port, c.auth_enabled, c.dry_run, c.verbose) == (1111, 2222, False, True, True)
    # overrides are not persisted
    assert json.loads(p.read_text())["ws_port"] == 9876
    assert json.loads(p.read_text())["auth_enabled"] is True


def test_cli_defaults_and_bad_port(tmp_path):
    args = cfgmod.build_arg_parser().parse_args([])
    c = cfgmod.apply_cli_overrides(cfgmod.ServerConfig(pin="0000"), args)
    assert (c.ws_port, c.auth_enabled, c.dry_run) == (9876, True, False)
    args = cfgmod.build_arg_parser().parse_args(["--port", "99999"])
    with pytest.raises(cfgmod.ConfigError):
        cfgmod.apply_cli_overrides(cfgmod.ServerConfig(), args)


def test_lookup_order(tmp_path, monkeypatch):
    cwd = tmp_path / "cwd"; cwd.mkdir()
    appdata = tmp_path / "appdata"; (appdata / "PcRemote").mkdir(parents=True)
    (appdata / "PcRemote" / "config.json").write_text('{"ws_port": 2000, "pin": "1111"}')
    monkeypatch.chdir(cwd)
    monkeypatch.setenv("APPDATA", str(appdata))
    assert cfgmod.load_config().ws_port == 2000
    (cwd / "config.json").write_text('{"ws_port": 3000, "pin": "2222"}')
    assert cfgmod.load_config().ws_port == 3000  # ./config.json wins


def test_first_run_location_uses_appdata(tmp_path, monkeypatch):
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("APPDATA", str(tmp_path / "ad"))
    cfgmod.load_config()
    assert (tmp_path / "ad" / "PcRemote" / "config.json").is_file()


def test_focus_detection_config(tmp_path):
    p = tmp_path / "config.json"
    p.write_text('{"pin": "1234"}')
    assert cfgmod.load_config(p).focus_detection_enabled is True  # on by default
    p.write_text('{"pin": "1234", "focus_detection_enabled": false}')
    assert cfgmod.load_config(p).focus_detection_enabled is False
    args = cfgmod.build_arg_parser().parse_args(["--config", str(p), "--no-focus-detect"])
    p.write_text('{"pin": "1234"}')
    c = cfgmod.apply_cli_overrides(cfgmod.load_config(args.config), args)
    assert c.focus_detection_enabled is False and c.keyboard_popup_mode == "disabled"
    assert "focus_detection_enabled" not in p.read_text()  # CLI override not persisted
    assert "keyboard_popup_mode" not in p.read_text()


@pytest.mark.parametrize("data,mode", [
    ({}, "smart"),                                                   # default
    ({"focus_detection_enabled": True}, "smart"),                    # v0.1.x config
    ({"focus_detection_enabled": False}, "disabled"),                # v0.1.x "off" maps to disabled
    ({"keyboard_popup_mode": "manual"}, "manual"),
    ({"focus_detection_enabled": False, "keyboard_popup_mode": "smart"}, "smart"),  # new key wins
])
def test_keyboard_popup_mode_config(data, mode):
    c = cfgmod.config_from_dict(data)
    assert c.keyboard_popup_mode == mode
    assert c.focus_detection_enabled is (mode != "disabled")
    d = cfgmod.config_to_dict(c)
    assert d["keyboard_popup_mode"] == mode and "focus_detection_enabled" not in d


@pytest.mark.parametrize("text", [None, 42, False, [], "", "\0", "\ud800", "🎬"*4097])
def test_invalid_clipboard_text(text: object) -> None:
    with pytest.raises(ProtocolError):
        parse_client_message(json.dumps(dict(type="clipboard_set", request_id="x", text=text)))


@pytest.mark.parametrize("rid", [None, 1, "x"*65, "a b", "ö", ""])
def test_invalid_clipboard_id(rid: object) -> None:
    with pytest.raises(ProtocolError):
        parse_client_message(json.dumps(dict(type="clipboard_get", request_id=rid)))


def test_clipboard_roundtrip() -> None:
    from pcremote.protocol import ClipboardGetMessage, ClipboardSetMessage, ClipboardResultMessage

    for msg in (ClipboardGetMessage("a"), ClipboardSetMessage("b", "🎬"*4096)):
        assert parse_client_message(serialize_client_message(msg)) == msg
    for reply in (AuthOkMessage("session", True), ClipboardResultMessage("a", "ok", "🎬"*4096),
                  ClipboardResultMessage("b", "ok"), ClipboardResultMessage("c", "busy")):
        assert parse_server_message(serialize_server_message(reply)) == reply
