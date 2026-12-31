package com.pcremote.client.ui.display

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.*
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the Displays panel is. */
enum class DisplayPage { DISPLAYS, PROFILES }

/** The displays that are connected but off, and the PC's display profiles. */
data class DisplaySetupState(
    /** This PC has them for this connection. Older ones don't, and none does over Tailscale. */
    val offered: Boolean = false,
    /** The PC's last answer on this connection. Every change is about exactly what it says. */
    val setup: DisplaySetupMessage? = null,
    val loading: Boolean = false,
    /** A profile is being saved or deleted. */
    val saving: Boolean = false,
    val page: DisplayPage = DisplayPage.DISPLAYS,
    /** The profile to look at before it is tried. [DisplayProfile.DESKTOP] may not be saved yet. */
    val preview: String? = null,
) {
    /** Something can be asked for now. */
    val ready: Boolean get() = setup?.available == true && !loading && !saving
    val profiles: List<DisplayProfile> get() = setup?.profiles.orEmpty()
    val activeProfile: DisplayProfile? get() = profiles.firstOrNull { it.active }
    val off: List<DisplayTarget> get() = setup?.targets.orEmpty().filter { it.state != "active" }
    /** The user's own one for the couch, by its name. */
    val cinema: DisplayProfile? get() = profiles.firstOrNull { it.name.equals("Cinema", ignoreCase = true) }
    val previewed: DisplayProfile? get() = profiles.firstOrNull { it.id == preview && it.ready }
}

/**
 * Asks the PC for its display setup and saves profiles. It asks when the user opens the panel and
 * after each change, never on a timer: the question is slow for Windows. Changing the displays is
 * left to [com.pcremote.client.ui.RemoteViewModel.switchDisplays].
 */
internal class DisplaySetupLink(
    private val scope: CoroutineScope,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> DisplaySetupState,
    private val update: (DisplaySetupState) -> Unit,
    private val notify: (String) -> Unit,
) {
    private var asked: ClientMessage? = null
    private var askedId: String? = null
    private var timeout: Job? = null

    /** [visible]: the Displays panel is open. */
    fun sessionChanged(connected: ConnectionState.Connected?, visible: Boolean) {
        timeout?.cancel()
        askedId = null
        update(DisplaySetupState(offered = connected?.displaySetup == true, page = state().page))
        if (visible) refresh()
    }

    fun refresh() {
        // The answer to a save brings the setup, too.
        if (!state().offered || state().saving) return
        val id = newId()
        if (ask(id, DisplaySetupGetMessage(id))) update(state().copy(loading = true))
    }

    /** A new profile of the current layout ([id] = null), or another name, primary display or layout for one. */
    fun save(name: String, id: String?, primary: String?, capture: Boolean) {
        val revision = state().setup?.revision ?: return
        val request = newId()
        change(request, DisplayProfileSaveMessage(request, revision, name, id, primary, capture))
    }

    fun delete(id: String) {
        val request = newId()
        change(request, DisplayProfileDeleteMessage(request, id))
    }

    private fun change(id: String, message: ClientMessage) {
        if (state().ready && ask(id, message)) update(state().copy(saving = true))
    }

    private fun ask(id: String, message: ClientMessage): Boolean {
        if (!send(message)) return false
        asked = message
        askedId = id
        timeout?.cancel()
        timeout = scope.launch {
            delay(ANSWER_WAIT_MS)
            val saving = state().saving
            askedId = null
            update(state().copy(loading = false, saving = false))
            notify(NO_ANSWER)
            if (saving) refresh() // it may have been saved
        }
        return true
    }

    /** The other phone took control: nothing was saved. */
    fun giveUp(): Boolean {
        if (!state().saving) return false
        timeout?.cancel()
        askedId = null
        update(state().copy(saving = false))
        refresh()
        return true
    }

    fun onSetup(msg: DisplaySetupMessage) {
        if (msg.requestId != askedId) return // a newer question is on its way
        timeout?.cancel()
        askedId = null
        update(state().copy(setup = msg, loading = false, saving = false))
        if (asked !is DisplaySetupGetMessage) notify(outcome(msg.result, deleted = asked is DisplayProfileDeleteMessage))
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        /** The PC gives Windows 5 s for one look, and saving needs two. */
        const val ANSWER_WAIT_MS = 15_000L
        const val NO_ANSWER = "The PC didn’t answer. Look at the list before you try again."
    }
}

private fun outcome(result: String?, deleted: Boolean): String = when (result) {
    "ok" -> if (deleted) "Profile deleted." else "Profile saved."
    "stale" -> "The displays changed in the meantime. Look at the list, then try again."
    "not_found" -> "That profile or display isn’t there any more."
    "name_taken" -> NAME_TAKEN
    "limit" -> "There is no room for another profile. Delete one first."
    "ambiguous" -> "This layout can’t be saved: a display is mirrored or can’t be told apart from another."
    "busy" -> "The last display change isn’t finished yet."
    "unavailable" -> "The PC can’t read its displays now."
    else -> "The PC couldn’t save that."
}

/** The phone's own detail of an "ok": the layout was on already, and its profile has a new default. */
internal const val DEFAULT_SAVED = "default_saved"

internal const val NAME_TAKEN = "Choose a unique profile name."

/** Why [profile] can't be used now; null when it can. */
internal fun profileProblem(profile: DisplayProfile): String? = when {
    profile.ready -> null
    profile.state == "missing" -> "Not connected, or on another port now: ${profile.missing.joinToString()}"
    profile.state == "ambiguous" -> "Can’t be told apart from another display: ${profile.missing.joinToString()}"
    else -> "The graphics card can’t show all of its displays together."
}

/** What [profile] would turn on, left to right as on the map. [label] names a display. */
internal fun profileLayout(profile: DisplayProfile, primary: String?, label: (String) -> String): List<DisplayInfo> =
    profile.displays.sortedWith(compareBy({ it.x }, { it.y })).map {
        DisplayInfo(it.id, label(it.id), it.x, it.y, it.width, it.height, primary = it.id == primary)
    }
