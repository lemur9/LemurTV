package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import io.github.lemur9.lemurtv.data.Tmdb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal val tabs = listOf("首页", "电影", "剧集", "动漫", "综艺", "我的", "搜索", "设置")

@Composable
internal fun Header(target: (String) -> Modifier, active: String = "首页", navigate: (String) -> Unit) {
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val format = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT)
        while (true) {
            clock = format.format(Date())
            delay(60000 - System.currentTimeMillis() % 60000)
        }
    }
    val updateReady = (androidx.activity.compose.LocalActivity.current as? MainActivity)?.updates?.canInstall == true
    Row(Modifier.fillMaxWidth().padding(horizontal = 80.dp).height(122.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.lemur), null, Modifier.width(65.dp))
        Spacer(Modifier.width(10.dp))
        Label("Lemur", 36, bold = true)
        Label("TV", 36, Mint, true)
        Spacer(Modifier.width(52.dp))
        tabs.forEach { tab ->
            if (tab == "搜索") {
                Spacer(Modifier.weight(1f))
                if (updateReady) Label("更新已就绪", 19, Mint, modifier = Modifier.padding(end = 14.dp))
            }
            Box(contentAlignment = Alignment.BottomCenter) {
                Action(tab, target("tab:$tab").focusProperties {
                    up = FocusRequester.Cancel
                    if (tab == tabs.first()) left = FocusRequester.Cancel
                    if (tab == tabs.last()) right = FocusRequester.Cancel
                }, compact = true) { navigate(tab) }
                if (tab == active) Box(Modifier.size(32.dp, 4.dp).background(Mint, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            }
        }
        Spacer(Modifier.width(18.dp))
        Box(Modifier.size(1.dp, 24.dp).background(Color.White.copy(.2f)))
        Spacer(Modifier.width(24.dp))
        Label(clock, 24, Muted)
    }
}

