# Frontend Testing Strategy (`docs/frontend/testing.md`)

> **Location:** `android/app/src/test/java/com/pcremote/client/`
> **Offline Seam:** Use `LoopbackMockTransport` so UI and ViewModel tests run with no Windows host needed.

---

## 1. Planned Test Files

| Test File | Milestone | Required Coverage |
| :--- | :--- | :--- |
| `ProtocolTest.kt` | `M3.1` | Exact JSON serialization/deserialization round-trips matching every `CONTEXT.md` §6 example |
| `GestureProcessorTest.kt` | `M3.3` | `px -> mm` conversion across 320 dpi and 520 dpi; 1-finger tap vs move slop; 2-finger tap vs scroll disambiguation; long-press drag & guaranteed `up` on cancel; `historical` sample coalescing |
| `RemoteViewModelTest.kt` | `M3.2`, `M3.6` | Discovery deduplication; saved-server auto-connect on launch; wrong-PIN (`4001`) prompt; session replaced (`4002`) stop-retry; manual IP fallback; sensitivity `config` dispatch |
| Compose UI Tests | `M3.4`, `M3.5` | Quick controls tap & hold auto-repeat via `LoopbackMockTransport`; Compose-mode batch send + Enter-after-send switch state; Backspace/arrow hold auto-repeat (stops on release or real drag, survives small drift); Live Keystroke sentinel diffing; shortcut pill `key`+`modifiers` payloads |

---

## 2. Running Tests

From `android/` run the unit tests and debug build.

```powershell
./gradlew testDebugUnitTest assembleDebug
```

After both backend (`pytest backend/tests`) and Android tests pass, execute the real-hardware couch/TV checklist in section E of [IMPLEMENTATION_PLAN.md](../../IMPLEMENTATION_PLAN.md) after both isolated dry-run checks.
