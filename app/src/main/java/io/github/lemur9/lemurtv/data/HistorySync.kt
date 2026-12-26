package io.github.lemur9.lemurtv.data

import android.content.Context
import android.util.Base64
import io.github.lemur9.lemurtv.Film
import io.github.lemur9.lemurtv.savedCards
import kotlinx.coroutines.*
import org.json.JSONObject
import java.security.MessageDigest

internal class HistorySync(
    context: Context, account: String, private val api: MoonApi, parent: CoroutineScope,
    private val expired: () -> Unit, publish: (List<Film>) -> Unit
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val hash = MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
    private val bucket = hash.joinToString("") { "%02x".format(it) }
    private val home = HomeRepository(api)
    private val local = context.getSharedPreferences("browse-" + Base64.encodeToString(hash,
        Base64.NO_WRAP or Base64.URL_SAFE), 0)
    val history = CloudShelf(context, bucket, "playrecords", api, scope, expired,
        { home.parseRecords(it, grouped = false) }, publish)
    val favorites = CloudShelf(context, bucket, "favorites", api, scope, expired, ::parseFavorites) {}
    val status get() = history.status
    private var migrating = false

    init {
        val library = context.getSharedPreferences("library", 0)
        val old = library.getStringSet(account, emptySet()).orEmpty()
        migrating = true
        scope.launch {
            try {
                favorites.refresh()
                if (old.isNotEmpty()) {
                    val cards = savedCards(local, old)
                    val known = favorites.films.map { it.libraryKey() }.toMutableSet()
                    val additions = cards.filter { known.add(it.libraryKey()) }.associate {
                        favorite(it, null, System.currentTimeMillis())
                    }.filterKeys { !favorites.contains(it) }
                    favorites.change(additions)
                    library.edit().putStringSet(account, old - cards.map { it.id }.toSet()).apply()
                }
            } catch (_: Expired) { expired() }
            finally { migrating = false }
        }
    }

    private fun parseFavorites(json: JSONObject): List<Film> = json.keys().asSequence().mapNotNull { key ->
        val row = json.optJSONObject(key) ?: return@mapNotNull null
        if ('+' !in key || row.optString("origin") == "live") return@mapNotNull null
        val year = row.optString("year").takeIf { it != "null" }.orEmpty()
        val name = row.optString("title").withoutYear(year).ifBlank { return@mapNotNull null }
        val info = listOf(year, row.optString("source_name")).filter { it.isNotBlank() }.joinToString("    ·    ")
        Film(0, name, row.optString("rate"), info, "", id = "favorite:$key",
            poster = home.cover(row.optString("cover")),
            searchTitle = row.optString("search_title").takeUnless { it == "null" || it.isBlank() } ?: name,
            savedAt = row.optLong("save_time"))
    }.toList()

    private fun favorite(film: Film, source: Source?, time: Long): Pair<String, JSONObject> {
        val origin = film.id.substringBefore(':')
        val id = film.id.substringAfter(':')
        val key = source?.key ?: when (origin) {
            "record", "favorite" -> id
            "douban" -> "douban+$id"
            "bgm" -> "bangumi+$id"
            else -> "search+$id"
        }
        val label = source?.name ?: when (origin) {
            "douban" -> "豆瓣"
            "bgm" -> "Bangumi"
            "record" -> film.intro
            else -> "搜索"
        }
        return key to JSONObject().put("title", film.name.withoutYear(film.year()))
            .put("year", film.year()).put("cover", film.poster.orEmpty()).put("rate", film.rating)
            .put("source_name", label).put("search_title", film.searchTitle)
            .put("total_episodes", source?.episodes?.size ?: 1).put("save_time", time)
            .put("origin", if (source == null && origin == "douban") "douban" else "vod")
    }

    fun toggle(film: Film, source: Source?) {
        if (favorites.films.any { it.libraryKey() == film.libraryKey() }) favorites.remove(listOf(film))
        else favorites.change(mapOf(favorite(film, source, System.currentTimeMillis())))
    }

    fun refresh() {
        history.request()
        if (!migrating) favorites.request()
    }

    fun removeHistory(selected: List<Film>) {
        val edit = local.edit()
        for (film in selected) {
            for (record in history.recordsFor(film) + film) {
                val slot = local.getString("choiceSlot:${record.id}", null) ?: record.id
                edit.remove("episodes:$slot").remove("episode:choice:$slot")
            }
        }
        edit.apply()
        history.remove(selected)
    }

    fun close() = scope.cancel()

    fun save(source: Source, episode: Int, position: Long, duration: Long, savedAt: Long, points: Map<Int, EpisodePoint>) {
        if (!scope.isActive || duration <= 0 || position < 1000) return
        val film = source.film
        val title = film.name.withoutYear(film.year())
        val record = JSONObject()
            .put("title", title).put("year", film.year()).put("cover", film.poster)
            .put("source_name", source.name).put("search_title", film.searchTitle.withoutYear(film.year()))
            .put("index", episode).put("total_episodes", source.episodes.size)
            .put("play_time", position.coerceAtMost(duration) / 1000).put("total_time", duration / 1000)
            .put("save_time", savedAt).put("origin", "vod")
        if (source.episodes.size > 1) record.put(EPISODES, points.encodePoints())
        history.change(mapOf(source.key to record))
    }
}
