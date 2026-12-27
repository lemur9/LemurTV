package io.github.lemur9.lemurtv.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.data.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class Playback(
    private val context: Context, initial: Source, index: Int, resume: Long,
    private val sync: HistorySync, private val progress: EpisodeProgress, private val changed: (Source, Int) -> Unit
) : VideoEngine.Events {
    var engine by mutableStateOf<VideoEngine>(Media3Engine(context, this))
        private set
    val preview = SeekPreview(::seekTo)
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
    var pauseAvailable by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
    var selected by mutableIntStateOf(0)
    var panel by mutableStateOf("")
    var visible by mutableStateOf(true)
    var stats by mutableStateOf(false)
    var notice by mutableStateOf("")
    var lastInput by mutableLongStateOf(android.os.SystemClock.elapsedRealtime())
    private var rendered = false
    private var pausedSeekAt = 0L
    private var lastSaved = -1L
    private var lastWrite = 0L
    private var released = false
    val syncStatus get() = sync.status
    var outroStart = 0L
    var creditsStart = 0L
    val next get() = episode < source.episodes.size

    init {
        load(initial, index, resume)
    }

    fun reveal() {
        lastInput = android.os.SystemClock.elapsedRealtime()
        visible = true
        notice = ""
    }

    fun resumePoint() = if (rendered) engine.original(engine.currentPosition) else position

    fun tick() {
        if (released) return
        if (error.isEmpty()) engine.poll()
        updatePlayAction()

        if (rendered && error.isEmpty()) {
            position = engine.currentPosition.coerceAtLeast(0)
            duration = engine.duration.coerceAtLeast(0)
            buffered = engine.bufferedPosition
            val atCredits = creditsStart > 0 && position >= creditsStart
            if ((position >= WATCHED_MS && !progress.watched(episode)) ||
                (atCredits && !progress.finished(episode))) save()
            val now = android.os.SystemClock.elapsedRealtime()
            if ((pausedSeekAt != 0L && now >= pausedSeekAt) || (playing && now - lastWrite >= 15000)) save()
        }
        val media = engine as? Media3Engine
        val ahead = ((buffered - position) / speed.toDouble()).toLong()
        media?.checkAds(rendered && playing && !loading && error.isEmpty() && preview.target == null, ahead)
        media?.nextEpisode?.update(source.urls.getOrNull(episode),
            (buffered >= duration - 500 || media.backgroundAllowed(ahead)) && next && playing && !loading && error.isEmpty() && preview.target == null && duration > 0 &&
            (outroStart.takeIf { it in 1..duration } ?: duration) - position in 2000L..(duration / 6).coerceIn(30000L, 120000L) && position > 0 && io.github.lemur9.lemurtv.Services["prefetch"] != "关闭",
            ahead, buffered >= duration - 500,
            progress.resume(episode + 1))
        if (playing && panel.isEmpty() && android.os.SystemClock.elapsedRealtime() - lastInput > 4200) {
            visible = false
            selected = 0
        }
    }

    fun save() {
        pausedSeekAt = 0L
        if (!rendered || released) return
        val current = if (engine.duration > 0) engine.currentPosition else position
        val atCredits = creditsStart > 0 && current >= creditsStart
        val time = engine.original(current)
        val total = engine.original(engine.duration.takeIf { it > 0 } ?: duration)
        if (total <= 0 || time < 1000 || (lastSaved == time / 1000 && (!atCredits || progress.finished(episode)))) return
        lastSaved = time / 1000
        lastWrite = android.os.SystemClock.elapsedRealtime()
        val savedAt = System.currentTimeMillis()
        progress.save(episode, time, total, savedAt, atCredits)
        sync.save(source, episode, time, total, savedAt, progress.snapshot())
    }

    fun switchSource(target: Source) {
        load(target, episode, resumePoint(), engine.playWhenReady || error.isNotEmpty())
        // Choice belongs to the user even if the new stream stalls before its first frame.
        if (source === target && episode in 1..target.urls.size) changed(target, episode)
    }

    fun load(target: Source, number: Int, start: Long, autoplay: Boolean = true) {
        preview.cancel()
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
        outroStart = 0
        creditsStart = 0
        duration = 0
        buffered = 0
        lastSaved = -1
        lastWrite = android.os.SystemClock.elapsedRealtime()
        panel = ""
        selected = 0
        val url = target.urls[number - 1].toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            error = "此线路没有可用的 HTTPS 地址"
            loading = false
            return
        }
        loading = true
        (engine as? Media3Engine)?.filterSource = target.name.contains("如意") ||
            target.name.contains("电影天堂") || target.key.substringBefore('+') in setOf("rycj", "dyttzy")
        engine.load(url, position, autoplay, speed)
        updatePlayAction()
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
                error = "当前线路暂不可用"
                return@launch
            }
            val same = refreshed?.takeIf {
                it.key == current.key && it.group == current.group &&
                    it.episodes.getOrNull(number - 1) == current.episodes[number - 1]
            }
            load(same ?: current, number, resumePoint())
        }
    }

    fun pause() {
        if (retry != null) {
            cancelRetry()
            error = "当前线路暂不可用"
        }
        engine.pause()
    }

    fun switchEngine() {
        preview.finish()
        val old = engine
        val resume = resumePoint()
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
        load(source, number, progress.resume(number))
    }

    private fun updatePlayAction() {
        pauseAvailable = engine.playWhenReady && !engine.ended
    }

    fun toggle() {
        when {
            error.isNotEmpty() -> load(source, episode, resumePoint())
            engine.ended -> load(source, episode, 0)
            engine.playWhenReady -> engine.pause()
            else -> engine.play()
        }
        updatePlayAction()
    }

    fun move(event: android.view.KeyEvent, direction: Int) {
        if (engine is Media3Engine) preview.move(event, direction, engine, duration)
        else seekTo(engine.currentPosition + direction * 10000L)
    }

    private fun seekTo(target: Long) {
        if (duration <= 0 || !engine.seekable) return
        position = target.coerceIn(0, (duration - 500).coerceAtLeast(0))
        engine.seekTo(position)
        buffered = engine.bufferedPosition
        if (!engine.playWhenReady) {
            if (engine is Media3Engine) pausedSeekAt = android.os.SystemClock.elapsedRealtime() + 450L
            else save()
        }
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
        if (preview.target != null) { preview.finish(); if (!engine.ended) return }
        if (rendered) {
            save()
            if (next) {
                val finished = episode
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!released && episode == finished && engine.ended) {
                        switchEpisode(episode + 1)
                    }
                }
            } else reveal()
        }
    }

    override fun playingChanged(active: Boolean) {
        val isPlaying = active
        if (playing == isPlaying) return
        playing = isPlaying
        // A delayed pause or buffering callback must not reopen dismissed controls.
        if (!isPlaying && !engine.playWhenReady) save()
    }

    override fun failed(message: String) {
        if (released) return
        preview.cancel()
        if (rendered && engine.currentPosition > 0) position = engine.currentPosition
        save()
        playing = false
        loading = false
        error = "当前线路播放失败"
        Log.w("LemurPlayback", "engine=${engine.name} playback failed")
        reveal()
        if (switching) selected = 6
    }

    fun release() {
        preview.finish()
        cancelRetry()
        save()
        released = true
        engine.release()
    }
}
