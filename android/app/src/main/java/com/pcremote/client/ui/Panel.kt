package com.pcremote.client.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*

internal val LocalNotice = compositionLocalOf<String?> { null }
internal val LocalBlocked = compositionLocalOf { false }
internal val panelShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

internal fun dockHeight(w: Dp, h: Dp) = if (h < 480.dp && w >= 460.dp) 56.dp else 128.dp
internal fun panelHeight(h: Dp, keyboard: Boolean) = when {
    keyboard -> if (h < 320.dp) h else minOf(320.dp, h - 128.dp)
    h < 320.dp -> (h - 48.dp).coerceIn(minOf(h, 104.dp), h)
    else -> minOf(h * .74f, h - 128.dp)
}

@Composable
internal fun Notice(message: String, modifier: Modifier = Modifier) {
    Text(message, modifier.widthIn(max = 400.dp).background(SlateSurfaceVariant, RoundedCornerShape(12.dp))
        .padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, StatusErrorColor, style = Detail)
}

@Composable
internal fun WorkPanel(
    modifier: Modifier, keyboard: Boolean = false, notice: String? = LocalNotice.current,
    noticeTag: String = "notice", header: @Composable RowScope.() -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomCenter) {
        val cap = panelHeight(maxHeight, keyboard)
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { fade.animateTo(1f, tween(140)) }
        val scroll = rememberScrollState()
        val short = cap < 260.dp
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
            .heightIn(min = minOf(cap, dockHeight(maxWidth, maxHeight)), max = cap)
            .then(Modifier.graphicsLayer { this.alpha = fade.value })
            .background(SlateSurface, panelShape).pointerInput(Unit) { awaitPointerEventScope {
                while (true) awaitPointerEvent()
            } }.padding(horizontal = if (maxWidth < 360.dp) 12.dp else 16.dp).padding(bottom = 16.dp)) {
            PanelHeader(if (keyboard) 48.dp else 56.dp, header)
            if (!short && notice != null) Notice(notice, Modifier.testTag(noticeTag))
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(if (keyboard) 4.dp else 8.dp)) {
                if (short && notice != null) {
                    LaunchedEffect(notice) { scroll.scrollTo(0) }
                    Notice(notice, Modifier.testTag(noticeTag))
                }
                body()
            }
        }
    }
}

@Composable
internal fun PanelHeader(height: Dp = 56.dp, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = height), Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically, actions)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModalPanel(close: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(true),
        sheetMaxWidth = 560.dp, shape = panelShape, containerColor = SlateSurface,
        scrimColor = Color.Black.copy(alpha = .48f), dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 16.dp)) {
            content()
        }
    }
}
