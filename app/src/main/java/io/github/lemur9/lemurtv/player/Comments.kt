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

internal data class Line(val ms: Long, val text: String, val lane: Int)
private fun JSONObject.entries(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

internal data class LineKey(val api:MoonApi,val group:String,val episode:Int,val id:Long)
internal val commentCache = android.util.LruCache<LineKey,List<Line>>(4)

internal class CommentTrack(val api:MoonApi,val source:Source,val number:Int,
    private val prefs:android.content.SharedPreferences) {
    private val root = Services["dan"]
    private val identity=listOf(api.server,root,Services["token"],source.group,source.key,number).joinToString("|")
    private val key=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray()),android.util.Base64.NO_WRAP)
    var selected by mutableLongStateOf(prefs.getLong(key,0))
    var label by mutableStateOf(prefs.getString("title$key","").orEmpty())
    var offset by mutableIntStateOf(prefs.getInt("delay$key",0))
    val offsetLabel get() = secondsLabel(offset)
    var revision by mutableIntStateOf(0)
    var status by mutableStateOf("")
    fun adjust(ms:Int) {
        offset=ms.coerceIn(-86400000,86400000)
        prefs.edit().putInt("delay$key",offset).apply()
    }
    fun choose(id:Long,title:String) {
        selected=id
        label=title
        prefs.edit().putLong(key,id).putString("title$key",title).apply()
        revision++
    }
    suspend fun search(word:String)=query("search","keyword",word,"search/anime").entries("animes")
        .filter { it.optLong("animeId")>0 }
    suspend fun episodes(id:Long)=query("episodes","animeId","$id","bangumi/$id")
        .optJSONObject("bangumi")?.entries("episodes").orEmpty().filter { it.optLong("episodeId")>0 }
    private suspend fun query(name: String, key: String, value: String, path: String): JSONObject {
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
            val endpoint = "${prefix}api/v2/$path"
            try {
                Services.fetch(root,endpoint,params)
            } catch (e:java.io.IOException) {
                currentCoroutineContext().ensureActive()
                if (e is ApiFailure || e is javax.net.ssl.SSLPeerUnverifiedException || e.cause is java.security.cert.CertificateException) throw e
                delay(600)
                Services.fetch(root,endpoint,params)
            }
        }
    }
    suspend fun load(automatic:Boolean,manual:Long):List<Line> {
        if (manual>0) return lines(manual)
        if (!automatic) return emptyList()
        val title = source.film.name.withoutYear(source.film.year())
        val year = source.film.year()
        val (base,season)=seasonTitle(title)
        val candidates = search(base)
            .filter {
                val date = it.optString("startDate").take(4)
                val name = it.optString("animeTitle").substringBefore("【").substringBefore("〖")
                val clean=name.replace(Regex("""[（(](?:19|20)\d{2}[）)]"""),"").trim()
                val (other,index)=seasonTitle(clean)
                other.normalTitle().removeSuffix(year)==base.normalTitle() && (season ?: 1)==(index ?: 1) &&
                    (year.isEmpty() || date.toIntOrNull()==null || date==year)
            }.sortedByDescending {
                val platform=it.optString("animeTitle").substringAfterLast("from ","").trim()
                (if (it.optString("startDate").startsWith(year)) 2 else 0) +
                    (if (platform.isNotBlank() && source.name.contains(platform,true)) 1 else 0)
            }
        val episodeNumber = Regex("""(?:第\s*|^|EP)(\d+)(?:\D|$)""", RegexOption.IGNORE_CASE)
        for (show in candidates.take(4)) {
            val id = show.optLong("animeId")
            if (id <= 0) continue
            val episodes = episodes(id)
            val entry = episodes.firstOrNull {
                episodeNumber.find(it.optString("episodeTitle"))?.groupValues?.get(1)?.toIntOrNull()==number
            } ?: episodes.singleOrNull()?.takeIf { number==1 && source.episodes.size==1 } ?: continue
            val eid = entry.optLong("episodeId")
            if (eid<=0) continue
            val result=lines(eid)
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }
    private suspend fun lines(eid:Long):List<Line> {
        val tag=LineKey(api,key,number,eid)
        commentCache.get(tag)?.let { return it }
        val raw = query("comment","episodeId","$eid","comment/$eid").entries("comments")
        if (raw.isEmpty()) return emptyList()
        return raw.mapNotNull {
            val time = it.optString("p").substringBefore(',').toDoubleOrNull() ?: return@mapNotNull null
            val text = it.optString("m").trim().replace('\n',' ').take(32)
            if (text.isBlank() || !time.isFinite() || time < 0) null else Line((time*1000).toLong(),text,0)
        }.sortedBy { it.ms }.also { commentCache.put(tag,it) }
    }
}

