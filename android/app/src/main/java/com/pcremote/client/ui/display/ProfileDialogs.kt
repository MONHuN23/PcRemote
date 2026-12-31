package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pcremote.client.protocol.DisplayInfo
import com.pcremote.client.protocol.DisplayProfile
import com.pcremote.client.protocol.DisplayTarget
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

/** What [profile] turns on and off. [onTry] gets the primary display when the user picked another one. */
@Composable
internal fun ProfilePreview(
    profile: DisplayProfile, targets: List<DisplayTarget>, label: (String) -> String,
    onCancel: () -> Unit, onTry: (String?) -> Unit,
) {
    var picked by rememberSaveable(profile.id) { mutableStateOf<String?>(null) }
    val primary = picked?.takeIf { id -> profile.displays.any { it.id == id } } ?: profile.primary
    val layout = profileLayout(profile, primary, label)
    // The right displays can be on in other places: then trying it puts them back.
    val same = profile.active && primary == profile.primary && profile.displays.all { place ->
        targets.any { it.id == place.id && it.x == place.x && it.y == place.y }
    }
    ProfileDialog(profile.name, "profile_preview", "Try layout", !same, onCancel,
        { onTry(primary.takeIf { it != profile.primary }) }) {
        LayoutMap(layout, "Layout of ${profile.name}", "profile_preview_map")
        PrimaryPicker("Default primary display", layout, true, "profile_preview_primary") { picked = it }
        Column(Modifier.testTag("profile_preview_displays"), Arrangement.spacedBy(6.dp)) {
            val ids = layout.map { it.id }
            for (display in layout) Outcome(display.label, if (display.primary) "Primary" else "On", true)
            for (target in targets.filter { it.id !in ids }) Outcome(target.label, "Off", false)
        }
        if (profile.missing.isNotEmpty()) Hint("Can’t be used now: ${profile.missing.joinToString()}", "profile_preview_missing", WarningColor)
        Hint(if (same) "This layout is on now." else "Try for 15 seconds. Keep saves the primary display for this profile. " +
            "Panel power stays unchanged.", "profile_preview_hint")
    }
}

@Composable
private fun Outcome(name: String, what: String, on: Boolean) =
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.weight(1f), style = Control)
        Text(what, color = if (on) StatusNoteBlue else TextSecondary, style = Detail)
    }

/** The name, default primary display and layout of [profile], or of a new one (null). */
@Composable
internal fun ProfileEditor(
    profile: DisplayProfile?, all: List<DisplayProfile>, now: List<DisplayInfo>, label: (String) -> String,
    onCancel: () -> Unit, onSave: (name: String, primary: String?, capture: Boolean) -> Unit,
) {
    val suggested = remember { listOf("Desktop", "Cinema").firstOrNull { name -> all.none { it.name.equals(name, true) } } }
    var name by rememberSaveable { mutableStateOf(profile?.name ?: suggested.orEmpty()) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var capture by rememberSaveable { mutableStateOf(profile == null) }
    val usual = if (capture) now.find { it.primary }?.id else profile?.primary
    val shown = if (capture) now else profile?.let { profileLayout(it, usual, label) }.orEmpty()
    val primary = picked?.takeIf { id -> shown.any { it.id == id } }
    val layout = shown.map { it.copy(primary = it.id == (primary ?: usual)) }
    val trimmed = name.trim()
    val taken = all.any { it.id != profile?.id && it.name.equals(trimmed, ignoreCase = true) }
    ProfileDialog(if (profile == null) "Save current layout" else "Edit profile", "profile_editor", "Save",
        trimmed.isNotEmpty() && !taken, onCancel, { onSave(trimmed, primary, capture) }) {
        OutlinedTextField(name, { value ->
            val line = value.filterNot(Char::isISOControl)
            val count = minOf(line.codePointCount(0, line.length), DisplayProfile.MAX_NAME_LENGTH)
            name = line.substring(0, line.offsetByCodePoints(0, count))
        }, Modifier.fillMaxWidth().testTag("profile_name"), label = { Text("Profile name") }, singleLine = true,
            isError = taken, supportingText = if (taken) ({ Text(NAME_TAKEN) }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
        if (layout.isNotEmpty()) {
            LayoutMap(layout, "Saved layout", "profile_editor_map")
            PrimaryPicker("Default primary display", layout, true, "profile_editor_primary") { picked = it }
        } else if (profile != null) {
            Hint(profileProblem(profile).orEmpty(), "profile_editor_problem", WarningColor)
        }
        if (profile != null) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(capture, role = Role.Switch) { capture = it }
                .testTag("profile_capture"), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use the current layout", style = Control)
                    Text("Saves which displays are on now and where they are.", color = TextSecondary, style = Detail)
                }
                Switch(capture, null)
            }
        }
        Hint("Used when you apply this profile. Saving doesn’t change your displays.", "profile_editor_hint")
    }
}

/** Which of [displays] is the primary one. With a single display there is nothing to pick. */
@Composable
internal fun PrimaryPicker(name: String, displays: List<DisplayInfo>, enabled: Boolean, tag: String, onPick: (String) -> Unit) {
    fun numbered(index: Int) = "${index + 1} · ${displays[index].label}"
    var open by remember { mutableStateOf(false) }
    val current = displays.indexOfFirst { it.primary }
    val choice = displays.size > 1
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(ControlSurface)
                .then(if (choice) Modifier.clickable(enabled = enabled, onClickLabel = "Choose", role = Role.DropdownList) {
                    open = true
                } else Modifier)
                .testTag(tag).semantics(mergeDescendants = true) {}.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, color = TextSecondary, style = Detail)
                Text(listOfNotNull(if (current >= 0) numbered(current) else "Unknown",
                    "Only display".takeIf { !choice }).joinToString(" · "),
                    color = if (enabled || !choice) TextPrimary else DisabledInk, style = Control)
            }
            if (choice) Icon(Icons.Default.ExpandMore, null, tint = if (enabled) TextSecondary else DisabledInk)
        }
        ChoiceMenu(open && enabled && choice, { open = false }) {
            displays.forEachIndexed { index, display ->
                ChoiceRow(numbered(index), index == current) {
                    open = false
                    if (index != current) onPick(display.id)
                }
            }
        }
    }
}

/** Its buttons stay in sight while the rest scrolls. Tagged [tag], [tag]_cancel and [tag]_confirm. */
@Composable
private fun ProfileDialog(
    title: String, tag: String, yes: String, enabled: Boolean,
    onCancel: () -> Unit, onConfirm: () -> Unit, body: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.imePadding().padding(16.dp).widthIn(max = 400.dp).background(SlateSurface, shape)
            .border(1.dp, CardEdge, shape).padding(18.dp).testTag(tag), Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.semantics { heading() }, style = Headline)
                body()
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                val round = RoundedCornerShape(14.dp)
                ActionTile("Cancel", Modifier.weight(1f).testTag("${tag}_cancel"), shape = round, click = onCancel)
                ActionTile(yes, Modifier.weight(1f).testTag("${tag}_confirm"), enabled = enabled, primary = true,
                    shape = round, click = onConfirm)
            }
        }
    }
}
