package com.pcremote.client.ui.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.pcremote.client.data.LastButton
import com.pcremote.client.ui.media.QuickRowPreview
import com.pcremote.client.ui.media.icon
import com.pcremote.client.ui.theme.*

/** What the last button of the quick row does, with the row as it looks on the touchpad. */
@Composable
internal fun QuickButtonSettings(choice: LastButton, onChoice: (LastButton) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QuickRowPreview(choice)
        Text("Last button", color = TextSecondary, style = CardTitle)
        Column(Modifier.clip(RoundedCornerShape(18.dp)).background(PanelSurface).selectableGroup()) {
            for (option in LastButton.entries) {
                val (label, detail) = when (option) {
                    LastButton.DOUBLE_CLICK -> "Double click" to "Clicks twice where the cursor is"
                    LastButton.ZOOM -> "Zoom 2×" to "Magnifies the PC screen, tap again to go back"
                    LastButton.CONTROLS -> "Controls" to "Opens the Controls panel"
                }
                if (option != LastButton.entries.first()) HorizontalDivider(color = ControlDivider)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 72.dp)
                        .selectable(option == choice, role = Role.RadioButton) { onChoice(option) }
                        .testTag("last_button_${option.name.lowercase()}")
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Icon(option.icon, null, Modifier.size(24.dp), StatusNoteBlue)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Text(label, style = Body)
                        Text(detail, color = TextSecondary, style = Detail)
                    }
                    RadioButton(option == choice, null,
                        colors = RadioButtonDefaults.colors(selectedColor = AccentBlue, unselectedColor = FieldEdge))
                }
            }
        }
        Text("This button stays on the touchpad even when nothing is playing.", color = TextSecondary, style = Detail)
    }
}
