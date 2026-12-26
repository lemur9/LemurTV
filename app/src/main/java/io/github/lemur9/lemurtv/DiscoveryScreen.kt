package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import java.time.LocalDate

private val surface = Color(0xff16232d)

@Composable
private fun Chip(text: String, focused: Boolean, selected: Boolean) {
    Box(Modifier.height(50.dp).background(when {
        focused -> Mint
        selected -> Mint.copy(.13f)
        else -> surface
    },RoundedCornerShape(13.dp)).padding(horizontal=20.dp),contentAlignment=Alignment.Center) {
        Label(text,22,if (focused) Night else if (selected) Mint else Color.White,focused || selected)
    }
}

@Composable
private fun Cover(film: Film, active: Boolean, modifier: Modifier) {
    val zoom = animateFloatAsState(if (active) 1.035f else 1f, tween(135), label = "coverFocus")
    Column(modifier.graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }) {
        val shape = RoundedCornerShape(14.dp)
        Box(Modifier.fillMaxWidth().height(243.dp).clip(shape)
            .border(3.dp,if (active) Mint else Color.Transparent,shape)) {
            Artwork(film,Modifier.fillMaxSize())
            if (film.resultHint.isNotBlank()) {
                Label(film.resultHint,19,Night,true,Modifier.align(Alignment.BottomStart)
                    .padding(10.dp).background(Mint,RoundedCornerShape(8.dp)).padding(9.dp,3.dp))
            }
            RatingBadge(film.rating, Modifier.align(Alignment.TopEnd))
        }
        Spacer(Modifier.height(7.dp))
        Label(film.name,23,if (active) Mint else Color.White,active)
    }
}

