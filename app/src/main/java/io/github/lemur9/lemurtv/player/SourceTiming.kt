package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.os.SystemClock
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.util.Log
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.Source
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun mediaClient() = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
    .followSslRedirects(false)
    .addNetworkInterceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps || req.url.username.isNotEmpty() || req.url.password.isNotEmpty()) {
            throw IOException("Only HTTPS media is supported")
        }
        chain.proceed(req.newBuilder().removeHeader("Cookie").removeHeader("Authorization").build())
    }

internal fun isPlaylist(url: HttpUrl) = url.encodedPath.contains(".m3u8",true) || url.encodedPath.contains("proxy-m3u8") ||
        url.encodedPath.endsWith("/m3u8")

internal fun mediaTarget(url: HttpUrl): HttpUrl {
    val hls = isPlaylist(url)
    val proxy = Services["proxy"]
    return when {
        !hls || proxy.isBlank() -> url
        "{url}" in proxy -> proxy.replace("{url}", android.net.Uri.encode(url.toString())).toHttpUrl()
        else -> proxy.toHttpUrl().newBuilder().addQueryParameter("url",url.toString()).build()
    }
}

internal val playbackClient by lazy { mediaClient().build() }
private val probes = playbackClient.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
private val permits = Semaphore(3)
private data class Sample(
    val next: HttpUrl?,
    val latency: Long,
    val height: Int? = null,
    val bitrate: Long? = null,
    val duration: Double? = null,
    val speed: Long = 0,
    val length: Long = -1,
    val key: SegmentKey? = null,
    val encrypted: ByteArray? = null
)

internal data class Metrics(val height: Int?, val speed: Long, val latency: Long, val bitrate: Long?)
private data class Measurement(
    val metrics: Metrics? = null, val failure: String = "测速失败",
    val retryable: Boolean = false, val measuredAt: Long = SystemClock.elapsedRealtime()
)
private class StatusError(val code: Int) : IOException()

private suspend fun <T> fetch(url: HttpUrl, read: (Response, Long) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("User-Agent", "LemurTV/1.0 Media3").build()
        val call = probes.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        val started = SystemClock.elapsedRealtime()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful) throw StatusError(it.code)
                        read(it, started)
                    }
                })
            }
        })
    }

private data class SegmentKey(val url: HttpUrl, val iv: ByteArray)

// Let Media3 resolve standard HLS AES-128 parameters, including implicit sequence IVs.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun segmentKey(base: HttpUrl, playlist: String): SegmentKey? = runCatching {
    val parsed = HlsPlaylistParser().parse(android.net.Uri.parse(base.toString()), playlist.byteInputStream())
    val segment = (parsed as HlsMediaPlaylist).segments.first()
    val key = base.resolve(segment.fullSegmentEncryptionKeyUri ?: return null) ?: return null
    require(key.isHttps && key.username.isEmpty() && key.password.isEmpty())
    val hex = requireNotNull(segment.encryptionIV).lowercase().removePrefix("0x").padStart(32, '0')
    require(hex.length == 32)
    SegmentKey(key, ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
}.getOrNull()