private fun arrange(raw: List<Line>, lanes: Int, travel: Long, density: String,
                    words: String, avoid: Boolean, width: Int): List<Line> {
    val free = LongArray(lanes)
    val last=LongArray(lanes) { -30000L }
    val interval=travel * when (density) {
        "密集" -> 160L
        "稀疏" -> 900L
        else -> 480L
    }
    val blocked=words.split(',', '，').map { it.trim() }.filter { it.isNotBlank() }
    return raw.mapNotNull { (t,s) ->
        if (blocked.any { s.contains(it,true) }) return@mapNotNull null
        val safe = if (avoid) (travel*1000*(s.length+1)*width/(1600+(s.length+1)*width)) else 0L
        val lane = free.indices.filter { free[it]<=t && (!avoid || last[it]+safe<=t) }.minByOrNull { free[it] } ?: -1
        if (lane < 0) null else {
            free[lane] = t+maxOf(interval,safe)
            last[lane]=t
            Line(t,s,lane)
        }
    }
}

@Composable
internal fun Comments(p: Playback, track: CommentTrack, style: CommentStyle) {
    val height=when (style["area"]) {
        "上三分之一" -> 300
        "上半屏" -> 450
        "上四分之三" -> 675
        else -> 900
    }
    val font = style["size"].toIntOrNull() ?: 26
    val lanes = minOf(style["lanes"].toIntOrNull() ?: 5,(height/(1.35f*font)).toInt().coerceAtLeast(1))
    DisposableEffect(track) { onDispose { if (p.notice.contains("弹幕")) p.notice="" } }
    val episode = p.episode
    val automatic = style["mode"] != "手动"
    var raw by remember(track,track.revision,automatic) { mutableStateOf(emptyList<Line>()) }
    val manual=track.selected
    LaunchedEffect(track,track.revision,automatic) {
        track.status = "正在匹配弹幕…"
        p.notice = track.status
        try {
            raw = withContext(Dispatchers.Default) { track.load(automatic,manual) }
            android.util.Log.i("LemurPlayback", "comments=${raw.size} episode=$episode")
            p.notice = if (raw.isEmpty()) "暂无弹幕，请在弹幕面板手动匹配" else "已加载 ${raw.size} 条弹幕"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val reason = (e as? ApiFailure)?.reason ?: e.javaClass.simpleName
            android.util.Log.w("LemurPlayback","comments failed $reason")
            p.notice = "弹幕加载失败 · $reason"
        }
        track.status=p.notice
        val message = p.notice
        delay(3200)
        if (message == p.notice) p.notice = ""
    }
    if (raw.isEmpty()) return
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        isFakeBoldText = true
        setShadowLayer(4f,1f,2f,android.graphics.Color.BLACK)
    } }
    val travel = (style["travel"].toLongOrNull() ?: 8)*1000
    val offset = (style["offset"].toLongOrNull() ?: 0)+track.offset
    val alpha = (style["alpha"].toIntOrNull() ?: 90)*255/100
    val densityMode = style["density"]
    val blocked = style["block"]
    val avoid = style["overlap"] != "关闭"
    val lines by produceState(emptyList<Line>(), raw, lanes, travel, densityMode, blocked, avoid, font) {
        value = withContext(Dispatchers.Default) {
            arrange(raw,lanes,travel/1000,densityMode,blocked,avoid,font)
        }
    }
    val widths = remember(lines, font, androidx.compose.ui.platform.LocalDensity.current.density) {
        FloatArray(lines.size)
    }
    var time by remember { mutableLongStateOf(p.position) }
    LaunchedEffect(p.engine, p.playing, p.speed, if (p.playing) null else p.position) {
        time = p.engine.currentPosition
        if (!p.playing) return@LaunchedEffect
        var previous = withFrameNanos { it }
        var estimate = p.engine.currentPosition.toDouble()
        var sampled = previous
        while (isActive) {
            val frame = withFrameNanos { it }
            estimate += (frame - previous) / 1_000_000.0 * p.speed
            previous = frame
            if (frame - sampled >= 100_000_000L) {
                val error = p.engine.currentPosition - estimate
                estimate += if (kotlin.math.abs(error) > 200) error else error * 0.12
                sampled = frame
            }
            time = estimate.toLong()
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val now = p.original(time)-offset
        paint.textSize = font*density
        paint.color = android.graphics.Color.WHITE
        paint.alpha = alpha
        val reserved = if (p.visible && p.panel.isEmpty()) (if (p.stats) 340f else 115f)*density else 0f
        val begin = lines.binarySearchBy(now-travel) { it.ms }
        for (i in (if (begin<0) -begin-1 else begin) until lines.size) {
            val line = lines[i]
            if (line.ms > now) break
            if (widths[i] == 0f) widths[i] = paint.measureText(line.text)
            val x = size.width - (size.width+widths[i])*((now-line.ms)/travel.toFloat())
            val y = reserved + (line.lane+1)*paint.textSize*1.35f
            if (reserved > 0f && y > size.height - 265f*density) continue
            drawContext.canvas.nativeCanvas.drawText(line.text,x,y,paint)
        }
    }
}
