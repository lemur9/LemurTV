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
    film: Film, history: Film?, sync: HistorySync, search: SearchState, prefs: SharedPreferences,
    saved: Boolean, toggle: (Source?) -> Unit, expired: () -> Unit, openRelated: (Film) -> Unit
) {
    val service = search.service
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(app) {
        io.github.lemur9.lemurtv.player.SeekCache.prepare(app)
    }
    val choice = remember(film.id) { SourceChoice(prefs, film, history) }
    val progress = choice.progress
    LaunchedEffect(history, sync.history.films) {
        val records = sync.history.recordsFor(history ?: film).orEmpty()
        progress.merge(records + listOfNotNull(history))
    }
    val original = remember {
        history?.id?.removePrefix("record:") ?: when {
            film.id.startsWith("record:") -> film.id.removePrefix("record:")
            film.id.startsWith("favorite:") -> film.id.removePrefix("favorite:").takeUnless {
                it.substringBefore('+') in setOf("douban", "bangumi", "search")
            }
            else -> null
        }
    }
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
    var retry by remember { mutableIntStateOf(0) }
    val fromSearch = retry == 0 && film.id.startsWith("search:") && search.query.isNotEmpty() &&
        search.results.sources.any { it.matches(film) }
    var preferredLoading by remember(retry) { mutableStateOf((manual ?: original) != null) }
    LaunchedEffect(retry) {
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
                    finally { preferredLoading = false }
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
    var initialKey by rememberSaveable { mutableStateOf<String?>(null) }
    val preferredKey = manual ?: original ?: initialKey
    val selected = if (preferredKey == null) choices.firstOrNull() else choices.find { it.key == preferredKey }
    LaunchedEffect(selected?.key) {
        if (initialKey == null && selected != null) initialKey = selected.key
    }
    val entries = selected?.episodes.orEmpty()
    val count = entries.size
    val chosen = nextEpisode(episode.coerceIn(1, count.coerceAtLeast(1)), count, progress::finished)
    if (active == null && panel != "简介") ProbeSources(timing, choices, chosen)
    var metadataReady by remember(film) { mutableStateOf(false) }
    val credits by produceState<Credits?>(null,film) {
        value = metadata { Tmdb.details(film) }
        metadataReady = true
        diagnostic { android.util.Log.d("LemurMeta","matched=${value!=null} people=${value?.people?.size} related=${value?.related?.size}") }
    }
    val info = credits
    val cover = info?.poster ?: film.poster
    var coverSettled by remember(cover) { mutableStateOf(cover.isNullOrBlank()) }
    val showDetails = (metadataReady || !Tmdb.ready) && coverSettled
    val summary = info?.summary.orEmpty().ifBlank { selected?.description?.ifBlank { film.intro } ?: film.intro }
    val season = seasonTitle(film.name.withoutYear(film.year())).second ?: 1
    val episodeData by produceState<Map<Int,EpisodeInfo>>(emptyMap(),info?.ref,season,count>1) {
        if (info != null && season in info.seasons && count>1)
            value = metadata { Tmdb.episodes(info.ref,season) }.orEmpty()
    }
    // The preferred source lookup can finish after the general search.
    val loadingSources = current.loading || (preferredLoading && selected == null)
    val failed = !loadingSources && choices.isEmpty() && (current.failures > 0 || current.error.isNotBlank())
    val sourceMessage = when {
        !current.loading && loadingSources -> "正在获取原线路…"
        current.loading && current.total <= 0 -> "正在查找来源…"
        current.loading -> "查找中  ${current.done}/${current.total}"
        preferredKey != null && selected == null && choices.isNotEmpty() -> "原线路暂不可用，请手动选择"
        failed -> "暂时无法获取播放来源"
        current.error.isNotEmpty() -> current.error
        choices.isEmpty() -> "暂无匹配来源"
        else -> "共 ${choices.size} 个来源"
    }
    fun reloadSources() {
        result = Results()
        retry++
    }
    fun play(index: Int) {
        val target = selected ?: return
        start = progress.resume(index)
        active = target
        episode = index
    }
    val playing = active
    if (playing != null) {
        PlayerScreen(playing, episode, start, choices, timing, sync, progress, service.api, episodeData, { source, number ->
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
    LaunchedEffect(Unit) { if (!resumeGrid || count <= 1) first.requestFocus() }
    if (panel == "简介" && info != null) {
        FilmGuide(film,info,season,summary,::closePanel,openRelated)
        return
    }
    Box(Modifier.fillMaxSize()) {
        if (metadataReady || !Tmdb.artworkReady) {
            if (!cover.isNullOrBlank()) key(cover) {
                Poster(cover, Modifier.fillMaxSize(), wide = true, backdrop = info?.backdrop,
                    detail = true, onSettled = { coverSettled = true })
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 80.dp, vertical = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("影片详情", 22, Mint, true)
                if (history != null) Label(history.watched, 21, Color(0xffd4e1e6), modifier = Modifier.padding(start = 24.dp))
            }
            HeroText(film.copy(rating = info?.rating?.takeIf { it.isNotBlank() }?.let { "TMDB $it" } ?: film.rating,
                info = info?.facts?.takeIf { it.isNotEmpty() } ?: selected?.film?.info?.ifBlank { film.info } ?: film.info,
                intro = summary), detail = true)
            Spacer(Modifier.height(20.dp))
            Row(Modifier.offset(x = (-7).dp)) {
                val waiting = count == 0 && loadingSources
                val playLabel = when {
                    waiting -> "正在加载"
                    count == 0 -> "重新加载"
                    progress.finished(chosen) -> "▶  重新播放"
                    progress.resume(chosen) > 0 -> "▶  继续播放"
                    count == 1 -> "▶  立即播放"
                    else -> "▶  播放第 $chosen 集"
                }
                Action(playLabel, Modifier.width(232.dp).focusRequester(first).focusProperties {
                    down = sourceButton
                }, loading = waiting) {
                    // Keep focus on the same button while loading. Never queue a click.
                    when {
                        count > 0 -> play(chosen)
                        !loadingSources -> reloadSources()
                        else -> Unit
                    }
                }
                Action(if (saved) "★  已收藏" else "☆  收藏", Modifier.focusProperties { down = sourceButton }, onClick = { toggle(selected) })
                if (showDetails && (info != null || summary.isNotBlank())) {
                    Action(if (info == null) "全片简介" else "影片资料",
                        Modifier.focusRequester(summaryButton).focusProperties { down = sourceButton }) {
                        panel = "简介"
                    }
                }
            }
            Box(Modifier.height(78.dp).width(976.dp),contentAlignment=Alignment.CenterStart) {
                info?.people?.takeIf { it.isNotEmpty() }?.let { people ->
                    Label(people.take(5).joinToString("    ·    ") { it.name },21,Muted)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(.14f)))
            Spacer(Modifier.height(10.dp))
            val sort = remember { FocusRequester() }
            val episodeEntry = remember { FocusRequester() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShelfTitle("播放来源", 27)
                Spacer(Modifier.width(20.dp))
                Action(selected?.name?.take(22) ?: "全部来源", Modifier.focusRequester(sourceButton).focusProperties {
                    up = first
                    if (count > 1) {
                        down = episodeEntry
                        right = sort
                    }
                }, true, true, keycap = true) {
                    panel = "播放来源"
                }
                if (selected != null) {
                    Spacer(Modifier.width(12.dp))
                    val speed = timing.label(selected, chosen)
                    Label(speed, 20, if (speed.endsWith("ms") || speed == "已播放") Mint else Muted)
                }
                Spacer(Modifier.width(24.dp))
                if (!failed) Label(sourceMessage, 20, Muted, modifier = Modifier.weight(1f))
                entries.singleOrNull()?.takeIf { it.isNotBlank() && it !in listOf("1", "第 1 集", "第1集") }?.let {
                    Label(it, 20, Muted, modifier = Modifier.widthIn(max = 340.dp)
                        .background(Color.White.copy(.07f), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
            if (failed) FailureNotice(sourceMessage)
            if (count > 1) {
                val position = if (reverse) count - chosen else chosen - 1
                val page = (if (offset < 0) position / 24 else offset).coerceAtMost((count - 1) / 24)
                val base = page * 24
                val targets = remember { List(24) { FocusRequester() } }
                val entryIndex = if (position / 24 == page) position else base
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
                val shown = if (highlighted in base until minOf(base + 24, count)) number(highlighted) else chosen
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ShelfTitle("选集", 27)
                    Spacer(Modifier.width(18.dp))
                    Label("$count 集", 21, Muted)
                    Spacer(Modifier.weight(1f))
                    if (progress.watched(shown)) {
                        Label(if (progress.finished(shown)) "第 $shown 集 · 已看完" else
                            "第 $shown 集 · 观看中  ${clock(progress.resume(shown))}", 21, Mint)
                        Spacer(Modifier.width(24.dp))
                    }
                    Action(if (reverse) "↓ 倒序" else "↑ 正序", Modifier.focusRequester(sort).focusProperties { up = sourceButton; left = sourceButton; down = episodeEntry }, compact = true) {
                        reverse = !reverse
                        offset = -1
                    }
                    if (count > 24) Label("${number(base)} – ${number(minOf(base + 23, count - 1))}", 20, Muted)
                }
                (base until minOf(base + 24, count)).chunked(12).forEach { row ->
                    Row {
                        row.forEach { index ->
                            val episodeNumber = number(index)
                            val target = Modifier.width(120.dp).focusRequester(targets[index % 24])
                                .then(if (index == entryIndex) Modifier.focusRequester(episodeEntry) else Modifier)
                                .focusProperties { if (index < 12) up = sourceButton }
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
                                selected = episodeNumber == chosen, keycap = true,
                                watched = episodeNumber != chosen && progress.watched(episodeNumber),
                                finished = progress.finished(episodeNumber)) {
                                resumeGrid = true
                                play(episodeNumber)
                            }
                        }
                    }
                }
                val caption = episodeData.episodeCaption(shown, entries[shown - 1])
                if (caption.replace(" ", "") !in setOf("$shown", "第${shown}集")) {
                    Label(caption, 21, Muted, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
                }
            }
        }
        if (panel == "播放来源") {
            SourcePanel(choices, selected?.key, chosen, timing, ::closePanel, loadingSources,
                sourceMessage, retry = ::reloadSources) { source ->
                manual = source.key
                direct = source
                episode = episode.coerceIn(1,source.episodes.size)
                offset = -1
                choice.save(source, episode)
                closePanel()
            }
        } else if (panel == "简介") {
            val screenDensity = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.ui.window.Dialog(onDismissRequest = { closePanel() },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides screenDensity) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                        val start = remember { FocusRequester() }
                        Column(Modifier.focusRequester(start).width(730.dp).fillMaxHeight().background(Night)
                            .padding(42.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Label(panel, 32, bold = true)
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                summary.chunked(220).forEach { paragraph ->
                                    Text(paragraph, color = Color.White, fontSize = 25.sp, lineHeight = 42.sp,
                                        modifier = Modifier.focusable())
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
