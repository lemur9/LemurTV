package io.github.lemur9.lemurtv.player

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

private data class Line(val ms: Long, val text: String, val lane: Int)
private fun JSONObject.entries(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

private suspend fun comments(api: MoonApi, source: Source, number: Int, lanes: Int): List<Line> {
    val root = Services["dan"]
    suspend fun query(name: String, key: String, value: String, path: String): JSONObject {
        val args = mapOf(key to value)
        android.util.Log.i("LemurPlayback","comments request $name direct=${root.isNotBlank()}")
        return if (root.isEmpty()) api.get("danmaku/$name",args)
        else {
            val token = Services["token"]
            val prefix = if (token.isEmpty()) "" else android.net.Uri.encode(token) + "/"
            val params = when (name) {
                "search" -> args
                "comment" -> mapOf("format" to "json")
                else -> emptyMap()
            }
            Services.fetch(root,"${prefix}api/v2/$path",params)
        }
    }
    val title = source.film.name.withoutYear(source.film.year())
    val year = source.film.year()
    val candidates = query("search","keyword",title,"search/anime").entries("animes")
        .filter {
            val date = it.optString("startDate").take(4)
            val name = it.optString("animeTitle").substringBefore("【").substringBefore("〖")
            name.normalTitle().removeSuffix(year) == title.normalTitle() &&
                (year.isEmpty() || date.toIntOrNull()==null || date==year)
        }.sortedByDescending { it.optString("startDate").startsWith(year) }
    val episodeNumber = Regex("""(?:第\s*|^|EP)(\d+)(?:\D|$)""", RegexOption.IGNORE_CASE)
    for (show in candidates.take(4)) {
        val id = show.optLong("animeId")
        if (id <= 0) continue
        val episodes = query("episodes","animeId","$id","bangumi/$id")
            .optJSONObject("bangumi")?.entries("episodes").orEmpty()
        val entry = episodes.firstOrNull {
            episodeNumber.find(it.optString("episodeTitle"))?.groupValues?.get(1)?.toIntOrNull()==number
        } ?: episodes.singleOrNull()?.takeIf { number==1 && source.episodes.size==1 } ?: continue
        val eid = entry.optLong("episodeId")
        if (eid<=0) continue
        val raw = query("comment","episodeId","$eid","comment/$eid").entries("comments")
        if (raw.isEmpty()) continue
        val free = LongArray(lanes)
        val interval = (Services["travel"].toLongOrNull() ?: 8)*550
        return raw.mapNotNull {
            val time = it.optString("p").substringBefore(',').toDoubleOrNull() ?: return@mapNotNull null
            val text = it.optString("m").trim().replace('\n',' ').take(32)
            if (text.isBlank() || !time.isFinite() || time < 0) null else (time*1000).toLong() to text
        }.sortedBy { it.first }.mapNotNull { (t,s) ->
            val lane = free.indexOfFirst { it <= t }
            if (lane < 0) null else {
                free[lane] = t+interval
                Line(t,s,lane)
            }
        }
    }
    return emptyList()
}

@Composable
internal fun Comments(p: Playback, api: MoonApi) {
    val lanes = Services["lanes"].toIntOrNull() ?: 5
    val source = p.source
    val episode = p.episode
    var lines by remember(source.key,episode) { mutableStateOf(emptyList<Line>()) }
    LaunchedEffect(source.key,episode) {
        p.notice = "正在匹配弹幕…"
        try {
            lines = withContext(Dispatchers.Default) { comments(api,source,episode,lanes) }
            android.util.Log.i("LemurPlayback", "comments=${lines.size} episode=$episode")
            p.notice = if (lines.isEmpty()) "未匹配到本集弹幕" else "已加载 ${lines.size} 条弹幕"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val reason = (e as? ApiFailure)?.reason ?: e.javaClass.simpleName
            android.util.Log.w("LemurPlayback","comments failed $reason")
            p.notice = "弹幕加载失败 · $reason"
        }
        val message = p.notice
        delay(3200)
        if (message == p.notice) p.notice = ""
    }
    if (lines.isEmpty()) return
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true } }
    val travel = (Services["travel"].toLongOrNull() ?: 8)*1000
    val offset = Services["offset"].toLongOrNull() ?: 0
    val alpha = (Services["alpha"].toIntOrNull() ?: 90)*255/100
    val font = Services["size"].toIntOrNull() ?: 26
    var time by remember { mutableLongStateOf(p.position) }
    LaunchedEffect(p.playing,p.position,p.speed) {
        val start = p.position
        val base = android.os.SystemClock.elapsedRealtime()
        time = start
        while (p.playing) {
            delay(32)
            time = start + ((android.os.SystemClock.elapsedRealtime()-base)*p.speed).toLong()
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val now = time-offset
        paint.textSize = font*density
        val begin = lines.binarySearchBy(now-travel) { it.ms }
        for (i in (if (begin<0) -begin-1 else begin) until lines.size) {
            val line = lines[i]
            if (line.ms > now) break
            val x = size.width - (size.width+paint.measureText(line.text))*((now-line.ms)/travel.toFloat())
            val y = (line.lane+1)*paint.textSize*1.35f
            paint.setShadowLayer(4f,1f,2f,android.graphics.Color.BLACK)
            paint.color = android.graphics.Color.WHITE
            paint.alpha = alpha
            drawContext.canvas.nativeCanvas.drawText(line.text,x,y,paint)
        }
    }
}
