package com.pcremote.client.ui.connection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.*
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.ui.*
import com.pcremote.client.ui.media.icon
import com.pcremote.client.ui.theme.*
import java.util.Locale

private enum class SettingsPage { ALL, SHORTCUTS, QUICK_BUTTONS }

@Composable
fun SettingsSheet(
    uiState: UiState,
    onSensitivityChange: (Float) -> Unit,
    onScrollSpeedChange: (Float) -> Unit,
    onNaturalScrollChange: (Boolean) -> Unit,
    onHapticsEnabledChange: (Boolean) -> Unit,
    onKeyboardPopupModeChange: (KeyboardPopupMode) -> Unit,
    onReconnect: () -> Unit,
    onSwitchPc: () -> Unit,
    onDismiss: () -> Unit,
    onOpenDisplays: () -> Unit = {},
    onShortcutsChange: (List<KeyboardShortcut>) -> Unit = {},
    onGesturesChange: (GesturePreferences) -> Unit = {},
    onDragLockChange: (Boolean) -> Unit = {},
    onFocusVideoForFullscreenChange: (Boolean) -> Unit = {},
    onLastButtonChange: (LastButton) -> Unit = {},
    onMediaVolumeChange: (MediaVolumeTarget) -> Unit = {},
    onAutoEnterChange: (Boolean) -> Unit = {},
    onLivePreviewChange: (Boolean) -> Unit = {},
    /** Set when Settings was opened from Controls: Back and a swipe down return there. */
    onBack: (() -> Unit)? = null,
) {
    ModalPanel(onBack ?: onDismiss) {
        SettingsSheetContent(uiState, onSensitivityChange, onScrollSpeedChange, onNaturalScrollChange,
            onHapticsEnabledChange, onReconnect, { onDismiss(); onSwitchPc() },
            onKeyboardPopupModeChange = onKeyboardPopupModeChange,
            onOpenDisplays = { onDismiss(); onOpenDisplays() }, onShortcutsChange = onShortcutsChange,
            onGesturesChange = onGesturesChange, onDragLockChange = onDragLockChange,
            onFocusVideoForFullscreenChange = onFocusVideoForFullscreenChange,
            onLastButtonChange = onLastButtonChange, onMediaVolumeChange = onMediaVolumeChange,
            onAutoEnterChange = onAutoEnterChange, onLivePreviewChange = onLivePreviewChange, close = onDismiss, back = onBack)
    }
}

