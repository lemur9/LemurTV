package io.github.lemur9.lemurtv.player

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal class AdMarks(context: Context, private val client: OkHttpClient,
                       private val hashes: SegmentHashes,
                       private val playlist: () -> HlsMediaPlaylist?) {
    private val prefs = context.getSharedPreferences("hls-ads", 0)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var rules by mutableStateOf(prefs.getStringSet("marks", null).orEmpty().toList().sorted())
    private var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
    private var segments = emptyList<HlsMediaPlaylist.Segment>()
    private var base = ""
    private var first by mutableIntStateOf(-1)
    private var last by mutableIntStateOf(-1)
    private var status by mutableStateOf("")
    private var confirm by mutableIntStateOf(-1)
    private var index = AdIndex(rules)
    private var saving by mutableStateOf(false)
    private var root: HttpUrl? = null
    private val urls = mutableMapOf<Int,HttpUrl?>()
    private var skippedUntil = -1L
    private var lastJump = 0L
    private var positionIndex = -1
    private var previousHashCount = -1
    private var target = -1L
    init { hashes.active = enabled }

    fun reset() {
        scope.coroutineContext.cancelChildren()
        hashes.reset()
        saving = false
        urls.clear()
        root = null
        skippedUntil = -1L
        positionIndex = -1
        target = -1L
        confirm = -1
        segments = emptyList()
        first = -1
        last = -1
        status = ""
        base = ""
    }
    fun close() = scope.cancel()

    private fun locate(ms: Long): Int {
        val list = playlist() ?: return -1
        if (!list.hasEndTag || list.segments.isEmpty()) return -1
        if (base != list.baseUri || segments !== list.segments) {
            if (base.isNotEmpty()) reset()
            base = list.baseUri
            root = base.toHttpUrlOrNull()
            segments = list.segments
        }
        val found = segments.binarySearchBy(ms * 1000) { it.relativeStartTimeUs }
        return if (found >= 0) found else -found - 2
    }
    fun open(ms: Long) {
        if (saving) return
        first = locate(ms)
        last = first
        confirm = -1
        if (first < 0) {
            status = "仅支持已载入的 HLS 点播"
            return
        }
        // A short discontinuity is only an editing suggestion, never proof of an ad.
        val group = segments[first].relativeDiscontinuitySequence
        var a = first
        var b = first
        while (a > 0 && first - a < 30 && segments[a-1].relativeDiscontinuitySequence == group) a--
        while (b < segments.lastIndex && b - first < 30 && segments[b+1].relativeDiscontinuitySequence == group) b++
        if (a > 0 && b < segments.lastIndex && b - a < 30 &&
            end(b) - segments[a].relativeStartTimeUs / 1000 in 1500L..90000L) {
            first = a
            last = b
        }
        status = "确认标记 ${last-first+1} 个分片"
    }
    val watching get() = enabled && rules.isNotEmpty()

    private fun end(i: Int) = segments[i].run { (relativeStartTimeUs + durationUs + 999) / 1000 }
    private fun signature(i: Int, j: Int) = (i..j).joinToString(",") { segments[it].durationUs.toString() }
    fun menu() = buildList {
        if (first >= 0) {
            add("起点   ‹   ${clock(segments[first].relativeStartTimeUs / 1000)}   ›   #${first+1}")
            add("终点   ‹   ${clock(end(last))}   ›   #${last+1}")
        }
        add(status)
        add("自动跳过   " + if (enabled) "开启" else "关闭")
        rules.forEachIndexed { i, rule ->
            add(if (confirm == i) "再按确认删除 #${i+1}" else "删除 #${i+1}   ${rule.substringBefore('|').split(',').size} 分片   ${rule.takeLast(6)}")
        }
    }
    fun adjust(row: Int, delta: Int) {
        if (first < 0 || saving || row !in 0..1) return
        if (row == 0) first = (first + delta).coerceIn(maxOf(0,last-29),last)
        if (row == 1) last = (last + delta).coerceIn(first,minOf(first+29,segments.lastIndex))
        status = "确认保存 ${last-first+1} 个分片"
    }
    private fun write(next: List<String>) {
        rules = next.distinct()
        index = AdIndex(rules)
        positionIndex = -1
        prefs.edit().putStringSet("marks", rules.toSet()).apply()
        hashes.active = enabled
    }
    fun select(row: Int) {
        if (saving) return
        val index = row - if (first >= 0) 2 else 0
        when {
            index <= 0 && first >= 0 -> {
                val a = first
                val b = last
                saving = true
                status = "正在核验…"
                verify(a,b) { rule ->
                    saving = false
                    if (rule == null) status = "核验失败，未保存"
                    else {
                        val duplicate = rule in rules
                        if (!duplicate) write(rules + rule)
                        status = if (duplicate) "指纹已存在" else "已保存，返回继续播放"
                        android.util.Log.i("LemurAds","saved parts=${b-a+1} rules=${rules.size}")
                    }
                }
            }
            index == 1 -> {
                positionIndex = -1
                enabled = !enabled
                hashes.active = enabled
                prefs.edit().putBoolean("enabled",enabled).apply()
            }
            index >= 2 && index-2 in rules.indices -> {
                if (confirm == index-2) {
                    write(rules - rules[confirm])
                    confirm = -1
                    status = "已删除"
                } else confirm = index-2
            }
        }
    }
    private fun url(i: Int): HttpUrl? = urls.getOrPut(i) {
        val part = segments[i]
        if (part.byteRangeLength != -1L || part.fullSegmentEncryptionKeyUri != null || part.drmInitData != null) null
        else root?.resolve(part.url)?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
    }

    private fun verify(a: Int, b: Int, done: (String?) -> Unit) {
        val parts = (a..b).map { url(it) ?: return done(null) }
        val sig = signature(a,b)
        val cache = hashes.values
        scope.launch {
            val result = try {
                val partsHash = parts.map { address ->
                    cache[address] ?: downloadHash(address).also { cache[address] = it }
                }
                sig + "|" + partsHash.joinToString(":")
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            done(result)
        }
    }

    private suspend fun downloadHash(address: HttpUrl): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(Request.Builder().url(address).header("User-Agent","LemurTV/0.1 Media3").build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { cont.resumeWith(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) {
                cont.resumeWith(runCatching {
                    response.use {
                        require(it.code == 200)
                        val source = okio.HashingSource.sha256(it.body.source())
                        val buffer = okio.Buffer()
                        var total = 0L
                        while (cont.isActive) {
                            val n = source.read(buffer,32768)
                            if (n < 0) break
                            buffer.clear()
                            total += n
                            require(total <= 24L*1024*1024)
                        }
                        require(cont.isActive && total > 0)
                        source.hash.hex()
                    }
                })
            }
        })
    }

    private fun matches(i: Int): Boolean {
        val address = url(i) ?: return false
        return index.matches(hashes.values[address],segments[i].durationUs)
    }

    fun check(engine: Media3Engine) {
        if (!enabled || rules.isEmpty() || !engine.playWhenReady || !engine.seekable) return
        val ms = engine.currentPosition
        val current = locate(ms)
        if (current < 0) return
        val count = hashes.values.size
        if (current != positionIndex || previousHashCount != count) {
            positionIndex = current
            previousHashCount = count
            var i = current
            while (i < segments.size && matches(i)) i++
            target = if (i > current) end(i-1) else -1
        }
        if (target <= ms || target > engine.duration) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (skippedUntil == target && now - lastJump < 1600) return
        lastJump = now
        skippedUntil = target
        engine.seekTo(target)
        android.util.Log.i("LemurAds","skip $ms -> $target first=${current+1}")
    }
}
