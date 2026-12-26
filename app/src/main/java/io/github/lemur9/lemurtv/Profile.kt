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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalDensity
import io.github.lemur9.lemurtv.data.libraryKey

@Composable
internal fun Profile(
    account: Account, startHistory: Boolean, favorites: List<Film>, history: List<Film>,
    navigate: (String) -> Unit, open: (Film) -> Unit, removePreview: (List<Film>) -> Unit
) {
    val sync = account.sync
    var recent by rememberSaveable { mutableStateOf(startHistory) }
    val items = if (recent) history else favorites
    val shelf = if (recent) sync?.history else sync?.favorites
    var editing by remember { mutableStateOf(false) }
    var checks by remember { mutableStateOf(emptySet<String>()) }
    var pending by remember { mutableStateOf(emptyList<Film>()) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val accountActions = remember { FocusRequester() }
    val manage = remember { FocusRequester() }
    val canManage = !editing && items.isNotEmpty() && (sync != null || !recent)
    val header = remember { FocusRequester() }
    val tab = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val selected = remember(checks, items) { items.filter { it.id in checks } }
    val progress = remember(history) { history.associateBy { it.libraryKey() } }
    val card = remember { FocusRequester() }
    val user = if (sync == null) "离线预览" else account.scope.substringAfter('|')
    val status = listOfNotNull(sync?.favorites?.status, sync?.history?.status)
    val state = when {
        sync == null -> "仅本机"
        "同步失败" in status -> "同步失败"
        status.any { "待同步" in it } -> "待同步"
        "等待同步" in status || "同步中" in status -> "同步中"
        else -> "已同步"
    }
    fun done() {
        checks = emptySet()
        editing = false
        last = null
    }
    BackHandler(editing) { done() }
    LaunchedEffect(Unit) { sync?.refresh() }
    LaunchedEffect(recent, editing) {
        val index = items.indexOfFirst { it.id == last }
        if (index >= 0 && !editing) {
            grid.scrollToItem(index)
            withFrameNanos { }
            if (grid.layoutInfo.visibleItemsInfo.none { it.key == last } || !card.requestFocus()) {
                tab.requestFocus()
            }
        } else {
            grid.scrollToItem(0)
            tab.requestFocus()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header({ tag ->
            val modifier = if (tag == "tab:我的") Modifier.focusRequester(header) else Modifier
            modifier.focusProperties { down = tab }
        }, "我的") {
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
                val actions = Modifier.focusProperties {
                    up = header
                    down = if (canManage) manage else tab
                }
                if (sync != null) Action("同步", actions.focusRequester(accountActions), compact = true, keycap = true) { sync.refresh() }
            }
            Row(Modifier.fillMaxWidth().height(102.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!editing) {
                    Action("我的收藏   ${favorites.size}", (if (!recent) Modifier.focusRequester(tab) else Modifier).focusProperties { up = header },
                        selected = !recent, compact = true) { last = null; recent = false }
                    Action("观看历史   ${history.size}", (if (recent) Modifier.focusRequester(tab) else Modifier).focusProperties {
                            up = header
                            right = if (canManage) manage else if (sync != null) accountActions else FocusRequester.Cancel
                        },
                        selected = recent, compact = true) { last = null; recent = true }
                    Spacer(Modifier.weight(1f))
                    if (canManage) {
                        Action("批量管理", Modifier.focusRequester(manage).focusProperties { up = if (sync != null) accountActions else header }, compact = true) { last = null; editing = true }
                    }
                } else {
                    Action("完成", Modifier.focusRequester(tab), compact = true) { done() }
                    val all = selected.size == items.size
                    Action(if (all) "取消全选" else "全选", compact = true) {
                        checks = if (all) emptySet() else items.map { it.id }.toSet()
                    }
                    Spacer(Modifier.weight(1f))
                    Label("已选 ${selected.size} 部", 21, Muted)
                    if (selected.isNotEmpty()) Action(if (recent) "删除记录" else "取消收藏") { pending = selected }
                }
            }
            if (items.isEmpty() && shelf?.status == "同步失败") {
                LoadFailure("暂时无法获取云端数据") {
                    Action("重新同步") { tab.requestFocus(); sync?.refresh() }
                }
            } else if (items.isEmpty()) EmptyState(when (shelf?.status) {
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
                        FilmCard(display, recent || row != null,
                            (if (film.id == last) Modifier.focusRequester(card) else Modifier)
                                .focusProperties { if (index < 5) up = tab }) {
                            if (editing) checks = if (film.id in checks) checks - film.id else checks + film.id
                            else { last = film.id; open(film) }
                        }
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
    if (pending.isNotEmpty()) {
        val accepted = remember { mutableStateOf(false) }
        val density = LocalDensity.current
        Dialog(onDismissRequest = { pending = emptyList() }) {
            CompositionLocalProvider(LocalDensity provides density) {
                val cancel = remember { FocusRequester() }
                Column(Modifier.width(650.dp).background(Night, RoundedCornerShape(24.dp)).padding(36.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    val action = if (recent) "删除观看记录" else "取消收藏"
                    Label("$action · ${pending.size} 部", 32, bold = true)
                    Label(pending.joinToString("、") { it.name }, 22, Muted)
                    if (sync != null) Label("将同步移除这些作品在所有来源的" + if (recent) "记录" else "收藏", 21, Muted)
                    Row {
                        Action("取消", Modifier.focusRequester(cancel)) { pending = emptyList() }
                        Action(action) {
                            if (!accepted.value) {
                                accepted.value = true
                                if (recent && sync != null) sync.removeHistory(pending)
                                else if (shelf != null) shelf.remove(pending) else removePreview(pending)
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
