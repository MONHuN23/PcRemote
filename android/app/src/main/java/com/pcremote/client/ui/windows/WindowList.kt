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
)

/**
 * Asks for the list when the page is opened, when the user refreshes it and when the displays change, never on a timer:
 * the PC has to go through all its windows each time. When nobody looks at it any more, the list is gone.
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
) {
    private var asked: String? = null
    private var wait: Job? = null
    private var page = false
    private var away = false
    private var retries = 0
    private var byHand = false

    fun sessionChanged(connected: ConnectionState.Connected?) {
        forget(connected?.windowList)
        // An answer isn't needed: after one question the PC tells when its owner allows it.
        if (state().allowed == false) send(WindowListGetMessage(newId()))
        ask()
    }

    /** Whether the page is open and the PC unlocked. */
    fun shown(open: Boolean) {
        page = open
        if (open) ask() else forget()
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
        ask()
        byHand = asked != null
    }

    /** Windows moves some windows by itself then; it gets a moment for that. */
    fun displaysChanged() {
        if (!page || away || state().allowed != true) return
        asked = null // an answer from before says where the windows were
        update(state().copy(asking = true))
        later(SETTLE_MS) { ask() }
    }

    fun onList(msg: WindowListMessage) {
        if (msg.requestId == null) { // the owner changed what we may see
            forget(msg.allowed)
            ask()
            return
        }
        if (msg.requestId != asked) return
        asked = null
        wait?.cancel()
        if (msg.result == "busy" && retries < MAX_RETRIES) {
            retries++
            later(RETRY_MS) { sendAsk() }
            return
        }
        val done = msg.allowed && msg.result == "ok"
        update(WindowListUiState(msg.allowed, state().byDisplay, if (done) msg.windows else emptyList(), done, done && msg.partial,
            problem = if (msg.allowed) problem(msg.result) else null))
        if (!done) return
        pictures(msg.windows.mapNotNull { it.iconKey })
        listed()
        if (byHand) notify("Window list refreshed")
    }

    private fun ask() {
        if (!page || away || state().allowed != true) return
        retries = 0
        byHand = false
        sendAsk()
    }

    private fun sendAsk() {
        val id = newId()
        asked = id.takeIf { send(WindowListGetMessage(id)) }
        update(state().copy(asking = asked != null, problem = null))
        if (asked != null) later(ANSWER_WAIT_MS) {
            asked = null
            update(WindowListUiState(state().allowed, state().byDisplay, problem = "The PC didn’t answer. Refresh to try again."))
        }
    }

    private fun forget(allowed: Boolean? = state().allowed) {
        asked = null
        wait?.cancel()
        update(WindowListUiState(allowed, state().byDisplay))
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
