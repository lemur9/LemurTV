package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.diagnostic
import io.github.lemur9.lemurtv.Film
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.picture
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray

internal const val WINDOW = 25
internal data class DiscoveryPage(val films: List<Film>, val count: Int)
private fun JSONObject.str(k: String) = optString(k).trim().takeUnless { it=="null" }.orEmpty()
private fun JSONObject.entries() = optJSONArray("list") ?: optJSONArray("items")
    ?: optJSONArray("subject_collection_items") ?: optJSONArray("data") ?: throw ApiFailure("片单数据格式异常")

// Owned by one authenticated client. A cancelled producer never cancels other screens.
internal class ChartRequests {
    private val pending = java.util.concurrent.ConcurrentHashMap<List<String>, CompletableDeferred<DiscoveryPage>>()

    suspend fun load(key: List<String>, fetch: suspend () -> DiscoveryPage): DiscoveryPage {
        while (true) {
            currentCoroutineContext().ensureActive()
            val mine = CompletableDeferred<DiscoveryPage>()
            val existing = pending.putIfAbsent(key, mine)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancel: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    pending.remove(key, existing)
                    continue
                }
            }
            try {
                return fetch().also { mine.complete(it) }
            } catch (error: Throwable) {
                mine.completeExceptionally(error)
                throw error
            } finally {
                pending.remove(key, mine)
            }
        }
    }
}

internal class DiscoveryRepository(private val api: MoonApi) {
    private val images = HomeRepository(api)
    private var calendar: Map<Int,List<Film>>? = null
    private var calendarAt = 0L
    private val direct get() = if (Services["dataRoute"] == "原生接口") Services["direct"] else ""
    private suspend fun station(path: String, args: Map<String,String>): JSONObject {
        val root = Services.station("dataRoute", "douban", api.server)
        if (root.isBlank()) throw ApiFailure("请先设置片单地址")
        return if (root == api.server) api.get("douban/$path",args)
            else Services.fetch(root,"api/douban/$path",args)
    }

    suspend fun chart(kind: String, group: String, type: String, label: String, start: Int, limit: Int): DiscoveryPage {
        val args = mapOf("category" to group,"type" to type,"start" to "$start","limit" to "$limit")
        val key = listOf(kind, group, type, label, "$start", "$limit", direct, Services["dataRoute"],
            Services["douban"], Services["imageRoute"], Services["image"], Services["cdn"])
        return api.chartRequests.load(key) {
            val data = if (direct.isEmpty()) station("categories",args + ("kind" to kind))
                else Services.fetch(direct,"rexxar/api/v2/subject/recent_hot/$kind",args)
            parse(data,label)
        }
    }

    suspend fun page(query: Discovery, start: Int): DiscoveryPage {
        if (query.calendar) {
            val week = calendar?.takeIf { android.os.SystemClock.elapsedRealtime() - calendarAt < 900_000L }
                ?: week().also { calendar = it; calendarAt = android.os.SystemClock.elapsedRealtime() }
            return DiscoveryPage(week[weekdays.indexOf(query.quick)+1].orEmpty(),0)
        }
        if (!query.advanced) return chart(query.kind,query.group,query.type,query.channel,start,WINDOW)
        val filters = query.params()
        val data = if (direct.isEmpty()) station("recommends", filters +
            mapOf("kind" to query.kind,"limit" to "$WINDOW","start" to "$start"))
        else {
            val selected = JSONObject().put("类型",filters["category"])
            val form = filters.getValue("format")
            val region = filters.getValue("region")
            if (form.isNotEmpty()) selected.put("形式",form)
            if (region.isNotEmpty()) selected.put("地区",region)
            val tags = listOf(filters.getValue("category").ifBlank { form },filters["label"],region,
                filters["year"],filters["platform"]).filterNotNull().filter { it.isNotBlank() }
            val args = mapOf("start" to "$start","count" to "$WINDOW","refresh" to "0",
                "selected_categories" to selected.toString(),"tags" to tags.joinToString(","),
                "score_range" to "0,10","uncollect" to "false","sort" to filters.getValue("sort"))
            Services.fetch(direct,"rexxar/api/v2/${query.kind}/recommend",args.filterValues { it.isNotEmpty() })
        }
        return parse(data,query.channel)
    }

