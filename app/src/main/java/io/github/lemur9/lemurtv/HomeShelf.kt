package io.github.lemur9.lemurtv

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.unit.dp

private const val ShelfSize = 5

// One focus target per shelf keeps vertical navigation independent of offscreen lazy items.
@Composable
internal fun HomeShelf(
    title: String, items: List<Film>, entry: Modifier, remembered: String?,
    column: () -> Int, select: (String, Int) -> Unit, open: (Film) -> Unit, recent: RecentActions? = null
) {
    val maxFirst = (items.size - ShelfSize).coerceAtLeast(0)
    var first by rememberSaveable { mutableIntStateOf(0) }
    var slot by rememberSaveable { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(false) }
    var near by remember { mutableStateOf(false) }
    var backwards by remember { mutableStateOf(false) }
    var lastMove by remember { mutableLongStateOf(0L) }
    val state = rememberLazyListState()
    val ids = remember(items) { items.map { it.id } }

    fun choose(index: Int, start: Int) {
        val target = index.coerceIn(items.indices)
        first = start.coerceIn(0, maxFirst).coerceIn((target - ShelfSize + 1).coerceAtLeast(0), target)
        slot = target - first
        select(items[target].id, slot)
    }

    val current = (first + slot).coerceIn(items.indices)
    val item = items[current]
    val options = recent?.let { homeOptions(it.saved(item)) }.orEmpty()
    val control = if (recent != null) rememberRecentControl(item.id, active, options) else null
    LaunchedEffect(ids) {
        first = first.coerceAtMost(maxFirst)
        if (active) {
            val index = ids.indexOf(remembered).takeIf { it >= 0 } ?: current
            choose(index, index - slot)
        }
    }
    val show = near || active
    LaunchedEffect(show, first, ids) {
        if (show) {
            val start = first.coerceAtMost(maxFirst)
            if (active && kotlin.math.abs(state.firstVisibleItemIndex - start) == 1)
                state.animateScrollToItem(start)
            else state.scrollToItem(start)
        }
    }
    Column(Modifier.padding(horizontal = 72.dp)) {
        Column(entry.fillMaxWidth().onGloballyPositioned {
            val top = it.positionInRoot().y
            val margin = it.size.height / 2
            near = top < it.findRootCoordinates().size.height + margin && top + it.size.height > -margin
        }.onFocusChanged {
            if (it.isFocused && !active) {
                val saved = ids.indexOf(remembered)
                if (saved >= 0) choose(saved, saved - column())
                else choose(first.coerceAtMost(maxFirst) + column(), first)
            }
            active = it.isFocused
        }.onPreviewKeyEvent { event ->
            val key = event.key
            val native = event.nativeKeyEvent
            if (recent != null && control != null && control.handle(event, options, { open(item) }) {
                    if (it == CardOption.DELETE) recent.remove(item) else recent.toggle(item)
                }) return@onPreviewKeyEvent true
            when (key) {
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (event.type == KeyEventType.KeyDown) {
                        if (native.repeatCount == 0 || native.eventTime - lastMove >= 100L) {
                            lastMove = native.eventTime
                            backwards = key == Key.DirectionLeft
                            val index = first + slot + if (backwards) -1 else 1
                            if (index in items.indices) {
                                // Retain a visible card ahead of the cursor while the list moves.
                                val start = if (backwards) minOf(first, index - 1)
                                    else maxOf(first, index - ShelfSize + 2)
                                choose(index, start)
                            }
                        }
                    }
                    true
                }
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled)
                        open(items[(first + slot).coerceIn(items.indices)])
                    true
                }
                else -> false
            }
        }.focusable()) {
            Row(Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ShelfTitle(title)
                Spacer(Modifier.weight(1f))
                if (active) Label("${current + 1} / ${items.size}", 21, Muted)
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(228.dp)) {
                if (show) LazyRow(
                    state = state, userScrollEnabled = false,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    itemsIndexed(items, key = { _, film -> film.id }) { index, film ->
                        FilmCard(film, title == "继续观看", Modifier.focusProperties { canFocus = false },
                            rowFocus = active && index == current,
                            overlay = if (recent != null && control?.menu == true && index == current) {
                                { RecentMenu(options, control.second) }
                            } else null) {
                            choose(index, first)
                            open(film)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(44.dp))
    }
    if (active) {
        // Keep overlapping requests alive as the window moves, cancel on direction changes.
        for (n in 0..2) {
            val index = if (backwards) first - 1 - n else first + ShelfSize + n
            items.getOrNull(index)?.poster?.let { url ->
                key(index, url) { PreloadCard(url) }
            }
        }
    }
}
