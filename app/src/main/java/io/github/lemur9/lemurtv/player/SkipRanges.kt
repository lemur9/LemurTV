package io.github.lemur9.lemurtv.player

import android.content.SharedPreferences
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class Segment(val name:String,val start:Long,val end:Long)

internal data class Mark(val remaining: Boolean, val a: Long, val b: Long, val origin: String = "", val relative: Boolean = false) {
    fun resolve(total: Long): Segment {
        val start = if (remaining) total - a else a
        val end = if (remaining) total - b else b
        val name = when {
            origin.isNotEmpty() -> origin.substringBefore(":")
            start < total / 6 -> "片头"
            end > total * 5 / 6 -> "片尾"
            else -> "自定义"
        }
        return Segment(name, start, end)
    }
}

internal data class RangeRow(val segment: Segment, val mark: Mark?, val origin: String = "", val disabled: Boolean = false, val fallback: Boolean = false)

internal fun Segment.valid(total: Long) = start >= 0 && end <= total && end > start && end - start < total / 2
private fun Segment.overlaps(other: Segment) = start < other.end && end > other.start

internal class SkipRanges(private val prefs: SharedPreferences, private val key: String) {
    var enabled by mutableStateOf(prefs.getBoolean("$key:on", true))
        private set
    private var disabled by mutableStateOf(prefs.getStringSet("$key:disabled", emptySet()).orEmpty().toSet())
    private var marks by mutableStateOf(readMarks())
    private var online by mutableStateOf(emptyList<Segment>())
    private val used = mutableSetOf<Segment>()
    var status by mutableStateOf("")
        private set

    private fun readMarks(): List<Mark> {
        val raw = prefs.getString("$key:marks", null)
        if (raw == null) {
            val old = List(4) { prefs.getLong("$key:$it", 0L) }
            return listOfNotNull(
                Mark(false, old[0], old[1]).takeIf { it.b > it.a },
                Mark(true, old[2], old[3]).takeIf { it.a > it.b }
            )
        }
        return raw.split(';').mapNotNull { row ->
            val fields = row.split(',')
            if (fields.size !in 3..5) return@mapNotNull null
            Mark(fields[0] == "1", fields[1].toLongOrNull() ?: return@mapNotNull null,
                fields[2].toLongOrNull() ?: return@mapNotNull null, fields.getOrNull(3).orEmpty(), fields.getOrNull(4) == "delta")
        }
    }

    fun toggle() {
        enabled = !enabled
        prefs.edit().putBoolean("$key:on", enabled).apply()
        used.clear()
    }

    fun replace(old: Mark?, new: Mark?, total: Long, origin: String = "", disable: Boolean = false): Boolean {
        val id = new?.origin ?: origin
        val rest = if (id.isNotEmpty()) marks.filterNot { it.origin == id }
            else if (old == null) marks else marks - old
        val stored = new?.let { value ->
            val candidate = value.resolve(total)
            if (!candidate.valid(total) || rows(total).any {
                    !it.disabled && (old == null || it.mark != old) && (id.isEmpty() || it.origin != id) &&
                        it.segment.valid(total) && it.segment.overlaps(candidate) && (id.isNotEmpty() || it.mark != null)
                }) return false
            if (id.isEmpty()) value else {
                val base = originals(total)[id] ?: return false
                value.copy(a = candidate.start - base.start, b = candidate.end - base.end, relative = true)
            }
        }
        marks = if (stored == null) rest else rest + stored
        val raw = marks.joinToString(";") {
            (if (it.remaining) "1" else "0") + ",${it.a},${it.b},${it.origin}" + if (it.relative) ",delta" else ""
        }
        if (id.isNotEmpty()) disabled = if (disable) disabled + id else disabled - id
        prefs.edit().putString("$key:marks", raw).putStringSet("$key:disabled", disabled).apply()
        used.clear()
        return true
    }

    private class Timeline(
        val total: Long, val manual: List<Mark>, val detected: List<Segment>, val disabled: Set<String>,
        val rows: List<RangeRow>
    ) {
        val active = rows.filterNot { it.disabled }.map { it.segment }.filter { it.valid(total) }
    }
    private var cached: Timeline? = null
    private fun timeline(total: Long): Timeline {
        val manual = marks
        val detected = online
        val muted = disabled
        cached?.let {
            if (it.total == total && it.manual === manual && it.detected === detected && it.disabled === muted) return it
        }
        return Timeline(total, manual, detected, muted, buildRows(total)).also { cached = it }
    }

    fun rows(total: Long) = timeline(total).rows

    private fun originals(total: Long): Map<String, Segment> {
        val counts = mutableMapOf<String, Int>()
        return online.map { if (it.end == Long.MAX_VALUE) it.copy(end = total) else it }
            .distinct().sortedBy { it.start }.associateBy {
                val index = counts.getOrDefault(it.name, 0)
                counts[it.name] = index + 1
                "${it.name}:$index"
            }.filterValues { it.valid(total) }
    }

