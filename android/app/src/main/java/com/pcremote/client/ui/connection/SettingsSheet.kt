package com.pcremote.client.ui.connection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
    onReconnect: () -> Unit,
    onSwitchPc: () -> Unit,
    onDismiss: () -> Unit,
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
            onReconnect = {
                onReconnect()
                onDismiss()
            },
            onSwitchPc = {
                onDismiss()
                onSwitchPc()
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
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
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
