package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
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
    val recommendations = remember(catalog) {
        catalog.rows.filterKeys { it != "继续观看" }.values.flatMap { it.take(3) }
            .distinctBy { it.id }.take(14)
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
    val clearButton = remember { FocusRequester() }
    val header = remember { FocusRequester() }
    val fieldTarget = Modifier.focusRequester(input).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else when (event.key) {
            Key.DirectionUp -> header.requestFocus()
            Key.DirectionRight -> { clearButton.requestFocus(); true }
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
            ChipButton("清空", Modifier.width(132.dp).focusRequester(clearButton)) {
                state.input.clearText()
                input.requestFocus()
            }
            ChipButton("手机输入", Modifier.width(180.dp).focusRequester(phoneButton)) {
                phone = !phone
                if (phone && remote.link.isBlank()) lanAddress()?.let { remote.start(it, search = true) }
                else if (!phone && remote.searchOnly) remote.stop()
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 76.dp).padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (phone) PhoneSearch(remote)
            else if (typed.isBlank()) {
                val recent = state.history.take(5)
                val historyFocus = remember { List(5) { FocusRequester() } }
                val posterFocus = remember { List(14) { FocusRequester() } }
                if (recent.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Label("最近搜索",21,Muted)
                        recent.forEachIndexed { index, name ->
                            val cell = if (index == 0) Modifier.focusRequester(suggested) else Modifier
                            ChipButton(name, cell.widthIn(max = 224.dp).focusRequester(historyFocus[index])
                                .focusProperties {
                                    up = input
                                    if (recommendations.isNotEmpty()) down = posterFocus[minOf(index, recommendations.lastIndex)]
                                }) {
                                last = ""
                                input.requestFocus()
                                state.submit(name)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        ChipButton("清空历史") { input.requestFocus(); state.clearHistory() }
                    }
                }
                Box(Modifier.height(50.dp),contentAlignment = androidx.compose.ui.Alignment.CenterStart) { ShelfTitle("热门推荐", 27) }
                recommendations.take(if (recent.isEmpty()) 14 else 7).chunked(7).forEachIndexed { line, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                        row.forEachIndexed { col, item ->
                            val target = if (recent.isEmpty() && line + col == 0)
                                Modifier.focusRequester(suggested) else Modifier
                            val index = line * 7 + col
                            val tile = target.focusRequester(posterFocus[index]).focusProperties {
                                if (line > 0) up = posterFocus[col]
                                else up = if (recent.isNotEmpty()) historyFocus[minOf(col, recent.lastIndex)] else input
                                if (recent.isEmpty() && index + 7 < recommendations.size) down = posterFocus[index + 7]
                            }
                            SearchCover(item, if (item.id == last) tile.focusRequester(initial) else tile) {
                                last = item.id
                                if (active) state.record(typed)
                                open(item)
                            }
                        }
                    }
                }
                if (recommendations.isEmpty()) EmptyState("暂无推荐")
            } else if (!active) {
                ShelfTitle("搜索结果", 27)
            } else {
                val failed = cards.isEmpty() && !result.loading &&
                    (result.error.isNotBlank() || (result.failures > 0 && result.sources.isEmpty()))
                Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    ShelfTitle("搜索结果", 27)
                    Spacer(Modifier.width(20.dp))
                    Label("${cards.size} 部",21,Muted)
                    Spacer(Modifier.weight(1f))
                    when {
                        result.loading -> Label("搜索中…",21,Mint)
                        result.error.isNotEmpty() && !failed -> Label(result.error,21,Muted)
                        cards.size > 14 -> Label("${currentPage * 14 + 1} – ${currentPage * 14 + visible.size} / ${cards.size}",20,Muted)
                    }
                }
                if (failed) LoadFailure("暂时无法获取搜索结果") {
                    Action("重新搜索") { input.requestFocus(); state.submit(typed) }
                }
                if (!failed && cards.isEmpty()) EmptyState(when {
                    result.loading -> "正在查找「${typed.take(20)}」…"
                    else -> "没有找到相关影片，试试其他关键词"
                })
                visible.chunked(7).forEachIndexed { line, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                        row.forEachIndexed { column, item ->
                            val focus = if (item.id == last) Modifier.focusRequester(initial) else Modifier
                            val slot = line * 7 + column
                            val target = focus.focusRequester(targets[slot])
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
private fun SearchCover(item: Film, modifier: Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Cover(item, focused, modifier.width(190.dp).onFocusChanged { focused = it.isFocused }
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = open), search = true)
}
