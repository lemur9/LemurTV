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
    Text(film.name, color = Color.White, fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold, fontSize = 88.sp, lineHeight = 112.sp, letterSpacing = 7.sp)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Label("★ ${film.rating}", 23, Mint)
        Label(film.info, 23)
        Label("4K", 20, Mint, modifier = Modifier.background(Color(0xff1d3436)).padding(8.dp))
    }
    Spacer(Modifier.height(19.dp))
    Label(film.intro, 23, Color(0xffc2ced6))
}

@Composable
internal fun Home(
    favorites: Set<Int>, toggle: (Film) -> Unit, navigate: (String) -> Unit, open: (Film) -> Unit
) {
    var feature by rememberSaveable { mutableIntStateOf(0) }
    val film = films[feature]
    var last by rememberSaveable { mutableStateOf("resume") }
    val initial = remember { FocusRequester() }
    val resume = remember { FocusRequester() }
    val scroll = rememberScrollState()
    androidx.activity.compose.BackHandler(last.startsWith("row") || last == "records") { resume.requestFocus() }
    fun target(key: String): Modifier {
        val requester = if (last == key) Modifier.focusRequester(initial) else Modifier
        return requester.onFocusChanged { if (it.isFocused) last = key }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
    LaunchedEffect(last) {
        if (!last.startsWith("row") || last.startsWith("row:0:")) scroll.animateScrollTo(0)
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 70.dp)) {
        Box(Modifier.fillMaxWidth().height(540.dp)) {
            Artwork(film, Modifier.fillMaxSize())
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Night, .32f to Night.copy(.6f), .74f to Color.Transparent
            )).background(Brush.verticalGradient(.48f to Color.Transparent, 1f to Night)))
            Column {
                Header(::target) { if (it == "首页") resume.requestFocus() else navigate(it) }
                Column(Modifier.padding(start = 80.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("今日精选    /", 23, Mint, true)
                        repeat(4) { index ->
                            Action("0${index + 1}", target("feature:$index"), true, index == feature) {
                                feature = index
                            }
                        }
                    }
                    HeroText(film)
                    Spacer(Modifier.height(34.dp))
                    Row(Modifier.offset(x = (-7).dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Action("▶  ${film.action}", target("resume").focusRequester(resume)) { open(film) }
                        Action(if (film.tile in favorites) "★  已收藏" else "☆  收藏", target("save")) { toggle(film) }
                    }
                }
            }
        }
        listOf("继续观看" to history, "热门电影" to movies, "热门剧集" to shows,
            "纪录片" to films.takeLast(1)).forEachIndexed { row, (title, items) ->
            Column(Modifier.padding(horizontal = 80.dp)) {
                Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(title, 32, bold = true)
                    if (row == 0) {
                        Spacer(Modifier.weight(1f))
                        Action("全部记录   ›", target("records"), true) { navigate("全部记录") }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    items.forEach { item ->
                        FilmCard(item, row == 0, target("row:$row:${item.tile}")) { open(item) }
                    }
                }
                Spacer(Modifier.height(66.dp))
            }
        }
    }
}
