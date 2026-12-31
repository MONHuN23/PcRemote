package com.pcremote.client.ui.apps

import android.graphics.BitmapFactory
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.pcremote.client.protocol.ClientMessage
import com.pcremote.client.protocol.IconGetMessage
import com.pcremote.client.protocol.IconMessage
import java.util.Base64
import java.util.UUID

/** The programs' own icons from the PC, by [com.pcremote.client.protocol.AppInfo.iconKey]. */
internal val LocalPictures = staticCompositionLocalOf<Map<String, ImageBitmap>> { emptyMap() }

/**
 * Fetches each icon once, a few at a time, so that a long list of windows doesn't hold up the PC. A key stands for
 * exactly one picture, so what is here stays right on the next connection, too. One that didn't come is asked for again
 * when somebody needs it again, a few times.
 */
internal class PictureLink(
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> Map<String, ImageBitmap>,
    private val update: (Map<String, ImageBitmap>) -> Unit,
    private val clock: () -> Long,
    private val decode: (String) -> ImageBitmap? = ::picture,
) {
    private val waiting = linkedSetOf<String>()

    /** The keys on their way, and when they were asked for. */
    private val asked = mutableMapOf<String, Long>()
    private val tries = mutableMapOf<String, Int>()

    fun sessionChanged() {
        waiting.clear()
        asked.clear()
        tries.clear()
    }

    fun need(keys: List<String>) {
        waiting += keys.filter { it !in state() && it !in asked && (tries[it] ?: 0) < MAX_TRIES }
        next()
    }

    fun onIcon(msg: IconMessage) {
        if (msg.key !in tries) return
        asked.remove(msg.key)
        msg.png?.let(decode)?.let { picture ->
            waiting.remove(msg.key)
            update((state() + (msg.key to picture)).entries.toList().takeLast(MAX_KEPT).associate { it.toPair() })
        }
        next()
    }

    private fun next() {
        val now = clock()
        asked.values.removeAll { now - it > ANSWER_WAIT_MS } // its answer is lost
        while (asked.size < AT_ONCE) {
            val key = waiting.firstOrNull() ?: return
            if (!send(IconGetMessage(UUID.randomUUID().toString(), key))) return // it keeps its place
            waiting.remove(key)
            asked[key] = now
            tries[key] = (tries[key] ?: 0) + 1
        }
    }

    companion object {
        const val MAX_KEPT = 80
        const val AT_ONCE = 2
        const val MAX_TRIES = 3
        const val ANSWER_WAIT_MS = 5000L
    }
}

private const val MAX_SIDE = 256

/** null for anything that isn't a small picture. */
internal fun picture(png: String): ImageBitmap? = runCatching {
    val bytes = Base64.getDecoder().decode(png)
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    if (size.outWidth !in 1..MAX_SIDE || size.outHeight !in 1..MAX_SIDE) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
