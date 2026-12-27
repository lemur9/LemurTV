package io.github.lemur9.lemurtv.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.*

private val sheet = Color(0xff0b161b).copy(.97f)
private val sheetItem = Color(0xff18282e)

@Composable
private fun Timeline(p: Playback, rows: List<RangeRow>, c: RangeControls) {
    val total = p.duration.coerceAtLeast(1)
    val t = c.preview ?: p.position
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        fun x(ms: Long) = size.width * (ms.toFloat() / total).coerceIn(0f, 1f)
        val mid = center.y
        fun bar(a: Long, b: Long, color: Color, width: Int) {
            drawLine(color, Offset(x(a), mid), Offset(x(b), mid), width.dp.toPx(), StrokeCap.Round)
        }
        bar(0, total, Color(0xff35474e), 5)
        rows.forEachIndexed { i, row ->
            if (!row.disabled && row.segment.valid(total)) bar(row.segment.start, row.segment.end, when {
                row.mark == null -> Color(0xff9ccec6)
                else -> Mint
            }, if (c.focus == i + 1) 10 else 6)
        }
        if (c.editing && c.start != null && c.end != null) bar(c.start!!, c.end!!, Mint, 9)
        drawCircle(Color.White, 5.dp.toPx(), Offset(x(p.position), mid))
        if (c.preview != null) drawLine(Color.White, Offset(x(t), mid - 10.dp.toPx()),
            Offset(x(t), mid + 10.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Label(clock(p.position), 18, Color.White)
        Label(clock(total), 18, Muted)
    }
}

@Composable
private fun RangeItem(name: String, value: String, focused: Boolean, detail: String = "") {
    val ink = if (focused) Night else Color.White
    Row(Modifier.fillMaxWidth().background(if (focused) Mint else sheetItem, RoundedCornerShape(12.dp))
        .padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Label(name, 23, ink, true)
            if (detail.isNotEmpty()) Label(detail, 19, if (focused) Night else Muted)
        }
        if (value.isNotEmpty()) Label(value, 19, if (focused) ink else Mint)
    }
}

@Composable
internal fun BoxScope.RangePanel(p: Playback, ranges: SkipRanges, c: RangeControls) {
    val engine = p.engine as? Media3Engine ?: return
    val time = c.preview
    if (ranges.enabled && time != null && p.duration > 0) {
        RangePreview(engine, time, c.previewBounds, c.scrubbing,
            Modifier.align(Alignment.BottomEnd).padding(end = 548.dp, bottom = 52.dp)
                .width(400.dp).height(225.dp))
    }
    Column(Modifier.align(Alignment.CenterEnd).width(514.dp).fillMaxHeight().background(sheet)
        .padding(38.dp, 44.dp)) {
        Label(if (!c.editing) "片头片尾" else when {
            c.origin.isNotEmpty() -> "编辑" + c.origin.substringBefore(":")
            c.saved == null -> "添加区间"
            else -> "编辑区间"
        }, 34, bold = true)
        Spacer(Modifier.height(22.dp))
        if (!c.editing) {
            RangeItem("自动跳过", if (ranges.enabled) "已开启" else "已关闭", c.focus == 0)
            if (!ranges.enabled) return@Column
            Spacer(Modifier.height(14.dp))
        }
        val rows = ranges.rows(p.duration)
        Timeline(p, rows, c)
        if (c.editing) {
            Spacer(Modifier.height(22.dp))
            RangeEditor(p, c)
            return@Column
        }
        if (ranges.status.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Label(ranges.status, 19, Muted)
        }
        Spacer(Modifier.height(18.dp))
        val list = rememberLazyListState()
        LaunchedEffect(c.focus, rows.size) {
            val target = (c.focus - 1).coerceIn(0, rows.size)
            if (list.layoutInfo.visibleItemsInfo.none { it.index == target && it.offset >= 0 &&
                    it.offset + it.size <= list.layoutInfo.viewportEndOffset })
                list.scrollToItem(target)
        }
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(rows) { index, row ->
                val s = row.segment
                val source = when {
                    row.disabled -> "已关闭"
                    !s.valid(p.duration) -> "超出时长"
                    row.mark == null || row.fallback -> "在线"
                    row.origin.isNotEmpty() -> "已调整"
                    else -> "手动"
                }
                RangeItem(s.name, source, c.focus == index + 1, if (row.disabled) "" else clock(s.start) + "  –  " + clock(s.end))
            }
            item { RangeItem("＋  添加区间", "", c.focus == rows.size + 1) }
        }
        if (c.message.isNotEmpty()) Label(c.message, 19, Mint)
    }
}

@Composable
private fun RangeEditor(p: Playback, c: RangeControls) {
    fun stamp(ms: Long?) = ms?.let { clock(if (c.remaining) p.duration - it else it) } ?: "标记"
    fun value(field: Int, text: String) = if (c.field == field) "‹   $text   ›" else text
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RangeItem("计时方式", value(0, if (c.remaining) "剩余时间" else "正向计时"), c.field == 0)
        RangeItem("开始", value(1, stamp(c.start)), c.field == 1)
        RangeItem("结束", value(2, stamp(c.end)), c.field == 2)
        if (c.canRemove) {
            RangeItem(if (c.origin.isEmpty()) "删除区间" else "恢复默认", "", c.field == 3)
        }
        if (c.message.isNotBlank()) Label(c.message, 19, Mint)
    }
}
