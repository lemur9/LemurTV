package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONArray

internal class SearchState(
    val service: VideoSearch, private val prefs: SharedPreferences,
    private val scope: CoroutineScope, val expired: () -> Unit
) {
    val input = TextFieldState()
    var query by mutableStateOf("")
    var results by mutableStateOf(Results(loading = false))
    var history by mutableStateOf(JSONArray(prefs.getString("recent", "[]")).let { array ->
        List(array.length()) { array.getString(it) }
    })
    private var job: Job? = null
    // Keep this batch through details and live catalog refreshes, until search is exited.
    var recommendations by mutableStateOf(emptyList<Film>())
        private set
    private var previous = emptyList<Film>()

    fun refreshRecommendations(catalog: Catalog) {
        recommendations = catalog.recommend(recommendations.ifEmpty { previous })
    }

    fun leaveSearch() {
        previous = recommendations
        recommendations = emptyList()
    }

    fun removeHistory(name: String) {
        history = history - name
        prefs.edit().putString("recent", JSONArray(history).toString()).apply()
    }

    fun clearHistory() {
        history = emptyList()
        prefs.edit().remove("recent").apply()
    }

    fun reset() {
        job?.cancel()
        query = ""
        results = Results(loading = false)
    }

    fun submit(value: String, live: Boolean = false) {
        val name = value.trim().take(100)
        reset()
        if (name.isBlank()) return
        if (!live) input.setTextAndPlaceCursorAtEnd(name)
        query = name
        if (!live) record(name)
        results = Results()
        job = scope.launch {
            try {
                if (live) {
                    delay(800)
                    launch {
                        delay(700)
                        if (query == name && input.composition == null &&
                            input.text.toString().trim().take(100) == name) record(name)
                    }
                }
                service.find(name).collect {
                    if (isActive && query == name) results = it
                }
            } catch (_: Expired) {
                expired()
            }
        }
    }
    fun record(name: String) {
        if (name.isBlank() || history.firstOrNull() == name) return
        history = (listOf(name) + history).distinct().take(12)
        prefs.edit().putString("recent", JSONArray(history).toString()).apply()
    }
}

