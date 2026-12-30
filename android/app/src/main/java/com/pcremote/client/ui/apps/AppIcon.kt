package com.pcremote.client.ui.apps

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pcremote.client.protocol.AppInfo
import com.pcremote.client.ui.Glyphs
import com.pcremote.client.ui.theme.ControlSurface
import com.pcremote.client.ui.theme.ItemIcon
import com.pcremote.client.ui.theme.StatusConnectedColor

/** Until the PC has sent the program's own icon, and for an older PC that has none. */
private fun stand(kind: String): ImageVector = when (kind) {
    "browser" -> Icons.Default.Public
    "player" -> Glyphs.Media
    "calculator" -> Icons.Default.Calculate
    "sound" -> Icons.AutoMirrored.Filled.VolumeUp
    "editor" -> Icons.Default.Code
    else -> Glyphs.Windows
}

/** The program's own icon, with a green dot while it runs. */
@Composable
internal fun AppIcon(key: String?, kind: String = "app", running: Boolean = false) {
    Box(Modifier.size(29.dp)) {
        val picture = key?.let { LocalPictures.current[it] }
        if (picture != null) Image(picture, null, Modifier.fillMaxSize().testTag("picture_$key"), filterQuality = FilterQuality.High)
        else Icon(stand(kind), null, Modifier.align(Alignment.Center).size(24.dp), ItemIcon)
        if (running) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 1.dp).size(11.dp).background(ControlSurface, CircleShape)
            .padding(2.dp).background(StatusConnectedColor, CircleShape))
    }
}

@Composable
internal fun AppIcon(app: AppInfo) = AppIcon(app.iconKey, app.icon, app.running == true)
