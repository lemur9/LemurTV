package io.github.lemur9.lemurtv.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.*

internal class CommentControls(val style: CommentStyle, val track: CommentTrack) {
    val rows = listOf("show") + style.keys.takeWhile { it != "offset" } +
        listOf("episode", "offset", "mode", "pick", "clear", "block")
    var cursor by mutableIntStateOf(0)
    var preview by mutableStateOf(false)
    val key get() = rows[cursor]
    private val adjustable = setOf("size","alpha","travel","area","lanes","density","episode","offset")
    fun title(k: String) = when (k) {
        "show" -> "显示弹幕"
        "episode" -> "本集偏移"
        "pick" -> "手动匹配"
        "clear" -> if (style["mode"] == "自动") "恢复自动匹配" else "清除本集匹配"
        else -> style.title(k)
    }
    fun value(k: String, show: Boolean) = when (k) {
        "show" -> if (show) "开启" else "关闭"
        "episode" -> track.offsetLabel
        "pick" -> if (track.selected > 0) "已指定" else ""
        "clear" -> ""
        else -> style.label(k)
    }
    fun move(step: Int) {
        var next = cursor + step
        while (next in rows.indices) {
            val k = rows[next]
            if ((!preview || k in adjustable) && (k != "clear" || track.selected > 0)) {
                cursor = next
                return
            }
            next += step
        }
    }
    fun flush() {
        style.flush()
        track.flushOffset()
    }
    fun adjust(step: Int, enable: (Boolean) -> Unit) {
        when (key) {
            "show" -> enable(step > 0)
            "episode" -> track.adjust(track.offset + step * 1000)
            "pick", "clear", "block" -> Unit
            else -> style.adjust(key, step)
        }
    }
    fun press(show: Boolean, enable: (Boolean) -> Unit, pick: () -> Unit, words: () -> Unit) {
        when (key) {
            "show" -> enable(!show)
            "pick" -> pick()
            "clear" -> { track.choose(0, ""); cursor-- }
            "block" -> words()
            in adjustable -> preview = !preview
            else -> {
                style.adjust(key, if (style[key] == style.choices(key).first()) 1 else -1)
                flush()
            }
        }
    }
}

@Composable
internal fun BoxScope.CommentPanel(c: CommentControls, show: Boolean) {
    val scroll = rememberLazyListState()
    val fade = remember(c.preview) { Animatable(0f) }
    LaunchedEffect(fade) { fade.animateTo(1f, tween(120)) }
    val transition = Modifier.graphicsLayer { alpha = fade.value }
    if (c.preview) {
        CommentPreview(c, show, transition)
        return
    }
    val rows = c.rows.filter { it != "clear" || c.track.selected > 0 }
    val index = rows.indexOf(c.key)
    LaunchedEffect(index) {
        val target = index.coerceAtLeast(0)
        val info = scroll.layoutInfo
        val visible = info.visibleItemsInfo.firstOrNull { it.index == target }
        if (visible == null || visible.offset < 0 || visible.offset + visible.size > info.viewportEndOffset)
            scroll.scrollToItem((target - 3).coerceAtLeast(0))
    }
    Column(transition.align(Alignment.CenterEnd).width(510.dp).fillMaxHeight()
        .background(Night.copy(.96f)).padding(horizontal = 34.dp, vertical = 34.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("弹幕", 32, bold = true, modifier = Modifier.weight(1f))
            Label("第 ${c.track.number} 集", 20, Muted)
        }
        Spacer(Modifier.height(20.dp))
        LazyColumn(state = scroll, modifier = Modifier.weight(1f)) {
            items(rows, key = { it }) { k ->
                val section = when (k) {
                    "size" -> "弹幕样式"
                    "episode" -> "时间同步"
                    "mode" -> "匹配与过滤"
                    else -> null
                }
                if (section != null) Label(section, 18, Muted, modifier = Modifier.padding(14.dp, 12.dp, 0.dp, 6.dp))
                val active = c.key == k
                val value = c.value(k, show)
                Row(Modifier.fillMaxWidth().height(49.dp).padding(vertical = 2.dp)
                    .background(if (active) Mint else Color.Transparent, RoundedCornerShape(11.dp))
                    .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(c.title(k), 21, if (active) Night else Color.White, active, Modifier.weight(1f))
                    Label(value, 20, when {
                        active -> Night
                        value == "开启" -> Mint
                        else -> Muted
                    }, active)
                }
            }
        }
        if (show) {
            val status = c.track.label.ifBlank { c.track.status }
            if (status.isNotBlank()) Label(status, 18, Muted, modifier = Modifier.padding(top = 14.dp))
        }
    }
}

