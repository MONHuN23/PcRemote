package com.pcremote.client.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.ui.connection.SpinningLoader
import com.pcremote.client.ui.theme.*
import java.util.Locale

/** The parts that every panel is made of, as in docs/mockups/pcremote-m8-interactive.html. */

internal val buttonShape = RoundedCornerShape(17.dp)
internal val fieldShape = RoundedCornerShape(13.dp)
internal val cardShape = RoundedCornerShape(20.dp)
internal const val DISABLED_ALPHA = .42f

/** Large text leaves no room for several columns. */
internal val largeText: Boolean @Composable get() = LocalDensity.current.fontScale > 1.3f

/** The small heading over a part of a panel. Screen readers get [text] as it is written. */
@Composable
internal fun CategoryLabel(text: String, modifier: Modifier = Modifier) = Text(
    text.uppercase(Locale.ROOT),
    modifier.padding(top = 9.dp, bottom = 2.dp).semantics { heading(); contentDescription = text },
    TextSecondary, style = Category,
)

@Composable
internal fun Rule(modifier: Modifier = Modifier) =
    Box(modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(ControlDivider))

@Composable
internal fun Hint(text: String, tag: String, color: Color = TextSecondary, modifier: Modifier = Modifier) =
    Text(text, modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }, color, style = Detail)

/** A loading line paired with a rotating indicator (F-16). */
@Composable
internal fun LoadingHint(text: String, tag: String, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        SpinningLoader(TextSecondary, 16.dp)
        Hint(text, tag)
    }

/** An amber note in a box of its own. */
@Composable
internal fun Caution(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.fillMaxWidth().background(NoteSurface, RoundedCornerShape(12.dp)).padding(12.dp), NoteText, style = Detail)

/** A button that is only an outline. */
@Composable
internal fun OutlineButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null,
    name: String = label, click: () -> Unit) =
    ActionTile(name, modifier, icon, label = label, enabled = enabled, flat = true, outlined = true, click = click)

/** A button that is only blue words. */
@Composable
internal fun LinkButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, click: () -> Unit) =
    ActionTile(label, modifier, enabled = enabled, flat = true, ink = StatusNoteBlue, padding = 6.dp, click = click)

/** An icon over its name, with an optional concise subtitle. */
@Composable
internal fun TileButton(
    label: String, modifier: Modifier, enabled: Boolean = true, name: String = label,
    detail: String = "",
    icon: @Composable () -> Unit, click: () -> Unit,
) {
    val usable = canAct(enabled)
    val source = remember { MutableInteractionSource() }
    val lit = source.collectIsPressedAsState().value
    val focused by source.collectIsFocusedAsState()
    Column(
        modifier.heightIn(min = 62.dp).alpha(if (usable) 1f else DISABLED_ALPHA)
            .background(if (lit) Selected else ControlSurface, buttonShape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, buttonShape) else Modifier)
            .semantics(mergeDescendants = true) { if (name != label) contentDescription = name }
            .clickable(source, null, usable, role = Role.Button, onClick = click)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        Arrangement.spacedBy(if (detail.isNotEmpty()) 3.dp else 5.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        icon()
        Text(label, style = Compact, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) {
            Text(detail, color = TextSecondary, style = Detail.copy(fontSize = 11.sp, lineHeight = 14.sp),
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TileButton(
    label: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, detail: String = "", click: () -> Unit,
) = TileButton(label, modifier, enabled, detail = detail, icon = { Icon(icon, null, Modifier.size(24.dp), TextPrimary) }, click = click)

/** Rows of [columns] equal parts, fewer where large text needs the room. */
@Composable
internal fun Grid(columns: Int, items: List<@Composable (Modifier) -> Unit>, gap: Dp = 8.dp) {
    val fit = if (largeText) maxOf(1, columns / 2) else columns
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in items.chunked(fit)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(gap)) {
                for (item in row) item(Modifier.weight(1f).fillMaxHeight())
                repeat(fit - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A row over the whole width: an icon, a name with a line under it, and what it leads to. */
@Composable
internal fun Entry(
    name: String, detail: String, icon: ImageVector, tag: String, flat: Boolean = false, chosen: Boolean? = null,
    end: ImageVector? = Glyphs.ChevronRight, enabled: Boolean = true, click: () -> Unit,
) = Entry(name, detail, tag, flat = flat, chosen = chosen, enabled = enabled, click = click,
    icon = { Icon(icon, null, Modifier.size(24.dp), ItemIcon) },
    end = { if (end != null) Icon(end, null, Modifier.size(19.dp), if (chosen == true) OnSelectedBlue else TextSecondary) })

@Composable
internal fun Entry(
    name: String, detail: String, tag: String, modifier: Modifier = Modifier, flat: Boolean = false, chosen: Boolean? = null,
    enabled: Boolean = true, clickLabel: String? = null, icon: @Composable () -> Unit = {},
    end: @Composable () -> Unit = {}, click: () -> Unit,
) {
    val usable = canAct(enabled)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).alpha(if (usable) 1f else DISABLED_ALPHA)
            .background(if (chosen == true || pressed) Selected else if (flat) Color.Transparent else ControlSurface, buttonShape)
            .then(if (focused) Modifier.border(2.dp, AccentBlue, buttonShape) else Modifier)
            .then(if (chosen != null) Modifier.semantics { selected = chosen } else Modifier)
            .clickable(source, null, usable, clickLabel, Role.Button, onClick = click).testTag(tag)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically,
    ) {
        icon()
        Column(Modifier.weight(1f)) {
            Text(name, color = if (chosen == true) OnSelectedBlue else TextPrimary, style = Body.copy(lineHeight = 19.sp), maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 2.dp), TextSecondary, style = Detail)
        }
        end()
    }
}

/** A switch over the whole width. */
@Composable
internal fun SwitchRow(name: String, detail: String, tag: String, checked: Boolean, modifier: Modifier = Modifier,
    change: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(buttonShape).testTag(tag)
            .toggleable(checked, role = Role.Switch, onValueChange = change).padding(horizontal = 12.dp, vertical = 10.dp),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Body.copy(lineHeight = 19.sp))
            if (detail.isNotEmpty()) Text(detail, Modifier.padding(top = 2.dp), TextSecondary, style = Detail)
        }
        Box(Modifier.size(46.dp, 26.dp).background(if (checked) AccentBlue else SwitchOff, CircleShape).padding(3.dp)) {
            Box(Modifier.align(if (checked) Alignment.CenterEnd else Alignment.CenterStart).size(20.dp)
                .background(if (checked) OnAccent else SwitchThumb, CircleShape))
        }
    }
}

