package io.github.lemur9.lemurtv.player

import android.graphics.Paint
import android.graphics.Bitmap
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class Line(val ms: Long, val text: String, val lane: Int, val pixels: Float = 0f)
private fun JSONObject.entries(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

internal data class LineKey(val api:MoonApi,val group:String,val episode:Int,val id:Long)
// Limit by retained lines as well as episode count, especially for feature-length films.
internal val commentCache = object : android.util.LruCache<LineKey,List<Line>>(120000) {
    override fun sizeOf(key: LineKey, value: List<Line>) = maxOf(30000, value.size)
}

internal class CommentTrack(val api:MoonApi,val source:Source,val number:Int,
    private val prefs:android.content.SharedPreferences) {
    private val root = Services.comments(api.server)
    private val independent = Services["danMode"] == "独立接口"
    private val token = if (independent) Services["token"] else ""
    private val identity=listOf(api.server,root,token,source.group,source.key,number).joinToString("|")
    private val key=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray()),android.util.Base64.NO_WRAP)
    var selected by mutableLongStateOf(prefs.getLong(key,0))
    var label by mutableStateOf(prefs.getString("title$key","").orEmpty())
    var offset by mutableIntStateOf(prefs.getInt("delay$key",0))
    private val autoKey = "auto:$key"
    private val autoTime = "autoTime:$key"
    val offsetLabel get() = secondsLabel(offset)
    var revision by mutableIntStateOf(0)
    var status by mutableStateOf("")
    var notice by mutableStateOf("")
    fun adjust(ms:Int) {
        offset=ms.coerceIn(-86400000,86400000)
        prefs.edit().putInt("delay$key",offset).apply()
    }
    fun choose(id:Long,title:String) {
        selected=id
        label=title
        prefs.edit().remove(autoKey).remove(autoTime).putLong(key,id).putString("title$key",title).apply()
        revision++
    }
    suspend fun search(word:String)=query("search","keyword",word,"search/anime").entries("animes")
        .filter { it.optLong("animeId")>0 }
    suspend fun episodes(id:Long)=query("episodes","animeId","$id","bangumi/$id")
        .optJSONObject("bangumi")?.entries("episodes").orEmpty().filter { it.optLong("episodeId")>0 }
    private suspend fun query(name: String, key: String, value: String, path: String): JSONObject {
        val args = mapOf(key to value)
        android.util.Log.i("LemurPlayback","comments request $name independent=$independent")
        if (root.isBlank()) throw ApiFailure("未设置弹幕地址")
        return if (!independent) {
            if (root == api.server) try {
                api.get("danmaku/$name", args)
            } catch (error: java.io.IOException) {
                val temporary = error is java.net.SocketTimeoutException ||
                    (error is ApiFailure && error.status in listOf(500, 502, 503, 504))
                if (!temporary) throw error
                delay(1200)
                api.get("danmaku/$name", args)
            }
            else Services.fetch(root,"api/danmaku/$name",args)
        }
        else {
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
    private fun ApiFailure.canRematch() = status in listOf(404, 410, 500)

    suspend fun load(automatic:Boolean,manual:Long):List<Line> {
        if (manual>0) return lines(manual)
        if (!automatic) return emptyList()
        val matchedId = prefs.getLong(autoKey, 0L)
        val age = System.currentTimeMillis() - prefs.getLong(autoTime, 0L)
        if (matchedId > 0 && age in 0L..86_400_000L) {
            val cached = try {
                lines(matchedId)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                android.util.Log.i("LemurPlayback", "refresh expired comment match")
                emptyList()
            }
            if (cached.isNotEmpty()) {
                android.util.Log.i("LemurPlayback", "comments match reused")
                return cached
            }
            prefs.edit().remove(autoKey).remove(autoTime).apply()
        }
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
        var failure: ApiFailure? = null
        val attempted = mutableSetOf<Long>()
        for (show in candidates.take(4)) {
            val id = show.optLong("animeId")
            if (id <= 0) continue
            val episodes = try {
                episodes(id)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                failure = e
                continue
            }
            val entry = episodes.firstOrNull {
                episodeNumber.find(it.optString("episodeTitle"))?.groupValues?.get(1)?.toIntOrNull()==number
            } ?: episodes.singleOrNull()?.takeIf { number==1 && source.episodes.size==1 } ?: continue
            val eid = entry.optLong("episodeId")
            if (eid <= 0 || !attempted.add(eid)) continue
            val result = try {
                lines(eid)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                failure = e
                continue
            }
            if (result.isNotEmpty()) {
                prefs.edit().putLong(autoKey, eid)
                    .putLong(autoTime, System.currentTimeMillis()).apply()
                return result
            }
        }
        failure?.let { throw it }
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

// A seek may land on a timestamp shared by several lanes.
private fun List<Line>.firstVisible(start: Long): Int {
    var lo = 0
    var hi = size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].ms < start) lo = mid + 1 else hi = mid
    }
    return lo
}

