package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.Film
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.picture
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

private fun JSONObject.text(field: String) = optString(field).takeUnless { it == "null" }.orEmpty().trim()

internal class HomeRepository(private val api: MoonApi) {
    internal fun cover(value: String): String {
        val address = when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> api.server + value
            else -> value
        }
        val url = address.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty()
        } ?: return ""
        return Services.picture(url.toString(), api.server, false)
    }

    private suspend fun category(kind: String, group: String, type: String, label: String): List<Film> {
        return DiscoveryRepository(api).chart(kind,group,type,label,0,WINDOW).films
    }

    fun parseRecords(records: JSONObject, grouped: Boolean = true): List<Film> {
        return records.keys().asSequence().mapNotNull { key ->
            val item = records.optJSONObject(key) ?: return@mapNotNull null
            if ('+' !in key || item.text("origin") == "live") return@mapNotNull null
            val year = item.text("year")
            val name = item.text("title").withoutYear(year).ifBlank { return@mapNotNull null }
            val total = item.optLong("total_time")
            val time = item.optLong("play_time").coerceAtLeast(0)
            val progress = if (total > 0) (time.toFloat() / total).coerceIn(0f, 1f) else 0f
            val episode = item.optInt("index").takeIf { it > 0 && item.optInt("total_episodes") > 1 }
            val points = item.episodePoints()
            val point = points[episode ?: 1] ?: EpisodePoint(time * 1000, total * 1000, item.optLong("save_time"))
            val elapsed = if (time < 60) "$time 秒" else "${time / 60} 分钟"
            val watched = (episode?.let { "第 $it 集 · " } ?: "") +
                if (point.finished) "已看完" else "观看中 · $elapsed"
            val film = Film(name, "", year, item.text("source_name"), progress, watched, episode,
                "record:$key", cover(item.text("cover")), searchTitle = item.text("search_title").withoutYear(year).ifBlank { name },
                positionMs = time * 1000, durationMs = total * 1000, savedAt = item.optLong("save_time"), episodePoints = points, episodeCount = item.optInt("total_episodes", 1).coerceAtLeast(1))
            item.optLong("save_time") to film
        }.sortedByDescending { it.first }.map { it.second }
            .let { if (grouped) it.distinctBy { film -> film.titleKey() to film.year() } else it }.toList()
    }

    fun charts(): Map<String, suspend () -> List<Film>> {
        val source = if (Services["dataRoute"] == "原生接口") Services["direct"]
            else Services.station("dataRoute", "douban", api.server)
        if (source.isBlank()) return emptyMap()
        return linkedMapOf(
            "热门电影" to { category("movie", "热门", "全部", "电影") },
            "热门剧集" to { category("tv", "tv", "tv", "剧集") },
            "热门综艺" to { category("tv", "show", "show", "综艺") },
            "热门动漫" to { category("tv", "tv", "tv_animation", "动漫") },
            "纪录片" to { category("tv", "tv", "tv_documentary", "纪录片") }
        )
    }

    suspend fun load(cached: Map<String,List<Film>>, history: suspend () -> List<Film>, publish: (Map<String,List<Film>>, List<String>, Boolean) -> Unit) = coroutineScope {
        val requests = linkedMapOf("继续观看" to history)
        requests.putAll(charts())
        val rows = requests.keys.associateWith { cached[it].orEmpty() }.toMutableMap()
        val missing = mutableListOf<String>()
        if (cached.isNotEmpty()) publish(rows.toMap(), emptyList(), false)
        requests.map { (title, fetch) ->
            launch {
                val result = try {
                    if (title == "继续观看") fetch()
                    else withTimeoutOrNull(8000) {
                        withContext(Dispatchers.IO) {
                            try {
                                fetch()
                            } catch (error: ApiFailure) {
                                if (error.status !in listOf(502, 503, 504)) throw error
                                delay(700)
                                fetch()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Expired) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (result == null) missing.add(title) else rows[title] = result
                publish(rows.toMap(), missing.toList(), title == "继续观看")
            }
        }.joinAll()
        rows.filterKeys { it !in missing }
    }
}
