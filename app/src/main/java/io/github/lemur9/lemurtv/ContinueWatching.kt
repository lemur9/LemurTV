package io.github.lemur9.lemurtv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.*
import io.github.lemur9.lemurtv.data.libraryKey

internal const val UndoMillis = 5000
internal const val HoldMillis = 600L

internal class RecentActions(
    val saved: (Film) -> Boolean,
    val toggle: (Film) -> Unit,
    val unfavorite: (Film) -> Unit,
    val remove: (Film) -> Unit
)

// Filter before the home shelf's 20-item limit, without changing the cloud ledger.
internal fun Catalog.withoutPending(pending: List<Film>): Catalog {
    if (pending.isEmpty()) return this
    val hidden = pending.map { it.libraryKey() }.toSet()
    return copy(rows = rows + ("继续观看" to rows["继续观看"].orEmpty().filterNot { it.libraryKey() in hidden }))
}

internal enum class CardOption(val label: String) {
    DELETE("删除记录"), SAVE("收藏"), UNSAVE("取消收藏")
}

internal fun homeOptions(saved: Boolean) =
    listOf(CardOption.DELETE, if (saved) CardOption.UNSAVE else CardOption.SAVE)

internal fun profileOptions(history: Boolean) =
    listOf(if (history) CardOption.DELETE else CardOption.UNSAVE)

@Composable
internal fun RecentMenu(options: List<CardOption>, second: Boolean) {
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) { fade.animateTo(1f, tween(150)) }
    Column(Modifier.fillMaxSize().padding(3.dp).graphicsLayer { alpha = fade.value }
        .background(Night.copy(.86f), RoundedCornerShape(11.dp)).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
        options.forEachIndexed { index, option ->
            val selected = second == (index == 1)
            val ink = if (selected) Night else Color.White
            Row(Modifier.fillMaxWidth().height(49.dp)
                .background(if (selected) Mint else Color.Transparent, RoundedCornerShape(11.dp)),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                if (option == CardOption.DELETE) Canvas(Modifier.size(22.dp)) {
                    val u = size.width / 22
                    val stroke = Stroke(1.8f * u, cap = StrokeCap.Round)
                    drawLine(ink, Offset(3*u,5*u), Offset(19*u,5*u), stroke.width, stroke.cap)
                    drawLine(ink, Offset(9*u,2*u), Offset(13*u,2*u), stroke.width, stroke.cap)
                    drawRoundRect(ink, Offset(5*u,5*u), Size(12*u,15*u),
                        androidx.compose.ui.geometry.CornerRadius(2*u), style = stroke)
                    for (x in listOf(9,13)) drawLine(ink, Offset(x*u,9*u), Offset(x*u,16*u), stroke.width, stroke.cap)
                } else Label(if (option == CardOption.UNSAVE) "★" else "☆", 23, ink)
                Label(option.label, 21, ink, selected)
            }
        }
    }
}

@Composable
internal fun BoxScope.HistoryUndo(batch: HistoryBatch) {
    val ms = remember(batch) { (batch.deadline - android.os.SystemClock.uptimeMillis()).coerceIn(0, UndoMillis.toLong()).toInt() }
    val remaining = remember(batch) { Animatable(ms.toFloat() / UndoMillis) }
    LaunchedEffect(remaining) { remaining.animateTo(0f, tween(ms, easing = LinearEasing)) }
    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
        .background(Night.copy(.97f), RoundedCornerShape(15.dp))
        .border(1.dp, Color.White.copy(.16f), RoundedCornerShape(15.dp))) {
        Row(Modifier.padding(horizontal = 26.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Label(batch.message, 21, modifier = Modifier.widthIn(max = 650.dp))
            Label("返回键撤销", 21, Mint, true)
        }
        Canvas(Modifier.matchParentSize().padding(horizontal = 15.dp)) {
            drawLine(Mint, Offset(0f, size.height), Offset(size.width * remaining.value, size.height), 3.dp.toPx())
        }
    }
}

