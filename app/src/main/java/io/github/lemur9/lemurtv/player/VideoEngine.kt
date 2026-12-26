package io.github.lemur9.lemurtv.player

import android.content.Context
import io.github.lemur9.lemurtv.Services
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import android.os.SystemClock
import android.util.Log
import androidx.media3.ui.PlayerView
import okhttp3.HttpUrl

internal interface VideoEngine {
    val name: String
    val currentPosition: Long
    val clockRevision: Int get() = 0
    val commentPosition: Long get() = currentPosition
    val duration: Long
    val bufferedPosition: Long
    val playWhenReady: Boolean
    val ended: Boolean
    val seekable: Boolean
    val diagnostics: List<String>
    fun view(context: Context): View
    fun load(url: HttpUrl, start: Long, autoplay: Boolean, speed: Float)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setPlaybackSpeed(speed: Float)
    fun release()
    fun original(ms: Long): Long = ms
    fun poll() {}

    interface Events {
        fun firstFrame()
        fun buffering(active: Boolean)
        fun finished()
        fun playingChanged(active: Boolean)
        fun failed(message: String)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Media3Engine(context: Context, private val events: VideoEngine.Events) :
    VideoEngine, Player.Listener {
    private val app = context.applicationContext
    private var ads: AdFilter? = null
    var filterSource = false
    private var resume = 0L
    override fun original(ms: Long) = ads?.times?.original(ms) ?: ms
    fun checkAds(active: Boolean, ahead: Long) {
        rewind.update(active && !seeking, ahead, currentPosition, player.currentMediaItem?.mediaId, player.currentManifest)
        val filter = ads ?: return
        if (!active || seeking) { filter.pause(); return }
        filter.tick(currentPosition, ahead)
        adAudio.watch(filter.nextAd(currentPosition))
    }
    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (resume <= 0 || timeline.isEmpty || reason != Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) return
        val mapped = ads?.times?.playback(resume) ?: resume
        if (ads != null || player.currentManifest is androidx.media3.exoplayer.hls.HlsManifest) {
            rewind.arm(Services["prefetch"] != "关闭" &&
                (Services["buffer"] != "自定义" || Services["behind"] != "0"), mapped)
        }
        val adjust = mapped != resume
        resume = 0
        if (adjust) player.seekTo(mapped)
    }
    private val media = playbackClient.newBuilder().addInterceptor(VodManifest).build()
    val cache = SeekCache(context, OkHttpDataSource.Factory(media).setUserAgent("LemurTV/1.0 Media3"))
    private val rewind = RewindCache(cache)
    val nextEpisode = NextEpisode(cache)
    private var warmed = false
    private var started = 0L
    private var jumped = 0L
    private val decoder = Services["decoder"]
    private val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        .setMediaCodecSelector { mime, secure, tunnel ->
            val available = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
            when (decoder) {
                "硬解" -> available.sortedByDescending { it.hardwareAccelerated }
                "软解" -> available.sortedByDescending { it.softwareOnly }
                else -> available
            }
        }
    private val player = ExoPlayer.Builder(context,renderers)
        .apply {
            val low = context.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
            val mode = Services["buffer"]
            val (ahead, behind) = when (mode) {
                "低", "低内存" -> 15 to 15
                "高" -> 60 to 40
                "超高" -> 120 to 60
                "自定义" -> (Services["ahead"].toIntOrNull() ?: 50).coerceIn(5,180) to
                    (Services["behind"].toIntOrNull() ?: 30).coerceIn(0,120)
                "智能" -> if (low) 30 to 12 else 90 to 30
                else -> 30 to 30
            }
            val forward = if (low) minOf(ahead, 30) else ahead
            val back = if (low) minOf(behind, 15) else behind
            setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(minOf(forward, if (forward <= 15) 5 else 15)*1000, forward*1000, 750, 2500)
                .setBackBuffer(back*1000, back > 0)
                .build())
        }
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .build().also { it.addListener(this); it.addAnalyticsListener(cache) }

