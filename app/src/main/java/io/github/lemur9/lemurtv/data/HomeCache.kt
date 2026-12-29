package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.diagnostic
import android.content.Context
import io.github.lemur9.lemurtv.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

private const val TTL = 15 * 60_000L
private fun fresh(at: Long) = System.currentTimeMillis() - at in 0L until TTL

private fun encode(films: List<Film>) = JSONArray(films.map { f ->
    JSONObject().put("id", f.id).put("name", f.name).put("info", f.info)
        .put("rating", f.rating).put("intro", f.intro).put("poster", f.poster)
        .put("hint", f.resultHint)
})

private fun decode(list: JSONArray) = List(list.length()) { i ->
    val f = list.getJSONObject(i)
    Film(f.getString("name"), f.optString("rating"), f.optString("info"), f.optString("intro"),
        id = f.getString("id"), poster = f.optString("poster").ifBlank { null }, resultHint = f.optString("hint"))
}

/** Only public cards. Never store viewing history or playback URLs. */
internal class HomeCache(context: Context) {
    private val store = SessionStore(context, "home-cards")
    private fun identity(scope: String) = JSONArray(listOf(scope, Services["dataRoute"], Services["douban"],
        Services["imageRoute"], Services["image"], Services["direct"], Services["cdn"])).toString()

    private fun validRows(owner: String): JSONObject {
        val saved = store.read()?.takeIf { it.account == owner } ?: return JSONObject()
        val data = JSONObject(saved.cookie)
        val rows = data.getJSONObject("rows")
        val valid = JSONObject()
        for (name in rows.keys()) {
            val row = rows.optJSONObject(name) ?: JSONObject().put("at", data.optLong("at"))
                .put("films", rows.getJSONArray(name))
            if (fresh(row.optLong("at"))) valid.put(name, row)
        }
        return valid
    }

    @Synchronized
    fun read(scope: String): Map<String,List<Film>> = runCatching {
        val rows = validRows(identity(scope))
        rows.keys().asSequence().associateWith { decode(rows.getJSONObject(it).getJSONArray("films")) }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun save(scope: String, rows: Map<String,List<Film>>) {
        val owner = identity(scope)
        val output = runCatching { validRows(owner) }.getOrDefault(JSONObject())
        rows.forEach { (name, films) ->
            if (name == "继续观看") return@forEach
            if (films.isEmpty()) output.remove(name)
            else output.put(name, JSONObject().put("at", System.currentTimeMillis()).put("films", encode(films.take(WINDOW))))
        }
        store.save(Session("recommendations", JSONObject().put("rows", output).toString(), owner))
    }

    // Fixed slots bound disk use. Compare the complete identity after every lookup.
    private val pages = Array(32) { SessionStore(context, "discovery-page-$it") }
    @Volatile private var generation = 0
    suspend fun page(scope: String, query: Discovery, offset: Int, fetch: suspend () -> DiscoveryPage): DiscoveryPage {
        if (query.quick == "为你推荐") return fetch()
        val version = generation
        val key = JSONArray(listOf(identity(scope), query.channel, query.section, query.quick,
            query.filters.toSortedMap(), offset, WINDOW, Services["scheduleMode"], Services["schedule"],
            Services["bgm"], Services["bgmRoute"], Services["bgmImage"], Services["bgmCdn"],
            Services["tmdbMode"], Services["tmdb"], Services["tmdbImage"], if (query.calendar) "calendar-v2:${java.time.LocalDate.now()}" else "")).toString()
        val slot = pages[(key.hashCode() xor (key.hashCode() ushr 16)) and 31]
        val cached = runCatching {
            val data = JSONObject(slot.read()?.takeIf { it.account == key }?.cookie ?: return@runCatching null)
            if (fresh(data.getLong("at"))) DiscoveryPage(decode(data.getJSONArray("films")), data.getInt("count")) else null
        }.getOrNull()
        if (cached != null && version == generation) {
            diagnostic { android.util.Log.d("LemurBrowse", "cache hit offset=$offset") }
            return cached
        }
        val result = fetch()
        currentCoroutineContext().ensureActive()
        if (result.films.isNotEmpty()) synchronized(this) {
            if (version == generation) runCatching {
                val data = JSONObject().put("at", System.currentTimeMillis()).put("count", result.count)
                    .put("films", encode(result.films))
                slot.save(Session("page", data.toString(), key))
            }
        }
        return result
    }

    @Synchronized
    fun clear() {
        generation++
        store.clear()
        pages.forEach { if (it.server.isNotEmpty()) it.clear() }
    }
}
