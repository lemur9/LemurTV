package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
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
                    avoid: Boolean, width: Int): List<Line> {
    val free = LongArray(lanes)
    val last=LongArray(lanes) { -30000L }
    val interval=travel * when (density) {
        "密集" -> 160L
        "稀疏" -> 900L
        else -> 480L
    }
    val ctx = currentCoroutineContext()
    return raw.mapNotNull { line ->
        val (t,s) = line
        ctx.ensureActive()
        val safe = if (avoid) (travel*1000*(s.length+1)*width/(1600+(s.length+1)*width)) else 0L
        var lane = -1
        for (i in free.indices) {
            if (free[i] > t || (avoid && last[i] + safe > t)) continue
            if (lane < 0 || free[i] < free[lane]) lane = i
        }
        if (lane < 0) null else {
            free[lane] = t+maxOf(interval,safe)
            last[lane]=t
            line.copy(lane = lane)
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
    val lanes = (height / (1.35f * font)).toInt().coerceAtLeast(1)
    DisposableEffect(track) { onDispose { track.notice = "" } }
    val episode = p.episode
    var raw by remember(track,track.revision) { mutableStateOf(emptyList<Line>()) }
    val manual=track.selected
    LaunchedEffect(track,track.revision) {
        track.failed = false
        track.status = "正在匹配弹幕…"
        track.notice = track.status
        try {
            raw = withContext(Dispatchers.Default) { track.load(manual) }
            diagnostic { android.util.Log.i("LemurPlayback", "comments=${raw.size} colored=${raw.count { it.color != -1 }} episode=$episode") }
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
            track.failed = true
            track.notice = if (reason == "未设置弹幕地址") reason else "弹幕加载失败，请稍后重试"
        }
        track.status=track.notice
        val message = track.notice
        delay(3200)
        if (message == track.notice) track.notice = ""
    }
    if (raw.isEmpty()) return
    if (p.next && Services["prefetch"] != "关闭") {
        LaunchedEffect(track, track.revision) {
            var attempted = false
            snapshotFlow {
                p.episode == track.number && p.source.key == track.source.key &&
                    p.playing && !p.loading && p.error.isEmpty() && p.preview.target == null &&
                    commentPreloadReady(p.position, p.duration, p.buffered, p.speed)
            }.collectLatest { ready ->
                if (ready && !attempted) {
                    delay(500)
                    attempted = true
                    try {
                        withContext(Dispatchers.IO) { track.preloadNext() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        diagnostic { android.util.Log.d("LemurPlayback", "comments preload skipped") }
                    }
                }
            }
        }
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        isFakeBoldText = true
        setShadowLayer(4f,1f,2f,android.graphics.Color.BLACK)
    } }
    val travel = (style["travel"].toLongOrNull() ?: 8)*1000
    val offset = (style["offset"].toLongOrNull() ?: 0)+track.offset
    val alpha = (style["alpha"].toIntOrNull() ?: 90)*255/100
    val densityMode = style["density"]
    val avoid = style["overlap"] != "关闭"
    val scale = androidx.compose.ui.platform.LocalDensity.current.density
    val lines by produceState(emptyList<Line>(), raw, lanes, travel, densityMode, avoid, font, scale) {
        value = withContext(Dispatchers.Default) {
            val measure = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                isFakeBoldText = true
                textSize = font * scale
            }
            arrange(raw,lanes,travel/1000,densityMode,avoid,font).map {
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
        object : android.util.LruCache<Line, Bitmap>(budget * 1024 * 1024) {
            override fun sizeOf(key: Line, value: Bitmap) = value.allocationByteCount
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
                    if (glyphs.get(line) != null || line.pixels !in 1f..2048f) continue
                    val bitmap = Bitmap.createBitmap(line.pixels.toInt() + 14,
                        bitmapHeight, Bitmap.Config.ARGB_8888)
                    brush.color = line.color
                    brush.alpha = alpha
                    android.graphics.Canvas(bitmap).drawText(line.text, 6f, 6f - metrics.top, brush)
                    bitmap.prepareToDraw()
                    glyphs.put(line, bitmap)
                }
                lastSecond = second
                preparedUntil = until
            }
        }
    }
    val reserved = if (p.visible && p.panel.isEmpty()) (if (p.stats) 340 else 115) else 0
    val drawHeight = minOf(height, 900 - reserved - if (reserved > 0) 265 else 0)
    val spacing = height.toFloat() / lanes
    Canvas(Modifier.fillMaxWidth().padding(top = reserved.dp).height(drawHeight.dp).graphicsLayer { clip = true }) {
        val now = time-offset
        paint.textSize = font*density
        paint.color = android.graphics.Color.WHITE
        paint.alpha = alpha
        val begin = lines.firstVisible(now.toLong() - travel)
        val canvas = drawContext.canvas.nativeCanvas
        for (i in begin until lines.size) {
            val line = lines[i]
            if (line.ms > now) break
            if ((line.lane + 1) * spacing > drawHeight + .01f) continue
            val x = size.width - (size.width+line.pixels)*((now-line.ms)/travel).toFloat()
            val y = ((line.lane + .5f) * spacing + font * .35f) * density
            if (y > size.height) continue
            val bitmap = glyphs.get(line)
            if (bitmap == null) {
                paint.color = line.color
                paint.alpha = alpha
                canvas.drawText(line.text, x, y, paint)
            }
            else canvas.drawBitmap(bitmap, x - 6f, y + top - 6f, filter)
        }
    }
}