@Composable
fun SettingsSheetContent(
    uiState: UiState,
    onSensitivityChange: (Float) -> Unit,
    onScrollSpeedChange: (Float) -> Unit,
    onNaturalScrollChange: (Boolean) -> Unit,
    onHapticsEnabledChange: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onSwitchPc: () -> Unit,
    modifier: Modifier = Modifier,
    onKeyboardPopupModeChange: (KeyboardPopupMode) -> Unit = {},
    onOpenDisplays: () -> Unit = {},
    onShortcutsChange: (List<KeyboardShortcut>) -> Unit = {},
    onGesturesChange: (GesturePreferences) -> Unit = {},
    onDragLockChange: (Boolean) -> Unit = {},
    onFocusVideoForFullscreenChange: (Boolean) -> Unit = {},
    onLastButtonChange: (LastButton) -> Unit = {},
    onMediaVolumeChange: (MediaVolumeTarget) -> Unit = {},
    onAutoEnterChange: (Boolean) -> Unit = {},
    onLivePreviewChange: (Boolean) -> Unit = {},
    close: () -> Unit = {},
    back: (() -> Unit)? = null,
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.ALL) }
    val scroll = rememberScrollState()
    if (page != SettingsPage.ALL) BackHandler { page = SettingsPage.ALL }
    Column(modifier.testTag("settings_sheet")) {
        PanelHeader(52.dp) {
            val up = if (page != SettingsPage.ALL) ({ page = SettingsPage.ALL }) else back
            if (up != null) ActionTile("Back", Modifier.testTag("settings_back"), Glyphs.ArrowLeft, flat = true, click = up)
            Text(when (page) {
                SettingsPage.ALL -> "Settings"
                SettingsPage.SHORTCUTS -> "Keyboard shortcuts"
                SettingsPage.QUICK_BUTTONS -> "Quick buttons"
            }, Modifier.weight(1f).semantics { heading() }, style = Title)
            Close("close_settings", close)
        }
        val spaced = Arrangement.spacedBy(9.dp)
        when (page) {
            SettingsPage.ALL -> Unit
            SettingsPage.SHORTCUTS -> {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), spaced) {
                    ShortcutSettings(uiState.shortcuts, { onShortcutsChange(it); page = SettingsPage.ALL }) { page = SettingsPage.ALL }
                }
                return
            }
            SettingsPage.QUICK_BUTTONS -> {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), spaced) {
                    QuickButtonSettings(uiState.lastButton, onLastButtonChange)
                }
                return
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll), spaced) {
            CategoryLabel("Touchpad")
            ScaleSlider("Pointer sensitivity", uiState.sensitivity, "slider_sensitivity", onSensitivityChange)
            ScaleSlider("Scroll speed", uiState.scrollSpeed, "slider_scroll_speed", onScrollSpeedChange)
            SwitchRow("Natural scrolling", "Content follows your fingers", "switch_natural_scroll",
                uiState.naturalScroll, change = onNaturalScrollChange)
            SwitchRow("Haptic feedback", "Vibrate for taps, drags and controls", "switch_haptics",
                uiState.hapticsEnabled, change = onHapticsEnabledChange)

            Rule()
            CategoryLabel("Gestures")
            val gestures = uiState.gestures
            SelectField("Two-finger tap", gestures.twoTap, TwoTap.entries, { it.label }, "gesture_two_tap") {
                onGesturesChange(gestures.copy(twoTap = it))
            }
            SelectField("Three-finger tap", gestures.threeTap, ThreeTap.entries, { it.label }, "gesture_three_tap") {
                onGesturesChange(gestures.copy(threeTap = it))
            }
            SelectField("Three-finger swipe", gestures.swipe, ThreeSwipe.entries, { it.label }, "gesture_three_swipe",
                note = "Swipe left for the first action and right for the second.") {
                onGesturesChange(gestures.copy(swipe = it))
            }
            SwitchRow("Double tap to lock drag", "Lift to reposition. Tap to drop." +
                if (uiState.dragLockEnabled) " Single clicks wait briefly." else "", "switch_drag_lock",
                uiState.dragLockEnabled, change = onDragLockChange)
            Hint("Tap to click. Hold to drag. Slide two fingers to scroll. Pinch or spread to zoom.", "gestures_hint")
            LinkButton("Reset gestures", Modifier.fillMaxWidth()) { onGesturesChange(GesturePreferences()) }

            Rule()
            CategoryLabel("Keyboard")
            Text("Auto keyboard", style = Body)
            Segments(listOf("Off" to KeyboardPopupMode.DISABLED, "Manual" to KeyboardPopupMode.MANUAL, "Smart" to KeyboardPopupMode.SMART),
                uiState.keyboardPopupMode, "popup_mode_picker", { "popup_mode_${it.name.lowercase()}" }, onKeyboardPopupModeChange)
            Hint(when (uiState.keyboardPopupMode) {
                KeyboardPopupMode.DISABLED -> "No automatic opening or hints."
                KeyboardPopupMode.MANUAL -> "Show a dot when a PC field is focused."
                KeyboardPopupMode.SMART -> "Open on text-field clicks or Ctrl+T / Ctrl+L."
            } + " PC settings can limit this.", "popup_mode_description")
            Entry("Keyboard shortcuts", "${uiState.shortcuts.size} of ${KeyboardShortcut.LIMIT} pinned", Glyphs.Keyboard,
                "btn_shortcuts") { page = SettingsPage.SHORTCUTS }
            SwitchRow("Auto Enter", "", "switch_auto_enter", uiState.autoEnter, change = onAutoEnterChange)
            SwitchRow("Live typing preview", "", "switch_live_preview", uiState.livePreview, change = onLivePreviewChange)

            Rule()
            CategoryLabel("Video and displays")
            val connected = uiState.connectionState is ConnectionState.Connected
            SwitchRow("Focus video for fullscreen", "Bring the selected video window forward.",
                "focus_video_for_fullscreen", uiState.focusVideoForFullscreen, change = onFocusVideoForFullscreenChange)
            if (connected && uiState.focusVideoForFullscreen && !uiState.media.canTargetFullscreen) {
                Hint("Targeting unavailable on this PC.", "focus_video_unavailable", WarningColor)
            }
            SelectField("Media volume", uiState.mediaVolumeTarget, MediaVolumeTarget.entries, {
                if (it == MediaVolumeTarget.SYSTEM) "Whole PC" else "Application"
            }, "media_volume_target", choose = onMediaVolumeChange)
            if (connected && uiState.displays.supported) {
                val displays = uiState.displays
                Entry("Displays", displays.lockedDisplay?.let { "Cursor locked to ${it.label}" } ?: "${displays.displays.size} active",
                    Glyphs.Displays, "btn_open_displays", click = onOpenDisplays)
            }
            Entry("Quick buttons", uiState.lastButton.title, uiState.lastButton.icon, "btn_quick_buttons") { page = SettingsPage.QUICK_BUTTONS }

            CategoryLabel("Connection")
            Entry("Connect to PC", listOfNotNull(uiState.status, uiState.hostname).joinToString(" · "), Glyphs.Wifi, "btn_connect",
                // On the way there the sheet has the progress and Cancel.
                click = if (connected || uiState.connectionState.attempt != null || uiState.currentHost == null) onSwitchPc else onReconnect)
            if (uiState.currentHost != null) OutlineButton("Switch PC", Modifier.fillMaxWidth().testTag("btn_switch_pc"), click = onSwitchPc)
        }
    }
}

/** Shows the finger's value while dragging and saves once, on release. */
@Composable
private fun ScaleSlider(label: String, saved: Float, tag: String, save: (Float) -> Unit) {
    var draft by remember { mutableStateOf<Float?>(null) }
    val shown = draft ?: saved
    Level(label, "%.2f×".format(Locale.ROOT, shown), shown, .5f..2.5f, tag,
        change = { draft = it },
        finish = { draft?.let(save); draft = null })
}
