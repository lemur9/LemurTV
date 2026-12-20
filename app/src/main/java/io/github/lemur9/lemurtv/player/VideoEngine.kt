package io.github.lemur9.lemurtv.player

import android.content.Context
import io.github.lemur9.lemurtv.Services
import okhttp3.HttpUrl.Companion.toHttpUrl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

internal interface VideoEngine {
    val name: String
    val currentPosition: Long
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
    fun poll() {}

    interface Events {
        fun firstFrame()
        fun buffering(active: Boolean)
        fun finished()
        fun playingChanged(active: Boolean)
        fun failed(message: String)
    }
}

internal class Media3Engine(context: Context, private val events: VideoEngine.Events) :
    VideoEngine, Player.Listener {
    private val hashes = SegmentHashes()
    private val media = OkHttpClient.Builder()
        .addInterceptor(hashes)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            if (!req.url.isHttps || req.url.username.isNotEmpty() || req.url.password.isNotEmpty()) {
                throw IOException("Only HTTPS media is supported")
            }
            chain.proceed(req.newBuilder().removeHeader("Cookie").removeHeader("Authorization").build())
        }.build()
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
            when (Services["buffer"]) {
                "智能" -> setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15000,if (low) 30000 else 90000,1500,3500).build())
                "低内存" -> setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5000,15000,1200,2500).build())
            }
        }
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(media)
            .setUserAgent("LemurTV/0.1 Media3")))
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .build().also { it.addListener(this) }

    val ads = AdMarks(context, media, hashes) { (player.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist }
    override val name = "ExoPlayer"
    override val currentPosition get() = player.currentPosition
    override val duration get() = player.duration
    override val bufferedPosition get() = player.bufferedPosition
    override val playWhenReady get() = player.playWhenReady
    override val ended get() = player.playbackState == Player.STATE_ENDED
    override val seekable get() = player.isCurrentMediaItemSeekable
    override val diagnostics get() = listOf(
        "视频  ${player.videoFormat?.sampleMimeType ?: "—"}   ${player.videoFormat?.width ?: 0} × ${player.videoFormat?.height ?: 0}",
        "音频  ${player.audioFormat?.sampleMimeType ?: "—"}",
        "已渲染 ${player.videoDecoderCounters?.renderedOutputBufferCount ?: 0} 帧    丢帧 ${player.videoDecoderCounters?.droppedBufferCount ?: 0}"
    )
    override fun view(context: Context) = PlayerView(context).also {
        it.useController = false
        it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        it.player = player
    }

    override fun load(url: HttpUrl, start: Long, autoplay: Boolean, speed: Float) {
        val hls = url.encodedPath.contains(".m3u8",true) || url.encodedPath.contains("proxy-m3u8") ||
            url.encodedPath.endsWith("/m3u8")
        val proxy = Services["proxy"]
        val target = when {
            !hls || proxy.isBlank() -> url
            "{url}" in proxy -> proxy.replace("{url}", android.net.Uri.encode(url.toString())).toHttpUrl()
            else -> proxy.toHttpUrl().newBuilder().addQueryParameter("url",url.toString()).build()
        }
        val item = MediaItem.Builder().setUri(target.toString()).apply {
            if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        ads.reset()
        player.setMediaItem(item, start)
        player.setPlaybackSpeed(speed)
        player.playWhenReady = autoplay
        player.prepare()
    }

    override fun onRenderedFirstFrame() = events.firstFrame()
    override fun onPlaybackStateChanged(state: Int) {
        events.buffering(state == Player.STATE_BUFFERING)
        if (state == Player.STATE_ENDED) events.finished()
    }
    override fun onIsPlayingChanged(isPlaying: Boolean) = events.playingChanged(isPlaying)
    override fun onPlayerError(error: PlaybackException) = events.failed(error.errorCodeName.removePrefix("ERROR_CODE_"))
    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun setPlaybackSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    override fun release() {
        ads.close()
        player.removeListener(this)
        player.release()
        media.dispatcher.executorService.execute { media.connectionPool.evictAll() }
    }
}
