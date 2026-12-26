package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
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
    val service: VideoSearch?, private val prefs: SharedPreferences,
    private val scope: CoroutineScope, val expired: () -> Unit
) {
    val input = TextFieldState()
    var query by mutableStateOf("")
    var results by mutableStateOf(Results(loading = false))
    var history by mutableStateOf(JSONArray(prefs.getString("recent", "[]")).let { array ->
        List(array.length()) { array.getString(it) }
    })
    private var job: Job? = null

    fun clearHistory() {
        history = emptyList()
        prefs.edit().remove("recent").apply()
    }

    fun reset() {
        job?.cancel()
        query = ""
        results = Results(loading = false)
    }

    fun submit(value: String) {
        val name = value.trim().take(100)
        if (name.isBlank()) return
        reset()
        input.setTextAndPlaceCursorAtEnd(name)
        query = name
        history = (listOf(name) + history).distinct().take(12)
        prefs.edit().putString("recent", JSONArray(history).toString()).apply()
        if (service == null) return
        results = Results()
        job = scope.launch {
            try {
                service.find(name).collect { results = it }
            } catch (_: Expired) {
                expired()
            }
        }
    }
}

private fun initialIndex(names: List<String>): Map<String, String> {
    if (Build.VERSION.SDK_INT < 29) return emptyMap()
    val latin = runCatching { android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII") }
        .getOrNull() ?: return emptyMap()
    return names.associateWith { name ->
        latin.transliterate(name).split(' ').mapNotNull { it.firstOrNull() }.joinToString("").uppercase()
    }
}

@Composable
internal fun SearchPage(state: SearchState, catalog: Catalog, open: (Film) -> Unit) {
    val initial = remember { FocusRequester() }
    var last by rememberSaveable { mutableStateOf("") }
    val typed = state.input.text.toString().trim()
    val active = typed.isNotEmpty() && typed == state.query
    val result = state.results
    val names = remember(state.history, catalog) { (state.history + catalog.all.map { it.name }).distinct() }
    val initials by produceState(emptyMap<String, String>(), names) {
        value = withContext(Dispatchers.Default) { initialIndex(names) }
    }
    val recommendations = remember(catalog) {
        catalog.rows.filterKeys { it != "继续观看" }.values.flatMap { it.take(2) }
            .distinctBy { it.id }.take(6)
    }
    val suggestions = names.filter { typed.isEmpty() || it.contains(typed, true) ||
        initials[it]?.contains(typed, true) == true }.take(7)
    var exact by rememberSaveable(typed) { mutableStateOf(false) }
    val allCards = remember(active, result, typed) {
        when {
            !active -> emptyList()
            catalog.preview -> catalog.all.filter { it.name.contains(typed, true) }
            else -> result.cards(typed)
        }
    }
    val cards = if (exact) allCards.filter { it.titleKey() == typed.normalTitle() } else allCards
    var page by rememberSaveable(typed, exact) { mutableIntStateOf(0) }
    val lastIndex = cards.indexOfFirst { it.id == last }
    val currentPage = if (lastIndex >= 0) lastIndex / 6 else page.coerceAtMost(((cards.size - 1) / 6).coerceAtLeast(0))
    val visible = cards.drop(currentPage * 6).take(6)
    val restore = visible.any { it.id == last } ||
        (typed.isEmpty() && recommendations.any { it.id == last })
    val targets = remember { List(6) { FocusRequester() } }
    val firstCard = targets.first()
    var pending by remember { mutableStateOf("") }
    LaunchedEffect(currentPage, pending, cards) {
        if (pending.isNotEmpty()) {
            val slot = visible.indexOfFirst { it.id == pending }
            if (slot >= 0) targets[slot].requestFocus()
            pending = ""
        }
    }
    val filter = remember { FocusRequester() }
    val suggested = remember { FocusRequester() }
    val input = remember { FocusRequester() }
    var phone by remember { mutableStateOf(false) }
    if (phone && state.service != null) {
        PhoneSearch(state.service, state.expired, { phone = false }) { name ->
            phone = false
            last = ""
            page = 0
            state.submit(name)
        }
    }
    val fieldTarget = Modifier.focusRequester(input).onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionRight || event.type != KeyEventType.KeyDown) false
        else when {
            !active -> if (typed.isEmpty() && state.history.isEmpty() && recommendations.isEmpty()) true else suggested.requestFocus()
            visible.isNotEmpty() -> firstCard.requestFocus()
            else -> filter.requestFocus()
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
    LaunchedEffect(active, cards.isNotEmpty()) {
        if (active && cards.isNotEmpty() && !restore) firstCard.requestFocus()
    }
    LaunchedEffect(typed) {
        if (!active && state.query.isNotEmpty()) state.reset()
    }
    Row(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(
        listOf(Color(0xff102027), Night), endX = 820f)).padding(horizontal = 80.dp, vertical = 46.dp),
        horizontalArrangement = Arrangement.spacedBy(60.dp)) {
        Column(Modifier.width(490.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Label("搜索", 36, bold = true)
                Spacer(Modifier.weight(1f))
                if (state.service != null) Action("手机输入", compact = true, keycap = true) { phone = true }
            }
            Field("输入片名", state.input, KeyboardType.Text,
                if (!restore) fieldTarget.focusRequester(initial) else fieldTarget)
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890".chunked(6).forEach { line ->
                Row {
                    line.forEach { letter ->
                        Action(letter.toString(), Modifier.width(80.dp), compact = true, keycap = true) {
                            state.input.setTextAndPlaceCursorAtEnd(typed + letter)
                        }
                    }
                }
            }
            Row(Modifier.width(480.dp)) {
                Action("清空", Modifier.weight(1f)) { state.input.clearText() }
                Action("退格", Modifier.weight(1f)) { state.input.setTextAndPlaceCursorAtEnd(typed.dropLast(1)) }
                Action("搜索", Modifier.weight(1.2f), selected = true) { page = 0; last = ""; state.submit(typed) }
            }

        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (typed.isBlank()) {
                val recent = state.history.take(6)
                val historyFocus = remember { List(6) { FocusRequester() } }
                val posterFocus = remember { List(6) { FocusRequester() } }
                if (recent.isNotEmpty()) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        ShelfTitle("最近搜索")
                        Spacer(Modifier.weight(1f))
                        Action("清空历史", compact = true) { input.requestFocus(); state.clearHistory() }
                    }
                    recent.chunked(3).forEachIndexed { line, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            row.forEachIndexed { col, name ->
                                val focus = if (line + col == 0) Modifier.focusRequester(suggested) else Modifier
                                val index = line * 3 + col
                                val cell = focus.width(272.dp).focusRequester(historyFocus[index]).focusProperties {
                                    if (index + 3 < recent.size) down = historyFocus[index + 3]
                                    else if (recommendations.isNotEmpty()) down = posterFocus[minOf(col, recommendations.lastIndex)]
                                    if (line > 0) up = historyFocus[col]
                                }
                                Action(name, cell, compact = true, keycap = true) {
                                    last = ""
                                    state.submit(name)
                                }
                            }
                        }
                    }
                }
                ShelfTitle("热门推荐")
                recommendations.chunked(3).forEachIndexed { line, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        row.forEachIndexed { col, item ->
                            val target = if (recent.isEmpty() && line + col == 0)
                                Modifier.focusRequester(suggested) else Modifier
                            val index = line * 3 + col
                            val tile = target.focusRequester(posterFocus[index]).focusProperties {
                                if (line > 0) up = posterFocus[col]
                                else if (recent.isNotEmpty()) up = historyFocus[if (col + 3 < recent.size) col + 3 else minOf(col, recent.lastIndex)]
                                if (index + 3 < recommendations.size) down = posterFocus[index + 3]
                            }
                            FilmCard(item, false, if (item.id == last) tile.focusRequester(initial) else tile) {
                                last = item.id
                                open(item)
                            }
                        }
                    }
                }
                if (recommendations.isEmpty()) EmptyState("暂无推荐")
            } else if (!active) {
                ShelfTitle("片名匹配")
                suggestions.forEachIndexed { index, name ->
                    val focus = if (index == 0) Modifier.focusRequester(suggested) else Modifier
                    Action(name, focus.widthIn(max = 820.dp), compact = true) { state.submit(name) }
                }
                if (typed.isNotBlank()) Action("搜索 “${typed.take(24)}”", if (suggestions.isEmpty()) Modifier.focusRequester(suggested) else Modifier) { state.submit(typed) }
                else if (state.history.isNotEmpty()) Action("清空历史") { state.clearHistory() }
            } else {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    ShelfTitle("搜索结果   ·   ${cards.size} 部")
                    Spacer(Modifier.weight(1f))
                    Action(if (exact) "显示全部" else "精确匹配", Modifier.focusRequester(filter).focusProperties {
                        left = input
                        if (visible.isNotEmpty()) down = firstCard
                    }, compact = true, selected = exact) {
                        last = ""
                        exact = !exact
                    }
                }
                val failed = cards.isEmpty() && !result.loading &&
                    (result.error.isNotBlank() || (result.failures > 0 && allCards.isEmpty()))
                if (failed) LoadFailure("暂时无法获取搜索结果") {
                    Action("重新搜索") { filter.requestFocus(); state.submit(typed) }
                } else Label(when {
                    result.loading -> "正在搜索   ${result.done} / ${result.total} 个来源"
                    result.error.isNotEmpty() -> result.error
                    catalog.preview -> "离线片单"
                    result.failures > 0 -> "${result.failures} 个来源未响应，已展示其余结果"
                    else -> "共 ${result.sources.size} 个来源"
                }, 22, Mint)
                if (!failed && cards.isEmpty()) EmptyState(when {
                    result.loading -> "正在查找「${typed.take(20)}」…"
                    else -> "没有找到相关影片，试试其他关键词"
                })
                visible.chunked(3).forEachIndexed { line, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        row.forEachIndexed { column, item ->
                            val focus = if (item.id == last) Modifier.focusRequester(initial) else Modifier
                            val slot = line * 3 + column
                            val target = focus.focusRequester(targets[slot])
                                .gridNavigation(currentPage * 6 + slot, cards.size, 3) { next ->
                                    if (next / 6 == currentPage) targets[next % 6].requestFocus()
                                    else {
                                        page = next / 6
                                        last = cards[next].id
                                        pending = last
                                    }
                                }
                            FilmCard(item, false, target.focusProperties {
                                if (item in visible.take(3)) up = filter
                                if (column == 0) left = input
                            }) {
                                last = item.id
                                open(item)
                            }
                        }
                    }
                }
                if (cards.size > 6) Label("${currentPage * 6 + 1} – ${currentPage * 6 + visible.size} / ${cards.size}", 20, Muted)
            }
        }
    }
}
