package io.github.lemur9.lemurtv.player

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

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
    private val verified = mutableMapOf<Int, String>()
    init { hashes.active = enabled && rules.isNotEmpty() }

    fun reset() {
        scope.coroutineContext.cancelChildren()
        if (base.isNotEmpty()) hashes.reset()
        verified.clear()
        hashes.active = enabled && rules.isNotEmpty()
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
            reset()
            base = list.baseUri
            segments = list.segments
        }
        return segments.indexOfLast { it.relativeStartTimeUs <= ms * 1000 }
    }
    fun open(ms: Long) {
        first = locate(ms)
        last = first
        confirm = -1
        status = if (first < 0) "仅支持已载入的 HLS 点播" else "左右微调，确认保存整段"
    }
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
        if (first < 0) return
        if (row == 0) first = (first + delta).coerceIn(maxOf(0,last-29),last)
        if (row == 1) last = (last + delta).coerceIn(first,minOf(first+29,segments.lastIndex))
        status = "确认保存 ${last-first+1} 个分片"
    }
    private fun write(next: List<String>) {
        rules = next.distinct()
        prefs.edit().putStringSet("marks", rules.toSet()).apply()
        hashes.active = enabled && rules.isNotEmpty()
    }
    fun select(row: Int) {
        val index = row - if (first >= 0) 2 else 0
        when {
            index <= 0 && first >= 0 -> {
                val a = first
                val b = last
                status = "正在核验…"
                verify(a,b) { rule ->
                    if (rule == null) status = "核验失败，未保存"
                    else {
                        write(rules + rule)
                        verified[a] = rule
                        status = "已保存，返回继续播放"
                    }
                }
            }
            index == 1 -> {
                enabled = !enabled
                hashes.active = enabled && rules.isNotEmpty()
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
    private fun verify(a: Int, b: Int, done: (String?) -> Unit) {
        val root = base.toHttpUrlOrNull() ?: return done(null)
        val parts = segments.subList(a,b+1).toList()
        val sig = signature(a,b)
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val partsHash = mutableListOf<String>()
                    for (part in parts) {
                        ensureActive()
                        require(part.byteRangeLength == -1L && part.fullSegmentEncryptionKeyUri == null)
                        val url = requireNotNull(root.resolve(part.url))
                        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
                        val digest = MessageDigest.getInstance("SHA-256")
                        client.newCall(Request.Builder().url(url).build()).execute().use { res ->
                            require(res.code == 200)
                            val stream = res.body.byteStream()
                            val buf = ByteArray(32768)
                            var total = 0
                            while (true) {
                                ensureActive()
                                val n = stream.read(buf)
                                if (n < 0) break
                                total += n
                                require(total <= 24*1024*1024)
                                digest.update(buf,0,n)
                            }
                            require(total > 0)
                            partsHash += digest.digest().joinToString("") { "%02x".format(it) }
                        }
                    }
                    sig + "|" + partsHash.joinToString(":")
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            done(result)
        }
    }
    fun check(engine: Media3Engine) {
        if (!enabled || rules.isEmpty() || !engine.playWhenReady) return
        val ms = engine.currentPosition
        val now = locate(ms)
        if (now < 0) return
        for ((start,rule) in verified) {
            if (rule !in rules) continue
            val stop = end(start + rule.substringBefore('|').count { it == ',' })
            if (now >= start && ms < stop && stop < engine.duration) {
                engine.seekTo(stop)
                android.util.Log.i("LemurPlayback","ad skip $ms -> $stop")
                return
            }
        }
        val root = base.toHttpUrlOrNull() ?: return
        for (rule in rules) {
            val sig = rule.substringBefore('|')
            val count = sig.count { it == ',' }
            for (i in maxOf(0,now-count)..minOf(now+2,segments.lastIndex-count)) {
                if (verified.containsKey(i) || signature(i,i+count) != sig) continue
                val matches = rule.substringAfter('|').split(':').withIndex().all { (k,hash) ->
                    val part = segments[i+k]
                    val url = root.resolve(part.url)
                    url != null && part.byteRangeLength == -1L && part.fullSegmentEncryptionKeyUri == null &&
                        hashes.values[url] == hash
                }
                if (matches) verified[i] = rule
            }
        }
    }
}
