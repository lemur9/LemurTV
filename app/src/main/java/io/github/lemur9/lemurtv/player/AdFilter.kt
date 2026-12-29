package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.hls.playlist.*
import androidx.media3.exoplayer.upstream.ParsingLoadable
import kotlinx.coroutines.*
import okhttp3.Dispatcher as HttpDispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.buffer
import okio.source
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AdFilter(context: Context, private val policy: AdPolicy) : HlsPlaylistParserFactory {
    private val app = context.applicationContext
    private val cache by lazy { app.getSharedPreferences("ad-plans", Context.MODE_PRIVATE) }
    private val client = playbackClient.newBuilder().dispatcher(HttpDispatcher().apply {
        maxRequestsPerHost = 6
    }).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var closed = false
    private val delegate = DefaultHlsPlaylistParserFactory()
    @Volatile var times = AdTimes()
        private set
    @Volatile private var pending: (() -> AdProbe?)? = null
    @Volatile private var rolling: AdProbe? = null
    @Volatile private var skips = emptyList<LongRange>()
    private var job: Job? = null
    private var applied = emptySet<Int>()
    private var retries = if (policy == AdPolicy.IKUN) 5 else 2
    private var nextCheck = 0L
    private val ttl = TimeUnit.DAYS.toMillis(30)

    private fun saved(list: AdPlaylist): Pair<Set<Int>, Boolean>? {
        val value = cache.getString(list.id, null) ?: return null
        val age = System.currentTimeMillis() - (value.substringBefore(':').removeSuffix("+").toLongOrNull() ?: return null)
        if (age !in 0..ttl) return null
        val indices = value.substringAfter(':').substringBefore('|').split(',').filter { it.isNotEmpty() }.map { it.toInt() }.toSet()
        return indices.takeIf(list::valid)?.let { it to value.substringBefore(':').endsWith("+") }
    }

    private fun resumeProbe(list: AdPlaylist, complete: Boolean?, preload: Boolean = false): AdProbe {
        val probe = AdProbe(list, client, preload)
        if (complete == false) {
            val snapshot = cache.getString(list.id, null)?.substringAfter('|', "")
            if (!snapshot.isNullOrEmpty()) try {
                probe.restore(snapshot)
            } catch (_: RuntimeException) {
                Log.w("LemurAds", "invalid snapshot")
            }
        }
        return probe
    }

    private fun save(probe: AdProbe, cuts: Set<Int>, complete: Boolean) {
        val list = probe.list
        if (!complete && cuts.isEmpty() && probe.count == 0) return
        val snapshot = if (complete) "" else "|" + probe.snapshot()
        val flag = if (complete) "+" else ""
        val edit = cache.edit()
        val entries = cache.all
        if (entries.size >= 256) entries.entries.sortedBy { it.value.toString() }.take(32).forEach { edit.remove(it.key) }
        edit.putString(list.id, "${System.currentTimeMillis()}$flag:${cuts.joinToString(",")}$snapshot").apply()
    }

    override fun createPlaylistParser() = intercept(delegate.createPlaylistParser())
    override fun createPlaylistParser(master: HlsMultivariantPlaylist, previous: HlsMediaPlaylist?):
        ParsingLoadable.Parser<HlsPlaylist> {
        val parser = delegate.createPlaylistParser(master, previous)
        return if (master.variants.size == 1 && master.audios.isEmpty() && master.subtitles.isEmpty() &&
            previous == null) intercept(parser) else parser
    }

    private fun intercept(parser: ParsingLoadable.Parser<HlsPlaylist>) =
        ParsingLoadable.Parser<HlsPlaylist> { uri, input ->
            val src = input.source().buffer()
            if (src.request(2L * 1024 * 1024)) return@Parser parser.parse(uri, src.inputStream())
            val bytes = src.readByteArray()
            val original = parser.parse(uri, bytes.inputStream())
            if (original !is HlsMediaPlaylist || !original.hasEndTag) return@Parser original
            try {
                val base = uri.toString().toHttpUrlOrNull() ?: return@Parser original
                val text = bytes.decodeToString()
                if (!text.contains("#EXT-X-DISCONTINUITY")) return@Parser original
                val id = AdPlaylist.cacheId(base, text, policy)
                // Only an existing plan can shorten this playback. Defer cold grouping and
                // segment URL resolution until the first buffered playback tick.
                if (!cache.contains(id)) {
                    if (!closed) pending = {
                        AdPlaylist.read(base, text, policy, id)?.let { AdProbe(it, client) }
                    }
                    return@Parser original
                }
                val list = AdPlaylist.read(base, text, policy, id) ?: return@Parser original
                val start = SystemClock.elapsedRealtime()
                val hit = saved(list)
                val probe = resumeProbe(list, hit?.second)
                val drop = hit?.first.orEmpty()
                if (closed) return@Parser original
                diagnostic { Log.i("LemurAds", "open hit=${hit != null} known=${probe.count}/${list.groups.size} cuts=${drop.size} ms=${SystemClock.elapsedRealtime()-start}") }
                val filtered = if (drop.isEmpty()) original else
                    parser.parse(uri, list.render(drop).byteInputStream()) as HlsMediaPlaylist
                val removed = drop.map(list.groups::get)
                check(kotlin.math.abs((original.durationUs-filtered.durationUs)/1000 - removed.sumOf { it.end-it.start }) < 100)
                applied = drop
                times = AdTimes(removed)
                if (hit?.second != true && !probe.complete) rolling = probe
                filtered
            } catch (e: Exception) {
                Log.w("LemurAds", "original: ${e.javaClass.simpleName}")
                original
            }
        }

    fun nextProbe(base: HttpUrl, text: String): AdProbe? = runCatching {
        val list = AdPlaylist.read(base, text, policy) ?: return null
        val complete = saved(list)?.second
        if (complete == true) return null
        resumeProbe(list, complete, preload = true)
    }.getOrNull()

    suspend fun prefetch(probe: AdProbe) {
        val list = probe.list
        val existing = saved(list)?.first.orEmpty()
        val opening = probe.opening()
        val start = SystemClock.elapsedRealtime()
        if (opening.size < list.groups.size) {
            val first = probe.scan(opening, 3, 3500)
            if (first.isNotEmpty()) {
                if (list.valid(existing + first)) save(probe, existing + first, false)
                diagnostic { Log.i("LemurAds", "next verified=${first.size} ms=${SystemClock.elapsedRealtime()-start}") }
            }
        }
        val remaining = (15000 - (SystemClock.elapsedRealtime()-start)).coerceAtLeast(1)
        val cuts = probe.scan(list.repeatedWindow() ?: list.groups.indices, 3, remaining)
        if (list.valid(existing + cuts)) save(probe, existing + cuts, probe.complete)
        diagnostic { Log.i("LemurAds", "next known=${probe.count}/${list.groups.size} cuts=${cuts.size} complete=${probe.complete}") }
    }

    fun pause() {
        job?.cancel()
    }

    // Rolling skips remain on the player timeline. Already excised cuts do not.
    fun commentTime(position: Long): Long {
        var result = position
        for (skip in skips) {
            val start = times.playback(skip.first)
            val end = times.playback(skip.last + 1)
            result -= (position - start).coerceIn(0, end - start)
        }
        return result
    }

    fun nextAd(position: Long): LongRange? {
        val skip = skips.firstOrNull { times.playback(it.last + 1) > position } ?: return null
        return times.playback(skip.first) until times.playback(skip.last + 1)
    }

    fun tick(position: Long, ahead: Long) {
        val now = SystemClock.elapsedRealtime()
        val original = times.original(position)
        if (rolling == null && pending == null) return
        if (ahead < 3500) { pause(); return }
        if (ahead < 8000 || now < nextCheck || job?.isCompleted == false) return
        nextCheck = now + 5000
        job = scope.launch {
            try {
                val probe = rolling ?: run {
                    val parsed = pending?.invoke()
                    pending = null
                    rolling = parsed
                    parsed ?: return@launch
                }
                ensureActive()
                val groups = probe.list.groups
                val lo = (groups.indexOfLast { it.start <= original } - 2).coerceAtLeast(0)
                val hi = (groups.indexOfLast { it.start <= original + 75000 } + 1).coerceAtMost(groups.lastIndex)
                // iKun needs one complete bridge, not a scan of the whole episode.
                val window = probe.list.repeatedWindow()
                if (window != null && (window.isEmpty() || retries == 0)) {
                    rolling = null
                    return@launch
                }
                val priority = window ?: if (retries > 0) probe.opening().takeIf { it.size <= 24 } else null
                val targets = when {
                    window != null -> window
                    priority == null -> lo..hi
                    else -> (lo..hi).toList() + priority.filter { it !in lo..hi }
                }
                val before = probe.count
                val cuts = probe.scan(targets, if (ahead >= 16000) 2 else 1, 3500)
                if (priority != null) retries--
                ensureActive()
                val confirmed = applied + cuts
                if (!probe.list.valid(confirmed)) return@launch
                val intervals = confirmed.sorted().map { groups[it] }.filter { times.playback(it.end) > times.playback(it.start) }
                skips = intervals.fold(emptyList()) { acc, g ->
                    if (acc.lastOrNull()?.last?.plus(1) == g.start)
                        acc.dropLast(1) + listOf(acc.last().first until g.end)
                    else acc + listOf(g.start until g.end)
                }
                val complete = probe.complete || (window != null && probe.verifiedWindow(window))
                if (probe.count != before || complete || !applied.containsAll(cuts)) {
                    diagnostic { Log.i("LemurAds", "known=${probe.count} verified groups=${confirmed.size} complete=$complete") }
                    save(probe, confirmed, complete)
                    applied = confirmed
                }
                if (complete || (window != null && retries == 0)) {
                    rolling = null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Log.w("LemurAds", "probe unavailable") }
        }
    }

    fun close() {
        closed = true
        pending = null
        scope.cancel()
        client.dispatcher.cancelAll()
    }
}
