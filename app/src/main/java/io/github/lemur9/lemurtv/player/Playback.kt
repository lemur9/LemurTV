package io.github.lemur9.lemurtv.player

import android.content.Context
import android.util.Log
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.lemur9.lemurtv.data.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class Playback(
    context: Context, initial: Source, index: Int, resume: Long,
    private val sync: HistorySync, private val changed: (Source, Int) -> Unit
) : Player.Listener {
    private val media = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            if (!req.url.isHttps || req.url.username.isNotEmpty() || req.url.password.isNotEmpty()) {
                throw IOException("Only HTTPS media is supported")
            }
            chain.proceed(req.newBuilder().removeHeader("Cookie").removeHeader("Authorization").build())
        }.build()
    val engine = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(media)
            .setUserAgent("LemurTV/0.1 Media3")))
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    var source by mutableStateOf(initial)
        private set
    var episode by mutableIntStateOf(index)
        private set
    var position by mutableLongStateOf(resume)
    var duration by mutableLongStateOf(0)
    var buffered by mutableLongStateOf(0)
    var error by mutableStateOf("")
    var loading by mutableStateOf(true)
    var playing by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var selected by mutableIntStateOf(0)
    var panel by mutableStateOf("")
    var visible by mutableStateOf(true)
    var stats by mutableStateOf(false)
    var notice by mutableStateOf("")
    var lastInput by mutableLongStateOf(android.os.SystemClock.elapsedRealtime())
    private var rendered = false
    private var lastSaved = -1L
    private var lastWrite = 0L
    private var released = false
    private val positions = mutableMapOf<Int, Long>()
    val syncStatus get() = sync.status
    val next get() = episode < source.episodes.size

    init {
        engine.addListener(this)
        load(initial, index, resume)
    }

    fun reveal() {
        lastInput = android.os.SystemClock.elapsedRealtime()
        visible = true
        notice = ""
    }

    fun tick() {
        if (released) return
        if (rendered && error.isEmpty()) {
            position = engine.currentPosition.coerceAtLeast(0)
            duration = engine.duration.coerceAtLeast(0)
            buffered = engine.bufferedPosition
            if (playing && android.os.SystemClock.elapsedRealtime() - lastWrite >= 15000) save()
        }
        if (playing && panel.isEmpty() && android.os.SystemClock.elapsedRealtime() - lastInput > 4200) {
            visible = false
            selected = 0
        }
    }

    fun save() {
        if (!rendered || released) return
        val time = engine.currentPosition
        val total = engine.duration
        if (total <= 0 || time < 1000 || lastSaved == time / 1000) return
        lastSaved = time / 1000
        lastWrite = android.os.SystemClock.elapsedRealtime()
        positions[episode] = time
        sync.save(source, episode, time, total)
    }

    fun load(target: Source, number: Int, start: Long) {
        reveal()
        if (number !in 1..target.urls.size) {
            notice = "该来源没有第 $number 集"
            return
        }
        save()
        rendered = false
        engine.stop()
        engine.clearMediaItems()
        source = target
        episode = number
        error = ""
        position = start.coerceAtLeast(0)
        duration = 0
        buffered = 0
        lastSaved = -1
        lastWrite = android.os.SystemClock.elapsedRealtime()
        panel = ""
        selected = 0
        val url = target.urls[number - 1].toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            error = "此线路没有可用的 HTTPS 地址，请换源"
            loading = false
            return
        }
        val item = MediaItem.Builder().setUri(url.toString()).apply {
            if (url.encodedPath.contains(".m3u8", true) || url.encodedPath.contains("proxy-m3u8") ||
                url.encodedPath.endsWith("/m3u8")) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        loading = true
        engine.setMediaItem(item, position)
        engine.prepare()
        engine.play()
    }

    fun switchEpisode(number: Int) {
        if (number == episode) { panel = ""; return }
        load(source, number, positions[number] ?: 0)
    }

    fun toggle() {
        when {
            error.isNotEmpty() -> load(source, episode, position)
            engine.playbackState == Player.STATE_ENDED -> load(source, episode, 0)
            engine.playWhenReady -> engine.pause()
            else -> engine.play()
        }
    }

    fun seek(delta: Long) {
        if (duration <= 0 || !engine.isCurrentMediaItemSeekable) return
        position = (engine.currentPosition + delta).coerceIn(0, (duration - 500).coerceAtLeast(0))
        engine.seekTo(position)
        if (!engine.playWhenReady) save()
    }

    override fun onRenderedFirstFrame() {
        if (!rendered) {
            rendered = true
            changed(source, episode)
            Log.i("LemurPlayback", "first frame episode=$episode position=${engine.currentPosition} duration=${engine.duration}")
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        loading = state == Player.STATE_BUFFERING
        if (state == Player.STATE_ENDED && rendered) {
            save()
            if (next) {
                val finished = episode
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!released && episode == finished && engine.playbackState == Player.STATE_ENDED) {
                        load(source, episode + 1, 0)
                    }
                }
            } else reveal()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        if (!isPlaying) {
            if (!engine.playWhenReady) save()
            visible = true
        }
    }

    override fun onPlayerError(exception: PlaybackException) {
        save()
        loading = false
        error = "播放失败 · ${exception.errorCodeName.removePrefix("ERROR_CODE_")}"
        Log.w("LemurPlayback", "error=${exception.errorCodeName} cause=${exception.cause?.cause?.javaClass?.simpleName}")
        reveal()
    }

    fun release() {
        save()
        released = true
        engine.removeListener(this)
        engine.release()
        media.connectionPool.evictAll()
    }
}
