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
                    if (catalog.preview) WithPreviewArt { Browse(account, catalog) }
                    else PosterProvider(account.searchService()?.api) { Browse(account, catalog) }
                }
            }
        }
    }
}

@Composable
private fun Browse(account: Account, catalog: Catalog) {
    val prefs = LocalContext.current.getSharedPreferences(if (catalog.preview) "preview" else "library", 0)
    val bucket = if (catalog.preview) "favorites" else account.scope
    var favorites by remember {
        val saved = prefs.getStringSet(bucket, emptySet()).orEmpty()
        mutableStateOf(saved.map {
            if (catalog.preview && !it.startsWith("preview:")) "preview:$it" else it
        }.toSet())
    }
    val scope = rememberCoroutineScope()
    val local = LocalContext.current.getSharedPreferences("browse-" + android.util.Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(bucket.toByteArray()), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE
    ), 0)
    val search = remember { SearchState(account.searchService(), local, scope, account::sessionExpired) }
    val sync = account.sync
    val library = sync?.favorites?.films ?: catalog.all.filter { it.id in favorites }
    val savedKeys = remember(library) { library.map { it.libraryKey() }.toSet() }
    fun saved(item: Film) = if (sync == null) item.id in favorites else item.libraryKey() in savedKeys
    fun toggle(item: Film, source: Source? = null) {
        if (sync != null) return sync.toggle(item, source)
        favorites = if (item.id in favorites) favorites - item.id else favorites + item.id
        prefs.edit().putStringSet(bucket, favorites).apply()
    }
    var page by rememberSaveable { mutableStateOf("首页") }
    var returnTab by rememberSaveable { mutableStateOf<String?>(null) }
    var film by remember { mutableStateOf<Film?>(null) }
    val holder = rememberSaveableStateHolder()
    fun back() {
        if (film != null) film = null
        else {
            if (page == "搜索") {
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
    DisposableEffect(owner, account.sync) {
        val sync = account.sync
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) sync?.history?.request()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(film == null, account.sync, page) {
        val sync = account.sync ?: return@LaunchedEffect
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
    val discovery = remember(page, search.service) {
        if (page in io.github.lemur9.lemurtv.data.channels) search.service?.let {
            DiscoveryState(page, it.api, account::sessionExpired)
        } else null
    }
    val target = film
    if (target != null) {
        val record = catalog.rows["继续观看"].orEmpty().find {
            it.id == target.id || (it.titleKey() == target.titleKey() &&
                it.year().isNotEmpty() && it.year() == target.year())
        }
        Detail(target, record, account.sync, search, local, saved(target), { toggle(target, it) },
            account::sessionExpired)
    } else holder.SaveableStateProvider(page) {
        when (page) {
            "首页" -> Home(catalog, returnTab, { returnTab = null }, account::retry, ::saved, { toggle(it) }, { page = it }, { film = it })
            "我的", "全部记录" -> Profile(account, page == "全部记录", library,
                catalog.rows["继续观看"].orEmpty(), { page = it }, { film = it }) { removed ->
                    favorites = favorites - removed.map { it.id }.toSet()
                    prefs.edit().putStringSet(bucket, favorites).apply()
                }
            "搜索" -> SearchPage(search, catalog, { film = it }) { tab ->
                back()
                if (tab != "首页") { returnTab = null; page = tab }
            }
            "设置" -> SettingsCenter(account, catalog, search, ::back) { page = it }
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
