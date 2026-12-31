package com.pcremote.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import com.pcremote.client.data.transport.ConnectionState
import com.pcremote.client.data.transport.RemoteTransport
import com.pcremote.client.protocol.ClipboardGetMessage
import com.pcremote.client.protocol.ClipboardResultMessage
import com.pcremote.client.protocol.ClipboardSetMessage
import com.pcremote.client.protocol.normalizedClipboardText
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface PhoneClipboard {
    fun focused(): Boolean
    fun read(): String?
    fun write(text: String)
}

class AndroidClipboard(
    private val manager: ClipboardManager,
    private val active: () -> Boolean,
) : PhoneClipboard {
    override fun focused() = active()

    override fun read(): String? {
        check(active())
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount != 1) return null
        val item = clip.getItemAt(0)
        if (item.uri != null || item.intent != null) return null
        return item.text?.toString()
    }

    override fun write(text: String) {
        check(active())
        val clip = ClipData.newPlainText("PcRemote", text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        manager.setPrimaryClip(clip)
    }
}

internal class ClipboardTransfers(
    private val scope: CoroutineScope,
    private val transport: RemoteTransport,
    private val feedback: (Boolean, String?) -> Unit,
) {
    private data class Pending(val id: String, val session: String, val toPc: Boolean, val phone: PhoneClipboard)
    private var pending: Pending? = null
    private var timeout: Job? = null
    val busy get() = pending != null

    fun clear(message: String? = null) {
        timeout?.cancel()
        pending = null
        feedback(false, message)
    }

    private fun permitted(session: String): Boolean {
        val current = transport.connectionState.value as? ConnectionState.Connected ?: return false
        return current.sessionId == session && current.pinAuthenticated && current.clipboardText
    }

    fun start(toPc: Boolean, session: String, phone: PhoneClipboard) {
        if (busy || !permitted(session)) return
        if (!phone.focused()) return clear("Return to the keyboard and try again")
        val id = UUID.randomUUID().toString()
        val message = if (toPc) {
            val raw = runCatching { phone.read() }.getOrNull()
            val text = raw?.let(::normalizedClipboardText)
                ?: return clear("Use one plain text item, up to 4096 characters")
            ClipboardSetMessage(id, text)
        } else ClipboardGetMessage(id)
        pending = Pending(id, session, toPc, phone)
        feedback(true, null)
        timeout = scope.launch {
            delay(3000)
            if (pending?.id == id) clear(if (toPc) "Transfer unconfirmed" else "Transfer timed out")
        }
        if (!transport.send(message, session)) {
            val busy = (transport.connectionState.value as? ConnectionState.Connected)?.turns?.busy == true
            clear(if (busy) NOT_DONE else "Disconnected · tap connection badge")
        }
    }

    fun finish(reply: ClipboardResultMessage): Boolean {
        val request = pending ?: return false
        if (request.id != reply.requestId || !permitted(request.session)) return false
        clear()
        if (!request.phone.focused()) return false
        val message = when {
            reply.result == "disabled" -> "Transfer disabled on PC"
            reply.result == "busy" -> "PC clipboard busy"
            reply.result == "too_large" -> "Text exceeds 4096 characters"
            reply.result in listOf("not_text", "empty") -> "No plain text on PC"
            reply.result != "ok" -> if (request.toPc) "Transfer unconfirmed" else "Transfer failed"
            request.toPc -> if (reply.text == null) "Copied to PC clipboard" else "Transfer unconfirmed"
            else -> {
                val text = reply.text?.let(::normalizedClipboardText)
                if (text != null && runCatching { request.phone.write(text) }.isSuccess) {
                    "Copied to phone clipboard"
                } else "Could not copy to phone"
            }
        }
        feedback(false, message)
        return true
    }
}
