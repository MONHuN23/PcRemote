package com.pcremote.client.ui.windows

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.*
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The open windows, as the PC listed them last. Names and titles are for the screen: they are never saved. */
data class WindowListUiState(
    /** This phone may look at the list. null: this PC has none for us, such as an older one, or over Tailscale. */
    val allowed: Boolean? = null,
    /** The view by display is chosen. It is all that outlives the list. */
    val byDisplay: Boolean = false,
    /** In the PC's order: a window keeps its place. */
    val windows: List<ListedWindow> = emptyList(),
    /** [windows] is an answer of the PC. */
    val loaded: Boolean = false,
    /** Something may be missing in it. */
    val partial: Boolean = false,
    val asking: Boolean = false,
    /** Why there is no list. */
    val problem: String? = null,
    /** This phone may bring them forward and move them. null: this PC can't do that for us, so a row leads nowhere. */
    val canAct: Boolean? = null,
    /** Only the windows of this approved app. */
    val app: String? = null,
    /** How many windows each approved app has, from the last list of all windows. */
    val counts: Map<String, Int> = emptyMap(),
    val picked: PickedWindow? = null,
)

/** Who looks at the windows now. */
internal enum class WindowView { NONE, ALL, APP, ONE }

/**
 * Asks for the list when the page is opened, when the user refreshes it and when the displays change, never on a timer:
 * the PC has to go through all its windows each time. While one window is picked no list is asked for: it would end what
 * the PC knows it by. When nobody looks at it any more, the list and the picked window are gone.
 */