@Composable
internal fun HeroText(film: Film, detail: Boolean = false) {
    // Keep the carousel's text and controls aligned across title font sizes.
    Box(
        modifier = Modifier.height(if (detail) 108.dp else 116.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            film.name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 940.dp), color = Color.White, fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold, fontSize = (if (film.name.length > 12) 48 else if (film.name.length > 8) 62 else 80).sp,
            lineHeight = 104.sp, letterSpacing = if (film.name.length > 12) 1.sp else 2.sp
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (film.rating.isNotBlank()) Label("★ ${film.rating}", 23, Color(0xffffdc87), true)
        Label(film.info, 23, Color(0xffdae4ea))

    }
    Spacer(Modifier.height(19.dp))
    Text(film.intro.replace('\n', ' '), color = Color(0xffc5d2d8), fontSize = 23.sp, lineHeight = 34.sp,
        modifier = Modifier.width(915.dp).height(if (detail) 68.dp else 34.dp),
        maxLines = if (detail) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
internal fun Home(
    catalog: Catalog, returnTab: String?, onTabRestored: () -> Unit, retry: () -> Unit, saved: (Film) -> Boolean, toggle: (Film) -> Unit, navigate: (String) -> Unit, open: (Film) -> Unit
) {
    var feature by rememberSaveable { mutableIntStateOf(0) }
    val featured = catalog.featured.ifEmpty { catalog.all.take(1) }
    if (featured.isEmpty()) {
        val settings = remember { FocusRequester() }
        Column {
            Header({ Modifier }) { navigate(it) }
            Column(Modifier.padding(80.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Label("暂无影片", 36, bold = true)
                Row {
                    Action("设置片单", Modifier.focusRequester(settings)) { navigate("设置") }
                    Action("搜索影片") { navigate("搜索") }
                    Action("重新加载", onClick = retry)
                }
            }
        }
        LaunchedEffect(Unit) { settings.requestFocus() }
        return
    }
    val film = featured[feature.coerceIn(featured.indices)]
    var last by rememberSaveable { mutableStateOf("landing") }
    val initial = remember { FocusRequester() }
    val banner = if (catalog.missing.none { catalog.rows[it].isNullOrEmpty() }) "" else "部分栏目暂不可用"
    val resume = remember { FocusRequester() }
    val landing = remember { FocusRequester() }
    val returning = remember { FocusRequester() }
    val homeTab = remember { FocusRequester() }
    val numbers = remember(featured.size) { List(featured.size) { FocusRequester() } }
    val shelves = catalog.visible.entries.toList()
    val cards = shelves.map { shelf ->
        key(shelf.key) {
            shelf.value.map { item -> key(item.id) { remember { FocusRequester() } } }
        }
    }
    val hasHistory = "继续观看" in catalog.visible
    var waitingForHistory by remember { mutableStateOf(returnTab == null && !hasHistory && last == "landing") }
    LaunchedEffect(hasHistory) {
        if (hasHistory && waitingForHistory) {
            waitingForHistory = false
            if (last == "resume") landing.requestFocus()
        }
    }
    fun land() {
        if (!hasHistory || !landing.requestFocus()) resume.requestFocus()
    }
    val owner = LocalContext.current as androidx.lifecycle.LifecycleOwner
    LaunchedEffect(featured.map { it.id }, last) {
        if (featured.size < 2 || last == "resume" || last == "save" || last.startsWith("feature:")) return@LaunchedEffect
        while (true) {
            delay(6000)
            if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                feature = (feature + 1) % featured.size
            }
        }
    }
    val scroll = rememberScrollState()
    androidx.activity.compose.BackHandler(!last.startsWith("tab:")) { homeTab.requestFocus() }
    fun target(key: String): Modifier {
        val requester = if (last == key) Modifier.focusRequester(initial) else Modifier
        return requester.onFocusChanged { if (it.isFocused) last = key }
    }
    var expanded by remember { mutableStateOf(last.startsWith("row")) }
    val available = catalog.visible.entries.flatMap { (title, items) -> items.map { "row:$title:${it.id}" } }
    LaunchedEffect(Unit) {
        if (returnTab != null) {
            returning.requestFocus()
            onTabRestored()
        } else if (last == "featured" || last.startsWith("tab:")) {
            resume.requestFocus()
        } else if (last == "landing" || (last.startsWith("row:") && last !in available) ||
            last == "records" ||
            (last.startsWith("feature:") && last.substringAfter(":").toInt() !in featured.indices)) {
            land()
        } else if (!initial.requestFocus()) resume.requestFocus()
        withFrameNanos { }
        android.util.Log.i("LemurHome","home frame")
        expanded = true
    }
    LaunchedEffect(available) {
        if (last.startsWith("row:") && last !in available) land()
    }
    LaunchedEffect(last) {
        if (!last.startsWith("row") || last.startsWith("row:${catalog.visible.keys.firstOrNull()}:")) scroll.animateScrollTo(0)
    }
    val artwork by key(film, Tmdb.artworkReady) {
        produceState<Pair<String?, String?>?>(if (Tmdb.artworkReady) null else film.poster to null) {
            if (Tmdb.artworkReady) {
                val images = withTimeoutOrNull(3000) { metadata { Tmdb.featuredArt(film) } }
                value = (images?.first ?: film.poster) to images?.second
            }
        }
    }
    if (featured.size > 1 && last != "resume" && last != "save" && !last.startsWith("feature:")) {
        val next = featured[(feature + 1) % featured.size]
        key(next, Tmdb.artworkReady) {
            val upcoming by produceState<Pair<String?, String?>?>(null) {
                delay(1600)
                if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    val images = if (Tmdb.artworkReady) withTimeoutOrNull(3000) {
                        metadata { Tmdb.featuredArt(next) }
                    } else null
                    value = (images?.first ?: next.poster) to images?.second
                }
            }
            upcoming?.let { PreloadArtwork(it.first, it.second) }
        }
    }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent {
        waitingForHistory = false
        false
    }.verticalScroll(scroll)) {
        artwork?.first?.let { Poster(it, Modifier.fillMaxWidth().height(900.dp), wide = true, backdrop = artwork?.second) }
        Column(Modifier.fillMaxWidth().padding(bottom = 70.dp)) {
            Box(Modifier.fillMaxWidth().height(540.dp)) {
                Column {
                    Header({ tag ->
                        val tab = when (tag) {
                            "tab:首页" -> Modifier.focusRequester(homeTab)
                            "tab:$returnTab" -> Modifier.focusRequester(returning)
                            else -> Modifier
                        }
                        target(tag).then(tab).focusProperties { down = resume }
                    }) { if (it == "首页") resume.requestFocus() else {
                        last = "featured"
                        navigate(it)
                    } }
                    Column(Modifier.padding(start = 80.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Label(if (catalog.featured.isEmpty()) "上次观看" else "今日精选", 22, Mint, true)
                            Spacer(Modifier.width(20.dp))
                            repeat(featured.size) { index ->
                                Action("0${index + 1}", target("feature:$index").focusRequester(numbers[index]).focusProperties {
                                    up = homeTab
                                    down = resume
                                    if (index == 0) left = FocusRequester.Cancel
                                    if (index == featured.lastIndex) right = FocusRequester.Cancel
                                }, true, index == feature.coerceIn(featured.indices)) {
                                    feature = index
                                }
                            }
                        }
                        HeroText(film.copy(intro = if (film.positionMs > 0) film.watched else film.intro))
                        if (film.progress > 0) Box(Modifier.width(400.dp).padding(top = 14.dp).height(4.dp)
                            .background(Color.White.copy(.18f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(film.progress).background(Mint))
                        }
                        Spacer(Modifier.height(if (film.progress > 0) 16.dp else 34.dp))
                        Row(Modifier.offset(x = (-7).dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Action("▶  ${film.action}", target("resume").focusRequester(resume).focusProperties {
                                up = numbers.first()
                                left = FocusRequester.Cancel
                                down = cards.firstOrNull()?.firstOrNull() ?: FocusRequester.Cancel
                            }) { open(film) }
                            Action(if (saved(film)) "★  已收藏" else "☆  收藏", target("save").focusProperties {
                                up = numbers.first()
                                right = FocusRequester.Cancel
                                down = cards.firstOrNull()?.firstOrNull() ?: FocusRequester.Cancel
                            }) { toggle(film) }
                        }
                    }
                }
            }
            shelves.take(if (expanded) Int.MAX_VALUE else 1).forEachIndexed { row, (title, items) ->
                key(title) {
                    Column(Modifier.padding(horizontal = 80.dp)) {
                        Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
                            ShelfTitle(title)
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                            items.forEachIndexed { index, item ->
                                key(item.id) {
                                    val card = target("row:$title:${item.id}")
                                    val first = title == "继续观看" && index == 0
                                    val slot = card.focusRequester(cards[row][index])
                                        .then(if (first) Modifier.focusRequester(landing) else Modifier)
                                        .focusProperties {
                                            if (index == 0) left = FocusRequester.Cancel
                                            if (index == items.lastIndex) right = FocusRequester.Cancel
                                            up = cards.getOrNull(row - 1)?.let { it[minOf(index, it.lastIndex)] } ?: resume
                                            if (expanded && row < cards.lastIndex) {
                                                val next = cards[row + 1]
                                                down = next[minOf(index, next.lastIndex)]
                                            } else if (banner.isEmpty()) down = FocusRequester.Cancel
                                        }
                                    FilmCard(item, title == "继续观看", slot) { open(item) }
                                }
                            }
                        }
                        Spacer(Modifier.height(44.dp))
                    }
                }
            }
            if (banner.isNotEmpty()) FailureNotice(banner, Modifier.padding(horizontal = 80.dp)) {
                Action("重新加载", compact = true) { retry() }
            }
        }
    }
}
