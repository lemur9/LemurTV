package io.github.lemur9.lemurtv.player

import android.content.Context
import android.util.Log
import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.*
import kotlinx.coroutines.*
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

// Single process owner. Disk initialization and all index operations run off the UI thread.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private object MediaStore {
    val io = Dispatchers.IO.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + io)
    private var instance: SimpleCache? = null

    fun warm(context: Context) {
        val app = context.applicationContext
        scope.launch {
            try { open(app) } catch (_: Exception) { Log.w("LemurCache", "cache unavailable") }
        }
    }

    fun open(context: Context): SimpleCache {
        instance?.let { return it }
        val folder = File(context.cacheDir, "vod-segments")
        val limit = (context.cacheDir.usableSpace / 12).coerceAtMost(320L * 1024 * 1024)
        check(limit >= 32L * 1024 * 1024)
        return SimpleCache(folder, LeastRecentlyUsedCacheEvictor(limit),
            StandaloneDatabaseProvider(context)).also { cache ->
            instance = cache
            cache.keys.filterNot { it.startsWith("vod2:") }.forEach { try { cache.removeResource(it) } catch (_: Cache.CacheException) { Log.w("LemurCache", "cleanup failed") } }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SeekCache(context: Context, private val network: DataSource.Factory) :
    AnalyticsListener, CacheDataSource.EventListener {
    companion object {
        fun prepare(context: Context) = MediaStore.warm(context)

        suspend fun storage(context: Context, clear: Boolean = false): Long = withContext(MediaStore.io) {
            val cache = MediaStore.open(context.applicationContext)
            if (clear) {
                cache.keys.toList().forEach { cache.removeResource(it) }
                VodManifest.clear()
            }
            cache.cacheSpace
        }
    }

    @Volatile private var disk: SimpleCache? = null
    init {
        val app = context.applicationContext
        MediaStore.scope.launch {
            disk = runCatching { MediaStore.open(app) }.getOrNull()
        }
    }
    private val prefix = "vod2:"
    private val hits = AtomicLong()
    private var current = ""
    private val scope = CoroutineScope(SupervisorJob() + MediaStore.io)
    private data class Part(val key: String, val offset: Long, val bytes: Long, val start: Long, val end: Long)
    private val parts = linkedSetOf<Part>()
    private val ids = mutableMapOf<okhttp3.HttpUrl, String>()
    fun mediaId(url: okhttp3.HttpUrl) = ids.getOrPut(url) {
        android.util.Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(url.toString().toByteArray()), android.util.Base64.NO_WRAP)
    }

    var ranges by mutableStateOf(emptyList<LongRange>())
        private set
    val readBytes get() = hits.get()

    private fun key(id: String, spec: DataSpec): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(spec.uri.toString().toByteArray())
        return prefix + id + ":" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
    }

    fun preloadFactory(id: String, upstream: DataSource.Factory): DataSource.Factory? {
        val store = disk ?: return null
        return CacheDataSource.Factory().setCache(store)
            .setCacheKeyFactory { key(id, it) }
            .setUpstreamDataSourceFactory(upstream)
    }

    fun source(item: MediaItem, hls: Boolean, ads: AdFilter?): MediaSource {
        val id = item.mediaId
        current = id
        hits.set(0)
        ranges = emptyList()

        // DataSource creation can happen on a playback thread. Never wait on cache initialization.
        val media = DataSource.Factory {
            val store = disk
            if (store == null) network.createDataSource() else CacheDataSource.Factory()
                .setCache(store)
                .setCacheKeyFactory { key(id, it) }
                .setUpstreamDataSourceFactory(network)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .setEventListener(this)
                .createDataSource()
        }
        if (hls) return HlsMediaSource.Factory(HlsDataSourceFactory { type ->
            if (type == C.DATA_TYPE_MEDIA) media.createDataSource() else network.createDataSource()
        }).apply { if (ads != null) setPlaylistParserFactory(ads) }.createMediaSource(item)
        val extension = item.localConfiguration?.uri?.lastPathSegment?.substringAfterLast('.')?.lowercase()
        val factory = if (extension in setOf("mp4", "webm", "mkv", "mov")) media else network
        return DefaultMediaSourceFactory(factory).createMediaSource(item)
    }

    override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
        hits.addAndGet(cachedBytesRead)
    }

    override fun onCacheIgnored(reason: Int) {
        Log.w("LemurCache", "bypass=$reason")
    }

    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                                 mediaLoadData: MediaLoadData) {
        val data = mediaLoadData
        val timeline = eventTime.timeline
        if (data.dataType != C.DATA_TYPE_MEDIA || data.mediaStartTimeMs < 0 ||
            data.mediaEndTimeMs <= data.mediaStartTimeMs || loadEventInfo.bytesLoaded <= 0 ||
            eventTime.windowIndex !in 0 until timeline.windowCount) return
        val id = timeline.getWindow(eventTime.windowIndex, androidx.media3.common.Timeline.Window()).mediaItem.mediaId
        if (id != current) return
        val spec = loadEventInfo.dataSpec
        scope.launch {
            val cache = disk ?: return@launch
            parts.add(Part(key(id, spec), spec.position, loadEventInfo.bytesLoaded,
                data.mediaStartTimeMs, data.mediaEndTimeMs))
            val merged = mutableListOf<LongRange>()
            if (parts.size > 2048) parts.remove(parts.first())
            val active = prefix + id + ":"
            for (part in parts.filter { it.key.startsWith(active) }.sortedBy { it.start }) {
                if (!cache.isCached(part.key, part.offset, part.bytes)) {
                    parts.remove(part)
                    continue
                }
                val last = merged.lastOrNull()
                if (last != null && last.last >= part.start - 1) {
                    merged[merged.lastIndex] = last.first..maxOf(last.last, part.end)
                } else merged.add(part.start..part.end)
            }
            withContext(Dispatchers.Main.immediate) { if (id == current) ranges = merged }
        }
    }

    fun close() {
        scope.cancel()
    }
}
