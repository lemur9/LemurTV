package io.github.lemur9.lemurtv.player

import android.os.SystemClock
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

private val probes = mediaClient().callTimeout(5, TimeUnit.SECONDS).build()
private val permits = Semaphore(3)
private data class Sample(val next: HttpUrl?, val bytes: Long)

private suspend fun sample(url: HttpUrl): Sample = suspendCancellableCoroutine { continuation ->
    val request = Request.Builder().url(url).header("User-Agent", "LemurTV/0.1 Media3").build()
    val call = probes.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    require(it.isSuccessful)
                    val source = it.body.source()
                    val prefix = source.peek().readUtf8(7)
                    if (prefix == "#EXTM3U") {
                        val lines = source.peek()
                        var path: String? = null
                        var remaining = 65536L
                        while (remaining > 0 && path == null) {
                            val line = lines.readUtf8LineStrict(remaining).trim()
                            remaining -= line.length + 1
                            if (line.isNotEmpty() && !line.startsWith("#")) path = line
                        }
                        Sample(requireNotNull(it.request.url.resolve(requireNotNull(path))), 0)
                    } else {
                        require(!prefix.trimStart().startsWith("<") && !prefix.startsWith("{"))
                        source.request(32768)
                        val bytes = source.buffer.size.coerceAtMost(32768)
                        require(bytes >= 1024)
                        Sample(null, bytes)
                    }
                }
            })
        }
    })
}

private suspend fun measure(raw: String): Long {
    val original = requireNotNull(raw.toHttpUrlOrNull())
    require(original.isHttps && original.username.isEmpty() && original.password.isEmpty())
    var target = mediaTarget(original)
    val start = SystemClock.elapsedRealtime()
    repeat(3) {
        val result = sample(target)
        if (result.bytes > 0) return SystemClock.elapsedRealtime() - start
        target = requireNotNull(result.next)
    }
    error("Too many nested playlists")
}

internal class SourceTiming {
    private val times = mutableStateMapOf<String,Long>()

    private val playback = mutableStateMapOf<String, Boolean>()

    fun report(source: Source, episode: Int, success: Boolean) {
        playback[source.urls[episode - 1]] = success
    }

    fun score(source: Source, episode: Int): Long {
        val url = source.urls.getOrNull(episode - 1) ?: return Long.MAX_VALUE
        return when (playback[url]) {
            true -> -1L
            false -> Long.MAX_VALUE
            null -> times[url] ?: Long.MAX_VALUE - 1
        }
    }

    fun label(source: Source, episode: Int): String = when (val ms = score(source, episode)) {
        -1L -> "已播放"
        Long.MAX_VALUE -> when {
            episode > source.urls.size -> "缺本集"
            playback[source.urls[episode - 1]] == false -> "播放失败"
            else -> "测速失败"
        }
        Long.MAX_VALUE - 1 -> "待测"
        else -> "$ms ms"
    }

    suspend fun probe(raw: String) {
        if (raw in times) return
        permits.withPermit {
            val ms = try {
                withTimeoutOrNull(7500) { measure(raw) } ?: Long.MAX_VALUE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Long.MAX_VALUE
            }
            currentCoroutineContext().ensureActive()
            times[raw] = ms
            Log.i("LemurRoute", if (ms == Long.MAX_VALUE) "sample failed" else "sample=${ms}ms")
        }
    }
}

@Composable
internal fun ProbeSources(timing: SourceTiming, sources: List<Source>, episode: Int) {
    sources.mapNotNull { it.urls.getOrNull(episode - 1) }.distinct().take(32).forEach { url ->
        key(url) { LaunchedEffect(url) { timing.probe(url) } }
    }
}
