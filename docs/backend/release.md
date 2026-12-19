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
builds with PyInstaller (`--onefile --console`, `pystray`/`Pillow` bundled so `--tray` works),
then smoke-tests `PcRemote.exe --dry-run` by polling `GET http://127.0.0.1:9876/health`.

## 2. Cutting a Release

```powershell
git checkout main
git pull
git tag v0.1.0
git push origin v0.1.0
```

Push the tag; do not create the release by hand on GitHub first. The workflow creates it, and a
hand-made release with the same tag makes the `release` job fail. Bump the tag (`v0.1.1`, …) for each new build.

## 3. The Exe at Runtime

* Entry point `packaging/pcremote_exe.py` calls `pcremote.__main__.main(sys.argv[1:])`, so every CLI flag (`--no-pin`, `--tray`, `--dry-run`, `--verbose`, `--config`) works on the exe.
* Default double-click run: console window, PIN auth on, PIN printed in the log (`PIN: 1234`), WebSocket `9876` + UDP discovery `9877`.
* Config: `config.json` next to the working directory if present, else `%APPDATA%\PcRemote\config.json` (created on first run).
* If startup fails (port in use, bad config), the window waits for Enter so the error stays readable.
* First run: SmartScreen ("More info → Run anyway", exe is unsigned) and a Windows Firewall prompt (allow **Private networks**).
