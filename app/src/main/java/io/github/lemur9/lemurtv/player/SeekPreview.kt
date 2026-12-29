package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Services

internal class SeekPreview(private val commit: (Long) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val step = (Services["seekSeconds"].toIntOrNull() ?: 10).coerceIn(1, 300) * 1000L
    private val accelerate = Services["accelerate"] != "关闭"
    var target by mutableStateOf<Long?>(null)
        private set
    private var origin = 0L
    private var lastRepeat = 0L
    private var count = 0
    val delta get() = (target ?: origin) - origin
    private val task = Runnable { finish() }

    fun move(event: KeyEvent, direction: Int, engine: VideoEngine, duration: Long) {
        if (!engine.seekable || duration <= 0) return
        if (target == null) origin = engine.currentPosition
        val held = event.eventTime - event.downTime
        if (event.repeatCount > 1 && held - lastRepeat < 145) {
            schedule(850)
            return
        }
        lastRepeat = held
        val factor = when {
            !accelerate || event.repeatCount == 0 -> 1
            held >= 2200 -> 5
            held >= 1100 -> 3
            else -> 2
        }
        count++
        target = ((target ?: origin) + direction * step * factor).coerceIn(0L, (duration - 500).coerceAtLeast(0))
        schedule(850)
    }

    private fun schedule(ms: Long) {
        handler.removeCallbacks(task)
        handler.postDelayed(task, ms)
    }

    fun up() {
        if (target != null) schedule(if (count == 1) 145 else 180)
    }

    fun finish() {
        val value = target ?: return
        diagnostic { android.util.Log.d("LemurSeek", "events=$count delta=${value-origin}") }
        cancel()
        if (value != origin) commit(value)
    }

    fun cancel() {
        handler.removeCallbacks(task)
        count = 0
        target = null
    }
}
