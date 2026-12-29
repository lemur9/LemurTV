package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody

// Replay a recent direct VOD playlist only. The parser still applies the latest ad plan.
internal object VodManifest : Interceptor {
    private const val LIMIT = 512L * 1024
    private data class Entry(val until: Long, val bytes: ByteArray, val type: MediaType?)
    private val recent = LruCache<HttpUrl, Entry>(4)

    fun clear() = recent.evictAll()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url
        if (req.method != "GET" || !isPlaylist(url) || !url.isHttps ||
            url.username.isNotEmpty() || url.password.isNotEmpty() ||
            req.cacheControl.noCache || req.cacheControl.noStore ||
            listOf("Range", "Authorization", "Cookie", "If-None-Match", "If-Modified-Since")
                .any { req.header(it) != null }) return chain.proceed(req)
        recent.get(url)?.let { entry ->
            if (SystemClock.elapsedRealtime() < entry.until) {
                diagnostic { Log.i("LemurCache", "vod manifest reused") }
                return Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(entry.bytes.toResponseBody(entry.type)).build()
            }
            recent.remove(url)
        }
        val response = chain.proceed(req)
        val policy = response.cacheControl
        if (response.code != 200 || response.priorResponse != null || response.request.url != url ||
            policy.noStore || policy.noCache || policy.maxAgeSeconds == 0 ||
            response.header("Set-Cookie") != null || response.header("Expires") != null ||
            response.header("Vary")?.equals("Accept-Encoding", true) == false ||
            response.body.contentLength() > LIMIT) return response
        val bytes = response.peekBody(LIMIT + 1).bytes()
        if (bytes.size <= LIMIT) {
            val text = bytes.decodeToString()
            if (text.startsWith("#EXTM3U") && text.trimEnd().endsWith("#EXT-X-ENDLIST") &&
                "#EXTINF:" in text && "#EXT-X-KEY" !in text) {
                val ttl = policy.maxAgeSeconds.let { if (it < 0) 60 else minOf(it, 60) }
                val age = response.header("Age")?.toLongOrNull() ?: 0L
                if (age in 0L until ttl.toLong()) recent.put(url, Entry(
                    SystemClock.elapsedRealtime() + (ttl - age) * 1000, bytes, response.body.contentType()))
            }
        }
        return response
    }
}