private suspend fun encryptedHeight(key: SegmentKey, bytes: ByteArray): Int? = try {
    withTimeoutOrNull(2500) {
        fetch(key.url) { response, _ ->
            val source = response.body.source()
            require(!source.request(17))
            val material = source.readByteArray(16)
            try {
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(material, "AES"), IvParameterSpec(key.iv))
                videoHeight(cipher.doFinal(bytes, 0, bytes.size / 16 * 16))
            } finally {
                material.fill(0)
            }
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private suspend fun sample(url: HttpUrl, key: SegmentKey?, needHeight: Boolean): Sample = fetch(url) { response, started ->
    val latency = SystemClock.elapsedRealtime() - started
    val source = response.body.source()
    if (!source.request(7)) {
        diagnostic { Log.d("LemurRoute", "short body http=${response.code} bytes=${source.buffer.size}") }
        throw java.io.EOFException()
    }
    val prefix = source.peek().readUtf8(7)
    if (prefix == "#EXTM3U") {
        val playlist = StringBuilder()
        var path: String? = null
        var remaining = 65536L
        var height: Int? = null
        var bitrate: Long? = null
        var duration: Double? = null
        while (remaining > 0 && path == null) {
            val newline = source.indexOf(10.toByte(), 0, remaining)
            val line = if (newline >= 0) source.readUtf8LineStrict(remaining).trim()
                else source.readUtf8(source.buffer.size.coerceAtMost(remaining)).trim()
            if (newline < 0 && line.isEmpty()) throw java.io.EOFException()
            playlist.appendLine(line)
            remaining -= line.length + 1
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    height = line.substringAfter("RESOLUTION=", "").substringBefore(',').substringAfter('x', "").toIntOrNull()
                    bitrate = line.substringAfter("BANDWIDTH=", "").substringBefore(',').toLongOrNull()
                }
                line.startsWith("#EXTINF:") -> duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                line.isNotEmpty() && !line.startsWith("#") -> path = line
            }
        }
        val base = response.request.url
        val encryption = if (needHeight && "METHOD=AES-128" in playlist)
            segmentKey(base, playlist.toString()) else null
        Sample(requireNotNull(base.resolve(requireNotNull(path))), latency, height, bitrate, duration, key = encryption)
    } else {
        require(!prefix.trimStart().startsWith("<") && !prefix.startsWith("{"))
        val transferStart = SystemClock.elapsedRealtimeNanos()
        val initialBytes = source.buffer.size
        val limit = 256L * 1024
        // Stop early on slower links once a representative prefix is available.
        var goal = 32L * 1024
        while (source.request(goal) && goal < limit && SystemClock.elapsedRealtimeNanos() - transferStart < 1_200_000_000L) {
            goal += 32L * 1024
        }
        val bytes = source.readByteArray(source.buffer.size.coerceAtMost(limit))
        require(bytes.size >= 1024)
        val elapsed = ((SystemClock.elapsedRealtimeNanos() - transferStart) / 1_000_000).coerceAtLeast(1)
        Sample(null, latency, if (key == null) videoHeight(bytes) else null,
            speed = (bytes.size - initialBytes).coerceAtLeast(0) * 8000L / elapsed.coerceAtLeast(40), length = response.body.contentLength(),
            encrypted = if (key != null) bytes else null)
    }
}

private suspend fun measure(raw: String): Measurement {
    val deadline = SystemClock.elapsedRealtime() + 7500L
    val original = requireNotNull(raw.toHttpUrlOrNull())
    require(original.isHttps && original.username.isEmpty() && original.password.isEmpty())
    var target = mediaTarget(original)
    var key: SegmentKey? = null
    var latency: Long? = null
    var height: Int? = null
    var bitrate: Long? = null
    var duration: Double? = null
    var stage = if (isPlaylist(target)) "播放清单" else "播放地址"
    repeat(3) {
        val result = try {
            withTimeoutOrNull(deadline - SystemClock.elapsedRealtime()) {
                sample(target, key, height == null)
            } ?: throw java.net.SocketTimeoutException()
        } catch (error: StatusError) {
            diagnostic { Log.d("LemurRoute", "$stage HTTP ${error.code}") }
            return Measurement(failure = when (error.code) {
                404 -> "${stage}未找到"
                401, 403 -> "${stage}访问受限"
                else -> "${stage}请求失败"
            }, retryable = error.code in 500..599 || error.code == 408 || error.code == 444)
        } catch (_: java.io.EOFException) {
            return Measurement(failure = "${stage}未返回有效数据", retryable = true)
        }
        stage = if (result.duration != null) "首个视频分片" else "子清单"
        latency = (latency ?: 0L) + result.latency
        height = result.height ?: height
        bitrate = result.bitrate ?: bitrate
        duration = result.duration ?: duration
        if (result.next == null) {
            val seconds = duration
            val estimated = if (seconds != null && seconds > 0 && result.length > 0)
                (result.length * 8.0 / seconds).toLong() else bitrate
            val encryption = key
            if (height == null && encryption != null && result.encrypted != null) {
                height = encryptedHeight(encryption, result.encrypted)
                diagnostic { Log.d("LemurRoute", "HLS encrypted sample height=$height") }
            }
            return Measurement(Metrics(height, result.speed, requireNotNull(latency), estimated))
        }
        key = result.key
        target = requireNotNull(result.next)
    }
    error("Too many nested playlists")
}

