package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplayTarget
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

private val displayShape = RoundedCornerShape(16.dp)
/** Narrow phones get smaller words, so that a name keeps its line. */
private val narrow: Boolean @Composable get() = LocalConfiguration.current.screenWidthDp < 370
private val small: TextStyle @Composable get() = if (narrow) Detail.copy(fontSize = 12.sp, lineHeight = 17.sp) else Detail

@Composable
private fun DisplayCard(title: String, chosen: Boolean, modifier: Modifier, actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    val name: @Composable (Modifier) -> Unit = { place ->
        Text(title, place.padding(start = 4.dp), TextPrimary, style = if (narrow) CardTitle else Body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Column(
        Modifier.fillMaxWidth().clip(displayShape).background(if (chosen) Selected else CardSurface)
            .border(1.dp, if (chosen) SelectedBorder else CardSurface, displayShape).then(modifier)
            .padding(start = 8.dp, end = 8.dp, top = if (narrow) 5.dp else 8.dp, bottom = if (narrow) 9.dp else 12.dp),
        Arrangement.spacedBy(if (narrow) 2.dp else 4.dp),
    ) {
        if (largeText) {
            name(Modifier.padding(top = 6.dp))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(3.dp, Alignment.End), Alignment.CenterVertically, actions)
        } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
            name(Modifier.weight(1f))
            actions()
        }
        content()
    }
}

/** One display of the desktop. A tap selects it, which moves nothing. */
@Composable
internal fun DisplayRow(
    selected: Boolean, onSelect: () -> Unit, onBrightness: (Int) -> Unit, numbered: Boolean, index: Int,
    display: DisplayInfo, cursorHere: Boolean, locked: Boolean, onJump: () -> Unit, onLock: (Boolean) -> Unit, onRename: () -> Unit,
) = DisplayCard(
    if (numbered) "${index + 1} · ${display.label}" else display.label, selected,
    Modifier.testTag("display_row_$index").semantics { this.selected = selected }.clickable(role = Role.Button, onClick = onSelect),
    actions = {
        if (display.canRename) ActionTile("Rename ${display.label}", Modifier.testTag("display_rename_$index"), Glyphs.Pencil,
            flat = true, click = onRename)
        ActionTile("Jump to ${display.label}", Modifier.testTag("display_jump_$index"), label = "Jump", padding = 11.dp,
            style = if (narrow) Compact else Body, click = onJump)
        ActionTile(if (locked) "Unlock cursor from ${display.label}" else "Lock cursor to ${display.label}",
            Modifier.testTag("display_lock_$index").semantics { toggleableState =
                androidx.compose.ui.state.ToggleableState(locked) },
            if (locked) Glyphs.Lock else Glyphs.LockOpen, flat = true, ink = if (locked) StatusNoteBlue else TextPrimary) { onLock(!locked) }
    },
) {
    val ink = if (selected) OnSelectedBlue else TextSecondary
    Text(listOfNotNull(display.name.takeIf { display.nickname != null }, displayDetails(display)).joinToString(" · "),
        Modifier.padding(horizontal = 4.dp), ink, style = small)
    val status = listOfNotNull("Primary display".takeIf { display.primary }, "Cursor here".takeIf { cursorHere },
        "Locked".takeIf { locked })
    if (status.isNotEmpty()) Text(status.joinToString(" · "), Modifier.padding(horizontal = 4.dp).testTag("display_row_status_$index"),
        if (selected) OnSelectedBlue else StatusNoteBlue, style = small)
    val level = display.brightness?.takeIf { selected && it in 0..100 } ?: return@DisplayCard
    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(1.dp).background(BrightnessDivider))
    PercentSlider(id = display.id, label = "Brightness", percent = level, tag = "slider_brightness_$index", inlineValue = true,
        send = onBrightness)
}

/** A display that is connected but not part of the Windows desktop. */
@Composable
internal fun OffDisplay(target: DisplayTarget, enabled: Boolean, onEnable: () -> Unit) = DisplayCard(
    target.label, false, Modifier.testTag("display_off_${target.id}"),
    actions = {
        if (target.state == "available") {
            ActionTile("Enable ${target.label}", Modifier.testTag("display_enable_${target.id}"), label = "Enable",
                enabled = enabled, primary = true, style = if (narrow) Compact else Body, click = onEnable)
        } else Spacer(Modifier.heightIn(min = 32.dp))
    },
) {
    Text(
        when (target.state) {
            "available" -> listOfNotNull(target.name.takeIf { target.nickname != null },
                if (target.width != null && target.height != null) "${target.width} × ${target.height}" else null,
                "Off").joinToString(" · ")
            "ambiguous" -> "The PC can’t tell it apart from another display"
            else -> "The graphics card has no free output for it"
        },
        Modifier.padding(horizontal = 4.dp), TextSecondary, style = small,
    )
}
