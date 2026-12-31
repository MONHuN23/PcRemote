package com.pcremote.client.ui.apps

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Two short rows at the top of the Controls panel. */
const val MAX_FAVORITES = 4

/** The apps that the PC's owner approved for this phone, on the route it uses now. */
data class AppsUiState(
    /** null: this PC can't open apps for us. false: it doesn't allow it now. */
    val allowed: Boolean? = null,
    val apps: List<AppInfo> = emptyList(),
    /** The list is the PC's answer on this connection. Nothing can be opened before that. */
    val loaded: Boolean = false,
    /** The app that the PC is opening. */
    val opening: String? = null,
    /** The last one opened. */
    val done: String? = null,
    /** Why the last one didn't open. */
    val problem: String? = null,
    /** This phone's favorites on this PC, by app ID. */
    val pins: List<String> = emptyList(),
    /** Connected over Tailscale, where the PC may offer fewer. */
    val remote: Boolean = false,
) {
    val favorites: List<AppInfo> get() = pins.mapNotNull { id -> apps.find { it.id == id && it.pin } }

    /** Favorites that this route doesn't offer. At home there are none: those the PC removed. */
    val hidden: List<String> get() = if (remote && loaded) pins - favorites.map { it.id }.toSet() else emptyList()

    /** Hidden ones count too: they come back at home. */
    val pinned: Int get() = favorites.size + hidden.size

    val canOpen: Boolean get() = allowed == true && loaded && opening == null

    /** What to save when the visible favorites become [ids]: hidden ones keep their places. */
    fun pinsWith(ids: List<String>): List<String> {
        val next = ids.toMutableList()
        val kept = pins.mapNotNull { if (it in hidden) it else next.removeFirstOrNull() }
        return (kept + next).take(MAX_FAVORITES)
    }
}

/**
 * Asks the PC for its approved apps and to open one. The PC decides everything; after a lost
 * answer this only asks for the list again, never for the app.
 */
internal class AppsLink(
    private val scope: CoroutineScope,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> AppsUiState,
    private val update: (AppsUiState) -> Unit,
    private val failed: (String) -> Unit,
    /** The app has several windows, so none was touched. True: the user can choose one now. */
    private val several: (AppInfo) -> Boolean = { false },
    /** Its windows may be others now. */
    private val settled: () -> Unit = {},
) {
    private var pending: AppLaunchMessage? = null
    private var pendingApp: AppInfo? = null
    private var pendingDisplay: DisplayInfo? = null
    private val pendingName get() = pendingApp?.name.orEmpty()
    private var timeout: Job? = null

    fun sessionChanged(connected: ConnectionState.Connected?) {
        val lost = refusal("unverified", pendingName).takeIf { state().opening != null }
        settle()
        update(AppsUiState(connected?.apps, problem = lost ?: state().problem, pins = state().pins,
            remote = connected?.remoteIp != null))
        if (lost != null) failed(lost)
        refresh()
    }

    fun refresh() {
        if (state().allowed != null) send(AppsGetMessage(newId()))
    }

    /** The user looks at the list: what went wrong before is old news. */
    fun shown() {
        update(state().copy(done = null, problem = null))
        refresh()
    }

    /** Without [start] nothing is started: an app that was closed meanwhile stays closed. */
    fun open(app: AppInfo, display: DisplayInfo? = null, start: Boolean = true) {
        if (!state().canOpen || state().apps.none { it.id == app.id }) return
        val message = AppLaunchMessage(newId(), app.id, start || !app.canSwitch, display?.id.takeIf { app.canSwitch })
        if (!send(message)) return
        pending = message
        pendingApp = app
        pendingDisplay = display
        update(state().copy(opening = app.id, done = null, problem = null))
        timeout = scope.launch {
            delay(ANSWER_WAIT_MS)
            finish("unverified")
        }
    }

    /** The other phone took control: an app that is still waited for was not opened. */
    fun giveUp(): Boolean {
        if (pending == null) return false
        settle()
        update(state().copy(opening = null, problem = NOT_DONE))
        return true
    }

    fun onState(msg: AppsStateMessage) {
        val old = state()
        if (old.allowed == null) return
        update(old.copy(allowed = msg.allowed, apps = if (msg.allowed) msg.apps.distinctBy { it.id } else emptyList(),
            loaded = true))
    }

    fun onResult(msg: AppResultMessage) {
        if (msg.requestId == pending?.requestId) finish(msg.result, msg.placed)
    }

    private fun finish(result: String, placed: String? = null) {
        val name = pendingName
        val app = pendingApp
        val wanted = pendingDisplay.takeIf { pending?.displayId != null }
        settle()
        if (result == "multiple" && app != null && several(app)) {
            update(state().copy(opening = null))
            refresh()
            return
        }
        val problem = refusal(result, name)
            ?: "$name is in front, but its window stayed where it was.".takeIf {
                wanted != null && (result == "focused" || result == "opened") && placed != "ok"
            }
        // Without a clear answer the list is asked for first, before anything can be opened again.
        update(state().let {
            it.copy(opening = null, done = if (problem == null) success(result, name, wanted?.takeIf { placed == "ok" }?.label ?: "the PC") else null, problem = problem,
                loaded = it.loaded && result != "unverified")
        })
        if (problem != null) failed(problem)
        refresh()
        settled()
    }

    private fun settle() {
        timeout?.cancel()
        pending = null
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        /** The PC answers within 12 s. */
        const val ANSWER_WAIT_MS = 15_000L
    }
}

private fun success(result: String, name: String, place: String) = when (result) {
    "focused" -> "$name is in front on $place"
    "opened" -> "$name opened on $place"
    else -> "$name is starting on the PC"
}

private fun refusal(result: String, name: String): String? = when (result) {
    "focused", "opened", "started" -> null
    "focus_denied" -> "$name is open, but Windows didn’t bring it to the front. Switch to it on the PC."
    "multiple" -> "$name may have several windows open, so nothing was changed. Choose one on the PC."
    "closed" -> "Window gone. Nothing launched. Review the refreshed list."
    "missing" -> "$name isn’t where it was on the PC. Check it under Approved apps there."
    "changed" -> "$name is not the program that was approved. Approve it again on the PC."
    "stale" -> "$name isn’t approved any more."
    "disabled" -> "The PC doesn’t allow opening apps now."
    "locked" -> "The PC is locked, or someone else is using it."
    "admin" -> "$name would need administrator rights, so PcRemote doesn’t open it."
    "busy" -> "The PC is busy with something else. Try again in a moment."
    "unverified" -> "The PC can’t say whether $name opened. Look at its screen before you try again."
    else -> "Windows couldn’t open $name."
}
