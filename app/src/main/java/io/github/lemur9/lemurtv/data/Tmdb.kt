package io.github.lemur9.lemurtv.data

import android.util.LruCache
import io.github.lemur9.lemurtv.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.Locale

internal data class Person(val name: String, val role: String, val image: String?)
internal data class EpisodeInfo(val title: String, val overview: String, val image: String?)

internal fun Map<Int, EpisodeInfo>.episodeCaption(number: Int, fallback: String): String {
    val title = this[number]?.title?.trim().orEmpty()
    val compact = title.replace(" ", "")
    if (compact.isEmpty() || compact == "$number" || compact == "第${number}集" ||
        compact.equals("Episode$number", ignoreCase = true)) return fallback
    return if (compact.startsWith("第${number}集")) title else "第 $number 集    $title"
}

internal data class Credits(
    val ref: String, val summary: String, val facts: String, val rating: String,
    val poster: String?, val backdrop: String?, val people: List<Person>,
    val seasons: List<Int>, val seasonYears: Map<Int,String>, val related: List<Film>
)

private fun JSONObject.text(key: String) = optString(key).takeUnless { it == "null" }.orEmpty().trim()
private fun JSONObject.rows(key: String) = optJSONArray(key)?.let { a ->
    (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}.orEmpty()
private fun JSONObject.score() = optDouble("vote_average",0.0).takeIf { it > 0 }?.let {
    String.format(Locale.ROOT,"%.1f",it)
}.orEmpty()

internal object Tmdb {
    private data class Entry(val time: Long, val data: JSONObject)
    private val cache = LruCache<String,Entry>(36)
    private val gates = Array(12) { kotlinx.coroutines.sync.Mutex() }
    @Volatile private var site: MoonApi? = null
    val customReady get() = Services["tmdbMode"] == CUSTOM_TMDB &&
        Services["tmdb"].isNotBlank() && Services["key"].isNotBlank()
    private val following get() = Services["tmdbMode"] == FOLLOW_SITE && site != null
    val chartsReady get() = customReady || (following && site?.tmdb?.extended == true)
    val ready get() = following || customReady
    val artworkReady get() = following || (customReady && Services["tmdbImage"].isNotBlank())

    fun bind(client: MoonApi?) = synchronized(Services) {
        if (client !== site) {
            site = client
            clear()
        }
    }
    fun clear() = cache.evictAll()

    internal suspend fun imdbId(id: Long): String {
        if (!customReady && (!following || site?.tmdb?.detect() != true)) return ""
        return request("tv/$id/external_ids").text("imdb_id")
    }

    private suspend fun request(path: String, params: Map<String,String> = emptyMap()): JSONObject {
        val (client, root, key) = synchronized(Services) {
            when {
                following -> Triple(site, "", "")
                customReady -> Triple(null, Services["tmdb"], Services["key"])
                else -> throw ApiFailure("请先配置 TMDB")
            }
        }
        fun active() = if (client != null) following && client === site
            else customReady && root == Services["tmdb"] && key == Services["key"]
        val source = if (client == null) root else "site:${client.server}"
        val id = "$source/$path?${params.toSortedMap()}"
        val gate = gates[(id.hashCode() and Int.MAX_VALUE) % gates.size]
        gate.lock()
        try {
            if (!active()) throw ApiFailure("影片资料来源已切换")
            val now = android.os.SystemClock.elapsedRealtime()
            cache.get(id)?.takeIf { now - it.time < 1800000 }?.let { return it.data }
            val data = if (client != null) client.tmdb.request(path, params) else {
                val args = params + ("language" to "zh-CN") +
                    if (key.length < 60) mapOf("api_key" to key) else emptyMap()
                Services.fetch(root,path,args,if (key.length >= 60) key else "")
            }
            synchronized(Services) {
                if (!active()) throw ApiFailure("影片资料来源已切换")
                cache.put(id,Entry(now,data))
                val ids = data.optJSONObject("external_ids")
                if (path.startsWith("tv/") && ids?.optString("imdb_id")?.matches(Regex("tt[0-9]+")) == true) {
                    cache.put("$source/$path/external_ids?{}", Entry(now, ids))
                }
            }
            return data
        } finally { gate.unlock() }
    }

    private fun image(path:String, size:String? = null):String? {
        if (!artworkReady) return null
        if (following) {
            val server = site?.server ?: return null
            if (!path.matches(Regex("/[a-zA-Z0-9_-]+[.](jpg|png|webp)"))) return null
            val url = "https://image.tmdb.org/t/p/${size ?: "w1280"}$path"
            return "$server/api/image-proxy?url=" + android.net.Uri.encode(url)
        }
        val root = Services["tmdbImage"].trimEnd('/')
        if (root.isBlank() || !path.matches(Regex("/[a-zA-Z0-9_.-]+[.](jpg|png|webp)"))) return null
        val base = if (size == null) root else root.replace(Regex("/t/p/(original|w[0-9]+)$"),"/t/p/$size")
        return base + path
    }

    suspend fun resolve(film:Film, tv:Boolean = false):String? {
        if (!ready) return null
        val known = film.id.removePrefix("tmdb:").substringBefore(":season:")
        if (film.id.startsWith("tmdb:") && known.matches(Regex("(tv|movie)/[1-9][0-9]*")))
            return known.takeIf { !tv || it.startsWith("tv/") }
        val (name,season) = seasonTitle(film.name.withoutYear(film.year()))
        val kind = when {
            tv || season != null || film.episode != null || film.info.contains("剧集") -> "tv"
            film.info.contains("电影") -> "movie"
            else -> ""
        }
        val title = name.normalTitle()
        if (title.isBlank()) return null
        val list = request("search/multi", mapOf("query" to name)).rows("results")
        val candidates = list.filter { item ->
            val type = item.text("media_type")
            type in listOf("movie","tv") && (kind.isEmpty() || type == kind) &&
                item.optInt("id") > 0 && !item.optBoolean("adult") &&
                listOf("name","title","original_title","original_name").any { item.text(it).normalTitle() == title }
        }
        val matches = candidates.filter {
            val year = (it.text("release_date") + it.text("first_air_date")).take(4)
            film.year().isEmpty() || film.year() == year
        }
        val match = matches.singleOrNull() ?: candidates.singleOrNull()?.takeIf { candidate ->
            if ((season ?: 1) <= 1 || film.year().isEmpty()) false else {
                val series = request("tv/${candidate.optInt("id")}")
                series.rows("seasons").any { it.optInt("season_number")==season && it.text("air_date").take(4)==film.year() }
            }
        } ?: return null
        return match.text("media_type") + "/" + match.optInt("id")
    }

    private fun cards(rows:List<JSONObject>,kind:String) = rows.mapNotNull { item ->
        val name = item.text(if (kind=="tv") "name" else "title")
        val year = item.text(if (kind=="tv") "first_air_date" else "release_date").take(4)
        val id = item.optInt("id")
        if (name.isBlank() || id<=0 || item.optBoolean("adult")) return@mapNotNull null
        Film(name,item.score(),listOf(year,if (kind=="tv") "剧集" else "电影").filter { it.isNotBlank() }.joinToString("    ·    "),
            item.text("overview"),id="tmdb:$kind/$id",poster=image(item.text("poster_path"),"w500"))
    }.distinctBy { it.id }

    suspend fun featuredArt(film: Film): Pair<String?, String?>? = withContext(Dispatchers.Default) {
        val ref = resolve(film) ?: return@withContext null
        val item = request(ref)
        image(item.text("poster_path"), "w500") to image(item.text("backdrop_path"))
    }

    suspend fun details(film:Film):Credits? = withContext(Dispatchers.Default) {
        val ref = resolve(film) ?: return@withContext null
        val kind = ref.substringBefore('/')
        val movie = kind == "movie"
        val full = if (following && site?.tmdb?.detect() != true) request(ref) else try {
            withTimeoutOrNull(7500) {
                request(ref, mapOf("append_to_response" to "credits,recommendations,similar"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiFailure) {
            if (e.status in listOf(401,403,429) || (e.status == 404 && !following)) throw e
            null
        } catch (_: java.io.IOException) {
            null
        }
        val item = full ?: request(ref)
        val credits = item.optJSONObject("credits") ?: if (following) {
            try {
                withTimeoutOrNull(2200) { request("$ref/credits") }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        } else null
        fun person(row:JSONObject, role:String) = Person(row.text("name"),role,image(row.text("profile_path"),"w185"))
        val people = credits?.rows("crew").orEmpty().filter { it.text("job")=="Director" }.take(3).map { person(it,"导演") } +
            item.rows("created_by").take(2).map { person(it,"主创") } +
            credits?.rows("cast").orEmpty().take(12).map { person(it,it.text("character").ifBlank { "演员" }) }
        val runtime = if (movie) item.optInt("runtime") else item.optJSONArray("episode_run_time")?.optInt(0) ?: 0
        val seasons = item.rows("seasons").map { it.optInt("season_number") }.filter { it>0 }.distinct().sorted()
        val selectedSeason = if (movie) null else seasonTitle(film.name.withoutYear(film.year())).second
        val seasonInfo = selectedSeason?.let { n -> item.rows("seasons").find { it.optInt("season_number") == n } }
        val date = when {
            movie -> item.text("release_date")
            selectedSeason != null -> seasonInfo?.text("air_date").orEmpty().ifBlank { film.year() }
            else -> item.text("first_air_date")
        }
        val facts = listOf(date,
            item.rows("genres").take(3).joinToString(" / ") { when(val genre=it.text("name")) {
                "Sci-Fi & Fantasy" -> "科幻奇幻"
                "Action & Adventure" -> "动作冒险"
                "War & Politics" -> "战争政治"
                else -> genre
            } },
            if (runtime>0) "${runtime} 分钟" else "",
            if (selectedSeason != null) seasonInfo?.optInt("episode_count")?.takeIf { it > 0 }?.let { "本季 $it 集" }.orEmpty()
            else if (seasons.isNotEmpty()) "${seasons.size} 季 · ${item.optInt("number_of_episodes")} 集" else "")
            .filter { it.isNotBlank() }.joinToString("    ·    ")
        val related = listOf("recommendations","similar").flatMap { item.optJSONObject(it)?.rows("results").orEmpty() }
        Credits(ref,seasonInfo?.text("overview").orEmpty().ifBlank { item.text("overview") },facts,item.score(),
            image(seasonInfo?.text("poster_path").orEmpty().ifBlank { item.text("poster_path") },"w500"),
            image(item.text("backdrop_path")),people.distinctBy { it.name },seasons,
            item.rows("seasons").associate { it.optInt("season_number") to it.text("air_date").take(4) },
            cards(related,kind).filter { it.id!="tmdb:$ref" }.take(15))
    }

    suspend fun episodes(ref:String,season:Int) = withContext(Dispatchers.Default) {
        request("$ref/season/$season").rows("episodes").associate {
            it.optInt("episode_number") to EpisodeInfo(it.text("name"),it.text("overview"),image(it.text("still_path"),"w500"))
        }
    }

    suspend fun browse(q:Discovery, start:Int, history:List<Film>):DiscoveryPage {
        val kind = q.kind
        if (q.quick=="为你推荐") {
            if (start>0) return DiscoveryPage(emptyList(),0)
            val seen = history.flatMap { listOf(it.titleKey(), seasonTitle(it.name).first.normalTitle()) }.toSet()
            val seeds = history.distinctBy { seasonTitle(it.name).first.normalTitle() }
                .sortedByDescending { (it.episode != null) == (kind == "tv") }.take(6)
            val lists = supervisorScope {
                seeds.map { film ->
                    async {
                        try {
                            val ref = resolve(film)?.takeIf { it.startsWith("$kind/") } ?: return@async emptyList<Film>()
                            val rows = request("$ref/recommendations").rows("results")
                            cards(rows.ifEmpty { request("$ref/similar").rows("results") }, kind)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList<Film>() }
                    }
                }.awaitAll()
            }
            val ranked = lists.flatMap { it.withIndex() }.filterNot { it.value.titleKey() in seen }
                .groupBy { it.value.id }.values.sortedByDescending { group -> group.sumOf { 1.0/(it.index+5) } }
                .map { it.first().value }.take(60)
            return DiscoveryPage(ranked,0)
        }
        val page = start / WINDOW + 1
        val path = if (q.quick=="高分榜") "$kind/top_rated" else "$kind/popular"
        val data = request(path,mapOf("page" to "$page"))
        val rows = data.rows("results")
        return DiscoveryPage(cards(rows,kind),if (page >= minOf(500,data.optInt("total_pages",1))) 0 else rows.size)
    }
}
