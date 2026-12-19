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

Alternatively, without git: on GitHub open **Releases → Draft a new release → Choose a tag → type
`v0.1.0` → Create new tag on publish → Publish release**. The tag triggers the workflow, which sees the
existing release and attaches `PcRemote.exe` to it a few minutes later; `.github/workflows/android.yml` attaches the debug-signed phone app as `PcRemote.apk` to the same release (and uploads it as a `PcRemote-android` artifact on every PR that touches `android/`). Bump the tag (`v0.1.1`, …) for each new build.

## 3. The Exe at Runtime

* Entry point `packaging/pcremote_exe.py` calls `pcremote.__main__.main(sys.argv[1:])`, so every CLI flag (`--no-pin`, `--tray`, `--dry-run`, `--verbose`, `--config`) works on the exe.
* Default double-click run: console window, PIN auth on, PIN printed in the log (`PIN: 1234`), WebSocket `9876` + UDP discovery `9877`.
* Config: `config.json` next to the working directory if present, else `%APPDATA%\PcRemote\config.json` (created on first run).
* If startup fails (port in use, bad config), the window waits for Enter so the error stays readable.
* First run: SmartScreen ("More info → Run anyway", exe is unsigned) and a Windows Firewall prompt (allow **Private networks**).
