# Two phones, one at a time (M9.8)

`turns.py` (whose turn it is), `sessions.py` (what belongs to one phone, and who may stay connected), `gui_phones.py` (the switch), with `server.py` around them. The wire is in [CONTEXT.md](../../CONTEXT.md) §5.5, §6.4 item 22 and §6.5 item 13. The phone's side: [networking.md](../frontend/networking.md#two-phones-m98).

Off by default (`two_phones_enabled`). Then a second phone takes over with `4002`, as always. On, two phones stay connected and the first action takes the turn. It needs **Require PIN**, the home network and an app that knows about turns.

## Who stays (`sessions.admit`)

One function decides after the PIN was right, from the new `Session` and those that are there. Its table is in CONTEXT.md. In short: two phones that take turns never lose their place to a third one, a phone that comes back replaces only its own old connection (same `share_id`), and in every other case the newest wins.

* `Session` holds everything of one phone: sensitivity, keyboard mode, cursor lock, held buttons, waiting requests, volume and brightness steps. It ends as a whole in `_end_session`, whatever ended the connection.
* `share_id` only tells connections of the same running app apart. It is no login and is never written to the log.
* A phone that vanished without a goodbye keeps its place until the keepalive notices (at most 25 s). If it comes back sooner, its `share_id` gets it in at once. Only a third phone has to wait that long.
* `server.active` and `in_control` mean the phone that has the turn or had it last. With one phone that is simply the connected one.

## Whose turn it is (`turns.Turns`)

* `claim(phone)` is asked once per action, before it is carried out. It costs a comparison and a clock reading, so 120 movements a second stay as cheap as before. There is one timer per turn, not one per message.
* The turn ends `IDLE_S = 1.5` s after the last action. It stays while `_keeps_turn` says so: a held button, a request the PC still works on, a display trial of that phone.
* `is_action` is a list of what is **not** an action. A message type that is added later needs the turn until someone says otherwise.
* **Late frames.** Each turn has a number, and an action counts only from a phone that has echoed the last one (`turn_ack`). So a movement that was on its way while the other phone was in control is dropped, even if the turn is free again when it arrives. Nothing is kept for later.
* `_hand_over` changes the pointer over to the new phone: remainder of the ballistics, text field detection, cursor lock. If the phone in control disconnects, its buttons and lock are released first, then the turn is free.

## What each phone hears

| News | Who gets it |
|---|---|
| `control` | both, whenever a turn starts or ends |
| Answers, `focus`, cursor place | the phone that asked or acted |
| Display trial | the phone that started it; the other one gets the new list. One started in the PC's window: both |
| Sleep timer, approved apps, PC locked | both |

## Turning it off, new PIN

Switch or PIN off: the phone that had the last turn stays, the other one gets `4002`. Switch on: a connected phone that could take turns reconnects once (`1001`), because the app learns about it at login. **New PIN** ends both (`4001`).

## Limits

* Two phones on one PC, not more, and only at home. Over Tailscale the old takeover applies.
* 1.5 s is a trial value. Measured against `--dry-run` on one machine: the other phone may act 1.50 s after the last action, and 4 ms after the phone in control disconnects. Real phones, Wi-Fi and people have not been tried ([steps](../../research/OPEN_QUESTIONS.md#r9-c-i)).
* Windows can't take back what it has already been told. An app that starts slowly may still open after the turn has changed.
* The PC's own mouse and keyboard are never held back.