@Composable
internal fun DiscoveryScreen(state: DiscoveryState, navigate: (String)->Unit, open: (Film)->Unit) {
    val q = state.query
    val sections = sectionsFor(q.channel)
    val fields = q.fields.keys.toList()
    val today = LocalDate.now().dayOfWeek.value-1
    val options = if (q.advanced) fields.map {
        if (q.value(it)=="全部") "$it  ▾" else q.value(it)+"  ▾"
    } + (if (q.channel == "电影" || q.channel == "剧集") emptyList() else listOf("重置")) else q.quickOptions.mapIndexed { i, name ->
        if (q.calendar && i==today) "$name · 今天" else name
    }
    val header = remember { FocusRequester() }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf<String?>(null) }
    var choice by remember { mutableIntStateOf(0) }
    fun values() = q.fields[field].orEmpty()
    BackHandler(field == null && focused) { header.requestFocus() }
    BackHandler(field != null) { field = null }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(state.request) { state.fetch() }

    fun confirm() {
        val key = field
        when {
            key != null -> {
                val next = if (choice == 0) q.filters - key else q.filters + (key to values()[choice])
                state.select(q.copy(filters=next))
                state.secondary = fields.indexOf(key)
                field = null
            }
            state.row == 0 -> {
                val primary = sections[state.primary]
                if (primary != q.section) state.select(Discovery(q.channel,primary))
                else if (state.error.isNotEmpty()) state.more() else state.row = 1
            }
            state.row == 1 && !q.advanced -> {
                val next = q.copy(quick=q.quickOptions[state.secondary])
                if (q != next) state.select(next)
                else if (state.error.isNotEmpty()) state.more()
                else if (state.films.isNotEmpty()) state.row = 2
            }
            state.row == 1 -> {
                val name = fields.getOrNull(state.secondary)
                if (name == null) state.select(q.copy(filters=emptyMap()))
                else {
                    choice = q.fields.getValue(name).indexOf(q.value(name))
                    field = name
                }
            }
            state.row == 3 -> state.more()
            else -> state.films.getOrNull(state.index)?.let(open)
        }
    }

    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val delta = when (event.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            Key.DirectionUp -> -COLUMNS
            Key.DirectionDown -> COLUMNS
            Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                if (event.nativeKeyEvent.repeatCount == 0) confirm()
                return true
            }
            else -> return false
        }
        if (field != null) {
            choice = (choice+delta).coerceIn(values().indices)
        } else when (state.row) {
            0 -> when (delta) {
                -COLUMNS -> header.requestFocus()
                COLUMNS -> state.row = 1
                else -> state.primary = (state.primary+delta).coerceIn(sections.indices)
            }
            1 -> when (delta) {
                -COLUMNS -> state.row = 0
                COLUMNS -> if (state.films.isNotEmpty()) state.row = 2
                    else if (state.error.isNotEmpty()) state.row = 3
                else -> state.secondary = (state.secondary+delta).coerceIn(options.indices)
            }
            2 -> when {
                delta == -COLUMNS && state.index<COLUMNS -> state.row = 1
                delta > 0 && state.index+delta >= state.films.size && state.error.isNotEmpty() -> state.row = 3
                else -> state.move(state.index+delta)
            }
            3 -> if (delta < 0) state.row = if (state.films.isEmpty()) 1 else 2
        }
        return true
    }

    LaunchedEffect(state.busy,state.error) {
        if (state.row == 3 && !state.busy && state.error.isBlank()) state.row = if (state.films.isEmpty()) 1 else 2
    }
    Column(Modifier.fillMaxSize()) {
        Header({ tag ->
            val target = if (tag=="tab:${q.channel}") Modifier.focusRequester(header) else Modifier
            target.focusProperties { down = focus }
        }, q.channel) { if (it==q.channel) focus.requestFocus() else navigate(it) }
        Column(Modifier.fillMaxSize().focusRequester(focus).onFocusChanged { focused=it.isFocused }
            .focusProperties { up = header }.onPreviewKeyEvent(::handle).focusable().padding(horizontal=76.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                sections.forEachIndexed { i,item ->
                    Chip(item,focused && state.row==0 && state.primary==i,item==q.section)
                }
                Spacer(Modifier.weight(1f))
                if (state.row == 2) state.films.getOrNull(state.index)?.let {
                    Label(it.name,21,Color.White,true,Modifier.widthIn(max=550.dp))
                }
                val status = when {
                    state.busy -> "加载中…"
                    state.error.isNotEmpty() -> ""
                    state.films.isEmpty() -> ""
                    state.row == 2 -> "${state.index+1} / ${state.films.size}"
                    else -> "${state.films.size} 部"
                }
                if (state.error.isNotEmpty() && state.films.isNotEmpty()) {
                    Chip("重试加载更多", focused && state.row == 3, false)
                } else Label(status,21,Muted)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                Label(when { q.calendar -> "星期"; q.advanced -> "筛选"; q.channel=="剧集" -> "类型"; else -> "地区" },21,Muted)
                options.forEachIndexed { i,item ->
                    Chip(item,focused && field==null && state.row==1 && i==state.secondary,
                        if (q.advanced) fields.getOrNull(i) in q.filters.keys else q.quickOptions[i]==q.quick)
                }
            }
            Spacer(Modifier.height(26.dp))
            if (state.films.isEmpty()) {
                if (state.error.isNotEmpty()) {
                    LoadFailure(if (q.calendar) "放送日程暂不可用" else "暂时无法加载片单") {
                        Chip("重新加载", focused && state.row == 3, false)
                    }
                } else EmptyState(when {
                    state.busy -> if (q.calendar) "正在获取本周放送…" else "正在加载片单…"
                    q.calendar -> "当天暂无放送"
                    else -> "暂无匹配影片"
                })
            }
            for (line in state.top..state.top+1) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(19.dp)) {
                    repeat(COLUMNS) { column ->
                        val index = line*COLUMNS+column
                        val film = state.films.getOrNull(index)
                        if (film == null) Spacer(Modifier.weight(1f))
                        else key(film.id) {
                            Cover(film,focused && state.row==2 && state.index==index,Modifier.weight(1f))
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    field?.let { name ->
        Box(Modifier.fillMaxSize().background(Color.Black.copy(.65f)),contentAlignment=Alignment.Center) {
            Column(Modifier.width(1370.dp).background(Night,RoundedCornerShape(30.dp)).padding(42.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(name,32,bold=true,modifier=Modifier.weight(1f))
                }
                values().chunked(COLUMNS).forEachIndexed { r, line ->
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        line.forEachIndexed { c,item ->
                            Box(Modifier.width(172.dp),contentAlignment=Alignment.Center) {
                                Chip(item,choice==r*COLUMNS+c,item==q.value(name))
                            }
                        }
                    }
                }
            }
        }
    }
}