private suspend fun arrange(raw: List<Line>, lanes: Int, travel: Long, density: String,
                    words: String, avoid: Boolean, width: Int): List<Line> {
    val free = LongArray(lanes)
    val last=LongArray(lanes) { -30000L }
    val interval=travel * when (density) {
        "密集" -> 160L
        "稀疏" -> 900L
        else -> 480L
    }
    val blocked=words.split(',', '，').map { it.trim() }.filter { it.isNotBlank() }
    val ctx = currentCoroutineContext()
    return raw.mapNotNull { (t,s) ->
        ctx.ensureActive()
        if (blocked.any { s.contains(it,true) }) return@mapNotNull null
        val safe = if (avoid) (travel*1000*(s.length+1)*width/(1600+(s.length+1)*width)) else 0L
        var lane = -1
        for (i in free.indices) {
            if (free[i] > t || (avoid && last[i] + safe > t)) continue
            if (lane < 0 || free[i] < free[lane]) lane = i
        }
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
    DisposableEffect(track) { onDispose { track.notice = "" } }
    val episode = p.episode
    val automatic = style["mode"] != "手动"
    var raw by remember(track,track.revision,automatic) { mutableStateOf(emptyList<Line>()) }
    val manual=track.selected
    LaunchedEffect(track,track.revision,automatic) {
        track.status = "正在匹配弹幕…"
        track.notice = track.status
        try {
            raw = withContext(Dispatchers.Default) { track.load(automatic,manual) }
            android.util.Log.i("LemurPlayback", "comments=${raw.size} episode=$episode")
            track.notice = if (raw.isEmpty()) "暂无弹幕" else "已加载 ${raw.size} 条弹幕"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val reason = when (e) {
                is ApiFailure -> e.reason
                is java.net.SocketTimeoutException -> "站点响应超时"
                is java.io.IOException -> "网络连接异常"
                else -> "弹幕数据异常"
            }
            android.util.Log.w("LemurPlayback","comments failed $reason")
            track.notice = "弹幕加载失败 · $reason"
        }
        track.status=track.notice
        val message = track.notice
        delay(3200)
        if (message == track.notice) track.notice = ""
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
    val scale = androidx.compose.ui.platform.LocalDensity.current.density
    val lines by produceState(emptyList<Line>(), raw, lanes, travel, densityMode, blocked, avoid, font, scale) {
        value = withContext(Dispatchers.Default) {
            val measure = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                isFakeBoldText = true
                textSize = font * scale
            }
            arrange(raw,lanes,travel/1000,densityMode,blocked,avoid,font).map {
                ensureActive()
                it.copy(pixels = measure.measureText(it.text))
            }
        }
    }
    var time by remember { mutableDoubleStateOf(p.position.toDouble()) }
    var bucket by remember { mutableLongStateOf(0L) }
    fun publish(ms: Double) {
        time = ms
        // Glyph preparation only needs a new window on a second boundary or a seek.
        bucket = (ms.toLong() - offset) / 1000
    }
    LaunchedEffect(p.engine, p.engine.clockRevision, p.playing, p.speed, lines, offset, travel, if (p.playing) null else p.position) {
        publish(p.engine.commentPosition.toDouble())
        if (!p.playing || lines.isEmpty()) return@LaunchedEffect
        var previous = withFrameNanos { it }
        var sampled = previous
        var estimate = p.engine.commentPosition.toDouble()
        var correction = 0.0
        var debt = 0.0
        var cadence = 0.0
        while (isActive) {
            val cursor = estimate.toLong() - offset
            val upcoming = lines.firstVisible(cursor)
            if (upcoming == 0 || lines[upcoming - 1].ms + travel < cursor) {
                val gap = lines.getOrNull(upcoming)?.ms?.minus(cursor) ?: Long.MAX_VALUE
                if (gap > 240) {
                    delay(minOf(350L, ((gap - 120) / p.speed).toLong()))
                    estimate = p.engine.commentPosition.toDouble()
                    publish(estimate)
                    sampled = withFrameNanos { it }
                    previous = sampled
                    debt = 0.0
                    correction = 0.0
                    continue
                }
            }
            val frame = withFrameNanos { it }
            val elapsed = (frame - previous) / 1_000_000.0
            previous = frame
            // Spread a missed vsync over several frames, keeping the media clock authoritative.
            if (cadence == 0.0 || elapsed < cadence * 1.4 || debt > 35.0) {
                cadence = if (cadence == 0.0) elapsed else cadence * 0.9 + elapsed * 0.1
            }
            val advance = minOf(elapsed, maxOf(10.0, cadence * 1.15, elapsed + debt - 48.0))
            val repay = minOf(debt, advance * 0.075)
            debt += elapsed - advance - repay
            estimate += (advance + repay) * p.speed * (1.0 + correction)
            if (frame - sampled >= 100_000_000L) {
                val error = p.engine.commentPosition - estimate
                if (kotlin.math.abs(error) > 180) {
                    estimate += error
                    debt = 0.0
                    correction = 0.0
                } else {
                    val drift = error - debt * p.speed
                    val target = if (kotlin.math.abs(drift) < 12) 0.0 else (drift / 1200).coerceIn(-.025, .025)
                    correction += (target - correction) * 0.25
                }
                sampled = frame
            }
            publish(estimate)
        }
    }
    // Rasterize text and shadows once off the render path. Keep only a short window in memory.
    val context = androidx.compose.ui.platform.LocalContext.current
    val budget = remember(context) {
        if (context.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice) 3 else 6
    }
    val glyphs = remember(lines, font, scale, alpha, budget) {
        object : android.util.LruCache<String, Bitmap>(budget * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }
    val filter = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val top = remember(font, scale) { Paint(paint).apply { textSize = font * scale }.fontMetrics.top }
    LaunchedEffect(glyphs, offset, travel) {
        val brush = Paint(paint).apply {
            textSize = font * scale
            color = android.graphics.Color.WHITE
            this.alpha = alpha
        }
        val metrics = brush.fontMetrics
        val bitmapHeight = (metrics.bottom - metrics.top).toInt() + 14
        var preparedUntil = Long.MIN_VALUE
        var lastSecond = Long.MIN_VALUE
        snapshotFlow { bucket }.collectLatest { second ->
            withContext(Dispatchers.Default) {
                // Avoid touching every visible bitmap again at each second boundary.
                val from = if (second == lastSecond + 1) preparedUntil else second * 1000 - travel
                val until = second * 1000 + 3200
                for (i in lines.firstVisible(from) until lines.size) {
                    ensureActive()
                    val line = lines[i]
                    if (line.ms >= until) break
                    if (glyphs.get(line.text) != null || line.pixels !in 1f..2048f) continue
                    val bitmap = Bitmap.createBitmap(line.pixels.toInt() + 14,
                        bitmapHeight, Bitmap.Config.ARGB_8888)
                    android.graphics.Canvas(bitmap).drawText(line.text, 6f, 6f - metrics.top, brush)
                    bitmap.prepareToDraw()
                    glyphs.put(line.text, bitmap)
                }
                lastSecond = second
                preparedUntil = until
            }
        }
    }
    val reserved = if (p.visible && p.panel.isEmpty()) (if (p.stats) 340 else 115) else 0
    val drawHeight = minOf(lanes * font * 1.35f + font, (900 - reserved - if (reserved > 0) 265 else 0).toFloat())
    Canvas(Modifier.fillMaxWidth().padding(top = reserved.dp).height(drawHeight.dp).graphicsLayer()) {
        val now = time-offset
        paint.textSize = font*density
        paint.color = android.graphics.Color.WHITE
        paint.alpha = alpha
        val begin = lines.firstVisible(now.toLong() - travel)
        val canvas = drawContext.canvas.nativeCanvas
        for (i in begin until lines.size) {
            val line = lines[i]
            if (line.ms > now) break
            val x = size.width - (size.width+line.pixels)*((now-line.ms)/travel).toFloat()
            val y = (line.lane+1)*paint.textSize*1.35f
            if (y > size.height) continue
            val bitmap = glyphs.get(line.text)
            if (bitmap == null) canvas.drawText(line.text, x, y, paint)
            else canvas.drawBitmap(bitmap, x - 6f, y + top - 6f, filter)
        }
    }
}
