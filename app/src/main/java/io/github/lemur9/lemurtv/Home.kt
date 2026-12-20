package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import java.util.Date
import kotlinx.coroutines.delay

internal val tabs = listOf("首页", "电影", "剧集", "动漫", "综艺", "我的", "搜索", "设置")

@Composable
internal fun Header(target: (String) -> Modifier, navigate: (String) -> Unit) {
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val format = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT)
        while (true) {
            clock = format.format(Date())
            delay(60000 - System.currentTimeMillis() % 60000)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 76.dp).height(122.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.lemur), null, Modifier.width(65.dp))
        Spacer(Modifier.width(10.dp))
        Label("Lemur", 36, bold = true)
        Label("TV", 36, Mint, true)
        Spacer(Modifier.width(52.dp))
        tabs.forEach { tab ->
            if (tab == "搜索") {
                Spacer(Modifier.weight(1f))
                Canvas(Modifier.size(26.dp)) {
                    val width = size.width
                    drawCircle(Color.White, width * .34f, Offset(width * .4f, width * .4f), style = Stroke(width * .09f))
                    drawLine(Color.White, Offset(width * .65f, width * .65f), Offset(width, width), width * .09f)
                }
            }
            Box(contentAlignment = Alignment.BottomCenter) {
                Action(when (tab) {
                    "搜索" -> "搜索"
                    "设置" -> "⚙"
                    else -> tab
                }, target("tab:$tab"), compact = true) { navigate(tab) }
                if (tab == "首页") Box(Modifier.size(28.dp, 4.dp).background(Mint))
            }
        }
        Spacer(Modifier.width(14.dp))
        Label(clock, 25)
    }
}

@Composable
internal fun HeroText(film: Film) {
    Text(film.name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 930.dp), color = Color.White, fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold, fontSize = (if (film.name.length > 9) 56 else 88).sp, lineHeight = 112.sp, letterSpacing = 7.sp)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (film.rating.isNotBlank()) Label("★ ${film.rating}", 23, Mint)
        Label(film.info, 23)

    }
    Spacer(Modifier.height(19.dp))
    Label(film.intro, 23, Color(0xffc2ced6), modifier = Modifier.widthIn(max = 890.dp))
}

@Composable
internal fun Home(
    catalog: Catalog, favorites: Set<String>, toggle: (Film) -> Unit, navigate: (String) -> Unit, open: (Film) -> Unit
) {
    var feature by rememberSaveable { mutableIntStateOf(0) }
    val featured = catalog.featured.ifEmpty { catalog.all.take(4) }
    if (featured.isEmpty()) {
        Column(Modifier.padding(80.dp)) {
            Label("暂无影片", 36, bold = true)
            Action("设置") { navigate("设置") }
        }
        return
    }
    val film = featured[feature.coerceIn(featured.indices)]
    var last by rememberSaveable { mutableStateOf("resume") }
    val initial = remember { FocusRequester() }
    val banner = if (catalog.missing.isEmpty()) "" else "部分栏目加载失败 · 设置中重试"
    val resume = remember { FocusRequester() }
    val scroll = rememberScrollState()
    androidx.activity.compose.BackHandler(last.startsWith("row") || last == "records") { resume.requestFocus() }
    fun target(key: String): Modifier {
        val requester = if (last == key) Modifier.focusRequester(initial) else Modifier
        return requester.onFocusChanged { if (it.isFocused) last = key }
    }
    var expanded by remember { mutableStateOf(last.startsWith("row") || last == "records") }
    val available = catalog.visible.entries.flatMap { (title, items) -> items.map { "row:$title:${it.id}" } + if (items.size >= 5) listOf("row:$title:more") else emptyList() }
    LaunchedEffect(Unit) {
        if ((last.startsWith("row:") && last !in available) ||
            (last == "records" && "继续观看" !in catalog.visible) ||
            (last.startsWith("feature:") && last.substringAfter(":").toInt() !in featured.indices)) {
            resume.requestFocus()
        } else if (!initial.requestFocus()) resume.requestFocus()
        withFrameNanos { }
        android.util.Log.i("LemurHome","home frame")
        expanded = true
    }
    LaunchedEffect(last) {
        if (!last.startsWith("row") || last.startsWith("row:${catalog.visible.keys.firstOrNull()}:")) scroll.animateScrollTo(0)
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 70.dp)) {
        Box(Modifier.fillMaxWidth().height(540.dp)) {
            Artwork(film, Modifier.fillMaxSize())
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Night, .32f to Night.copy(.6f), .74f to Color.Transparent
            )).background(Brush.verticalGradient(.48f to Color.Transparent, 1f to Night.copy(if (film.poster == null) 1f else .45f))))
            Column {
                Header(::target) { if (it == "首页") resume.requestFocus() else navigate(it) }
                Column(Modifier.padding(start = 80.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("今日精选    /", 23, Mint, true)
                        repeat(featured.size) { index ->
                            Action("0${index + 1}", target("feature:$index"), true, index == feature) {
                                feature = index
                            }
                        }
                    }
                    HeroText(film.copy(intro = if (film.positionMs > 0) film.watched else film.intro))
                    Spacer(Modifier.height(34.dp))
                    Row(Modifier.offset(x = (-7).dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Action("▶  ${film.action}", target("resume").focusRequester(resume)) { open(film) }
                        Action(if (film.id in favorites) "★  已收藏" else "☆  收藏", target("save")) { toggle(film) }
                    }
                }
            }
        }
        catalog.visible.entries.take(if (expanded) Int.MAX_VALUE else 1).forEach { (title, items) ->
            key(title) {
                Column(Modifier.padding(horizontal = 80.dp)) {
                    Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label(title, 32, bold = true)
                        val destination = when (title) {
                            "继续观看" -> "全部记录"
                            "热门电影", "热门剧集", "热门综艺", "热门动漫" -> title.removePrefix("热门")
                            "纪录片" -> title
                            else -> null
                        }
                        if (destination != null && (items.size >= 5 || title == "继续观看")) {
                            Spacer(Modifier.weight(1f))
                            val tag = if (title == "继续观看") "records" else "row:$title:more"
                            Action(if (title == "继续观看") "全部记录   ›" else "查看全部   ›", target(tag), true) {
                                navigate(destination)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        items.forEach { item ->
                            FilmCard(item, title == "继续观看", target("row:$title:${item.id}")) { open(item) }
                        }
                    }
                    Spacer(Modifier.height(44.dp))
                }
            }
        }
        if (banner.isNotEmpty()) Label(banner, 19, Muted, modifier = Modifier.padding(horizontal = 80.dp))
    }
}
