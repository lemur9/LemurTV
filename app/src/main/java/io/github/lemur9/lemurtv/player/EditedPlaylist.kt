package io.github.lemur9.lemurtv.player

import android.net.Uri
import android.util.Log
import androidx.media3.exoplayer.hls.playlist.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

    suspend fun prepare(client: OkHttpClient, target: HttpUrl, patterns: List<AdPattern>,
                        hash: suspend (HttpUrl) -> String): AdIndex {
        val prepared = try {
            withTimeoutOrNull(14000) {
                withContext(Dispatchers.IO) {
                    val first = read(client,target)
                    val list = when (first) {
                        is HlsMediaPlaylist -> first
                        is HlsMultivariantPlaylist -> {
                            if (first.variants.size != 1 || first.audios.isNotEmpty() || first.subtitles.isNotEmpty() ||
                                first.videos.isNotEmpty()) return@withContext null
                            read(client,first.variants.single().url.toString().toHttpUrl()) as? HlsMediaPlaylist
                        }
                        else -> null
                    } ?: return@withContext null
                    edit(list, patterns, hash)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.i("LemurAds","manifest unavailable: ${e.javaClass.simpleName}")
            null
        }
        if (prepared == null) {
            Log.i("LemurAds","no verified edit")
            return AdIndex()
        }
        document = Document(target,prepared.first)
        return prepared.second
    }

    private suspend fun edit(list: HlsMediaPlaylist, patterns: List<AdPattern>,
                             hash: suspend (HttpUrl) -> String): Pair<String,AdIndex>? {
        val parts = list.segments
        if (!list.hasEndTag || parts.isEmpty() || list.protectionSchemes != null ||
            parts.any { it.initializationSegment != null || it.byteRangeLength != -1L ||
                it.fullSegmentEncryptionKeyUri != null || it.drmInitData != null || it.hasGapTag || it.parts.isNotEmpty() }) return null
        val root = list.baseUri.toHttpUrl()
        val urls = parts.map { part ->
            val url = root.resolve(part.url) ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            url
        }
        val byLength = patterns.groupBy { it.lengths.first() }
        val candidates = parts.indices.flatMap { i ->
            byLength[parts[i].durationUs].orEmpty().filter { rule ->
                i + rule.lengths.size <= parts.size && rule.lengths.indices.all { parts[i+it].durationUs == rule.lengths[it] }
            }.map { i to it }
        }.sortedByDescending { (i,rule) ->
            val last = i + rule.lengths.lastIndex
            val isolated = (i == 0 || parts[i-1].relativeDiscontinuitySequence != parts[i].relativeDiscontinuitySequence) &&
                (last == parts.lastIndex || parts[last+1].relativeDiscontinuitySequence != parts[last].relativeDiscontinuitySequence)
            rule.lengths.size + if (isolated) 100 else 0
        }
        val removed = mutableSetOf<Int>()
        val permits = Semaphore(3)
        var budget = 36
        for ((start, rule) in candidates) {
            if (start in removed || rule.hashes.size > budget) continue
            budget -= rule.hashes.size
            val matches = coroutineScope {
                rule.hashes.mapIndexed { n, expected ->
                    async {
                        permits.withPermit {
                            try { hash(urls[start+n]) == expected }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { false }
                        }
                    }
                }.awaitAll().all { it }
            }
            if (matches) removed.addAll(start until start + rule.hashes.size)
        }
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