@Composable
internal fun SearchPage(state: SearchState, catalog: Catalog, open: (Film) -> Unit, navigate: (String) -> Unit) {
    val initial = remember { FocusRequester() }
    var last by rememberSaveable { mutableStateOf("") }
    val typed = state.input.text.toString().trim().take(100)
    val active = typed.isNotEmpty() && typed == state.query
    val result = state.results
    val recommendations = state.recommendations
    LaunchedEffect(catalog, typed.isEmpty()) {
        if (typed.isEmpty() && recommendations.size < 14) state.refreshRecommendations(catalog)
    }
    val cards = remember(active, result, typed) {
        if (active) result.ranked(typed) else emptyList()
    }
    var page by rememberSaveable(typed) { mutableIntStateOf(0) }
    val lastIndex = cards.indexOfFirst { it.id == last }
    val currentPage = if (lastIndex >= 0) lastIndex / 14 else page.coerceAtMost(((cards.size - 1) / 14).coerceAtLeast(0))
    val visible = cards.drop(currentPage * 14).take(14)
    val restore = visible.any { it.id == last } ||
        (typed.isEmpty() && recommendations.any { it.id == last })
    val targets = remember { List(14) { FocusRequester() } }
    val firstCard = targets.first()
    var pending by remember { mutableStateOf("") }
    LaunchedEffect(currentPage, pending, cards) {
        if (pending.isNotEmpty()) {
            val slot = visible.indexOfFirst { it.id == pending }
            if (slot >= 0) targets[slot].requestFocus()
            pending = ""
        }
    }
    val suggested = remember { FocusRequester() }
    val input = remember { FocusRequester() }
    var phone by remember { mutableStateOf(false) }
    val remote = (androidx.activity.compose.LocalActivity.current as MainActivity).remote
    val phoneButton = remember { FocusRequester() }
    DisposableEffect(remote) {
        remote.onSearch = { value ->
            phone = false
            if (value != null) {
                last = ""
                input.requestFocus()
                if (value.isBlank()) state.input.clearText() else state.submit(value)
            } else phoneButton.requestFocus()
        }
        onDispose {
            remote.onSearch = null
            if (remote.searchOnly) remote.stop()
        }
    }
    BackHandler(phone) {
        phone = false
        if (remote.searchOnly) remote.stop()
        phoneButton.requestFocus()
    }
    val hasText = state.input.text.isNotEmpty()
    BackHandler(hasText && !phone) {
        input.requestFocus()
        last = ""
        pending = ""
        state.reset()
        state.input.clearText()
    }
    val header = remember { FocusRequester() }
    val fieldTarget = Modifier.focusRequester(input).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else when (event.key) {
            Key.DirectionUp -> header.requestFocus()
            Key.DirectionRight -> phoneButton.requestFocus()
            Key.DirectionDown -> when {
                phone -> true
                typed.isEmpty() && (state.history.isNotEmpty() || recommendations.isNotEmpty()) -> suggested.requestFocus()
                visible.isNotEmpty() -> firstCard.requestFocus()
                else -> false
            }
            else -> false
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
    val composing = state.input.composition != null
    LaunchedEffect(typed, composing) {
        if (typed != state.query) {
            last = ""
            pending = ""
            if (composing) state.reset() else state.submit(typed, live = true)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header({ tag ->
            val target = if (tag == "tab:搜索") Modifier.focusRequester(header) else Modifier
            target.focusProperties { down = input }
        }, "搜索") { if (it == "搜索") input.requestFocus() else navigate(it) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 76.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("搜索影片名称", state.input, KeyboardType.Text,
                (if (!restore) fieldTarget.focusRequester(initial) else fieldTarget).weight(1f), search = true)
            ChipButton(if (phone) "收起扫码" else "扫码输入", Modifier.focusRequester(phoneButton)
                .focusProperties { left = input }, icon = { ScanIcon(it) }) {
                phone = !phone
                if (phone && remote.link.isBlank()) lanAddress()?.let { remote.start(it, search = true) }
                else if (!phone && remote.searchOnly) remote.stop()
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 76.dp).padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (phone) PhoneSearch(remote)
            else if (typed.isBlank()) {
                val recent = state.history
                var lastHistory by remember { mutableStateOf(recent) }
                if (recent.isNotEmpty()) SideEffect { lastHistory = recent }
                // Keep the outgoing row drawable while its height collapses.
                val displayed = recent.ifEmpty { lastHistory }
                val fraction by animateFloatAsState(if (recent.isEmpty()) 0f else 1f,
                    tween(240), label = "recent searches")
                val historyFocus = remember(displayed.size) { List(displayed.size) { FocusRequester() } }
                var historyIndex by remember(recent) { mutableIntStateOf(0) }
                val posterFocus = remember { List(14) { FocusRequester() } }
                val refresh = remember { FocusRequester() }
                var highlighted by remember { mutableIntStateOf(-1) }
                val fade = remember { Animatable(1f) }
                Column {
                    if (fraction > 0f && displayed.isNotEmpty()) {
                        SearchHistory(state, displayed, fraction, historyFocus,
                            if (recent.isEmpty()) null else suggested, input,
                            downTarget = { index ->
                                if (recommendations.isEmpty()) FocusRequester.Cancel
                                else posterFocus[minOf(index % 7, recommendations.lastIndex)]
                            }, onFocus = { historyIndex = it }) { name ->
                            last = ""
                            input.requestFocus()
                            state.submit(name)
                        }
                    }
                    val scope = rememberCoroutineScope()
                    if (recommendations.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().height(50.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            ShelfTitle("热门推荐", 27)
                            Box(Modifier.weight(1f).padding(horizontal = 24.dp),
                                contentAlignment = androidx.compose.ui.Alignment.CenterEnd) {
                                recommendations.getOrNull(highlighted)?.let { film -> FullSearchTitle(film) }
                            }
                            ChipButton("换一批", Modifier.focusRequester(refresh).focusProperties {
                                up = phoneButton
                                down = posterFocus[minOf(6, recommendations.lastIndex)]
                            }, icon = { RefreshIcon(it) }) {
                                last = ""
                                state.refreshRecommendations(catalog)
                                scope.launch {
                                    fade.snapTo(.4f)
                                    fade.animateTo(1f, tween(180))
                                }
                            }
                        }
                    }
                }
                recommendations.chunked(7).forEachIndexed { line, row ->
                    Row(Modifier.graphicsLayer { alpha = fade.value }, horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                        row.forEachIndexed { col, item ->
                            val target = if (recent.isEmpty() && line + col == 0)
                                Modifier.focusRequester(suggested) else Modifier
                            val index = line * 7 + col
                            val tile = target.focusRequester(posterFocus[index]).onFocusChanged {
                                if (it.isFocused) highlighted = index
                                else if (highlighted == index) highlighted = -1
                            }.focusProperties {
                                up = when {
                                    line > 0 -> posterFocus[col]
                                    index == minOf(6, recommendations.lastIndex) -> refresh
                                    recent.isNotEmpty() -> historyFocus[historyIndex.coerceAtMost(recent.lastIndex)]
                                    else -> input
                                }
                                if (col == row.lastIndex) right = refresh
                                if (index + 7 < recommendations.size) down = posterFocus[index + 7]
                            }
                            SearchCover(item, if (item.id == last) tile.focusRequester(initial) else tile, recommendation = true) {
                                last = item.id
                                if (active) state.record(typed)
                                open(item)
                            }
                        }
                    }
                }
            } else if (!active) {
                ShelfTitle("搜索结果", 27)
            } else {
                val failed = cards.isEmpty() && !result.loading &&
                    (result.error.isNotBlank() || (result.failures > 0 && result.sources.isEmpty()))
                // Track the focused slot separately from the last opened result used for restoration.
                var focusedSlot by remember { mutableIntStateOf(-1) }
                val focusedFilm = visible.getOrNull(focusedSlot)
                val placeholders = result.loading && visible.size < 14
                val entrance = rememberCoverEntrance(typed, placeholders)
                Box(Modifier.fillMaxWidth().height(50.dp)) {
                    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        ShelfTitle("搜索结果", 27)
                        if (result.error.isNotEmpty() && !failed) {
                            Label(result.error, 21, Muted, modifier = Modifier.padding(start = 20.dp).widthIn(max = 350.dp))
                        }
                        Box(Modifier.weight(1f).padding(start = 20.dp), contentAlignment = androidx.compose.ui.Alignment.CenterEnd) {
                            if (focusedFilm != null) FullSearchTitle(focusedFilm)
                        }
                    }
                    LoadingLine(result.loading, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).height(10.dp))
                }
                if (failed) LoadFailure("暂时无法获取搜索结果") {
                    Action("重新搜索") { input.requestFocus(); state.submit(typed) }
                }
                if (!failed && !result.loading && cards.isEmpty()) EmptyState("没有找到相关影片，试试其他关键词")
                repeat(if (placeholders) 2 else (visible.size + 6) / 7) { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                        repeat(7) cell@{ column ->
                            val slot = line * 7 + column
                            val item = visible.getOrNull(slot)
                            if (item == null) {
                                if (placeholders) CoverPlaceholder(slot, Modifier.width(190.dp), entrance)
                                return@cell
                            }
                            val focus = if (item.id == last) Modifier.focusRequester(initial) else Modifier
                            val target = focus.focusRequester(targets[slot])
                                .onFocusChanged {
                                    if (it.isFocused) focusedSlot = slot
                                    else if (focusedSlot == slot) focusedSlot = -1
                                }
                                .gridNavigation(currentPage * 14 + slot, cards.size, 7) { next ->
                                    if (next / 14 == currentPage) targets[next % 14].requestFocus()
                                    else {
                                        page = next / 14
                                        last = cards[next].id
                                        pending = last
                                    }
                                }
                            SearchCover(item, target.focusProperties {
                                if (line == 0) up = input
                                if (column == 0) left = input
                            }) {
                                last = item.id
                                if (active) state.record(typed)
                                open(item)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullSearchTitle(film: Film) {
    key(film.id, film.name) {
        Label(film.name, 21, bold = true, modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE))
    }
}

@Composable
private fun SearchCover(item: Film, modifier: Modifier, recommendation: Boolean = false, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Cover(item, focused, modifier.width(190.dp).onFocusChanged { focused = it.isFocused }
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = open), search = true, recommendation = recommendation)
}

@Composable
private fun ScanIcon(ink: Color) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        fun line(x: Int, y: Int, endX: Int, endY: Int) =
            drawLine(ink, Offset(x*u, y*u), Offset(endX*u, endY*u), 2*u, StrokeCap.Round)
        repeat(4) {
            rotate(90f * it) {
                line(3, 3, 8, 3)
                line(3, 3, 3, 8)
            }
        }
        line(5, 12, 19, 12)
    }
}
