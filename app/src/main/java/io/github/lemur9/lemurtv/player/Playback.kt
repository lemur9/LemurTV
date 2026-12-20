package io.github.lemur9.lemurtv.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.data.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class Playback(
    private val context: Context, initial: Source, index: Int, resume: Long,
    private val sync: HistorySync, private val scans: AdPreparation, private val changed: (Source, Int) -> Unit
) : VideoEngine.Events {
    var engine by mutableStateOf<VideoEngine>(Media3Engine(context, this, scans))
        private set
    private var switching = false
    private var retry: Job? = null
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

    fun original(ms: Long): Long = (engine as? Media3Engine)?.timeline?.original(ms) ?: ms
    fun display(ms: Long): Long = (engine as? Media3Engine)?.timeline?.display(ms) ?: ms
    fun resumePoint() = if (rendered) original(engine.currentPosition) else position

    fun tick() {
        if (released) return
        if (error.isEmpty()) engine.poll()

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
        positions[episode] = original(time)
        sync.save(source, episode, original(time), original(total))
    }

    fun switchSource(target: Source) {
        load(target, episode, resumePoint(), engine.playWhenReady || error.isNotEmpty())
        // Choice belongs to the user even if the new stream stalls before its first frame.
        if (source === target && episode in 1..target.urls.size) changed(target, episode)
    }

    fun load(target: Source, number: Int, start: Long, autoplay: Boolean = true) {
        cancelRetry()
        reveal()
        if (number !in 1..target.urls.size) {
            notice = "该来源没有第 $number 集"
            return
        }
        save()
        rendered = false
        engine.pause()
        playing = false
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
        loading = true
        engine.load(url, position, autoplay, speed)
    }

    private fun cancelRetry() {
        retry?.cancel()
        retry = null
    }

    fun retryCurrent(scope: CoroutineScope, api: MoonApi?) {
        if (engine !is Media3Engine || api == null || error.isEmpty()) return toggle()
        if (retry?.isActive == true) return
        val current = source
        val number = episode
        error = "正在刷新当前线路…"
        retry = scope.launch {
            val refreshed = try {
                withTimeoutOrNull(5000) { VideoSearch(api).detail(current.key) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            ensureActive()
            retry = null
            if (released || source !== current || episode != number || panel.isNotEmpty()) {
                error = "请重试或手动换源"
                return@launch
            }
            val same = refreshed?.takeIf {
                it.key == current.key && it.group == current.group &&
                    it.episodes.getOrNull(number - 1) == current.episodes[number - 1]
            }
            load(same ?: current, number, if (rendered) original(position) else position)
        }
    }

    fun pause() {
        if (retry != null) {
            cancelRetry()
            error = "请重试或手动换源"
        }
        engine.pause()
    }

    fun switchEngine() {
        val old = engine
        val resume = resumePoint()
        val autoplay = old.playWhenReady || error.isNotEmpty()
        save()
        rendered = false
        old.release()
        engine = if (old is Media3Engine) MpvEngine(context, this) else Media3Engine(context, this, scans)
        switching = true
        load(source, episode, resume, autoplay)
    }

    fun switchEpisode(number: Int) {
        if (number == episode) { panel = ""; return }
        load(source, number, positions[number] ?: 0)
    }

    fun toggle() {
        when {
            error.isNotEmpty() -> load(source, episode, if (rendered) original(position) else position)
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
        save()
        playing = false
        loading = false
        error = "当前线路播放失败，请重试或手动换源"
        Log.w("LemurPlayback", "engine=${engine.name} error=$message")
        reveal()
        if (switching) selected = 6
    }

    fun release() {
        cancelRetry()
        save()
        released = true
        engine.release()
    }
}
