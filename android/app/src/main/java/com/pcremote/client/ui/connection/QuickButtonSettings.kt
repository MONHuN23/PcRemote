package com.pcremote.client.ui.connection

import androidx.compose.runtime.Composable
import com.pcremote.client.data.LastButton
import com.pcremote.client.ui.*
import com.pcremote.client.ui.media.icon

internal val LastButton.title: String get() = when (this) {
    LastButton.DOUBLE_CLICK -> "Double click"
    LastButton.ZOOM -> "Zoom 2×"
    LastButton.CONTROLS -> "Controls"
}

/** What the last button of the quick row does. */
@Composable
internal fun QuickButtonSettings(choice: LastButton, onChoice: (LastButton) -> Unit) {
    CategoryLabel("Last button")
    for (option in LastButton.entries) Entry(option.title, when (option) {
        LastButton.DOUBLE_CLICK -> "Clicks twice where the cursor is"
        LastButton.ZOOM -> "Tap again to go back"
        LastButton.CONTROLS -> "Opens the Controls panel"
    }, option.icon, "last_button_${option.name.lowercase()}", chosen = option == choice,
        end = if (option == choice) Glyphs.Check else null) { onChoice(option) }
    Hint("This button stays on the touchpad even when nothing is playing.", "last_button_hint")
}
