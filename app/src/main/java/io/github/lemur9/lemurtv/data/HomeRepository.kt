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
        val args = mapOf(
            "kind" to kind, "category" to group, "type" to type, "limit" to "15", "start" to "0"
        )
        val root = Services["douban"]
        val direct = when (Services["dataRoute"]) {
            "直连" -> "https://m.douban.com"
            "Zwei" -> "https://ciao-cors.is-an.org/https://m.douban.com"
            "腾讯云" -> "https://m.douban.cmliussss.net"
            "阿里云" -> "https://m.douban.cmliussss.com"
            else -> ""
        }
        if (direct.isNotEmpty()) {
            val route = if (kind=="movie") "movie" else "tv"
            val result=Services.fetch(direct,"rexxar/api/v2/subject/recent_hot/$route",args-"kind")
            return (result.optJSONArray("items") ?: result.getJSONArray("subject_collection_items")).let { items ->
                (0 until items.length()).mapNotNull { index ->
                    val item=items.optJSONObject(index) ?: return@mapNotNull null
                    val id=item.text("id")
                    val title=item.text("title")
                    if (id.isBlank() || title.isBlank()) return@mapNotNull null
                    Film(0,title,item.optJSONObject("rating")?.text("value").orEmpty(),
                        item.text("year")+"    "+label,item.text("card_subtitle"),id="douban:$id",
                        poster=cover(item.optJSONObject("pic")?.text("normal").orEmpty()))
                }.distinctBy { it.id }
            }
        }
        val result = if (root.isEmpty()) api.get("douban/categories",args)
            else Services.fetch(root,"api/douban/categories",args)
        if (result.optInt("code", 200) != 200) throw ApiFailure("片单暂不可用")
        val list = result.getJSONArray("list")
        return (0 until list.length()).mapNotNull { index ->
            val item = list.optJSONObject(index) ?: return@mapNotNull null
            val title = item.text("title").ifBlank { return@mapNotNull null }
            val id = item.text("id").ifBlank { return@mapNotNull null }
            val info = listOf(item.text("year"), label).filter(String::isNotEmpty).joinToString("    ·    ")
            Film(0, title, item.text("rate"), info, "热门$label    ·    豆瓣推荐", id = "douban:$id", poster = cover(item.text("poster")))
        }.distinctBy { it.id }
    }

    suspend fun records(): List<Film> {
        return parseRecords(api.get("playrecords"))
    }

    fun parseRecords(records: JSONObject): List<Film> {
        return records.keys().asSequence().mapNotNull { key ->
            val item = records.optJSONObject(key) ?: return@mapNotNull null
            if (item.text("origin") == "live") return@mapNotNull null
            val year = item.text("year")
            val name = item.text("title").withoutYear(year).ifBlank { return@mapNotNull null }
            val total = item.optLong("total_time")
            val time = item.optLong("play_time").coerceAtLeast(0)
            val progress = if (total > 0) (time.toFloat() / total).coerceIn(0f, 1f) else 0f
            val episode = item.optInt("index").takeIf { it > 0 && item.optInt("total_episodes") > 1 }
            val watched = (episode?.let { "第 $it 集 · " } ?: "") + "已看 ${time / 60} 分钟"
            val film = Film(0, name, "", year, item.text("source_name"), progress, watched, episode,
                "record:$key", cover(item.text("cover")), searchTitle = item.text("search_title").withoutYear(year).ifBlank { name },
                positionMs = time * 1000, durationMs = total * 1000, savedAt = item.optLong("save_time"))
            item.optLong("save_time") to film
        }.sortedByDescending { it.first }.map { it.second }
            .distinctBy { it.titleKey() to it.year() }.take(50).toList()
    }

    suspend fun load(cached: Map<String,List<Film>>, publish: (Map<String,List<Film>>, List<String>, Boolean) -> Unit) = coroutineScope {
        val requests = linkedMapOf<String, suspend () -> List<Film>>(
            "继续观看" to { records() },
            "热门电影" to { category("movie", "热门", "全部", "电影") },
            "热门剧集" to { category("tv", "tv", "tv", "剧集") },
            "热门综艺" to { category("tv", "show", "show", "综艺") },
            "热门动漫" to { category("tv", "tv", "tv_animation", "动漫") },
            "纪录片" to { category("tv", "tv", "tv_documentary", "纪录片") }
        )
        val rows = requests.keys.associateWith { cached[it].orEmpty() }.toMutableMap()
        val missing = mutableListOf<String>()
        if (cached.isNotEmpty()) publish(rows.toMap(), emptyList(), false)
        requests.map { (title, fetch) ->
            launch {
                suspend fun read(): List<Film>? = try {
                    withContext(Dispatchers.Default) { fetch() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Expired) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                var result = read()
                if (result == null && title != "继续观看") {
                    delay(700)
                    result = read()
                }
                if (result == null) missing.add(title) else rows[title] = result
                publish(rows.toMap(), missing.toList(), title == "继续观看")
            }
        }.joinAll()
        rows.filterKeys { it !in missing }
    }
}
