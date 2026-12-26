package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.foundation.lazy.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.*
import io.github.lemur9.lemurtv.player.SourceTiming
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.Source
import io.github.lemur9.lemurtv.player.Metrics
import java.util.Locale

private fun mbps(bits: Long?) = bits?.let { String.format(Locale.ROOT, "%.2f Mbps", it / 1e6) } ?: "—"

@Composable
private fun SourceMetricsRow(
    source: Source? = null, metrics: Metrics? = null, status: String = "",
    current: Boolean = false, focused: Boolean = false, select: () -> Unit = {}
) {
    val header = source == null
    val ink = when {
        header -> Muted
        focused -> Night
        current -> Mint
        else -> Color.White
    }
    val row = if (header) Modifier else Modifier.height(70.dp)
        .clip(RoundedCornerShape(14.dp))
        .focusProperties { canFocus = false }
        .background(if (focused) Mint else Color.White.copy(.05f)).clickable(onClick = select)
    Row(row.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        val name = if (source == null) "来源" else source.name
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Label(name, 21, ink, current, Modifier.weight(1f, fill = false))
            if (current) {
                Spacer(Modifier.width(12.dp))
                Canvas(Modifier.size(17.dp)) {
                    val middle = androidx.compose.ui.geometry.Offset(size.width * .36f, size.height * .77f)
                    drawLine(ink, androidx.compose.ui.geometry.Offset(0f, size.height * .44f), middle,
                        2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(ink, middle, androidx.compose.ui.geometry.Offset(size.width, size.height * .14f),
                        2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
        Label(if (source == null) "集数" else source.episodes.size.toString(), 20, ink, modifier = Modifier.width(80.dp))
        if (!header && metrics == null) {
            Label(status, 20, ink, modifier = Modifier.width(620.dp))
        } else {
            Label(if (header) "画质" else metrics?.height?.let { "${it}p" } ?: "—", 20, ink, modifier = Modifier.width(120.dp))
            Label(if (header) "下载速度" else mbps(metrics?.speed), 20, ink, modifier = Modifier.width(180.dp))
            Label(if (header) "响应时间" else "${metrics?.latency} ms", 20, ink, modifier = Modifier.width(140.dp))
            Label(if (header) "估算码率" else mbps(metrics?.bitrate), 20, ink, modifier = Modifier.width(180.dp))
        }
    }
}

@Composable
internal fun SourcePanel(
    sources: List<Source>, currentKey: String?, episode: Int, timing: SourceTiming,
    dismiss: () -> Unit, loading: Boolean = false, emptyMessage: String = "暂无来源",
    retry: (() -> Unit)? = null, select: (Source) -> Unit
) {
    val ready = !loading && timing.complete(sources, episode)
    val rows = if (ready) timing.ranked(sources, episode, currentKey)
        else sources.sortedByDescending { it.key == currentKey }
    var target by remember(currentKey, episode) { mutableStateOf(currentKey) }
    val index = rows.indexOfFirst { it.key == target }.coerceAtLeast(0)
    val focus = remember { FocusRequester() }
    val density = LocalDensity.current
    val scroll = rememberLazyListState()
    val keys = rows.map { it.key }
    LaunchedEffect(keys, index) {
        if (rows.isEmpty()) return@LaunchedEffect
        target = rows[index].key
        val visible = scroll.layoutInfo.visibleItemsInfo
        val item = visible.firstOrNull { it.key == target }
        if (item == null || item.offset < 0 || item.offset + item.size > scroll.layoutInfo.viewportEndOffset) {
            scroll.scrollToItem((index - 3).coerceAtLeast(0))
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                Column(Modifier.width(1100.dp).fillMaxHeight().background(Night).padding(42.dp)
                    .focusRequester(focus).onPreviewKeyEvent { event ->
                        val step = when (event.key) {
                            Key.DirectionUp -> -1
                            Key.DirectionDown -> 1
                            Key.DirectionLeft -> -8
                            Key.DirectionRight -> 8
                            Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> 0
                            else -> return@onPreviewKeyEvent false
                        }
                        if (rows.isEmpty() && !loading && step == 0 &&
                            event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            retry?.invoke()
                        }
                        if (event.type == KeyEventType.KeyDown && rows.isNotEmpty()) {
                            val position = rows.indexOfFirst { it.key == target }.coerceAtLeast(0)
                            if (step != 0) target = rows[(position + step).coerceIn(rows.indices)].key
                            else if (event.nativeKeyEvent.repeatCount == 0) rows.getOrNull(position)?.let(select)
                        }
                        true
                    }.focusable(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("播放来源", 32, bold = true, modifier = Modifier.weight(1f))
                        if (rows.isNotEmpty()) Label("${index + 1} / ${rows.size}", 20, Muted)
                    }
                    if (rows.isEmpty()) {
                        val message = emptyMessage.ifBlank { "暂无来源" }
                        if (loading) Label(message, 22, Muted)
                        else FailureNotice(message) {
                            if (retry != null) Action("重新加载", compact = true, selected = true, onClick = retry)
                        }
                    } else {
                        SourceMetricsRow()
                        LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(rows, key = { _, source -> source.key }) { i, source ->
                                SourceMetricsRow(source, timing.metrics(source, episode), timing.label(source, episode),
                                    source.key == currentKey, i == index) { select(source) }
                            }
                        }
                    }
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
}
