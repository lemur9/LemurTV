package io.github.lemur9.lemurtv.player

import android.os.SystemClock
import android.util.Log
import io.github.lemur9.lemurtv.data.Source

internal class Failover {
    private val attempted = mutableSetOf<String>()
    private var waitingSince = 0L
    private var bufferingSince = 0L
    private var resume = true
    private var verified: String? = null

    fun verified(source: Source, number: Int) {
        verified = source.urls[number - 1]
    }

    fun pause() { resume = false }

    fun start(source: Source, number: Int, automatic: Boolean) {
        if (!automatic) attempted.clear()
        attempted.add(source.urls[number - 1])
        waitingSince = 0
        bufferingSince = 0
    }

    fun failed(autoplay: Boolean) {
        if (waitingSince == 0L) {
            waitingSince = SystemClock.elapsedRealtime()
            resume = autoplay
        }
    }

    fun tick(p: Playback, options: List<Source>, timing: SourceTiming) {
        if (p.engine !is Media3Engine || p.panel.isNotEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (!p.loading || !p.engine.playWhenReady) bufferingSince = 0
        else if (bufferingSince == 0L) bufferingSince = now
        else if (now - bufferingSince > 18000 && waitingSince == 0L) {
            p.failed("缓冲超时")
            p.engine.pause()
        }
        if (waitingSince == 0L || now - waitingSince < 800) return
        val index = p.episode - 1
        val current = p.source
        val candidate = options.filter {
            it.key != current.key && it.group == current.group &&
                (it.douban.isBlank() || current.douban.isBlank() || it.douban == current.douban) &&
                index in it.urls.indices && it.urls[index] !in attempted &&
                sameEpisode(current.episodes[index], it.episodes[index], p.episode, current.urls.size == 1 && it.urls.size == 1)
        }.minByOrNull {
            if (it.urls[index] == verified) -1L else timing.score(it, p.episode)
        }
        if (attempted.size >= 4 || (candidate == null && now - waitingSince > 6500)) {
            waitingSince = 0
            p.exhausted()
            return
        }
        if (candidate == null) return
        val score = timing.score(candidate, p.episode)
        if (candidate.urls[index] != verified && score >= Long.MAX_VALUE - 1 && now - waitingSince < 2500) return
        Log.i("LemurRoute","fallback index=${p.episode} position=${p.position} autoplay=$resume attempt=${attempted.size}")
        p.load(candidate, p.episode, p.position, resume, automatic = true)
    }

    private fun sameEpisode(a: String, b: String, number: Int, single: Boolean): Boolean {
        if (a == b || single) return true
        fun parse(label: String) = Regex("""^(?:第|EP)?\s*0*(\d+)(?:集|话|期)?$""", RegexOption.IGNORE_CASE)
            .matchEntire(label.trim())?.groupValues?.get(1)?.toIntOrNull()
        return parse(a) == number && parse(b) == number
    }
}
