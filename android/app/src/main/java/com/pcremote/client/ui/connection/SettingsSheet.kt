package com.pcremote.client.ui.connection

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.*
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import java.util.Locale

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
            onLastButtonChange = onLastButtonChange, close = onDismiss, back = onBack)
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
    close: () -> Unit = {},
    back: (() -> Unit)? = null,
) {
    var detail by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    if (detail) {
        ShortcutSettings(uiState.shortcuts, { onShortcutsChange(it); detail = false }) { detail = false }
        return
    }
    Column(modifier.testTag("settings_sheet")) {
        PanelHeader {
            if (back != null) {
                ActionTile("Back", Modifier.testTag("settings_back"), Icons.AutoMirrored.Filled.ArrowBack,
                    flat = true, click = back)
            }
            Text("Settings", Modifier.weight(1f), style = Title)
            Close("close_settings", close)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
            Heading("Touchpad")
            ScaleSlider("Pointer sensitivity", uiState.sensitivity, "slider_sensitivity", onSensitivityChange)
            ScaleSlider("Scroll speed", uiState.scrollSpeed, "slider_scroll_speed", onScrollSpeedChange)
            Toggle("Natural scrolling", "Content follows your fingers", "switch_natural_scroll",
                uiState.naturalScroll, onNaturalScrollChange)
            Toggle("Haptic feedback", "Vibrate for taps, drags and controls", "switch_haptics",
                uiState.hapticsEnabled, onHapticsEnabledChange)
            Heading("Gestures", divider = true)
            val gestures = uiState.gestures
            GesturePicker("Two-finger tap", gestures.twoTap, TwoTap.entries, { it.label }) {
                onGesturesChange(gestures.copy(twoTap = it))
            }
            GesturePicker("Three-finger tap", gestures.threeTap, ThreeTap.entries, { it.label }) {
                onGesturesChange(gestures.copy(threeTap = it))
            }
            GesturePicker("Three-finger swipe", gestures.swipe, ThreeSwipe.entries, { it.label }) {
                onGesturesChange(gestures.copy(swipe = it))
            }
            Toggle("Double tap to lock drag", if (uiState.dragLockEnabled)
                "Lift to reposition. Tap to drop. Single clicks wait briefly."
                else "Lift to reposition. Tap to drop.", "switch_drag_lock",
                uiState.dragLockEnabled, onDragLockChange)
            Text("Tap to click. Hold to drag. Slide two fingers to scroll. Pinch or spread to zoom.",
                color = TextSecondary, style = Detail)
            ActionTile("Reset gestures", flat = true, ink = AccentBlue) { onGesturesChange(GesturePreferences()) }

            Heading("Keyboard", divider = true)
            val mode = uiState.keyboardPopupMode
            val options = listOf(KeyboardPopupMode.DISABLED to "Off", KeyboardPopupMode.MANUAL to "Manual",
                KeyboardPopupMode.SMART to "Smart")
            val description = when (mode) {
                KeyboardPopupMode.DISABLED -> "No automatic opening or hints."
                KeyboardPopupMode.MANUAL -> "Show a dot when a PC field is focused."
                KeyboardPopupMode.SMART -> "Open on text-field clicks or Ctrl+T / Ctrl+L."
            }
            Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Auto keyboard", style = Body)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag("popup_mode_picker")
                        .background(OledBackground, RoundedCornerShape(10.dp))
                        .padding(3.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    options.forEach { (option, label) ->
                        val isSelected = option == mode
                        Row(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) Selected else Color.Transparent)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.Tab,
                                    onClick = { onKeyboardPopupModeChange(option) },
                                )
                                .testTag("popup_mode_${option.name.lowercase()}")
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isSelected) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = OnSelectedBlue,
                                )
                            }
                            Text(
                                text = label,
                                color = if (isSelected) OnSelectedBlue else TextSecondary,
                                style = Compact.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Text(
                    "$description PC settings can limit this.",
                    Modifier.testTag("popup_mode_description"),
                    color = TextSecondary,
                    style = Detail,
                )
            }
            PreferenceRow("Keyboard shortcuts", "${uiState.shortcuts.size} of 5 pinned",
                Modifier.clickable(role = Role.Button) { detail = true }) { Icon(Icons.Default.ChevronRight, null, tint = TextSecondary) }

            Heading("Video and displays", divider = true)
            Toggle("Focus video for fullscreen",
                "Bring the selected video window forward for fullscreen.",
                "focus_video_for_fullscreen", uiState.focusVideoForFullscreen, onFocusVideoForFullscreenChange)
            if (uiState.connectionState is ConnectionState.Connected) {
                if (uiState.focusVideoForFullscreen && !uiState.media.canTargetFullscreen)
                    Text("Targeting unavailable on this PC.", color = TextSecondary, style = Detail)
                if (uiState.displays.supported) {
                    val summary = uiState.displays.lockedDisplay?.let { "Cursor locked to ${it.label}" }
                        ?: uiState.displays.displays.size.let { if (it == 1) "1 display" else "$it displays" }
                    PreferenceRow("Displays", summary,
                        Modifier.testTag("btn_open_displays").clickable(role = Role.Button, onClick = onOpenDisplays)) {
                        Icon(Icons.Default.ChevronRight, null, tint = TextSecondary)
                    }
                }
            }
            Heading("Connection", divider = true)
            PreferenceRow(if (uiState.currentHost == null) "Connect to PC" else "Switch PC",
                uiState.hostname ?: uiState.connectionState.status,
                Modifier.testTag("btn_switch_pc").clickable(role = Role.Button, onClick = onSwitchPc)) {
                Icon(Icons.Default.ChevronRight, null, tint = TextSecondary)
            }
            Heading("Quick buttons", divider = true)
            QuickButtonSettings(uiState.lastButton, onLastButtonChange)
        }
    }
}

@Composable
private fun Heading(label: String, divider: Boolean = false) {
    if (divider) HorizontalDivider(Modifier.padding(vertical = 16.dp), color = SlateBorder)
    Text(label.uppercase(Locale.ROOT), Modifier.padding(bottom = 8.dp), color = TextSecondary,
        style = Category)
}

@Composable
private fun Toggle(name: String, detail: String, tag: String, checked: Boolean, change: (Boolean) -> Unit) {
    PreferenceRow(name, detail, Modifier.testTag(tag).toggleable(checked, role = Role.Switch, onValueChange = change)) {
        Switch(checked, null, colors = SwitchDefaults.colors(
            checkedThumbColor = OnAccent, checkedTrackColor = AccentBlue,
            uncheckedThumbColor = TextSecondary, uncheckedTrackColor = ButtonSurface,
            uncheckedBorderColor = ButtonSurface,
        ))
    }
}

@Composable
private fun PreferenceRow(name: String, detail: String, modifier: Modifier,
    detailTag: String? = null, end: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Body)
            if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 4.dp)
                .then(if (detailTag == null) Modifier else Modifier.testTag(detailTag)),
                color = TextSecondary, style = Detail)
        }
        end()
    }
}

@Composable
private fun <T> GesturePicker(title: String, current: T, options: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        PreferenceRow(title, label(current), Modifier.clickable(role = Role.Button) { open = true }) {
            Icon(Icons.Default.ExpandMore, null, tint = TextSecondary)
        }
        ChoiceMenu(open, { open = false }) {
            for (option in options) ChoiceRow(label(option), option == current) { open = false; choose(option) }
            if (title == "Three-finger swipe") Text("Swipe left for the first action and right for the second.",
                Modifier.padding(horizontal = 16.dp), color = TextSecondary, style = Detail)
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
