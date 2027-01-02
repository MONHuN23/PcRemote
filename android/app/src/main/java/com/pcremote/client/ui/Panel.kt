package com.pcremote.client.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import kotlinx.coroutines.launch

internal val LocalNotice = compositionLocalOf<String?> { null }
internal val LocalBlocked = compositionLocalOf { false }
/** Takes the height of the panel that lies over the touchpad, so that the pad can end above it. */
internal val LocalPanelCover = staticCompositionLocalOf<(Int) -> Unit> { {} }
internal val panelShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

internal fun dockHeight(w: Dp, h: Dp) = if (h < 480.dp && w >= 460.dp) 56.dp else 128.dp
internal fun panelHeight(h: Dp, keyboard: Boolean) = when {
    keyboard -> if (h < 320.dp) h else minOf(320.dp, h - 128.dp)
    h < 320.dp -> (h - 48.dp).coerceIn(minOf(h, 104.dp), h)
    else -> minOf(h * .74f, h - if (h < 480.dp) 128.dp else 118.dp)
}

@Composable
internal fun Notice(message: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Text(message, modifier.widthIn(max = 400.dp).background(ToastSurface, shape).border(1.dp, ToastEdge, shape)
        .padding(horizontal = 16.dp, vertical = 11.dp).semantics { liveRegion = LiveRegionMode.Polite }, ToastText,
        style = Control.copy(fontSize = 14.sp))
}

@Composable
internal fun WorkPanel(
    modifier: Modifier, keyboard: Boolean = false, notice: String? = LocalNotice.current,
    noticeTag: String = "notice", scroll: ScrollState = rememberScrollState(),
    onClose: (() -> Unit)? = null,
    header: @Composable RowScope.() -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomCenter) {
        val cap = panelHeight(maxHeight, keyboard)
        val dock = dockHeight(maxWidth, maxHeight)
        val side = if (maxWidth < 360.dp) 12.dp else 16.dp
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { fade.animateTo(1f, tween(140)) }
        val short = cap < 260.dp
        val cover = LocalPanelCover.current
        DisposableEffect(cover) { onDispose { cover(0) } }
        val density = LocalDensity.current
        val dismissThresholdPx = with(density) { 56.dp.toPx() }
        val dragOffsetY = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val currentOnClose by rememberUpdatedState(onClose)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Over the touchpad, where it moves nothing in the panel.
            if (!short && notice != null) Notice(notice, Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp).testTag(noticeTag))
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .heightIn(min = minOf(cap, dock), max = cap)
                .onSizeChanged { cover(it.height) }
                .graphicsLayer {
                    this.alpha = fade.value
                    this.translationY = dragOffsetY.value
                }
                .background(PanelSurface, panelShape).pointerInput(Unit) { awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                } }.padding(horizontal = side).padding(bottom = 16.dp)) {
                val dragModifier = if (!keyboard && currentOnClose != null) {
                    Modifier.testTag("panel_drag_header").pointerInput(dismissThresholdPx) {
                        detectVerticalDragGestures(
                            onVerticalDrag = { change, dragAmount ->
                                val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                                if (next > 0f || dragAmount > 0f) {
                                    change.consume()
                                    scope.launch { dragOffsetY.snapTo(next) }
                                }
                            },
                            onDragEnd = {
                                val closeAction = currentOnClose
                                if (dragOffsetY.value >= dismissThresholdPx && closeAction != null) {
                                    scope.launch { dragOffsetY.snapTo(0f) }
                                    closeAction()
                                } else {
                                    scope.launch { dragOffsetY.animateTo(0f, tween(160)) }
                                }
                            },
                            onDragCancel = {
                                scope.launch { dragOffsetY.animateTo(0f, tween(160)) }
                            },
                        )
                    }
                } else {
                    Modifier
                }
                Column(Modifier.fillMaxWidth().then(dragModifier)) {
                    if (!keyboard) GrabBar(if (short) 4.dp else 7.dp)
                    OnThisPhone { PanelHeader(if (keyboard || short) 48.dp else 52.dp, header) }
                }
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(if (keyboard) 4.dp else 9.dp)) {
                    if (short && notice != null) {
                        LaunchedEffect(notice) { scroll.scrollTo(0) }
                        Notice(notice, Modifier.testTag(noticeTag))
                    }
                    body()
                }
            }
        }
    }
}

/** Shows that this lies over the touchpad and can be dragged down to dismiss (F-14). */
@Composable
internal fun GrabBar(top: Dp = 7.dp) = Box(Modifier.fillMaxWidth().padding(top = top, bottom = 2.dp), Alignment.Center) {
    Box(Modifier.size(32.dp, 4.dp).background(GrabHandle, RoundedCornerShape(4.dp)).testTag("grab_handle"))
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
        sheetMaxWidth = 560.dp, shape = panelShape, containerColor = PanelSurface,
        scrimColor = Color.Black.copy(alpha = .6f), dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing }) {
        Column(Modifier.layout { measurable, limits ->
            // Leaves a strip of what is behind it, where the window is high enough.
            val top = (limits.maxHeight * .025f).toInt().takeIf { limits.hasBoundedHeight && limits.maxHeight > 600.dp.roundToPx() } ?: 0
            val placeable = measurable.measure(limits.copy(minHeight = 0, maxHeight = limits.maxHeight - top))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            GrabBar()
            content()
        }
    }
}
