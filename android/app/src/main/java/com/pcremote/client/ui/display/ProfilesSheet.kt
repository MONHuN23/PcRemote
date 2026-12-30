package com.pcremote.client.ui.display

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.DisplayProfile
import com.pcremote.client.protocol.DisplayTarget
import com.pcremote.client.ui.*
import com.pcremote.client.ui.controls.Entry
import com.pcremote.client.ui.theme.*

/** At the top of the Displays panel. */
@Composable
internal fun ProfilesEntry(setup: DisplaySetupState, onOpen: () -> Unit) = Entry(
    "Display profiles",
    when {
        setup.setup?.available == true -> setup.activeProfile?.name ?: "Custom layout"
        setup.loading -> "Asking the PC…"
        else -> "The PC can’t read its displays now"
    },
    Icons.Default.Layers, "display_profiles", onOpen,
)

/** A display that is connected but not part of the Windows desktop. */
@Composable
internal fun OffDisplay(target: DisplayTarget, enabled: Boolean, onEnable: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SlateSurfaceVariant)
            .testTag("display_off_${target.id}").padding(10.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(target.label, color = TextPrimary, style = CardTitle)
            Text(
                when (target.state) {
                    "available" -> listOfNotNull(target.name.takeIf { target.nickname != null },
                        if (target.width != null && target.height != null) "${target.width} × ${target.height}" else null,
                        "Off").joinToString(" · ")
                    "ambiguous" -> "The PC can’t tell it apart from another display"
                    else -> "The graphics card has no free output for it"
                },
                color = DisplayDetailText, style = Detail,
            )
        }
        if (target.state == "available") {
            ActionTile("Enable ${target.label}", Modifier.testTag("display_enable_${target.id}"), label = "Enable",
                enabled = enabled, primary = true, shape = RoundedCornerShape(12.dp), style = Compact, click = onEnable)
        }
    }
}

/**
 * The PC's display profiles. A tap on one only shows what it would turn on; "Try layout" there
 * starts the change, which the PC undoes by itself unless the user keeps it.
 */