/** One of a few, all in sight. The tag of a choice is [tag]_ and its name in lower case. */
@Composable
internal fun <T> Segments(options: List<Pair<String, T>>, chosen: T, tag: String, optionTag: (T) -> String, choose: (T) -> Unit,
    height: Dp = 48.dp) {
    Row(
        Modifier.fillMaxWidth().testTag(tag).background(SegmentSurface, RoundedCornerShape(15.dp)).padding(3.dp).selectableGroup(),
        Arrangement.spacedBy(2.dp),
    ) {
        for ((label, option) in options) {
            val on = option == chosen
            Box(
                Modifier.weight(1f).heightIn(min = height).clip(RoundedCornerShape(12.dp))
                    .background(if (on) Selected else Color.Transparent)
                    .selectable(on, role = Role.Tab) { choose(option) }.testTag(optionTag(option)).padding(4.dp),
                Alignment.Center,
            ) {
                Text(label, color = if (on) OnSelectedBlue else TextSecondary, style = Control.copy(fontSize = 14.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One of several: the chosen one in a field that opens the others. */
@Composable
internal fun <T> SelectField(
    label: String, current: T?, options: List<T>, name: (T) -> String, tag: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, optionTag: ((T) -> String)? = null, note: String? = null, none: String = "", choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, Modifier.padding(bottom = 5.dp).clearAndSetSemantics {}, TextSecondary, style = Detail)
        Box {
            val source = remember { MutableInteractionSource() }
            val focused by source.collectIsFocusedAsState()
            val shown = current?.let(name) ?: none
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).alpha(if (enabled) 1f else DISABLED_ALPHA)
                    .background(FieldSurface, fieldShape)
                    .border(if (focused || open) 2.dp else 1.dp, if (focused || open) AccentBlue else FieldLine, fieldShape)
                    .semantics { contentDescription = "$label, $shown" }
                    .clickable(source, null, enabled, "Choose", Role.DropdownList) { open = true }.testTag(tag)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Text(shown, Modifier.weight(1f), style = Field, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Icon(Glyphs.ChevronDown, null, Modifier.size(18.dp), TextPrimary)
            }
            ChoiceMenu(open, { open = false }) {
                for (option in options) ChoiceRow(name(option), option == current,
                    if (optionTag != null) Modifier.testTag(optionTag(option)) else Modifier) { open = false; choose(option) }
                if (note != null) Text(note, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), TextSecondary, style = Detail)
            }
        }
    }
}

/** A card with an edge. */
@Composable
internal fun OutlineCard(modifier: Modifier = Modifier, fill: Color = CardSurface, gap: Dp = 10.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(cardShape).background(fill).border(1.dp, CardEdge, cardShape).padding(14.dp),
        Arrangement.spacedBy(gap), content = content)
