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
 * Fetches each icon once. A key stands for exactly one picture, so what is here stays right on the
 * next connection, too.
 */
internal class PictureLink(
    private val send: (ClientMessage) -> Boolean,
    private val state: () -> Map<String, ImageBitmap>,
    private val update: (Map<String, ImageBitmap>) -> Unit,
    private val decode: (String) -> ImageBitmap? = ::picture,
) {
    private val asked = mutableSetOf<String>()

    fun sessionChanged() = asked.clear()

    fun need(keys: List<String>) {
        for (key in keys.distinct()) {
            if (key in state() || !asked.add(key)) continue
            if (!send(IconGetMessage(UUID.randomUUID().toString(), key))) return
        }
    }

    fun onIcon(msg: IconMessage) {
        if (msg.key !in asked) return
        val picture = msg.png?.let(decode) ?: return
        update((state() + (msg.key to picture)).entries.toList().takeLast(MAX_KEPT).associate { it.toPair() })
    }

    companion object {
        const val MAX_KEPT = 80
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
