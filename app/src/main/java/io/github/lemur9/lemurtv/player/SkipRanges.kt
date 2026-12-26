package io.github.lemur9.lemurtv.player

import android.content.SharedPreferences
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class Segment(val name:String,val start:Long,val end:Long)

internal class SkipRanges(private val prefs:SharedPreferences, private val key:String) {
    private var enabled by mutableStateOf(prefs.getBoolean("$key:on",true))
    private var points by mutableStateOf(List(4) { prefs.getLong("$key:$it",0) })
    private var online by mutableStateOf(emptyList<Segment>())
    private val used=mutableSetOf<Segment>()
    private var status by mutableStateOf("在线匹配已关闭")
    private var confirm by mutableStateOf(false)
    private fun segments(total:Long):List<Segment> {
        val manual=listOf(Segment("片头",points[0],points[1]),Segment("片尾",total-points[2],total-points[3]))
            .filter { it.start>=0 && it.end>it.start && it.end<=total && it.end-it.start<total/2 }
        val detected=online.map { if (it.end==Long.MAX_VALUE) it.copy(end=total) else it }
        return (manual+detected.filter { item -> manual.none { item.name==it.name } })
            .filter { it.start>=0 && it.end>it.start && it.end<=total && it.end-it.start<total/2 }
            .distinct()
    }
    fun menu(p: Playback):List<String> {
        val total = p.duration
        val active=segments(total)
        return listOf("本线路自动跳过    "+if (enabled) "开" else "关",
            "片头起点    "+clock(points[0]),"片头终点    "+clock(points[1]),
            "片尾起点    剩余 "+clock(points[2]),"片尾终点    剩余 "+clock(points[3]),
            if (confirm) "再次确认清除本线路标记" else "清除本线路标记",
            if (active.isEmpty()) "暂无有效区间" else "本集有效区间   ·   ${active.size}",
            status)+active.map { "${it.name}    ${clock(it.start)} – ${clock(it.end)}" }
    }
    fun change(index:Int, direction:Int, p:Playback) {
        val reset=confirm
        confirm=false
        when (index) {
            0 -> {
                enabled=!enabled
                prefs.edit().putBoolean("$key:on",enabled).apply()
            }
            in 1..4 -> {
                if (p.duration<=0) return
                val fromEnd = index > 2
                val marker = points[index-1]
                val current = p.engine.currentPosition
                val value = if (direction != 0) marker + direction * 1000L
                    else if (fromEnd) p.duration-current else current
                val ms = value.coerceIn(0,p.duration) / 1000 * 1000
                points=points.toMutableList().apply { set(index-1,ms) }
                prefs.edit().putLong("$key:${index-1}",ms).apply()
            }
            5 -> if (direction==0) {
                if (!reset) { confirm=true; return }
                points=List(4) { 0L }
                prefs.edit().apply { repeat(4) { remove("$key:$it") } }.apply()
            }
        }
        used.clear()
    }
    fun check(p:Playback) {
        p.outroStart = if (enabled) segments(p.duration).firstOrNull {
            it.name == "片尾" && it.end == p.duration
        }?.start ?: 0 else 0
        if (p.preview.target != null || !enabled || !p.playing || p.loading || p.panel.isNotEmpty() || !p.engine.seekable) return
        val now=p.engine.currentPosition
        val target=segments(p.duration).firstOrNull { now in it.start until it.end && it !in used } ?: return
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
        status="正在匹配在线区间…"
        try {
            online=detect(source,number)
            android.util.Log.d("LemurRanges","episode=$number matched=${online.size}")
            status=if (online.isEmpty()) "未匹配到在线区间" else "在线匹配   ·   ${online.size} 段"
        } catch (e:CancellationException) { throw e }
        catch (e:Exception) { android.util.Log.d("LemurRanges","failed=${e.javaClass.simpleName}"); status="在线匹配失败，可手动标记" }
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
        val first=Services.fetch(Services["introApi"],"v3/media",args+("tmdb_id" to "$id"))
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
    val ranges=remember(server,source.key,p.episode,p.engine) {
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
