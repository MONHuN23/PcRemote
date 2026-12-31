package com.pcremote.client.ui.windows

import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The window in front on the PC, as far as the PC tells. */
data class DeskUiState(
    /** This PC says which window is in front and moves it. Older ones don't, and none does over Tailscale. */
    val offered: Boolean = false,
    /** null: none is in front, such as on the empty desktop. */
    val window: DeskWindow? = null,
    /** [window] is the PC's answer on this connection. */
    val loaded: Boolean = false,
    /** The PC is moving a window. */
    val moving: Boolean = false,
    /** Why the last move didn't happen. */
    val problem: String? = null,
)

/**
 * Asks the PC for the window in front while somebody looks at it, and for the cursor while it is
 * shown. The PC moves nothing by itself, and a move is never sent twice.
 */
internal class DeskLink(
    private val scope: CoroutineScope,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> DeskUiState,
    private val update: (DeskUiState) -> Unit,
    private val notify: (String) -> Unit,
    private val pictures: (String?) -> Unit,
) {
    private var pending: String? = null
    private var asked: String? = null
    private var timeout: Job? = null
    private var polling: Job? = null

    /** A freshly opened app and where its window should go. */
    private var bound: Pair<AppInfo, DisplayInfo>? = null

    private var tellsCursor = false
    private var watching = false
    private var fingers = false
    private var mapOpen = false
    private var rest: Job? = null
    private val _cursor = MutableStateFlow<CursorMessage?>(null)
    /** null while nobody needs it. */
    val cursor: StateFlow<CursorMessage?> = _cursor.asStateFlow()

    fun sessionChanged(connected: ConnectionState.Connected?) {
        settle()
        asked = null
        bound = null
        update(DeskUiState(offered = connected?.windows == true))
        tellsCursor = connected?.cursor == true
        watching = false
        rest?.cancel()
        fingers = false
        _cursor.value = null
        watch()
        refresh()
    }

    // -- the window in front --------------------------------------------------------------

    /** Whether the page with the window in front is open. */
    fun shown(page: Boolean) {
        polling?.cancel()
        polling = null
        if (!page) return
        update(state().copy(problem = null))
        polling = scope.launch {
            while (true) {
                refresh()
                delay(LOOK_EVERY_MS)
            }
        }
    }

    fun refresh() {
        if (!state().offered || pending != null || (polling == null && bound == null)) return
        val id = newId()
        if (send(WindowsGetMessage(id))) asked = id
    }

    /** A shortcut was sent that brings something else to the front. */
    fun changed() {
        scope.launch {
            delay(SETTLE_MS)
            refresh()
        }
    }

    /** [from]: take the top window of that display instead of the one in front. */
    fun move(to: DisplayInfo, from: DisplayInfo? = null) {
        if (!state().offered || pending != null) return
        val id = newId()
        if (!send(WindowMoveMessage(id, to.id, from?.id))) return
        pending = id
        update(state().copy(moving = true, problem = null))
        timeout = scope.launch {
            delay(ANSWER_WAIT_MS)
            settle()
            update(state().copy(moving = false, problem = "The PC didn’t answer. Check where the window is."))
            refresh()
        }
    }

    /** [app] has just come to the front: send its window to [to] once the PC says that it is this one. */
    fun place(app: AppInfo, to: DisplayInfo) {
        if (!state().offered) return
        bound = app to to
        refresh()
    }

    /** The other phone took control: nothing is moved for this one any more. */
    fun giveUp(): Boolean {
        val waited = pending != null || bound != null
        bound = null
        if (pending != null) {
            settle()
            update(state().copy(moving = false, problem = NOT_DONE))
        }
        return waited
    }

    fun onState(msg: WindowsStateMessage) {
        val mine = msg.requestId == pending
        if (!mine && msg.requestId != asked) return
        pictures(msg.window?.iconKey)
        if (mine) {
            settle()
            update(state().copy(window = msg.window, loaded = true, moving = false, problem = refusal(msg.result)))
            if (msg.result == "ok") notify("Window moved")
            else if (polling == null) refusal(msg.result)?.let(notify)
            return
        }
        asked = null
        update(state().copy(window = msg.window, loaded = true))
        val (app, to) = bound ?: return
        bound = null
        val window = msg.window
        val same = window != null && (window.iconKey ?: window.name) == (app.iconKey ?: app.name)
        if (same && window.displayId != to.id) move(to) else if (!same) notify("${app.name} opened where it usually does.")
    }

    private fun settle() {
        timeout?.cancel()
        pending = null
    }

    // -- the cursor -----------------------------------------------------------------------

    /** A finger is on the touchpad. The cursor stays in sight for a moment after the last one. */
    fun touching(active: Boolean) {
        rest?.cancel()
        if (active) {
            fingers = true
            watch()
        } else if (fingers) {
            rest = scope.launch {
                delay(CURSOR_REST_MS)
                fingers = false
                watch()
            }
        }
    }

    fun map(open: Boolean) {
        mapOpen = open
        watch()
    }

    private fun watch() {
        val wanted = tellsCursor && (fingers || mapOpen)
        if (wanted == watching) return
        if (send(CursorWatchMessage(wanted))) watching = wanted
        if (!wanted) _cursor.value = null
    }

    fun onCursor(msg: CursorMessage) {
        if (watching) _cursor.value = msg
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        const val LOOK_EVERY_MS = 2000L
        const val SETTLE_MS = 350L
        const val ANSWER_WAIT_MS = 5000L
        const val CURSOR_REST_MS = 2000L
    }
}

private fun refusal(result: String?): String? = when (result) {
    "ok", null -> null
    "no_window" -> "No window to move. Bring an app forward first."
    "not_found" -> "That display is off now."
    "busy" -> "The PC is busy with something else. Try again in a moment."
    else -> "Windows didn’t move the window. Some apps and administrator windows can’t be moved."
}
