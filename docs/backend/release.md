# Backend Release Build (`docs/backend/release.md`)

> **Goal:** a double-clickable `PcRemote.exe` (no Python needed) published as a GitHub Release.
> **Files:** `.github/workflows/backend.yml`, `backend/packaging/pcremote_exe.py`

---

## 1. What the Workflow Does

| Trigger | Jobs |
| :--- | :--- |
| Push to `main` touching `backend/**` | `test` — `pytest` on Ubuntu (mock input only, never moves a cursor) |
| Pull request, or manual **Run workflow** (Actions tab) | `test` → `build-windows` — exe uploaded as the `PcRemote-windows` artifact (no release) |
| Push of a tag `v*` (e.g. `v0.1.0`) | `test` → `build-windows` → `release` — GitHub Release `PcRemote vX.Y.Z` with `PcRemote.exe` attached |

`build-windows` runs on `windows-latest` with Python 3.12, stamps `__version__` from the tag,
runs the focus + desktop + media tests on real Windows (plus a best-effort step that pauses/seeks a real
Edge/Chrome tab through Windows media sessions), builds with PyInstaller (`--onefile --windowed`, icon from
`packaging/make_icon.py`, `customtkinter` data + `pystray`/`Pillow` bundled; the PyWinRT `[media]` packages are
collected by the hook PyWinRT ships), then smoke-tests the exe: window mode `--dry-run` must answer
`GET http://127.0.0.1:9876/health` and log `desktop window ready`, a second launch must hand over to the first and
exit 0, `--no-gui --dry-run` must answer `/health` too, and a real (non-dry-run) start must load the bundled WinRT
media packages (log `media session control active (WinRtMediaProvider)`).

## 2. Cutting a Release

```powershell
git checkout main
git pull
git tag v0.1.0
git push origin v0.1.0
```

Alternatively, without git: on GitHub open **Releases → Draft a new release → Choose a tag → type
`v0.1.0` → Create new tag on publish → Publish release**. The tag triggers the workflow, which sees the
existing release and attaches `PcRemote.exe` to it a few minutes later; `.github/workflows/android.yml` attaches the debug-signed phone app as `PcRemote.apk` to the same release (and uploads it as a `PcRemote-android` artifact on every PR that touches `android/`). Bump the tag (`v0.1.1`, …) for each new build.

## 3. The Exe at Runtime

* Entry point `packaging/pcremote_exe.py` calls `pcremote.__main__.main(sys.argv[1:], default_gui=True)`, so every CLI flag (`--no-gui`, `--minimized`, `--no-pin`, `--dry-run`, `--verbose`, `--config`) works on the exe.
* Default double-click run: the PcRemote window (status, IP + port, PIN, settings) + tray icon, WebSocket `9876` + UDP discovery `9877`. Closing the window keeps it running in the tray; **Quit** stops it. A second launch shows the running window. See [desktop.md](desktop.md).
* `--no-gui`: console server; the windowed exe attaches to the terminal it was started from (or opens a console).
* Config: `config.json` next to the working directory if present, else `%APPDATA%\PcRemote\config.json` (created on first run).
* If startup fails (port in use, bad config), window mode shows it in a message box / the status line; `--no-gui` waits for Enter in a console it opened itself. Window mode logs to `pcremote.log` next to `config.json`.
* First run: SmartScreen ("More info → Run anyway", exe is unsigned) and a Windows Firewall prompt (allow **Private networks**).
