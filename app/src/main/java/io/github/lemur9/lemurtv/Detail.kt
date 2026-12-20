package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import io.github.lemur9.lemurtv.player.*

@Composable
internal fun Detail(
    film: Film, history: Film?, sync: HistorySync?, search: SearchState, prefs: SharedPreferences,
    saved: Boolean, toggle: () -> Unit, expired: () -> Unit
) {
    val service = search.service
    val choice = remember(film.id) { SourceChoice(prefs, film, history) }
    val original = remember { history?.id?.removePrefix("record:") }
    var active by remember { mutableStateOf<Source?>(null) }
    var start by remember { mutableLongStateOf(0) }
    var manual by rememberSaveable { mutableStateOf(choice.selected) }
    var episode by rememberSaveable { mutableIntStateOf(history?.episode ?: choice.episode) }
    var reverse by rememberSaveable { mutableStateOf(false) }
    var offset by rememberSaveable { mutableIntStateOf(-1) }
    var resumeGrid by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(Results()) }
    var direct by remember { mutableStateOf<Source?>(null) }
    val first = remember { FocusRequester() }

    val sourceButton = remember { FocusRequester() }
    val summaryButton = remember { FocusRequester() }
    val fromSearch = film.id.startsWith("search:") && search.query.isNotEmpty() &&
        search.results.sources.any { it.matches(film) }
    LaunchedEffect(Unit) {
        if (service == null) {
            result = Results(loading = false)
            return@LaunchedEffect
        }
        try {
            coroutineScope {
                val preferred = manual ?: original
                if (preferred != null) launch {
                    try {
                        val fetched = service.detail(preferred)
                        if (direct == null && (manual ?: original) == preferred) direct = fetched
                    }
                    catch (e: CancellationException) { throw e }
                    catch (e: Expired) { throw e }
                    catch (_: Exception) { /* Keep a later manual selection. */ }
                }
                if (!fromSearch) service.find(film.searchTitle).collect { result = it }
            }
        } catch (_: Expired) { expired() }
    }
    val current = if (fromSearch) search.results else result
    val choices = remember(current, direct) {
        (listOfNotNull(direct) + current.sources.filter { it.matches(film) })
            .filter { it.episodes.isNotEmpty() }.distinctBy { it.key }
            .sortedWith(compareByDescending<Source> { it.key == original }
                .thenByDescending { it.weight }.thenByDescending { it.episodes.size })
    }
    val timing = remember { SourceTiming() }
    if (active == null) ProbeSources(timing, choices, episode)
    val ranked = choices.sortedBy { timing.score(it, episode) }
    var initialKey by rememberSaveable { mutableStateOf<String?>(null) }
    val preferredKey = manual ?: original ?: initialKey
    val selected = if (preferredKey == null) choices.firstOrNull() else choices.find { it.key == preferredKey }
    LaunchedEffect(selected?.key) {
        if (initialKey == null && selected != null) initialKey = selected.key
    }
    val order = remember(panel) { ranked.map { it.key } }
    val displayed = choices.sortedBy { order.indexOf(it.key).takeIf { n -> n >= 0 } ?: Int.MAX_VALUE }
    val entries = selected?.episodes.orEmpty()
    val count = entries.size
    val chosen = episode.coerceIn(1, count.coerceAtLeast(1))
    val summary = selected?.description?.ifBlank { film.intro } ?: film.intro
    val sourceMessage = when {
        service == null -> "离线预览"
        current.loading -> "查找中  ${current.done}/${current.total}"
        preferredKey != null && selected == null && choices.isNotEmpty() -> "原线路暂不可用，请手动选择"
        current.error.isNotEmpty() -> current.error
        choices.isEmpty() && current.failures > 0 -> "部分来源请求失败"
        choices.isEmpty() -> "暂无匹配来源"
        else -> "共 ${choices.size} 个来源"
    }
    fun play(index: Int) {
        val target = selected ?: return
        if (sync == null) return
        start = if (history != null && (history.episode ?: 1) == index &&
            (history.durationMs <= 0 || history.durationMs - history.positionMs > 5000)) history.positionMs else 0
        active = target
        episode = index
    }
    val scanScope = rememberCoroutineScope()
    val scans = remember { AdPreparation(scanScope) }
    val context = androidx.compose.ui.platform.LocalContext.current
    if (active == null) {
        val url = selected?.urls?.getOrNull(chosen - 1)
        LaunchedEffect(url) { scans.warm(context, url) }
    }
    val playing = active
    if (playing != null && sync != null) {
        PlayerScreen(playing, episode, start, choices, timing, sync, service?.api, scans, { source, number ->
            manual = source.key
            direct = source
            episode = number
            offset = -1
            choice.save(source, number)
        }) { active = null }
        return
    }
    var returnFocus by remember { mutableStateOf<FocusRequester?>(null) }
    fun closePanel() {
        returnFocus = if (panel == "简介") summaryButton else sourceButton
        panel = ""
    }
    LaunchedEffect(panel) {
        if (panel.isEmpty()) {
            returnFocus?.requestFocus()
            returnFocus = null
        }
    }
    BackHandler(panel.isNotEmpty()) { closePanel() }
    LaunchedEffect(Unit) { if (!resumeGrid || count == 0) first.requestFocus() }
    Box(Modifier.fillMaxSize()) {
        val backdrop by produceState<String?>(null, film) {
            value = try { Services.backdrop(film, search.service?.api?.server.orEmpty()) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        val art = Modifier.fillMaxWidth().height(570.dp)
        backdrop?.let { Poster(it, art) } ?: Artwork(film, art)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Night, Color.Transparent)))
            .background(Brush.verticalGradient(0f to Color.Transparent, .48f to Color.Transparent, .64f to Night)))
        Column(Modifier.fillMaxSize().padding(horizontal = 76.dp, vertical = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("影片详情", 22, Muted)
                Spacer(Modifier.weight(1f))
                Label(history?.watched.orEmpty(), 23, Mint)
            }
            HeroText(film.copy(info = selected?.film?.info?.ifBlank { film.info } ?: film.info,
                intro = summary.ifBlank { "暂无简介" }))
            Spacer(Modifier.height(20.dp))
            Row {
                val playLabel = when {
                    count == 0 -> "查看来源"
                    history != null && (history.episode ?: 1) == chosen -> "▶  继续播放"
                    count == 1 -> "▶  立即播放"
                    else -> "▶  播放第 $chosen 集"
                }
                Action(playLabel, Modifier.focusRequester(first).focusProperties { down = sourceButton }) {
                    if (count == 0) panel = "播放来源" else play(chosen)
                }
                Action(if (saved) "★  已收藏" else "☆  收藏", onClick = toggle)
                Action("全片简介", Modifier.focusRequester(summaryButton)) { panel = "简介" }
            }
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("播放来源", 29, bold = true)
                Spacer(Modifier.width(20.dp))
                Action(selected?.name?.take(22) ?: "全部来源", Modifier.focusRequester(sourceButton).focusProperties { up = first }, true, true) {
                    panel = "播放来源"
                }
                if (selected != null) Label(timing.label(selected,chosen), 20, Mint)
                Spacer(Modifier.width(24.dp))
                Label(sourceMessage, 20, Muted)
                Spacer(Modifier.weight(1f))
            }
            if (count > 0) {
                val position = if (reverse) count - chosen else chosen - 1
                val page = (if (offset < 0) position / 24 else offset).coerceAtMost((count - 1) / 24)
                val base = page * 24
                val targets = remember { List(24) { FocusRequester() } }
                var pending by remember { mutableIntStateOf(if (resumeGrid) position else -1) }
                var highlighted by remember { mutableIntStateOf(-1) }
                fun number(index: Int) = if (reverse) count - index else index + 1
                LaunchedEffect(pending, count, page) {
                    if (pending >= 0) {
                        val target = pending.coerceAtMost(count - 1)
                        if (target / 24 == page) targets[target % 24].requestFocus()
                        pending = -1
                        resumeGrid = false
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("选集", 28, bold = true)
                    Spacer(Modifier.width(18.dp))
                    Label("共 $count 集", 21, Muted)
                    if (count > 1) Action(if (reverse) "↓ 倒序" else "↑ 正序", compact = true) {
                        reverse = !reverse
                        offset = -1
                    }
                    Spacer(Modifier.weight(1f))
                    if (count > 24) Label("${number(base)} – ${number(minOf(base + 23, count - 1))}", 20, Muted)
                }
                (base until minOf(base + 24, count)).chunked(12).forEach { row ->
                    Row {
                        row.forEach { index ->
                            val episodeNumber = number(index)
                            val target = Modifier.width(120.dp).focusRequester(targets[index % 24])
                                .onFocusChanged {
                                    if (it.isFocused) highlighted = index
                                    else if (highlighted == index) highlighted = -1
                                }.gridNavigation(index, count, 12) { next ->
                                    if (next / 24 == page) targets[next % 24].requestFocus()
                                    else {
                                        highlighted = next
                                        offset = next / 24
                                        pending = next
                                    }
                                }
                            Action(episodeNumber.toString(), target, compact = true,
                                selected = episodeNumber == chosen, keycap = true) {
                                resumeGrid = true
                                play(episodeNumber)
                            }
                        }
                    }
                }
                val shown = if (highlighted in base until minOf(base + 24, count)) number(highlighted) else chosen
                Label(entries[shown - 1], 21, Muted)
            }
        }
        if (panel.isNotEmpty()) {
            val screenDensity = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.ui.window.Dialog(onDismissRequest = { closePanel() },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides screenDensity) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                        val start = remember { FocusRequester() }
                        Column(Modifier.focusRequester(start).width(730.dp).fillMaxHeight().background(Night)
                            .verticalScroll(rememberScrollState()).padding(42.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Label(panel, 32, bold = true)
                                Spacer(Modifier.weight(1f))

                            }
                            if (panel == "简介") {
                                summary.ifBlank { "暂无简介" }.chunked(220).forEach { paragraph ->
                                    Text(paragraph, color = Color.White, fontSize = 25.sp, lineHeight = 42.sp,
                                        modifier = Modifier.focusable())
                                }
                            } else {
                                Label(sourceMessage, 22, Muted, modifier = if (choices.isEmpty()) Modifier.focusable() else Modifier)
                                displayed.forEach { source ->
                                    key(source.key) {
                                        val mark = if (source.key == selected?.key) "当前  " else ""
                                        SettingRow("$mark${source.name}", "${source.episodes.size} 集    ${timing.label(source,episode)}",
                                            current = source.key == selected?.key) {
                                            manual = source.key
                                            direct = source
                                            episode = episode.coerceIn(1,source.episodes.size)
                                            offset = -1
                                            choice.save(source, episode)
                                            closePanel()
                                        }
                                    }
                                }
                            }
                        }
                        LaunchedEffect(Unit) { start.requestFocus() }
                    }
                }
            }
        }
    }
}