@Composable
private fun BoxScope.CommentPreview(c: CommentControls, show: Boolean, transition: Modifier) {
    val k = c.key
    Column(transition.align(Alignment.BottomCenter).padding(bottom = 46.dp).width(530.dp)
        .background(Night.copy(.94f), RoundedCornerShape(18.dp)).padding(26.dp, 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(c.title(k), 22, bold = true, modifier = Modifier.weight(1f))
            if (!show) Label("弹幕已关闭", 18, Muted, modifier = Modifier.padding(end = 16.dp))
            Label(c.value(k, show), 23, Mint, true)
        }
        Spacer(Modifier.height(14.dp))
        if (k == "area" || k == "density") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                c.style.choices(k).forEachIndexed { i, option ->
                    val active = option == c.style[k]
                    Box(Modifier.weight(1f).height(32.dp).background(Color.White.copy(.12f), RoundedCornerShape(5.dp)),
                        contentAlignment = Alignment.Center) {
                        if (k == "area") Box(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .fillMaxHeight(listOf(.333f,.5f,.75f,1f)[i])
                            .background(if (active) Mint else Color.White.copy(.2f), RoundedCornerShape(4.dp)))
                        else Label(option, 18, if (active) Mint else Muted, active)
                    }
                }
            }
        } else {
            val offset = k == "episode" || k == "offset"
            val ratio = if (offset) {
                val seconds = (if (k == "episode") c.track.offset else c.style[k].toInt()) / 1000f
                .5f + .5f * seconds / maxOf(10f, kotlin.math.abs(seconds))
            } else {
                val choices = c.style.choices(k)
                choices.indexOf(c.style[k]).coerceAtLeast(0).toFloat() / choices.lastIndex
            }
            Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                val start = 7.dp.toPx()
                val width = size.width - 2 * start
                val x = start + width * ratio
                val y = size.height / 2
                fun point(v: Float) = androidx.compose.ui.geometry.Offset(v,y)
                drawLine(Color.White.copy(.24f),point(start),point(start+width),4.dp.toPx())
                if (offset) drawCircle(Color.White, 4.dp.toPx(), center)
                drawLine(Mint, point(if (offset) center.x else start),point(x),4.dp.toPx())
                drawCircle(Mint,7.dp.toPx(),point(x))
            }
        }
    }
}

@Composable
internal fun CommentWords(style: CommentStyle, close: () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    var draft by remember { mutableStateOf<String?>(null) }
    val words = style.words()
    androidx.compose.ui.window.Dialog(close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
            Column(Modifier.width(690.dp).heightIn(max = 680.dp).background(Night, RoundedCornerShape(20.dp)).padding(34.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Label("屏蔽词", 30, bold = true)
                Action("添加屏蔽词", Modifier.focusRequester(first)) { draft = "" }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(words, key = { it }) { word ->
                        Action(word, Modifier.fillMaxWidth()) { draft = word }
                    }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
            draft?.let { old ->
                SettingEditor("屏蔽词 · " + if (old.isBlank()) "多个词用逗号分隔" else "留空删除", old, false, { draft = null }) { value ->
                    val next = if (old.isBlank()) words + value else words.map { if (it == old) value else it }
                    style.save("block", next.flatMap { it.split(',', '，') }.map { it.trim() }
                        .filter { it.isNotBlank() }.distinct().joinToString(","))
                }
            }
        }
    }
}
