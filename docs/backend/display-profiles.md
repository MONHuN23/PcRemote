# Backend Display Profiles (`docs/backend/display-profiles.md`)

> **Modules:** `display_profiles.py`, `display_geometry.py`, `display_setup.py`, `win32_display_targets.py`, `gui_profiles.py`, `gui_profile_view.py` | **Milestone:** `M8.7` | **Wire:** `CONTEXT.md` §6.4 items 16 and 20, §6.5 items 6 and 11

Displays that are connected but off, and saved sets of displays such as Desktop and Cinema. A change goes through the same guard as every other one ([display.md](display.md)): try, 15 seconds, Keep or back.

| Part | Module | Role |
| :--- | :--- | :--- |
| `DisplayProfile`, `capture()`, `resolve()`, `add_display()` | `display_profiles.py` | What is saved, and what it means for the displays that are connected now. No I/O |
| `arrange()` | `display_geometry.py` | Displays next to each other, without gaps or overlaps. No I/O |
| `DisplaySetup` | `display_setup.py` | A fresh look for each request, `revision`, saving, and working out what a change should turn on |
| `list_targets()`, `apply_layout()` | `win32_display_targets.py` | The Windows calls |
| `Arrangement` in `DisplayChangeGuard.start()` | `display_switch.py` | Trial, read-back, undo |
| `ProfilesPage`, `ProfileView` | `gui_profiles.py`, `gui_profile_view.py` | The page in the PC window ([desktop.md](desktop.md)), and one profile on it |

## The list of displays

`list_targets()` asks Windows for all possible paths (`QDC_ALL_PATHS`). That is slow, so it runs only when the user opens the display setup or changes something there, on a thread of its own and with a limit of 5 seconds. While an answer is late no second question is asked.

Windows returns many paths for each monitor. They are merged by adapter and target, and an active path wins.

| `state` | Meaning | Enable |
| :--- | :--- | :--- |
| `active` | on, part of the desktop | — |
| `available` | connected and off | yes |
| `busy` | the graphics card has no free output for it now | no |
| `ambiguous` | no stable key, or the same key as another monitor | no |

"Connected" is what the graphics driver says. A TV in standby or on another input can be in the list or not. The list never says that a screen is lit.

## What is saved

`config.json` key `display_profiles`, written with the shared writer lock (`update_display_profiles`). For each profile: `id`, `name`, the key of its `primary` display, and its `screens` with `key`, `name`, `x`, `y`, `width` and `height`.

* `key` is the stable monitor key that nicknames use, too. Display IDs, adapter numbers and Windows' own structures are never saved, because they don't survive a restart.
* `width` and `height` are for the map and for the positions. The resolution and the refresh rate are not part of a profile: Windows remembers them for each set of displays.
* `name` says which display is missing.
* At most 12 profiles and 16 displays in each. An invalid entry is left out when the file is read, never repaired.
* A new profile with the name Desktop or Cinema gets the id `desktop` or `cinema`; the phone's **Desktop** shortcut looks for it.
* **All displays** (`all`) always exists. It is worked out from what is connected; only its name, its primary display and, if saved, positions are stored.

Saving takes the displays that are on, their positions and the primary one. A mirrored display, or one without a unique key, can't be saved.

## What a profile means today

`resolve()` looks the monitors up by their key each time.

* A display that is missing, or can't be told apart, makes the profile unusable (`missing`, `ambiguous`) and is named. **No other monitor takes its place.** A monitor on another port may get another key, so it counts as missing until the layout is saved again.
* `busy`: the graphics card can't run these displays together.
* A display that is on keeps its resolution. If that makes a gap or an overlap, `arrange()` moves the others as little as possible, because Windows allows neither.
* All displays uses the arrangement that knows most of the displays: its own, the one that is on, then a profile. The rest go to where a profile has them, or to the right.

`revision` is a hash of exactly what was shown: displays, layout and profiles. If any of it is different when a request arrives, nothing happens and the answer is `stale`.

## One change

`apply_layout()` gets the complete set of displays. Displays never come on one after the other.

1. **Choose** one path for each display, each with an output of its own. An active display keeps its output if possible. Paths and modes come from the driver at this moment, never from an earlier look.
2. **Turn on.** First with the modes that Windows remembers for exactly this set (`SDC_TOPOLOGY_SUPPLIED`). If it knows none, the active displays keep their modes and Windows picks them for the new ones. If nothing has to come on, this step is left out.
3. **Wait** up to 1.5 s until Windows lists exactly these displays.
4. **Place** them. Saved positions win over what Windows remembers. Guessed ones, for a display that no profile knows, give way to it.
5. The guard **reads back**. Other displays on, or another primary one, is a failure and goes back at once. The right displays with other sizes or positions are a success with `adjusted`, and the question says so.

Every `SetDisplayConfig` call is checked with `SDC_VALIDATE` first. Our own calls never save the layout during a trial; only Keep does. The rest is the guard's: the undo after 15 s, on disconnect and takeover, one change at a time, and three attempts to go back.

**Another primary display** is chosen for one try. With Keep it becomes the profile's default. With Revert nothing is saved.

## From the PC window

The window can start the same trial. A phone at home may answer it as well. Such a trial belongs to nobody's connection, so a phone that disconnects doesn't undo it. Stopping the server does.

## Who may use it

`auth_ok.display_setup` is there when the PC can do it and the phone is at home. No switch: a phone at home could change the displays before, too. Over Tailscale all of it is refused, like the other layout changes.

Cinema is a name, nothing more. It starts no app, changes no input and turns no TV on. Nothing switches the displays by itself, and no profile is used at startup.

## Limits

* If PcRemote is ended during a trial (Task Manager, power cut), nobody goes back. Step 2 can then have made this set the one that Windows uses for these displays next time. Win+P and Windows Settings > System > Display lead back.
* A driver may refuse a set that it accepted before. The answer is `rejected`, and nothing has changed.
* Windows decides where open windows go. Apps that were on a display that went off may have to be opened again.
* The sound can move with an HDMI display. PcRemote doesn't change the output device.

Nothing of this has run on real displays yet. Steps: [research/OPEN_QUESTIONS.md](../../research/OPEN_QUESTIONS.md#r8-d-m87).
