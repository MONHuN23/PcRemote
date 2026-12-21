package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.KeyboardPopupMode
import com.pcremote.client.ui.UiState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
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
    onDragLockChange: (Boolean) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        SettingsSheetContent(
            uiState = uiState,
            onSensitivityChange = onSensitivityChange,
            onScrollSpeedChange = onScrollSpeedChange,
            onNaturalScrollChange = onNaturalScrollChange,
            onHapticsEnabledChange = onHapticsEnabledChange,
            onKeyboardPopupModeChange = onKeyboardPopupModeChange,
            onReconnect = {
                onReconnect()
                onDismiss()
            },
            onSwitchPc = {
                onDismiss()
                onSwitchPc()
            },
            onDragLockChange = onDragLockChange,
            onOpenDisplays = {
                onDismiss()
                onOpenDisplays()
            },
        )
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
    onDragLockChange: (Boolean) -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
            .testTag("settings_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Touchpad Settings",
            style = MaterialTheme.typography.titleLarge,
        )

        // Pointer Sensitivity
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Pointer Sensitivity",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = String.format(Locale.US, "%.2fx", uiState.sensitivity),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = uiState.sensitivity,
                onValueChange = onSensitivityChange,
                valueRange = 0.5f..2.5f,
                modifier = Modifier.testTag("slider_sensitivity"),
            )
        }

        // Scroll Speed
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Scroll Speed",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = String.format(Locale.US, "%.2fx", uiState.scrollSpeed),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = uiState.scrollSpeed,
                onValueChange = onScrollSpeedChange,
                valueRange = 0.5f..2.5f,
                modifier = Modifier.testTag("slider_scroll_speed"),
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Natural Scrolling
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Natural Scrolling",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = "Content tracks finger direction",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = uiState.naturalScroll,
                onCheckedChange = onNaturalScrollChange,
                modifier = Modifier.testTag("switch_natural_scroll"),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Double tap to lock drag", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Lift to reposition. Tap to drop. Single clicks wait briefly.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(uiState.dragLockEnabled, onDragLockChange, Modifier.testTag("switch_drag_lock"))
        }

        // Haptic Feedback
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Haptic Feedback",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = "Tactile ticks for taps, drags, and controls",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = uiState.hapticsEnabled,
                onCheckedChange = onHapticsEnabledChange,
                modifier = Modifier.testTag("switch_haptics"),
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        KeyboardPopupModeSelector(
            mode = uiState.keyboardPopupMode,
            onModeChange = onKeyboardPopupModeChange,
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (uiState.connectionState is ConnectionState.Connected && uiState.displays.supported) {
            DisplaysRow(uiState = uiState, onOpenDisplays = onOpenDisplays)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onReconnect,
                modifier = Modifier
                    .weight(1f)
                    .testTag("btn_reconnect"),
            ) {
                Text("Reconnect")
            }
            Button(
                onClick = onSwitchPc,
                modifier = Modifier
                    .weight(1f)
                    .testTag("btn_switch_pc"),
            ) {
                Text("Switch PC")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

/** Settings entry for the Displays card (also reachable from the top bar with 2+ screens). */
@Composable
private fun DisplaysRow(uiState: UiState, onOpenDisplays: () -> Unit) {
    val displays = uiState.displays
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Displays",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = displays.lockedDisplay?.let { "Cursor locked to ${it.label}" }
                    ?: if (displays.available && displays.displays.isNotEmpty()) {
                        "${displays.displays.size} on the PC · jump or lock the cursor"
                    } else {
                        "Jump the cursor to a screen or lock it there"
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(
            onClick = onOpenDisplays,
            modifier = Modifier.testTag("btn_open_displays"),
        ) {
            Text("Choose")
        }
    }
}

private data class PopupModeOption(
    val mode: KeyboardPopupMode,
    val label: String,
    val description: String,
)

private val POPUP_MODE_OPTIONS = listOf(
    PopupModeOption(
        KeyboardPopupMode.DISABLED,
        "Off",
        "Never opens by itself. The PC doesn't watch for text fields.",
    ),
    PopupModeOption(
        KeyboardPopupMode.MANUAL,
        "Manual",
        "Never opens by itself; the Keyboard button shows a dot when a PC text field is focused.",
    ),
    PopupModeOption(
        KeyboardPopupMode.SMART,
        "Smart",
        "Opens when you tap into a text field or press Ctrl+T / Ctrl+L. Buttons that only move " +
            "focus (e.g. a sidebar menu) just show the dot.",
    ),
)

/** Off / Manual / Smart choice for the automatic phone keyboard (M5.1). */
@Composable
private fun KeyboardPopupModeSelector(
    mode: KeyboardPopupMode,
    onModeChange: (KeyboardPopupMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Auto Keyboard",
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in POPUP_MODE_OPTIONS) {
                FilterChip(
                    selected = option.mode == mode,
                    onClick = { onModeChange(option.mode) },
                    label = { Text(option.label) },
                    modifier = Modifier.testTag("popup_mode_${option.mode.name.lowercase()}"),
                )
            }
        }
        Text(
            text = POPUP_MODE_OPTIONS.first { it.mode == mode }.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("popup_mode_description"),
        )
    }
}