// A hold opens the menu. Only a separate press starting inside it may run an action.
internal enum class RecentClick { OPEN, MENU, EXECUTE, IGNORE }

internal class RecentPress {
    var started by mutableStateOf<Long?>(null)
        private set
    private var inMenu = false

    fun down(time: Long, menu: Boolean) {
        if (started != null) return
        started = time
        inMenu = menu
    }

    fun cancel() { started = null }

    fun release(time: Long, menu: Boolean, canceled: Boolean): RecentClick {
        val start = started ?: return RecentClick.IGNORE
        cancel()
        return when {
            canceled -> RecentClick.IGNORE
            inMenu && menu -> RecentClick.EXECUTE
            inMenu || menu -> RecentClick.IGNORE
            time - start >= HoldMillis -> RecentClick.MENU
            else -> RecentClick.OPEN
        }
    }
}

internal class HistoryBatch(val films: List<Film>, val deadline: Long, val favorites: Boolean = false) {
    val message get() = if (favorites) {
        films.singleOrNull()?.let { "已取消收藏《${it.name}》" } ?: "已取消 ${films.size} 项收藏"
    } else {
        films.singleOrNull()?.let { "已删除《${it.name}》的观看记录" } ?: "已删除 ${films.size} 条观看记录"
    }

    fun unchanged(current: List<Film>) = films.filter { old ->
        current.any { it.id == old.id && it.savedAt == old.savedAt }
    }

    fun restoreFavorite(item: Film): HistoryBatch? {
        val keep = films.filterNot { it.libraryKey() == item.libraryKey() }
        return if (keep.isEmpty()) null else HistoryBatch(keep, deadline, favorites = true)
    }
}

internal class RecentControl {
    val press = RecentPress()
    var menu by mutableStateOf(false)
    var second by mutableStateOf(false)

    fun dismiss() {
        press.cancel()
        menu = false
    }

    fun handle(event: KeyEvent, options: List<CardOption>, open: () -> Unit,
               execute: (CardOption) -> Unit): Boolean {
        val key = event.key
        val down = event.type == KeyEventType.KeyDown
        val native = event.nativeKeyEvent
        val confirm = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter
        if (confirm) {
            if (down) {
                if (native.repeatCount == 0) press.down(native.eventTime, menu)
                // Some TV remotes report the platform long-press event before our timer.
                if (native.isLongPress && press.started != null && !menu) {
                    second = false
                    menu = true
                }
            } else when (press.release(native.eventTime, menu, native.isCanceled)) {
                RecentClick.OPEN -> open()
                RecentClick.MENU -> {
                    second = false
                    menu = true
                }
                RecentClick.EXECUTE -> {
                    menu = false
                    options.getOrNull(if (second) 1 else 0)?.let(execute)
                }
                RecentClick.IGNORE -> Unit
            }
            return true
        }
        if (menu && (key == Key.DirectionUp || key == Key.DirectionDown)) {
            if (down) {
                press.cancel()
                second = options.size > 1 && key == Key.DirectionDown
            }
            return true
        }
        if (down && (key == Key.DirectionLeft || key == Key.DirectionRight)) dismiss()
        return false
    }
}

@Composable
internal fun rememberRecentControl(id: String, active: Boolean, options: List<CardOption>): RecentControl {
    val control = remember(id, active, options) { RecentControl() }
    val press = control.press
    LaunchedEffect(control, press.started, control.menu) {
        if (control.menu) return@LaunchedEffect
        val start = press.started ?: return@LaunchedEffect
        kotlinx.coroutines.delay(start + HoldMillis - android.os.SystemClock.uptimeMillis())
        if (press.started == start) {
            control.second = false
            control.menu = true
        }
    }
    androidx.activity.compose.BackHandler(control.menu || press.started != null) { control.dismiss() }
    return control
}
