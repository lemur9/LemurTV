package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import io.github.lemur9.lemurtv.data.*
import io.github.lemur9.lemurtv.data.year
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
            AppExitGuard {
                val catalog = account.catalog
                if (catalog == null || account.busy) {
                    Login(account)
                } else key(account.scope) {
                    PosterProvider(account.searchService()?.api) { Browse(account, catalog) }
                }
            }
        }
    }
}

@Composable
private fun Browse(account: Account, catalog: Catalog) {
    val bucket = account.scope
    val scope = rememberCoroutineScope()
    val local = LocalContext.current.getSharedPreferences("browse-" + android.util.Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(bucket.toByteArray()), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE
    ), 0)
    val search = remember { SearchState(checkNotNull(account.searchService()), local, scope, account::sessionExpired) }
    val sync = account.sync ?: return
    // Own the deadline above the page so opening details cannot cancel a deletion.
    var pending by remember(sync) { mutableStateOf<HistoryBatch?>(null) }
    var pendingFavorites by remember(sync) { mutableStateOf<HistoryBatch?>(null) }
    val batch = pending
    if (batch != null) LaunchedEffect(batch) {
        kotlinx.coroutines.delay(batch.deadline - android.os.SystemClock.uptimeMillis())
        if (pending === batch) {
            val unchanged = batch.unchanged(sync.history.films)
            if (unchanged.isNotEmpty()) sync.removeHistory(unchanged)
            pending = null
        }
    }
    val favoritesBatch = pendingFavorites
    if (favoritesBatch != null) LaunchedEffect(favoritesBatch) {
        kotlinx.coroutines.delay(favoritesBatch.deadline - android.os.SystemClock.uptimeMillis())
        if (pendingFavorites === favoritesBatch) {
            val removed = favoritesBatch.unchanged(sync.favorites.films)
            if (removed.isNotEmpty()) sync.favorites.remove(removed)
            pendingFavorites = null
        }
    }
    val allFavorites = sync.favorites.films
    val library = remember(allFavorites, favoritesBatch) {
        val hidden = favoritesBatch?.films.orEmpty().map { it.libraryKey() }.toSet()
        allFavorites.filterNot { it.libraryKey() in hidden }
    }
    val savedKeys = remember(library) { library.map { it.libraryKey() }.toSet() }
    fun saved(item: Film) = item.libraryKey() in savedKeys
    fun toggle(item: Film, source: Source? = null) {
        if (favoritesBatch != null && favoritesBatch.films.any { it.libraryKey() == item.libraryKey() }) {
            pendingFavorites = favoritesBatch.restoreFavorite(item)
        } else sync.toggle(item, source)
    }
    var page by rememberSaveable { mutableStateOf("首页") }
    var returnTab by rememberSaveable { mutableStateOf<String?>(null) }
    var film by remember { mutableStateOf<Film?>(null) }
    val trail = remember { mutableStateListOf<Film>() }
    val holder = rememberSaveableStateHolder()
    fun back() {
        if (film != null) film = trail.removeLastOrNull()
        else {
            if (page == "搜索") {
                search.leaveSearch()
                search.reset()
                search.input.edit { replace(0, length, "") }
                holder.removeState("搜索")
            }
            returnTab = page.takeIf { it == "搜索" || it == "设置" }
            page = "首页"
        }
    }
    BackHandler(film != null || page != "首页", ::back)
    val owner = LocalContext.current as androidx.lifecycle.LifecycleOwner
    DisposableEffect(owner, sync) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) sync.history.request()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(film == null, sync, page) {
        if (film == null) {
            var cycle = 0
            while (true) {
                kotlinx.coroutines.delay(15000)
                if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    if (++cycle % 2 == 0) sync.refresh() else sync.history.request()
                }
            }
        }
    }
    LaunchedEffect(page, search.service) {
        if (page != "设置" && Services["tmdbMode"] == FOLLOW_SITE) search.service.api.tmdb.detect()
    }
    val discovery = remember(page, search.service) {
        if (page in io.github.lemur9.lemurtv.data.channels) search.service.let {
            DiscoveryState(page, it.api, account.cache, account.scope, { sync.history.films }, account::sessionExpired)
        } else null
    }
    val lastRead = sync.history.lastRead
    var lastSuccess by remember(sync) { mutableLongStateOf(lastRead) }
    LaunchedEffect(lastRead) {
        if (lastSuccess == lastRead) return@LaunchedEffect
        lastSuccess = lastRead
        if (film == null) {
            discovery?.recover()
            if (page == "首页" && catalog.missing.isNotEmpty()) {
                account.recoverHome()
            }
        }
    }
    val target = film
    if (target != null) {
        val record = catalog.rows["继续观看"].orEmpty().find {
            it.id == target.id || (it.titleKey() == target.titleKey() &&
                it.year().isNotEmpty() && it.year() == target.year())
        }
        key(target.id) {
            Detail(target, record, sync, search, local, saved(target), { toggle(target, it) },
                account::sessionExpired) { next ->
                if (target.id != next.id) {
                    if (trail.size >= 12) trail.removeAt(0)
                    trail.add(target)
                    film = next
                }
            }
        }
    } else holder.SaveableStateProvider(page) {
        when (page) {
            "首页", "我的", "全部记录" -> Box(Modifier.fillMaxSize()) {
                val hidden = batch?.films.orEmpty()
                val visible = remember(catalog, batch) { catalog.withoutPending(hidden) }
                val hiddenFavorites = favoritesBatch?.films.orEmpty()
                fun deadline() = android.os.SystemClock.uptimeMillis() + UndoMillis
                val actions = RecentActions(::saved, { toggle(it) },
                    unfavorite = { pendingFavorites = HistoryBatch(hiddenFavorites + it, deadline(), favorites = true) },
                    remove = { pending = HistoryBatch(hidden + it, deadline()) })
                val undo: (() -> Unit)? = if (batch == null) null else ({ pending = null })
                if (page == "首页") {
                    Home(visible, returnTab, { returnTab = null }, account::retry, ::saved, { toggle(it) },
                        { page = it }, { film = it }, actions, undo)
                    if (batch != null) HistoryUndo(batch)
                } else {
                    Profile(account, sync, page == "全部记录", library,
                        visible.rows["继续观看"].orEmpty(), { page = it }, { film = it }, actions, batch, favoritesBatch) { history ->
                        if (history) pending = null else pendingFavorites = null
                    }
                }
            }
            "搜索" -> SearchPage(search, catalog, { film = it }) { tab ->
                back()
                if (tab != "首页") { returnTab = null; page = tab }
            }
            "设置" -> SettingsCenter(account, search, ::back) { page = it }
            else -> if (discovery != null) DiscoveryScreen(discovery, { page = it }, { film = it })
            else Library(catalog, page, { film = it })
        }
    }
}

@Composable
private fun Library(catalog: Catalog, page: String, open: (Film) -> Unit) {
    val items = when (page) {
        "纪录片" -> catalog.rows["纪录片"].orEmpty()
        else -> catalog.rows["热门$page"].orEmpty()
    }
    val first = remember { FocusRequester() }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = items.firstOrNull { it.id == last } ?: items.firstOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(80.dp),
        verticalArrangement = Arrangement.spacedBy(36.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Label(page, 42, bold = true)
            Spacer(Modifier.width(24.dp))
            Label("共 ${items.size} 部", 22, Muted)
        }
        if (items.isEmpty()) {
            EmptyState("此栏目尚未接入内容")
        }
        items.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                row.forEach { film ->
                    val focus = if (film == selected) Modifier.focusRequester(first) else Modifier
                    FilmCard(film, false, focus.onFocusChanged {
                        if (it.isFocused) last = film.id
                    }) { open(film) }
                }
            }
        }
    }
    LaunchedEffect(selected?.id) { if (selected != null) first.requestFocus() }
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
