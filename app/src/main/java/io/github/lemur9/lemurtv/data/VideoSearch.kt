package io.github.lemur9.lemurtv.data

import android.text.Html
import io.github.lemur9.lemurtv.Film
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal fun String.normalTitle() = lowercase().filter { it.isLetterOrDigit() }
private val yearPattern = Regex("^(?:19|20)[0-9]{2}")
internal fun Film.year() = yearPattern.find(info)?.value.orEmpty()
internal fun String.withoutYear(year: String): String {
    if (year.isBlank() || !endsWith(year)) return this
    return removeSuffix(year).trim().ifEmpty { this }
}

internal fun Film.titleKey(): String {
    val base = name.normalTitle()
    val year = year()
    return if (year.isNotEmpty() && base.length > year.length) base.removeSuffix(year) else base
}

internal data class Source(
    val key: String,
    val name: String,
    val film: Film,
    val episodes: List<String>,
    val urls: List<String>,
    val description: String,
    val weight: Int,
    val douban: String,
    val kind: String
) {
    val group get() = listOf(film.titleKey(), film.year(), kind).joinToString("|")
    fun matches(target: Film): Boolean {
        if (key == target.id.removePrefix("record:")) return true
        if (target.id.startsWith("douban:") && douban.isNotEmpty()) return target.id == "douban:$douban"
        if (target.id.startsWith("search:")) return target.id == "search:$group"
        return film.titleKey() == target.titleKey() &&
            (film.year().isBlank() || target.year().isBlank() || target.year() == film.year()) &&
            !(target.info.endsWith("电影") && kind == "剧集") &&
            !(target.info.endsWith("剧集") && kind == "电影")
    }
}

internal data class Results(
    val sources: List<Source> = emptyList(), val done: Int = 0, val total: Int = 0,
    val failures: Int = 0, val loading: Boolean = true, val error: String = ""
) {
    fun cards(query: String): List<Film> = sources.groupBy { it.group }.map { (group, choices) ->
        val best = choices.maxBy { it.episodes.size }
        val hint = listOf(best.film.year(), best.kind, "${choices.size} 个来源")
            .filter(String::isNotEmpty).joinToString(" · ")
        val plain = choices.firstOrNull { it.film.name.normalTitle() == best.film.titleKey() } ?: best
        plain.film.copy(id = "search:$group", resultHint = hint)
    }.sortedWith(compareByDescending<Film> { it.titleKey() == query.normalTitle() }
        .thenByDescending { it.titleKey().startsWith(query.normalTitle()) }
        .thenByDescending { it.year() })
}

internal class VideoSearch(private val api: MoonApi) {
    private val images = HomeRepository(api)
    val searchLink get() = api.server + "/search"

    suspend fun recent(): List<String> {
        val list = api.get("searchhistory").getJSONArray("items")
        return List(list.length()) { list.optString(it).trim() }.filter(String::isNotBlank).distinct().take(7)
    }

    private fun parse(item: JSONObject): Source? {
        fun text(field: String) = item.optString(field).trim().takeUnless { it == "null" }.orEmpty()
        val source = text("source").ifEmpty { return null }
        val id = text("id").ifEmpty { return null }
        val key = "$source+$id"
        val title = text("title").ifEmpty { return null }
        val labels = item.optJSONArray("episodes_titles")
        val links = item.optJSONArray("episodes")
        val count = links?.length() ?: 0
        val urls = List(count) { index ->
            val raw = links?.optString(index).orEmpty().trim()
            when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> api.server + raw
                else -> raw
            }
        }
        val episodes = List(count) { index ->
            labels?.optString(index)?.takeIf { it.isNotBlank() } ?: "第 ${index + 1} 集"
        }
        val type = text("type_name")
        val kind = when {
            type.contains("动漫") || type.contains("动画") -> "动漫"
            type.contains("综艺") -> "综艺"
            type.contains("电影") || type.endsWith("片") -> "电影"
            type.contains("剧") || count > 1 -> "剧集"
            else -> "电影"
        }
        val description = Html.fromHtml(text("desc").take(6000), Html.FROM_HTML_MODE_COMPACT)
            .toString().trim().replace(Regex("\\s+"), " ")
        val info = listOf(text("year"), type.ifBlank { kind })
            .filter(String::isNotBlank).joinToString("    ·    ")
        val film = Film(0, title, "", info, description, id = "record:$key", poster = images.cover(text("poster")))
        return Source(key, text("source_name").ifBlank { source }, film, episodes, urls, description,
            item.optInt("weight"), text("douban_id").takeUnless { it == "0" }.orEmpty(), kind)
    }

    suspend fun detail(key: String): Source? = withContext(Dispatchers.Default) {
        val source = key.substringBefore('+')
        val id = key.substringAfter('+', "")
        if (id.isEmpty()) return@withContext null
        val item = api.get("detail", mapOf("source" to source, "id" to id))
        parse(item)?.takeIf { it.key == key }
    }

    fun find(query: String): Flow<Results> = channelFlow {
        val found = linkedMapOf<String, Source>()
        var total = 0
        var done = 0
        var failures = 0
        fun emitState(loading: Boolean, error: String = "") {
            trySend(Results(found.values.toList(), done, total, failures, loading, error))
        }
        fun append(message: JSONObject) {
            val list = message.optJSONArray("results") ?: return
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                if (item.optString("title").isBlank()) continue
                val source = parse(item) ?: continue
                found[source.key] = source
            }
        }
        val args = mapOf("q" to query)
        try {
            try {
                api.get("search/ws", args) { message ->
                    when (message.optString("type")) {
                        "start" -> total = message.optInt("totalSources")
                        "source_result" -> { append(message); done++ }
                        "source_error" -> { done++; failures++ }
                        "complete" -> done = message.optInt("completedSources", done)
                        else -> return@get
                    }
                    emitState(true)
                }
            } catch (e: ApiFailure) {
                if (e.status !in listOf(404, 405, 415)) throw e
                append(api.get("search", args))
            }
            emitState(false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Expired) {
            throw e
        } catch (e: Exception) {
            emitState(false, (e as? ApiFailure)?.reason ?: "搜索中断，请重试")
        }
    }.conflate().flowOn(Dispatchers.Default)
}