@Composable
internal fun ProfilesSheet(
    state: DisplaySetupState,
    displays: DisplayUiState,
    onSwitch: (action: String, id: String, primary: String?) -> Boolean,
    onPreview: (String?) -> Unit,
    onSave: (name: String, id: String?, primary: String?, capture: Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) } // "" = a new profile
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val usable = state.ready && displays.switching == null && !LocalBlocked.current
    val now = displays.displays
    fun label(id: String) = now.find { it.id == id }?.label
        ?: state.setup?.targets?.find { it.id == id }?.label ?: "Display"

    WorkPanel(modifier.testTag("profiles_sheet"), notice = LocalNotice.current ?: displayNotice(displays),
        noticeTag = "display_result", header = {
            ActionTile("Back", Modifier.testTag("profiles_back"), Icons.AutoMirrored.Filled.ArrowBack, flat = true, click = onBack)
            Text("Display profiles", Modifier.weight(1f).semantics { heading() }, style = Title)
            Close("profiles_close", onClose)
        }) {
        if (now.isNotEmpty()) {
            PrimaryPicker("Primary display · Current layout", now, usable && displays.canSwitch, "profiles_primary") { id ->
                // While a profile is on, Keep makes this its default, too.
                val profile = state.activeProfile
                if (profile != null) onSwitch("profile", profile.id, id) else onSwitch("set_primary", id, null)
            }
            LayoutMap(now, "Current layout", "profiles_map")
        }
        val setup = state.setup
        if (setup?.available != true) {
            if (state.loading) {
                Hint("Asking the PC…", "profiles_loading")
            } else {
                Hint("The PC can’t read its displays now.", "profiles_unavailable", WarningColor)
                ActionTile("Try again", Modifier.fillMaxWidth().testTag("profiles_refresh"), click = onRefresh)
            }
            return@WorkPanel
        }
        Column {
            Text("Saved profiles", Modifier.semantics { heading() }, style = Section)
            Text("Tap one to see it before you try it. Edit it to set its default primary display.",
                color = TextSecondary, style = Detail)
        }
        when {
            displays.switching != null -> Hint("Changing the displays…", "profiles_busy")
            state.saving -> Hint("Saving…", "profiles_busy")
            state.preview == DisplayProfile.DESKTOP && !state.loading &&
                state.profiles.none { it.id == DisplayProfile.DESKTOP } ->
                Hint("There is no Desktop profile yet. Turn on only the displays of your desk, then save the current " +
                    "layout as Desktop.", "profiles_no_desktop", WarningColor)
        }
        for (profile in state.profiles) {
            ProfileRow(profile, usable, profile.primary?.let(::label), { onPreview(profile.id) },
                { editing = profile.id }, { deleting = profile.id })
        }
        ActionTile("Save current layout", Modifier.fillMaxWidth().testTag("profile_new"), Icons.Default.Add,
            label = "Save current layout", enabled = usable && now.isNotEmpty(), flat = true, outlined = true,
            shape = RoundedCornerShape(14.dp)) { editing = "" }
        Hint("Profiles change the Windows layout only, not a screen’s power. If a screen is missing here, turn it on or " +
            "use Windows display settings on the PC.", "profiles_hint")
    }

    // Each of these ends with the profile it is about.
    state.previewed?.takeIf { usable }?.let { profile ->
        ProfilePreview(profile, state.setup?.targets.orEmpty(), ::label, onCancel = { onPreview(null) }) { primary ->
            onSwitch("profile", profile.id, primary)
        }
    }
    val edited = state.profiles.find { it.id == editing }
    if (usable && (edited != null || editing == "")) {
        ProfileEditor(edited, state.profiles, now, ::label, onCancel = { editing = null }) { name, primary, capture ->
            onSave(name, edited?.id, primary, capture)
            editing = null
        }
    }
    state.profiles.find { it.id == deleting && usable }?.let { profile ->
        ConfirmDialog("Delete ${profile.name}?", "The active layout stays as it is.", "Delete", "profile_delete",
            onCancel = { deleting = null }) {
            deleting = null
            onDelete(profile.id)
        }
    }
}

@Composable
private fun ProfileRow(
    profile: DisplayProfile, usable: Boolean, primary: String?,
    onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit,
) {
    val problem = profileProblem(profile)
    val narrow = LocalDensity.current.fontScale > 1.3f
    val buttons: @Composable () -> Unit = {
        ActionTile("Edit ${profile.name}", Modifier.testTag("profile_edit_${profile.id}"), Icons.Default.Edit,
            enabled = usable, flat = true, ink = TextSecondary, click = onEdit)
        if (profile.id != DisplayProfile.ALL) {
            ActionTile("Delete ${profile.name}", Modifier.testTag("profile_remove_${profile.id}"), Icons.Default.DeleteOutline,
                enabled = usable, flat = true, ink = TextSecondary, click = onDelete)
        }
    }
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).background(if (profile.active) Selected else CardSurface)
            .border(1.dp, if (profile.active) SelectedBorder else Color.Transparent, shape)
            .semantics { selected = profile.active }
            .clickable(enabled = usable && problem == null, onClickLabel = "Preview", role = Role.Button, onClick = onOpen)
            .testTag("profile_${profile.id}").padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(profile.name, color = if (problem == null) TextPrimary else DisabledInk,
                style = Body.copy(fontWeight = FontWeight.Medium))
            Text(problem ?: listOfNotNull(
                "On now".takeIf { profile.active }, primary?.let { "Primary · $it" },
                "without ${profile.missing.joinToString()}".takeIf { profile.missing.isNotEmpty() },
            ).joinToString(" · "), color = when {
                problem != null -> WarningColor
                profile.active -> StatusNoteBlue
                else -> TextSecondary
            }, style = Detail)
        }
        if (!narrow) buttons()
    }
    if (narrow) Row(Modifier.fillMaxWidth(), Arrangement.End) { buttons() }
}

@Composable
internal fun Hint(text: String, tag: String, color: Color = TextSecondary) =
    Text(text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }, color, style = Detail)
