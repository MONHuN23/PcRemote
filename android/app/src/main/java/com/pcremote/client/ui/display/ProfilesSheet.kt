package com.pcremote.client.ui.display

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.DisplayProfile
import com.pcremote.client.ui.*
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
    Glyphs.Layers, "display_profiles", click = onOpen,
)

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
    val activePrimaryId = now.find { it.primary }?.id
    var pendingPrimary by rememberSaveable(activePrimaryId, now.size) { mutableStateOf<String?>(null) }
    fun label(id: String) = now.find { it.id == id }?.label
        ?: state.setup?.targets?.find { it.id == id }?.label ?: "Display"

    WorkPanel(modifier.testTag("profiles_sheet"), notice = LocalNotice.current ?: displayNotice(displays),
        noticeTag = "display_result", onClose = onClose, header = {
            ActionTile("Back", Modifier.testTag("profiles_back"), Glyphs.ArrowLeft, flat = true, click = onBack)
            Text("Display profiles", Modifier.weight(1f).semantics { heading() }, style = Title)
            Close("profiles_close", onClose)
        }) {
        if (now.isNotEmpty()) {
            PrimaryPicker(
                name = "Primary display · Current layout",
                displays = now,
                enabled = usable && displays.canSwitch,
                tag = "profiles_primary",
                selectedId = pendingPrimary,
            ) { id ->
                pendingPrimary = id.takeIf { it != activePrimaryId }
            }
            if (now.size > 1 && displays.canSwitch) {
                val staged = pendingPrimary
                if (staged == null) {
                    Hint("Choose a screen, then confirm to start a 15 s trial.", "profiles_primary_hint")
                } else {
                    Row(Modifier.fillMaxWidth().testTag("profiles_primary_confirm"), Arrangement.spacedBy(8.dp)) {
                        OutlineButton("Cancel", Modifier.weight(1f).testTag("profiles_primary_cancel"), enabled = usable) {
                            pendingPrimary = null
                        }
                        ActionTile(
                            name = "Try primary change (15 s)",
                            modifier = Modifier.weight(1.6f).testTag("profiles_primary_apply"),
                            enabled = usable,
                            primary = true,
                        ) {
                            val profile = state.activeProfile
                            pendingPrimary = null
                            if (profile != null) onSwitch("profile", profile.id, staged)
                            else onSwitch("set_primary", staged, null)
                        }
                    }
                }
            }
            LayoutMap(now, "Current layout", "profiles_map")
        }
        val setup = state.setup
        if (setup?.available != true) {
            if (state.loading) {
                LoadingHint("Asking the PC…", "profiles_loading")
            } else {
                Hint("The PC can’t read its displays now.", "profiles_unavailable", WarningColor)
                OutlineButton("Try again", Modifier.fillMaxWidth().testTag("profiles_refresh"), click = onRefresh)
            }
            return@WorkPanel
        }
        Column {
            Text("Saved profiles", Modifier.padding(top = 4.dp).semantics { heading() }, style = Body)
            Text("Edit a profile to set its default primary display.",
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
        OutlineButton("Save current layout", Modifier.fillMaxWidth().testTag("profile_new"), usable && now.isNotEmpty(), Glyphs.Plus) {
            editing = ""
        }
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
    val buttons: @Composable () -> Unit = {
        ActionTile("Edit ${profile.name}", Modifier.testTag("profile_edit_${profile.id}"), Glyphs.Pencil,
            enabled = usable, flat = true, click = onEdit)
        if (profile.id != DisplayProfile.ALL) {
            ActionTile("Delete ${profile.name}", Modifier.testTag("profile_remove_${profile.id}"), Glyphs.Trash,
                enabled = usable, flat = true, click = onDelete)
        } else if (!largeText) Spacer(Modifier.width(48.dp)) // as wide as the others
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Entry(profile.name, problem ?: listOfNotNull(primary?.let { "Primary · $it" },
            "without ${profile.missing.joinToString()}".takeIf { profile.missing.isNotEmpty() }).joinToString(" · "),
            "profile_${profile.id}", Modifier.weight(1f), chosen = profile.active, enabled = usable && problem == null,
            clickLabel = "Preview", click = onOpen)
        if (!largeText) buttons()
    }
    if (largeText) Row(Modifier.fillMaxWidth(), Arrangement.End) { buttons() }
}
