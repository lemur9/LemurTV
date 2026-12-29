package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.diagnostic
import android.content.Context
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Film
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal fun Film.libraryKey() = titleKey() to year()

/** Main-thread owner. A pending value always overlays the last server snapshot. */
internal class CloudShelf(
    context: Context, bucket: String, private val path: String, private val api: MoonApi,
    private val scope: CoroutineScope, private val expired: () -> Unit,
    private val decode: (JSONObject) -> List<Film>, private val publish: (List<Film>) -> Unit
) {
    private val cache = context.getSharedPreferences("$path-cache-$bucket", 0)
    private val queue = context.getSharedPreferences(
        if (path == "playrecords") "progress-$bucket" else "favorites-out-$bucket", 0)
    private val lock = Mutex()
    private var writer: Job? = null
    private var retry: Job? = null
    var lastRead by mutableLongStateOf(0L)
        private set

    private fun retryHistory() {
        if (path != "playrecords" || retry?.isActive == true || pending().isEmpty()) return
        retry = scope.launch {
            for (wait in listOf(3000L, 10000L, 30000L)) {
                delay(wait)
                if (pending().isEmpty()) break
                try { refresh() } catch (_: Expired) { expired(); break }
                if (pending().isEmpty()) break
            }
        }
    }

    private fun combine(local: JSONObject, remote: JSONObject?): JSONObject {
        if (path != "playrecords" || remote == null || deleted(local) || !local.has(EPISODES)) return local
        val merged = remote.episodePoints().toMutableMap()
        for ((number, point) in local.episodePoints()) {
            if (point.saved >= (merged[number]?.saved ?: -1L)) merged[number] = point
        }
        val total = maxOf(local.optInt("total_episodes", 1), remote.optInt("total_episodes", 1))
        return local.put("total_episodes", total).withPoints(merged)
    }
    private var loaded = false
    private var entries = emptyMap<String, Film>()
    var films by mutableStateOf(emptyList<Film>())
        private set
    var status by mutableStateOf("等待同步")
        private set

    suspend fun restore() {
        if (loaded || entries.isNotEmpty()) return
        val restored = withContext(Dispatchers.IO) {
            val snapshot = JSONObject()
            for ((key, raw) in cache.all + pending()) {
                val item = runCatching { JSONObject(raw as String) }.getOrNull() ?: continue
                if (!deleted(item)) snapshot.put(key, item)
            }
            if (snapshot.length() > 0) decodeMap(snapshot) else emptyMap()
        }
        if (!loaded && entries.isEmpty() && restored.isNotEmpty()) show(restored)
    }

    private fun pending() = queue.all.mapValues { it.value as String }
    private fun deleted(row: JSONObject) = row.optBoolean("_removed")

    private fun show(values: Map<String, Film>) {
        entries = values
        films = values.values.sortedByDescending { it.savedAt }.distinctBy { it.libraryKey() }
        publish(films)
    }

    private fun decodeMap(json: JSONObject): Map<String, Film> =
        decode(json).associateBy { it.id.substringAfter(':') }

    fun change(values: Map<String, JSONObject>) {
        if (values.isEmpty() || !scope.isActive) return
        val edit = queue.edit()
        val visible = entries.toMutableMap()
        values.forEach { (key, incoming) ->
            val previous = if (path == "playrecords") queue.getString(key, null) ?: cache.getString(key, null) else null
            val value = combine(incoming, previous?.let { runCatching { JSONObject(it) }.getOrNull() })
            edit.putString(key, value.toString())
            if (deleted(value)) visible.remove(key)
            else visible.putAll(decodeMap(JSONObject().put(key, value)))
        }
        edit.apply()
        show(visible)
        status = "同步中"
        if (writer?.isActive != true) writer = scope.launch {
            try {
                val stale = path == "playrecords" && android.os.SystemClock.elapsedRealtime() - lastRead >= 60000
                if (!loaded || stale) refresh() else lock.withLock { flush() }
            } catch (_: Expired) { expired() }
        }
    }

    fun recordsFor(film: Film): List<Film> = entries.values.filter {
        it.id == film.id || (film.year().isNotEmpty() && it.libraryKey() == film.libraryKey())
    }

    fun contains(key: String) = entries.containsKey(key) || queue.contains(key)

    fun remove(selected: List<Film>) {
        val groups = selected.map { it.libraryKey() }.toSet()
        val mark = JSONObject().put("_removed", true).put("save_time", System.currentTimeMillis())
        change(entries.filterValues { it.libraryKey() in groups }.mapValues { mark })
    }

    private suspend fun flush() {
        var failed = false
        val attempted = mutableMapOf<String, String>()
        while (scope.isActive) {
            val batch = pending().filter { (key, raw) -> attempted[key] != raw }
            if (batch.isEmpty()) break
            for ((key, raw) in batch) {
                currentCoroutineContext().ensureActive()
                if (queue.getString(key, null) != raw) continue
                attempted[key] = raw
                val row = JSONObject(raw).takeUnless(::deleted)
                try {
                    api.writeLibrary(path, key, row)
                    currentCoroutineContext().ensureActive()
                    cache.edit().putString(key, row?.toString()).apply()
                    if (queue.getString(key, null) == raw) queue.edit().remove(key).apply()
                } catch (e: CancellationException) { throw e }
                catch (_: Expired) { expired(); return }
                catch (_: Exception) { failed = true }
            }
        }
        failed = failed && pending().isNotEmpty()
        if (failed) retryHistory()
        loaded = !failed
        status = if (failed) "本地已保存 · 待同步" else "已同步"
    }

    suspend fun refresh() = lock.withLock {
        status = "同步中"
        try {
            val response = api.get(path)
            currentCoroutineContext().ensureActive()
            val root = response.optJSONObject("data") ?: response
            val remote = root.optJSONObject(path) ?: root.optJSONObject(if (path == "favorites") "items" else "records") ?: root
            require(!response.has("error") && response.optBoolean("success", true))
            require(remote.length() == 0 || remote.keys().asSequence().any {
                '+' in it && remote.optJSONObject(it) != null
            })
            if (path == "playrecords") {
                val ledgers = remote.keys().asSequence().mapNotNull { remote.optJSONObject(it)?.optJSONObject(EPISODES) }.toList()
                diagnostic { android.util.Log.d("LemurHistory", "remote ledgers=${ledgers.size} points=${ledgers.sumOf { it.length() }} cleared=${ledgers.sumOf { map -> map.keys().asSequence().count { map.optJSONObject(it)?.optLong("time") == 0L } }}") }
            }
            lastRead = android.os.SystemClock.elapsedRealtime()
            val snapshot = cache.edit().clear()
            for (key in remote.keys()) {
                remote.optJSONObject(key)?.let { snapshot.putString(key, it.toString()) }
            }
            snapshot.apply()
            for ((key, raw) in pending()) {
                val local = JSONObject(raw)
                val other = remote.optJSONObject(key)
                if (path == "playrecords" && other != null && !deleted(local) && local.has(EPISODES)) {
                    val updated = combine(local, other)
                    queue.edit().putString(key, updated.toString()).apply()
                    if (deleted(updated)) remote.remove(key) else remote.put(key, updated)
                } else if ((other == null && deleted(local)) ||
                    (other != null && other.optLong("save_time") > local.optLong("save_time"))) {
                    queue.edit().remove(key).apply()
                } else if (deleted(local)) remote.remove(key) else remote.put(key, local)
            }
            show(decodeMap(remote))
            loaded = true
            flush()
        } catch (e: CancellationException) { throw e }
        catch (e: Expired) { throw e }
        catch (_: Exception) {
            loaded = false
            retryHistory()
            val fallback = JSONObject()
            for ((key, raw) in cache.all + pending()) {
                val item = JSONObject(raw as String)
                if (!deleted(item)) fallback.put(key, item)
            }
            show(decodeMap(fallback))
            status = if (pending().isEmpty()) "同步失败" else "本地已保存 · 待同步"
        }
    }

    fun request() {
        if (!lock.isLocked) scope.launch {
            try { refresh() } catch (_: Expired) { expired() }
        }
    }
}
