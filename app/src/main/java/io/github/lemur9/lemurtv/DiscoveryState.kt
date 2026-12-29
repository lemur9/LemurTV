package io.github.lemur9.lemurtv

import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*

internal const val COLUMNS = 7

internal class DiscoveryState(channel: String, api: MoonApi, private val cache: HomeCache, private val owner: String,
                              private val history: () -> List<Film>, private val expired: () -> Unit) {
    private val repository = DiscoveryRepository(api)
    var query by mutableStateOf(Discovery(channel))
        private set
    var films by mutableStateOf(emptyList<Film>())
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var end by mutableStateOf(false)
        private set
    private var start = 0
    var request by mutableIntStateOf(0)
        private set
    var row by mutableIntStateOf(0)
    var primary by mutableIntStateOf(sectionsFor(channel).indexOf(query.section))
    var secondary by mutableIntStateOf(query.quickOptions.indexOf(query.quick).coerceAtLeast(0))
    var index by mutableIntStateOf(0)
    var top by mutableIntStateOf(0)

    fun select(next: Discovery) {
        if (next == query) return
        query = next
        allowRecovery = true
        temporaryFailure = false
        secondary = next.quickOptions.indexOf(next.quick).coerceAtLeast(0)
        index = 0
        top = 0
        films = emptyList()
        start = 0
        error = ""
        end = false
        request++
    }

    private var allowRecovery = true
    private var temporaryFailure = false

    fun recover() {
        if (temporaryFailure && allowRecovery && error.isNotEmpty() && !busy && !end) {
            allowRecovery = false
            request++
        }
    }

    fun more() {
        if (!busy && !end) { allowRecovery = true; request++ }
    }

    fun move(target: Int) {
        if (films.isEmpty()) return
        index = target.coerceIn(films.indices)
        top = top.coerceIn(maxOf(0,index/COLUMNS-1),index/COLUMNS)
        if (index >= films.size - COLUMNS*2 && error.isEmpty()) more()
    }

    suspend fun fetch() {
        if (end || (films.isNotEmpty() && index < films.size-COLUMNS*2 && error.isBlank())) return
        val filter = query
        val version = request
        busy = true
        error = ""
        try {
            delay(100)
            var emptyWindows = 0
            do {
                val recent = if (filter.section=="TMDB" && filter.quick=="为你推荐") history() else emptyList()
                val offset = start
                suspend fun loadPage() = withContext(Dispatchers.IO) {
                    cache.page(owner, filter, offset) {
                        if (filter.section=="TMDB") Tmdb.browse(filter,offset,recent)
                        else repository.page(filter,offset)
                    }
                }
                val batch = if (films.isEmpty()) {
                    withTimeoutOrNull(8_000L) { loadPage() } ?: throw ApiFailure("片单加载超时")
                } else loadPage()
                currentCoroutineContext().ensureActive()
                if (version != request) return
                allowRecovery = true
                temporaryFailure = false
                val known = films.mapTo(hashSetOf()) { it.id }
                val extra = batch.films.filter { it.id !in known }
                diagnostic { android.util.Log.i("LemurBrowse", "${filter.channel}/${filter.section}/${filter.quick} filters=${filter.filters} start=$start raw=${batch.count} added=${extra.size}") }
                start += WINDOW
                films = films + extra
                end = filter.calendar || batch.count == 0
                if (end) break
                if (extra.isEmpty()) emptyWindows++ else {
                    emptyWindows = 0
                    if (films.size >= COLUMNS*2) break
                }
            } while (emptyWindows < 2)
            if (emptyWindows == 2) end = true
        } catch (e: CancellationException) { throw e }
        catch (_: Expired) { expired() }
        catch (e: Exception) {
            if (version != request) return
            temporaryFailure = if (e is ApiFailure) e.status in 500..599 || e.reason == "片单加载超时"
                else e is java.io.IOException && e !is javax.net.ssl.SSLException
            error = (e as? ApiFailure)?.reason ?: "片单加载失败"
            android.util.Log.w("LemurBrowse", "${filter.section} ${e.javaClass.simpleName} $error")
        } finally {
            busy = false
        }
    }
}
