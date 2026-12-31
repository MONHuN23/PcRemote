# Frontend Overview (`docs/frontend/overview.md`)

> **Owner:** Gemini (Phase 3) | **Stack:** Kotlin 2.0+, Jetpack Compose (Material 3) | **Location:** `android/`
> **SDK:** `minSdk = 26`, `targetSdk = 35` | **Status:** Implemented. See [the layout and verification matrix](../ux-android.md).

---

## 1. Purpose

The Android app opens directly into a dark, full-screen wireless touchpad between the status bar and dock with a thumb-friendly Quick Controls dock and a native IME Keyboard Overlay for effortless couch control of a TV-connected Windows PC.

---

## 2. Dependencies

| Library | Role |
| :--- | :--- |
| Kotlin 2.0+ / Coroutines | Async state & networking |
| Jetpack Compose + Material 3 | Declarative UI & dark living-room theme |
| `com.squareup.okhttp3:okhttp:4.12+` | WebSocket transport with native `pingInterval` |
| `kotlinx-serialization-json` | Reflection-free JSON wire serialization |
| Jetpack DataStore Preferences (or `SharedPreferences`) | Simple key-value persistence (**no database**) |
| JUnit 4/5, `kotlinx-coroutines-test`, Compose UI Test | Automated testing |

**Forbidden:** Retrofit, Room, Dagger/Hilt. Use simple manual constructor injection (~20 lines in `MainActivity`).

---

## 3. Package Structure (`com.pcremote.client`)

```text
com.pcremote.client/
├── MainActivity.kt                  # Manual DI wiring & edge-to-edge host
├── protocol/Messages.kt             # kotlinx.serialization wire models
├── data/
│   ├── SettingsStore.kt             # Last host, PIN, sensitivity, scroll, haptics
│   ├── UdpDiscoveryClient.kt        # UDP port 9877 broadcast scan
│   └── transport/
│       ├── RemoteTransport.kt       # Transport interface seam
│       ├── OkHttpWebSocketTransport.kt
│       ├── RemoteRoute.kt           # Tailscale address rules, VPN and DNS check
│       └── LoopbackMockTransport.kt # In-memory mock for UI/offline tests
└── ui/
    ├── RemoteViewModel.kt           # Single immutable UiState via StateFlow
    ├── touchpad/
    │   ├── GestureProcessor.kt      # Pure Kotlin px -> mm & gesture state machine
    │   └── TouchpadScreen.kt        # Full-screen touchpad + status bar
    ├── Panel.kt                     # Shared work panels, modals and notices
    ├── Controls.kt                  # Shared actions and choices
    ├── Turns.kt                     # What rests while another phone is in control (M9.8)
    ├── PercentSlider.kt             # Contextual app volume and brightness
    ├── media/MediaSheet.kt
    ├── windows/WindowsPanel.kt      # The window in front, and moving it (M8.9)
    ├── windows/WindowList.kt        # The list of open windows from the PC (M9.1), drawn by WindowGroups.kt
    ├── windows/WindowPick.kt        # The chosen window and its actions (M9.2), drawn by WindowDetails.kt
    ├── display/DisplaySheet.kt
    ├── display/ProfilesSheet.kt     # Display profiles and displays that are off (M8.7)
    ├── connection/SettingsSheet.kt
    ├── controls/QuickControlsDock.kt
    ├── keyboard/KeyboardSheet.kt
    ├── connection/ConnectionSheet.kt
    ├── connection/ConnectionNotice.kt # The phone's attempts, on the pad and in the sheet (M9.7)
    ├── connection/RemoteAccess.kt   # Tailscale address, Local / Tailscale choice
    └── theme/Theme.kt               # Low-glare OLED/dark-slate palette
```

---

## 4. Architecture Principles

* **Unidirectional Data Flow:** `RemoteViewModel` exposes one immutable `StateFlow<UiState>`; UI composables emit intents.
* **No Database:** Key-value settings only via `SettingsStore` (no SQLite/Room).
* **Pure Gesture Math:** `GestureProcessor.kt` has zero Compose/Android UI dependencies so it can be deterministically unit-tested on the JVM.
