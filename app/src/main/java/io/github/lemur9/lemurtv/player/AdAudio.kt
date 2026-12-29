package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.diagnostic
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Player

/** Guard only verified insertions still present in this session's playlist. */
internal class AdAudio(private val player: Player) : Runnable {
    private val handler = Handler(Looper.getMainLooper())
    private var interval: LongRange? = null
    private var volume: Float? = null
    private var landing = false

    fun watch(next: LongRange?) {
        if (landing || interval == next) return
        reset()
        interval = next ?: return
        run()
    }

    override fun run() {
        val range = interval ?: return
        val position = player.currentPosition
        if (player.playerError != null || player.playbackState == Player.STATE_IDLE ||
            player.playbackState == Player.STATE_ENDED) return reset()
        if (landing) {
            if (player.playbackState == Player.STATE_READY && position > range.last) reset()
            else handler.postDelayed(this, 25)
            return
        }
        if (position > range.last) return reset()
        val lead = ((range.first - position) / player.playbackParameters.speed).toLong()
        if (lead <= 160 && volume == null) {
            volume = player.volume
            player.volume = 0f
            diagnostic { Log.i("LemurAds", "mute leadMs=$lead") }
        }
        if (lead <= 0) {
            landing = true
            diagnostic { Log.i("LemurAds", "jump $position->${range.last + 1}") }
            player.seekTo(range.last + 1)
        }
        handler.postDelayed(this, (lead - 180).coerceIn(15L, 300L))
    }

    fun reset() {
        handler.removeCallbacks(this)
        interval = null
        landing = false
        volume?.let {
            player.volume = it
            diagnostic { Log.i("LemurAds", "restore at=${player.currentPosition}") }
        }
        volume = null
    }
}
