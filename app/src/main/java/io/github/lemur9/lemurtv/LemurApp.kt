package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

private val night = Color(0xFF090F15)
private val mint = Color(0xFF53EFD3)
private enum class Page(val label: String) {
    Home("首页"), Movies("电影"), Shows("剧集"), Anime("动漫"), Variety("综艺"),
    Library("我的"), Search("搜索"), Settings("设置"), Detail("雾港来信")
}

private val sections = Page.entries.filterNot { it == Page.Detail }

@Composable
fun LemurApp() {
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    val initial = remember { FocusRequester() }
    BackHandler(page != Page.Home) { page = Page.Home }
    Box(Modifier.fillMaxSize().background(night)) {
        if (page == Page.Home || page == Page.Detail) {
            Image(
                painterResource(R.drawable.hero), null,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop
            )
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(night, Color.Transparent))))
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 24.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(painterResource(R.drawable.lemur), null, Modifier.size(40.dp))
                Text("LemurTV", color = mint, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                sections.forEach { tab ->
                    val active = page == tab
                    val focus = if (active && page != Page.Home) Modifier.focusRequester(initial) else Modifier
                    Chip(tab.label, active, focus) {
                        page = tab
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text("LemurTV   /   界面预览", color = mint, fontSize = 16.sp)
                Spacer(Modifier.height(14.dp))
                Text(
                    if (page == Page.Home) Page.Detail.label else page.label,
                    color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(18.dp))
                if (page == Page.Home || page == Page.Detail) {
                    Text("一封迟到十七年的信，让他重回大雾深处的故乡。", color = Color.White)
                    Spacer(Modifier.height(24.dp))
                    if (page == Page.Home) {
                        Chip("查看详情", false, Modifier.focusRequester(initial)) { page = Page.Detail }
                    } else {
                        Text("2026 · 悬疑犯罪 · 全 24 集   |   示例内容", color = mint)
                        Chip("返回首页", false, Modifier.focusRequester(initial)) { page = Page.Home }
                    }
                } else {
                    Text("功能尚未接入，按返回键回到首页", color = Color.White)
                }
            }
        }
    }
    LaunchedEffect(page) { initial.requestFocus() }
}

@Composable
private fun Chip(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Text(
        label,
        modifier.onFocusChanged { focused = it.isFocused }
            .background(if (focused) mint else Color.Transparent, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        color = if (focused) night else if (selected) mint else Color.White,
        fontSize = 16.sp
    )
}
