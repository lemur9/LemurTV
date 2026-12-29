package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.playlist.*
import kotlinx.coroutines.*
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A separate dispatcher lets cancellation stop only speculative requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NextEpisode(private val cache: SeekCache) {
    private val client = playbackClient.newBuilder().addInterceptor(VodManifest).dispatcher(Dispatcher())
        .callTimeout(22, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var ads: AdFilter? = null
    private var job: Job? = null
    private var planned: HttpUrl? = null
    private var token = ""
    private var failures = 0
    private var retryAfter = 0L
    private var mediaReady = false
    private var pendingProbe: AdProbe? = null

    fun update(raw: String?, eligible: Boolean, ahead: Long, full: Boolean, resumeMs: Long) {
        if (!eligible || (!full && ahead < 3500)) {
            if (job?.isActive == true) stop()
            return
        }
        if (!full && ahead < 8000) return
        if ((mediaReady && pendingProbe == null) || failures >= 3 || job?.isActive == true ||
            android.os.SystemClock.elapsedRealtime() < retryAfter) return
        val url = raw?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() &&
            it.password.isEmpty() && isPlaylist(it) } ?: return
        val target = mediaTarget(url)
        if (planned == null) {
            planned = target
            token = cache.mediaId(target)
        }
        if (target != planned) return
        val plannedId = token
        val filter = ads
        val resumeProbe = pendingProbe
        val factory = if (mediaReady) null else cache.preloadFactory(plannedId,
            OkHttpDataSource.Factory(client).setUserAgent("LemurTV/1.0 Media3")) ?: return
        job = scope.launch {
            try {
                delay(350)
                var probe = resumeProbe
                if (factory != null) {
                    diagnostic { Log.d("LemurNext", "start aheadMs=$ahead") }
                    var manifest: Pair<HttpUrl, String>? = null
                    val bytes = withTimeoutOrNull(45000) {
                        fill(target, factory, resumeMs) { base, text -> manifest = base to text }
                    } ?: error("timeout")
                    check(bytes > 0)
                    ensureActive()
                    probe = manifest?.let { (base, text) -> filter?.nextProbe(base, text) }
                    withContext(Dispatchers.Main.immediate) {
                        ensureActive()
                        if (planned != target || plannedId != token) throw CancellationException()
                        mediaReady = true
                        pendingProbe = probe
                    }
                    diagnostic { Log.i("LemurNext", "prefetchedKB=${bytes / 1024}") }
                } else {
                    diagnostic { Log.d("LemurNext", "resume probe known=${probe?.count}") }
                }
                if (filter != null && probe != null) {
                    filter.prefetch(probe)
                    withContext(Dispatchers.Main.immediate) {
                        ensureActive()
                        if (pendingProbe === probe) pendingProbe = null
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                withContext(Dispatchers.Main.immediate) {
                    failures++
                    retryAfter = android.os.SystemClock.elapsedRealtime() + failures * 3000L
                    diagnostic { Log.d("LemurNext", "unavailable=${e.javaClass.simpleName} cause=${e.cause?.javaClass?.simpleName}") }
                }
            }
        }
    }

    private fun playlist(url: HttpUrl, capture: (HttpUrl, String) -> Unit): HlsPlaylist {
        val request = Request.Builder().url(url).header("User-Agent", "LemurTV/1.0 Media3").build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful && !response.body.source().request(2L * 1024 * 1024))
            val bytes = response.body.bytes()
            HlsPlaylistParser().parse(Uri.parse(response.request.url.toString()), bytes.inputStream()).also {
                if (it is HlsMediaPlaylist) capture(response.request.url, bytes.decodeToString())
            }
        }
    }

    private suspend fun fill(target: HttpUrl, factory: DataSource.Factory, resumeMs: Long, capture: (HttpUrl, String) -> Unit): Long {
        val first = playlist(target, capture)
        currentCoroutineContext().ensureActive()
        val list = when (first) {
            is HlsMediaPlaylist -> first
            is HlsMultivariantPlaylist -> {
                val variant = first.variants.firstOrNull()?.url?.toString()?.toHttpUrlOrNull() ?: return 0
                if (!variant.isHttps) return 0
                playlist(variant, capture) as? HlsMediaPlaylist ?: return 0
            }
            else -> return 0
        }
        if (!list.hasEndTag) return 0
        val base = list.baseUri.toHttpUrlOrNull() ?: return 0
        val buffer = ByteArray(32768)
        var bytes = 0L
        val limit = 16L * 1024 * 1024
        val startUs = if (resumeMs in 1 until list.durationUs / 1000) resumeMs * 1000 else 0L
        val firstIndex = list.segments.indexOfLast { it.relativeStartTimeUs <= startUs }.coerceAtLeast(0)
        diagnostic { Log.d("LemurNext", "startSegment=$firstIndex resumeMs=$resumeMs") }
        val media = list.segments.drop(firstIndex).take(7).takeWhile { it.relativeStartTimeUs < startUs + 20_000_000 }
        val init = media.firstOrNull()?.initializationSegment
        for (part in listOfNotNull(init) + media) {
            currentCoroutineContext().ensureActive()
            if (part.hasGapTag || bytes >= limit) break
            val url = base.resolve(part.url) ?: break
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) break
            val spec = DataSpec.Builder().setUri(url.toString()).setPosition(part.byteRangeOffset)
                .setLength(part.byteRangeLength).build()
            val input = factory.createDataSource()
            try {
                input.open(spec)
                while (bytes < limit) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - bytes).toInt())
                    if (count == C.RESULT_END_OF_INPUT) break
                    bytes += count
                }
            } finally { input.close() }
            diagnostic { Log.d("LemurNext", "warmKB=${bytes/1024}") }
        }
        return bytes
    }

    fun suspendWork() { if (job?.isActive == true) stop() }

    private fun stop() {
        job?.cancel()
        client.dispatcher.cancelAll()
        job = null
    }

    fun consume(url: HttpUrl): String? {
        stop()
        val match = token.takeIf { mediaReady && planned == url }
        planned = null
        failures = 0
        retryAfter = 0L
        mediaReady = false
        pendingProbe = null
        return match
    }

    fun close() {
        stop()
        scope.cancel()
    }
}