    private fun parse(root: JSONObject, label: String): DiscoveryPage {
        if (root.optInt("code",200) !in listOf(0,200)) throw ApiFailure("片单暂不可用")
        val rows = root.entries()
        val films = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            if (row.str("type") in listOf("ad","divider","banner")) return@mapNotNull null
            val id = row.str("id")
            val title = row.str("title")
            if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
            val poster = row.str("poster").ifBlank { row.optJSONObject("pic")?.str("normal").orEmpty() }
                .ifBlank { row.str("cover") }
            val score = row.str("rate").ifBlank { row.optJSONObject("rating")?.str("value").orEmpty() }
            val info = listOf(row.str("year"),label).filter { it.isNotBlank() }.joinToString("    ·    ")
            Film(title,score,info,row.str("card_subtitle").ifBlank { "$label    ·    豆瓣推荐" },
                id="douban:$id",poster=images.cover(poster))
        }
        return DiscoveryPage(films.distinctBy { it.id },rows.length())
    }

    private suspend fun week(): Map<Int,List<Film>> {
        val root = if (Services["scheduleMode"] == "Bangumi 直连") Services["bgm"] else ""
        val schedule = Services.station("scheduleMode", "schedule", api.server)
        suspend fun scheduleAt(path: String) = if (schedule == api.server) api.get(path)
            else Services.fetch(schedule, "api/$path", emptyMap())
        val sources = buildList<suspend () -> JSONObject> {
            if (schedule.isNotBlank()) add { scheduleAt("bangumi/schedule") }
            if (root.isNotBlank() && Services.usesOfficialAddress("bgm")) {
                add {
                    withTimeoutOrNull(3200) { Services.fetch(root, "calendar", emptyMap()) }
                        ?: throw ApiFailure("Bangumi 直连超时")
                }
                add {
                    diagnostic { android.util.Log.i("LemurBrowse", "calendar fallback to login site") }
                    api.get("bangumi/calendar")
                }
            } else if (root.isNotBlank()) add { Services.fetch(root, "calendar", emptyMap()) }
            if (schedule.isNotBlank()) add { scheduleAt("bangumi/calendar") }
        }
        for (fetch in sources) {
            try {
                val root = fetch()
                val days = root.optJSONArray("days") ?: root.entries()
                val result = mutableMapOf<Int,List<Film>>()
                for (i in 0 until days.length()) {
                    val day = days.optJSONObject(i) ?: continue
                    val number = day.optJSONObject("weekday")?.optInt("id")
                        ?: (weekdays.indexOf(day.str("cn")) + 1)
                    if (number !in 1..7) continue
                    val slots = day.optJSONArray("slots")
                    val shows = buildList {
                        if (slots == null) addAll(programmes(day.optJSONArray("items"),""))
                        else for (j in 0 until slots.length()) {
                            val slot = slots.optJSONObject(j) ?: continue
                            addAll(programmes(slot.optJSONArray("items"),slot.str("time")))
                        }
                        // Keep scheduled entries first when the same show occurs in both lists.
                        addAll(programmes(day.optJSONArray("unknown"), "待定"))
                    }
                    result[number] = shows.distinctBy { it.id }
                }
                if (result.values.any { it.isNotEmpty() }) return result
            } catch (e: CancellationException) { throw e }
            catch (e: Expired) { throw e }
            catch (_: Exception) { continue }
        }
        throw ApiFailure("每日放送暂不可用")
    }

    private fun programmes(rows: JSONArray?, time: String): List<Film> {
        if (rows == null) return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            val name = item.str("name_cn").ifBlank { item.str("name") }
            val id = item.str("id")
            if (name.isEmpty() || id.isEmpty()) return@mapNotNull null
            val pics = item.optJSONObject("images")
            val raw = listOf("common","large","medium","small").firstNotNullOfOrNull { key ->
                pics?.str(key)?.takeIf { it.isNotBlank() }
            }.orEmpty()
            val url = when {
                raw.startsWith("http://lain.bgm.tv/") -> "https://" + raw.removePrefix("http://")
                raw.startsWith("//") -> "https:$raw"
                else -> raw
            }
            val rating = item.optJSONObject("rating")?.str("score") ?: item.str("rating")
            val date = item.str("air_date").take(4)
            Film(name,rating,"$date    ·    动漫",item.str("summary").ifBlank { item.str("name") },
                id="bgm:$id",poster=Services.picture(url,api.server,true),resultHint=time)
        }
    }
}
