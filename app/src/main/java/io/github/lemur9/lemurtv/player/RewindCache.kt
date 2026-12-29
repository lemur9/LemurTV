package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.HlsManifest
import kotlinx.coroutines.*
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

/** Fill the gap before a cold resume without fetching another playlist. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class RewindCache(private val cache: SeekCache) {
    private val client = playbackClient.newBuilder().dispatcher(Dispatcher())
        .callTimeout(20, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var pending = false
    private var attempts = 0
    private var anchor = 0L

    fun arm(enabled: Boolean, start: Long = 0L) {
        stop()
        anchor = start
        pending = enabled
        attempts = 0
    }

    fun stop() {
        if (job?.isActive == true) {
            pending = attempts < 3
            job?.cancel()
            client.dispatcher.cancelAll()
        }
        job = null
    }

    fun update(active: Boolean, ahead: Long, position: Long, id: String?, manifest: Any?) {
        if (!active || ahead < 5000) return stop()
        if (!pending || ahead < 12000 || id == null) return
        if (position > anchor + 30000 || position < anchor - 1000) {
            pending = false
            return
        }
        val origin = anchor
        val list = (manifest as? HlsManifest)?.mediaPlaylist ?: return
        val factory = cache.preloadFactory(id, OkHttpDataSource.Factory(client).setUserAgent("LemurTV/1.0 Media3")) ?: return
        pending = false
        if (!list.hasEndTag) return
        attempts++
        diagnostic { Log.d("LemurCache", "rewind start aheadMs=$ahead") }
        job = scope.launch {
            try {
                val base = list.baseUri.toHttpUrlOrNull() ?: return@launch
                val start = list.segments.indexOfLast { it.relativeStartTimeUs <= origin * 1000 }
                val buffer = ByteArray(32768)
                var bytes = 0
                val limit = 8 * 1024 * 1024
                for (i in start - 1 downTo maxOf(0, start - 8)) {
                    ensureActive()
                    val part = list.segments[i]
                    if (part.relativeStartTimeUs + part.durationUs <= (origin - 21000) * 1000 || bytes >= limit) break
                    if (part.hasGapTag) continue
                    val url = base.resolve(part.url) ?: break
                    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) break
                    val input = factory.createDataSource()
                    try {
                        input.open(DataSpec.Builder().setUri(url.toString()).setPosition(part.byteRangeOffset)
                            .setLength(part.byteRangeLength).build())
                        while (bytes < limit) {
                            ensureActive()
                            val n = input.read(buffer, 0, minOf(buffer.size, limit - bytes))
                            if (n == C.RESULT_END_OF_INPUT) break
                            bytes += n
                        }
                    } finally { input.close() }
                }
                diagnostic { Log.d("LemurCache", "rewindKB=${bytes / 1024}") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                diagnostic { Log.d("LemurCache", "rewind unavailable ${e.javaClass.simpleName}") }
                delay(2000)
                withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    pending = attempts < 3
                }
            }
        }
    }

    fun close() {
        stop()
        scope.cancel()
    }
}
