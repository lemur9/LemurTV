package io.github.lemur9.lemurtv.player

import android.content.Context
import android.util.Log
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.data.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class Playback(
    private val context: Context, initial: Source, index: Int, resume: Long,
    private val sync: HistorySync, private val changed: (Source, Int) -> Unit
) : VideoEngine.Events {
    var engine by mutableStateOf<VideoEngine>(Media3Engine(context, this))
        private set
    private val recovery = Failover()
    var recovering by mutableStateOf(false)
        private set
    private var automaticLoad = false
    private var switching = false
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
        load(initial, index, resume)
    }

    fun reveal() {
        lastInput = android.os.SystemClock.elapsedRealtime()
        visible = true
        notice = ""
    }

    fun tick(options: List<Source>, timing: SourceTiming) {
        if (released) return
        recovery.tick(this, options, timing)
        if (error.isEmpty()) engine.poll()
        if (rendered && panel.isEmpty() && error.isEmpty()) (engine as? Media3Engine)?.let { it.ads.check(it) }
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

    fun load(target: Source, number: Int, start: Long, autoplay: Boolean = true, automatic: Boolean = false) {
        reveal()
        if (number !in 1..target.urls.size) {
            notice = "该来源没有第 $number 集"
            return
        }
        save()
        rendered = false
        engine.pause()
        playing = false
        automaticLoad = automatic
        recovering = false
        recovery.start(target, number, automatic)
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
            if (engine is Media3Engine) {
                recovery.failed(autoplay)
                recovering = true
            }
            loading = false
            return
        }
        loading = true
        engine.load(url, position, autoplay, speed)
    }

    fun pause() {
        recovery.pause()
        engine.pause()
    }

    fun exhausted() {
        recovering = false
        error = "暂无可用备用线路，请重试或手动换源"
    }

    fun switchEngine() {
        val old = engine
        val resume = if (rendered && error.isEmpty()) old.currentPosition else position
        val autoplay = old.playWhenReady || error.isNotEmpty()
        save()
        rendered = false
        old.release()
        engine = if (old is Media3Engine) MpvEngine(context, this) else Media3Engine(context, this)
        switching = true
        load(source, episode, resume, autoplay)
    }

    fun switchEpisode(number: Int) {
        if (number == episode) { panel = ""; return }
        load(source, number, positions[number] ?: 0)
    }

    fun toggle() {
        when {
            error.isNotEmpty() -> load(source, episode, position)
            engine.ended -> load(source, episode, 0)
            engine.playWhenReady -> engine.pause()
            else -> engine.play()
        }
    }

    fun seek(delta: Long) {
        if (duration <= 0 || !engine.seekable) return
        position = (engine.currentPosition + delta).coerceIn(0, (duration - 500).coerceAtLeast(0))
        engine.seekTo(position)
        if (!engine.playWhenReady) save()
    }

    override fun firstFrame() {
        if (!rendered) {
            rendered = true
            switching = false
            if (engine is Media3Engine) recovery.verified(source, episode)
            if (automaticLoad) notice = "已切换至 ${source.name}"
            changed(source, episode)
            Log.i("LemurPlayback", "${engine.name} ready episode=$episode position=${engine.currentPosition} duration=${engine.duration}")
        }
    }

    override fun buffering(active: Boolean) { loading = active }

    override fun finished() {
        if (rendered) {
            save()
            if (next) {
                val finished = episode
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!released && episode == finished && engine.ended) {
                        load(source, episode + 1, 0)
                    }
                }
            } else reveal()
        }
    }

    override fun playingChanged(active: Boolean) {
        val isPlaying = active
        if (playing == isPlaying) return
        playing = isPlaying
        if (!isPlaying) {
            if (!engine.playWhenReady) save()
            visible = true
        }
    }

    override fun failed(message: String) {
        if (released) return
        if (rendered && engine.currentPosition > 0) position = engine.currentPosition
        if (engine is Media3Engine) {
            recovery.failed(engine.playWhenReady)
            recovering = true
        }
        save()
        playing = false
        loading = false
        error = "播放失败 · $message"
        Log.w("LemurPlayback", "engine=${engine.name} error=$message")
        reveal()
        if (switching) selected = 6
    }

    fun release() {
        save()
        released = true
        engine.release()
    }
}
