package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import io.github.lemur9.lemurtv.data.titleKey
import io.github.lemur9.lemurtv.data.year
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun LemurApp(account: Account) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val scale = minOf(constraints.maxWidth / 1600f, constraints.maxHeight / 900f)
        CompositionLocalProvider(LocalDensity provides Density(scale), LocalBringIntoViewSpec provides EdgeScroll) {
            val catalog = account.catalog
            if (catalog == null || account.busy) {
                Login(account)
            } else key(account.scope) {
                if (catalog.preview) WithPreviewArt { Browse(account, catalog) }
                else PosterProvider { Browse(account, catalog) }
            }
        }
    }
}

@Composable
private fun Browse(account: Account, catalog: Catalog) {
    val prefs = LocalContext.current.getSharedPreferences(if (catalog.preview) "preview" else "library", 0)
    val bucket = if (catalog.preview) "favorites" else account.scope
    var favorites by remember {
        val saved = prefs.getStringSet(bucket, emptySet()).orEmpty()
        mutableStateOf(saved.map {
            if (catalog.preview && !it.startsWith("preview:")) "preview:$it" else it
        }.toSet())
    }
    val scope = rememberCoroutineScope()
    val local = LocalContext.current.getSharedPreferences("browse-" + android.util.Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(bucket.toByteArray()), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE
    ), 0)
    val search = remember { SearchState(account.searchService(), local, scope, account::sessionExpired) }
    val library = remember(favorites, catalog) {
        (catalog.all.filter { it.id in favorites } + savedCards(local, favorites)).distinctBy { it.id }
    }
    fun toggle(film: Film) {
        favorites = if (film.id in favorites) favorites - film.id else favorites + film.id
        if (!catalog.preview) saveCard(local, film, film.id in favorites)
        prefs.edit().putStringSet(bucket, favorites).apply()
    }
    var page by rememberSaveable { mutableStateOf("首页") }
    var film by remember { mutableStateOf<Film?>(null) }
    val holder = rememberSaveableStateHolder()
    fun back() {
        if (film != null) film = null
        else {
            if (page == "搜索") {
                search.reset()
                search.input.edit { replace(0, length, "") }
                holder.removeState("搜索")
            }
            page = "首页"
        }
    }
    BackHandler(film != null || page != "首页", ::back)
    val owner = LocalContext.current as androidx.lifecycle.LifecycleOwner
    LaunchedEffect(film == null, account.sync) {
        val history = account.sync ?: return@LaunchedEffect
        if (film == null) while (true) {
            kotlinx.coroutines.delay(30000)
            if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) history.refresh()
        }
    }
    val target = film
    if (target != null) {
        val record = catalog.rows["继续观看"].orEmpty().find {
            it.id == target.id || (it.titleKey() == target.titleKey() &&
                it.year().isNotEmpty() && it.year() == target.year())
        }
        Detail(target, record, account.sync, search, local, target.id in favorites, { toggle(target) },
            account::sessionExpired, ::back)
    } else holder.SaveableStateProvider(page) {
        when (page) {
            "首页" -> Home(catalog, favorites, ::toggle, { page = it }, { film = it })
            "搜索" -> SearchPage(search, catalog, { film = it }, ::back)
            "设置" -> ConnectionSettings(account, catalog, ::back)
            else -> Library(catalog, page, library, { film = it }, ::back)
        }
    }
}

@Composable
private fun ConnectionSettings(account: Account, catalog: Catalog, back: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    if (editing) { ServiceSettings { editing = false }; return }
    val first = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(90.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Label("设置", 50, bold = true)
        Label(if (catalog.preview) "离线预览" else account.address, 28, Mint)
        if (catalog.missing.isNotEmpty()) Label("加载失败：${catalog.missing.joinToString()}", 24)
        if (account.error.isNotEmpty()) Label(account.error, 24)
        Action("数据源与弹幕设置") { editing = true }
        if (!catalog.preview) Action("刷新首页") { account.retry() }
        Action(if (catalog.preview) "连接服务" else "退出本机登录") { account.signOut() }
        Action("返回首页", Modifier.focusRequester(first), onClick = back)
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun Library(catalog: Catalog, page: String, library: List<Film>, open: (Film) -> Unit, back: () -> Unit) {
    val items = when (page) {
        "我的" -> library
        "全部记录" -> catalog.rows["继续观看"].orEmpty()
        "电影" -> catalog.rows["热门电影"].orEmpty()
        else -> catalog.rows["热门$page"].orEmpty()
    }
    val first = remember { FocusRequester() }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = items.firstOrNull { it.id == last } ?: items.firstOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(80.dp),
        verticalArrangement = Arrangement.spacedBy(36.dp)) {
        Label(if (page == "我的") "我的收藏" else page, 44, bold = true)
        if (items.isEmpty()) {
            EmptyState(if (page == "我的") "暂无收藏，可在首页或详情页按收藏添加" else "此栏目尚未接入内容")
        }
        items.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                row.forEach { film ->
                    val focus = if (film == selected) Modifier.focusRequester(first) else Modifier
                    FilmCard(film, page == "全部记录", focus.onFocusChanged {
                        if (it.isFocused) last = film.id
                    }) { open(film) }
                }
            }
        }
        Action("返回首页", if (items.isEmpty()) Modifier.focusRequester(first) else Modifier, onClick = back)
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

// Keep the full hero visible until focus crosses the viewport edge.
@OptIn(ExperimentalFoundationApi::class)
private object EdgeScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val inset = containerSize * .045f
        return when {
            offset < 0 -> offset - inset
            offset + size > containerSize - inset -> offset + size - containerSize + inset
            else -> 0f
        }
    }
}
