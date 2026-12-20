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
fun LemurApp() {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("preview", 0) }
    var favorites by remember {
        mutableStateOf(preferences.getStringSet("favorites", emptySet()).orEmpty().map { it.toInt() }.toSet())
    }
    fun toggle(film: Film) {
        val id = film.tile
        favorites = if (id in favorites) favorites - id else favorites + id
        preferences.edit().putStringSet("favorites", favorites.map { it.toString() }.toSet()).apply()
    }
    var page by rememberSaveable { mutableStateOf("首页") }
    var detail by rememberSaveable { mutableStateOf<Int?>(null) }
    val holder = rememberSaveableStateHolder()
    BackHandler(detail != null || page != "首页") {
        if (detail != null) detail = null else page = "首页"
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val scale = minOf(constraints.maxWidth / 1600f, constraints.maxHeight / 900f)
        CompositionLocalProvider(LocalDensity provides Density(scale), LocalBringIntoViewSpec provides EdgeScroll) {
            WithPreviewArt {
                val film = films.find { it.tile == detail }
                if (film != null) {
                    Detail(film, film.tile in favorites, { toggle(film) }) { detail = null }
                } else holder.SaveableStateProvider(page) {
                    if (page == "首页") {
                        Home(favorites, ::toggle, { page = it }, { detail = it.tile })
                    } else {
                        Library(page, favorites, { detail = it.tile }) { page = "首页" }
                    }
                }
            }
        }
    }
}

@Composable
private fun Detail(film: Film, saved: Boolean, toggle: () -> Unit, back: () -> Unit) {
    val first = remember { FocusRequester() }
    Artwork(film, Modifier.fillMaxSize())
    Column(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Night, Color.Transparent)))
        .padding(80.dp), verticalArrangement = Arrangement.Center) {
        Label("影片详情    /    本地预览", 24, Mint)
        HeroText(film)
        Spacer(Modifier.height(30.dp))
        Label(listOf(film.watched, "示例影片，暂未接入播放服务").filter { it.isNotEmpty() }.joinToString("   |   "), 22)
        Spacer(Modifier.height(24.dp))
        Row {
            Action("返回", Modifier.focusRequester(first), onClick = back)
            Action(if (saved) "★  已收藏" else "☆  收藏", onClick = toggle)
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun Library(page: String, favorites: Set<Int>, open: (Film) -> Unit, back: () -> Unit) {
    val items = when (page) {
        "我的" -> films.filter { it.tile in favorites }
        "全部记录" -> history
        "电影" -> movies
        "剧集" -> shows
        else -> emptyList()
    }
    val first = remember { FocusRequester() }
    var last by rememberSaveable { mutableStateOf<Int?>(null) }
    val selected = items.firstOrNull { it.tile == last } ?: items.firstOrNull()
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
                        if (it.isFocused) last = film.tile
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