// Main thread only. Keep recent experience local to this process.
internal object PlaybackCosts {
    private val costs = android.util.LruCache<String, Pair<Long, Double>>(80)
    fun record(url: String, startup: Long, stalls: Int) {
        val cost = ((startup - 1500).coerceIn(0L, 15000L) / 500.0 + stalls * 6).coerceAtMost(55.0)
        costs.put(url, SystemClock.elapsedRealtime() to cost)
    }
    fun penalty(url: String): Double {
        val entry = costs.get(url) ?: return 0.0
        return if (SystemClock.elapsedRealtime() - entry.first < 1800000L) entry.second else 0.0
    }
}

internal class SourceTiming {
    private val times = mutableStateMapOf<String,Measurement>()

    private val playback = mutableStateMapOf<String, Boolean>()

    fun report(source: Source, episode: Int, success: Boolean) {
        playback[source.urls[episode - 1]] = success
    }

    fun metrics(source: Source, episode: Int): Metrics? {
        val url = source.urls.getOrNull(episode - 1) ?: return null
        return if (playback[url] == false) null else times[url]?.metrics
    }

    fun label(source: Source, episode: Int): String {
        val url = source.urls.getOrNull(episode - 1) ?: return "缺本集"
        val data = metrics(source, episode)
        return when {
            playback[url] == false -> "播放失败"
            data != null -> listOfNotNull(data.height?.let { "${it}p" }, "${data.latency} ms").joinToString("  ")
            playback[url] == true -> "已播放"
            url in times -> times.getValue(url).failure
            else -> "待测"
        }
    }

    fun complete(sources: List<Source>, episode: Int) =
        probeUrls(sources, episode).all { it in times }

    fun ranked(sources: List<Source>, episode: Int, current: String?): List<Source> {
        val tested = sources.mapNotNull { metrics(it, episode) }
        val low = tested.minOfOrNull { it.latency } ?: 0L
        val high = tested.maxOfOrNull { it.latency } ?: 0L
        fun points(source: Source): Double {
            val data = metrics(source, episode) ?: return Double.NEGATIVE_INFINITY
            val quality = when (data.height ?: 0) {
                in 2160..Int.MAX_VALUE -> 100
                in 1440..2159 -> 85
                in 1080..1439 -> 75
                in 720..1079 -> 60
                in 480..719 -> 40
                in 1..479 -> 20
                else -> 0
            }
            val response = if (high == low) 1.0 else (high - data.latency).toDouble() / (high - low)
            val required = maxOf(data.bitrate ?: 0L, when {
                (data.height ?: 0) >= 2160 -> 12_000_000L
                (data.height ?: 0) >= 1080 -> 4_000_000L
                else -> 2_000_000L
            })
            val margin = (data.speed / (2.0 * required)).coerceIn(0.0, 1.0)
            val url = source.urls[episode - 1]
            return quality * .35 + 45 * margin + 20 * response + source.weight - PlaybackCosts.penalty(url)
        }
        return sources.sortedWith(compareByDescending<Source> { it.key == current }
            .thenByDescending { points(it) }
            .thenByDescending { episode <= it.urls.size })
    }

    suspend fun probe(raw: String) {
        times[raw]?.let { prior ->
            val ttl = if (prior.metrics != null) 180000L else 30000L
            if (SystemClock.elapsedRealtime() - prior.measuredAt < ttl) return
            times.remove(raw)
        }
        repeat(2) { attempt ->
            if (attempt > 0) delay(1250)
            val measurement = permits.withPermit {
                try {
                    measure(raw)
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    val reason = when (error) {
                        is java.io.InterruptedIOException -> "测速超时"
                        is IOException -> "连接失败"
                        else -> "测速失败"
                    }
                    Measurement(failure = reason, retryable = error is IOException)
                }
            }
            currentCoroutineContext().ensureActive()
            if (attempt == 0 && measurement.retryable) {
                diagnostic { Log.d("LemurRoute", "retry scheduled: ${measurement.failure}") }
                return@repeat
            }
            times[raw] = measurement
            diagnostic { Log.i("LemurRoute", measurement.metrics?.let { "height=${it.height}" } ?: measurement.failure) }
            return
        }
    }
}

private fun probeUrls(sources: List<Source>, episode: Int) =
    sources.mapNotNull { it.urls.getOrNull(episode - 1) }.distinct().take(32)

@Composable
internal fun ProbeSources(timing: SourceTiming, sources: List<Source>, episode: Int) {
    probeUrls(sources, episode).forEach { url ->
        key(url) { LaunchedEffect(url) { timing.probe(url) } }
    }
}
