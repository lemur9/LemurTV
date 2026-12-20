package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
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
    fun toggle(film: Film) {
        favorites = if (film.id in favorites) favorites - film.id else favorites + film.id
        prefs.edit().putStringSet(bucket, favorites).apply()
    }
    var page by rememberSaveable { mutableStateOf("首页") }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = rememberSaveableStateHolder()
    BackHandler(detail != null || page != "首页") {
        if (detail != null) detail = null else page = "首页"
    }
    val film = catalog.all.find { it.id == detail }
    if (film != null) {
        Detail(film, film.id in favorites, { toggle(film) }) { detail = null }
    } else holder.SaveableStateProvider(page) {
        when (page) {
            "首页" -> Home(catalog, favorites, ::toggle, { page = it }, { detail = it.id })
            "设置" -> ConnectionSettings(account, catalog) { page = "首页" }
            else -> Library(catalog, page, favorites, { detail = it.id }) { page = "首页" }
        }
    }
}

@Composable
private fun ConnectionSettings(account: Account, catalog: Catalog, back: () -> Unit) {
    val first = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(90.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Label("设置", 50, bold = true)
        Label(if (catalog.preview) "离线预览" else account.address, 28, Mint)
        if (catalog.missing.isNotEmpty()) Label("加载失败：${catalog.missing.joinToString()}", 24)
        if (account.error.isNotEmpty()) Label(account.error, 24)
        if (!catalog.preview) Action("刷新首页") { account.retry() }
        Action(if (catalog.preview) "连接服务" else "退出本机登录") { account.signOut() }
        Action("返回首页", Modifier.focusRequester(first), onClick = back)
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun Detail(film: Film, saved: Boolean, toggle: () -> Unit, back: () -> Unit) {
    val first = remember { FocusRequester() }
    Artwork(film, Modifier.fillMaxSize())
    Column(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Night, Color.Transparent)))
        .padding(80.dp), verticalArrangement = Arrangement.Center) {
        Label("影片详情", 24, Mint)
        HeroText(film)
        Spacer(Modifier.height(30.dp))
        Label(listOf(film.watched, "暂未接入播放服务").filter { it.isNotEmpty() }.joinToString("   |   "), 22)
        Spacer(Modifier.height(24.dp))
        Row {
            Action("返回", Modifier.focusRequester(first), onClick = back)
            Action(if (saved) "★  已收藏" else "☆  收藏", onClick = toggle)
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun Library(catalog: Catalog, page: String, favorites: Set<String>, open: (Film) -> Unit, back: () -> Unit) {
    val items = when (page) {
        "我的" -> catalog.all.filter { it.id in favorites }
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