    private fun buildRows(total: Long): List<RangeRow> {
        val manual = marks.filter { it.origin.isEmpty() }.map { RangeRow(it.resolve(total), it) }
        val bases = originals(total)
        val detected = mutableListOf<RangeRow>()
        for ((id, base) in bases) {
            if (manual.any { it.segment.valid(total) && it.segment.overlaps(base) }) continue
            val correction = marks.firstOrNull { it.origin == id }
            if (id in disabled || correction == null) {
                detected.add(RangeRow(base, null, id, id in disabled))
                continue
            }
            // Old absolute edits have no baseline. Never infer an offset from another episode.
            val segment = if (correction.relative) {
                base.copy(start = base.start + correction.a, end = base.end + correction.b)
            } else correction.resolve(total).takeIf { it.overlaps(base) } ?: base
            val valid = segment.valid(total) && segment.end - segment.start >= 1000 &&
                manual.none { it.segment.overlaps(segment) } &&
                bases.none { (other, raw) -> other != id && other !in disabled && raw.overlaps(segment) } &&
                detected.none { !it.disabled && it.segment.overlaps(segment) }
            val active = if (valid) segment else base
            val mark = if (correction.remaining) Mark(true, total - active.start, total - active.end, id)
                else Mark(false, active.start, active.end, id)
            detected.add(RangeRow(active, mark, id, fallback = !valid || (!correction.relative && segment == base)))
        }
        return (manual + detected).sortedBy { it.segment.start }
    }

    fun check(p:Playback) {
        val intervals = timeline(p.duration).active
        p.creditsStart = intervals.firstOrNull { it.name == "片尾" }?.start ?: 0L
        val active = if (enabled) intervals else emptyList()
        p.outroStart = active.firstOrNull {
            it.end == p.duration
        }?.start ?: 0
        if (p.preview.target != null || !enabled || !p.playing || p.loading || p.panel.isNotEmpty() || !p.engine.seekable) return
        val now=p.engine.currentPosition
        val target=active.firstOrNull { now in it.start until it.end && it !in used } ?: return
        used.add(target)
        p.position=target.end
        p.engine.seekTo(p.position)
        p.notice="已跳过${target.name}"
        android.util.Log.i("LemurPlayback","skip ${target.name} $now -> ${target.end}")
    }
    suspend fun lookup(source:Source,number:Int) {
        if (Services["intro"]!="开启") return
        if (Services["introApi"].isBlank() && Services["segments"].isBlank()) { status="未设置片头片尾服务"; return }
        if (Services["tmdb"].isBlank() || Services["key"].isBlank()) { status="请配置 TMDB 密钥"; return }
        status="正在识别…"
        try {
            online=detect(source,number)
            android.util.Log.d("LemurRanges","episode=$number matched=${online.size}")
            status=if (online.isEmpty()) "未识别到区间" else "在线识别 · ${online.size} 段"
        } catch (e:CancellationException) { throw e }
        catch (e:Exception) { android.util.Log.d("LemurRanges","failed=${e.javaClass.simpleName}"); status="识别失败" }
    }
}

private suspend fun detect(source:Source,number:Int):List<Segment> {
    val film=source.film
    val seasonInfo=seasonTitle(film.name.withoutYear(film.year()))
    val id=Tmdb.resolve(film,true)?.substringAfter('/')?.toLongOrNull()?.takeIf { it>0 } ?: return emptyList()
    val season=seasonInfo.second?.toString() ?: Services["season"].ifBlank { "1" }
    val args=mapOf("season" to season,"episode" to number.toString())
    val result=mutableListOf<Segment>()
    fun add(name:String,obj:JSONObject?) {
        if (obj==null) return
        val start=obj.optLong("start_ms",if (name=="片头" || name=="回顾") 0L else -1L)
        val end=obj.optLong("end_ms",if (name=="片尾" || name=="预告") Long.MAX_VALUE else -1L)
        if (start>=0 && (end==Long.MAX_VALUE || end-start in 1000L..900000L)) result.add(Segment(name,start,end))
    }
    if (Services["introApi"].isNotBlank()) try {
        val first=Services.fetch(Services["introApi"],"v4/media",args+("tmdb_id" to "$id"))
        for ((type,name) in mapOf("intro" to "片头","recap" to "回顾","credits" to "片尾","preview" to "预告")) {
            val list=first.optJSONArray(type) ?: continue
            repeat(list.length()) { add(name,list.optJSONObject(it)) }
        }
    } catch (e:CancellationException) { throw e } catch (_:Exception) { /* Try the IMDb lookup below. */ }
    if (result.any { it.name=="片头" } && result.any { it.name=="片尾" }) return result
    if (Services["segments"].isBlank()) return result
    try {
        val key=Services["key"]
        val imdb=Services.fetch(Services["tmdb"],
            "tv/$id/external_ids", if (key.length<60) mapOf("api_key" to key) else emptyMap(),
            if (key.length>=60) key else "").optString("imdb_id")
        if (!imdb.matches(Regex("tt[0-9]+"))) return result
        val other=Services.fetch(Services["segments"],"segments",args+("imdb_id" to imdb))
        for ((type,name) in mapOf("intro" to "片头","recap" to "回顾","outro" to "片尾")) {
            val segment=other.optJSONObject(type) ?: continue
            if (segment.optDouble("confidence",0.0)<0.5 && segment.optInt("submission_count")<2) continue
            if (result.none { it.name==name }) add(name,segment)
        }
    } catch (e:CancellationException) { throw e } catch (e:Exception) { if (result.isEmpty()) throw e }
    return result
}

@Composable
internal fun rememberRanges(p:Playback,server:String):SkipRanges {
    val context=androidx.compose.ui.platform.LocalContext.current
    val source=p.source
    val ranges=remember(server,source.group,source.key,p.episode,p.engine) {
        SkipRanges(context.getSharedPreferences("segments",0),"$server|${source.group}|${source.key}")
    }
    if (p.engine is Media3Engine) {
        LaunchedEffect(ranges) { ranges.lookup(source,p.episode) }
        LaunchedEffect(ranges,p.position,p.playing,p.panel) { ranges.check(p) }
        LaunchedEffect(p.notice) {
            val text=p.notice
            if (text.startsWith("已跳过")) {
                delay(1800)
                if (p.notice==text) p.notice=""
            }
        }
    }
    return ranges
}
