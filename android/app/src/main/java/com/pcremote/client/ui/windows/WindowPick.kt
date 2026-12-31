package com.pcremote.client.ui.windows

import com.pcremote.client.protocol.*
import com.pcremote.client.ui.NOT_DONE
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The window whose page is open. */
data class PickedWindow(
    val window: ListedWindow,
    /** The PC is looking at it again. Until then nothing can be done with it. */
    val checking: Boolean = true,
    /** The PC is doing something with it. */
    val acting: Boolean = false,
    /** What went wrong last. */
    val note: String? = null,
)

/**
 * Exactly one listed window. The PC is asked about it when it is picked, so that its page doesn't show what was true some
 * time ago. A command goes out once, never again by itself and never to another window; after it, or when its answer is
 * lost, the page shows what the PC sees then.
 */
internal class WindowPick(
    private val scope: CoroutineScope,
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> WindowListUiState,
    private val update: (WindowListUiState) -> Unit,
    private val pictures: (List<String>) -> Unit,
    private val notify: (String) -> Unit,
    /** It can't be used any more: one page back. */
    private val back: () -> Unit,
) {
    private var looked: String? = null
    private var command: WindowActionMessage? = null
    private var done: String? = null
    private var wait: Job? = null
    private var retries = 0

    fun open(window: ListedWindow) {
        clear()
        set(PickedWindow(window))
        look()
    }

    fun clear() {
        looked = null
        command = null
        wait?.cancel()
        if (state().picked != null) set(null)
    }

    fun bringForward() = act("focus", null, "Window in front")

    /** [name]: what the user calls that display. */
    fun move(displayId: String, name: String) {
        val window = state().picked?.window ?: return
        if (window.state == "fullscreen" || window.displayId == displayId) return
        act(if (window.state == "minimized") "restore_move" else "move", displayId, "Moved to $name")
    }

    /** A confirmation belongs to the exact ref on which the question was opened. */
    fun manage(ref: String, action: String) {
        val window = state().picked?.window ?: return
        if (window.ref != ref || window.displayId == null || window.state == "fullscreen") return
        if (action == "close" || action in sizeActions(window)) act(action, null, "")
    }

    private fun act(action: String, displayId: String?, success: String) {
        val picked = state().picked ?: return
        if (state().canAct != true || picked.checking || picked.acting || action !in picked.window.actions) return
        val request = WindowActionMessage(newId(), picked.window.ref, action, displayId)
        if (!send(request)) return
        command = request
        done = success
        set(picked.copy(acting = true, note = null))
        later(ACTION_WAIT_MS) {
            unclear(if (action == "close") CLOSE_UNKNOWN else "The PC didn’t answer. Check the window on the PC before you try again.")
        }
    }

    fun onResult(msg: WindowResultMessage) {
        val picked = state().picked
        val request = command ?: return
        if (msg.requestId != request.requestId || picked == null || request.ref != picked.window.ref) return
        command = null
        wait?.cancel()
        if (request.action == "close") {
            when (msg.result) {
                "gone" -> return leave("Window no longer listed.")
                "requested" -> return leave("Close requested · Check the PC for a save prompt.")
                "unverified" -> return leave(CLOSE_UNKNOWN)
                "denied" -> return stale("Windows denied the close request.")
                "expired" -> return stale(EXPIRED)
                else -> return unclear(refusal(msg.result))
            }
        }
        when (msg.result) {
            "denied" -> return stale(if (request.action == "focus") "Windows denied focus." else "Windows denied the size change.")
            "gone" -> return stale("Window gone.")
            "expired" -> return stale(EXPIRED)
        }
        val now = msg.window
        val note = if (msg.result == "ok") null else refusal(msg.result)
        if (now == null) return unclear(note ?: refusal("unverified"))
        if (note == null) notify(when (request.action) {
            "move", "restore_move" -> "$done · ${stateName(now.state)}"
            "focus" -> "Window in front"
            else -> stateName(now.state)
        })
        replace(now)
        set(PickedWindow(now, checking = false, note = note))
    }

    /** The displays changed, or the PC has something new to say about it. */
    fun look() {
        val picked = state().picked ?: return
        if (picked.acting) return // its answer says the same
        retries = 0
        ask()
    }

    /** The other phone took control: what was under way isn't done any more. */
    fun giveUp(): Boolean {
        if (state().picked?.acting != true) return false
        command = null
        unclear(NOT_DONE)
        return true
    }

    /** True: this was the answer about the picked window. */
    fun onLook(msg: WindowListMessage): Boolean {
        if (msg.requestId == null || msg.requestId != looked) return false
        looked = null
        wait?.cancel()
        val picked = state().picked ?: return true
        if (msg.result == "busy" && retries < WindowListLink.MAX_RETRIES) {
            retries++
            later(WindowListLink.RETRY_MS) { ask() }
            return true
        }
        val now = msg.windows.singleOrNull()
        when {
            msg.result == "ok" && now != null -> {
                replace(now)
                set(PickedWindow(now, checking = false, note = picked.note))
            }
            msg.result == "ok" -> stale("Window gone.")
            msg.result == "not_found" -> stale(EXPIRED)
            else -> stale("The PC couldn’t check this window.")
        }
        return true
    }

    private fun ask() {
        val picked = state().picked ?: return
        val id = newId()
        if (!send(WindowListGetMessage(id, ref = picked.window.ref))) return stale(EXPIRED)
        looked = id
        set(picked.copy(checking = true))
        later(WindowListLink.ANSWER_WAIT_MS) { stale("The PC didn’t answer.") }
    }

    /** Nobody knows how it went: the PC is asked how the window is now. */
    private fun unclear(note: String?) {
        command = null
        set((state().picked ?: return).copy(acting = false, note = note))
        look()
    }

    private fun stale(why: String) {
        leave("$why Choose a window again.")
    }

    private fun leave(message: String) {
        clear()
        back()
        notify(message)
    }

    /** The list behind the page shows the same, under the name that the PC knows it by now. */
    private fun replace(now: ListedWindow) {
        val old = state().picked?.window?.ref
        pictures(listOfNotNull(now.iconKey))
        update(state().copy(windows = state().windows.map {
            if (it.ref == old) now else if (now.front) it.copy(front = false) else it
        }))
    }

    private fun set(picked: PickedWindow?) = update(state().copy(picked = picked))

    private fun later(ms: Long, then: () -> Unit) {
        wait?.cancel()
        wait = scope.launch {
            delay(ms)
            then()
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        /** The PC answers within 4 s and a moment. */
        const val ACTION_WAIT_MS = 6000L
        const val EXPIRED = "Selection expired."
        const val CLOSE_UNKNOWN = "Close unverified. Check the PC before trying again."
    }
}

internal fun sizeActions(window: ListedWindow): List<String> = when (window.state) {
    "normal" -> listOf("minimize", "maximize")
    "maximized" -> listOf("minimize", "restore")
    "minimized" -> listOf("restore")
    else -> emptyList()
}.filter { it in window.actions }

internal fun stateName(state: String) = when (state) {
    "minimized" -> "Minimized"
    "maximized" -> "Maximized"
    "fullscreen" -> "Fullscreen"
    else -> "Normal"
}

private fun refusal(result: String): String = when (result) {
    "not_found" -> "That display is off now."
    "busy" -> "The PC is busy with something else. Try again in a moment."
    "locked" -> "The PC is locked, or someone else is using it."
    "disabled" -> "The PC doesn’t allow this now."
    "unavailable" -> "The window changed meanwhile, so nothing was done."
    "unverified" -> "The PC can’t say whether it worked. Check the window on the PC before you try again."
    else -> "Windows didn’t do it. Some apps and administrator windows can’t be moved."
}
