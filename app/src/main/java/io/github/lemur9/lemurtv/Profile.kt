package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalDensity
import io.github.lemur9.lemurtv.data.libraryKey

@Composable
internal fun BoxScope.Profile(
    account: Account, sync: io.github.lemur9.lemurtv.data.HistorySync, startHistory: Boolean, favorites: List<Film>, history: List<Film>,
    navigate: (String) -> Unit, open: (Film) -> Unit,
    actions: RecentActions, historyBatch: HistoryBatch?, favoritesBatch: HistoryBatch?, undo: (Boolean) -> Unit
) {
    var recent by rememberSaveable { mutableStateOf(startHistory) }
    val items = if (recent) history else favorites
    val shelf = if (recent) sync.history else sync.favorites
    var editing by remember { mutableStateOf(false) }
    var checks by remember { mutableStateOf(emptySet<String>()) }
    var pending by remember { mutableStateOf(emptyList<Film>()) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val accountActions = remember { FocusRequester() }
    val manage = remember { FocusRequester() }
    val canManage = !editing && items.isNotEmpty()
    val header = remember { FocusRequester() }
    val tab = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val selected = remember(checks, items) { items.filter { it.id in checks } }
    val progress = remember(history) { history.associateBy { it.libraryKey() } }
    val card = remember { FocusRequester() }
    val user = account.displayName
    val status = listOfNotNull(sync.favorites.status, sync.history.status)
    val state = when {
        "同步失败" in status -> "同步失败"
        status.any { "待同步" in it } -> "待同步"
        "等待同步" in status || "同步中" in status -> "同步中"
        else -> "已同步"
    }
    val retry = state == "同步失败" || state == "待同步"
    val above = if (retry && !editing) accountActions else header
    var retryFocused by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        if (!retry && retryFocused) {
            retryFocused = false
            tab.requestFocus()
        }
    }
    fun done() {
        checks = emptySet()
        editing = false
        last = null
    }
    BackHandler(editing) { done() }
    val single = !editing
    val batch = if (recent) historyBatch else favoritesBatch
    BackHandler(single && batch != null) { undo(recent) }
    var refill by remember { mutableStateOf<String?>(null) }
    val replacement = remember { FocusRequester() }
    LaunchedEffect(refill) {
        val id = refill ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.id == id }
        if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == id }) {
            grid.scrollToItem(index)
        }
        withFrameNanos { }
        if (grid.layoutInfo.visibleItemsInfo.none { it.key == id } || !replacement.requestFocus())
            tab.requestFocus()
        refill = null
    }
    LaunchedEffect(Unit) { sync.refresh() }
    LaunchedEffect(recent, editing) {
        val index = items.indexOfFirst { it.id == last }
        if (index >= 0 && !editing) {
            grid.scrollToItem(index)
            withFrameNanos { }
            if (grid.layoutInfo.visibleItemsInfo.none { it.key == last } || !card.requestFocus()) {
                tab.requestFocus()
            }
        } else {
            tab.requestFocus()
            grid.scrollToItem(0)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header({ tag ->
            val modifier = if (tag == "tab:我的") Modifier.focusRequester(header) else Modifier
            modifier.focusProperties { down = tab }
        }, "我的") {
            last = null
            if (it == "我的") tab.requestFocus() else navigate(it)
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 80.dp)) {
            Row(Modifier.fillMaxWidth().height(112.dp).background(Brush.horizontalGradient(
                listOf(Color(0xff11312f), Color(0xff111e29))), RoundedCornerShape(24.dp))
                .padding(horizontal = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(68.dp).background(Mint, RoundedCornerShape(34.dp)), Alignment.Center) {
                    Label(user.take(1).uppercase(), 32, Night, true)
                }
                Spacer(Modifier.width(22.dp))
                Label(user, 31, bold = true, modifier = Modifier.widthIn(max = 540.dp))
                Spacer(Modifier.width(22.dp))
                Label(state, 20, if (state == "已同步") Mint else Muted)
                Spacer(Modifier.weight(1f))
                if (retry && !editing) {
                    Action("重新同步", Modifier.focusRequester(accountActions).onFocusChanged { retryFocused = it.isFocused }.focusProperties {
                        up = header
                        down = if (canManage) manage else tab
                    }, compact = true, keycap = true) {
                        tab.requestFocus()
                        sync.refresh()
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(102.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!editing) {
                    Action("我的收藏   ${favorites.size}", (if (!recent) Modifier.focusRequester(tab) else Modifier).focusProperties { up = above },
                        selected = !recent, compact = true) { last = null; recent = false }
                    Action("观看历史   ${history.size}", (if (recent) Modifier.focusRequester(tab) else Modifier).focusProperties {
                            up = above
                            right = if (canManage) manage else if (retry) accountActions else FocusRequester.Cancel
                        },
                        selected = recent, compact = true) { last = null; recent = true }
                    Spacer(Modifier.weight(1f))
                    if (canManage) {
                        Action("批量管理", Modifier.focusRequester(manage).focusProperties { up = above }, compact = true) { last = null; editing = true }
                    }
                } else {
                    Action("完成", Modifier.focusRequester(tab), compact = true) { done() }
                    val all = selected.size == items.size
                    Action(if (all) "取消全选" else "全选", compact = true) {
                        checks = if (all) emptySet() else items.map { it.id }.toSet()
                    }
                    Spacer(Modifier.weight(1f))
                    Label("已选 ${selected.size} 部", 21, if (selected.isEmpty()) Muted else Mint)
                    Spacer(Modifier.width(14.dp))
                    if (selected.isNotEmpty()) Action(if (recent) "删除记录" else "取消收藏", compact = true, keycap = true) { pending = selected }
                }
            }
            if (items.isEmpty() && shelf.status == "同步失败") {
                EmptyState("暂时无法获取云端数据")
            } else if (items.isEmpty()) EmptyState(when (shelf.status) {
                "同步中" -> "正在同步…"
                else -> if (recent) "暂无观看记录" else "暂无收藏"
            })
            LazyVerticalGrid(GridCells.Fixed(5), state = grid, modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(28.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 36.dp)) {
                itemsIndexed(items, key = { _, item -> item.id }) { index, film ->
                    val row = progress[film.libraryKey()]
                    val display = if (recent || row == null) film else film.copy(
                        watched = row.watched, progress = row.progress, resultHint = "")
                    Box {
                        val click = {
                            if (editing) checks = if (film.id in checks) checks - film.id else checks + film.id
                            else { last = film.id; open(film) }
                        }
                        var focused by remember { mutableStateOf(false) }
                        val options = profileOptions(recent)
                        val control = if (single) rememberRecentControl(film.id, focused, options) else null
                        val navigation = (if (film.id == last) Modifier.focusRequester(card) else Modifier)
                            .focusProperties { if (index < 5) up = tab }
                        val target = if (control == null) navigation else navigation
                            .then(if (film.id == refill) Modifier.focusRequester(replacement) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .onPreviewKeyEvent { event ->
                                control.handle(event, options, click) {
                                    refill = (items.getOrNull(index + 1) ?: items.getOrNull(index - 1))?.id
                                    if (refill == null) tab.requestFocus()
                                    if (recent) actions.remove(film) else actions.unfavorite(film)
                                }
                            }
                        FilmCard(display, recent || row != null, target,
                            overlay = if (control?.menu == true) {
                                { RecentMenu(options, control.second) }
                            } else null, open = click)
                        if (editing) {
                            val checked = film.id in checks
                            Box(Modifier.align(Alignment.TopEnd).padding(12.dp).size(32.dp)
                                .background(if (checked) Mint else Night, RoundedCornerShape(16.dp))
                                .border(2.dp, Color.White, RoundedCornerShape(16.dp)), Alignment.Center) {
                                if (checked) Label("✓", 20, Night, true)
                            }
                        }
                    }
                }
            }
        }
    }
    if (single && batch != null) HistoryUndo(batch)
    if (pending.isNotEmpty()) {
        val accepted = remember { mutableStateOf(false) }
        val density = LocalDensity.current
        Dialog(onDismissRequest = { pending = emptyList() }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            CompositionLocalProvider(LocalDensity provides density) {
                val cancel = remember { FocusRequester() }
                val action = if (recent) "删除记录" else "取消收藏"
                val title = if (recent) "删除观看记录" else "取消收藏"
                Column(Modifier.width(640.dp).background(Color(0xff101b24), RoundedCornerShape(24.dp)).padding(34.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Label(title, 30, bold = true)
                        Spacer(Modifier.weight(1f))
                        Label("${pending.size} 部", 21, Mint, true)
                    }
                    Spacer(Modifier.height(20.dp))
                    val names = pending.take(2).joinToString("、") { "《${it.name}》" }
                    Label(names + if (pending.size > 2) " 等" else "", 23, Color(0xffd8e3e8))
                    Spacer(Modifier.height(10.dp))
                    Label(if (recent) "所有来源的观看进度将从云端一并删除" else "所有来源的收藏将从云端一并移除", 20, Muted)
                    Spacer(Modifier.height(24.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("返回", Modifier.weight(1f).focusRequester(cancel)) { pending = emptyList() }
                        Action(action, Modifier.weight(1f)) {
                            if (!accepted.value) {
                                accepted.value = true
                                if (recent) sync.removeHistory(pending)
                                else shelf.remove(pending)
                                pending = emptyList()
                                done()
                            }
                        }
                    }
                }
                LaunchedEffect(Unit) { cancel.requestFocus() }
            }
        }
    }
}
