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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import java.time.LocalDate

private val coverHeight = 243.dp
private val coverShape = RoundedCornerShape(14.dp)
private val titleWidths = listOf(.68f, .82f, .51f, .74f, .58f, .85f, .62f)

@Composable
internal fun LoadingLine(visible: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(26.dp), contentAlignment = Alignment.Center) {
        AnimatedVisibility(visible, enter = fadeIn(tween(160)), exit = fadeOut(tween(180))) {
            val progress = rememberInfiniteTransition(label = "loadingLine").animateFloat(
                initialValue = -.25f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1550, easing = LinearEasing)),
                label = "linePosition"
            )
            Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp))) {
                Spacer(Modifier.fillMaxWidth(.25f).fillMaxHeight()
                    .graphicsLayer { translationX = size.width * 4f * progress.value }
                    .background(Brush.horizontalGradient(listOf(
                        Mint.copy(alpha = 0f), Mint.copy(alpha = .86f), Mint.copy(alpha = 0f)
                    ))))
            }
        }
    }
}

@Composable
internal fun rememberCoverEntrance(query: Any, visible: Boolean): State<Float> {
    val entrance = remember(query, visible) { Animatable(0f) }
    LaunchedEffect(entrance) {
        if (visible) {
            val total = (COLUMNS - 1) * 50 + 260
            entrance.animateTo(total.toFloat(), tween(total, easing = LinearEasing))
        }
    }
    return entrance.asState()
}

@Composable
internal fun CoverPlaceholder(index: Int, modifier: Modifier, entrance: State<Float>) {
    val row = index / COLUMNS
    Column(modifier.graphicsLayer {
        val fraction = ((entrance.value - (index % COLUMNS) * 50) / 260f).coerceIn(0f, 1f)
        val reveal = LinearOutSlowInEasing.transform(fraction)
        alpha = reveal
        translationY = 6.dp.toPx() * (1f - reveal)
    }) {
        Box(Modifier.fillMaxWidth().height(coverHeight).clip(coverShape).drawWithCache {
            val base = Brush.linearGradient(listOf(Color(0xff19323a), Color(0xff101c27)))
            onDrawBehind {
                drawRect(base)
            }
        })
        Box(Modifier.height(37.dp).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            Spacer(Modifier.fillMaxWidth(titleWidths[(index + row * 2) % COLUMNS]).height(13.dp)
                .background(Color(0xff1a2a34), RoundedCornerShape(5.dp)))
        }
    }
}

@Composable
internal fun Cover(film: Film, active: Boolean, modifier: Modifier, search: Boolean = false, discovery: Boolean = false, recommendation: Boolean = false) {
    val zoom = animateFloatAsState(if (active) 1.035f else 1f, tween(135), label = "coverFocus")
    Column(modifier.graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }) {
        val shape = coverShape
        Box(Modifier.fillMaxWidth().height(if (recommendation) 230.dp else coverHeight).clip(shape)
            .border(3.dp,if (active) Mint else Color.Transparent,shape)) {
            if (discovery && film.poster != null) {
                Poster(film.poster, Modifier.fillMaxSize(), loadingLogo = false)
            } else Artwork(film, Modifier.fillMaxSize())
            if (!search && film.resultHint.isNotBlank()) {
                Label(film.resultHint,19,Night,true,Modifier.align(Alignment.BottomStart)
                    .padding(10.dp).background(Mint,RoundedCornerShape(8.dp)).padding(9.dp,3.dp))
            }
            RatingBadge(film.rating, Modifier.align(Alignment.TopEnd))
        }
        Spacer(Modifier.height(7.dp))
        Label(film.name,23,if (active) Mint else Color.White,active)
        if (search && !recommendation && film.resultHint.isNotBlank()) Label(film.resultHint,19,Muted)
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
                    Label(it.name,21,Color.White,true,Modifier.widthIn(max=if (q.channel=="电影") 370.dp else 550.dp))
                }
                val status = when {
                    state.error.isNotEmpty() -> ""
                    state.films.isEmpty() -> ""
                    state.row == 2 -> "${state.index+1} / ${state.films.size}"
                    else -> ""
                }
                if (state.error.isNotEmpty() && state.films.isNotEmpty()) {
                    Chip("重试加载更多", focused && state.row == 3, false)
                } else Label(status,21,Muted)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                options.forEachIndexed { i,item ->
                    Chip(item,focused && field==null && state.row==1 && i==state.secondary,
                        if (q.advanced) fields.getOrNull(i) in q.filters.keys else q.quickOptions[i]==q.quick)
                }
            }
            val loading = state.error.isEmpty() && !state.end && (state.busy || state.films.isEmpty())
            val showPlaceholders = loading && state.films.size < (state.top + 2) * COLUMNS
            LoadingLine(loading)
            val entrance = rememberCoverEntrance(q, showPlaceholders)
            if (state.films.isEmpty() && !loading) {
                if (state.error.isNotEmpty()) {
                    LoadFailure(if (state.error == "片单加载超时") state.error else if (q.calendar) "放送日程暂不可用" else "暂时无法加载片单") {
                        Chip("重新加载", focused && state.row == 3, false)
                    }
                } else EmptyState(when {
                    q.calendar -> "当天暂无放送"
                    q.quick=="为你推荐" -> "近期观看中暂无可匹配的同类作品"
                    else -> "暂无匹配影片"
                })
            }
            for (line in state.top..state.top+1) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(19.dp)) {
                    repeat(COLUMNS) { column ->
                        val index = line*COLUMNS+column
                        val film = state.films.getOrNull(index)
                        if (film == null && showPlaceholders) {
                            CoverPlaceholder(index - state.top * COLUMNS, Modifier.weight(1f), entrance)
                        } else if (film == null) Spacer(Modifier.weight(1f))
                        else key(film.id) {
                            Cover(film,focused && state.row==2 && state.index==index,Modifier.weight(1f), discovery = true)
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