    private val adAudio = AdAudio(player)
    override val name = "ExoPlayer"
    private val discontinuities = androidx.compose.runtime.mutableIntStateOf(0)
    override val clockRevision get() = discontinuities.intValue
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        discontinuities.intValue++
    }
    override val commentPosition get() = ads?.commentTime(currentPosition) ?: currentPosition
    override val currentPosition get() = player.currentPosition
    override val duration get() = player.duration
    override val bufferedPosition get() = player.bufferedPosition
    override val playWhenReady get() = player.playWhenReady
    override val ended get() = player.playbackState == Player.STATE_ENDED
    override val seekable get() = player.isCurrentMediaItemSeekable
    private var stalls = 0
    private var rendered = false
    private var seeking = false
    override val diagnostics get() = listOf(
        "视频  ${player.videoFormat?.sampleMimeType ?: "—"}   ${player.videoFormat?.width ?: 0} × ${player.videoFormat?.height ?: 0}",
        "音频  ${player.audioFormat?.sampleMimeType ?: "—"}",
        "磁盘命中  ${cache.readBytes / 1024} KB    缓存区间  ${cache.ranges.size} 段",
        "已渲染 ${player.videoDecoderCounters?.renderedOutputBufferCount ?: 0} 帧    再缓冲 $stalls 次    丢帧 ${player.videoDecoderCounters?.droppedBufferCount ?: 0}"
    )
    override fun view(context: Context) = PlayerView(context).also {
        it.useController = false
        it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        it.player = player
    }

    private var originalUrl = ""
    private var startup = 0L
    private var retriedGateway = false
    override fun load(url: HttpUrl, start: Long, autoplay: Boolean, speed: Float) {
        started = SystemClock.elapsedRealtime()
        originalUrl = url.toString()
        jumped = 0L
        val hls = isPlaylist(url)
        rewind.arm(false)
        val target = mediaTarget(url)
        val token = nextEpisode.consume(target)
        warmed = token != null
        val item = MediaItem.Builder().setMediaId(token ?: cache.mediaId(target)).setUri(target.toString()).apply {
            if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        retriedGateway = false
        stalls = 0
        rendered = false
        seeking = false
        adAudio.reset()
        player.stop()
        player.clearMediaItems()
        player.setPlaybackSpeed(speed)
        player.playWhenReady = autoplay
        events.buffering(true)
        ads?.close()
        ads = if (hls && filterSource && Services["adFilter"] != "关闭") AdFilter(app) else null
        nextEpisode.ads = ads
        resume = start
        player.setMediaSource(cache.source(item, hls, ads), start)
        player.prepare()
    }

    override fun onRenderedFirstFrame() {
        if (!rendered) {
            startup = SystemClock.elapsedRealtime() - started
            PlaybackCosts.record(originalUrl, startup, 0)
        }
        if (!rendered) Log.i("LemurCache", "firstFrameMs=${SystemClock.elapsedRealtime()-started} preload=${warmed && cache.readBytes > 0} diskKB=${cache.readBytes/1024}")
        rendered = true
        events.firstFrame()
    }
    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_BUFFERING && rendered && !seeking && playWhenReady) {
            stalls++
            PlaybackCosts.record(originalUrl, startup, stalls)
        }
        if (state == Player.STATE_READY && seeking) seekReady()
        events.buffering(state == Player.STATE_BUFFERING)
        if (state == Player.STATE_ENDED) events.finished()
    }
    override fun onIsPlayingChanged(isPlaying: Boolean) = events.playingChanged(isPlaying)
    override fun onPlayerError(error: PlaybackException) {
        adAudio.reset()
        ads?.pause()
        rewind.stop()
        nextEpisode.suspendWork()
        seeking = false
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode
        if (!retriedGateway && http in listOf(502,503,504) && player.currentMediaItem != null) {
            retriedGateway = true
            Log.i("LemurPlayback","gateway=$http retry same source")
            events.buffering(true)
            player.prepare()
            return
        }
        PlaybackCosts.record(originalUrl, 17000, 5)
        events.failed(error.errorCodeName.removePrefix("ERROR_CODE_"))
    }
    override fun play() = player.play()
    override fun pause() {
        ads?.pause()
        rewind.stop()
        nextEpisode.suspendWork()
        player.pause()
    }
    override fun seekTo(ms: Long) {
        ads?.pause()
        rewind.stop()
        nextEpisode.suspendWork()
        jumped = SystemClock.elapsedRealtime()
        Log.d("LemurCache", "seek=${player.currentPosition}->$ms aheadTo=${player.bufferedPosition} diskKB=${cache.readBytes/1024}")
        seeking = true
        adAudio.reset()
        val interval = ads?.nextAd(ms)
        player.seekTo(if (interval != null && ms in interval) interval.last + 1 else ms)
        if (seeking && player.playbackState == Player.STATE_READY) seekReady()
    }
    private fun seekReady() {
        seeking = false
        Log.d("LemurCache", "readyMs=${SystemClock.elapsedRealtime()-jumped} diskKB=${cache.readBytes/1024}")
    }
    override fun setPlaybackSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    override fun release() {
        adAudio.reset()
        ads?.close()
        rewind.close()
        nextEpisode.close()
        player.removeAnalyticsListener(cache)
        player.removeListener(this)
        player.release()
        cache.close()
    }
}