internal class WindowListLink(
    private val scope: CoroutineScope,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> WindowListUiState,
    private val update: (WindowListUiState) -> Unit,
    private val pictures: (List<String>) -> Unit,
    /** A new list is here: the PC can number the window in front now. */
    private val listed: () -> Unit,
    private val notify: (String) -> Unit,
    /** The picked window can't be used any more: one page back. */
    back: () -> Unit = {},
    /** The windows mean nothing any more: out of the pages that show some of them. */
    private val leave: () -> Unit = {},
    /** The app has only this window: no need to choose. */
    private val only: (ListedWindow) -> Unit = {},
) {
    val pick = WindowPick(scope, send, state, update, pictures, notify, back)
    private var asked: String? = null
    private var wait: Job? = null
    private var view = WindowView.NONE
    private var skipChoice = false
    // Only the first complete, empty answer to a favorite tap may start the app.
    private var ifEmpty: (() -> Unit)? = null
    private var away = false
    private var retries = 0
    private var byHand = false

    fun sessionChanged(connected: ConnectionState.Connected?) {
        forget(connected?.windowList, connected?.windowActions)
        // An answer isn't needed: after one question the PC tells when its owner allows it.
        if (state().allowed == false) send(WindowListGetMessage(newId()))
        ask()
    }

    /** Which page is open. None behind the lock screen. */
    fun shown(view: WindowView) {
        this.view = view
        when (view) {
            WindowView.NONE -> forget()
            WindowView.ONE -> return
            WindowView.ALL, WindowView.APP -> {
                pick.clear()
                if (view == WindowView.ALL && state().app != null) filter(null)
                ask()
            }
        }
    }

    /** The app's windows, to choose from. If the last list has exactly one, that one is returned and nothing changes. */
    fun choose(app: String, onEmpty: (() -> Unit)? = null): ListedWindow? {
        val list = state()
        val own = list.windows.filter { app in it.appIds }
        if (onEmpty == null && list.app == null && list.loaded && !list.partial && !list.asking && own.size == 1) return own.single()
        filter(app)
        ifEmpty = onEmpty
        skipChoice = true
        return null
    }

    fun open(window: ListedWindow) {
        asked = null // an answer from now on would be about another moment
        wait?.cancel()
        update(state().copy(asking = false))
        pick.open(window)
    }

    /** These may be other windows now. */
    fun changed() {
        if (view == WindowView.ALL) ask()
    }

    /** The app isn't approved any more: its windows are none of our business. */
    fun approved(apps: Collection<String>) {
        val app = state().app ?: return
        if (app !in apps) forget()
    }

    private fun filter(app: String?) {
        ifEmpty = null
        asked = null
        wait?.cancel()
        skipChoice = false
        update(state().copy(app = app, windows = emptyList(), loaded = false, partial = false, asking = false, problem = null))
    }

    /** The app is behind another one, or back. */
    fun background(away: Boolean) {
        this.away = away
        if (away) forget() else ask()
    }

    fun choose(byDisplay: Boolean) {
        if (byDisplay == state().byDisplay) return
        update(state().copy(byDisplay = byDisplay))
        if (byDisplay) ask() // the windows may have moved meanwhile
    }

    fun refresh() {
        if (state().asking) return
        ifEmpty = null
        ask()
        byHand = asked != null
    }

    /** Windows moves some windows by itself then; it gets a moment for that. */
    fun displaysChanged() {
        if (view == WindowView.NONE || away || state().allowed != true) return
        if (view == WindowView.ONE) {
            later(SETTLE_MS) { pick.look() }
            return
        }
        asked = null // an answer from before says where the windows were
        update(state().copy(asking = true))
        later(SETTLE_MS) { ask() }
    }

    fun onList(msg: WindowListMessage) {
        if (msg.requestId == null) { // the owner changed what we may see
            forget(msg.allowed, state().canAct?.let { msg.canAct })
            ask()
            return
        }
        if (pick.onLook(msg)) {
            if (!msg.allowed) forget(false) else allow(msg)
            return
        }
        if (msg.requestId != asked) return
        if (!msg.allowed) {
            forget(false, state().canAct?.let { false })
            return
        }
        asked = null
        wait?.cancel()
        if (msg.result == "busy" && retries < MAX_RETRIES) {
            retries++
            later(RETRY_MS) { sendAsk() }
            return
        }
        val launch = ifEmpty
        ifEmpty = null
        val done = msg.result == "ok"
        val all = state().app == null
        update(state().copy(allowed = msg.allowed, windows = if (done) msg.windows else emptyList(), loaded = done,
            partial = done && msg.partial, asking = false, problem = problem(msg.result),
            counts = if (!done) emptyMap() else if (!all || msg.partial) state().counts else msg.windows.flatMap { it.appIds }.groupingBy { it }.eachCount()))
        allow(msg)
        if (!done) return
        val choice = when {
            !skipChoice || msg.partial -> null
            launch != null -> msg.windows.singleOrNull { it.actions.isNotEmpty() }
            else -> msg.windows.singleOrNull()
        }
        skipChoice = false
        pictures(msg.windows.mapNotNull { it.iconKey })
        listed()
        if (choice != null) only(choice)
        else if (msg.windows.isEmpty() && !msg.partial && msg.canAct) launch?.invoke()
        else if (byHand) notify("Window list refreshed")
    }

    /** Older PCs, and those that don't allow it, say nothing here. */
    private fun allow(msg: WindowListMessage) {
        if (state().canAct != null) update(state().copy(canAct = msg.canAct))
    }

    private fun ask() {
        if (view == WindowView.NONE || view == WindowView.ONE || away || state().allowed != true) return
        retries = 0
        byHand = false
        sendAsk()
    }

    private fun sendAsk() {
        val id = newId()
        asked = id.takeIf { send(WindowListGetMessage(id, appId = state().app)) }
        if (asked == null) ifEmpty = null
        update(state().copy(asking = asked != null, problem = if (asked == null) problem("failed") else null))
        if (asked != null) later(ANSWER_WAIT_MS) {
            ifEmpty = null
            asked = null
            update(state().copy(windows = emptyList(), loaded = false, partial = false, asking = false,
                problem = "The PC didn’t answer. Refresh to try again."))
        }
    }

    private fun forget(allowed: Boolean? = state().allowed, canAct: Boolean? = state().canAct) {
        ifEmpty = null
        asked = null
        wait?.cancel()
        skipChoice = false
        pick.clear()
        update(WindowListUiState(allowed, state().byDisplay, canAct = canAct))
        leave()
    }

    private fun later(ms: Long, then: () -> Unit) {
        wait?.cancel()
        wait = scope.launch {
            delay(ms)
            then()
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        const val ANSWER_WAIT_MS = 5000L
        const val RETRY_MS = 700L
        const val MAX_RETRIES = 2
        const val SETTLE_MS = 350L
    }
}

private fun problem(result: String?): String? = when (result) {
    "ok" -> null
    "locked" -> "The PC is locked. Unlock it there first."
    "busy" -> "The PC is busy with something else. Refresh to try again."
    else -> "Windows didn’t list its windows. Refresh to try again."
}
