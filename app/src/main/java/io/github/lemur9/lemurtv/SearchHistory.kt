package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun RefreshIcon(ink: Color) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        val stroke = Stroke(2.1f * u, cap = StrokeCap.Round)
        repeat(2) { half ->
            rotate(half * 180f) {
                drawArc(ink, 193f, 138f, false, Offset(3*u,3*u),
                    androidx.compose.ui.geometry.Size(18*u,18*u), style = stroke)
                val tip = Offset(20*u, 8*u)
                drawLine(ink, Offset(20*u, 2.6f*u), tip, stroke.width, stroke.cap)
                drawLine(ink, Offset(14.7f*u, 8*u), tip, stroke.width, stroke.cap)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private object HistoryEdge : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val inset = containerSize * .05f
        return when {
            offset < inset -> offset - inset
            offset + size > containerSize - inset -> offset + size - containerSize + inset
            else -> 0f
        }
    }
}

private fun Modifier.fadeEdges(scroll: ScrollState) = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithContent {
    drawContent()
    val width = size.width * .045f
    if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(
        listOf(Color.Transparent, Color.Black), endX = width), blendMode = BlendMode.DstIn)
    if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(
        listOf(Color.Black, Color.Transparent), startX = size.width - width), blendMode = BlendMode.DstIn)
}

@Composable
private fun DeleteBadge(selected: Boolean, modifier: Modifier) {
    Canvas(modifier.size(23.dp).background(if (selected) Color(0xffdb424c) else Color(0xff455460), CircleShape)
        .border(1.5.dp, if (selected) Color.White else Night, CircleShape)) {
        val d = size.width * .16f
        for (y in listOf(d, -d)) {
            val delta = Offset(d, y)
            drawLine(Color.White, center - delta, center + delta, 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchHistory(
    state: SearchState, names: List<String>, fraction: Float, targets: List<FocusRequester>, suggested: FocusRequester?,
    input: FocusRequester, downTarget: (Int) -> FocusRequester,
    onFocus: (Int) -> Unit, search: (String) -> Unit
) {
    val exiting = suggested == null
    val scroll = rememberScrollState()
    val clear = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    var restore by remember { mutableIntStateOf(-1) }
    var focused by remember { mutableIntStateOf(-1) }
    val press = remember { RecentPress() }
    fun close() {
        press.cancel()
        if (focused == names.size) targets.last().requestFocus()
        editing = false
    }
    BackHandler(!exiting && (editing || press.started != null)) { close() }
    LaunchedEffect(press.started, editing) {
        val start = press.started ?: return@LaunchedEffect
        if (!editing) {
            delay(start + HoldMillis - android.os.SystemClock.uptimeMillis())
            if (press.started == start) editing = true
        }
    }
    LaunchedEffect(names, restore) {
        if (restore >= 0) {
            targets.getOrNull(restore)?.requestFocus()
            restore = -1
        }
    }
    fun activate(index: Int) {
        if (exiting) return
        if (!editing) search(names[index])
        else if (index == names.size || names.size == 1) {
            input.requestFocus()
            state.clearHistory()
        } else {
            restore = minOf(index, names.lastIndex - 1)
            state.removeHistory(names[index])
        }
    }
    val angle = if (editing) rememberInfiniteTransition(label = "history").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(145, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "tilt") else null
    Row(Modifier.fillMaxWidth().layout { measurable, constraints ->
        val row = measurable.measure(constraints)
        layout(row.width, ((row.height + 16.dp.toPx()) * fraction).toInt()) {
            row.placeRelative(0, 0)
        }
    }.graphicsLayer { alpha = fraction * fraction }.onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        when (event.key) {
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                val index = focused
                if (index !in names.indices && !(editing && index == names.size)) return@onPreviewKeyEvent true
                if (event.type == KeyEventType.KeyDown) {
                    if (native.repeatCount == 0 && native.downTime != press.started) {
                        // Some TV input drivers omit the release after a long press.
                        press.cancel()
                        press.down(native.downTime, editing)
                    }
                    if (native.isLongPress && press.started != null) editing = true
                } else when (press.release(native.eventTime, editing, native.isCanceled)) {
                    RecentClick.MENU -> editing = true
                    RecentClick.EXECUTE, RecentClick.OPEN -> activate(index)
                    RecentClick.IGNORE -> Unit
                }
                true
            }
            Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight -> {
                press.cancel()
                editing && (event.key == Key.DirectionUp || event.key == Key.DirectionDown)
            }
            else -> false
        }
    }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Label("最近搜索", 21, Muted)
        CompositionLocalProvider(LocalBringIntoViewSpec provides HistoryEdge) {
            Row(Modifier.weight(1f).fadeEdges(scroll).horizontalScroll(scroll).padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                names.forEachIndexed { index, name ->
                    val cell = if (index == 0 && suggested != null) Modifier.focusRequester(suggested) else Modifier
                    Box(Modifier.padding(vertical = 6.dp).graphicsLayer {
                        rotationZ = (angle?.value ?: 0f) * if (index % 2 == 0) 1 else -1
                    }) {
                        ChipButton(name, cell.widthIn(max = 224.dp).focusRequester(targets[index])
                            .onFocusChanged { if (it.isFocused) { focused = index; onFocus(index) } }
                            .focusProperties {
                                canFocus = !exiting
                                up = input
                                left = targets.getOrNull(index - 1) ?: FocusRequester.Cancel
                                right = targets.getOrNull(index + 1) ?: if (editing) clear else FocusRequester.Cancel
                                down = downTarget(index)
                            }, marquee = true) { activate(index) }
                        if (editing) DeleteBadge(focused == index, Modifier.align(Alignment.TopEnd).offset(5.dp, (-5).dp))
                    }
                }
            }
        }
        Box(Modifier.width(96.dp), contentAlignment = Alignment.CenterEnd) {
            if (editing) ChipButton("清空", Modifier.focusRequester(clear)
                .onFocusChanged { if (it.isFocused) focused = names.size }
                .focusProperties { canFocus = !exiting; left = targets.last(); right = FocusRequester.Cancel }) { activate(names.size) }
        }
    }
}
