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
    var start by mutableLongStateOf(-1L)
        private set
    var feedback by mutableStateOf("")
        private set
    private var confirm by mutableIntStateOf(-1)
    private var saving by mutableStateOf(false)
    private var root: HttpUrl? = null
    private val urls = mutableMapOf<Int,HttpUrl?>()
    val action get() = when {
        saving -> "核验中"
        start >= 0 -> "标记广告结束"
        else -> "标记广告开始"
    }
    fun patterns() = if (enabled) rules.mapNotNull(AdPattern::parse) else emptyList()
    init { hashes.active = true }

    fun reset() {
        scope.coroutineContext.cancelChildren()
        feedback = ""
        hashes.reset()
        saving = false
        urls.clear()
        root = null
        confirm = -1
        segments = emptyList()
        start = -1
        base = ""
    }
    fun close() = scope.cancel()

    // Operate on the currently displayed playlist, including any previous cuts.
    fun mark(ms: Long): Boolean {
        if (saving) return false
        val list = playlist()
        if (list == null || !list.hasEndTag || list.segments.isEmpty()) {
            feedback = "仅支持已载入的 HLS 点播"
            return false
        }
        if (segments !== list.segments) {
            if (start >= 0) {
                reset()
                feedback = "清单已变化，请重新标记"
                return false
            }
            base = list.baseUri
            root = base.toHttpUrlOrNull()
            urls.clear()
            segments = list.segments
        }
        if (start < 0) {
            start = ms
            feedback = "已标记起点 ${clock(ms)}，广告结束时再暂停"
            return true
        }
        if (ms <= start) {
            feedback = "结束位置须晚于 ${clock(start)}，可在更多中取消标记"
            return false
        }
        val a = boundary(start)
        val stop = boundary(ms)
        if (stop <= a || stop - a > 30 || ms - start > 90000 ||
            stop - a == segments.size) {
            feedback = "未找到合适的完整分片，可在更多中取消标记"
            return false
        }
        val seconds = (timeUs(stop) - timeUs(a) + 500000) / 1000000
        val summary = "${stop-a} 片 · 约 ${seconds} 秒"
        saving = true
        feedback = "正在核验 · $summary"
        verify(a, stop - 1) { rule ->
            saving = false
            if (rule == null) {
                feedback = "核验失败，未保存，可暂停后重试"
            } else {
                if (rule !in rules) write(rules + rule)
                start = -1
                feedback = "已记录 $summary · " + if (enabled) "下次播放时匹配" else "自动移除已关闭"
            }
        }
        return true
    }

    private fun timeUs(i: Int): Long = segments.getOrNull(i)?.relativeStartTimeUs
        ?: segments.last().run { relativeStartTimeUs + durationUs }

    // Allow a short reaction delay at a splice. Never include the segment starting at stop.
    private fun boundary(ms: Long): Int {
        val us = ms * 1000
        val found = segments.binarySearchBy(us) { it.relativeStartTimeUs }
        if (found >= 0) return found
        val next = -found - 1
        val previous = (next - 1).coerceAtLeast(0)
        val candidates = listOf(previous, next)
        fun distance(i: Int) = kotlin.math.abs(timeUs(i) - us)
        return candidates.filter { i ->
            i in 1..segments.lastIndex && distance(i) <= 2_500_000 &&
                segments[i-1].relativeDiscontinuitySequence != segments[i].relativeDiscontinuitySequence
        }.minByOrNull(::distance) ?: candidates.minBy(::distance)
    }

    private fun signature(i: Int, j: Int) = (i..j).joinToString(",") { segments[it].durationUs.toString() }
    fun menu() = buildList {
        add(when {
            saving -> "正在核验广告分片"
            start >= 0 -> "取消本次标记   ${clock(start)}"
            else -> "暂停后可在播放栏标记广告"
        })
        add("直接移除   " + if (enabled) "开启" else "关闭")
        rules.forEachIndexed { i, rule ->
            add(if (confirm == i) "再按确认删除 #${i+1}" else "删除 #${i+1}   ${rule.substringBefore('|').split(',').size} 分片   ${rule.takeLast(6)}")
        }
    }

    private fun write(next: List<String>) {
        rules = next.distinct()
        prefs.edit().putStringSet("marks", rules.toSet()).apply()
    }

    fun select(row: Int) {
        if (saving) return
        val pending = confirm
        confirm = -1
        when (row) {
            0 -> { start = -1; feedback = "" }
            1 -> {
                enabled = !enabled
                prefs.edit().putBoolean("enabled", enabled).apply()
            }
            else -> if (row-2 in rules.indices) {
                if (pending == row-2) write(rules - rules[pending])
                else confirm = row-2
            }
        }
    }
    fun dismissConfirmation() { confirm = -1 }
    fun clearFeedback() { feedback = "" }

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
                    cache[address] ?: client.downloadHash(address).also { cache[address] = it }
                }
                sig + "|" + partsHash.joinToString(":")
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            done(result)
        }
    }

}

internal suspend fun OkHttpClient.downloadHash(address: HttpUrl): String = suspendCancellableCoroutine { cont ->
    val call = newCall(Request.Builder().url(address).header("User-Agent","LemurTV/0.1 Media3").build())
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
