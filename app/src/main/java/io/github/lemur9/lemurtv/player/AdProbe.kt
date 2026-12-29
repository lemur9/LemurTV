package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import androidx.media3.container.NalUnitUtil
import kotlinx.coroutines.*
import okhttp3.*
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs

private data class VideoHead(val pts: Long, val size: Int)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun decodeHead(b: ByteArray): VideoHead? {
    fun u(i: Int) = b[i].toInt() and 255
    for (i in 0 until b.size - 188) {
        if (u(i) != 71 || u(i + 188) != 71 || u(i + 1) and 64 == 0) continue
        val j = i + 4 + if (u(i + 3) and 32 != 0) 1 + u(i + 4) else 0
        if (j + 14 > i + 188 || u(j) != 0 || u(j+1) != 0 || u(j+2) != 1 ||
            u(j+3) !in 224..239 || u(j+7) and 128 == 0) continue
        val ticks = (u(j+9) and 14) * 536870912L + u(j+10) * 4194304 +
            (u(j+11) shr 1) * 32768 + u(j+12) * 128 + (u(j+13) shr 1)
        var size = 0
        for (p in j+9+u(j+8) until i+184) {
            if (u(p) == 0 && u(p+1) == 0 && u(p+2) == 1 && u(p+3) == 103) {
                size = runCatching {
                    val sps = NalUnitUtil.parseSpsNalUnit(b, p+3, i+188)
                    sps.width * 65536 + sps.height
                }.getOrDefault(0)
                break
            }
        }
        return VideoHead(ticks / 90, size)
    }
    return null
}

internal class AdProbe(val list: AdPlaylist, private val client: OkHttpClient, private val preload: Boolean = false) {
    private val groups = list.groups
    private val heads = ConcurrentHashMap<Int, VideoHead>()
    private val tails = ConcurrentHashMap<Int, VideoHead>()
    private val session = System.identityHashCode(this)
    private fun trace(event: String, group: Int) {
        if (preload && android.util.Log.isLoggable("LemurProbe", android.util.Log.VERBOSE)) {
            diagnostic { android.util.Log.v("LemurProbe", "session=$session $event=$group known=$count") }
        }
    }
    val count get() = heads.size
    // Persist only parsed timestamps and dimensions.
    fun snapshot(): String = listOf(heads, tails).joinToString(";") { map ->
        map.entries.joinToString(",") { (i, h) -> "$i/${h.pts}/${h.size}" }
    }

    fun restore(value: String) {
        val parsed = value.split(';').map { rows ->
            rows.split(',').filter { it.isNotBlank() }.associate {
                val (index, pts, size) = it.split('/')
                index.toInt().also { n -> require(n in groups.indices) } to VideoHead(pts.toLong(), size.toInt())
            }
        }
        require(parsed.size == 2)
        heads.putAll(parsed[0])
        tails.putAll(parsed[1])
        pending = true // Recheck candidates before declaring completion.
    }

    private var pending = false
    val complete get() = count == groups.size && !pending
    companion object {
        private val blocked = ConcurrentHashMap<String, Long>()
    }

    private suspend fun probe(url: HttpUrl): VideoHead? = suspendCancellableCoroutine { cont ->
        if ((blocked[url.host] ?: 0) > android.os.SystemClock.elapsedRealtime()) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val req = Request.Builder().url(url).header("User-Agent","LemurTV/1.0 Media3")
            .header("Range","bytes=0-16383").build()
        val call = client.newCall(req)
        call.timeout().timeout(3, TimeUnit.SECONDS)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (it.code == 403 || it.code == 429)
                            blocked[url.host] = android.os.SystemClock.elapsedRealtime() + 1800000
                        if (!it.isSuccessful) null else decodeHead(it.body.source().readByteArray(16384))
                    }
                }.getOrNull()
                cont.resume(result)
            }
        })
    }

    fun verifiedWindow(indices: List<Int>) = !pending && indices.all(heads::containsKey)

    fun opening(): List<Int> {
        list.repeatedWindow()?.let { return it }
        val likely = groups.indices.filter { it in 1 until groups.lastIndex && groups[it].priority }
        return if (likely.size in 1..8) likely.flatMap { listOf(it, it-1, it+1) }.distinct()
        else groups.indices.toList()
    }

    suspend fun scan(range: Iterable<Int>, workers: Int, budget: Long): Set<Int> {
        val queue = java.util.concurrent.ConcurrentLinkedQueue(range.filter { !heads.containsKey(it) })
        withTimeoutOrNull(budget) {
            repeat(workers) {
                launch {
                    while (isActive) {
                        val i = queue.poll() ?: break
                        trace("request", i)
                        val result = probe(groups[i].first) ?: continue
                        heads[i] = result
                        trace("saved", i)
                    }
                }
            }
        }
        val candidates = mutableListOf<IntRange>()
        for (i in 1 until groups.lastIndex) {
            val prev = heads[i-1] ?: continue
            val ad = heads[i] ?: continue
            if (ad.pts !in 0..3000) continue
            // A long opening group can start near zero. Check the clock at the splice.
            val previous = groups[i - 1]
            val bridge = prev.pts + (previous.end - previous.start)
            if (bridge < 5000) continue
            for (last in i..minOf(i+1, groups.lastIndex-1)) {
                val after = heads[last+1] ?: continue
                val length = groups[last].end - groups[i].start
                if (length !in 8000..60000 || abs(after.pts - bridge) > 200) continue
                if (prev.size != after.size && prev.size != 0 && after.size != 0) continue
                if ((i..last).all { j ->
                    val h = heads[j] ?: return@all false
                    abs(h.pts - ad.pts - (groups[j].start - groups[i].start)) <= 250
                }) candidates.add(i..last)
                break
            }
        }
        // Verify tails concurrently. One slow insertion must not prevent checking later ones.
        val missing = candidates.flatten().distinct().filter { !tails.containsKey(it) }
        val verify = java.util.concurrent.ConcurrentLinkedQueue(missing)
        withTimeoutOrNull(1500) {
            repeat(minOf(workers, missing.size)) {
                launch {
                    while (isActive) {
                        val j = verify.poll() ?: break
                        val g = groups[j]
                        if (g.first != g.last) trace("tail", j)
                        val end = if (g.first == g.last) heads[j] else probe(g.last)
                        if (end != null) {
                            tails[j] = end
                            trace("verifiedTail", j)
                        }
                    }
                }
            }
        }
        pending = missing.any { !tails.containsKey(it) }
        val found = candidates.filter { run ->
            run.all { j ->
                val g = groups[j]
                val h = heads.getValue(j)
                val end = tails[j] ?: return@all false
                abs(end.pts - h.pts - (g.lastStart - g.start)) <= 250 &&
                    (h.size == 0 || end.size == 0 || end.size == h.size)
            }
        }.flatten().toSet()
        return list.confirmed(found)
    }
}
