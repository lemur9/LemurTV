package io.github.lemur9.lemurtv.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.hls.playlist.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.Locale

/** The edited manifest exists only in this engine and is never served over a local socket. */
internal class EditedPlaylist : Interceptor {
    private data class Document(val address: HttpUrl, val body: String)
    @Volatile private var document: Document? = null
    fun adopt(other: EditedPlaylist) { document = other.document }
    fun clear() { document = null }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val current = document
        if (current == null || current.address != request.url) return chain.proceed(request)
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(current.body.toResponseBody("application/vnd.apple.mpegurl".toMediaType())).build()
    }

    private suspend fun read(client: OkHttpClient, address: HttpUrl): HlsPlaylist =
        suspendCancellableCoroutine { cont ->
            val request = Request.Builder().url(address).header("User-Agent","LemurTV/0.1 Media3").build()
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { cont.resumeWith(Result.failure(e)) }
                override fun onResponse(call: Call, response: Response) {
                    cont.resumeWith(runCatching {
                        response.use {
                            require(it.isSuccessful)
                            val source = it.body.source()
                            require(!source.request(2L * 1024 * 1024))
                            HlsPlaylistParser().parse(Uri.parse(it.request.url.toString()), source.inputStream())
                        }
                    })
                }
            })
        }

    suspend fun prepare(client: OkHttpClient, target: HttpUrl, patterns: List<AdPattern>, budgetMs: Long,
                        hash: suspend (HttpUrl) -> String): AdIndex {
        val deadline = SystemClock.elapsedRealtime() + budgetMs
        val prepared = try {
            withContext(Dispatchers.IO) {
                val list = withTimeoutOrNull(budgetMs) {
                    when (val first = read(client, target)) {
                        is HlsMediaPlaylist -> first
                        is HlsMultivariantPlaylist -> {
                            if (first.variants.size != 1 || first.audios.isNotEmpty() ||
                                first.subtitles.isNotEmpty() || first.videos.isNotEmpty()) {
                                Log.i("LemurAds", "unsupported master playlist")
                                return@withTimeoutOrNull null
                            }
                            read(client, first.variants.single().url.toString().toHttpUrl()) as? HlsMediaPlaylist
                        }
                        else -> null
                    }
                }
                if (list == null) {
                    Log.i("LemurAds", "manifest timeout or unsupported nested playlist")
                    return@withContext null
                }
                edit(list, patterns, deadline, hash)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.i("LemurAds","manifest unavailable: ${e.javaClass.simpleName}")
            null
        } ?: return AdIndex()
        document = Document(target,prepared.first)
        return prepared.second
    }

    private suspend fun edit(list: HlsMediaPlaylist, patterns: List<AdPattern>, deadline: Long,
                             hash: suspend (HttpUrl) -> String): Pair<String,AdIndex>? {
        val parts = list.segments
        if (!list.hasEndTag || parts.isEmpty() || list.protectionSchemes != null ||
            parts.any { it.initializationSegment != null || it.byteRangeLength != -1L ||
                it.fullSegmentEncryptionKeyUri != null || it.drmInitData != null || it.hasGapTag || it.parts.isNotEmpty() }) {
            Log.i("LemurAds", "unsupported media playlist")
            return null
        }
        val root = list.baseUri.toHttpUrl()
        val urls = parts.map { part ->
            val url = root.resolve(part.url)
            if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
                Log.i("LemurAds", "unsupported segment address")
                return null
            }
            url
        }
        // Allow playlist rounding, but still require byte-for-byte identity of the whole group.
        val byLength = patterns.groupBy { it.lengths.first() / 1_000_000L }
        val candidates = parts.indices.flatMap { i ->
            val second = parts[i].durationUs / 1_000_000L
            (second-1..second+1).flatMap { byLength[it].orEmpty() }.filter { rule ->
                i + rule.lengths.size <= parts.size && rule.lengths.indices.all { kotlin.math.abs(parts[i+it].durationUs - rule.lengths[it]) <= 20_000L }
            }.map { i to it }
        }
        val frequency = candidates.groupingBy { it.second.lengths }.eachCount()
        val ranked = candidates.sortedByDescending { (i,rule) ->
            val last = i + rule.lengths.lastIndex
            val isolated = (i == 0 || parts[i-1].relativeDiscontinuitySequence != parts[i].relativeDiscontinuitySequence) &&
                (last == parts.lastIndex || parts[last+1].relativeDiscontinuitySequence != parts[last].relativeDiscontinuitySequence)
            (if (isolated) 1000 else 0) + 500 / frequency.getValue(rule.lengths) + rule.lengths.size
        }
        val removed = mutableSetOf<Int>()
        // Adjacent candidates often overlap when both the programme and ad use 4 s segments.
        // Keep only digests for this scan. Never infer a match from duration or URL alone.
        val checked = mutableMapOf<HttpUrl, String?>()
        var mismatches = 0
        var skipped = 0
        val completed = withTimeoutOrNull(deadline - SystemClock.elapsedRealtime()) {
            for ((start, rule) in ranked) {
                if (removed.isNotEmpty() && frequency.getValue(rule.lengths) > 2) break
                val indices = start until start + rule.hashes.size
                if (indices.any { it in removed }) continue
                val missing = indices.map { urls[it] }.distinct().filterNot { it in checked }
                if (checked.size + missing.size > 36) {
                    skipped++
                    continue
                }
                var matches = true
                val rare = frequency.getValue(rule.lengths) <= 2
                val batches = if (rare) indices.chunked(5) else listOf(listOf(start)) + indices.drop(1).chunked(4)
                for (batch in batches) {
                    val needed = batch.map { urls[it] }.distinct().filterNot { it in checked }
                    val results = coroutineScope {
                        needed.map { url ->
                            async {
                                try { hash(url) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                            }
                        }.awaitAll()
                    }
                    needed.forEachIndexed { n, url -> checked[url] = results[n] }
                    if (batch.any { checked[urls[it]] != rule.hashes[it-start] }) {
                        matches = false
                        mismatches++
                        break
                    }
                }
                if (matches) {
                    removed.addAll(indices)
                    Log.i("LemurAds", "verified startMs=${parts[start].relativeStartTimeUs/1000} count=${indices.count()}")
                }
            }
            true
        }
        // Expiry stops further probes, but never discards already verified complete groups.
        currentCoroutineContext().ensureActive()
        Log.i("LemurAds", "candidates=${candidates.size} checked=${checked.size} " +
            "readErrors=${checked.values.count { it == null }} rejected=$mismatches " +
            "budgetSkipped=$skipped timeout=${completed == null} verifiedParts=${removed.size}")
        if (removed.isEmpty() || removed.size == parts.size) return null
        val timeline = AdIndex(removed.sorted().map {
            val part = parts[it]
            part.relativeStartTimeUs / 1000 until (part.relativeStartTimeUs + part.durationUs) / 1000
        })
        val body = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:${(parts.maxOf { it.durationUs }+999999)/1000000}")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            var previous = -1
            for ((i,part) in parts.withIndex()) {
                if (i in removed) continue
                if (previous >= 0 && (i != previous+1 ||
                        parts[previous].relativeDiscontinuitySequence != part.relativeDiscontinuitySequence)) {
                    appendLine("#EXT-X-DISCONTINUITY")
                }
                appendLine(String.format(Locale.US,"#EXTINF:%.6f,",part.durationUs / 1000000.0))
                appendLine(urls[i].toString())
                previous = i
            }
            appendLine("#EXT-X-ENDLIST")
        }
        Log.i("LemurAds","removed=${removed.size} originalUs=${list.durationUs} cutMs=${timeline.removedMs} kept=${parts.size-removed.size}")
        return body to timeline
    }
}
